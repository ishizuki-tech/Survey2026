package com.negi.survey

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.negi.survey.config.RequiredComponent
import com.negi.survey.slm.ExperimentalEvalFormat
import java.io.StringReader
import kotlinx.serialization.json.*

/** Shadow-only decisions; these values never enter production admission or survey state. */
internal enum class ComponentAssessmentDecision { ACHIEVED, GENERATE, FAILURE }

internal data class ComponentAssessment(
    val decision: ComponentAssessmentDecision,
    val supplied: Set<String> = emptySet(),
    val missing: Set<String> = emptySet(),
    val ambiguous: Set<String> = emptySet(),
    val error: String? = null,
) {
    val unresolved: Set<String> get() = missing + ambiguous
    val valid: Boolean get() = decision != ComponentAssessmentDecision.FAILURE
}

internal object ComponentAssessmentContract {
    const val INSTRUCTION = """Assess every required component independently using only the respondent evidence.
supplied: the original answer or answered context explicitly provides relevant, sufficient information for that component.
missing: no relevant information for that component is provided.
ambiguous: relevant information is present, but its meaning is unclear or insufficient to establish the component.
Do not assume unmentioned details from usual practices or general knowledge. A concise answer can be sufficient; do not require information beyond the component description.
Return one JSON object with only components. Include every canonical component ID exactly once and assign exactly one status: supplied, missing, or ambiguous. Do not output a score, a question, an explanation, or markdown."""

    private fun requireCatalog(ids: List<String>) {
        require(ids.isNotEmpty() && ids.distinct().size == ids.size &&
            ids.all { it.matches(Regex("[a-z][a-z0-9_]*")) }) { "An unambiguous canonical component catalog is required." }
    }

    fun schema(ids: List<String>): JsonObject {
        requireCatalog(ids)
        return buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("components") {
                    put("type", "object")
                    putJsonObject("properties") {
                        for (id in ids) putJsonObject(id) {
                            put("type", "string")
                            put("enum", JsonArray(listOf("supplied", "missing", "ambiguous").map(::JsonPrimitive)))
                        }
                    }
                    put("required", JsonArray(ids.map(::JsonPrimitive)))
                    put("additionalProperties", false)
                }
            }
            put("required", JsonArray(listOf(JsonPrimitive("components"))))
            put("additionalProperties", false)
        }
    }

    fun format(ids: List<String>): ExperimentalEvalFormat = ExperimentalEvalFormat(schema(ids).toString())

    fun prompt(question: String, answer: String, catalog: List<RequiredComponent>, answeredContext: String = ""): String {
        require(question.isNotBlank()) { "The actual survey question is required before inference." }
        requireCatalog(catalog.map { it.id })
        require(catalog.all { it.text.isNotBlank() })
        return INSTRUCTION + "\nINPUT:\n" + buildJsonObject {
            put("question", question)
            put("original_answer", answer)
            put("answered_context", answeredContext)
            putJsonObject("required_component_catalog") { catalog.forEach { put(it.id, it.text) } }
        }
    }

    /** Streaming names are checked before map/set conversion, including escaped duplicate names. */
    fun parse(raw: String, ids: List<String>): ComponentAssessment = try {
        requireCatalog(ids)
        val supplied = linkedSetOf<String>()
        val missing = linkedSetOf<String>()
        val ambiguous = linkedSetOf<String>()
        val seen = linkedSetOf<String>()
        JsonReader(StringReader(raw)).use { reader ->
            reader.strictness = Strictness.STRICT
            check(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a complete JSON object." }
            reader.beginObject()
            check(reader.hasNext() && reader.nextName() == "components") { "Expected components only." }
            check(reader.peek() == JsonToken.BEGIN_OBJECT) { "components must be an object." }
            reader.beginObject()
            while (reader.hasNext()) {
                val id = reader.nextName()
                check(seen.add(id)) { "Duplicate component key: $id" }
                check(id in ids) { "Unknown component key: $id" }
                check(reader.peek() == JsonToken.STRING) { "Component status must be a JSON string." }
                when (val status = reader.nextString()) {
                    "supplied" -> supplied += id
                    "missing" -> missing += id
                    "ambiguous" -> ambiguous += id
                    else -> error("Unknown component status: $status")
                }
            }
            reader.endObject()
            check(!reader.hasNext()) { "Unexpected root property or duplicate components key." }
            reader.endObject()
            check(reader.peek() == JsonToken.END_DOCUMENT) { "Trailing or incomplete JSON." }
            check(seen == ids.toSet()) { "Missing component keys." }
        }
        ComponentAssessment(
            if (missing.isEmpty() && ambiguous.isEmpty()) ComponentAssessmentDecision.ACHIEVED else ComponentAssessmentDecision.GENERATE,
            supplied, missing, ambiguous,
        )
    } catch (error: Exception) {
        ComponentAssessment(ComponentAssessmentDecision.FAILURE, error = error.message ?: error.javaClass.simpleName)
    }
}

/** Frozen regression selection and per-component expectations; never rendered in model prompts. */
internal object ComponentAssessmentFixtures {
    val swahiliIds = listOf("Q14b_PARTIAL_ANIMALS", "Q14b_PARTIAL_FREQUENCY", "Q15_PARTIAL_REASON", "Q15_PARTIAL",
        "Q14b_COMPLETE", "Q15_COMPLETE", "Q14b_UNHELPFUL", "Q15_UNHELPFUL")
    val englishIds = listOf("Q14b_PARTIAL", "Q15_PARTIAL", "Q14b_COMPLETE", "Q15_COMPLETE")

    fun fixtures(language: FixtureLanguage): List<SemanticFixture> {
        val source = ConstrainedEvalContract.fixtures(language).associateBy { it.fixtureId }
        return (if (language == FixtureLanguage.SWAHILI) swahiliIds else englishIds).map { source.getValue(it) }
    }

    fun expectedStatuses(fixture: SemanticFixture, ids: List<String>): Map<String, Set<String>> = ids.associateWith { id ->
        when {
            fixture.category == FixtureCategory.COMPLETE -> setOf("supplied")
            fixture.expectedMissingIds != null -> if (id in fixture.expectedMissingIds) setOf("missing") else setOf("supplied")
            id in fixture.requiredMissingIds -> setOf("missing")
            fixture.fixtureId == "Q14b_PARTIAL" && id == "feeding_frequency" -> setOf("supplied", "missing", "ambiguous")
            else -> error("No frozen component expectation for ${fixture.fixtureId}/$id")
        }
    }
}
