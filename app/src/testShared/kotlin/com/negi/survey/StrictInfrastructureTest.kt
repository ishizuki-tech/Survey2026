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

    private fun budgetSession(eval: Int = 1, followup: Int = 1, record: (String) -> Unit = {}) =
        StrictHarnessSession(record).also {
            it.configureBudget(StrictHarnessSession.RequestBudget("run-current", eval, followup))
        }

    @Test fun budgets_reserve_before_dispatch_and_never_refund() = runBlocking {
        for (phase in listOf("EVAL", "FOLLOWUP")) {
            val session = budgetSession()
            var dispatches = 0
            repeat(2) {
                runCatching {
                    val ticket = session.reserveRequest("run-current", phase)
                    dispatches++
                    session.confirmTerminal("native-terminated", null, ticket) {}
                }
            }
            assertEquals(1, dispatches)
            assertNotNull(session.failure)
            // Exhaustion closes all admissions, including the other phase.
            assertTrue(runCatching {
                session.reserveRequest("run-current", if (phase == "EVAL") "FOLLOWUP" else "EVAL")
            }.isFailure)
        }
        assertTrue(runCatching { budgetSession(0, 0).reserveRequest("run-current", "EVAL") }.isFailure)
    }

    @Test fun concurrent_reservation_admits_only_one_outstanding_ticket() {
        val session = budgetSession(eval = 3)
        val start = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val futures = (1..16).map {
                pool.submit<StrictHarnessSession.RequestTicket?> {
                    start.await()
                    runCatching { session.reserveRequest("run-current", "EVAL") }.getOrNull()
                }
            }
            start.countDown()
            val tickets = futures.mapNotNull { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(1, tickets.size)
            assertEquals(1, tickets.map { it.requestId }.toSet().size)
            assertNotNull(session.failure)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun sequential_successful_admissions_release_ownership_without_refunding_budgets() = runBlocking {
        val events = mutableListOf<String>()
        val session = budgetSession(eval = 2, followup = 1, record = events::add)
        for ((index, phase) in listOf("EVAL", "FOLLOWUP", "EVAL").withIndex()) {
            val ticket = checkNotNull(session.reserveRequest("run-current", phase))
            assertEquals(index + 1L, ticket.requestId)
            session.confirmTerminal("native-terminated", null, ticket) {}
        }
        assertNull(session.failure)
        assertEquals(3, events.count { it.contains("CONFIRMED native-terminal") })
        val error = runCatching { session.reserveRequest("run-current", "EVAL") }.exceptionOrNull()
        assertEquals("EVAL budget exhausted", error?.message)
    }

    @Test fun terminal_verification_retains_ownership_and_rejects_admission_or_duplicate_confirmation() = runBlocking {
        for (duplicate in listOf(false, true)) {
            val events = mutableListOf<String>()
            val session = budgetSession(eval = 2, record = events::add)
            val ticket = session.reserveRequest("run-current", "EVAL")
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var safepoints = 0
            val confirming = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching {
                    session.confirmTerminal("native-terminated", null, ticket) {
                        safepoints++; entered.complete(Unit); release.await()
                    }
                }
            }
            entered.await()
            val rejected = if (duplicate) runCatching {
                session.confirmTerminal("native-terminated", null, ticket) { safepoints++ }
            } else runCatching { session.reserveRequest("run-current", "FOLLOWUP") }
            assertTrue(rejected.isFailure)
            release.complete(Unit)
            assertTrue(confirming.await().isFailure)
            assertEquals(1, safepoints)
            assertEquals(1, events.count { it.contains("RESERVED request") })
            assertFalse(events.any { it.contains("CONFIRMED native-terminal") })
            assertTrue(runCatching { session.reserveRequest("run-current", "EVAL") }.isFailure)
        }
    }

    @Test fun failed_safepoint_keeps_admission_closed_and_cannot_be_confirmed_again() = runBlocking {
        val events = mutableListOf<String>()
        val session = budgetSession(eval = 2, record = events::add)
        val ticket = session.reserveRequest("run-current", "EVAL")
        var safepoints = 0
        assertTrue(runCatching {
            session.confirmTerminal("native-terminated", null, ticket) { safepoints++; error("unsafe") }
        }.isFailure)
        assertTrue(runCatching {
            session.confirmTerminal("native-terminated", null, ticket) { safepoints++ }
        }.isFailure)
        assertTrue(runCatching { session.reserveRequest("run-current", "FOLLOWUP") }.isFailure)
        assertEquals(1, safepoints)
        assertFalse(events.any { it.contains("CONFIRMED native-terminal") })
        assertEquals(StrictHarnessSession.CleanupStatus.CONFIRMED, session.terminalCleanup { true }.status)
        assertTrue(runCatching { session.reserveRequest("run-current", "EVAL") }.isFailure)
    }

    @Test fun cleanup_during_terminal_verification_never_reopens_admission() = runBlocking {
        val events = mutableListOf<String>()
        val session = budgetSession(eval = 2, record = events::add)
        val ticket = session.reserveRequest("run-current", "EVAL")
        val release = CompletableDeferred<Unit>()
        val confirming = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { session.confirmTerminal("native-terminated", null, ticket) { release.await() } }
        }
        val cleanupEntered = CompletableDeferred<Unit>()
        val cleanupRelease = CompletableDeferred<Unit>()
        val cleanup = async(start = CoroutineStart.UNDISPATCHED) {
            session.terminalCleanup { cleanupEntered.complete(Unit); cleanupRelease.await(); true }
        }
        cleanupEntered.await()
        assertTrue(runCatching { session.reserveRequest("run-current", "FOLLOWUP") }.isFailure)
        release.complete(Unit)
        assertTrue(confirming.await().isFailure)
        cleanupRelease.complete(Unit)
        assertEquals(StrictHarnessSession.CleanupStatus.CONFIRMED, cleanup.await().status)
        assertFalse(events.any { it.contains("CONFIRMED native-terminal") })
        assertTrue(runCatching { session.reserveRequest("run-current", "EVAL") }.isFailure)
    }

    @Test fun unknown_phase_and_stale_run_reject_before_dispatch() {
        for ((run, phase) in listOf("old-run" to "EVAL", "run-current" to null,
            "run-current" to "UNKNOWN", null to "FOLLOWUP")) {
            val session = budgetSession()
            var dispatches = 0
            assertTrue(runCatching { session.reserveRequest(run, phase); dispatches++ }.isFailure)
            assertEquals(0, dispatches)
            assertTrue(runCatching { session.reserveRequest("run-current", "EVAL") }.isFailure)
        }
    }

    @Test fun run_scoped_request_terminal_safepoint_and_cleanup() = runBlocking {
        val events = mutableListOf<String>()
        val session = budgetSession(record = events::add)
        val ticket = session.reserveRequest("run-current", "EVAL")
        session.confirmTerminal("native-terminated", null, ticket) {}
        val cleanup = session.terminalCleanup { true }
        assertSame(cleanup, session.terminalCleanup { false })
        assertTrue(events.all { it.startsWith("runId=run-current ") })
        assertTrue(events.any { it.contains("RESERVED request requestId=1 phase=EVAL") })
        val safepoint = events.indexOfFirst { it.contains("CONFIRMED safepoint requestId=1") }
        val terminal = events.indexOfFirst { it.contains("CONFIRMED native-terminal requestId=1") }
        assertTrue(safepoint >= 0 && terminal > safepoint)
        assertTrue(events.any { it.contains("CONFIRMED terminal-cleanup") })
        assertTrue(events.any { it.contains("REUSED terminal-cleanup CONFIRMED") })
        assertTrue(runCatching { session.reserveRequest("run-current", "FOLLOWUP") }.isFailure)
    }

    @Test fun stale_missing_and_duplicate_terminal_tickets_fail_closed() = runBlocking {
        for (kind in listOf("stale", "missing", "duplicate")) {
            val session = budgetSession()
            val current = session.reserveRequest("run-current", "EVAL")
            val ticket = when (kind) {
                "stale" -> budgetSession().reserveRequest("run-current", "EVAL")
                "missing" -> null
                else -> current.also { session.confirmTerminal("native-terminated", null, it) {} }
            }
            var safepoints = 0
            assertTrue(runCatching {
                session.confirmTerminal("native-terminated", null, ticket) { safepoints++ }
            }.isFailure)
            assertEquals(0, safepoints)
            assertNotNull(session.failure)
        }
    }

    @Test fun failed_native_terminal_or_safepoint_never_confirms_terminal() = runBlocking {
        for (failedSafepoint in listOf(false, true)) {
            val events = mutableListOf<String>()
            val session = budgetSession(record = events::add)
            val ticket = session.reserveRequest("run-current", "EVAL")
            assertTrue(runCatching {
                session.confirmTerminal(if (failedSafepoint) "native-terminated" else "logical-done", null, ticket) {
                    error("unsafe generation")
                }
            }.isFailure)
            assertFalse(events.any { it.contains("CONFIRMED native-terminal") })
            assertEquals(StrictHarnessSession.CleanupStatus.CONFIRMED, session.terminalCleanup { true }.status)
            assertTrue(runCatching { session.reserveRequest("run-current", "FOLLOWUP") }.isFailure)
        }
    }

    @Test fun stopped_session_and_logging_failure_cannot_dispatch() = runBlocking {
        val session = budgetSession()
        runCatching { session.checked("failure") { error("stop") } }
        assertTrue(runCatching { session.reserveRequest("run-current", "EVAL") }.isFailure)
        val logging = budgetSession(record = { if (it.contains("RESERVED")) error("disk full") })
        var dispatches = 0
        assertTrue(runCatching { logging.reserveRequest("run-current", "EVAL"); dispatches++ }.isFailure)
        assertEquals(0, dispatches)
        assertNotNull(logging.failure)
        assertTrue(runCatching { logging.reserveRequest("run-current", "FOLLOWUP") }.isFailure)
    }

    @Test fun optional_contract_validates_modes_before_resources_and_preserves_absence() {
        val valid = mapOf("STRICT_EVAL_LIMIT" to "2", "STRICT_FOLLOWUP_LIMIT" to "1",
            "STRICT_BUDGET_MODE" to "repository-requests", "RESULT_RUN_ID" to "run-current")
        assertEquals(StrictHarnessSession.RequestBudget("run-current", 2, 1),
            StrictHarnessSession.RequestBudget.fromArguments(valid, true, true))
        assertNull(StrictHarnessSession.RequestBudget.fromArguments(mapOf("RESULT_RUN_ID" to "legacy"), false, false))
        val invalid = listOf(mapOf("STRICT_EVAL_LIMIT" to null),
            valid + ("STRICT_BUDGET_MODE" to "native-calls"),
            valid + ("STRICT_EVAL_LIMIT" to "-1"), valid + ("STRICT_EVAL_LIMIT" to "bad"),
            valid - "STRICT_FOLLOWUP_LIMIT", valid - "RESULT_RUN_ID",
            valid + ("RESULT_RUN_ID" to "bad run"), valid + ("ITERATIONS" to "2"))
        for (args in invalid) {
            var resources = 0
            assertTrue(runCatching {
                StrictHarnessSession.RequestBudget.fromArguments(args, true, true); resources++
            }.isFailure)
            assertEquals(0, resources)
        }
        assertTrue(runCatching { StrictHarnessSession.RequestBudget.fromArguments(valid, false, true) }.isFailure)
        assertTrue(runCatching { StrictHarnessSession.RequestBudget.fromArguments(valid, true, false) }.isFailure)
    }

    @Test fun contract_cannot_rebind_started_or_stopped_sessions_and_legacy_events_stay_exact() = runBlocking {
        val events = mutableListOf<String>()
        val legacy = StrictHarnessSession(events::add)
        assertNull(legacy.reserveRequest(null, null))
        legacy.checked("request") {}
        legacy.confirmTerminal("native-terminated", null) {}
        assertEquals(listOf("BEGIN request", "CONFIRMED request", "BEGIN native-terminal", "CONFIRMED native-terminal"), events)
        assertTrue(runCatching { legacy.configureBudget(StrictHarnessSession.RequestBudget("late", 1, 1)) }.isFailure)
        val session = budgetSession()
        assertTrue(runCatching { session.configureBudget(StrictHarnessSession.RequestBudget("replacement", 9, 9)) }.isFailure)
        session.terminalCleanup { true }
        assertTrue(runCatching { session.configureBudget(StrictHarnessSession.RequestBudget("restart", 1, 1)) }.isFailure)
    }

    @Test fun expected_sampling_rejects_before_dispatch_and_preserves_phase_profiles() = runBlocking {
        val budget = StrictHarnessSession.RequestBudget("sampling", 1, 1, 1f, 0.3f)
        val session = StrictHarnessSession {}.also { it.configureBudget(budget) }
        for ((phase, value) in listOf("EVAL" to 1f, "FOLLOWUP" to 0.3f)) {
            val ticket = session.reserveRequest("sampling", phase, value)
            session.confirmTerminal("native-terminated", null, ticket) {}
        }
        for ((phase, value) in listOf("EVAL" to 0.3f, "FOLLOWUP" to 1f,
            "EVAL" to Float.NaN, "FOLLOWUP" to Float.POSITIVE_INFINITY, "EVAL" to null)) {
            val rejected = StrictHarnessSession {}.also { it.configureBudget(budget) }
            var dispatches = 0
            assertTrue(runCatching { rejected.reserveRequest("sampling", phase, value); dispatches++ }.isFailure)
            assertEquals(0, dispatches)
            assertTrue(runCatching { rejected.reserveRequest("sampling", "EVAL", 1f) }.isFailure)
        }
    }

    @Test fun sampling_arguments_are_optional_but_must_be_complete_and_finite() {
        val args = mapOf("STRICT_EVAL_LIMIT" to "1", "STRICT_FOLLOWUP_LIMIT" to "1",
            "STRICT_BUDGET_MODE" to "repository-requests", "RESULT_RUN_ID" to "sampling",
            "STRICT_EXPECTED_EVAL_TEMPERATURE" to "1.0", "STRICT_EXPECTED_FOLLOWUP_TEMPERATURE" to "0.3")
        assertEquals(StrictHarnessSession.RequestBudget("sampling", 1, 1, 1f, 0.3f),
            StrictHarnessSession.RequestBudget.fromArguments(args, true, true))
        for (invalid in listOf(args - "STRICT_EXPECTED_EVAL_TEMPERATURE",
            args + ("STRICT_EXPECTED_EVAL_TEMPERATURE" to "NaN"),
            args + ("STRICT_EXPECTED_FOLLOWUP_TEMPERATURE" to "Infinity"),
            args + ("STRICT_EXPECTED_FOLLOWUP_TEMPERATURE" to "bad"),
            args + ("STRICT_EXPECTED_EVAL_TEMPERATURE" to "3"))) {
            assertTrue(runCatching { StrictHarnessSession.RequestBudget.fromArguments(invalid, true, true) }.isFailure)
        }
        val legacy = StrictHarnessSession {}
        legacy.configureBudget(StrictHarnessSession.RequestBudget("legacy-sampling", 1, 1))
        assertNotNull(legacy.reserveRequest("legacy-sampling", "EVAL"))
    }

    @Test fun managed_and_legacy_success_require_identity_safepoint_before_releasing_request() = runBlocking {
        for (status in listOf("managed-completion", "native-terminated")) {
            val events = mutableListOf<String>()
            val session = budgetSession(record = events::add)
            val originalRuntime = Any()
            val currentRuntime = originalRuntime
            val ticket = session.reserveRequest("run-current", "EVAL")
            var safepoints = 0
            session.confirmTerminal(status, null, ticket) {
                check(currentRuntime === originalRuntime)
                safepoints++
            }
            assertEquals(1, safepoints)
            val safe = events.indexOfFirst { it.contains("CONFIRMED safepoint requestId=1") }
            val terminal = events.indexOfFirst { it.contains("CONFIRMED native-terminal requestId=1") }
            assertTrue(safe >= 0 && terminal > safe)
            assertNotNull(session.reserveRequest("run-current", "FOLLOWUP"))
            assertTrue(runCatching { session.reserveRequest("run-current", "EVAL") }.isFailure)
        }
        // The required callback also runs without the optional budget contract.
        var legacySafepoints = 0
        StrictHarnessSession {}.confirmTerminal("managed-completion", null) { legacySafepoints++ }
        assertEquals(1, legacySafepoints)
    }

    @Test fun repair_failure_unknown_status_or_any_error_stops_before_safepoint() = runBlocking {
        val rejected = listOf("managed-completion-repair-failed" to null, "unknown" to null,
            "" to null, "managed-completion" to "cancelled", "managed-completion" to "",
            "native-terminated" to "repair failed")
        for ((status, error) in rejected) {
            val events = mutableListOf<String>()
            val session = budgetSession(record = events::add)
            val ticket = session.reserveRequest("run-current", "EVAL")
            var safepoints = 0
            assertTrue(runCatching { session.confirmTerminal(status, error, ticket) { safepoints++ } }.isFailure)
            assertEquals(0, safepoints)
            assertFalse(events.any { it.contains("CONFIRMED native-terminal") })
            assertTrue(runCatching { session.reserveRequest("run-current", "FOLLOWUP") }.isFailure)
            var cleanupCalls = 0
            val cleanup = session.terminalCleanup { cleanupCalls++; true }
            assertSame(cleanup, session.terminalCleanup { cleanupCalls++; true })
            assertEquals(1, cleanupCalls)
        }
    }

    @Test fun managed_completion_cannot_confirm_failed_or_replaced_runtime_safepoint() = runBlocking {
        for (identityChanged in listOf(false, true)) {
            val events = mutableListOf<String>()
            val session = budgetSession(record = events::add)
            val ticket = session.reserveRequest("run-current", "EVAL")
            val originalRuntime = Any()
            assertTrue(runCatching {
                session.confirmTerminal("managed-completion", null, ticket) {
                    if (!identityChanged) error("No session safepoint")
                    val replacementRuntime = Any()
                    check(replacementRuntime === originalRuntime) { "Unexpected Engine replacement" }
                }
            }.isFailure)
            assertFalse(events.any { it.contains("CONFIRMED safepoint") || it.contains("CONFIRMED native-terminal") })
            assertTrue(runCatching { session.confirmTerminal("managed-completion", null, ticket) {} }.isFailure)
            assertTrue(runCatching { session.reserveRequest("run-current", "FOLLOWUP") }.isFailure)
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
