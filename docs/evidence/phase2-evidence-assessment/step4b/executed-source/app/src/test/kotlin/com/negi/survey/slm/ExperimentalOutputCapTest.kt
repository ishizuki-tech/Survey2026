package com.negi.survey.slm

import com.negi.survey.config.SurveyConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ExperimentalOutputCapTest {
    @Test fun default_clamp_explicit_override_and_no_request_leakage() {
        val ordinary = ExperimentalEvalFormat("{}")
        val experiment = ordinary.copy(outputTokenCap = 256)
        assertEquals(64, effectiveRequestOutputCap())
        assertEquals(64, effectiveRequestOutputCap(256))
        assertEquals(64, effectiveRequestOutputCap(256, ordinary))
        assertEquals(256, effectiveRequestOutputCap(format = experiment))
        assertEquals(64, effectiveRequestOutputCap(format = ordinary))
        assertEquals(1, effectiveRequestOutputCap(0))
        assertEquals(2, effectiveRequestOutputCap(2))
        assertThrows(IllegalArgumentException::class.java) { ExperimentalEvalFormat("{}", 128) }
    }

    @Test fun experimental_cap_requires_explicit_eval_owner_and_cannot_reach_followup() = runBlocking {
        val repo = LiteRtRepository(Model("unused", "/no-model"), SurveyConfig(graph = SurveyConfig.Graph("Start")))
        val format = ExperimentalEvalFormat("{}", 256)
        val trace = RepositoryTraceContext("test", "Q15", PromptPhase.EVAL) { }
        assertNotNull(repo.request("same", trace, null, format))
        try { repo.request("same", null, null, format); fail("Missing EVAL owner") } catch (_: IllegalArgumentException) { }
        try { repo.request("same", trace.copy(phase = PromptPhase.FOLLOWUP), null, format); fail("FOLLOWUP") } catch (_: IllegalArgumentException) { }
        assertNotNull(repo.request("same", trace.copy(phase = PromptPhase.FOLLOWUP), null, null))
        assertEquals(64, effectiveRequestOutputCap())
    }
}
