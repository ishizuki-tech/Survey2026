package com.negi.survey

import com.negi.survey.slm.ExperimentalEvalFormat
import com.negi.survey.slm.PromptPhase
import kotlinx.serialization.json.*
import java.math.BigDecimal

/** Test-only schema and independent raw-contract measurements; never changes policy admission. */
object ConstrainedEvalContract {
    internal fun fixtures(language: FixtureLanguage): List<SemanticFixture> =
        (FollowupSemanticFixtures.forLanguage(language, false) +
            FollowupSemanticFixtures.forLanguage(language, true)).distinctBy { it.fixtureId }

    fun format(phase: PromptPhase?, ids: List<String>): ExperimentalEvalFormat? =
        if (phase == PromptPhase.EVAL) ExperimentalEvalFormat(schema(ids).toString()) else null

    fun schema(ids: List<String>): JsonObject {
        require(ids.isNotEmpty() && ids.all { it.matches(Regex("[a-z][a-z0-9_]*")) } && ids.distinct().size == ids.size) {
            "Experiment requires an unambiguous existing canonical catalog."
        }
        return buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("score") { put("type", "integer"); put("minimum", 1); put("maximum", 100) }
                putJsonObject("missing_points") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "string"); put("enum", JsonArray(ids.map(::JsonPrimitive)))
                    }
                }
                putJsonObject("followup_needed") { put("type", "boolean") }
            }
            put("required", JsonArray(listOf("score", "missing_points", "followup_needed").map(::JsonPrimitive)))
            put("additionalProperties", false)
        }
    }

    fun measure(raw: String, ids: List<String>): JsonObject {
        val element = runCatching { Json.parseToJsonElement(raw.trim()) }.getOrNull()
        fun isJsonValue(value: JsonElement): Boolean = when (value) {
            is JsonObject -> value.values.all(::isJsonValue)
            is JsonArray -> value.all(::isJsonValue)
            JsonNull -> true
            is JsonPrimitive -> value.isString || value.booleanOrNull != null ||
                Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?").matches(value.content)
        }
        val jsonValid = element != null && isJsonValue(element)
        val obj = (element as? JsonObject)?.takeIf { jsonValid }
        val score = obj?.get("score") as? JsonPrimitive
        val flag = obj?.get("followup_needed") as? JsonPrimitive
        val points = obj?.get("missing_points") as? JsonArray
        val strings = points?.mapNotNull { (it as? JsonPrimitive)?.takeIf { it.isString }?.content }.orEmpty()
        val required = obj != null && listOf("score", "missing_points", "followup_needed").all(obj::containsKey)
        val numericScore = score?.takeUnless { it.isString }?.content?.toBigDecimalOrNull()
        val schemaIntegerType = numericScore != null && numericScore.stripTrailingZeros().scale() <= 0
        val schemaBounded = schemaIntegerType && numericScore!! >= BigDecimal.ONE && numericScore <= BigDecimal(100)
        val integerType = schemaIntegerType && score != null && '.' !in score.content &&
            numericScore!! >= BigDecimal(Int.MIN_VALUE) && numericScore <= BigDecimal(Int.MAX_VALUE)
        val booleanType = flag != null && !flag.isString && flag.booleanOrNull != null
        val arrayType = points != null && points.size == strings.size
        val bounded = integerType && schemaBounded
        val unknown = strings.filter { it !in ids }
        val duplicates = strings.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        val extra = obj?.keys.orEmpty() - setOf("score", "missing_points", "followup_needed")
        return buildJsonObject {
            put("jsonValid", jsonValid)
            put("strictJsonObject", obj != null)
            put("markdownFence", raw.trim().startsWith("```"))
            put("requiredFields", required)
            put("schemaIntegerType", schemaIntegerType); put("schemaIntegerBounds", schemaBounded)
            put("rawIntegerType", integerType); put("rawIntegerBounds", bounded)
            put("booleanType", booleanType); put("stringArrayType", arrayType)
            put("unknownIds", JsonArray(unknown.map(::JsonPrimitive)))
            put("duplicateIds", JsonArray(duplicates.map(::JsonPrimitive)))
            put("extraProperties", JsonArray(extra.map(::JsonPrimitive)))
            // uniqueItems is deliberately absent: LLGuidance does not document support.
            put("schemaCompliant", obj != null && required && schemaBounded && booleanType && arrayType && unknown.isEmpty() && extra.isEmpty())
            put("rawContractCompliant", obj != null && required && bounded && booleanType && arrayType && unknown.isEmpty() && extra.isEmpty())
            put("canonicalIdsValid", arrayType && unknown.isEmpty() && duplicates.isEmpty())
        }
    }
}
