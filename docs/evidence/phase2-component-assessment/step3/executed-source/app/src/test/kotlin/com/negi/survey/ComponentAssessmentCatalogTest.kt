package com.negi.survey

import com.negi.survey.config.SurveyConfigLoader
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ComponentAssessmentCatalogTest {
    @Test fun freeze_actual_bilingual_catalogs_answers_and_expectations_before_inference() {
        val protocol = buildJsonArray {
            for (language in FixtureLanguage.entries) {
                val file = listOf(File("src/main/assets/${language.configAsset}"), File("app/src/main/assets/${language.configAsset}")).first { it.isFile }
                val config = SurveyConfigLoader.fromFileStrictValidated(file.absolutePath)
                val fixtures = ComponentAssessmentFixtures.fixtures(language)
                assertEquals(if (language == FixtureLanguage.SWAHILI) 8 else 4, fixtures.size)
                for (fixture in fixtures) {
                    val node = config.graph.nodes.single { it.id == fixture.nodeId }
                    val ids = node.requiredComponentCatalog.map { it.id }
                    assertEquals(if (fixture.nodeId == "Q14b") listOf("animals", "feeding_frequency") else listOf("seed_source", "source_reason"), ids)
                    val expected = ComponentAssessmentFixtures.expectedStatuses(fixture, ids)
                    assertEquals(ids.toSet(), expected.keys)
                    assertTrue(expected.values.all { it.isNotEmpty() })
                    ComponentAssessmentContract.schema(ids)
                    add(buildJsonObject {
                        put("language", language.code); put("fixtureId", fixture.fixtureId); put("nodeId", fixture.nodeId)
                        put("question", node.question); put("answer", fixture.answer)
                        put("expectedDecision", fixture.expectedDecision.name)
                        putJsonObject("expectedStatuses") { expected.forEach { (id, statuses) -> put(id, JsonArray(statuses.map(::JsonPrimitive))) } }
                        putJsonObject("catalog") { node.requiredComponentCatalog.forEach { put(it.id, it.text) } }
                        put("context", "")
                        put("expectationCaveat", if (fixture.fixtureId == "Q14b_PARTIAL") "Original frequency ambiguity preserved; animals missing, frequency may be supplied, missing or ambiguous." else "")
                    })
                }
            }
        }
        println("COMPONENT_PROTOCOL " + protocol)
        println("COMPONENT_INSTRUCTION " + JsonPrimitive(ComponentAssessmentContract.INSTRUCTION))
    }
}
