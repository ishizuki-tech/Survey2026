package com.negi.survey.slm

import androidx.test.platform.app.InstrumentationRegistry
import com.negi.survey.config.SurveyConfig
import io.mockk.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Runs the actual repository driver and gate with the SLM boundary faked; no model is initialized. */
class ConstrainedEvalRepositoryTest {
    private val model = Model("fake", "/no-model")
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repositories = mutableListOf<LiteRtRepository>()
    private val configurations = CopyOnWriteArrayList<Boolean>()
    private val submissions = CopyOnWriteArrayList<String?>()
    private val events = CopyOnWriteArrayList<RepositoryTraceEvent.Finished>()
    private val resets = AtomicLong()
    private val runIds = AtomicLong()
    private var initFailure: Throwable? = null
    private var sendFailure: Throwable? = null
    private var initEntered: CompletableDeferred<Unit>? = null
    private var releaseInit: CompletableDeferred<Unit>? = null
    private val formatA = ExperimentalEvalFormat("{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"boolean\"}}}")
    private val formatB = ExperimentalEvalFormat("{\"type\":\"object\",\"properties\":{\"b\":{\"type\":\"boolean\"}}}")

    @Before fun setup() {
        mockkObject(SLM)
        coEvery { SLM.initializeIfNeeded(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            configurations += arg<Boolean>(8)
            initEntered?.complete(Unit)
            releaseInit?.await()
            initFailure?.let { throw it }
        }
        coEvery { SLM.resetConversationAndWait(any(), any(), any(), any(), any()) } coAnswers { resets.incrementAndGet(); Unit }
        every { SLM.runInference(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            submissions += arg<ExperimentalEvalFormat?>(8)?.schema
            sendFailure?.let { throw it }
            arg<(Long) -> Unit>(7)(runIds.incrementAndGet())
            arg<ResultListener>(2)("{}", true)
            arg<CleanUpListener>(3)()
        }
    }

    @After fun teardown() {
        runBlocking {
            releaseInit?.complete(Unit)
            for (repository in repositories) {
                val field = LiteRtRepository::class.java.getDeclaredField("repoScope").apply { isAccessible = true }
                val scope = field.get(repository) as CoroutineScope
                // Diagnostics continue after Finished; keep the fake installed until all owned jobs stop.
                withTimeout(5_000) { scope.coroutineContext.job.cancelAndJoin() }
            }
        }
        unmockkAll()
    }

    private fun repo(tools: List<Any> = emptyList()) = LiteRtRepository(model, SurveyConfig(graph = SurveyConfig.Graph("Start", emptyList())), context, tools = tools).also { repositories += it }
    private fun trace(phase: PromptPhase) = RepositoryTraceContext("answer", "Q15", phase) {
        if (it is RepositoryTraceEvent.Finished) events += it
    }
    private suspend fun complete(repo: LiteRtRepository, phase: PromptPhase, format: ExperimentalEvalFormat?) {
        val terminal = CompletableDeferred<RepositoryTraceEvent.Finished>()
        val trace = RepositoryTraceContext("answer", "Q15", phase) {
            if (it is RepositoryTraceEvent.Finished) { events += it; terminal.complete(it) }
        }
        withTimeout(5_000) {
            repo.request("same prompt", trace, null, format).collect()
            assertEquals("native-terminated", terminal.await().terminalStatus)
        }
    }

    @Test fun tools_rejection_precedes_driver_and_preserves_subsequent_unconstrained_execution() = runBlocking {
        val tools = mutableListOf<Any>(Any())
        val repository = repo(tools)
        tools.clear()
        try {
            repository.request("same prompt", trace(PromptPhase.EVAL), null, formatA)
            fail("Tools must be rejected even after the caller mutates its original list")
        } catch (_: IllegalArgumentException) { }
        assertTrue(configurations.isEmpty()); assertTrue(submissions.isEmpty()); assertTrue(events.isEmpty())
        assertEquals(0L, resets.get())
        complete(repository, PromptPhase.EVAL, null)
        assertEquals(listOf(false), configurations)
        assertEquals(listOf<String?>(null), submissions)
        assertEquals(1L, resets.get())
    }

    @Test fun format_cannot_enter_followup_and_eligible_requests_keep_request_specific_schemas() = runBlocking {
        val repository = repo()
        try { repository.request("same prompt", trace(PromptPhase.FOLLOWUP), null, formatA); fail("FOLLOWUP") }
        catch (_: IllegalArgumentException) { }
        assertTrue(configurations.isEmpty()); assertTrue(submissions.isEmpty())
        complete(repository, PromptPhase.EVAL, null)
        complete(repository, PromptPhase.EVAL, formatA)
        complete(repository, PromptPhase.EVAL, formatB)
        complete(repository, PromptPhase.FOLLOWUP, null)
        complete(repository, PromptPhase.EVAL, null)
        assertEquals(listOf(false, true, true, false, false), configurations)
        assertEquals(listOf(null, formatA.schema, formatB.schema, null, null), submissions)
        assertEquals(5L, resets.get())
    }

    @Test fun provider_or_configuration_failure_never_submits_or_claims_native_completion() = runBlocking {
        initFailure = IllegalStateException("provider initialization rejected")
        val repository = repo()
        val finished = CompletableDeferred<RepositoryTraceEvent.Finished>()
        val trace = RepositoryTraceContext("answer", "Q15", PromptPhase.EVAL) {
            if (it is RepositoryTraceEvent.Finished) finished.complete(it)
        }
        withTimeout(5_000) {
            try { repository.request("same prompt", trace, null, formatA).collect(); fail("initialization") }
            catch (_: IllegalStateException) { }
            val result = finished.await()
            assertEquals("init-error", result.terminalStatus)
            assertNotNull(result.error)
        }
        assertTrue(submissions.isEmpty()); assertEquals(0L, resets.get())
        initFailure = null
        complete(repository, PromptPhase.EVAL, formatB)
    }

    @Test fun synchronous_schema_or_send_exception_is_failure_and_successor_is_not_stale() = runBlocking {
        val repository = repo()
        for (message in listOf("schema rejected before submission", "message submission exception")) {
            sendFailure = IllegalArgumentException(message)
            val finished = CompletableDeferred<RepositoryTraceEvent.Finished>()
            val trace = RepositoryTraceContext("answer", "Q15", PromptPhase.EVAL) {
                if (it is RepositoryTraceEvent.Finished) finished.complete(it)
            }
            withTimeout(5_000) {
                try { repository.request("same prompt", trace, null, formatA).collect(); fail(message) }
                catch (_: IllegalArgumentException) { }
                val result = finished.await()
                assertEquals("exception", result.terminalStatus); assertEquals(message, result.error)
            }
        }
        assertEquals(0L, resets.get())
        sendFailure = null
        complete(repository, PromptPhase.EVAL, formatB)
        assertEquals(formatB.schema, submissions.last())
    }

    @Test fun cancelled_collector_during_configuration_does_not_release_gate_to_successor() = runBlocking {
        val repository = repo()
        initEntered = CompletableDeferred(); releaseInit = CompletableDeferred()
        val old = launch { repository.request("same prompt", trace(PromptPhase.EVAL), null, formatA).collect() }
        withTimeout(5_000) { initEntered!!.await() }
        old.cancelAndJoin()
        val successor = async { complete(repo(), PromptPhase.EVAL, formatB) }
        assertTrue(submissions.isEmpty())
        releaseInit!!.complete(Unit)
        withTimeout(5_000) { successor.await() }
        assertEquals(listOf(formatB.schema), submissions)
        assertTrue(events.any { it.terminalStatus == "collector-cancelled-before-inference" })
        assertTrue(events.none { it.liteRtRunId == 0L && it.terminalStatus == "native-terminated" })
    }
}
