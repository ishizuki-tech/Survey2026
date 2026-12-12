package com.negi.survey.vm

import android.util.Log
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.negi.survey.config.SurveyConfig
import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.net.SurveyExportJsonBuilder
import io.mockk.every
import io.mockk.mockkStatic
import java.io.File
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class QuestionnaireAlignmentTest {
    private val assets = listOf("survey_config10.yaml", "survey_config_sw_10.yaml")
    private fun load(asset: String): SurveyConfig = SurveyConfigLoader.fromFileStrictValidated(
        listOf(File("src/main/assets/$asset"), File("app/src/main/assets/$asset")).first { it.isFile }.path
    )
    private fun scenario(block: (SurveyConfig, SurveyViewModel) -> Unit) = mockkStatic(Log::class) {
        every { Log.println(any(), any(), any()) } returns 0
        assets.forEach { asset ->
            val config = load(asset)
            block(config, SurveyViewModel(NavBackStack<NavKey>(FlowHome), config))
        }
    }

    @Test fun category_is_additive_optional_unselected_and_preserves_existing_metadata_exports() = scenario { config, survey ->
        val nodes = config.graph.nodes.associateBy { it.id }
        val category = nodes.getValue("RespondentCategory")
        assertEquals(listOf("Farmer", "Agrodealer"), category.options)
        assertFalse(category.answerRequired)
        assertFalse(category.readAloud)
        assertTrue(category.nextIdByAnswer.isEmpty())
        assertEquals("RespondentCategory", nodes.getValue("Pre2").nextId)
        assertEquals("Pre3", category.nextId)
        assertEquals(listOf("Phone 1", "Phone 2", "Phone 3"), nodes.getValue("Pre5").options)
        val oldSnapshot = survey.createFinalizationSnapshot()
        val oldExport = SurveyExportJsonBuilder.build(oldSnapshot, "old")
        survey.goto(category.id)
        assertNull(survey.single.value)
        assertEquals("", survey.getAnswer(category.id))
        for (id in listOf("Pre1", "Pre2", "Pre3", "Pre4", "Pre5")) survey.setAnswer("saved-$id", id)
        survey.submitSingleChoiceAnswer("Agrodealer", category.id)
        assertEquals("Pre3", survey.currentNodeId)
        survey.backToPrevious()
        assertEquals("Agrodealer", survey.single.value)
        val root = Json.parseToJsonElement(SurveyExportJsonBuilder.build(survey.createFinalizationSnapshot(), "stamp")).jsonObject
        val answers = root.getValue("answers").jsonObject
        assertEquals("Agrodealer", answers.getValue(category.id).jsonObject.getValue("answer").jsonPrimitive.content)
        for (id in listOf("Pre1", "Pre2", "Pre3", "Pre4", "Pre5")) {
            assertEquals("saved-$id", answers.getValue(id).jsonObject.getValue("answer").jsonPrimitive.content)
        }
        assertFalse(oldSnapshot.answers.containsKey(category.id))
        assertFalse(Json.parseToJsonElement(oldExport).jsonObject.getValue("answers").jsonObject.containsKey(category.id))
        assertEquals(oldExport, SurveyExportJsonBuilder.build(oldSnapshot, "old"))
        survey.clearAnswer(category.id)
        survey.advanceToNext()
        assertEquals("Pre3", survey.currentNodeId)
        assertEquals("", survey.getAnswer(category.id))
    }

    @Test fun crops_and_livestock_accept_complete_editable_dictation_without_ai_state() = scenario { config, survey ->
        for (id in listOf("Q04", "Q05")) {
            val dto = config.graph.nodes.single { it.id == id }
            assertEquals("TEXT", dto.type)
            assertTrue(dto.voiceInput)
            assertNull(config.resolveEvalPrompt(id))
            assertNull(config.resolveFollowupPrompt(id))
            survey.goto(id)
            val prompt = RecordingPrompt(survey.surveyUuid.value, id, RecordingPrompt.Kind.ORIGINAL,
                survey.currentNode.value.question, branchRevision = survey.nodeStateRevision(id))
            val visit = survey.questionPresentation.value
            val answer = "Mahindi, maharagwe, kunde; ng'ombe, mbuzi na kuku — all names retained."
            val admission = checkNotNull(survey.beginTextTranscript(prompt, visit))
            assertTrue(survey.finishTextTranscript(admission, prompt, answer))
            assertEquals(answer, survey.getAnswer(id))
            survey.setAnswer("$answer Edited.", id)
            survey.advanceToNext()
            survey.backToPrevious()
            assertEquals("$answer Edited.", survey.getAnswer(id))
            assertFalse(survey.finishTextTranscript(admission, prompt, "Late result"))
            assertEquals("$answer Edited.", survey.getAnswer(id))
        }
        assertTrue(survey.followups.value.isEmpty())
        assertTrue(survey.aiReasons.value.isEmpty())
        val answers = Json.parseToJsonElement(SurveyExportJsonBuilder.build(survey.createFinalizationSnapshot(), "stamp"))
            .jsonObject.getValue("answers").jsonObject
        assertTrue(answers.getValue("Q04").jsonObject.getValue("answer").jsonPrimitive.content.endsWith("Edited."))
    }

    @Test fun dictation_rejects_wrong_survey_question_branch_empty_and_nonvoice_text() = scenario { _, survey ->
        survey.goto("Q04")
        val node = survey.currentNode.value
        val prompt = RecordingPrompt(survey.surveyUuid.value, node.id, RecordingPrompt.Kind.ORIGINAL,
            node.question, branchRevision = survey.nodeStateRevision(node.id))
        val visit = survey.questionPresentation.value
        survey.setAnswer("Typed fallback", node.id)
        assertNull(survey.beginTextTranscript(prompt.copy(surveyId = "old-survey"), visit))
        assertNull(survey.beginTextTranscript(prompt.copy(questionId = "Q05"), visit))
        assertNull(survey.beginTextTranscript(prompt.copy(branchRevision = 99), visit))
        val admission = checkNotNull(survey.beginTextTranscript(prompt, visit))
        assertFalse(survey.finishTextTranscript(admission, prompt, ""))
        assertEquals("Typed fallback", survey.getAnswer(node.id))
        survey.goto("Pre2")
        assertNull(survey.beginTextTranscript(prompt, visit))
        assertEquals("", survey.getAnswer("Pre2"))
    }

    @Test fun removed_guidance_defaults_to_empty_and_synthetic_guidance_stays_separate() = scenario { config, survey ->
        for (id in listOf("Q01", "Q02", "Q03", "Q06", "Q14a")) {
            val dto = config.graph.nodes.single { it.id == id }
            assertEquals("", dto.interviewerInstruction)
            assertEquals(dto.interviewerInstruction, dto.toVmNode().interviewerInstruction)
            survey.goto(id)
            assertEquals(dto.interviewerInstruction, survey.currentNode.value.interviewerInstruction)
            assertFalse(dto.question.contains("INTERVIEWER"))
        }
        val withGuidance = config.copy(graph = config.graph.copy(nodes = config.graph.nodes.map {
            if (it.id == "Q07") it.copy(interviewerInstruction = "PRIVATE INTERVIEWER GUIDANCE") else it
        }))
        val synthetic = withGuidance.graph.nodes.single { it.id == "Q07" }
        assertEquals("PRIVATE INTERVIEWER GUIDANCE", synthetic.toVmNode().interviewerInstruction)
        assertFalse(synthetic.question.contains("PRIVATE INTERVIEWER GUIDANCE"))
        val other = SurveyViewModel(NavBackStack<NavKey>(FlowHome), withGuidance)
        other.goto("Q07")
        assertEquals("PRIVATE INTERVIEWER GUIDANCE", other.currentNode.value.interviewerInstruction)
        assertFalse(other.getEvalPrompt("Q07", withGuidance.graph.nodes.single { it.id == "Q07" }.question, "No attack")
            .contains("PRIVATE INTERVIEWER GUIDANCE"))
        assertFalse(other.getFollowupPrompt("Q07", "Question", "Answer", "{}").contains("PRIVATE INTERVIEWER GUIDANCE"))
    }

    @Test fun idle_controller_does_not_unlock_actions_before_owned_transcript_admission() = scenario { _, survey ->
        survey.goto("Q04")
        survey.setAnswer("Typed draft", "Q04")
        val prompt = textPrompt(survey)
        val visit = survey.questionPresentation.value
        val transcribing = MutableStateFlow(false)
        survey.bindNavigationToProcessing(transcribing)
        val admission = checkNotNull(survey.beginTextTranscript(prompt, visit))
        transcribing.value = true
        // Exact reported window: producer is idle, while the UI's admission effect has not run.
        transcribing.value = false
        assertTrue(survey.navigationLocked())
        survey.advanceToNext()
        survey.backToPrevious()
        survey.goto("Q05")
        survey.replaceTo("Q05")
        survey.resetToStart()
        survey.setAnswer("Premature edit", "Q04")
        survey.clearAnswer("Q04")
        assertNull(survey.beginTextTranscript(prompt, visit))
        assertEquals("Q04", survey.currentNodeId)
        assertEquals("Typed draft", survey.getAnswer("Q04"))
        assertSame(admission, survey.pendingTextTranscript.value)

        assertTrue(survey.finishTextTranscript(admission, prompt, "Full completed transcript"))
        assertFalse(survey.navigationLocked())
        assertEquals("Full completed transcript", survey.getAnswer("Q04"))
        survey.setAnswer("Edit after admission", "Q04")
        assertFalse(survey.finishTextTranscript(admission, prompt, "Late duplicate"))
        assertEquals("Edit after admission", survey.getAnswer("Q04"))
        survey.advanceToNext()
        assertEquals("Q05", survey.currentNodeId)
        survey.backToPrevious()
        assertEquals("Edit after admission", survey.getAnswer("Q04"))
    }

    @Test fun admission_survives_activity_reattachment_and_stale_completion_cannot_release_next_recording() = scenario { _, survey ->
        survey.goto("Q04")
        val prompt = textPrompt(survey)
        val visit = survey.questionPresentation.value
        val first = checkNotNull(survey.beginTextTranscript(prompt, visit))
        // The existing retained ViewModel is attached to the recreated Activity's navigation stack.
        survey.attachNavigation(NavBackStack<NavKey>(FlowHome, FlowText))
        assertSame(first, survey.pendingTextTranscript.value)
        survey.advanceToNext()
        assertEquals("Q04", survey.currentNodeId)
        assertTrue(survey.finishTextTranscript(first, prompt, "First recording"))

        val second = checkNotNull(survey.beginTextTranscript(prompt, visit))
        assertNotSame(first, second)
        assertFalse(survey.finishTextTranscript(first, prompt, "Old recording callback"))
        assertSame(second, survey.pendingTextTranscript.value)
        assertTrue(survey.navigationLocked())
        assertEquals("First recording", survey.getAnswer("Q04"))
        assertTrue(survey.finishTextTranscript(second, prompt, "Second recording"))
        assertFalse(survey.navigationLocked())
        assertEquals("Second recording", survey.getAnswer("Q04"))
    }

    @Test fun failed_cancelled_empty_or_mismatched_results_release_only_their_lease_and_keep_typed_answer() = scenario { _, survey ->
        survey.goto("Q04")
        survey.setAnswer("Keep typed answer", "Q04")
        val prompt = textPrompt(survey)
        for ((captured, result) in listOf(
            null to null, // Failed start or explicit cancellation/discard.
            prompt to null, // Controller error: successful-looking partial text is not admitted.
            prompt to "", // Empty result.
            prompt.copy(questionId = "Q05") to "Wrong owner",
        )) {
            val admission = checkNotNull(survey.beginTextTranscript(prompt, survey.questionPresentation.value))
            assertFalse(survey.finishTextTranscript(admission, captured, result))
            assertNull(survey.pendingTextTranscript.value)
            assertFalse(survey.navigationLocked())
            assertEquals("Keep typed answer", survey.getAnswer("Q04"))
        }
        survey.setAnswer("Typing still works", "Q04")
        survey.advanceToNext()
        assertEquals("Q05", survey.currentNodeId)
    }

    private fun textPrompt(survey: SurveyViewModel) = RecordingPrompt(
        survey.surveyUuid.value, survey.currentNodeId, RecordingPrompt.Kind.ORIGINAL,
        survey.currentNode.value.question, branchRevision = survey.nodeStateRevision(survey.currentNodeId),
    )

    @Test fun phone_marking_targets_only_intro_contact_in_both_languages_and_playback_paths() {
        assets.forEach { asset ->
            val intro = load(asset).graph.nodes.single { it.id == "Q00" }.question
            for (id in listOf("Q00", "sid=session|nid=Q00|visit=1|followup=null")) {
                val range = checkNotNull(introductionPhoneRange(intro, id))
                assertEquals("+254 724 740 197", intro.substring(range))
            }
            assertNull(introductionPhoneRange(intro, "Q03"))
            assertNull(introductionPhoneRange(intro, "sid=x|nid=Q001|visit=1"))
            assertNull(introductionPhoneRange("35, 50, 20 bags", "Q00"))
        }
    }

    @Test fun q1_q2_restrict_replay_without_changing_other_nodes_legacy_speech_policy() {
        assets.forEach { asset ->
            val nodes = load(asset).graph.nodes.associate { it.id to it.toVmNode() }
            for (id in listOf("Q01", "Q02")) {
                assertFalse(nodes.getValue(id).readAloud)
                assertFalse(nodes.getValue(id).allowsManualQuestionReplay())
            }
            for (id in listOf("Pre1", "Pre2", "Pre3", "Pre4", "Pre5", "Q00", "Q03", "Q04", "Q05", "Q14a")) {
                assertTrue(nodes.getValue(id).allowsManualQuestionReplay())
            }
        }
    }

    @Test fun optional_choice_and_plain_dictation_cannot_be_applied_to_unsafe_node_types() {
        val config = load(assets.first())
        fun changed(id: String, transform: (com.negi.survey.config.NodeDTO) -> com.negi.survey.config.NodeDTO) =
            config.copy(graph = config.graph.copy(nodes = config.graph.nodes.map { if (it.id == id) transform(it) else it }))
        assertTrue(changed("Q14a") { it.copy(answerRequired = false) }.validate()
            .any { it.contains("optional choices cannot define conditional answer routes") })
        assertTrue(changed("Q07") { it.copy(voiceInput = true) }.validate()
            .any { it.contains("voice_input is supported only for TEXT") })
        assertTrue(changed("Q03") { it.copy(answerRequired = false) }.validate()
            .any { it.contains("answer_required=false is supported only for SINGLE_CHOICE") })
    }
}
