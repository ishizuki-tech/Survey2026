package com.negi.survey

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.Description
import org.junit.runners.model.Statement

class StrictInfrastructureTest {
    @Test fun failure_allows_cleanup_once_and_never_reopens_admission() = runBlocking {
        val events = mutableListOf<String>()
        val session = StrictHarnessSession(events::add)
        val original = IllegalStateException("inference failed")
        var cleanupCalls = 0
        var forbiddenCalls = 0
        assertSame(original, runCatching { session.checked("inference") { throw original } }.exceptionOrNull())
        val result = session.terminalCleanup { cleanupCalls++; true }
        assertEquals(StrictHarnessSession.CleanupStatus.CONFIRMED, result.status)
        assertSame(result, session.terminalCleanup { cleanupCalls++; true })
        for (stage in listOf("init", "inference", "fallback", "fixture")) {
            assertSame(original, runCatching { session.checked(stage) { forbiddenCalls++ } }.exceptionOrNull())
        }
        assertSame(original, session.failure)
        assertEquals(1, cleanupCalls)
        assertEquals(0, forbiddenCalls)
        assertTrue(events.indexOfFirst { it.startsWith("STOP inference") } < events.indexOf("BEGIN terminal-cleanup"))
    }

    @Test fun cleanup_failure_preserves_original_and_does_not_retry() = runBlocking {
        val session = StrictHarnessSession {}
        val original = IllegalStateException("original")
        val cleanup = IllegalArgumentException("close failed")
        runCatching { session.checked("request") { throw original } }
        var calls = 0
        val outcome = session.terminalCleanup { calls++; throw cleanup }
        assertEquals(StrictHarnessSession.CleanupStatus.FAILED, outcome.status)
        assertSame(cleanup, outcome.error)
        assertSame(original, session.failure)
        assertTrue(original.suppressed.contains(cleanup))
        assertSame(outcome, session.terminalCleanup { calls++; true })
        assertEquals(1, calls)
    }

    @Test fun cleanup_timeout_is_unconfirmed_and_cannot_admit_work_or_retry() = runBlocking {
        val events = mutableListOf<String>()
        val session = StrictHarnessSession(events::add)
        var cleanupCalls = 0
        var inferenceCalls = 0
        val result = session.terminalCleanup {
            cleanupCalls++
            withTimeout(1) { awaitCancellation() }
        }
        assertEquals(StrictHarnessSession.CleanupStatus.UNCONFIRMED, result.status)
        assertTrue(events.any { it.startsWith("UNCONFIRMED terminal-cleanup") })
        assertSame(result, session.terminalCleanup { cleanupCalls++; true })
        assertTrue(runCatching { session.checked("inference") { inferenceCalls++ } }.isFailure)
        assertEquals(1, cleanupCalls)
        assertEquals(0, inferenceCalls)
    }

    @Test fun explicit_unconfirmed_cleanup_never_becomes_success_on_repeat() = runBlocking {
        val session = StrictHarnessSession {}
        var calls = 0
        val result = session.terminalCleanup { calls++; false }
        assertEquals(StrictHarnessSession.CleanupStatus.UNCONFIRMED, result.status)
        assertSame(result, session.terminalCleanup { calls++; true })
        assertEquals(1, calls)
    }

    @Test fun healthy_cleanup_closes_admission_permanently() = runBlocking {
        val session = StrictHarnessSession {}
        var inferences = 0
        var cleanups = 0
        session.checked("inference") { inferences++ }
        assertEquals(StrictHarnessSession.CleanupStatus.CONFIRMED,
            session.terminalCleanup { cleanups++; true }.status)
        assertTrue(runCatching { session.checked("inference") { inferences++ } }.isFailure)
        assertEquals(1, inferences)
        assertEquals(1, cleanups)
    }

    @Test fun concurrent_teardown_calls_join_one_cleanup_in_order() = runBlocking {
        val session = StrictHarnessSession {}
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        var calls = 0
        val first = async {
            session.terminalCleanup {
                calls++; events += "cleanup entered"; entered.complete(Unit)
                release.await(); events += "cleanup confirmed"; true
            }
        }
        entered.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            session.terminalCleanup { calls++; true }
        }
        assertFalse(second.isCompleted)
        release.complete(Unit)
        assertSame(first.await(), second.await())
        assertEquals(listOf("cleanup entered", "cleanup confirmed"), events)
        assertEquals(1, calls)
    }

    @Test fun cancelled_owner_still_finishes_authorized_terminal_cleanup() = runBlocking {
        val session = StrictHarnessSession {}
        var calls = 0
        var result: StrictHarnessSession.CleanupOutcome? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() }
            finally { result = session.terminalCleanup { calls++; true } }
        }
        job.cancelAndJoin()
        assertEquals(StrictHarnessSession.CleanupStatus.CONFIRMED, result?.status)
        assertEquals(1, calls)
        assertSame(result, session.terminalCleanup { calls++; true })
        assertEquals(1, calls)
    }

    @Test fun strict_guard_rejects_unsupported_method_before_model_and_runtime() {
        val events = mutableListOf<String>()
        var modelCalls = 0
        var initCalls = 0
        val guard = StrictRuntimeMethodRule({ true }, { it.methodName == "fixtures" }, events::add)
        val resourceAndTest = object : Statement() {
            override fun evaluate() { modelCalls++; initCalls++ }
        }
        val error = runCatching {
            guard.apply(resourceAndTest, Description.createTestDescription("Runner", "issue77")).evaluate()
        }.exceptionOrNull()
        assertTrue(error is AssumptionViolatedException)
        assertTrue(events.single().contains("STRICT_RUNTIME_REJECTED Runner#issue77"))
        assertEquals(0, modelCalls)
        assertEquals(0, initCalls)
    }

    @Test fun strict_supported_and_default_nonstrict_methods_keep_normal_order() {
        for ((strict, method) in listOf(true to "fixtures", false to "issue77")) {
            val events = mutableListOf<String>()
            val guard = StrictRuntimeMethodRule({ strict }, { it.methodName == "fixtures" }, events::add)
            guard.apply(object : Statement() {
                override fun evaluate() { events += "model"; events += "init"; events += method }
            }, Description.createTestDescription("Runner", method)).evaluate()
            assertEquals(listOf("model", "init", method), events)
        }
    }

    private data class Fixture(val id: String, val node: String)
    private val fixtures = listOf(
        Fixture("Q12_PARTIAL", "Q12"), Fixture("Q13_PARTIAL", "Q13"),
        Fixture("Q14b_COMPLETE", "Q14b"), Fixture("Q15_COMPLETE", "Q15"),
        Fixture("Q12_COMPLETE", "Q12"),
    )
    private fun selected(ids: String? = null, nodes: String? = null) =
        selectFixtures(fixtures, ids, nodes, Fixture::id, Fixture::node)

    @Test fun fixture_ids_select_issue98_controls_in_original_order() {
        assertEquals(listOf("Q14b_COMPLETE", "Q15_COMPLETE"),
            selected(ids = "Q15_COMPLETE, Q14b_COMPLETE").map { it.id })
    }

    @Test fun node_ids_select_future_issue99_fixtures_in_original_order() {
        assertEquals(listOf("Q12_PARTIAL", "Q13_PARTIAL", "Q12_COMPLETE"),
            selected(nodes = "Q13,Q12").map { it.id })
    }

    @Test fun absent_selection_preserves_the_exact_full_suite() { assertSame(fixtures, selected()) }

    @Test fun unknown_or_empty_selection_fails_explicitly() {
        for (value in listOf("", " ", ",", "Q12,", "Q99")) {
            assertTrue(value, runCatching { selected(nodes = value) }.isFailure)
        }
        assertTrue(runCatching { selected(ids = "Q99_COMPLETE") }.isFailure)
        assertTrue(runCatching { selected(ids = "") }.isFailure)
    }

    @Test fun conflicting_selectors_fail_instead_of_running_full_suite() {
        assertTrue(runCatching { selected(ids = "Q12_PARTIAL", nodes = "Q12") }.isFailure)
    }
}
