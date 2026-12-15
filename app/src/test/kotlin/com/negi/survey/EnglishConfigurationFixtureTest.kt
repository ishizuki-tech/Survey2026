package com.negi.survey

import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.vm.SurveyAiDecision
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class EnglishConfigurationFixtureTest {
    @Test fun q9_complete_fixtures_supply_the_requested_bags_lost_threshold_in_both_languages() {
        for (language in FixtureLanguage.entries) {
            val config = config(language)
            val q9 = config.graph.nodes.single { it.id == "Q09" }
            val fixture = FollowupSemanticFixtures.forLanguage(language)
                .single { it.fixtureId == "Q09_COMPLETE" }
            val english = language == FixtureLanguage.ENGLISH
            val unit = if (english) "bags" else "magunia"
            assertTrue(q9.question.contains(unit))
            assertTrue(config.resolveEvalPrompt(q9.id)!!.contains(unit))
            assertTrue(config.resolveFollowupPrompt(q9.id)!!.contains(unit))
            assertTrue(q9.requiredComponentCatalog.isEmpty())
            assertTrue(fixture.answer.contains(if (english) "lose three bags of maize" else "kupoteza magunia matatu ya mahindi"))
            assertTrue(fixture.answer.contains(if (english) "pests or diseases" else "wadudu au magonjwa"))
            assertTrue(fixture.answer.contains(if (english) "I would change my seed" else "ningebadilisha mbegu yangu"))
            assertFalse(Regex("%|percent|asilimia", RegexOption.IGNORE_CASE).containsMatchIn(fixture.answer))
            assertEquals(FixtureCategory.COMPLETE, fixture.category)
            assertEquals(SurveyAiDecision.ACHIEVED, fixture.expectedDecision)
            assertEquals(emptyList<String>(), fixture.expectedMissingIds)
            assertFalse(fixture.expectsFollowup)
            assertEquals(fixture, ConstrainedEvalContract.fixtures(language).single { it.fixtureId == fixture.fixtureId })
        }
    }

    @Test fun fixture_component_ids_exist_in_each_actual_configuration() {
        for (language in FixtureLanguage.entries) {
            val config = config(language)
            for (matrix in listOf(false, true)) {
                FollowupSemanticFixtures.forLanguage(language, matrix).forEach { fixture ->
                    val node = config.graph.nodes.single { it.id == fixture.nodeId }
                    val catalog = node.requiredComponentCatalog.map { it.id }.toSet()
                    val expected = fixture.expectedMissingIds.orEmpty() + fixture.requiredMissingIds +
                        fixture.allowedMissingIds.orEmpty()
                    assertTrue("${language.code}/${fixture.fixtureId}: $expected vs $catalog", catalog.containsAll(expected))
                }
            }
        }
    }

    @Test fun production_sampling_and_q13_catalog_asymmetry_are_explicit() {
        val en = config(FixtureLanguage.ENGLISH)
        val sw = config(FixtureLanguage.SWAHILI)
        assertEquals(1, en.slm.topK)
        assertEquals(0.0, en.slm.topP)
        assertEquals(0.0, en.slm.temperature)
        assertEquals(64, sw.slm.topK)
        assertEquals(0.95, sw.slm.topP)
        assertEquals(1.0, sw.slm.temperature)
        assertTrue(en.graph.nodes.single { it.id == "Q13" }.requiredComponentCatalog.isEmpty())
        assertEquals(listOf("allocation_decision_criterion"),
            sw.graph.nodes.single { it.id == "Q13" }.requiredComponentCatalog.map { it.id })
        FollowupSemanticFixtures.FIXTURES.map { it.nodeId }.distinct().forEach { assertNull(en.resolvePhaseSampling(it)) }
        assertEquals(0.0, sw.resolvePhaseSampling("Q11")?.evalTemperature)
        assertEquals(0.3, sw.resolvePhaseSampling("Q11")?.followupTemperature)
    }

    private fun config(language: FixtureLanguage) = SurveyConfigLoader.fromFileStrictValidated(
        listOf(File("src/main/assets/${language.configAsset}"), File("app/src/main/assets/${language.configAsset}"))
            .first(File::isFile).absolutePath)
}
