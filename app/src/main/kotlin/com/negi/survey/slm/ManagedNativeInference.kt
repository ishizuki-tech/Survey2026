package com.negi.survey.slm

import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Application ownership around the supported asynchronous SDK API. Control work never
 * runs native code or waits for a native worker. Settled means managed eligibility,
 * not SDK-internal quiescence. Used by LiteRtLM and exercised with fake public calls.
 *
 * Healthy release requires successful dispatch return, normal terminal delivery, settled
 * accepted callbacks/UI deliveries and completion diagnostics. The coordinator then permits
 * an exclusive managed teardown flight. Abnormal completion instead retains resources and
 * quarantines the process; neither SDK cancellation nor a forced close is needed to settle UI.
 */
internal class ManagedNativeInference(
    private val coordinator: NativeLifecycleCoordinator,
    private val run: NativeLifecycleCoordinator.ManagedRun,
    private val control: CoroutineScope,
    private val native: CoroutineScope,
    private val deadlineMs: Long,
) {
    private val completed = AtomicBoolean(false)
    private val monitors = java.util.concurrent.CopyOnWriteArrayList<Job>()

    /** Atomic run ownership check also rejects a timer already racing cancellation. */
    internal fun expireDeadline() = coordinator.quarantineRun(run,
        IllegalStateException("Inference application deadline expired."))

    fun start(
        send: (MessageCallback) -> Unit,
        onMessage: (Message) -> Unit,
        onHealthyTerminal: () -> Unit,
        onFailure: (NativeRuntimePoisonedException) -> Unit,
        beforeManagedRelease: () -> Unit = {},
    ) {
        fun fail(error: NativeRuntimePoisonedException) {
            if (completed.compareAndSet(false, true)) {
                onFailure(error)
                monitors.forEach { it.cancel() }
            }
        }
        // No monitor is a child of the native worker or the caller's collector.
        monitors += control.launch {
            delay(deadlineMs)
            expireDeadline()
        }
        monitors += control.launch { fail(coordinator.restartRequired.filterNotNull().first()) }
        monitors += control.launch {
            run.settled.await()
            native.launch {
                if (coordinator.poisonErrorOrNull() != null) return@launch
                try {
                    beforeManagedRelease()
                    if (!coordinator.finishManagedRun(run)) return@launch
                    onHealthyTerminal()
                    if (coordinator.poisonErrorOrNull() == null && completed.compareAndSet(false, true)) {
                        monitors.forEach { it.cancel() }
                    }
                } catch (error: Throwable) {
                    coordinator.quarantine(error)
                }
            }
        }
        if (completed.get()) monitors.forEach { it.cancel() }
        val callback = object : MessageCallback {
            private inline fun owned(action: () -> Unit) {
                val ticket = coordinator.enterCallback(run) ?: return
                try {
                    action()
                } catch (error: Throwable) {
                    coordinator.quarantine(error)
                } finally {
                    coordinator.leaveCallback(run, ticket)
                }
            }

            override fun onMessage(message: Message) = owned { onMessage(message) }
            override fun onDone() = owned { coordinator.normalTerminal(run) }
            override fun onError(throwable: Throwable) { owned { coordinator.quarantine(throwable) } }
        }
        native.launch {
            if (!coordinator.enterOperation(run.dispatch)) return@launch
            try {
                send(callback)
                coordinator.dispatchReturned(run)
            } catch (error: Throwable) {
                coordinator.returnOperation(run.dispatch)
                coordinator.quarantine(error)
            }
        }
    }
}

/** Exact managed close ownership. A queued close must revalidate entry after quarantine. */
internal fun startManagedNativeClose(
    coordinator: NativeLifecycleCoordinator,
    flight: NativeLifecycleCoordinator.TeardownFlight,
    resource: Any,
    control: CoroutineScope,
    native: CoroutineScope,
    deadlineMs: Long,
    beforeEntry: suspend () -> Unit = {},
    close: () -> Unit,
): CompletableDeferred<Boolean> {
    val result = CompletableDeferred<Boolean>()
    val ticket = try {
        coordinator.reserveOperation(flight.metadata.runtimeIdentity, listOf(resource),
            NativeLifecycleCoordinator.OperationKind.CLOSE, flight)
    } catch (error: Throwable) {
        coordinator.quarantine(error)
        result.complete(false)
        return result
    }
    val deadline = control.launch {
        delay(deadlineMs)
        if (expireManagedClose(coordinator, flight, resource)) result.complete(false)
    }
    result.invokeOnCompletion { deadline.cancel() }
    native.launch {
        try {
            beforeEntry()
            if (!coordinator.enterOperation(ticket)) {
                result.complete(false)
                return@launch
            }
            try {
                close()
            } catch (error: Throwable) {
                // Retain the complete flight's resource pins before returning an uncertain close.
                coordinator.quarantine(error)
                throw error
            } finally {
                coordinator.returnOperation(ticket)
            }
            val confirmed = coordinator.confirmClose(flight, resource)
            result.complete(confirmed && coordinator.poisonErrorOrNull() == null)
        } catch (error: Throwable) {
            coordinator.quarantine(error)
            result.complete(false)
        }
    }
    return result
}

/** The exact flight/close check is atomic with confirmation, including a timer already running. */
internal fun expireManagedClose(coordinator: NativeLifecycleCoordinator,
                                flight: NativeLifecycleCoordinator.TeardownFlight, resource: Any): Boolean {
    coordinator.poisonIfCloseUnconfirmed(flight, resource,
        IllegalStateException("Managed close deadline expired."))?.notifyWaiters()
    return coordinator.poisonErrorOrNull() != null
}
