package com.negi.survey

import com.google.gson.JsonParser
import com.negi.survey.config.RequiredComponent
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ComponentAssessmentContractTest {
    private val ids = listOf("animals", "feeding_frequency")
    private fun parse(body: String) = ComponentAssessmentContract.parse(body, ids)

    @Test fun complete_assessment_and_each_unresolved_status_derive_separate_sets() {
        val supplied = parse("""{"components":{"animals":"supplied","feeding_frequency":"supplied"}}""")
        assertTrue(supplied.valid); assertEquals(ComponentAssessmentDecision.ACHIEVED, supplied.decision)
        assertEquals(ids.toSet(), supplied.supplied); assertTrue(supplied.unresolved.isEmpty())
        val partial = parse("""{"components":{"animals":"missing","feeding_frequency":"ambiguous"}}""")
        assertEquals(ComponentAssessmentDecision.GENERATE, partial.decision)
        assertEquals(setOf("animals"), partial.missing); assertEquals(setOf("feeding_frequency"), partial.ambiguous)
        assertEquals(ids.toSet(), partial.unresolved); assertTrue(partial.supplied.isEmpty())
    }

    @Test fun incomplete_unknown_duplicate_and_invalid_assessments_never_achieve() {
        val invalid = listOf("", "{}", "[]", "null", "true", "```json\n{}\n```",
            """{"components":{"animals":"supplied"}}""",
            """{"components":{"animals":"supplied","other":"supplied"}}""",
            """{"components":{"animals":"supplied","feeding_frequency":"supplied","other":"missing"}}""",
            """{"components":{"animals":"supplied","animals":"missing","feeding_frequency":"supplied"}}""",
            """{"components":{"animals":"supplied","anim\u0061ls":"missing","feeding_frequency":"supplied"}}""",
            """{"components":{"animals":"supplied","feeding_frequency":"supplied"},"components":{}}""",
            """{"components":{"animals":"supplied","feeding_frequency":"supplied"},"score":95}""",
            """{"components":{"animals":"present","feeding_frequency":"supplied"}}""",
            """{"components":{"animals":true,"feeding_frequency":"supplied"}}""",
            """{"components":{"animals":1,"feeding_frequency":"supplied"}}""",
            """{"components":{"animals":null,"feeding_frequency":"supplied"}}""",
            """{"components":{"animals":[],"feeding_frequency":"supplied"}}""",
            """{"components":{"animals":{},"feeding_frequency":"supplied"}}""",
            """{"components":{"animals":"supplied","feeding_frequency":"supplied"}""",
            """{"components":{"animals":"supplied","feeding_frequency":"supplied"}} {}""")
        for (raw in invalid) {
            val result = parse(raw)
            assertEquals(raw, ComponentAssessmentDecision.FAILURE, result.decision)
            assertFalse(raw, result.valid); assertTrue(raw, result.supplied.isEmpty())
        }
    }

    @Test fun actual_map_decoders_discard_duplicates_so_admission_must_check_streaming_names() {
        val raw = """{"components":{"animals":"missing","animals":"supplied","feeding_frequency":"supplied"}}"""
        assertEquals("supplied", JsonParser.parseString(raw).asJsonObject["components"].asJsonObject["animals"].asString)
        assertEquals("supplied", Json.parseToJsonElement(raw).jsonObject["components"]!!.jsonObject["animals"]!!.jsonPrimitive.content)
        assertEquals(ComponentAssessmentDecision.FAILURE, parse(raw).decision)
    }

    @Test fun schema_requires_every_catalog_key_and_all_three_status_values() {
        val schema = ComponentAssessmentContract.schema(ids)
        val components = schema["properties"]!!.jsonObject["components"]!!.jsonObject
        assertEquals(ids, components["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(ids.toSet(), components["properties"]!!.jsonObject.keys)
        for (property in components["properties"]!!.jsonObject.values) {
            assertEquals(listOf("supplied", "missing", "ambiguous"), property.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
        }
        assertEquals(JsonPrimitive(false), components["additionalProperties"])
        assertThrows(IllegalArgumentException::class.java) { ComponentAssessmentContract.schema(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { ComponentAssessmentContract.schema(listOf("animals", "animals")) }
    }

    @Test fun one_prompt_uses_only_question_catalog_answer_and_context_without_fixture_keys() {
        val question = "Question text?"; val answer = "Synthetic answer"
        val prompt = ComponentAssessmentContract.prompt(question, answer,
            listOf(RequiredComponent("animals", "Description A"), RequiredComponent("feeding_frequency", "Description B")), "Earlier answer")
        assertTrue(prompt.contains(question)); assertTrue(prompt.contains(answer)); assertTrue(prompt.contains("Earlier answer"))
        assertFalse(prompt.contains("Q14b_PARTIAL")); assertFalse(prompt.contains("expectedDecision"))
        assertTrue(prompt.startsWith(ComponentAssessmentContract.INSTRUCTION))
    }

    @Test fun missing_actual_question_is_rejected_before_building_a_candidate_prompt() {
        for (question in listOf("", " ", "\n")) {
            assertThrows(IllegalArgumentException::class.java) {
                ComponentAssessmentContract.prompt(question, "Answer", listOf(RequiredComponent("animals", "Description")))
            }
        }
    }
}
