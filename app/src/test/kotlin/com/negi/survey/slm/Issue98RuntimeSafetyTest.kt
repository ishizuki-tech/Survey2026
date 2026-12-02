package com.negi.survey.slm

import com.negi.survey.StrictHarnessSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Issue98RuntimeSafetyTest {
    @Test fun production_default_executes_the_existing_fallback_in_order() {
        val calls = mutableListOf<String>()
        val result = run {
            requireCpuFallbackAllowed(IllegalStateException("GPU"))
            calls += "confirmed GPU cleanup"
            calls += "CPU init"
            "CPU"
        }
        assertEquals("CPU", result)
        assertEquals(listOf("confirmed GPU cleanup", "CPU init"), calls)
    }

    @Test fun prohibited_fallback_never_invokes_cpu_for_failure_or_timeout() = runBlocking {
        val timeout = runCatching { kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.awaitCancellation() } }
            .exceptionOrNull() as Exception
        for (error in listOf(IllegalStateException("GPU failure"), timeout)) {
            var cpuCalls = 0
            val observed = runCatching {
                requireCpuFallbackAllowed(error, allowCpuFallback = false)
                cpuCalls++
                "CPU"
            }.exceptionOrNull()
            assertSame(error, observed)
            assertEquals(0, cpuCalls)
        }
    }

    @Test fun successful_gpu_and_healthy_completion_allow_two_requests() = runBlocking {
        val events = mutableListOf<String>()
        val session = StrictHarnessSession(events::add)
        var gpuCalls = 0
        var inferenceCalls = 0
        session.checked("init") { gpuCalls++ }
        repeat(2) {
            session.checked("request") { inferenceCalls++ }
            session.confirmTerminal("native-terminated", null) { events += "safepoint" }
        }
        assertEquals(1, gpuCalls)
        assertEquals(2, inferenceCalls)
        assertEquals(2, events.count { it == "safepoint" })
        assertTrue(events.indexOf("safepoint") < events.lastIndexOf("BEGIN request"))
    }

    @Test fun initialization_failure_stops_before_first_inference() = runBlocking {
        val session = StrictHarnessSession {}
        var gpuCalls = 0
        var inferenceCalls = 0
        assertTrue(runCatching { session.checked("init") { gpuCalls++; error("GPU failure") } }.isFailure)
        assertTrue(runCatching { session.checked("request") { inferenceCalls++ } }.isFailure)
        assertEquals(1, gpuCalls)
        assertEquals(0, inferenceCalls)
    }

    @Test fun initialization_timeout_stops_before_first_inference() = runBlocking {
        val session = StrictHarnessSession {}
        var inferenceCalls = 0
        assertTrue(runCatching {
            session.checked("init") { kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.awaitCancellation() } }
        }.isFailure)
        assertTrue(runCatching { session.checked("request") { inferenceCalls++ } }.isFailure)
        assertEquals(0, inferenceCalls)
    }

    @Test fun cleanup_wait_failure_blocks_next_inference() = runBlocking {
        val events = mutableListOf<String>()
        val session = StrictHarnessSession(events::add)
        var calls = 0
        session.checked("request") { calls++ }
        assertTrue(runCatching {
            session.confirmTerminal("native-terminated", null) { error("cleanup wait failed") }
        }.isFailure)
        assertTrue(runCatching { session.checked("request") { calls++ } }.isFailure)
        assertEquals(1, calls)
        assertTrue(events.last().startsWith("STOP native-terminal"))
    }

    @Test fun unconfirmed_cleanup_and_native_errors_block_next_inference() = runBlocking {
        for ((status, error) in listOf("native-terminated-repair-failed" to null,
            "native-terminated" to "native error", "cancel-grace-expired" to null)) {
            val session = StrictHarnessSession {}
            var checks = 0
            var calls = 0
            assertTrue(runCatching { session.confirmTerminal(status, error) { checks++ } }.isFailure)
            assertTrue(runCatching { session.checked("request") { calls++ } }.isFailure)
            assertEquals(0, checks)
            assertEquals(0, calls)
        }
    }

    @Test fun inference_timeout_prevents_next_fixture_and_preserves_failure_first() = runBlocking {
        val events = mutableListOf<String>()
        val session = StrictHarnessSession(events::add)
        var calls = 0
        assertTrue(runCatching {
            session.checked("request") {
                calls++
                kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.awaitCancellation() }
            }
        }.isFailure)
        assertTrue(runCatching { session.checked("next fixture") { calls++ } }.isFailure)
        assertEquals(1, calls)
        assertTrue(events.last().startsWith("STOP request"))
        assertFalse(events.any { it == "BEGIN next fixture" })
    }
}
