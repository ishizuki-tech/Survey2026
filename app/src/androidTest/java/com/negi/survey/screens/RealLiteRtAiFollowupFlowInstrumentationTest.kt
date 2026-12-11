package com.negi.survey.screens

import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.negi.survey.ConstrainedEvalContract
import com.negi.survey.FollowupSemanticFixtures
import com.negi.survey.FixtureCategory
import com.negi.survey.SemanticFixture
import com.negi.survey.FixtureLanguage
import com.negi.survey.selectFixtures
import com.negi.survey.SurveyApp
import com.negi.survey.slm.ConfigKey
import com.negi.survey.slm.LiteRtLM
import com.negi.survey.slm.Repository
import com.negi.survey.slm.RepositoryTraceContext
import com.negi.survey.slm.RepositoryTraceEvent
import com.negi.survey.slm.SamplingProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeout
import com.negi.survey.slm.PromptPhase
import com.negi.survey.slm.SLM
import com.negi.survey.vm.AiViewModel
import com.negi.survey.vm.AiViewModelSurveyBase
import com.negi.survey.vm.FlowHome
import com.negi.survey.vm.SurveyAiDecision
import com.negi.survey.vm.SurveyAiPolicy
import com.negi.survey.vm.SurveyViewModel
import com.negi.survey.vm.parseStrictModelJsonObject
import com.negi.survey.whisper.WhisperEngine
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-device evidence runner for selected iterative follow-up fixtures.
 *
 * This test deliberately drives [AiScreen] through Compose semantics. It does
 * not replace the repository, model, or ViewModels with fakes: the base class
 * supplies ModelAssetRule, the shared real LiteRT/Gemma model, LiteRtRepository,
 * and AiViewModel.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class RealLiteRtAiFollowupFlowInstrumentationTest : AiViewModelSurveyBase() {

    @get:Rule
    val composeRule = createComposeRule()

    private fun fixtureLanguage(): FixtureLanguage = FixtureLanguage.resolve(
        InstrumentationRegistry.getArguments().getString("configAsset"),
        InstrumentationRegistry.getArguments().getString("FIXTURE_LANGUAGE"),
    )

    override fun configAssetName(): String = fixtureLanguage().configAsset

    override fun strictMethodSupported(methodName: String?): Boolean =
        methodName == "q7_q16_real_model_fixture_runner"

    override fun repositoryForViewModel(): Repository {
        val constrained = InstrumentationRegistry.getArguments().getString("PHASE2_CONSTRAINED_EVAL")
        require(constrained == null || constrained in setOf("true", "false")) { "Invalid constrained EVAL selection" }
        require(constrained != "true" || strictRuntime) { "Constrained experiment requires strict GPU runtime" }
        if (!strictRuntime) return repo
        val catalogs = config.graph.nodes.associate { node -> node.id to node.requiredComponentCatalog.map { it.id } }
        return object : Repository by repo {
            override suspend fun warmUp() {
                if (strictSession.budgeted) strictSession.checked("unsupported warm-up") {
                    error("Warm-up is outside the strict request budget")
                }
                repo.warmUp()
            }

            override suspend fun request(
                prompt: String, traceContext: RepositoryTraceContext?, samplingProfile: SamplingProfile?,
                evalFormat: com.negi.survey.slm.ExperimentalEvalFormat?,
            ): Flow<String> {
                if (!strictSession.budgeted) return repo.request(prompt, traceContext, samplingProfile, evalFormat)
                // Explicit format requests are not part of this fixture runner's budget adapter.
                return flow {
                    strictSession.checked("unsupported explicit-format request") {
                        error("Explicit-format overload is outside the strict budget adapter")
                    }
                }
            }

            override suspend fun request(prompt: String, traceContext: RepositoryTraceContext?): Flow<String> =
                request(prompt, traceContext, null)

            override suspend fun request(
                prompt: String, traceContext: RepositoryTraceContext?, samplingProfile: SamplingProfile?,
            ): Flow<String> = flow {
                strictSession.checked("request phase=${traceContext?.phase} temperature=${samplingProfile?.temperature ?: model.getFloatConfigValue(ConfigKey.TEMPERATURE, -1f)}") {
                    val ticket = strictSession.reserveRequest(
                        InstrumentationRegistry.getArguments().getString("RESULT_RUN_ID"),
                        traceContext?.phase?.name,
                        samplingProfile?.temperature ?: model.getFloatConfigValue(ConfigKey.TEMPERATURE, -1f),
                    )
                    val generation = checkNotNull(LiteRtLM.generationAtSessionSafepoint(model))
                    val terminal = CompletableDeferred<RepositoryTraceEvent.Finished>()
                    val trace = RepositoryTraceContext(
                        traceContext?.answerTraceId ?: "issue98",
                        traceContext?.questionId ?: "issue98",
                        traceContext?.phase ?: PromptPhase.EVAL,
                    ) { event ->
                        if (event is RepositoryTraceEvent.Finished) terminal.complete(event)
                        traceContext?.emit(event)
                    }
                    val ids = catalogs[trace.questionId].orEmpty()
                    val format = if (constrained == "true") ConstrainedEvalContract.format(trace.phase, ids) else null
                    Log.i(TAG, "PHASE2_REQUEST phase=${trace.phase} node=${trace.questionId} schema=${format?.schema ?: "none"}")
                    repo.request(prompt, trace, samplingProfile, format).collect { emit(it) }
                    // Flow completion is logical; the existing Finished event follows native repair.
                    val finished = withTimeout(60_000L) { terminal.await() }
                    strictSession.confirmTerminal(finished.terminalStatus, finished.error, ticket) {
                        val current = checkNotNull(LiteRtLM.generationAtSessionSafepoint(model))
                        check(current.runtimeIdentity === generation.runtimeIdentity) {
                            "Unexpected Engine replacement during strict inference"
                        }
                    }
                }
            }
        }
    }

    @Test
    fun q7_q16_real_model_fixture_runner() {
        val iterations = instrumentationInt("ITERATIONS")?.coerceAtLeast(1) ?: 1
        val issue98 = instrumentationString("ISSUE98_MATRIX") == "true"
        if (issue98) {
            check(strictRuntime && iterations == 1) { "Issue #98 requires strict mode and one iteration" }
        }
        val phase2Matrix = instrumentationString("PHASE2_MATRIX") == "true"
        check(!phase2Matrix || (strictRuntime && iterations == 1 && !issue98))
        val matrix = if (phase2Matrix) ConstrainedEvalContract.fixtures(fixtureLanguage())
            else FollowupSemanticFixtures.forLanguage(fixtureLanguage(), issue98)
        val args = InstrumentationRegistry.getArguments()
        val legacyIds = args.getString("ISSUE98_FIXTURES")
        check(legacyIds == null || issue98) { "ISSUE98_FIXTURES requires ISSUE98_MATRIX" }
        check(legacyIds == null || (args.getString("FIXTURE_IDS") == null && args.getString("NODE_IDS") == null)) {
            "Do not combine ISSUE98_FIXTURES with generic selectors"
        }
        val selectedFixtures = selectFixtures(
            matrix, args.getString("FIXTURE_IDS") ?: legacyIds, args.getString("NODE_IDS"),
            fixtureId = { it.fixtureId }, nodeId = { it.nodeId },
        )
        val report = ResultReporter(
            filesDir = appCtx.filesDir,
            runId = instrumentationString("RESULT_RUN_ID"),
            expectedLanguage = fixtureLanguage().code,
            runtimeMetadata = { nodeId ->
                JSONObject().apply {
                    put("strictRuntime", strictRuntime)
                    put("constrainedEval", instrumentationString("PHASE2_CONSTRAINED_EVAL") == "true")
                    val ids = config.graph.nodes.first { it.id == nodeId }.requiredComponentCatalog.map { it.id }
                    if (instrumentationString("PHASE2_CONSTRAINED_EVAL") == "true") {
                        put("evalSchema", ConstrainedEvalContract.schema(ids).toString())
                    }
                    put("configAsset", configAssetName())
                    put("top_k", model.getIntConfigValue(ConfigKey.TOP_K, -1))
                    put("top_p", model.getFloatConfigValue(ConfigKey.TOP_P, -1f))
                    put("temperature", model.getFloatConfigValue(ConfigKey.TEMPERATURE, -1f))
                    put("eval_temperature", config.resolvePhaseSampling(nodeId)?.evalTemperature
                        ?: model.getFloatConfigValue(ConfigKey.TEMPERATURE, -1f).toDouble())
                    put("followup_temperature", config.resolvePhaseSampling(nodeId)?.followupTemperature
                        ?: model.getFloatConfigValue(ConfigKey.TEMPERATURE, -1f).toDouble())
                    put("max_tokens", model.getIntConfigValue(ConfigKey.MAX_TOKENS, -1))
                }
            },
        )
        val classifications = linkedMapOf<ResultClassification, Int>()
        var stoppedAfterTimeout = false
        val fixture = hostAiScreen()

        fixtureIterations@ for (iteration in 1..iterations) {
            fixtureCases@ for (fixtureCase in selectedFixtures) {
                val attempt = runCatching {
                    runFixture(
                        fixture = fixture,
                        fixtureCase = fixtureCase,
                        iteration = iteration,
                    )
                }
                val result = attempt.getOrElse { error ->
                    failedFixtureResult(fixture, fixtureCase, iteration, error)
                }
                report.append(result)
                if (strictRuntime) {
                    runBlocking {
                        strictSession.checked("fixture ${fixtureCase.fixtureId}") {
                            check(!result.evalTimedOut && !result.followupTimedOut &&
                                result.evalError == null && result.followupError == null && attempt.isSuccess) {
                                "Fixture runtime failure: ${result.classification}"
                            }
                        }
                    }
                }
                classifications[result.classification] =
                    (classifications[result.classification] ?: 0) + 1

                attempt.exceptionOrNull()?.let { error ->
                    if (result.classification != ResultClassification.TIMEOUT) throw error
                }

                // Native timeouts can leave cleanup in progress; preserve the recorded result
                // but do not begin another real inference in this test method. Timeout is a
                // report-only model outcome, not an infrastructure failure.
                if (result.classification == ResultClassification.TIMEOUT) {
                    stoppedAfterTimeout = true
                    break@fixtureCases
                }
            }
            if (stoppedAfterTimeout) break@fixtureIterations
        }

        Log.i(
            TAG,
            "REAL_AI_FIXTURE_SUMMARY iterations=$iterations fixtures=${selectedFixtures.map { it.fixtureId }} " +
                "stoppedAfterTimeout=$stoppedAfterTimeout " +
                "classifications=$classifications report=${report.file.absolutePath}",
        )
    }

    /**
     * Reproduces the Issue #77 ownership transition with the real runtimes:
     * Q10 two-step evaluation, LiteRT release, Whisper transcription, Whisper
     * release, LiteRT reinitialization, and Q10 re-evaluation with the
     * answered follow-up still present in the survey context.
     *
     * This is intentionally separate from [q7_q16_real_model_fixture_runner]
     * so the established warm-run evidence path does not acquire Whisper.
     */
    @Test
    fun issue77_q10_real_litert_whisper_litert_handoff() {
        val iterations = instrumentationInt("ISSUE77_HANDOFF_ITERATIONS")?.coerceAtLeast(1) ?: 1
        val fixtureCase = FIXTURES.first { it.nodeId == ISSUE77_NODE_ID }
        val fixture = hostAiScreen()

        for (iteration in 1..iterations) {
            runIssue77HandoffCycle(fixture, fixtureCase, iteration)
        }
    }

    private fun runIssue77HandoffCycle(
        fixture: Fixture,
        fixtureCase: SemanticFixture,
        iteration: Int,
    ) {
        composeRule.runOnIdle { fixture.selectNode(ISSUE77_NODE_ID) }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            fixture.survey.resetToStart()
            fixture.survey.goto(ISSUE77_NODE_ID)
        }

        val contextKey = "sid=${fixture.survey.sessionId.value}|nid=$ISSUE77_NODE_ID"
        waitForFreshContext(contextKey)
        val rootQuestion = fixture.survey.getQuestion(ISSUE77_NODE_ID)
        assertTrue("Q10 root question must be present", rootQuestion.isNotBlank())

        val initialSubmission = submitAndAwaitStable(
            answer = fixtureCase.answer,
            contextKey = contextKey,
            nodeId = ISSUE77_NODE_ID,
            fixture = fixture,
        )
        val initialEval = initialSubmission.steps.first { it.phase == PromptPhase.EVAL }
        assertTrue("initial Q10 EVAL must not time out", !initialEval.timedOut)
        assertTrue("initial Q10 EVAL must not fail", initialEval.error == null)
        assertTrue(
            "initial Q10 EVAL must be a valid strict JSON object",
            parseStrictModelJsonObject(initialEval.raw) != null,
        )

        val initialAdmission = SurveyAiPolicy.evaluateAdmission(
            raw = initialEval.raw,
            timedOut = initialEval.timedOut,
            error = initialEval.error,
            remaining = fixture.survey.remainingFollowups(ISSUE77_NODE_ID),
            requiredComponents = fixture.survey.requiredComponentsFor(ISSUE77_NODE_ID),
            requiredComponentIds = fixture.survey.requiredComponentCatalogFor(ISSUE77_NODE_ID).map { it.id },
        )
        assertEquals(
            "initial Q10 EVAL must require a follow-up",
            SurveyAiDecision.GENERATE,
            initialAdmission.decision,
        )
        val generatedFollowup = fixture.survey.followups.value[ISSUE77_NODE_ID]
            .orEmpty()
            .singleOrNull()
            ?.question
        assertTrue("initial Q10 FOLLOWUP must be generated", !generatedFollowup.isNullOrBlank())

        val coordinator = appCtx.applicationContext as? SurveyApp
            ?: throw AssertionError("Expected SurveyApp application context")
        val wav = copyIssue77WhisperFixture(iteration)
        val transcript = try {
            runBlocking {
                // Adopt the already-real LiteRT runtime, then use the same production
                // coordinator transition that releases it before Whisper acquisition.
                coordinator.heavyRuntimeCoordinator.withLiteRt(
                    releaseLiteRt = { lease -> SLM.closeGenerationIfCurrent(lease, "issue77") },
                    generationLease = { checkNotNull(SLM.currentGenerationLease(model)) },
                ) { Unit }
                coordinator.heavyRuntimeCoordinator.withWhisper {
                    WhisperEngine.ensureInitializedFromAsset(
                        context = appCtx,
                        assetPath = ISSUE77_WHISPER_MODEL_ASSET,
                    ).getOrThrow()
                }
                assertTrue(
                    "Whisper must be initialized after the LiteRT-to-Whisper transition",
                    WhisperEngine.isInitializedForAsset(ISSUE77_WHISPER_MODEL_ASSET),
                )
                WhisperEngine.transcribeWaveFile(wav, lang = "en").getOrThrow()
            }
        } finally {
            wav.delete()
        }
        assertTrue("Whisper transcript must be nonblank", transcript.isNotBlank())

        runBlocking {
            coordinator.heavyRuntimeCoordinator.withLiteRt(
                releaseLiteRt = { lease -> SLM.closeGenerationIfCurrent(lease, "issue77") },
                generationLease = { checkNotNull(SLM.currentGenerationLease(model)) },
            ) {
                SLM.initializeIfNeeded(
                    context = appCtx,
                    model = model,
                    supportImage = false,
                    supportAudio = false,
                )
            }
        }
        assertFalse(
            "Whisper must be released before LiteRT reinitialization completes",
            WhisperEngine.isInitializedForAsset(ISSUE77_WHISPER_MODEL_ASSET),
        )

        val beforePostEvalRunId = vm.stepHistory.value.maxOfOrNull { it.runId } ?: 0L
        awaitMainComposerInput("Q10 post-handoff")
        composeRule.onNode(hasSetTextAction()).performTextReplacement(transcript)
        composeRule.onNodeWithContentDescription("Send").performClick()
        awaitState("Q10 post-handoff inference") {
            val newSteps = vm.stepHistory.value.filter { it.runId > beforePostEvalRunId }
            !vm.loading.value && !vm.isRunning && newSteps.any { it.phase == PromptPhase.EVAL }
        }

        val postEval = vm.stepHistory.value
            .filter { it.runId > beforePostEvalRunId }
            .first { it.phase == PromptPhase.EVAL }
        val classification = classifyIssue77PostHandoffEval(postEval)
        val postAdmission = SurveyAiPolicy.evaluateAdmission(
            raw = postEval.raw,
            timedOut = postEval.timedOut,
            error = postEval.error,
            remaining = fixture.survey.remainingFollowups(ISSUE77_NODE_ID),
            requiredComponents = fixture.survey.requiredComponentsFor(ISSUE77_NODE_ID),
            requiredComponentIds = fixture.survey.requiredComponentCatalogFor(ISSUE77_NODE_ID).map { it.id },
        )
        val answeredFollowup = fixture.survey.followups.value[ISSUE77_NODE_ID]
            .orEmpty()
            .firstOrNull { it.question == generatedFollowup }
            ?.answer
        assertEquals(
            "the transcribed follow-up answer must remain in the original Q10 context",
            transcript,
            answeredFollowup,
        )

        Log.i(
            TAG,
            "ISSUE77_HANDOFF_RESULT iteration=$iteration node=$ISSUE77_NODE_ID " +
                "initialEvalRunId=${initialEval.runId} initialFollowupGenerated=${!generatedFollowup.isNullOrBlank()} " +
                "whisperFixture=$ISSUE77_WHISPER_FIXTURE_ASSET transcriptLen=${transcript.length} " +
                "postEvalRunId=${postEval.runId} postEvalLen=${postEval.raw.length} " +
                "postEvalTimedOut=${postEval.timedOut} postEvalError=${postEval.error != null} " +
                "classification=$classification parserValid=${parseStrictModelJsonObject(postEval.raw) != null} " +
                "postPolicyDecision=${postAdmission.decision}",
        )
    }

    /** Metadata-only classification; it does not affect the production parser or policy. */
    private fun classifyIssue77PostHandoffEval(
        step: AiViewModel.StepSnapshot,
    ): Issue77PostHandoffClassification = when {
        step.timedOut -> Issue77PostHandoffClassification.TIMEOUT
        step.error != null -> Issue77PostHandoffClassification.RUNTIME_ERROR
        parseStrictModelJsonObject(step.raw) != null -> Issue77PostHandoffClassification.VALID_SINGLE_OBJECT
        else -> {
            val firstObjectEnd = firstJsonObjectEnd(step.raw.trim())
            val suffix = firstObjectEnd?.let { step.raw.trim().substring(it + 1).trim() }
            when {
                suffix?.startsWith("{") == true -> Issue77PostHandoffClassification.CONCATENATED_OBJECTS
                !suffix.isNullOrEmpty() -> Issue77PostHandoffClassification.TRAILING_NON_JSON
                else -> Issue77PostHandoffClassification.INVALID_SINGLE_OBJECT
            }
        }
    }

    /** Returns the closing offset for one JSON object while respecting quoted strings. */
    private fun firstJsonObjectEnd(text: String): Int? {
        if (!text.startsWith('{')) return null
        var depth = 0
        var quoted = false
        var escaped = false
        text.forEachIndexed { index, char ->
            if (quoted) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> quoted = false
                }
            } else {
                when (char) {
                    '"' -> quoted = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return index
                    }
                }
            }
        }
        return null
    }

    private fun copyIssue77WhisperFixture(iteration: Int): File {
        val output = File.createTempFile("issue77-q10-$iteration-", ".wav", appCtx.cacheDir)
        InstrumentationRegistry.getInstrumentation().context.assets
            .open(ISSUE77_WHISPER_FIXTURE_ASSET)
            .use { input ->
                FileOutputStream(output).use(input::copyTo)
            }
        return output
    }

    private fun hostAiScreen(): Fixture {
        lateinit var vmSurvey: SurveyViewModel
        lateinit var activeNodeId: MutableState<String>

        composeRule.setContent {
            val backStack = rememberNavBackStack(FlowHome)
            vmSurvey = remember { SurveyViewModel(backStack, config) }
            activeNodeId = remember { mutableStateOf(FIXTURES.first().nodeId) }
            AiScreen(
                nodeId = activeNodeId.value,
                vmSurvey = vmSurvey,
                vmAI = vm,
                onNext = {},
                onBack = {},
            )
        }
        composeRule.waitForIdle()
        Log.i(TAG, "REAL_AI_FIXTURE_HOST_READY")
        return Fixture(vmSurvey) { nodeId -> activeNodeId.value = nodeId }
    }

    /**
     * Each fixture enters a new survey/session context while intentionally reusing
     * the already-warm model runtime.
     */
    private fun runFixture(
        fixture: Fixture,
        fixtureCase: SemanticFixture,
        iteration: Int,
    ): FixtureResult {
        val startedAt = SystemClock.elapsedRealtime()
        val previousSessionId = fixture.survey.sessionId.value
        val previousSurveyUuid = fixture.survey.surveyUuid.value
        val nodeId = fixtureCase.nodeId

        composeRule.runOnIdle { fixture.selectNode(nodeId) }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            fixture.survey.resetToStart()
            fixture.survey.goto(nodeId)
        }

        val sessionId = fixture.survey.sessionId.value
        val surveyUuid = fixture.survey.surveyUuid.value
        val contextKey = "sid=$sessionId|nid=$nodeId"
        waitForFreshContext(contextKey)
        val questionText = fixture.survey.getQuestion(nodeId)
        assertTrue("$nodeId question text must be present", questionText.isNotBlank())

        assertTrue("sessionId must change for $nodeId iteration $iteration", sessionId != previousSessionId)
        assertTrue("surveyUuid must change for $nodeId iteration $iteration", surveyUuid != previousSurveyUuid)
        assertTrue("$nodeId must be configured as TWO_STEP", fixture.survey.hasTwoStepPrompt(nodeId))
        assertEquals("$nodeId must start empty", "", fixture.survey.getAnswer(nodeId))
        assertTrue("$nodeId follow-ups must start empty", fixture.survey.followups.value[nodeId].orEmpty().isEmpty())
        assertEquals(
            "new context must be MAIN",
            AiViewModel.ComposerRole.MAIN,
            vm.conversationStateFlow(contextKey).value.role,
        )
        assertEquals("new context draft must be empty", "", vm.conversationStateFlow(contextKey).value.composerDraft)
        assertTrue(
            "previous iteration user state must not leak into the new context",
            vm.chatHistoryFlow(contextKey).value.none { it.sender == AiViewModel.ChatSender.USER },
        )

        val submission = submitAndAwaitStable(fixtureCase.answer, contextKey, nodeId, fixture)
        val mainSteps = submission.steps
        val evaluation = mainSteps.first { it.phase == PromptPhase.EVAL }
        assertEquals(AiViewModel.EvalMode.EVAL_JSON, evaluation.mode)
        val requiredComponentIds = fixture.survey.requiredComponentCatalogFor(nodeId).map { it.id }
        val admission = SurveyAiPolicy.evaluateAdmission(
            raw = evaluation.raw,
            timedOut = evaluation.timedOut,
            error = evaluation.error,
            remaining = fixture.survey.maxFollowups,
            requiredComponents = fixture.survey.requiredComponentsFor(nodeId),
            requiredComponentIds = requiredComponentIds,
        )
        val parseSuccess = parseStrictModelJsonObject(evaluation.raw) != null
        val entries = fixture.survey.followups.value[nodeId].orEmpty()
        val generation = mainSteps.lastOrNull { it.phase == PromptPhase.FOLLOWUP }
        val conversation = vm.conversationStateFlow(contextKey).value
        val expectedIdsMatch = fixtureCase.expectedMissingIds?.let {
            if (instrumentationString("ISSUE98_MATRIX") == "true") {
                it.toSet() == admission.missingPoints.toSet() &&
                    admission.missingPoints.distinct().size == admission.missingPoints.size
            } else it == admission.missingPoints
        }
        val expectedDecisionMatch = admission.decision == fixtureCase.expectedDecision
        val requiredMissingIdsMatch = fixtureCase.requiredMissingIds.takeIf { it.isNotEmpty() }
            ?.let { requiredIds -> requiredIds.all { it in admission.missingPoints } }
        val allowedMissingIdsMatch = fixtureCase.allowedMissingIds?.let { allowedIds ->
            admission.missingPoints.all { it in allowedIds }
        }
        val policyAcceptedFollowup = generation?.followups?.firstOrNull()?.let { candidate ->
            SurveyAiPolicy.acceptQuestion(
                raw = candidate,
                timedOut = generation.timedOut,
                error = generation.error,
                existing = emptyList(),
            )
        }
        val acceptedFollowup = entries.singleOrNull()?.question
        val unexpectedNoFollowup = fixtureCase.expectsFollowup && acceptedFollowup == null
        val unnecessaryFollowup = !fixtureCase.expectsFollowup && acceptedFollowup != null
        val followupBehaviorMatch = when {
            fixtureCase.expectsFollowup -> generation != null && policyAcceptedFollowup != null && acceptedFollowup != null
            else -> generation == null && acceptedFollowup == null
        }
        val followupReasksSuppliedInformation = fixtureCase.rejectDirectSuppliedInformationReask
            .takeIf { it }
            ?.let { isDirectQ14SuppliedInformationReask(acceptedFollowup) }
        val deterministicExpectationMatch = listOfNotNull(
            expectedIdsMatch,
            requiredMissingIdsMatch,
            allowedMissingIdsMatch,
            followupReasksSuppliedInformation?.not(),
        ).takeIf { it.isNotEmpty() }?.all { it }
        val classification = classify(
            fixtureCase = fixtureCase,
            parseSuccess = parseSuccess,
            admission = admission.decision,
            deterministicExpectationMatch = deterministicExpectationMatch,
            generation = generation,
            policyAcceptedFollowup = policyAcceptedFollowup,
            acceptedFollowup = acceptedFollowup,
            steps = mainSteps,
        )

        return FixtureResult(
            fixtureId = fixtureCase.fixtureId,
            nodeId = nodeId,
            category = fixtureCase.category,
            iteration = iteration,
            questionText = questionText,
            answer = fixtureCase.answer,
            semanticUnresolvedTarget = fixtureCase.semanticUnresolvedTarget,
            suppliedInformation = fixtureCase.suppliedInformation,
            expectedDecision = fixtureCase.expectedDecision,
            expectedDecisionMatch = expectedDecisionMatch,
            expectedMissingIds = fixtureCase.expectedMissingIds,
            requiredMissingIds = fixtureCase.requiredMissingIds,
            allowedMissingIds = fixtureCase.allowedMissingIds,
            rawEval = evaluation.raw,
            parseSuccess = parseSuccess,
            policyDecision = admission.decision,
            canonicalMissingPoints = admission.missingPoints,
            expectedMissingIdsMatch = expectedIdsMatch,
            requiredMissingIdsMatch = requiredMissingIdsMatch,
            allowedMissingIdsMatch = allowedMissingIdsMatch,
            followupReasksSuppliedInformation = followupReasksSuppliedInformation,
            deterministicExpectationMatch = deterministicExpectationMatch,
            rawFollowup = generation?.raw,
            policyFollowupAccepted = policyAcceptedFollowup != null,
            followupAccepted = acceptedFollowup != null,
            acceptedFollowup = acceptedFollowup,
            expectedFollowup = fixtureCase.expectsFollowup,
            followupBehaviorMatch = followupBehaviorMatch,
            unnecessaryFollowup = unnecessaryFollowup,
            unexpectedNoFollowup = unexpectedNoFollowup,
            evalTimedOut = evaluation.timedOut,
            followupTimedOut = generation?.timedOut ?: false,
            evalError = evaluation.error,
            followupError = generation?.error,
            evalObservedElapsedMs = submission.evalObservedElapsedMs,
            followupObservedElapsedMs = submission.followupObservedElapsedMs,
            overallElapsedMs = SystemClock.elapsedRealtime() - startedAt,
            composerRole = conversation.role.name,
            classification = classification,
            languageReviewStatus = if (generation?.raw.isNullOrBlank()) {
                LanguageReviewStatus.NOT_APPLICABLE
            } else {
                LanguageReviewStatus.REVIEW
            },
            languageReviewNote = if (generation?.raw.isNullOrBlank()) {
                "No generated follow-up is available for language review."
            } else {
                "Manual ${fixtureLanguage().displayName} review required; no automatic language detector is used."
            },
        )
    }

    private fun waitForFreshContext(contextKey: String) {
        awaitState("fresh context=$contextKey") {
            vm.conversationStateFlow(contextKey).value.activePromptQuestion.isNotBlank() &&
                !vm.loading.value &&
                !vm.isRunning
        }
    }

    private fun submitAndAwaitStable(
        answer: String,
        contextKey: String,
        nodeId: String,
        fixture: Fixture,
    ): SubmissionResult {
        val baselineRunId = vm.stepHistory.value.maxOfOrNull { it.runId } ?: 0L
        val startedAt = SystemClock.elapsedRealtime()
        var evalObservedElapsedMs: Long? = null
        var followupObservedElapsedMs: Long? = null
        awaitMainComposerInput(nodeId)
        composeRule.onNode(hasSetTextAction()).performTextReplacement(answer)
        composeRule.onNodeWithContentDescription("Send").performClick()
        Log.i(TAG, "REAL_AI_FIXTURE_SUBMITTED node=$nodeId context=$contextKey")

        awaitState("$nodeId inference") {
            val newSteps = vm.stepHistory.value.filter { it.runId > baselineRunId }
            val elapsedMs = SystemClock.elapsedRealtime() - startedAt
            if (evalObservedElapsedMs == null && newSteps.any { it.phase == PromptPhase.EVAL }) {
                evalObservedElapsedMs = elapsedMs
            }
            if (followupObservedElapsedMs == null && newSteps.any { it.phase == PromptPhase.FOLLOWUP }) {
                followupObservedElapsedMs = elapsedMs
            }
            val conversation = vm.conversationStateFlow(contextKey).value
            val hasUnansweredFollowup = fixture.survey.followups.value[nodeId].orEmpty().any { it.answer == null }
            val hasEvaluationFailure = newSteps.any { step ->
                    step.phase == PromptPhase.EVAL &&
                    SurveyAiPolicy.evaluateAdmission(
                        raw = step.raw,
                        timedOut = step.timedOut,
                        error = step.error,
                        remaining = fixture.survey.maxFollowups,
                        requiredComponents = fixture.survey.requiredComponentsFor(nodeId),
                        requiredComponentIds = fixture.survey.requiredComponentCatalogFor(nodeId).map { it.id },
                    ).decision == SurveyAiDecision.FAILURE
            }
            !vm.loading.value && !vm.isRunning &&
                (hasUnansweredFollowup || conversation.turnCompleted || hasEvaluationFailure)
        }

        val newSteps = vm.stepHistory.value.filter { it.runId > baselineRunId }
        assertTrue("$nodeId must complete at least one model step", newSteps.isNotEmpty())
        assertTrue(
            "$nodeId may contain at most one consistency-repair FOLLOWUP phase",
            newSteps.count { it.phase == PromptPhase.FOLLOWUP } <= 1,
        )
        return SubmissionResult(newSteps, evalObservedElapsedMs, followupObservedElapsedMs)
    }

    private fun awaitMainComposerInput(label: String) {
        val startedAt = SystemClock.elapsedRealtime()
        var lastUiState = "not queried"
        composeRule.waitForIdle()
        try {
            composeRule.waitUntil(timeoutMillis = UI_TIMEOUT_MS) {
                runCatching {
                    composeRule.onNode(hasSetTextAction()).fetchSemanticsNode().also {
                        lastUiState = "inputNodePresent"
                    }
                    true
                }.getOrElse { error ->
                    lastUiState = "composeRootUnavailable=${error.javaClass.simpleName}:${error.message}"
                    false
                }
            }
            composeRule.onNode(hasSetTextAction()).fetchSemanticsNode()
            Log.i(
                TAG,
                "REAL_AI_FIXTURE_UI_READY label=$label state=$lastUiState " +
                    "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}",
            )
        } catch (error: Throwable) {
            Log.e(
                TAG,
                "REAL_AI_FIXTURE_UI_UNAVAILABLE label=$label state=$lastUiState " +
                    "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}",
                error,
            )
            throw error
        }
    }

    private fun awaitState(label: String, predicate: () -> Boolean) {
        try {
            composeRule.waitUntil(timeoutMillis = STATE_TIMEOUT_MS, condition = predicate)
        } catch (error: Throwable) {
            Log.e(
                TAG,
                "REAL_AI_SOAK_TIMEOUT label=$label loading=${vm.loading.value} " +
                    "running=${vm.isRunning} history=${vm.stepHistory.value.map { "${it.runId}:${it.phase}:timeout=${it.timedOut}" }}",
                error,
            )
            throw AssertionError("Timed out waiting for real LiteRT state: $label", error)
        }
    }

    /**
     * Q14 already establishes that maize is fed to livestock. This deliberately
     * narrow check only catches a direct yes/no repetition of that supplied fact;
     * the adequacy of the remaining question stays semantic-review evidence.
     */
    private fun isDirectQ14SuppliedInformationReask(question: String?): Boolean {
        val normalized = question?.lowercase()?.replace(Regex("\\s+"), " ")?.trim() ?: return false
        if (fixtureLanguage() == FixtureLanguage.ENGLISH) {
            return normalized.startsWith("do you feed maize to livestock") ||
                normalized.startsWith("do you feed your livestock maize") ||
                normalized.startsWith("do you feed white maize to livestock")
        }
        return normalized.startsWith("je unawapa mifugo mahindi") ||
            normalized.startsWith("je unawalisha mifugo mahindi")
    }

    private fun instrumentationInt(key: String): Int? =
        InstrumentationRegistry.getArguments().getString(key)?.trim()?.toIntOrNull()

    private fun instrumentationString(key: String): String? =
        InstrumentationRegistry.getArguments().getString(key)?.trim()?.takeIf { it.isNotEmpty() }

    private data class Fixture(
        val survey: SurveyViewModel,
        val selectNode: (String) -> Unit,
    )

    private data class SubmissionResult(
        val steps: List<AiViewModel.StepSnapshot>,
        val evalObservedElapsedMs: Long?,
        val followupObservedElapsedMs: Long?,
    )

    private enum class ResultClassification {
        PASS,
        EXPECTATION_MISMATCH,
        MALFORMED_EVAL,
        NO_FOLLOWUP,
        FOLLOWUP_REJECTED,
        TIMEOUT,
        RUNTIME_ERROR,
        SEMANTIC_REVIEW,
    }

    /**
     * Report-only language review state. The test deliberately does not infer
     * language quality from word lists: a reviewer classifies generated text
     * as PASS, REVIEW, or FAIL after inspecting the saved artifact.
     */
    private enum class LanguageReviewStatus {
        PASS,
        REVIEW,
        FAIL,
        NOT_APPLICABLE,
    }

    private enum class Issue77PostHandoffClassification {
        VALID_SINGLE_OBJECT,
        CONCATENATED_OBJECTS,
        TRAILING_NON_JSON,
        INVALID_SINGLE_OBJECT,
        TIMEOUT,
        RUNTIME_ERROR,
    }

    private data class FixtureResult(
        val fixtureId: String,
        val nodeId: String,
        val category: FixtureCategory,
        val iteration: Int,
        val questionText: String,
        val answer: String,
        val semanticUnresolvedTarget: String,
        val suppliedInformation: String,
        val expectedDecision: SurveyAiDecision,
        val expectedDecisionMatch: Boolean,
        val expectedMissingIds: List<String>?,
        val requiredMissingIds: List<String>,
        val allowedMissingIds: List<String>?,
        val rawEval: String,
        val parseSuccess: Boolean,
        val policyDecision: SurveyAiDecision,
        val canonicalMissingPoints: List<String>,
        val expectedMissingIdsMatch: Boolean?,
        val requiredMissingIdsMatch: Boolean?,
        val allowedMissingIdsMatch: Boolean?,
        val followupReasksSuppliedInformation: Boolean?,
        val deterministicExpectationMatch: Boolean?,
        val rawFollowup: String?,
        val policyFollowupAccepted: Boolean,
        val followupAccepted: Boolean,
        val acceptedFollowup: String?,
        val expectedFollowup: Boolean,
        val followupBehaviorMatch: Boolean,
        val unnecessaryFollowup: Boolean,
        val unexpectedNoFollowup: Boolean,
        val evalTimedOut: Boolean,
        val followupTimedOut: Boolean,
        val evalError: String?,
        val followupError: String?,
        val evalObservedElapsedMs: Long?,
        val followupObservedElapsedMs: Long?,
        val overallElapsedMs: Long,
        val composerRole: String,
        val classification: ResultClassification,
        val languageReviewStatus: LanguageReviewStatus,
        val languageReviewNote: String,
    )

    private fun classify(
        fixtureCase: SemanticFixture,
        parseSuccess: Boolean,
        admission: SurveyAiDecision,
        deterministicExpectationMatch: Boolean?,
        generation: AiViewModel.StepSnapshot?,
        policyAcceptedFollowup: String?,
        acceptedFollowup: String?,
        steps: List<AiViewModel.StepSnapshot>,
    ): ResultClassification = when {
        steps.any { it.timedOut } -> ResultClassification.TIMEOUT
        steps.any { it.error != null } -> ResultClassification.RUNTIME_ERROR
        !parseSuccess || admission == SurveyAiDecision.FAILURE -> ResultClassification.MALFORMED_EVAL
        admission != fixtureCase.expectedDecision || deterministicExpectationMatch == false ->
            ResultClassification.EXPECTATION_MISMATCH
        fixtureCase.expectsFollowup && generation == null -> ResultClassification.NO_FOLLOWUP
        fixtureCase.expectsFollowup && (policyAcceptedFollowup == null || acceptedFollowup == null) ->
            ResultClassification.FOLLOWUP_REJECTED
        fixtureCase.expectedMissingIds == null -> ResultClassification.SEMANTIC_REVIEW
        else -> ResultClassification.PASS
    }

    private fun failedFixtureResult(
        fixture: Fixture,
        fixtureCase: SemanticFixture,
        iteration: Int,
        error: Throwable,
    ): FixtureResult {
        val timedOut = error.message?.contains("Timed out waiting for real LiteRT state") == true
        return FixtureResult(
            fixtureId = fixtureCase.fixtureId,
            nodeId = fixtureCase.nodeId,
            category = fixtureCase.category,
            iteration = iteration,
            questionText = runCatching { fixture.survey.getQuestion(fixtureCase.nodeId) }.getOrDefault(""),
            answer = fixtureCase.answer,
            semanticUnresolvedTarget = fixtureCase.semanticUnresolvedTarget,
            suppliedInformation = fixtureCase.suppliedInformation,
            expectedDecision = fixtureCase.expectedDecision,
            expectedDecisionMatch = false,
            expectedMissingIds = fixtureCase.expectedMissingIds,
            requiredMissingIds = fixtureCase.requiredMissingIds,
            allowedMissingIds = fixtureCase.allowedMissingIds,
            rawEval = vm.raw.value.orEmpty(),
            parseSuccess = false,
            policyDecision = SurveyAiDecision.FAILURE,
            canonicalMissingPoints = emptyList(),
            expectedMissingIdsMatch = null,
            requiredMissingIdsMatch = null,
            allowedMissingIdsMatch = null,
            followupReasksSuppliedInformation = null,
            deterministicExpectationMatch = null,
            rawFollowup = null,
            policyFollowupAccepted = false,
            followupAccepted = false,
            acceptedFollowup = null,
            expectedFollowup = fixtureCase.expectsFollowup,
            followupBehaviorMatch = false,
            unnecessaryFollowup = false,
            unexpectedNoFollowup = fixtureCase.expectsFollowup,
            evalTimedOut = timedOut,
            followupTimedOut = false,
            evalError = error.message ?: error.javaClass.simpleName,
            followupError = null,
            evalObservedElapsedMs = null,
            followupObservedElapsedMs = null,
            overallElapsedMs = 0L,
            composerRole = "UNKNOWN",
            classification = if (timedOut) ResultClassification.TIMEOUT else ResultClassification.RUNTIME_ERROR,
            languageReviewStatus = LanguageReviewStatus.NOT_APPLICABLE,
            languageReviewNote = "No generated follow-up is available for language review.",
        )
    }

    /** Test-only NDJSON evidence sink; it is intentionally outside production trace directories. */
    private class ResultReporter(
        filesDir: File,
        runId: String?,
        private val expectedLanguage: String,
        private val runtimeMetadata: (String) -> JSONObject,
    ) {
        private val normalizedRunId = runId
            ?.replace(Regex("[^A-Za-z0-9_.-]"), "_")
            ?.takeIf { it.isNotBlank() }
            ?: "issue92_${System.currentTimeMillis()}"
        private var nextRecordSequence = 1
        val file = File(
            File(filesDir, "real_model_test_results").apply { mkdirs() },
            "$normalizedRunId.ndjson",
        )

        init {
            file.createNewFile()
            Log.i(TAG, "REAL_AI_FIXTURE_REPORT_PATH runId=$normalizedRunId path=${file.absolutePath}")
        }

        fun append(result: FixtureResult) {
            val record = JSONObject().apply {
                put("schemaVersion", 2)
                put("runId", normalizedRunId)
                put("fixtureId", result.fixtureId)
                put("nodeId", result.nodeId)
                put("category", result.category.name)
                put("iteration", result.iteration)
                put("questionText", result.questionText)
                put("initialAnswer", result.answer)
                put("semanticUnresolvedTarget", result.semanticUnresolvedTarget)
                put("suppliedInformation", result.suppliedInformation)
                put("expectedPolicyDecision", result.expectedDecision.name)
                put("expectedDecisionMatch", result.expectedDecisionMatch)
                put("expectedMissingIds", result.expectedMissingIds?.let { JSONArray(it) } ?: JSONObject.NULL)
                put("requiredMissingIds", JSONArray(result.requiredMissingIds))
                put("allowedMissingIds", result.allowedMissingIds?.let { JSONArray(it) } ?: JSONObject.NULL)
                put("rawEval", result.rawEval)
                put("runtime", runtimeMetadata(result.nodeId))
                val evalObject = parseStrictModelJsonObject(result.rawEval)?.let { JSONObject(it.toString()) }
                put("rawMissingIds", evalObject?.optJSONArray("missing_points") ?: JSONObject.NULL)
                put("score", evalObject?.opt("score") ?: JSONObject.NULL)
                put("followupNeeded", evalObject?.opt("followup_needed") ?: JSONObject.NULL)
                put("productionParseSuccess", result.parseSuccess)
                put("productionPolicyDecision", result.policyDecision.name)
                put("canonicalMissingPoints", JSONArray(result.canonicalMissingPoints))
                put("expectedMissingIdsMatch", result.expectedMissingIdsMatch ?: JSONObject.NULL)
                put("requiredMissingIdsMatch", result.requiredMissingIdsMatch ?: JSONObject.NULL)
                put("allowedMissingIdsMatch", result.allowedMissingIdsMatch ?: JSONObject.NULL)
                put("followupReasksSuppliedInformation", result.followupReasksSuppliedInformation ?: JSONObject.NULL)
                put("deterministicExpectationMatch", result.deterministicExpectationMatch ?: JSONObject.NULL)
                put("rawFollowup", result.rawFollowup ?: JSONObject.NULL)
                put("productionFollowupPolicyAccepted", result.policyFollowupAccepted)
                put("followupAccepted", result.followupAccepted)
                put("acceptedFollowup", result.acceptedFollowup ?: JSONObject.NULL)
                put("expectedFollowup", result.expectedFollowup)
                put("followupBehaviorMatch", result.followupBehaviorMatch)
                put("unnecessaryFollowup", result.unnecessaryFollowup)
                put("unexpectedNoFollowup", result.unexpectedNoFollowup)
                put("evalTimedOut", result.evalTimedOut)
                put("followupTimedOut", result.followupTimedOut)
                put("evalError", result.evalError ?: JSONObject.NULL)
                put("followupError", result.followupError ?: JSONObject.NULL)
                put("evalObservedElapsedMs", result.evalObservedElapsedMs ?: JSONObject.NULL)
                put("followupObservedElapsedMs", result.followupObservedElapsedMs ?: JSONObject.NULL)
                put("overallElapsedMs", result.overallElapsedMs)
                put("composerRole", result.composerRole)
                put("classification", result.classification.name)
                put("expectedLanguage", expectedLanguage)
                put("languageReviewStatus", result.languageReviewStatus.name)
                put("languageReviewNote", result.languageReviewNote)
            }
            val recordText = record.toString()
            // The shell runner first tries this app-private file. It is fsynced
            // before the teardown-safe logcat export is emitted.
            // Sync each fixture so a process teardown cannot lose already-observed evidence.
            FileOutputStream(file, true).use { output ->
                output.write((recordText + "\n").toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            val recordSequence = nextRecordSequence++
            exportToLogcat(recordText, recordSequence)
            Log.i(
                TAG,
                "REAL_AI_FIXTURE_NDJSON runId=$normalizedRunId record=$recordSequence bytes=${recordText.length}",
            )
            Log.i(
                TAG,
                "REAL_AI_FIXTURE_RESULT fixture=${result.fixtureId} node=${result.nodeId} category=${result.category} iter=${result.iteration} " +
                    "classification=${result.classification} decision=${result.policyDecision} " +
                    "missing=${result.canonicalMissingPoints} report=${file.absolutePath}",
            )
        }

        /**
         * Connected instrumentation can uninstall the side-by-side target package
         * before the host runner can use run-as. Emit a bounded, exact-run export
         * after the durable app-private append so the runner can reconstruct raw
         * NDJSON from its run-scoped logcat capture without selecting stale output.
         */
        private fun exportToLogcat(recordText: String, recordSequence: Int) {
            val encoded = Base64.encodeToString(recordText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val chunks = encoded.chunked(LOGCAT_EXPORT_CHUNK_CHARS)
            chunks.forEachIndexed { index, chunk ->
                Log.i(
                    TAG,
                    "REAL_AI_FIXTURE_EXPORT|$normalizedRunId|$recordSequence|${index + 1}|${chunks.size}|$chunk",
                )
            }
        }
    }

    private companion object {
        const val TAG = "RealLiteRtAiFollowup"
        const val STATE_TIMEOUT_MS = 120_000L
        const val UI_TIMEOUT_MS = 15_000L
        const val ISSUE77_NODE_ID = "Q10"
        const val ISSUE77_WHISPER_MODEL_ASSET = "models/ggml-small-q5_1.bin"
        const val ISSUE77_WHISPER_FIXTURE_ASSET = "whisper/jfk.wav"
        const val LOGCAT_EXPORT_CHUNK_CHARS = 2_500

        val FIXTURES = FollowupSemanticFixtures.FIXTURES

    }
}
