package com.negi.survey

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class EvidenceAssessmentContractTest {
    private val ids = listOf("animals", "feeding_frequency")
    private fun body(evidence: String, status: String = "supplied") = buildJsonObject {
        putJsonObject("components") {
            putJsonObject("animals") { put("evidence", evidence); put("status", status) }
            putJsonObject("feeding_frequency") { put("evidence", ""); put("status", "missing") }
        }
    }.toString()
    private fun parse(raw: String, answer: String = "cows every day", history: List<String> = emptyList()) =
        EvidenceAssessmentContract.parse(raw, ids, answer, history)
    private fun invalid(raw: String, answer: String = "cows every day") = assertEquals(ComponentAssessmentDecision.FAILURE, parse(raw, answer).decision)

    @Test fun exact_sources_and_each_status_are_distinct() {
        val supplied = parse(body("cows"))
        assertEquals(ComponentAssessmentDecision.GENERATE, supplied.decision)
        assertEquals(setOf("animals"), supplied.supplied)
        assertEquals(setOf("feeding_frequency"), supplied.missing)
        assertEquals(setOf("animals"), parse(body("cows", "ambiguous")).ambiguous)
        assertTrue(parse(body("chickens"), "unknown", listOf("chickens")).valid)
        val complete = """{"components":{"animals":{"evidence":"cows","status":"supplied"},"feeding_frequency":{"evidence":"every day","status":"supplied"}}}"""
        assertEquals(ComponentAssessmentDecision.ACHIEVED, parse(complete).decision)
    }

    @Test fun invalid_evidence_never_becomes_missing_or_achieved() {
        for (status in listOf("supplied", "ambiguous")) {
            for (quote in listOf("", " ", "\u0085\u00a0\u2003", "goats", "COWS", "cows  every day")) invalid(body(quote, status))
        }
        invalid(body("cows", "missing")); invalid(body("cows", "unknown"))
        invalid(body("question text")); invalid(body("component description")); invalid(body("expected answer"))
        assertFalse(parse(body("cows"), "co", listOf("ws")).valid)
        assertFalse(parse(body("é"), "e\u0301").valid)
        assertTrue(parse(body("e\u0301"), "e\u0301").valid)
    }

    @Test fun unicode_scalars_and_code_point_limit_are_exact() {
        val quote = "\uD83D\uDC04".repeat(256)
        assertTrue(parse(body(quote), quote).valid)
        invalid(body(quote + "x"), quote + "x")
        invalid(body("\uD800"), "\uD800")
        invalid(body("cows").replace("cows", "\\uD800"))
        invalid(body("cows"), "\uDC00")
    }

    @Test fun duplicates_unknowns_incomplete_and_nonstring_values_fail_closed() {
        val raw = body("cows")
        val mutations = listOf("", "{}", "[]", "null", raw.dropLast(1), raw + "{}", "```json\n$raw\n```",
            raw.replace("\"components\":", "\"extra\":{},\"components\":"),
            raw.dropLast(1) + ",\"components\":{}}",
            raw.replace("\"animals\":", "\"other\":"),
            raw.replace("\"animals\":", "\"animals\":{},\"animals\":"),
            raw.replace("\"animals\":", "\"\\u0061nimals\":{},\"animals\":"),
            raw.replace("\"evidence\":\"cows\"", "\"evidence\":\"cows\",\"evidence\":\"cows\""),
            raw.replace("\"status\":\"supplied\"", "\"status\":\"missing\",\"status\":\"supplied\""),
            raw.replace("\"status\":\"supplied\"", "\"status\":\"supplied\",\"extra\":\"x\""),
            raw.replace("\"evidence\":\"cows\"", "\"evidence\":null"),
            raw.replace("\"status\":\"supplied\"", "\"status\":true"),
            """{"components":{"animals":{"evidence":"cows","status":"supplied"}}}""")
        mutations.forEach { invalid(it) }
    }

    @Test fun genuine_irrelevant_or_negated_quotes_are_not_semantically_verified() {
        assertTrue(parse(body("cows"), "I do not feed cows").valid)
        assertTrue(parse(body("cows"), "The question mentions cows").valid)
    }
}
