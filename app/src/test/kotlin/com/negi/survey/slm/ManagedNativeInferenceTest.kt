package com.negi.survey.slm

import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import io.mockk.mockk
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Exercises the production dispatch/callback/deadline and managed-close boundaries, without JNI. */
@OptIn(ExperimentalCoroutinesApi::class)
class ManagedNativeInferenceTest {
    @Test fun blocked_dispatch_does_not_block_deadline_or_manufacture_termination() = runTest {
        val coordinator = NativeLifecycleCoordinator()
        val run = coordinator.beginManagedRun(Any(), listOf(Any(), Any()))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val native = CoroutineScope(SupervisorJob() + worker)
        var failure: Throwable? = null
        var callback: MessageCallback? = null
        var healthy = 0
        try {
            ManagedNativeInference(coordinator, run, backgroundScope, native, 100).start(
                send = { callback = it; entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); returned.countDown() },
                onMessage = { fail("late message") }, onHealthyTerminal = { healthy++ }, onFailure = { failure = it },
            )
            runCurrent()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            advanceTimeBy(101)
            runCurrent()
            assertNotNull(failure)
            assertEquals(NativeLifecycleCoordinator.OperationState.ENTERED, run.dispatch.state)
            assertFalse(run.settled.isCompleted)
            assertEquals(0, healthy)
            callback!!.onDone()
            callback!!.onError(IllegalStateException("late"))
            callback!!.onMessage(mockk<Message>())
            assertFalse(run.settled.isCompleted)
            assertNotNull(coordinator.restartRequired.value)
            assertTrue(runCatching { coordinator.beginManagedRun(Any(), listOf(Any())) }.isFailure)
            release.countDown()
            assertTrue(returned.await(2, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            native.cancel()
            worker.close()
        }
    }

    @Test fun inline_terminal_waits_for_dispatch_return_and_healthy_cleanup_is_off_callback() = runTest {
        val c = NativeLifecycleCoordinator()
        val resource = Any()
        val run = c.beginManagedRun(Any(), listOf(resource))
        var insideSend = false
        var callback: MessageCallback? = null
        var messages = 0
        var healthy = 0
        var closes = 0
        ManagedNativeInference(c, run, backgroundScope, backgroundScope, 100).start(
            send = {
                insideSend = true
                callback = it
                it.onMessage(mockk())
                it.onDone()
                it.onDone()
                assertFalse(run.settled.isCompleted)
                assertEquals(0, healthy)
                insideSend = false
            },
            onMessage = { messages++ },
            onHealthyTerminal = {
                assertFalse(insideSend)
                healthy++
                val flight = (c.startTeardown(NativeLifecycleCoordinator.TeardownMode.CONVERSATION_REPLACEMENT,
                    NativeLifecycleCoordinator.TeardownMetadata(run.generation, listOf(resource))) as
                    NativeLifecycleCoordinator.TeardownStartResult.Started).flight
                startManagedNativeClose(c, flight, resource, backgroundScope, backgroundScope, 100) { closes++ }
            },
            onFailure = { fail(it.toString()) },
        )
        runCurrent()
        assertEquals(1, messages)
        assertEquals(1, healthy)
        assertEquals(1, closes)
        callback!!.onDone()
        callback!!.onMessage(mockk())
        runCurrent()
        assertEquals(1, healthy)
        assertNull(c.restartRequired.value)
    }

    @Test fun application_callback_delivery_must_settle_before_normal_cleanup() = runTest {
        val c = NativeLifecycleCoordinator()
        val run = c.beginManagedRun(Any(), listOf(Any()))
        var queuedDelivery: NativeLifecycleCoordinator.OperationTicket? = null
        var callback: MessageCallback? = null
        var healthy = 0
        ManagedNativeInference(c, run, backgroundScope, backgroundScope, 100).start(
            send = { callback = it; it.onMessage(mockk()); it.onDone() },
            onMessage = {
                callback!!.onDone()
                queuedDelivery = c.enterCallback(run, deliveryFromAcceptedCallback = true)
            },
            onHealthyTerminal = { healthy++ }, onFailure = { fail(it.toString()) },
        )
        runCurrent()
        assertEquals(0, healthy)
        c.leaveCallback(run, checkNotNull(queuedDelivery))
        runCurrent()
        assertEquals(1, healthy)
    }

    @Test fun cancellation_revokes_queued_dispatch_and_never_closes_its_resources() = runTest {
        val c = NativeLifecycleCoordinator()
        val run = c.beginManagedRun(Any(), listOf(Any()))
        var sends = 0
        var failures = 0
        ManagedNativeInference(c, run, backgroundScope, backgroundScope, 100).start(
            send = { sends++ }, onMessage = {}, onHealthyTerminal = { fail("healthy") }, onFailure = { failures++ },
        )
        c.quarantine(CancellationException("cancelled before entry"))
        runCurrent()
        assertEquals(0, sends)
        assertEquals(1, failures)
        assertEquals(NativeLifecycleCoordinator.OperationState.REVOKED, run.dispatch.state)
        assertFalse(run.settled.isCompleted)
    }

    @Test fun native_error_and_dispatch_exception_both_quarantine_without_healthy_cleanup() = runTest {
        for (dispatchThrows in listOf(false, true)) {
            val c = NativeLifecycleCoordinator()
            val run = c.beginManagedRun(Any(), listOf(Any()))
            var failures = 0
            ManagedNativeInference(c, run, backgroundScope, backgroundScope, 100).start(
                send = { if (dispatchThrows) error("dispatch") else it.onError(CancellationException("cancelled")) },
                onMessage = {}, onHealthyTerminal = { fail("healthy") }, onFailure = { failures++ },
            )
            runCurrent()
            assertEquals(1, failures)
            assertNotNull(c.restartRequired.value)
            assertFalse(run.settled.isCompleted)
        }
    }

    @Test fun queued_close_is_revoked_and_duplicate_close_ownership_is_rejected() = runTest {
        val c = NativeLifecycleCoordinator()
        val r = Any()
        val flight = (c.startTeardown(NativeLifecycleCoordinator.TeardownMode.FULL_TEARDOWN,
            NativeLifecycleCoordinator.TeardownMetadata(Any(), listOf(r))) as
            NativeLifecycleCoordinator.TeardownStartResult.Started).flight
        var closes = 0
        val first = startManagedNativeClose(c, flight, r, backgroundScope, backgroundScope, 100) { closes++ }
        val second = startManagedNativeClose(c, flight, r, backgroundScope, backgroundScope, 100) { closes++ }
        assertFalse(second.await())
        runCurrent()
        assertFalse(first.await())
        assertEquals(0, closes)
        assertTrue(flight.completion.await() is NativeLifecycleCoordinator.TeardownOutcome.Poisoned)
    }

    @Test fun blocked_close_times_out_independently_and_late_return_cannot_restore_health() = runTest {
        val c = NativeLifecycleCoordinator()
        val r = Any()
        val flight = (c.startTeardown(NativeLifecycleCoordinator.TeardownMode.FULL_TEARDOWN,
            NativeLifecycleCoordinator.TeardownMetadata(Any(), listOf(r))) as
            NativeLifecycleCoordinator.TeardownStartResult.Started).flight
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val native = CoroutineScope(SupervisorJob() + worker)
        try {
            val result = startManagedNativeClose(c, flight, r, backgroundScope, native, 100) {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); returned.countDown()
            }
            runCurrent()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            advanceTimeBy(101); runCurrent()
            assertFalse(result.await())
            val poison = c.restartRequired.value
            assertNotNull(poison)
            release.countDown()
            assertTrue(returned.await(2, TimeUnit.SECONDS))
            assertSame(poison, c.restartRequired.value)
            assertNull(c.completeFullTeardown(flight))
        } finally {
            release.countDown(); native.cancel(); worker.close()
        }
    }

    @Test fun entered_resource_use_prevents_close_and_uncertainty_is_quarantined() = runTest {
        val c = NativeLifecycleCoordinator()
        val r = Any()
        val use = c.reserveOperation(Any(), listOf(r), NativeLifecycleCoordinator.OperationKind.DIAGNOSTIC)
        assertTrue(c.enterOperation(use))
        val flight = (c.startTeardown(NativeLifecycleCoordinator.TeardownMode.FULL_TEARDOWN,
            NativeLifecycleCoordinator.TeardownMetadata(Any(), listOf(r))) as
            NativeLifecycleCoordinator.TeardownStartResult.Started).flight
        val calls = AtomicInteger()
        val close = startManagedNativeClose(c, flight, r, backgroundScope, backgroundScope, 100) { calls.incrementAndGet() }
        assertFalse(close.await())
        c.returnOperation(use)
        assertNotNull(c.restartRequired.value)
        assertEquals(0, calls.get())
    }

    @Test fun late_cancellation_cannot_quarantine_a_healthy_successor() = runTest {
        val c = NativeLifecycleCoordinator()
        val old = c.beginManagedRun(Any(), listOf(Any()))
        val inference = ManagedNativeInference(c, old, backgroundScope, backgroundScope, 100)
        inference.start(
            send = { it.onDone() }, onMessage = {}, onHealthyTerminal = {}, onFailure = { fail(it.toString()) })
        runCurrent()
        val successor = c.beginManagedRun(Any(), listOf(Any()))
        assertNull(c.quarantineRun(old, CancellationException("delayed old cancel")))
        assertNull(inference.expireDeadline())
        assertNull(c.restartRequired.value)
        assertTrue(c.enterOperation(successor.dispatch))
        c.returnOperation(successor.dispatch)
    }

    @Test fun settled_terminal_keeps_resource_ownership_while_completion_diagnostics_are_blocked() = runTest {
        val c = NativeLifecycleCoordinator()
        val resource = Any()
        val run = c.beginManagedRun(Any(), listOf(resource))
        val entered = CountDownLatch(1)
        val dispatchSettled = CountDownLatch(1)
        run.settled.invokeOnCompletion { dispatchSettled.countDown() }
        val dispatchAllowed = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        val worker = executor.asCoroutineDispatcher()
        val native = CoroutineScope(SupervisorJob() + worker)
        var failed = false
        var healthy = false
        try {
            ManagedNativeInference(c, run, backgroundScope, native, 100).start(
                send = { check(dispatchAllowed.await(5, TimeUnit.SECONDS)); it.onDone() },
                onMessage = {}, onHealthyTerminal = { healthy = true },
                onFailure = { failed = true }, beforeManagedRelease = {
                    entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); returned.countDown()
                })
            runCurrent()
            // Register the suspended control waiter before allowing native settlement.
            dispatchAllowed.countDown()
            // Do not yield the virtual deadline clock while waiting for the real native executor.
            assertTrue(dispatchSettled.await(2, TimeUnit.SECONDS))
            // The completion handler above may signal before await()'s continuation is queued.
            // A FIFO executor barrier waits for dispatchReturned/complete to return in full,
            // so runCurrent cannot drain the scheduler before that continuation is enqueued.
            executor.submit {}.get(2, TimeUnit.SECONDS)
            assertEquals(0L, testScheduler.currentTime)
            runCurrent()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertTrue(c.acquireEngineCreationLease(Any()) is NativeLifecycleCoordinator.EngineLeaseResult.Rejected)
            assertTrue(c.startTeardown(NativeLifecycleCoordinator.TeardownMode.FULL_TEARDOWN,
                NativeLifecycleCoordinator.TeardownMetadata(run.generation, listOf(resource))) is
                NativeLifecycleCoordinator.TeardownStartResult.BusyOtherRuntime)
            advanceTimeBy(101); runCurrent()
            assertTrue(failed)
            assertFalse(healthy)
            val poison = c.restartRequired.value
            release.countDown()
            assertTrue(returned.await(2, TimeUnit.SECONDS))
            // Wait for the entire late diagnostics job, including finishManagedRun, to return.
            executor.submit {}.get(2, TimeUnit.SECONDS)
            assertNotNull(c.restartRequired.value)
            assertSame(poison, c.restartRequired.value)
            assertFalse(healthy)
        } finally {
            dispatchAllowed.countDown(); release.countDown(); native.cancel(); worker.close()
        }
    }
    @Test fun finished_application_deadline_cannot_quarantine_successor_or_release_its_permit() = runTest {
        val c = NativeLifecycleCoordinator()
        val old = c.beginDeadline()
        c.finishDeadline(old)
        val current = c.beginDeadline()
        assertNull(c.quarantineDeadline(old, IllegalStateException("late old application deadline")))
        assertNull(c.restartRequired.value)
        assertNotNull(c.quarantineDeadline(current, IllegalStateException("current operation expired")))
    }

    @Test fun late_close_deadline_cannot_quarantine_successor_after_managed_close_return() = runTest {
        val c = NativeLifecycleCoordinator()
        val resource = Any()
        val flight = (c.startTeardown(NativeLifecycleCoordinator.TeardownMode.FULL_TEARDOWN,
            NativeLifecycleCoordinator.TeardownMetadata(Any(), listOf(resource))) as
            NativeLifecycleCoordinator.TeardownStartResult.Started).flight
        var closes = 0
        val closed = startManagedNativeClose(c, flight, resource, backgroundScope, backgroundScope, 100) { closes++ }
        runCurrent()
        assertTrue(closed.await())
        c.completeFullTeardown(flight)!!.notifyWaiters()
        c.beginManagedRun(Any(), listOf(Any()))
        assertFalse(expireManagedClose(c, flight, resource))
        assertEquals(1, closes)
        assertNull(c.restartRequired.value)
    }

}
