package com.negi.survey.screens

import android.os.SystemClock
import android.util.Log
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.negi.survey.*
import com.negi.survey.slm.*
import com.negi.survey.vm.*
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.runner.RunWith

/** Assessment-only real requests through the existing repository gate and strict terminal cleanup. */
@RunWith(AndroidJUnit4::class)
class ComponentAssessmentInstrumentationTest : AiViewModelSurveyBase() {
    private fun language() = FixtureLanguage.resolve(
        InstrumentationRegistry.getArguments().getString("configAsset"),
        InstrumentationRegistry.getArguments().getString("FIXTURE_LANGUAGE"),
    )
    override fun configAssetName(): String = language().configAsset
    override fun slmConfigAssetName(): String? = null
    override fun strictMethodSupported(methodName: String?): Boolean = methodName == "assessment_only"

    @Test fun assessment_only() = runBlocking {
        check(strictRuntime) { "Assessment experiments require strict GPU mode." }
        val args = InstrumentationRegistry.getArguments()
        val arm = checkNotNull(args.getString("COMPONENT_ARM"))
        check(arm in setOf("A1", "A2", "A3"))
        val evidenceExperiment = args.getString("EVIDENCE_EXPERIMENT") == "true"
        val outputCap = if (evidenceExperiment) 256 else 64
        check(!evidenceExperiment || arm in setOf("A1", "A3"))
        val directory = if (evidenceExperiment) "evidence_assessment_step4b" else "component_assessment_step3ab"
        val runId = checkNotNull(args.getString("RESULT_RUN_ID"))
        check(runId.matches(Regex("[a-zA-Z0-9_-]+")))
        val fixtures = selectFixtures(if (evidenceExperiment) EvidenceAssessmentFixtures.fixtures(language()) else ComponentAssessmentFixtures.fixtures(language()), args.getString("FIXTURE_IDS"), null,
            fixtureId = { it.fixtureId }, nodeId = { it.nodeId })
        val output = File(appCtx.filesDir, "$directory/$runId.ndjson")
        check(!output.exists()) { "Never replay an evidence run ID." }
        output.parentFile!!.mkdirs()
        val manifest = Json.parseToJsonElement(File(appCtx.filesDir, "$directory/input-manifest.json").readText()).jsonArray
        ComponentAssessmentSendCapture(File(appCtx.filesDir, "$directory/$runId-send.ndjson"), true).use { send ->
        for (fixture in fixtures) {
            val node = config.graph.nodes.single { it.id == fixture.nodeId }
            val ids = node.requiredComponentCatalog.map { it.id }
            val expected = ComponentAssessmentFixtures.expectedStatuses(fixture, ids)
            val prepared = ComponentAssessmentInputs.prepare(appCtx, config, language(), fixture, arm, repo, model, outputCap)
            val approved = manifest.map { it.jsonObject }.single { it["arm"]!!.jsonPrimitive.content == arm && it["language"]!!.jsonPrimitive.content == language().code && it["fixtureId"]!!.jsonPrimitive.content == fixture.fixtureId }
            ComponentAssessmentInputs.validate(prepared.record, approved)
            val question = prepared.record.getValue("question").jsonPrimitive.content
            val prompt = prepared.prompt
            val format = prepared.format
            val sampling = prepared.sampling
            val beforeCaptures = send.captures.size
            send.approved = approved
            val terminal = CompletableDeferred<RepositoryTraceEvent.Finished>()
            val raw = StringBuilder()
            val trace = RepositoryTraceContext(runId, fixture.nodeId, PromptPhase.EVAL) {
                if (it is RepositoryTraceEvent.Finished) terminal.complete(it)
            }
            val generation = checkNotNull(LiteRtLM.generationAtSessionSafepoint(model))
            val start = SystemClock.elapsedRealtime()
            Log.i("ComponentAssessment", "COMPONENT_BEGIN arm=$arm fixture=${fixture.fixtureId} schema=${format.schema}")
            val attempt = runCatching {
                strictSession.checked("component-request arm=$arm fixture=${fixture.fixtureId}") {
                    withTimeout(60_000L) {
                        repo.request(prompt, trace, sampling, format).collect { raw.append(it) }
                        val finished = terminal.await()
                        check(send.captures.size == beforeCaptures + 1) { "Exactly one guarded SDK send is required." }
                        strictSession.confirmTerminal(finished.terminalStatus, finished.error) {
                            check(LiteRtLM.generationAtSessionSafepoint(model)?.runtimeIdentity === generation.runtimeIdentity) {
                                "Unexpected Engine replacement during assessment."
                            }
                        }
                        finished
                    }
                }
            }
            val elapsed = SystemClock.elapsedRealtime() - start
            val finished = attempt.getOrNull()
            val response = finished?.rawResponse ?: raw.toString()
            val parsed = if (arm == "A3") EvidenceAssessmentContract.parse(response, ids, fixture.answer)
                else if (arm == "A2") ComponentAssessmentContract.parse(response, ids) else null
            val admission = if (arm == "A1") SurveyAiPolicy.evaluateAdmission(response, false, finished?.error ?: attempt.exceptionOrNull()?.message,
                2, requiredComponentIds = ids) else null
            val decision = parsed?.decision?.name ?: admission!!.decision.name
            val observed = when {
                parsed?.valid == true -> ids.associateWith { id -> when (id) {
                    in parsed.supplied -> "supplied"; in parsed.missing -> "missing"; else -> "ambiguous"
                } }
                admission != null && admission.decision != SurveyAiDecision.FAILURE -> ids.associateWith { if (it in admission.missingPoints) "missing" else "supplied" }
                else -> emptyMap()
            }
            val result = buildJsonObject {
                put("runId", runId); put("arm", arm); put("language", language().code)
                put("fixtureId", fixture.fixtureId); put("nodeId", fixture.nodeId)
                put("question", question); put("answer", fixture.answer); put("answeredContext", "")
                put("prompt", prompt); put("promptSha256", sha256(prompt)); put("schema", Json.parseToJsonElement(format.schema))
                put("inputIdentity", prepared.record)
                put("submittedPromptSha256", send.captures.lastOrNull()?.get("sdkPromptSha256") ?: JsonNull)
                put("raw", response); put("requestBoundaryMs", elapsed)
                put("nativeTerminal", finished?.terminalStatus ?: "UNCONFIRMED"); put("runtimeError", attempt.exceptionOrNull()?.message?.let(::JsonPrimitive) ?: JsonNull)
                put("repositoryRequestId", finished?.requestId?.let(::JsonPrimitive) ?: JsonNull)
                put("nativeRunId", finished?.liteRtRunId?.let(::JsonPrimitive) ?: JsonNull)
                put("productionAdmission", admission?.decision?.name?.let(::JsonPrimitive) ?: JsonNull)
                put("experimentalAssessmentDecision", parsed?.decision?.name?.let(::JsonPrimitive) ?: JsonNull)
                put("experimentalAssessmentValid", parsed?.valid?.let(::JsonPrimitive) ?: JsonNull)
                put("assessmentError", parsed?.error?.let(::JsonPrimitive) ?: JsonNull)
                put("declaredSchemaCompliant", if (arm == "A3") JsonPrimitive(EvidenceAssessmentContract.parse(response, ids, fixture.answer, validateEvidence = false).valid) else if (parsed != null) JsonPrimitive(parsed.valid) else ConstrainedEvalContract.measure(response, ids).getValue("schemaCompliant"))
                put("rawContractCompliant", if (arm == "A1") ConstrainedEvalContract.measure(response, ids).getValue("rawContractCompliant") else JsonNull)
                put("schemaComplianceMethod", if (arm != "A1") "Strict application validator of declared finite object/status schema, additionally rejecting duplicate keys; not independent native keyword proof." else "Existing independent EVAL metric validator")
                put("componentStatusSource", if (arm != "A1") "Explicit model statuses" else "Inferred from admitted missing_points; A1 has no separate ambiguous status")
                putJsonObject("observedStatuses") { observed.forEach { (id, status) -> put(id, status) } }
                putJsonObject("expectedStatuses") { expected.forEach { (id, statuses) -> put(id, JsonArray(statuses.map(::JsonPrimitive))) } }
                put("expectedDecision", fixture.expectedDecision.name); put("decisionAgreement", decision == fixture.expectedDecision.name)
                put("exactComponentCorrect", observed.size == ids.size && ids.all { observed[it] in expected.getValue(it) })
                put("incorrectSupplied", JsonArray(ids.filter { observed[it] == "supplied" && "supplied" !in expected.getValue(it) }.map(::JsonPrimitive)))
                put("missing", JsonArray((parsed?.missing ?: admission?.missingPoints?.toSet().orEmpty()).map(::JsonPrimitive)))
                put("ambiguous", JsonArray(parsed?.ambiguous.orEmpty().map(::JsonPrimitive)))
                put("unresolved", JsonArray((parsed?.unresolved ?: admission?.missingPoints?.toSet().orEmpty()).map(::JsonPrimitive)))
                put("falseAchieved", decision == "ACHIEVED" && fixture.expectedDecision == SurveyAiDecision.GENERATE)
                put("unnecessaryGenerate", decision == "GENERATE" && fixture.expectedDecision == SurveyAiDecision.ACHIEVED)
                putJsonObject("effective") {
                    put("configAsset", configAssetName()); put("strictGpu", strictRuntime)
                    put("topK", model.getIntConfigValue(ConfigKey.TOP_K, -1)); put("topP", model.getFloatConfigValue(ConfigKey.TOP_P, -1f))
                    put("temperature", sampling?.temperature ?: model.getFloatConfigValue(ConfigKey.TEMPERATURE, -1f))
                    put("engineMaxTokens", model.getIntConfigValue(ConfigKey.MAX_TOKENS, -1))
                    put("requestOutputTokenCap", outputCap)
                }
                put("outputCharacters", response.codePointCount(0, response.length))
                put("outputUtf8Bytes", response.toByteArray(Charsets.UTF_8).size)
                put("outputTokenCount", JsonNull)
            }
            FileOutputStream(output, true).use { it.write((result.toString() + "\n").toByteArray()); it.fd.sync() }
            Log.i("ComponentAssessment", "COMPONENT_RECORDED arm=$arm fixture=${fixture.fixtureId} decision=$decision boundaryMs=$elapsed")
            send.approved = null
            attempt.getOrThrow()
        }
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
