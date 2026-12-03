package com.negi.survey

import com.negi.survey.vm.SurveyAiDecision
import org.junit.Assert.*
import org.junit.Test

class EnglishFixtureTest {
    @Test fun configuration_and_language_are_paired_with_swahili_default() {
        assertEquals(FixtureLanguage.SWAHILI, FixtureLanguage.resolve(null, null))
        for (language in FixtureLanguage.entries) {
            assertEquals(language, FixtureLanguage.resolve(language.configAsset, language.code))
            assertEquals(language, FixtureLanguage.resolve(language.configAsset, null))
            for (other in FixtureLanguage.entries.filter { it != language }) {
                assertTrue(runCatching { FixtureLanguage.resolve(language.configAsset, other.code) }.isFailure)
            }
        }
        for (asset in listOf("", "other.yaml")) {
            assertTrue(runCatching { FixtureLanguage.resolve(asset, null) }.isFailure)
        }
        assertTrue(runCatching { FixtureLanguage.resolve(null, "en") }.isFailure)
        assertTrue(runCatching { FixtureLanguage.resolve(null, "") }.isFailure)
    }

    @Test fun english_matrix_is_complete_and_preserves_all_original_expectations() {
        val sw = FollowupSemanticFixtures.FIXTURES
        assertSame(sw, FollowupSemanticFixtures.forLanguage(FixtureLanguage.SWAHILI))
        val en = FollowupSemanticFixtures.forLanguage(FixtureLanguage.ENGLISH)
        val nodes = listOf("Q07", "Q08", "Q09", "Q10", "Q11", "Q12", "Q13", "Q14b", "Q15", "Q16")
        assertEquals(30, en.size)
        assertEquals(nodes.flatMap { node -> FixtureCategory.entries.map { "${node}_${it.name}" } }.toSet(),
            en.map { it.fixtureId }.toSet())
        en.zip(sw).forEach { (english, swahili) ->
            assertTrue(english.answer.isNotBlank())
            assertNotEquals(swahili.answer, english.answer)
            assertEquals(swahili, english.copy(answer = swahili.answer))
            assertEquals(english.category != FixtureCategory.COMPLETE, english.expectsFollowup)
            assertEquals(if (english.expectsFollowup) SurveyAiDecision.GENERATE else SurveyAiDecision.ACHIEVED,
                english.expectedDecision)
        }
    }

    @Test fun generic_selectors_use_the_selected_language_and_keep_source_order() {
        val en = FollowupSemanticFixtures.forLanguage(FixtureLanguage.ENGLISH)
        val selected = selectFixtures(en, "Q15_COMPLETE,Q12_PARTIAL", null,
            SemanticFixture::fixtureId, SemanticFixture::nodeId)
        assertEquals(listOf("Q12_PARTIAL", "Q15_COMPLETE"), selected.map { it.fixtureId })
        assertTrue(selected.first().answer.startsWith("Drought"))
        assertEquals(6, selectFixtures(en, null, "Q12,Q13",
            SemanticFixture::fixtureId, SemanticFixture::nodeId).size)
    }

    @Test fun component_partial_translations_preserve_exact_canonical_expectations() {
        val en = FollowupSemanticFixtures.forLanguage(FixtureLanguage.ENGLISH, true)
        val sw = FollowupSemanticFixtures.issue98Fixtures()
        assertEquals(10, en.size)
        en.zip(sw).forEach { (english, swahili) -> assertEquals(swahili, english.copy(answer = swahili.answer)) }
        val expected = mapOf("Q14b_PARTIAL_ANIMALS" to listOf("feeding_frequency"),
            "Q14b_PARTIAL_FREQUENCY" to listOf("animals"), "Q15_PARTIAL_REASON" to listOf("seed_source"),
            "Q15_PARTIAL" to listOf("source_reason"))
        expected.forEach { (id, ids) -> assertEquals(ids, en.single { it.fixtureId == id }.expectedMissingIds) }
        val ambiguous = FollowupSemanticFixtures.forLanguage(FixtureLanguage.ENGLISH)
            .single { it.fixtureId == "Q14b_PARTIAL" }
        assertEquals(listOf("animals"), ambiguous.requiredMissingIds)
        assertEquals(listOf("animals", "feeding_frequency"), ambiguous.allowedMissingIds)
        assertEquals("Yes, I give maize to livestock sometimes.", ambiguous.answer)
    }
}
