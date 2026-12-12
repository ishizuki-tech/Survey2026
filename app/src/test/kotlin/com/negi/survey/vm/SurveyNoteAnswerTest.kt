package com.negi.survey.vm

import android.util.Log
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.negi.survey.config.NodeDTO
import com.negi.survey.config.SurveyConfig
import com.negi.survey.net.SurveyExportJsonBuilder
import com.negi.survey.net.sameRestartSnapshot
import io.mockk.every
import io.mockk.mockkStatic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SurveyNoteAnswerTest {
    private fun survey() = SurveyViewModel(NavBackStack<NavKey>(FlowHome), SurveyConfig(
        graph = SurveyConfig.Graph(startId = "NotesEntry", nodes = listOf(
            NodeDTO("NotesEntry", "START", question = "Configured note question", nextId = "Q1"),
            NodeDTO("Q1", "TEXT", question = "Ordinary question", nextId = "Review"),
            NodeDTO("Review", "REVIEW")
        ))
    ))

    private fun checkSurvey(block: (SurveyViewModel) -> Unit) = mockkStatic(Log::class) {
        every { Log.println(any(), any(), any()) } returns 0
        block(survey())
    }

    @Test fun projectionUsesConfiguredIdWithoutMutatingOrdinaryAnswers() = checkSurvey { vm ->
        val original = linkedMapOf("Q1" to "ordinary", "NotesEntry" to "stale")
        val projected = vm.projectSurveyAnswers(original, "  current\nline  ", true)
        assertEquals(mapOf("Q1" to "ordinary", "NotesEntry" to "current\nline"), projected)
        assertEquals("stale", original["NotesEntry"])
        assertEquals("", vm.projectSurveyAnswers(projected, " \n ", true)["NotesEntry"])
        assertEquals("edited", vm.projectSurveyAnswers(projected, "edited", true)["NotesEntry"])
        assertSame(original, vm.projectSurveyAnswers(original, "draft", false))
        assertTrue(vm.projectSurveyAnswers(emptyMap(), " \n ", true).isEmpty())
        assertFalse(vm.isRunActive.value)
    }

    @Test fun draftOnlyIncompleteSnapshotDoesNotActivateOrCreateAnswers() = checkSurvey { vm ->
        vm.setRunFreeText(" draft\r\nnote ")
        val snapshot = vm.createFinalizationSnapshot(SurveyCompletionStatus.INCOMPLETE)
        assertTrue(snapshot.answers.isEmpty())
        assertEquals("draft\nnote", snapshot.extraMeta["session_free_text"])
        assertFalse(vm.isRunActive.value)
        assertTrue(vm.runNoteFreeText.value.isEmpty())
    }

    @Test fun activatedSnapshotsAndJsonAgreeForCompletedAndIncompleteAndRejectChangedNotes() = checkSurvey { vm ->
        vm.setRunFreeText("  note\r\nsecond\rthird  ")
        vm.advanceToNext()
        vm.setAnswer("ordinary", "Q1")
        vm.addFollowupQuestion("Q1", "Follow-up question")
        vm.setAiReason("Q1", SurveyAiReason.ACHIEVED)
        vm.addAudioRef(HOME_FREE_TEXT_QID, "note.wav", byteSize = 44L, checksum = "synthetic")
        val audio = vm.getAudioRefsForRunFlat().toList()
        val completed = vm.createFinalizationSnapshot()
        val incomplete = vm.createFinalizationSnapshot(SurveyCompletionStatus.INCOMPLETE)
        assertEquals(completed.copy(status = SurveyCompletionStatus.INCOMPLETE), incomplete)
        assertEquals("note\nsecond\nthird", completed.answers["NotesEntry"])
        assertEquals("Configured note question", completed.questions["NotesEntry"])
        assertEquals("ordinary", completed.answers["Q1"])
        assertEquals(vm.surveyUuid.value, completed.surveyId)
        assertEquals(vm.followups.value, completed.followups)
        assertEquals(vm.aiReasonsJson(), completed.aiOutcomesJson)
        assertEquals(audio, completed.audioRefs)
        assertEquals(HOME_FREE_TEXT_QID, completed.audioRefs.single().questionId)
        assertFalse("NotesEntry" in vm.answers.value)
        for (snapshot in listOf(completed, incomplete)) {
            val json = Json.parseToJsonElement(SurveyExportJsonBuilder.build(snapshot, "stamp")).jsonObject
            assertEquals(snapshot.answers["NotesEntry"], json.getValue("answers").jsonObject
                .getValue("NotesEntry").jsonObject.getValue("answer").jsonPrimitive.content)
            assertEquals(snapshot.answers["NotesEntry"], json.getValue("meta").jsonObject
                .getValue("session_free_text").jsonPrimitive.content)
        }
        val staged = SurveyExportJsonBuilder.build(completed, "first")
        assertTrue(sameRestartSnapshot(staged, SurveyExportJsonBuilder.build(incomplete, "second")))
        vm.backToPrevious()
        vm.setRunFreeText("edited")
        val edited = vm.createFinalizationSnapshot(SurveyCompletionStatus.INCOMPLETE)
        assertEquals("edited", edited.answers["NotesEntry"])
        assertFalse(sameRestartSnapshot(staged, SurveyExportJsonBuilder.build(edited, "second")))
        // Historical metadata-only artifacts stay incompatible; restart remains fail-closed.
        assertFalse(sameRestartSnapshot(staged, SurveyExportJsonBuilder.build(
            completed.copy(answers = completed.answers - "NotesEntry"), "first")))
        vm.setRunFreeText("")
        val cleared = vm.createFinalizationSnapshot()
        assertTrue(cleared.answers["NotesEntry"].isNullOrEmpty())
        assertFalse("session_free_text" in cleared.extraMeta)
        assertEquals("note\nsecond\nthird", completed.answers["NotesEntry"])
        assertEquals("note\nsecond\nthird", completed.extraMeta["session_free_text"])
    }

    @Test fun noteLengthNormalizationMatchesMetadataAndFreshSurveyIsIsolated() = checkSurvey { vm ->
        vm.setRunFreeText("x".repeat(20_010))
        vm.advanceToNext()
        val snapshot = vm.createFinalizationSnapshot()
        assertEquals(20_000, snapshot.answers.getValue("NotesEntry").length)
        assertEquals(snapshot.extraMeta["session_free_text"], snapshot.answers["NotesEntry"])
        val previousId = snapshot.surveyId
        vm.resetToStart()
        assertNotEquals(previousId, vm.surveyUuid.value)
        assertFalse(vm.isRunActive.value)
        assertTrue(vm.runNoteFreeText.value.isEmpty())
        assertTrue(vm.createFinalizationSnapshot().answers.isEmpty())
        vm.advanceToNext()
        assertTrue(vm.createFinalizationSnapshot().answers["NotesEntry"].isNullOrEmpty())
    }
}
