package com.negi.survey.slm

import android.os.SystemClock
import android.util.Log
import com.negi.survey.config.SurveyConfig
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Real repository driver, process permit and production inference wrapper; only SDK calls are fake. */
class LifecycleRepositoryRegressionTest {
    @Test fun quarantined_public_facade_and_selection_reject_initialization_and_model_switch_before_sdk_access() = runBlocking {
        val c = NativeLifecycleCoordinator()
        val poison = c.quarantine(IllegalStateException("uncertain native operation"))
        mockkStatic("com.negi.survey.slm.NativeLifecycleCoordinatorKt")
        try {
            every { processNativeLifecycle } returns c
            val context = mockk<android.content.Context>()
            val coordinator = com.negi.survey.runtime.HeavyRuntimeCoordinator {}
            for (model in listOf(Model("first", "/first"), Model("switched", "/other"))) {
                assertSame(poison, runCatching { SLM.initializeIfNeeded(context, model, false, false) }.exceptionOrNull())
                assertSame(poison, runCatching { initializeSurveyRuntime(context, model, coordinator) }.exceptionOrNull())
                assertSame(poison, runCatching { SLM.runInference(model, "input", { _, _ -> }, {}) }.exceptionOrNull())
            }
            // Clearing/recreating a logical session cannot reset the process recovery authority.
            val sessions = com.negi.survey.vm.SurveySessionStore()
            sessions.ownerFor("old")
            sessions.clearSession("old")
            sessions.ownerFor("new")
            assertSame(poison, processNativeLifecycle.restartRequired.value)
        } finally {
            unmockkStatic("com.negi.survey.slm.NativeLifecycleCoordinatorKt")
        }
    }

    @Test fun blocked_send_quarantine_settles_real_repository_and_rejects_successors_and_warmup() = runBlocking {
        mockkStatic(SystemClock::class, Log::class)
        mockkObject(SLM)
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val native = CoroutineScope(SupervisorJob() + worker)
        val control = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val c = NativeLifecycleCoordinator()
        val calls = AtomicInteger()
        val generation = Any()
        val lease = LiteRtGenerationLease("fake", generation)
        val whisperReleases = AtomicInteger()
        val heavy = com.negi.survey.runtime.HeavyRuntimeCoordinator { whisperReleases.incrementAndGet() }
        try {
            every { SystemClock.elapsedRealtime() } returns 1L
            every { SystemClock.uptimeMillis() } returns 1L
            every { Log.println(any(), any(), any()) } returns 0
            every { Log.getStackTraceString(any()) } returns "test"
            every { Log.d(any(), any()) } returns 0
            every { Log.i(any(), any()) } returns 0
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.e(any(), any()) } returns 0
            every { SLM.runInference(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
                calls.incrementAndGet()
                val result = arg<ResultListener>(2)
                val cleanup = arg<CleanUpListener>(3)
                val error = arg<(String) -> Unit>(4)
                arg<(Long) -> Unit>(7).invoke(1)
                val run = c.beginManagedRun(generation, listOf(Any(), Any()))
                ManagedNativeInference(c, run, control, native, 60_000).start(
                    send = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) },
                    onMessage = {}, onHealthyTerminal = { result("", true); cleanup() },
                    onFailure = { error(it.message.orEmpty()) },
                )
            }
            coEvery { SLM.currentGenerationLease(any()) } returns lease
            every { SLM.cancel(any(), any()) } just Runs
            coEvery { SLM.resetConversationAndWait(any(), any(), any(), any(), any()) } just Runs
            val config = SurveyConfig(graph = SurveyConfig.Graph("Start"))
            val repo = LiteRtRepository(Model("fake", "/fake"), config, heavyRuntimeHandoff = heavy, lifecycle = c)
            val first = async(Dispatchers.Default) { runCatching { repo.request("test").toList() } }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val queued = async(Dispatchers.Default) { runCatching { repo.request("queued").toList() } }
            val poison = c.quarantine(IllegalStateException("controlled deadline"))
            withTimeout(3_000) {
                assertTrue(first.await().isFailure)
                assertTrue(queued.await().isFailure)
            }
            val recreated = LiteRtRepository(Model("other model", "/other"), config, lifecycle = c)
            assertTrue(withTimeout(3_000) { runCatching { recreated.request("next").toList() }.isFailure })
            assertTrue(runCatching { recreated.warmUp() }.exceptionOrNull() === poison)
            assertSame(poison, c.restartRequired.value)
            assertEquals(1, calls.get())
            assertEquals("Whisper admission must not wait for blocked LiteRT dispatch", "whisper", withTimeout(3_000) {
                heavy.withWhisper { "whisper" }
            })
            withTimeout(3_000) { heavy.releaseWhisper() }
            assertEquals(1, whisperReleases.get())
            assertSame(poison, c.restartRequired.value)
            coVerify(exactly = 0) { SLM.resetConversationAndWait(any(), any(), any(), any(), any()) }
        } finally {
            release.countDown()
            native.cancel(); control.cancel(); worker.close()
            unmockkObject(SLM)
            unmockkStatic(SystemClock::class, Log::class)
        }
    }

    @Test fun revoked_application_permit_cannot_leak_or_double_release_the_process_gate() = runBlocking {
        val gate = kotlinx.coroutines.sync.Semaphore(1)
        val first = QuarantineAwareInferencePermit(gate)
        first.acquire()
        val queued = QuarantineAwareInferencePermit(gate)
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { runCatching { queued.acquire() } }
        queued.release()
        first.release()
        assertTrue(waiter.await().isFailure)
        first.release(); queued.release()
        assertEquals(1, gate.availablePermits)
    }

    @Test fun healthy_repository_reuses_gate_and_application_deadline_escapes_blocked_cleanup() = runBlocking {
        mockkStatic(SystemClock::class, Log::class)
        mockkObject(SLM)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val triggerDeadline = CompletableDeferred<Unit>()
        val c = NativeLifecycleCoordinator()
        val resets = AtomicInteger()
        try {
            every { SystemClock.elapsedRealtime() } returns 1L
            every { SystemClock.uptimeMillis() } returns 1L
            every { Log.println(any(), any(), any()) } returns 0
            every { Log.getStackTraceString(any()) } returns "test"
            every { Log.d(any(), any()) } returns 0
            every { Log.i(any(), any()) } returns 0
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.e(any(), any()) } returns 0
            every { SLM.runInference(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
                val result = arg<ResultListener>(2)
                val cleanup = arg<CleanUpListener>(3)
                val error = arg<(String) -> Unit>(4)
                arg<(Long) -> Unit>(7).invoke(resets.get() + 1L)
                val run = c.beginManagedRun(Any(), listOf(Any(), Any()))
                ManagedNativeInference(c, run, scope, scope, 60_000).start(
                    send = { it.onMessage(mockk()); it.onDone() },
                    onMessage = { result("healthy", false) },
                    onHealthyTerminal = { result("", true); cleanup() }, onFailure = { error(it.message.orEmpty()) },
                )
            }
            coEvery { SLM.resetConversationAndWait(any(), any(), any(), any(), any()) } coAnswers {
                if (resets.incrementAndGet() == 2) withContext(worker) {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
            }
            val repo = LiteRtRepository(Model("healthy", "/healthy"),
                SurveyConfig(graph = SurveyConfig.Graph("Start")), lifecycle = c,
                awaitApplicationDeadline = { triggerDeadline.await() })
            assertEquals(listOf("healthy"), withTimeout(3_000) { repo.request("one").toList() })
            assertEquals(listOf("healthy"), withTimeout(3_000) { repo.request("two").toList() })
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertNull(c.restartRequired.value)
            val successor = async(Dispatchers.Default) { runCatching { repo.request("queued").toList() } }
            triggerDeadline.complete(Unit)
            assertTrue(withTimeout(3_000) { successor.await().isFailure })
            assertNotNull(c.restartRequired.value)
            assertEquals(2, resets.get())
        } finally {
            release.countDown(); scope.cancel(); worker.close()
            unmockkObject(SLM)
            unmockkStatic(SystemClock::class, Log::class)
        }
    }
}
