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
            assertTrue(survey.acceptTextTranscript(prompt, visit, answer))
            assertEquals(answer, survey.getAnswer(id))
            survey.setAnswer("$answer Edited.", id)
            survey.advanceToNext()
            survey.backToPrevious()
            assertEquals("$answer Edited.", survey.getAnswer(id))
            assertFalse(survey.acceptTextTranscript(prompt, visit, "Late result"))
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
        assertFalse(survey.acceptTextTranscript(prompt.copy(surveyId = "old-survey"), visit, "Wrong"))
        assertFalse(survey.acceptTextTranscript(prompt.copy(questionId = "Q05"), visit, "Wrong"))
        assertFalse(survey.acceptTextTranscript(prompt.copy(branchRevision = 99), visit, "Wrong"))
        assertFalse(survey.acceptTextTranscript(prompt, visit, ""))
        assertEquals("Typed fallback", survey.getAnswer(node.id))
        survey.goto("Pre2")
        assertFalse(survey.acceptTextTranscript(prompt, visit, "Wrong"))
        assertEquals("", survey.getAnswer("Pre2"))
    }

    @Test fun guidance_is_separate_from_question_and_prompt_input_and_mapped_for_ui() = scenario { config, survey ->
        for (id in listOf("Q01", "Q02", "Q03", "Q06", "Q14a")) {
            val dto = config.graph.nodes.single { it.id == id }
            assertTrue(dto.interviewerInstruction.isNotBlank())
            assertEquals(dto.interviewerInstruction, dto.toVmNode().interviewerInstruction)
            survey.goto(id)
            assertEquals(dto.interviewerInstruction, survey.currentNode.value.interviewerInstruction)
            assertFalse(dto.question.contains("INTERVIEWER"))
        }
        val q2 = config.graph.nodes.single { it.id == "Q02" }
        assertTrue(q2.interviewerInstruction.contains("ask the respondent politely rather than assume"))
        val withGuidance = config.copy(graph = config.graph.copy(nodes = config.graph.nodes.map {
            if (it.id == "Q07") it.copy(interviewerInstruction = "PRIVATE INTERVIEWER GUIDANCE") else it
        }))
        val other = SurveyViewModel(NavBackStack<NavKey>(FlowHome), withGuidance)
        assertFalse(other.getEvalPrompt("Q07", withGuidance.graph.nodes.single { it.id == "Q07" }.question, "No attack")
            .contains("PRIVATE INTERVIEWER GUIDANCE"))
        assertFalse(other.getFollowupPrompt("Q07", "Question", "Answer", "{}").contains("PRIVATE INTERVIEWER GUIDANCE"))
    }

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
