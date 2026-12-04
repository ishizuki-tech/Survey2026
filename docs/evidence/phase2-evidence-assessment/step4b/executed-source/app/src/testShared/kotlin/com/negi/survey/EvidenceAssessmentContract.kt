package com.negi.survey

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.negi.survey.config.RequiredComponent
import com.negi.survey.slm.ExperimentalEvalFormat
import java.io.StringReader
import kotlinx.serialization.json.*

/** One fixed candidate; provenance is necessary but does not prove semantic sufficiency. */
internal object EvidenceAssessmentContract {
    const val INSTRUCTION = """Assess every required component independently from respondent answers only.
For each component first extract a short exact contiguous quotation, preserving negation and conditions, then assign status.
supplied: explicit relevant information sufficiently answers the component. ambiguous: relevant information exists but is unclear or insufficient. Both require nonblank evidence copied exactly from one respondent answer, at most 256 Unicode code points.
missing: no relevant information is provided; evidence must be an empty string.
Do not infer unmentioned details or treat an unresolved reference as identifying its referent. A genuine quotation can still be irrelevant or insufficient. Do not demand detail beyond the component description.
Only original_answer and answered_responses are evidence sources. Questions and catalog descriptions are not evidence.
Return only one JSON object with components, every canonical ID exactly once, and evidence then status for each. No score, explanation, question, or markdown."""

    private fun catalog(ids: List<String>) {
        require(ids.isNotEmpty() && ids.distinct().size == ids.size && ids.all { it.matches(Regex("[a-z][a-z0-9_]*")) })
    }

    fun schema(ids: List<String>): JsonObject {
        catalog(ids)
        return buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("components") {
                    put("type", "object")
                    putJsonObject("properties") {
                        ids.forEach { id -> putJsonObject(id) {
                            put("type", "object")
                            putJsonObject("properties") {
                                putJsonObject("evidence") { put("type", "string") }
                                putJsonObject("status") {
                                    put("type", "string")
                                    put("enum", JsonArray(listOf("supplied", "missing", "ambiguous").map(::JsonPrimitive)))
                                }
                            }
                            put("required", JsonArray(listOf("evidence", "status").map(::JsonPrimitive)))
                            put("additionalProperties", false)
                        } }
                    }
                    put("required", JsonArray(ids.map(::JsonPrimitive)))
                    put("additionalProperties", false)
                }
            }
            put("required", JsonArray(listOf(JsonPrimitive("components"))))
            put("additionalProperties", false)
        }
    }

    fun format(ids: List<String>) = ExperimentalEvalFormat(schema(ids).toString(), 256)

    fun prompt(question: String, answer: String, components: List<RequiredComponent>, answeredResponses: List<String> = emptyList()): String {
        require(question.isNotBlank() && components.all { it.text.isNotBlank() })
        catalog(components.map { it.id })
        return INSTRUCTION + "\nINPUT:\n" + buildJsonObject {
            put("question", question); put("original_answer", answer)
            put("answered_responses", JsonArray(answeredResponses.map(::JsonPrimitive)))
            putJsonObject("required_component_catalog") { components.forEach { put(it.id, it.text) } }
        }
    }

    private fun validUnicode(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c.isHighSurrogate()) {
                if (i >= text.length || !text[i++].isLowSurrogate()) return false
            } else if (c.isLowSurrogate()) return false
        }
        return true
    }

    /** Unicode White_Space is explicit and stable; matching itself never transforms text. */
    private fun whitespace(cp: Int): Boolean = cp in 0x9..0xd || cp == 0x20 || cp == 0x85 || cp == 0xa0 ||
        cp == 0x1680 || cp in 0x2000..0x200a || cp == 0x2028 || cp == 0x2029 || cp == 0x202f || cp == 0x205f || cp == 0x3000

    fun parse(raw: String, ids: List<String>, originalAnswer: String, answeredResponses: List<String> = emptyList(), validateEvidence: Boolean = true): ComponentAssessment = try {
        catalog(ids)
        val sources = listOf(originalAnswer) + answeredResponses
        check(validUnicode(raw) && sources.all(::validUnicode)) { "Invalid Unicode" }
        val supplied = linkedSetOf<String>(); val missing = linkedSetOf<String>(); val ambiguous = linkedSetOf<String>()
        val seen = linkedSetOf<String>()
        JsonReader(StringReader(raw)).use { r ->
            r.strictness = Strictness.STRICT
            r.beginObject()
            check(r.hasNext() && r.nextName() == "components") { "Expected components only" }
            r.beginObject()
            while (r.hasNext()) {
                val id = r.nextName()
                check(validUnicode(id) && seen.add(id) && id in ids) { "Unknown or duplicate component" }
                r.beginObject()
                val fields = linkedSetOf<String>(); var evidence: String? = null; var status: String? = null
                while (r.hasNext()) {
                    val key = r.nextName()
                    check(fields.add(key) && key in setOf("evidence", "status")) { "Unknown or duplicate field" }
                    check(r.peek() == JsonToken.STRING) { "Expected string" }
                    val value = r.nextString()
                    check(validUnicode(value)) { "Invalid Unicode" }
                    when (key) { "evidence" -> evidence = value; "status" -> status = value }
                }
                r.endObject()
                check(fields == setOf("evidence", "status")) { "Incomplete component" }
                val quote = checkNotNull(evidence)
                check(!validateEvidence || quote.codePointCount(0, quote.length) <= 256) { "Evidence too long" }
                when (status) {
                    "missing" -> { check(!validateEvidence || quote.isEmpty()) { "Missing requires empty evidence" }; missing += id }
                    "supplied", "ambiguous" -> {
                        check(!validateEvidence || (quote.isNotEmpty() && quote.codePoints().anyMatch { !whitespace(it) })) { "Blank evidence" }
                        check(!validateEvidence || sources.any { quote in it }) { "Evidence absent from respondent sources" }
                        if (status == "supplied") supplied += id else ambiguous += id
                    }
                    else -> error("Unknown status")
                }
            }
            r.endObject()
            check(!r.hasNext()) { "Unexpected or duplicate root property" }
            r.endObject()
            check(r.peek() == JsonToken.END_DOCUMENT && seen == ids.toSet()) { "Incomplete assessment or trailing JSON" }
        }
        ComponentAssessment(if (missing.isEmpty() && ambiguous.isEmpty()) ComponentAssessmentDecision.ACHIEVED else ComponentAssessmentDecision.GENERATE,
            supplied, missing, ambiguous)
    } catch (e: Exception) {
        ComponentAssessment(ComponentAssessmentDecision.FAILURE, error = e.message ?: e.javaClass.simpleName)
    }
}

/** Exactly eight fixtures and sixteen matched requests; expectations remain in the existing corpus. */
internal object EvidenceAssessmentFixtures {
    val swahiliIds = listOf("Q14b_PARTIAL_FREQUENCY", "Q14b_COMPLETE", "Q15_PARTIAL_REASON", "Q15_PARTIAL",
        "Q14b_PARTIAL_ANIMALS", "Q14b_UNHELPFUL", "Q15_COMPLETE")
    fun fixtures(language: FixtureLanguage) = ComponentAssessmentFixtures.fixtures(language).filter {
        it.fixtureId in if (language == FixtureLanguage.SWAHILI) swahiliIds else listOf("Q15_PARTIAL")
    }
}
