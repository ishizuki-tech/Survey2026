package com.negi.survey

import android.text.Spanned
import android.text.style.TtsSpan
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.test.platform.app.InstrumentationRegistry
import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.net.SurveyBranchStateStore
import com.negi.survey.net.SurveyExportJsonBuilder
import com.negi.survey.net.V2ArtifactStore
import com.negi.survey.screens.SpeechController
import com.negi.survey.slm.Repository
import com.negi.survey.slm.RepositoryTraceContext
import com.negi.survey.ui.theme.SurveyNavTheme
import com.negi.survey.vm.*
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

/** Host wiring with deterministic speech and repository; never loads a native model. */
class QuestionnaireInputInstrumentationTest {
    @get:Rule val rule = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val speech = FakeSpeech()
    private lateinit var survey: SurveyViewModel
    private lateinit var backDispatcher: OnBackPressedDispatcher
    private var mounted by mutableStateOf(true)
    private var requests = 0
    private var lastSnack: String? = null
    private val spoken = mutableListOf<String>()
    private val speaker = mockk<TtsController>(relaxed = true).also {
        every { it.isReady } returns MutableStateFlow(true)
        every { it.isSpeaking } returns MutableStateFlow(false)
        every { it.errorMessage } returns MutableStateFlow<String?>(null)
        every { it.speak(any(), any()) } answers { spoken += firstArg<String>() }
    }
    private fun host(asset: String, nodeId: String, granted: Boolean = true, silent: Boolean = false,
                     branches: SurveyBranchStateStore? = null) {
        val config = SurveyConfigLoader.fromAssetsStrictValidated(context, asset)
        val stack = NavBackStack<NavKey>(FlowHome)
        survey = SurveyViewModel(stack, config, branchStateStore = branches).apply { goto(nodeId) }
        val ai = AiViewModel(object : Repository {
            override fun buildPrompt(userPrompt: String) = userPrompt
            override suspend fun request(prompt: String, traceContext: RepositoryTraceContext?) =
                flowOf("unexpected inference").also { requests++ }
        })
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = speaker as T
        }
        rule.setContent {
            if (branches != null) LaunchedEffect(survey) {
                survey.events.collect { event -> if (event is UiEvent.Snack) lastSnack = event.message }
            }
            if (!mounted) return@setContent
            backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            SurveyNavTheme {
                SurveyNavHost(
                    vmSurvey = survey, vmAI = ai, backStack = stack,
                    ttsMeta = config.tts.copy(engine = null, requireEngine = false, requireOfflineVoice = false),
                    speechControllerOverride = speech, ttsFactoryOverride = factory,
                    microphonePermission = MicrophonePermissionState(granted, { granted }, {}, {}),
                    sessionTtsDisabled = silent,
                    onResolveUploadStatusDetails = { error("Unused") }, onClearCompletedSurveys = {},
                )
            }
        }
        rule.waitForIdle()
    }

    private fun dictation(asset: String) {
        host(asset, "Q04")
        for (id in listOf("Q04", "Q05")) {
            rule.onNodeWithText("Record answer").performScrollTo().performClick()
            rule.runOnIdle {
                assertEquals(id, speech.recordingPrompt?.questionId)
                assertEquals(RecordingPrompt.Kind.ORIGINAL, speech.recordingPrompt?.kind)
            }
            rule.onNodeWithText("Next").assertIsNotEnabled()
            rule.onNodeWithText("Stop recording").performClick()
            rule.onNodeWithText("Transcribing…").assertIsNotEnabled()
            rule.runOnIdle { speech.complete("Mahindi, kunde, maharagwe; ng'ombe na kuku.") }
            rule.waitForIdle()
            rule.runOnIdle { assertEquals("Mahindi, kunde, maharagwe; ng'ombe na kuku.", survey.getAnswer(id)) }
            rule.onNode(hasSetTextAction()).performTextReplacement("Typed correction: all names retained.")
            rule.onNodeWithText("Next").performScrollTo().performClick()
        }
        rule.runOnIdle {
            assertEquals(0, requests)
            assertTrue(survey.followups.value.isEmpty())
            assertTrue(survey.aiReasons.value.isEmpty())
            assertEquals("Typed correction: all names retained.", survey.getAnswer("Q04"))
            assertEquals("Typed correction: all names retained.", survey.getAnswer("Q05"))
        }
    }
    @Test fun englishCropsAndLivestockUseDictationWithoutInference() = dictation("survey_config10.yaml")
    @Test fun swahiliCropsAndLivestockUseDictationWithoutInference() = dictation("survey_config_sw_10.yaml")

    @Test fun deniedMicrophoneStillPermitsTypedCompletionAndSessionSilence() {
        host("survey_config10.yaml", "Q04", granted = false, silent = true)
        rule.onNodeWithText("Record answer").performScrollTo().assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextReplacement("Maize and beans")
        rule.onNodeWithText("Next").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals("Q05", survey.currentNodeId)
            assertEquals("Maize and beans", survey.getAnswer("Q04"))
            assertEquals(0, speech.starts)
            assertEquals(0, requests)
            assertTrue(spoken.isEmpty())
        }
    }

    @Test fun actionsImmediatelyAfterProducerIdleCannotBeatTranscriptAdmission() {
        host("survey_config10.yaml", "Q04")
        // Capture real action callbacks before recording. Invoking them directly avoids
        // performClick/performTextReplacement waiting for the admission effect to become idle.
        val next = checkNotNull(rule.onNodeWithText("Next").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val back = checkNotNull(rule.onNodeWithText("Back").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val edit = checkNotNull(rule.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsActions.SetText].action)
        val record = checkNotNull(rule.onNodeWithText("Record answer").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.onNodeWithText("Record answer").performScrollTo().performClick()
        rule.onNodeWithText("Stop recording").performClick()
        rule.runOnIdle {
            val owner = checkNotNull(survey.pendingTextTranscript.value)
            speech.complete("Completed result")
            // All actions run in this same main-thread call, before LaunchedEffect can admit.
            next()
            back()
            edit(AnnotatedString("Premature edit"))
            record()
            backDispatcher.onBackPressed()
            assertSame(owner, survey.pendingTextTranscript.value)
            assertEquals("Q04", survey.currentNodeId)
            assertEquals("", survey.getAnswer("Q04"))
            assertEquals(1, speech.starts)
            assertEquals("Completed result", speech.partialText.value)
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertNull(survey.pendingTextTranscript.value)
            assertEquals("Completed result", survey.getAnswer("Q04"))
        }
        rule.onNode(hasSetTextAction()).performTextReplacement("Edit after admission")
        rule.onNodeWithText("Next").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Edit after admission", survey.getAnswer("Q04")) }
    }

    @Test fun pendingAdmissionSurvivesHostCompositionRecreation() {
        host("survey_config_sw_10.yaml", "Q04")
        rule.onNodeWithText("Record answer").performScrollTo().performClick()
        rule.onNodeWithText("Stop recording").performClick()
        val owner = rule.runOnIdle { checkNotNull(survey.pendingTextTranscript.value) }
        rule.runOnIdle { mounted = false }
        rule.waitForIdle()
        rule.runOnIdle {
            speech.complete("Mahindi na maharagwe")
            assertSame(owner, survey.pendingTextTranscript.value)
            survey.advanceToNext()
            assertEquals("Q04", survey.currentNodeId)
            mounted = true
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertNull(survey.pendingTextTranscript.value)
            assertEquals("Mahindi na maharagwe", survey.getAnswer("Q04"))
        }
    }

    @Test fun failedStartAndCancelledTranscriptionDoNotLeaveInputLocked() {
        host("survey_config10.yaml", "Q04")
        rule.onNode(hasSetTextAction()).performTextReplacement("Typed fallback")
        rule.runOnIdle { speech.failStart = true }
        rule.onNodeWithText("Record answer").performScrollTo().performClick()
        rule.runOnIdle {
            assertNull(survey.pendingTextTranscript.value)
            assertFalse(survey.navigationLocked())
            speech.failStart = false
        }
        rule.onNodeWithText("Record answer").performClick()
        // System Back can still stop active capture, but cannot leave the pending question.
        rule.runOnIdle { backDispatcher.onBackPressed() }
        rule.runOnIdle {
            assertFalse(speech.isRecording.value)
            assertTrue(speech.isTranscribing.value)
            assertEquals("Q04", survey.currentNodeId)
            speech.errorMessage.value = "Cancelled"
            speech.complete("Do not admit this partial result")
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertNull(survey.pendingTextTranscript.value)
            assertFalse(survey.navigationLocked())
            assertEquals("Typed fallback", survey.getAnswer("Q04"))
        }
        rule.onNodeWithText("Next").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Q05", survey.currentNodeId) }
    }

    @Test fun englishQuestionnaireOmitsNotesWithoutChangingControlsOrPlayback() = questionnaireWithoutNotes("survey_config10.yaml")

    @Test fun swahiliQuestionnaireOmitsNotesWithoutChangingControlsOrPlayback() = questionnaireWithoutNotes("survey_config_sw_10.yaml")

    private fun assertQuestionWithoutNotes() {
        val node = rule.runOnIdle { survey.currentNode.value }
        rule.waitUntil { rule.onAllNodesWithText(node.question).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(node.question).performScrollTo().assertIsDisplayed()
        for (fragment in listOf("INTERVIEWER", "ask the respondent politely", "Andika umri", "Record respondent's age", "Andika idadi", "Record the exact number of years", "Kama ndiyo", "Kama hapana", "CONTINUE TO QUESTION 7")) {
            rule.onAllNodes(hasText(fragment, substring = true)).assertCountEquals(0)
        }
        rule.runOnIdle { assertEquals("", node.interviewerInstruction) }
        if (node.id in setOf("Q01", "Q02")) {
            rule.onNodeWithText("🔊").assertDoesNotExist()
            rule.runOnIdle { assertTrue(spoken.isEmpty()) }
        } else {
            rule.waitUntil { spoken.contains(node.question) }
            val before = rule.runOnIdle { spoken.count { it == node.question } }
            rule.onNodeWithText("🔊").performScrollTo().performClick()
            rule.runOnIdle { assertEquals(before + 1, spoken.count { it == node.question }) }
        }
    }

    private fun questionnaireWithoutNotes(asset: String) {
        host(asset, "Q01")
        assertQuestionWithoutNotes()
        rule.onNodeWithText("Githunguri – Githunguri").performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithText("Next").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Q02", survey.currentNodeId) }
        assertQuestionWithoutNotes()
        val gender = rule.runOnIdle { survey.currentNode.value.options.first() }
        rule.onNodeWithText(gender).performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithText("Next").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Q03", survey.currentNodeId) }
        assertQuestionWithoutNotes()
        rule.onNode(hasSetTextAction()).performScrollTo().assertIsDisplayed().performTextReplacement("35")
        rule.onNodeWithText("Next").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Q04", survey.currentNodeId); assertEquals("35", survey.getAnswer("Q03")) }
        rule.runOnIdle { survey.goto("Q03") }
        val refusal = rule.runOnIdle { survey.currentNode.value.specialOptions.single() }
        rule.waitUntil { rule.onAllNodesWithText(refusal).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(refusal).performScrollTo().performClick()
        rule.onNodeWithText("Next").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Q04", survey.currentNodeId); assertEquals(refusal, survey.getAnswer("Q03")) }

        rule.runOnIdle { survey.goto("Q06") }
        assertQuestionWithoutNotes()
        rule.onNode(hasSetTextAction()).performScrollTo().assertIsDisplayed().performTextReplacement("3")
        rule.onNodeWithText("Next").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Q07", survey.currentNodeId) }

        rule.runOnIdle { survey.goto("Q14a") }
        assertQuestionWithoutNotes()
        val choices = rule.runOnIdle { survey.currentNode.value.options }
        rule.onNodeWithText(choices.first()).performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithText("Next").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Q14b", survey.currentNodeId) }
        rule.runOnIdle { survey.goto("Q14a") }
        rule.waitUntil { rule.onAllNodesWithText(choices.last()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(choices.last()).performScrollTo().performClick()
        rule.onNodeWithText("Next").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Q15", survey.currentNodeId); assertEquals(0, requests) }
    }

    @Test fun categoryCanBeSkippedOrSelectedWithoutADefault() {
        host("survey_config_sw_10.yaml", "RespondentCategory")
        rule.onNodeWithText("Farmer").assertIsNotSelected()
        rule.onNodeWithText("Agrodealer").assertIsNotSelected()
        rule.onNodeWithText("Next").performClick()
        rule.onNodeWithText("Back").performClick()
        rule.onNodeWithText("Agrodealer").performClick()
        rule.onNodeWithText("Next").performClick()
        rule.runOnIdle { assertEquals("Agrodealer", survey.getAnswer("RespondentCategory")) }
    }

    @Test fun englishNumericScreeningCommitsAndRetriesWithoutAbandonedExports() = numericScreening("survey_config10.yaml", "Prefer not to say")

    @Test fun swahiliNumericScreeningCommitsAndRetriesWithoutAbandonedExports() = numericScreening("survey_config_sw_10.yaml", "Sipendi kusema")

    private fun numericScreening(asset: String, refusal: String) {
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "q6-branches-").toFile()
        val fail = AtomicBoolean(false)
        val branches = SurveyBranchStateStore(directory) { target, text ->
            if (fail.get()) throw IOException("Synthetic branch persistence failure")
            V2ArtifactStore.writeAtomically(target, text)
        }
        try {
            host(asset, "Q06", branches = branches)
            rule.onNode(hasSetTextAction()).performTextReplacement("3")
            rule.onNodeWithText("Next").performScrollTo().performClick()
            rule.waitUntil { survey.currentNodeId == "Q07" }
            rule.runOnIdle { survey.setAnswer("Retain eligible answer", "Q07") }
            rule.onNodeWithText("Back").performScrollTo().performClick()
            waitForNumberInput()
            rule.onNode(hasSetTextAction()).performTextReplacement("2")
            rule.runOnIdle { assertEquals("3", survey.getAnswer("Q06")) }
            rule.onNode(hasSetTextAction()).performTextReplacement("20")
            rule.onNodeWithText("Next").performScrollTo().performClick()
            rule.waitUntil { survey.currentNodeId == "Q07" }
            rule.runOnIdle { assertEquals("Retain eligible answer", survey.getAnswer("Q07")) }
            for (answer in listOf("2", refusal)) {
                rule.runOnIdle { survey.goto("Q06") }
                waitForNumberInput()
                if (answer == "2") rule.onNode(hasSetTextAction()).performTextReplacement(answer)
                else rule.onNodeWithText(refusal).performScrollTo().performClick()
                fail.set(true)
                rule.runOnIdle { lastSnack = null }
                rule.onNodeWithText("Next").performScrollTo().performClick()
                rule.waitUntil { lastSnack?.contains("Could not save") == true }
                rule.runOnIdle {
                    assertEquals("Q06", survey.currentNodeId)
                    assertTrue(survey.navigationLocked())
                    assertEquals("Retain eligible answer", survey.getAnswer("Q07"))
                    assertThrows(IllegalStateException::class.java) { survey.createFinalizationSnapshot() }
                }
                fail.set(false)
                rule.onNodeWithText("Next").performScrollTo().performClick()
                rule.waitUntil { survey.currentNodeId == "Done" }
                rule.runOnIdle {
                    assertEquals(answer, survey.getAnswer("Q06"))
                    val json = SurveyExportJsonBuilder.build(survey.createFinalizationSnapshot(SurveyCompletionStatus.INCOMPLETE), "synthetic")
                    assertFalse(json, json.contains("Q07"))
                    survey.goto("Q06")
                }
                waitForNumberInput()
                rule.onNode(hasSetTextAction()).performTextReplacement("3")
                rule.onNodeWithText("Next").performScrollTo().performClick()
                rule.waitUntil { survey.currentNodeId == "Q07" }
                rule.runOnIdle {
                    assertEquals("", survey.getAnswer("Q07"))
                    survey.setAnswer("Retain eligible answer", "Q07")
                }
            }
            rule.runOnIdle { assertEquals(0, requests) }
        } finally { directory.deleteRecursively() }
    }

    private fun waitForNumberInput() = rule.waitUntil {
        survey.currentNodeId == "Q06" && rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1
    }

    @Test fun introductionSpeechMarksTelephoneOnlyInBothLanguagesAndPlaybackPaths() {
        for (asset in listOf("survey_config10.yaml", "survey_config_sw_10.yaml")) {
            val intro = SurveyConfigLoader.fromAssetsStrictValidated(context, asset).graph.nodes.single { it.id == "Q00" }.question
            for (id in listOf("Q00", "sid=x|nid=Q00|visit=1|followup=null")) {
                val speechInput = questionSpeechInput(intro, id) as Spanned
                assertEquals(intro, speechInput.toString())
                val span = speechInput.getSpans(0, speechInput.length, TtsSpan::class.java).single()
                assertEquals(TtsSpan.TYPE_TELEPHONE, span.type)
                assertEquals("254", span.args.getString(TtsSpan.ARG_COUNTRY_CODE))
                assertEquals("724 740 197", span.args.getString(TtsSpan.ARG_NUMBER_PARTS))
                assertEquals("+254 724 740 197", speechInput.subSequence(speechInput.getSpanStart(span), speechInput.getSpanEnd(span)).toString())
            }
            assertTrue(questionSpeechInput(intro, "Q03") is String)
        }
    }

    private class FakeSpeech : SpeechController {
        override val isRecording = MutableStateFlow(false)
        override val isTranscribing = MutableStateFlow(false)
        override val partialText = MutableStateFlow("")
        override val errorMessage = MutableStateFlow<String?>(null)
        override var recordingPrompt: RecordingPrompt? = null
        var starts = 0
        var failStart = false
        override fun startRecording() = error("A frozen prompt is required")
        override fun startRecording(prompt: RecordingPrompt) {
            starts++
            if (failStart) {
                errorMessage.value = "Could not start the microphone"
                return
            }
            recordingPrompt = prompt
            partialText.value = ""
            errorMessage.value = null
            isRecording.value = true
        }
        override fun stopRecording() {
            isTranscribing.value = true
            isRecording.value = false
        }
        fun complete(text: String) {
            partialText.value = text
            isTranscribing.value = false
        }
    }
}
