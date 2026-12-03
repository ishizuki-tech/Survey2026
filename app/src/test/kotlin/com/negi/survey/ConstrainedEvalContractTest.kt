package com.negi.survey

import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.slm.ExperimentalEvalFormat
import com.negi.survey.slm.PromptPhase
import com.negi.survey.slm.Repository
import com.negi.survey.slm.RepositoryTraceContext
import com.negi.survey.vm.SurveyAiDecision
import com.negi.survey.vm.SurveyAiPolicy
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ConstrainedEvalContractTest {
    @Test fun phase2_matrix_preserves_primary_and_component_specific_cases() {
        val selections = mapOf(FixtureLanguage.ENGLISH to listOf("Q14b_PARTIAL", "Q15_PARTIAL", "Q16_PARTIAL", "Q15_COMPLETE"),
            FixtureLanguage.SWAHILI to listOf("Q14b_PARTIAL_ANIMALS", "Q14b_PARTIAL_FREQUENCY", "Q15_PARTIAL_REASON", "Q14b_COMPLETE"))
        for ((language, ids) in selections) {
            val matrix = ConstrainedEvalContract.fixtures(language)
            assertEquals(matrix.size, matrix.map { it.fixtureId }.distinct().size)
            assertEquals(ids.toSet(), selectFixtures(matrix, ids.joinToString(","), null, { it.fixtureId }, { it.nodeId }).map { it.fixtureId }.toSet())
        }
    }

    @Test fun schemas_use_actual_bilingual_catalogs_and_preserve_existing_ids() {
        val expected = mapOf("Q14b" to listOf("animals", "feeding_frequency"),
            "Q15" to listOf("seed_source", "source_reason"),
            "Q16" to listOf("sale_destination", "destination_reason"))
        for (asset in listOf("survey_config10.yaml", "survey_config_sw_10.yaml")) {
            val file = listOf(File("src/main/assets/$asset"), File("app/src/main/assets/$asset")).first { it.isFile }
            val config = SurveyConfigLoader.fromFileStrictValidated(file.absolutePath)
            for ((node, ids) in expected) {
                val actual = config.graph.nodes.first { it.id == node }.requiredComponentCatalog.map { it.id }
                assertEquals(ids, actual)
                val schema = ConstrainedEvalContract.schema(actual)
                assertEquals(ids, schema["properties"]!!.jsonObject["missing_points"]!!.jsonObject["items"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
                assertFalse(schema.toString().contains("uniqueItems"))
            }
        }
    }

    @Test fun formats_are_eval_only_immutable_and_do_not_leak_between_catalogs() {
        val animals = ConstrainedEvalContract.format(PromptPhase.EVAL, listOf("animals"))!!
        val seed = ConstrainedEvalContract.format(PromptPhase.EVAL, listOf("seed_source"))!!
        assertTrue(animals.schema.contains("animals")); assertFalse(animals.schema.contains("seed_source"))
        assertTrue(seed.schema.contains("seed_source")); assertFalse(seed.schema.contains("animals"))
        assertNull(ConstrainedEvalContract.format(PromptPhase.FOLLOWUP, emptyList()))
        assertNull(ConstrainedEvalContract.format(PromptPhase.ONE_STEP, emptyList()))
        assertThrows(IllegalArgumentException::class.java) { animals.requireEval(PromptPhase.FOLLOWUP) }
        assertThrows(IllegalArgumentException::class.java) { animals.requireEval(null) }
        assertThrows(IllegalArgumentException::class.java) { ExperimentalEvalFormat("[]") }
        assertThrows(IllegalArgumentException::class.java) { ConstrainedEvalContract.schema(listOf("animals", "animals")) }
    }

    @Test fun raw_schema_compliance_is_independent_of_legacy_admission_and_semantic_consistency() {
        val ids = listOf("animals")
        fun compliant(raw: String) = ConstrainedEvalContract.measure(raw, ids)["schemaCompliant"]!!.jsonPrimitive.boolean
        val omitted = """{"score":45,"missing_points":["animals"]}"""
        assertFalse(compliant(omitted))
        assertEquals(SurveyAiDecision.GENERATE, SurveyAiPolicy.evaluate(omitted, false, null, 2, requiredComponentIds = ids))
        val contradictory = """{"score":95,"missing_points":["animals"],"followup_needed":true}"""
        assertTrue(compliant(contradictory))
        assertEquals(SurveyAiDecision.FAILURE, SurveyAiPolicy.evaluate(contradictory, false, null, 2, requiredComponentIds = ids))
        val duplicate = """{"score":40,"missing_points":["animals","animals"],"followup_needed":true}"""
        assertTrue(compliant(duplicate))
        assertFalse(ConstrainedEvalContract.measure(duplicate, ids)["canonicalIdsValid"]!!.jsonPrimitive.boolean)
        for (raw in listOf("not json", "```json\n{}\n```", """{"score":0,"missing_points":[],"followup_needed":false}""",
            """{"score":"95","missing_points":[],"followup_needed":false}""",
            """{"score":95,"missing_points":[],"followup_needed":"false"}""",
            """{"score":45,"missing_points":["Which animals"],"followup_needed":true}""",
            """{"score":95,"missing_points":[],"followup_needed":false,"extra":0}""")) assertFalse(raw, compliant(raw))
    }

    @Test fun invalid_numeric_json_constants_are_not_json_valid() {
        for (raw in listOf("{\"score\":NaN}", "{\"score\":Infinity}", "{\"score\":01}", "not json")) {
            assertFalse(raw, ConstrainedEvalContract.measure(raw, listOf("animals"))["jsonValid"]!!.jsonPrimitive.boolean)
        }
    }

    @Test fun exact_numeric_schema_and_raw_contract_classifications_share_the_python_vectors() {
        val vectors = listOf(File("../docs/evidence/phase2-schema/step2b/numeric-cases.json"),
            File("docs/evidence/phase2-schema/step2b/numeric-cases.json")).first { it.isFile }
        val cases = Json.parseToJsonElement(vectors.readText()).jsonArray
        for (case in cases) {
            val item = case.jsonObject
            val number = item["score"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content
            val raw = "{" + (number?.let { "\"score\":$it," } ?: "") +
                "\"missing_points\":[],\"followup_needed\":false}"
            val result = ConstrainedEvalContract.measure(raw, listOf("animals"))
            assertTrue(raw, result["jsonValid"]!!.jsonPrimitive.boolean)
            assertEquals(raw, item["schema"]!!.jsonPrimitive.boolean, result["schemaCompliant"]!!.jsonPrimitive.boolean)
            assertEquals(raw, item["raw"]!!.jsonPrimitive.boolean, result["rawContractCompliant"]!!.jsonPrimitive.boolean)
            // Policy is measured separately; numeric schema acceptance never changes admission.
            assertEquals(raw, SurveyAiDecision.valueOf(item["policy"]!!.jsonPrimitive.content),
                SurveyAiPolicy.evaluate(raw, false, null, 2, requiredComponentIds = listOf("animals")))
        }
    }

    @Test fun array_element_types_and_id_metrics_match_the_shared_python_corpus() {
        val file = listOf(File("../docs/evidence/phase2-schema/step2e/array-cases.json"),
            File("docs/evidence/phase2-schema/step2e/array-cases.json")).first { it.isFile }
        for (item in Json.parseToJsonElement(file.readText()).jsonArray) {
            val case = item.jsonObject
            val id = case["id"]!!.jsonPrimitive.content
            val raw = "{\"score\":95,\"missing_points\":" + case["missingPointsRaw"]!!.jsonPrimitive.content +
                ",\"followup_needed\":false}"
            val result = ConstrainedEvalContract.measure(raw, listOf("animals", "feeding_frequency"))
            val expected = case["expected"]!!.jsonObject
            val metrics = buildJsonObject {
                for (key in expected.keys) put(key, result.getValue(key))
            }
            assertEquals(id, expected, metrics)
            println("CONTRACT_ARRAY_METRIC " + buildJsonObject {
                put("id", id)
                for ((key, value) in metrics) put(key, value)
            })
        }
    }

    @Test fun unsupported_repository_cannot_silently_drop_a_format_and_default_stays_unconstrained() = runBlocking {
        var calls = 0
        val repository = object : Repository {
            override suspend fun request(prompt: String, traceContext: RepositoryTraceContext?): Flow<String> {
                calls++; return emptyFlow()
            }
            override fun buildPrompt(userPrompt: String) = userPrompt
        }
        repository.request("same prompt", null, null, null)
        assertEquals(1, calls)
        try {
            repository.request("same prompt", null, null, ExperimentalEvalFormat("{}"))
            fail("Unsupported format must fail explicitly")
        } catch (_: IllegalArgumentException) { }
        assertEquals(1, calls)
    }
}
