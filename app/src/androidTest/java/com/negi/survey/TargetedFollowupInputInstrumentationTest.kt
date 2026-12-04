package com.negi.survey

import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.*
import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.slm.*
import com.negi.survey.vm.*
import io.mockk.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Reuses the verified repository and SDK-send dry-run infrastructure without native inference. */
class TargetedFollowupInputInstrumentationTest {
    @Test fun planned_inputs_and_admission() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val run = checkNotNull(args.getString("FOLLOWUP_PREFLIGHT_RUN_ID"))
        check(run.matches(Regex("[a-zA-Z0-9_-]+")))
        val directory = File(context.filesDir, TargetedFollowupInputs.directory).apply { mkdirs() }
        val output = File(directory, "$run-send.ndjson"); check(!output.exists())
        val manifest = mutableListOf<JsonObject>()
        val repositories = mutableListOf<LiteRtRepository>()
        var submitted = 0
        mockkObject(SLM)
        try {
            coEvery { SLM.initializeIfNeeded(any(), any(), any(), any(), any(), any(), any(), any(), any()) } just Runs
            coEvery { SLM.resetConversationAndWait(any(), any(), any(), any(), any()) } just Runs
            ComponentAssessmentSendCapture(output, false).use { send ->
                val constructor = Conversation::class.java.declaredConstructors.single { it.parameterTypes.size == 4 }.apply { isAccessible = true }
                val conversation = constructor.newInstance(0L, mockk<ToolManager>(), true, true) as Conversation
                send.attach(conversation)
                every { SLM.runInference(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
                    check(arg<ExperimentalEvalFormat?>(8) == null)
                    conversation.sendMessageAsync(arg<String>(1), mockk<MessageCallback>(), maxOutputToken = 64, responseFormat = null)
                    submitted++; arg<(Long) -> Unit>(7)(submitted.toLong())
                    arg<ResultListener>(2)("Kigezo gani?", true); arg<CleanUpListener>(3)()
                }
                val config = SurveyConfigLoader.fromAssetsStrictValidated(context, "survey_config_sw_10.yaml")
                val repo = LiteRtRepository(Model("fake-input-capture", "/no-model"), config, context); repositories += repo
                val second = args.getString("FOLLOWUP_SECOND_TURN") == "true"
                for (fixture in TargetedFollowupInputs.fixtures) for (arm in listOf("F0", "F1")) {
                    val first = if (!second) null else {
                        val result = File(directory, "${arm}_${fixture.fixtureId}_first.ndjson")
                        val row = Json.parseToJsonElement(result.readLines().single()).jsonObject
                        check(row.getValue("nativeTerminal").jsonPrimitive.content == "native-terminated")
                        check(row.getValue("admitted").jsonPrimitive.content.isNotBlank())
                        row.getValue("admitted").jsonPrimitive.content
                    }
                    val prepared = TargetedFollowupInputs.prepare(context, config, fixture, arm, repo, first = first)
                    val approved = prepared.record
                    val before = submitted
                    val mutants = listOf("question", "answer", "answeredContext", "missingComponent", "missingDescription", "prompt", "effective", "schema", "frozenEval").map { JsonObject(approved + (it to JsonPrimitive("INVALID"))) }
                    mutants.forEach { assertThrows(IllegalStateException::class.java) { ComponentAssessmentInputs.validate(it, approved) } }
                    assertEquals(before, submitted)
                    send.approved = approved
                    assertThrows(IllegalStateException::class.java) { conversation.sendMessageAsync("wrong SDK input", mockk<MessageCallback>(), maxOutputToken = 64) }
                    val terminal = CompletableDeferred<RepositoryTraceEvent.Finished>()
                    val trace = RepositoryTraceContext(run, "Q13", PromptPhase.FOLLOWUP) { if (it is RepositoryTraceEvent.Finished) terminal.complete(it) }
                    withTimeout(10_000) {
                        repo.request(prepared.prompt, trace, prepared.sampling).collect()
                        assertEquals("native-terminated", terminal.await().terminalStatus)
                    }
                    assertEquals(before + 1, submitted)
                    assertEquals(approved["promptSha256"], send.captures.last()["sdkPromptSha256"])
                    manifest += approved
                    // These questions exercise only deterministic admission and capacity, never model quality.
                    val survey = prepared.survey
                    val existing = survey.followups.value["Q13"].orEmpty().map { it.question }
                    val boundaryQuestion = "Ni msingi upi unaokuongoza?"
                    assertTrue(SurveyAiPolicy.classifyQuestion(boundaryQuestion, false, null, emptyList()) is FollowupAcceptance.Accepted)
                    assertEquals(FollowupAcceptance.Duplicate, SurveyAiPolicy.classifyQuestion(boundaryQuestion, false, null, listOf(boundaryQuestion)))
                    if (existing.isEmpty()) assertTrue(survey.addFollowupQuestion("Q13", "Unaamua kwa sababu gani?"))
                    assertTrue(survey.addFollowupQuestion("Q13", boundaryQuestion))
                    assertEquals(0, survey.remainingFollowups("Q13"))
                    assertFalse(survey.addFollowupQuestion("Q13", "Swali la tatu?"))
                    assertEquals(SurveyAiDecision.LIMIT_REACHED, SurveyAiPolicy.evaluateAdmission(TargetedFollowupInputs.frozenEval, false, null, survey.remainingFollowups("Q13"), requiredComponentIds = listOf("allocation_decision_criterion")).decision)
                }
                assertEquals(4, submitted)
            }
            File(directory, if (args.getString("FOLLOWUP_SECOND_TURN") == "true") "second-input-manifest.json" else "input-manifest.json").writeText(JsonArray(manifest).toString()+"\n")
            println("FOLLOWUP_INPUT_GATE requests=4 invalidMetadata=36 invalidSdk=4 duplicateAndLimit=PASS nativeInferences=0")
        } finally {
            repositories.forEach { repo ->
                val field = LiteRtRepository::class.java.getDeclaredField("repoScope").apply { isAccessible = true }
                withTimeout(5_000) { (field.get(repo) as CoroutineScope).coroutineContext.job.cancelAndJoin() }
            }
            unmockkObject(SLM)
        }
    }
}
