package com.negi.survey

import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.vm.FlowHome
import com.negi.survey.vm.SurveyViewModel
import io.mockk.every
import io.mockk.mockkStatic
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class AnimalsSemanticCandidateTest {
    @Test fun only_animals_description_changes_in_configuration_and_production_eval_prompt() =
        mockkStatic(Log::class, SystemClock::class, Process::class) {
            every { Log.println(any(), any(), any()) } returns 0
            every { Log.getStackTraceString(any()) } answers { firstArg<Throwable>().stackTraceToString() }
            every { Process.myPid() } returns 1
            every { Process.myTid() } returns 1
            every { SystemClock.uptimeMillis() } returns 0L
            every { SystemClock.elapsedRealtime() } returns 0L
            for (language in FixtureLanguage.entries) {
                val file = listOf(File("src/main/assets/${language.configAsset}"), File("app/src/main/assets/${language.configAsset}")).first { it.isFile }
                val base = SurveyConfigLoader.fromFileStrictValidated(file.absolutePath)
                val candidate = AnimalsSemanticCandidate.configuration(base, language, "B1")
                assertSame(base, AnimalsSemanticCandidate.configuration(base, language, "B0"))
                val originalNode = base.graph.nodes.single { it.id == "Q14b" }
                val changedNode = candidate.graph.nodes.single { it.id == "Q14b" }
                assertEquals(base, candidate.copy(graph = candidate.graph.copy(nodes = candidate.graph.nodes.map {
                    if (it.id == "Q14b") originalNode else it
                })))
                assertEquals(originalNode, changedNode.copy(requiredComponentCatalog = originalNode.requiredComponentCatalog))
                assertEquals(originalNode.requiredComponentCatalog.filter { it.id != "animals" }, changedNode.requiredComponentCatalog.filter { it.id != "animals" })
                for (fixture in AnimalsSemanticCandidate.fixtures(language)) {
                    val a = SurveyViewModel(NavBackStack<NavKey>(FlowHome), base)
                    val b = SurveyViewModel(NavBackStack<NavKey>(FlowHome), candidate)
                    val before = a.getEvalPrompt("Q14b", originalNode.question, fixture.answer)
                    val after = b.getEvalPrompt("Q14b", originalNode.question, fixture.answer)
                    val old = originalNode.requiredComponentCatalog.single { it.id == "animals" }.text
                    assertEquals(before.replace("\n- animals: $old", "\n- animals: ${AnimalsSemanticCandidate.description(language)}"), after)
                    assertEquals(a.samplingProfileFor("Q14b", com.negi.survey.slm.PromptPhase.EVAL), b.samplingProfileFor("Q14b", com.negi.survey.slm.PromptPhase.EVAL))
                }
            }
        }

    @Test fun existing_bilingual_fixtures_and_expectations_are_preserved() {
        for (language in FixtureLanguage.entries) {
            val fixtures = AnimalsSemanticCandidate.fixtures(language)
            val partial = fixtures.single { it.fixtureId == "Q14b_PARTIAL_FREQUENCY" }
            assertEquals(if (language == FixtureLanguage.SWAHILI) "Nawapa mahindi meupe kila siku." else "I give them white maize every day.", partial.answer)
            assertEquals(listOf("animals"), partial.expectedMissingIds)
            assertEquals("GENERATE", partial.expectedDecision.name)
            val ids = listOf("animals", "feeding_frequency")
            assertEquals(mapOf("animals" to setOf("missing"), "feeding_frequency" to setOf("supplied")), ComponentAssessmentFixtures.expectedStatuses(partial, ids))
            assertEquals("ACHIEVED", fixtures.single { it.fixtureId == "Q14b_COMPLETE" }.expectedDecision.name)
        }
    }
}
