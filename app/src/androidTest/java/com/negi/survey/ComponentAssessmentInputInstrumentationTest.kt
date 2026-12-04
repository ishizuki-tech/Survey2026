package com.negi.survey

import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.*
import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.slm.*
import io.mockk.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Executes real repository serialization and the guarded SDK boundary with a fake provider, no Engine. */
class ComponentAssessmentInputInstrumentationTest {
    @Test fun full_matrix_and_invalid_inputs_are_checked_before_native_submission() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val run = InstrumentationRegistry.getArguments().getString("COMPONENT_PREFLIGHT_RUN_ID") ?: "preflight1"
        check(run.matches(Regex("[a-zA-Z0-9_-]+")))
        val semanticExperiment = InstrumentationRegistry.getArguments().getString("ANIMALS_SEMANTIC_EXPERIMENT") == "true"
        val directory = if (semanticExperiment) "semantic_contract_step5a" else "component_assessment_step3ab"
        val count = if (semanticExperiment) 8 else 24
        val output = File(context.filesDir, "$directory/$run-send.ndjson")
        check(!output.exists())
        val manifest = mutableListOf<JsonObject>()
        val repositories = mutableListOf<LiteRtRepository>()
        var submitted = 0
        mockkObject(SLM)
        try {
            coEvery { SLM.initializeIfNeeded(any(), any(), any(), any(), any(), any(), any(), any(), any()) } just Runs
            coEvery { SLM.resetConversationAndWait(any(), any(), any(), any(), any()) } just Runs
            ComponentAssessmentSendCapture(output, false).use { send ->
                // The SDK constructor only stores these fields. No Engine/Conversation native handle is allocated.
                val constructor = Conversation::class.java.declaredConstructors.single { it.parameterTypes.size == 4 }
                constructor.isAccessible = true
                val conversation = constructor.newInstance(0L, mockk<ToolManager>(), true, true) as Conversation
                send.attach(conversation)
                every { SLM.runInference(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
                    conversation.sendMessageAsync(arg<String>(1), mockk<MessageCallback>(), maxOutputToken = 64,
                        responseFormat = arg<ExperimentalEvalFormat?>(8)?.toResponseFormat())
                    submitted++
                    arg<(Long) -> Unit>(7)(submitted.toLong())
                    arg<ResultListener>(2)("{}", true)
                    arg<CleanUpListener>(3)()
                }
                for (language in FixtureLanguage.entries) {
                    val config = SurveyConfigLoader.fromAssetsStrictValidated(context, language.configAsset)
                    val repo = LiteRtRepository(Model("fake-input-capture", "/no-model"), config, context)
                    repositories += repo
                    for (fixture in if (semanticExperiment) AnimalsSemanticCandidate.fixtures(language) else ComponentAssessmentFixtures.fixtures(language))
                        for (arm in if (semanticExperiment) listOf("B0", "B1") else listOf("A1", "A2")) {
                        val prepared = ComponentAssessmentInputs.prepare(context, config, language, fixture, arm, repo)
                        val approved = prepared.record
                        suspend fun submit(actual: JsonObject) {
                            ComponentAssessmentInputs.validate(actual, approved)
                            send.approved = approved
                            val terminal = CompletableDeferred<RepositoryTraceEvent.Finished>()
                            val trace = RepositoryTraceContext("dry-run", fixture.nodeId, PromptPhase.EVAL) {
                                if (it is RepositoryTraceEvent.Finished) terminal.complete(it)
                            }
                            withTimeout(10_000) {
                                repo.request(actual.getValue("prompt").jsonPrimitive.content, trace, prepared.sampling, prepared.format).collect()
                                assertEquals("native-terminated", terminal.await().terminalStatus)
                            }
                        }
                        val before = submitted
                        val mutants = listOf(
                            approved + ("question" to JsonPrimitive("")),
                            approved + ("nodeId" to JsonPrimitive("WrongNode")),
                            approved + ("configAsset" to JsonPrimitive("wrong-language.yaml")),
                            approved + ("answer" to JsonPrimitive("stale answer")),
                            approved + ("catalog" to buildJsonObject {}),
                            approved + ("answeredContext" to JsonPrimitive("stale history")),
                            approved + ("prompt" to JsonPrimitive(prepared.prompt + " expectedStatuses benchmark leak")),
                            approved + ("effective" to buildJsonObject { put("temperature", 9) }),
                            approved + ("schema" to buildJsonObject {})
                        )
                        for (mutant in mutants) {
                            try { submit(JsonObject(mutant)); fail("Invalid request must not reach provider") }
                            catch (_: IllegalStateException) { }
                        }
                        assertEquals(before, submitted)
                        send.approved = approved
                        assertThrows(IllegalStateException::class.java) {
                            conversation.sendMessageAsync(prepared.prompt.replace(approved.getValue("question").jsonPrimitive.content, ""),
                                mockk<MessageCallback>(), maxOutputToken = 64, responseFormat = prepared.format.toResponseFormat())
                        }
                        assertEquals(before, send.captures.size)
                        submit(approved)
                        assertEquals(before + 1, submitted)
                        assertEquals(approved.getValue("promptSha256"), send.captures.last()["sdkPromptSha256"])
                        manifest += approved
                    }
                }
                assertEquals(count, submitted); assertEquals(count, send.captures.size)
            }
            for (language in FixtureLanguage.entries) {
                val pairs = manifest.filter { it["language"]!!.jsonPrimitive.content == language.code }.groupBy { it["fixtureId"] }
                for (pair in pairs.values) {
                    val a = pair[0]; val b = pair[1]
                    for (key in listOf("nodeId", "language", "configAsset", "configSha256", "question", "answer", "answeredContext", "effective", "schema")) assertEquals(key, a[key], b[key])
                    if (semanticExperiment) {
                        val old = a.getValue("catalog").jsonObject.getValue("animals").jsonPrimitive.content
                        val replacement = AnimalsSemanticCandidate.description(language)
                        assertEquals(JsonObject(a.getValue("catalog").jsonObject + ("animals" to JsonPrimitive(replacement))), b["catalog"])
                        assertEquals(a.getValue("prompt").jsonPrimitive.content.replace("\n- animals: $old", "\n- animals: $replacement"), b.getValue("prompt").jsonPrimitive.content)
                    } else assertEquals(a["catalog"], b["catalog"])
                }
            }
            val destination = File(context.filesDir, "$directory/input-manifest.json")
            destination.writeText(JsonArray(manifest).toString()+"\n")
            println("COMPONENT_INPUT_DRY_RUN requests=$count invalidMetadataRejections=${count * 9} sdkEmptyQuestionRejections=$count nativeInferences=0")
        } finally {
            for (repo in repositories) {
                val f = LiteRtRepository::class.java.getDeclaredField("repoScope").apply { isAccessible = true }
                withTimeout(5_000) { (f.get(repo) as CoroutineScope).coroutineContext.job.cancelAndJoin() }
            }
            unmockkObject(SLM)
        }
    }
}
