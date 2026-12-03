package com.negi.survey.slm

import com.negi.survey.config.SurveyConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Exercises the real cold-flow admission boundary without collecting or initializing a runtime. */
class ConstrainedEvalAdmissionTest {
    private val model = Model("unused", "/no-model")
    private val config = SurveyConfig(graph = SurveyConfig.Graph("Start"))
    private val format = ExperimentalEvalFormat("{}")
    private fun trace(phase: PromptPhase) = RepositoryTraceContext("test", "Q15", phase) { }

    @Test fun ordinary_tools_and_constrained_no_tools_remain_eligible() = runBlocking {
        assertNotNull(LiteRtRepository(model, config, tools = listOf(Any())).request("same", trace(PromptPhase.EVAL), null, null))
        assertNotNull(LiteRtRepository(model, config).request("same", trace(PromptPhase.EVAL), null, format))
    }

    @Test fun configured_tools_are_snapshotted_and_rejected_before_flow_creation() = runBlocking {
        val input = mutableListOf<Any>(Any())
        val repository = LiteRtRepository(model, config, tools = input)
        input.clear()
        try { repository.request("same", trace(PromptPhase.EVAL), null, format); fail("tools") }
        catch (_: IllegalArgumentException) { }
        assertNotNull(repository.request("same", trace(PromptPhase.EVAL), null, null))
        val initiallyEmpty = mutableListOf<Any>()
        val eligible = LiteRtRepository(model, config, tools = initiallyEmpty)
        initiallyEmpty += Any()
        assertNotNull(eligible.request("same", trace(PromptPhase.EVAL), null, format))
    }

    @Test fun followup_cannot_receive_eval_format() = runBlocking {
        val repository = LiteRtRepository(model, config)
        try { repository.request("same", trace(PromptPhase.FOLLOWUP), null, format); fail("FOLLOWUP") }
        catch (_: IllegalArgumentException) { }
        assertNotNull(repository.request("same", trace(PromptPhase.FOLLOWUP), null, null))
    }
}
