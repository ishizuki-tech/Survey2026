package com.negi.survey

import com.negi.survey.config.SurveyConfigLoader
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class EnglishConfigurationFixtureTest {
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
