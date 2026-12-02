package com.negi.survey

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Fail-closed test admission; lifecycle authority remains with the production runtime. */
class StrictHarnessSession(private val record: (String) -> Unit) {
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
        try { record(event) } catch (loggingError: Throwable) {
            if (loggingError !== error) error.addSuppressed(loggingError)
        }
    }

    suspend fun <T> checked(stage: String, operation: suspend () -> T): T {
        synchronized(lock) {
            if (stopped) throw firstFailure ?: IllegalStateException("Strict harness already stopped")
        }
        try {
            record("BEGIN $stage")
            return operation().also { record("CONFIRMED $stage") }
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
            try { record("REUSED terminal-cleanup ${result.status}") }
            catch (loggingError: Throwable) { stop(loggingError) }
            return@withContext result
        }
        var loggingFailure: Throwable? = null
        try { record("BEGIN terminal-cleanup") } catch (error: Throwable) { loggingFailure = error }
        var result = try {
            if (operation()) CleanupOutcome(CleanupStatus.CONFIRMED)
            else CleanupOutcome(CleanupStatus.UNCONFIRMED,
                IllegalStateException("Native cleanup completion was not confirmed"))
        } catch (error: CancellationException) {
            CleanupOutcome(CleanupStatus.UNCONFIRMED, error)
        } catch (error: Throwable) {
            CleanupOutcome(CleanupStatus.FAILED, error)
        }
        try { record("${result.status} terminal-cleanup${result.error?.let { ": ${it.javaClass.simpleName}: ${it.message}" } ?: ""}") }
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

    suspend fun confirmTerminal(status: String, error: String?, safepoint: suspend () -> Unit) {
        checked("native-terminal") {
            check(status == "native-terminated" && error == null) {
                "Unconfirmed native completion: status=$status error=$error"
            }
            safepoint()
        }
    }
}
