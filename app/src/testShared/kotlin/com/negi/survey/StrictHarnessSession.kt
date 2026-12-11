package com.negi.survey

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Fail-closed test admission; lifecycle authority remains with the production runtime. */
class StrictHarnessSession(private val record: (String) -> Unit) {
    /** Repository admissions only: SDK-internal sends and other runtime owners are not bounded. */
    data class RequestBudget(
        val runId: String, val eval: Int, val followup: Int,
        val expectedEvalTemperature: Float? = null, val expectedFollowupTemperature: Float? = null,
    ) {
        init {
            require(runId.matches(Regex("[A-Za-z0-9_.-]{1,100}"))) { "Invalid strict run ID" }
            require(eval >= 0 && followup >= 0) { "Negative request budget" }
            require((expectedEvalTemperature == null) == (expectedFollowupTemperature == null)) {
                "Both sampling expectations are required"
            }
            for (value in listOfNotNull(expectedEvalTemperature, expectedFollowupTemperature)) {
                require(value.isFinite() && value in 0f..2f) { "Invalid sampling expectation" }
            }
        }

        companion object {
            val ARGUMENTS = listOf("STRICT_EVAL_LIMIT", "STRICT_FOLLOWUP_LIMIT", "STRICT_BUDGET_MODE",
                "STRICT_EXPECTED_EVAL_TEMPERATURE", "STRICT_EXPECTED_FOLLOWUP_TEMPERATURE")

            /**
             * Opt in with both phase limits, STRICT_BUDGET_MODE=repository-requests and
             * RESULT_RUN_ID. Validate before model/activity rules; absence preserves legacy behavior.
             */
            fun fromArguments(args: Map<String, String?>, strict: Boolean, supported: Boolean): RequestBudget? {
                if (ARGUMENTS.none { args.containsKey(it) }) return null
                require(strict && supported) { "Budget requires the supported strict GPU fixture method" }
                require(args["STRICT_BUDGET_MODE"] == "repository-requests") { "Unsupported budget mode" }
                require(args["ITERATIONS"] == null || args["ITERATIONS"] == "1") { "Budget requires one iteration" }
                fun expected(key: String): Float? = if (args.containsKey(key))
                    requireNotNull(args[key]?.toFloatOrNull()) { "Invalid sampling expectation: $key" }
                    else null
                return RequestBudget(
                    requireNotNull(args["RESULT_RUN_ID"]) { "Budget requires RESULT_RUN_ID" },
                    requireNotNull(args["STRICT_EVAL_LIMIT"]?.toIntOrNull()) { "Invalid EVAL budget" },
                    requireNotNull(args["STRICT_FOLLOWUP_LIMIT"]?.toIntOrNull()) { "Invalid FOLLOWUP budget" },
                    expected("STRICT_EXPECTED_EVAL_TEMPERATURE"), expected("STRICT_EXPECTED_FOLLOWUP_TEMPERATURE"),
                )
            }
        }
    }

    class RequestTicket internal constructor(val runId: String, val requestId: Long, val phase: String)

    private var budget: RequestBudget? = null
    private var usedEval = 0
    private var usedFollowup = 0
    private var sequence = 0L
    private var started = false
    private var pending: RequestTicket? = null
    private var confirming = false

    val budgeted: Boolean get() = synchronized(lock) { budget != null }

    /** Install once before initialization. Reconfiguration cannot reopen or replace a session. */
    fun configureBudget(value: RequestBudget?) = synchronized(lock) {
        if (value != null) {
            check(!started && !stopped && budget == null) { "Strict budget already bound or session started" }
            budget = value
            emit("BUDGET unit=repository-requests eval=${value.eval} followup=${value.followup}")
        }
    }

    private fun emit(event: String) {
        val runId = synchronized(lock) { budget?.runId }
        record(if (runId == null) event else "runId=$runId $event")
    }

    /** Atomically consume a non-refundable admission before calling/collecting the repository. */
    fun reserveRequest(
        runId: String?, phase: String?, effectiveTemperature: Float? = null,
    ): RequestTicket? = synchronized(lock) {
        try {
            check(!stopped) { "Strict harness stopped" }
            started = true
            val limits = budget ?: return@synchronized null
            check(pending == null) { "A strict request still owns the session" }
            check(runId == limits.runId) { "Stale strict run identity" }
            val expected = when (phase) {
                "EVAL" -> limits.expectedEvalTemperature
                "FOLLOWUP" -> limits.expectedFollowupTemperature
                else -> error("Unknown strict request phase: $phase")
            }
            if (expected != null) check(effectiveTemperature == expected && effectiveTemperature.isFinite()) {
                "Strict sampling mismatch before repository dispatch: phase=$phase expected=$expected actual=$effectiveTemperature"
            }
            when (phase) {
                "EVAL" -> { check(usedEval < limits.eval) { "EVAL budget exhausted" }; usedEval++ }
                "FOLLOWUP" -> { check(usedFollowup < limits.followup) { "FOLLOWUP budget exhausted" }; usedFollowup++ }
                else -> error("Unknown strict request phase: $phase")
            }
            val ticket = RequestTicket(limits.runId, ++sequence, phase)
            pending = ticket
            emit("RESERVED request requestId=${ticket.requestId} phase=$phase eval=$usedEval followup=$usedFollowup")
            ticket
        } catch (error: Throwable) {
            stop(error)
            recordFailure("STOP request-admission ${error.javaClass.simpleName}: ${error.message}", error)
            throw error
        }
    }

    enum class CleanupStatus { CONFIRMED, FAILED, UNCONFIRMED }
    data class CleanupOutcome(val status: CleanupStatus, val error: Throwable? = null)

    private val lock = Any()
    private var stopped = false
    private var firstFailure: Throwable? = null
    private var cleanupFlight: CompletableDeferred<CleanupOutcome>? = null

    val failure: Throwable? get() = synchronized(lock) { firstFailure }

    private fun stop(error: Throwable) = synchronized(lock) {
        stopped = true
        val original = firstFailure
        if (original == null) firstFailure = error
        else if (original !== error) original.addSuppressed(error)
    }

    private fun recordFailure(event: String, error: Throwable) {
        try { emit(event) } catch (loggingError: Throwable) {
            if (loggingError !== error) error.addSuppressed(loggingError)
        }
    }

    suspend fun <T> checked(stage: String, operation: suspend () -> T): T {
        synchronized(lock) {
            if (stopped) throw firstFailure ?: IllegalStateException("Strict harness already stopped")
            started = true
        }
        try {
            emit("BEGIN $stage")
            return operation().also { emit("CONFIRMED $stage") }
        } catch (error: Throwable) {
            stop(error)
            recordFailure("STOP $stage ${error.javaClass.simpleName}: ${error.message}", error)
            throw error
        }
    }

    /** One terminal cleanup flight, even after admission closes; cancellation never abandons its owner. */
    suspend fun terminalCleanup(operation: suspend () -> Boolean): CleanupOutcome = withContext(NonCancellable) {
        val (flight, owner) = synchronized(lock) {
            stopped = true
            val existing = cleanupFlight
            if (existing != null) existing to false
            else CompletableDeferred<CleanupOutcome>().also { cleanupFlight = it } to true
        }
        if (!owner) {
            val result = flight.await()
            try { emit("REUSED terminal-cleanup ${result.status}") }
            catch (loggingError: Throwable) { stop(loggingError) }
            return@withContext result
        }
        var loggingFailure: Throwable? = null
        try { emit("BEGIN terminal-cleanup") } catch (error: Throwable) { loggingFailure = error }
        var result = try {
            if (operation()) CleanupOutcome(CleanupStatus.CONFIRMED)
            else CleanupOutcome(CleanupStatus.UNCONFIRMED,
                IllegalStateException("Native cleanup completion was not confirmed"))
        } catch (error: CancellationException) {
            CleanupOutcome(CleanupStatus.UNCONFIRMED, error)
        } catch (error: Throwable) {
            CleanupOutcome(CleanupStatus.FAILED, error)
        }
        try { emit("${result.status} terminal-cleanup${result.error?.let { ": ${it.javaClass.simpleName}: ${it.message}" } ?: ""}") }
        catch (error: Throwable) {
            loggingFailure?.addSuppressed(error) ?: run { loggingFailure = error }
        }
        loggingFailure?.let { logging ->
            val cleanupError = result.error
            if (cleanupError != null) {
                if (cleanupError !== logging) cleanupError.addSuppressed(logging)
            } else result = CleanupOutcome(CleanupStatus.FAILED, logging)
        }
        result.error?.let(::stop)
        flight.complete(result)
        result
    }

    /**
     * Accept an error-free repository success only after the caller verifies the original
     * runtime identity at its session safepoint. Managed completion is not SDK-internal quiescence.
     */
    suspend fun confirmTerminal(
        status: String, error: String?, ticket: RequestTicket? = null, safepoint: suspend () -> Unit,
    ) {
        val label = ticket?.let { " requestId=${it.requestId} phase=${it.phase}" }.orEmpty()
        checked("native-terminal$label") {
            synchronized(lock) {
                if (budget != null) {
                    check(ticket != null && ticket.runId == budget?.runId &&
                        pending === ticket && !confirming) { "Stale or missing request terminal identity" }
                    confirming = true
                }
            }
            check((status == "managed-completion" || status == "native-terminated") && error == null) {
                "Unconfirmed native completion: status=$status error=$error"
            }
            if (budgeted) {
                checked("safepoint$label") { safepoint() }
                synchronized(lock) { check(!stopped) { "Strict session stopped during terminal verification" } }
            } else safepoint()
        }
        if (budgeted) synchronized(lock) {
            // Retain ownership on verification/logging failure or concurrent cleanup/rejection.
            check(!stopped) { "Strict session stopped during terminal verification" }
            pending = null
            confirming = false
        }
    }
}
