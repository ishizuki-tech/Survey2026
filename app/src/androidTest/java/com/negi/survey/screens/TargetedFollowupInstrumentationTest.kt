package com.negi.survey.screens

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.negi.survey.*
import com.negi.survey.slm.*
import com.negi.survey.vm.*
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.Test

/** FOLLOWUP-only requests reuse strict ownership, native-terminal confirmation and cleanup. */
class TargetedFollowupInstrumentationTest : AiViewModelSurveyBase() {
    override fun configAssetName() = "survey_config_sw_10.yaml"
    override fun slmConfigAssetName(): String? = null
    override fun strictMethodSupported(methodName: String?) = methodName == "followup_only"

    @Test fun followup_only() = runBlocking {
        check(strictRuntime)
        val args = InstrumentationRegistry.getArguments()
        val arm = checkNotNull(args.getString("FOLLOWUP_ARM"))
        val fixture = TargetedFollowupInputs.fixtures.single { it.fixtureId == args.getString("FIXTURE_IDS") }
        val second = args.getString("FOLLOWUP_SECOND_TURN") == "true"
        val directory = File(appCtx.filesDir, TargetedFollowupInputs.directory)
        val run = "${arm}_${fixture.fixtureId}_${if (second) "second" else "first"}"
        val output = File(directory, "$run.ndjson"); check(!output.exists())
        val first = if (!second) null else {
            val row = Json.parseToJsonElement(File(directory, "${arm}_${fixture.fixtureId}_first.ndjson").readLines().single()).jsonObject
            check(row["nativeTerminal"]!!.jsonPrimitive.content == "native-terminated")
            row["admitted"]!!.jsonPrimitive.content
        }
        val prepared = TargetedFollowupInputs.prepare(appCtx, config, fixture, arm, repo, model, first)
        val manifestFile = File(directory, if (second) "second-input-manifest.json" else "input-manifest.json")
        val approved = Json.parseToJsonElement(manifestFile.readText()).jsonArray.map { it.jsonObject }.single { it["arm"] == JsonPrimitive(arm) && it["fixtureId"] == JsonPrimitive(fixture.fixtureId) }
        ComponentAssessmentInputs.validate(prepared.record, approved)
        ComponentAssessmentSendCapture(File(directory, "$run-send.ndjson"), true).use { send ->
            send.approved = approved
            val terminal = CompletableDeferred<RepositoryTraceEvent.Finished>()
            val raw = StringBuilder()
            val trace = RepositoryTraceContext(run, "Q13", PromptPhase.FOLLOWUP) { if (it is RepositoryTraceEvent.Finished) terminal.complete(it) }
            val generation = checkNotNull(LiteRtLM.generationAtSessionSafepoint(model))
            val start = SystemClock.elapsedRealtime()
            val attempt = runCatching {
                strictSession.checked("followup-request arm=$arm fixture=${fixture.fixtureId} second=$second") {
                    withTimeout(60_000) {
                        repo.request(prepared.prompt, trace, prepared.sampling).collect { raw.append(it) }
                        val finished = terminal.await()
                        check(send.captures.size == 1)
                        strictSession.confirmTerminal(finished.terminalStatus, finished.error) {
                            check(LiteRtLM.generationAtSessionSafepoint(model)?.runtimeIdentity === generation.runtimeIdentity)
                        }
                        finished
                    }
                }
            }
            val elapsed = SystemClock.elapsedRealtime() - start
            val finished = attempt.getOrNull()
            val response = finished?.rawResponse ?: raw.toString()
            val extracted = FollowupExtractor.extractFollowupQuestion(response)
            val existing = prepared.survey.followups.value["Q13"].orEmpty().map { it.question }
            val acceptance = extracted?.let { SurveyAiPolicy.classifyQuestion(it, false, finished?.error ?: attempt.exceptionOrNull()?.message, existing) }
            val admitted = (acceptance as? FollowupAcceptance.Accepted)?.question
            val persisted = admitted != null && prepared.survey.addFollowupQuestion("Q13", admitted)
            val record = buildJsonObject {
                put("runId", run); put("arm", arm); put("fixtureId", fixture.fixtureId); put("turn", if (second) 2 else 1)
                put("inputIdentity", prepared.record); put("raw", response); put("extracted", extracted?.let(::JsonPrimitive) ?: JsonNull)
                put("admission", acceptance?.javaClass?.simpleName ?: "Invalid"); put("admitted", admitted?.let(::JsonPrimitive) ?: JsonNull)
                put("persistedInTestSurvey", persisted); put("remainingFollowups", prepared.survey.remainingFollowups("Q13"))
                put("requestBoundaryMs", elapsed); put("nativeTerminal", finished?.terminalStatus ?: "UNCONFIRMED")
                put("runtimeError", (attempt.exceptionOrNull()?.message ?: finished?.error)?.let(::JsonPrimitive) ?: JsonNull)
                put("repositoryRequestId", finished?.requestId?.let(::JsonPrimitive) ?: JsonNull)
                put("nativeRunId", finished?.liteRtRunId?.let(::JsonPrimitive) ?: JsonNull)
                put("sdkPromptSha256", send.captures.singleOrNull()?.get("sdkPromptSha256") ?: JsonNull)
            }
            FileOutputStream(output, true).use { it.write((record.toString()+"\n").toByteArray()); it.fd.sync() }
            attempt.getOrThrow()
            if (second && persisted) {
                check(prepared.survey.remainingFollowups("Q13") == 0)
                check(!prepared.survey.addFollowupQuestion("Q13", "Swali la tatu?"))
                check(SurveyAiPolicy.evaluateAdmission(TargetedFollowupInputs.frozenEval, false, null, 0, requiredComponentIds = listOf("allocation_decision_criterion")).decision == SurveyAiDecision.LIMIT_REACHED)
            }
        }
    }
}
