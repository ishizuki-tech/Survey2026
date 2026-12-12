/*
 * =====================================================================
 *  IshizukiTech LLC — SLM Integration Framework
 *  ---------------------------------------------------------------------
 *  File: SurveyUploadFinalizerTest.kt
 *  © 2026 IshizukiTech LLC. All rights reserved.
 * =====================================================================
 */
package com.negi.survey.net

import com.negi.survey.utils.DeviceUploadTag
import com.negi.survey.vm.RecordingPrompt
import com.negi.survey.vm.SurveyCompletionStatus
import com.negi.survey.vm.SurveyFinalizationSnapshot
import com.negi.survey.vm.SurveyFinalizationState
import com.negi.survey.vm.SurveyFinalizationStatePolicy
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SurveyUploadFinalizerTest {
    private lateinit var directory: File

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("survey-finalizer-test").toFile()
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun finalizeWhileRecordingIsInFlightCanRetryAfterTheOwnerReleasesIt() = runBlocking {
        val operations = FakeOperations(directory)
        val finalizer = finalizer(operations)
        val snapshot = snapshot()
        val prompt = RecordingPrompt(snapshot.surveyId, "Q1", RecordingPrompt.Kind.ORIGINAL, "Question")
        val recording = RecordingIdentity("active", prompt)
        val stale = recording.copy(id = "stale")
        assertTrue(SurveyRecordingGate.begin(recording))
        try {
            SurveyRecordingGate.end(stale)
            val finish = finalizer.finalize(snapshot, null, tag(), STAMP)
            val exit = finalizer.finalize(snapshot.copy(status = SurveyCompletionStatus.INCOMPLETE), null, tag(), STAMP)
            assertTrue(finish is SurveyFinalizationResult.Failure && !finish.staged)
            assertTrue(exit is SurveyFinalizationResult.Failure && !exit.staged)
            assertEquals(0, operations.stageCalls.get())
        } finally {
            SurveyRecordingGate.end(recording)
        }
        assertTrue(SurveyRecordingGate.beginFinalization(snapshot.surveyId))
        try {
            assertFalse(SurveyRecordingGate.begin(recording))
        } finally {
            SurveyRecordingGate.endFinalization(snapshot.surveyId)
        }
        assertTrue(finalizer.finalize(snapshot, null, tag(), STAMP) is SurveyFinalizationResult.StagedPending)
        assertEquals(1, operations.stageCalls.get())
    }

    @Test
    fun finalize_blankSurveyIdFailsWithoutOperations() = runBlocking {
        val operations = FakeOperations(directory)

        val result = finalizer(operations).finalize(snapshot("  "), config(), tag(), STAMP)

        assertTrue(result is SurveyFinalizationResult.Failure)
        assertTrue(operations.events.isEmpty())
    }

    @Test
    fun finalize_alreadyUploadedSkipsLookupStageReconciliationAndArtifacts() = runBlocking {
        val operations = FakeOperations(directory).apply { uploaded = true }

        val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

        assertEquals(SurveyFinalizationResult.AlreadyUploaded, result)
        assertEquals(0, operations.pendingLookupCalls.get())
        assertEquals(0, operations.stageCalls.get())
        assertEquals(0, operations.reconcileCalls.get())
        assertEquals(0, operations.cleanupCalls.get())
        assertTrue(operations.events.isEmpty())
    }

    @Test
    fun finalize_stagesThenReconcilesAndSchedulesArtifactsForNewEnqueue() = runBlocking {
        val operations = FakeOperations(directory).apply {
            reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.ENQUEUE_NEW, enqueued = true)
        }

        val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

        assertEquals(SurveyFinalizationResult.Queued(File(directory, "survey-uuid.json"), reused = false), result)
        assertEquals(1, operations.stageCalls.get())
        assertEquals(1, operations.reconcileCalls.get())
        assertEquals(File(directory, "survey-uuid.json"), operations.reconciledFile)
        assertEquals("survey-uuid", operations.reconciledSurveyId)
        assertEquals(0, operations.cleanupCalls.get())
        assertEquals(listOf("lookup", "stage", "reconcile", "voice", "log", "trace"), operations.events)
    }

    @Test
    fun finalize_withoutConfigStagesPendingWithoutReconciliationOrArtifacts() = runBlocking {
        val operations = FakeOperations(directory)

        val result = finalizer(operations).finalize(snapshot(), null, tag(), STAMP)

        assertEquals(
            SurveyFinalizationResult.StagedPending(File(directory, "survey-uuid.json"), reused = false),
            result
        )
        assertEquals(1, operations.stageCalls.get())
        assertEquals(0, operations.reconcileCalls.get())
        assertEquals(listOf("lookup", "stage"), operations.events)
    }

    @Test
    fun finalize_withoutConfigAlreadyUploadedSkipsPendingAndUploadOperations() = runBlocking {
        val operations = FakeOperations(directory).apply { uploaded = true }

        val result = finalizer(operations).finalize(snapshot(), null, tag(), STAMP)

        assertEquals(SurveyFinalizationResult.AlreadyUploaded, result)
        assertEquals(0, operations.pendingLookupCalls.get())
        assertEquals(0, operations.stageCalls.get())
        assertEquals(0, operations.reconcileCalls.get())
        assertTrue(operations.events.isEmpty())
    }

    @Test
    fun finalize_withoutConfigReusesPendingFileWithoutReconciliation() = runBlocking {
        val existing = File(directory, "existing.json").apply {
            writeText("{\"survey_id\":\"survey-uuid\"}")
        }
        val operations = FakeOperations(directory).apply { pendingFile = existing }

        val result = finalizer(operations).finalize(snapshot(), null, tag(), STAMP)

        assertEquals(SurveyFinalizationResult.StagedPending(existing, reused = true), result)
        assertEquals(0, operations.stageCalls.get())
        assertEquals(0, operations.reconcileCalls.get())
        assertEquals(listOf("lookup"), operations.events)
    }

    @Test
    fun finalize_withoutConfigStageFailureReturnsFailureWithoutReconciliation() = runBlocking {
        val operations = FakeOperations(directory).apply { stageFailure = IllegalStateException("disk full") }

        val result = finalizer(operations).finalize(snapshot(), null, tag(), STAMP)

        assertEquals(SurveyFinalizationResult.Failure("disk full"), result)
        assertEquals(1, operations.stageCalls.get())
        assertEquals(0, operations.reconcileCalls.get())
        assertEquals(listOf("lookup", "stage"), operations.events)
    }

    @Test
    fun finalize_stageFailureReturnsFailureWithoutReconciliationOrArtifacts() = runBlocking {
        val operations = FakeOperations(directory).apply { stageFailure = IllegalStateException("disk full") }

        val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

        assertTrue(result is SurveyFinalizationResult.Failure)
        assertEquals(0, operations.reconcileCalls.get())
        assertFalse(operations.events.contains("voice"))
        assertFalse(operations.events.contains("log"))
    }

    @Test
    fun finalize_reusesExistingPendingFileWithTrimmedCasePreservedLookup() = runBlocking {
        val existing = File(directory, "a-old.json").apply { writeText("{\"survey_id\":\"Survey-UUID\"}") }
        File(directory, "z-new.json").apply { writeText("{\"survey_id\":\"Survey-UUID\"}") }
        val operations = FakeOperations(directory).apply {
            pendingFile = existing
            reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.KEEP_TRACKED)
        }

        val result = finalizer(operations).finalize(snapshot(" Survey-UUID "), config(), tag(), STAMP)

        assertEquals(SurveyFinalizationResult.Queued(existing, reused = true), result)
        assertEquals(0, operations.stageCalls.get())
        assertEquals(existing, operations.reconciledFile)
        assertEquals("Survey-UUID", operations.pendingLookupSurveyId)
        assertEquals("Survey-UUID", operations.reconciledSurveyId)
        assertEquals("a-old.json", operations.reconciledFile!!.name)
        assertEquals(2, directory.listFiles().orEmpty().count { it.extension == "json" })
    }

    @Test
    fun finalize_safeReconciliationOutcomesQueueAndScheduleArtifacts() = runBlocking {
        val safeOutcomes = listOf(
            reconciliation(SurveyUploadWork.SurveyWorkAction.ENQUEUE_NEW, enqueued = true),
            reconciliation(SurveyUploadWork.SurveyWorkAction.RECOVER_NEW, enqueued = true),
            reconciliation(SurveyUploadWork.SurveyWorkAction.KEEP_TRACKED),
            reconciliation(SurveyUploadWork.SurveyWorkAction.KEEP_LEGACY),
            reconciliation(SurveyUploadWork.SurveyWorkAction.ADOPT_LEGACY),
            reconciliation(SurveyUploadWork.SurveyWorkAction.ENQUEUED_TRACKER_UNCONFIRMED, enqueued = true)
        )

        safeOutcomes.forEach { reconciliation ->
            val operations = FakeOperations(directory).apply { reconciliationResult = reconciliation }
            val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

            assertTrue("${reconciliation.decision.action} should queue", result is SurveyFinalizationResult.Queued)
            assertEquals(1, operations.reconcileCalls.get())
            assertTrue(operations.events.contains("voice"))
            assertTrue(operations.events.contains("log"))
            assertTrue(operations.events.contains("trace"))
        }
    }

    @Test
    fun finalize_uploadedReconciliationOutcomesSkipArtifacts() = runBlocking {
        listOf(
            SurveyUploadWork.SurveyWorkAction.SKIP_UPLOADED,
            SurveyUploadWork.SurveyWorkAction.SKIP_UPLOADED_TRACKER_CLEANUP_FAILED
        ).forEach { action ->
            val operations = FakeOperations(directory).apply {
                reconciliationResult = reconciliation(action)
                cleanupOutcome = SurveyUploadedArtifactCleanup.Outcome.CLEANED
            }

            val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

            assertEquals(SurveyFinalizationResult.AlreadyUploaded, result)
            assertEquals(1, operations.reconcileCalls.get())
            assertEquals(1, operations.cleanupCalls.get())
            assertFalse(operations.cleanedFile!!.exists())
            assertFalse(operations.events.contains("voice"))
            assertFalse(operations.events.contains("log"))
        }
    }

    @Test
    fun finalize_lateUploadedCleansSelectedReusedPendingFileOnlyAfterVerifiedCleanup() = runBlocking {
        val existing = payload("existing.json", "answer-a", "2026-10-30")
        val operations = FakeOperations(directory).apply {
            pendingFile = existing
            reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.SKIP_UPLOADED)
            cleanupOperations = FingerprintCleanupOperations(fingerprint(existing))
        }

        val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

        assertEquals(SurveyFinalizationResult.AlreadyUploaded, result)
        assertEquals(0, operations.stageCalls.get())
        assertEquals(existing, operations.cleanedFile)
        assertFalse(existing.exists())
        assertFalse(operations.events.contains("voice"))
        assertFalse(operations.events.contains("log"))
    }

    @Test
    fun finalize_lateUploadedDifferentPayloadWithSameIdIsRetainedBySharedCleanup() = runBlocking {
        val delivered = payload("delivered.json", "answer-a", "2026-10-30")
        val staged = payload("staged.json", "answer-b", "2026-10-30")
        val operations = FakeOperations(directory).apply {
            pendingFile = staged
            reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.SKIP_UPLOADED)
            cleanupOperations = FingerprintCleanupOperations(fingerprint(delivered))
        }

        val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

        assertEquals(SurveyFinalizationResult.StagedPending(staged, reused = true), result)
        assertEquals(1, operations.cleanupCalls.get())
        assertTrue(staged.exists())
        assertEquals(1, operations.reconcileCalls.get())
        assertFalse(operations.events.contains("voice"))
    }

    @Test
    fun finalize_lateUploadedByteDifferencesAndFingerprintlessLedgerAreRetained() = runBlocking {
        val delivered = payload("delivered.json", "answer", "2026-10-30")
        listOf(
            payload("different-exported-at.json", "answer", "2026-10-31") to fingerprint(delivered),
            payload("historical.json", "answer", "2026-10-30") to null,
            File(directory, "invalid.json").apply { writeText("not json") } to fingerprint(delivered)
        ).forEach { (staged, ledgerFingerprint) ->
            val operations = FakeOperations(directory).apply {
                pendingFile = staged
                reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.SKIP_UPLOADED)
                cleanupOperations = FingerprintCleanupOperations(ledgerFingerprint)
            }

            assertEquals(
                SurveyFinalizationResult.StagedPending(staged, reused = true),
                finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)
            )
            assertTrue(staged.exists())
        }
    }

    @Test
    fun finalize_lateUploadedUnverifiedCleanupRetainsArtifact() = runBlocking {
        val operations = FakeOperations(directory).apply {
            reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.SKIP_UPLOADED)
            cleanupOutcome = SurveyUploadedArtifactCleanup.Outcome.DEFER_UNVERIFIED
        }

        val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

        assertEquals(SurveyFinalizationResult.StagedPending(File(directory, "survey-uuid.json"), reused = true), result)
        assertEquals(1, operations.cleanupCalls.get())
        assertTrue(operations.cleanedFile!!.exists())
        assertFalse(operations.events.contains("voice"))
        assertFalse(operations.events.contains("log"))
    }

    @Test
    fun finalize_lateUploadedRetryableCleanupRetainsArtifact() = runBlocking {
        val operations = FakeOperations(directory).apply {
            reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.SKIP_UPLOADED_TRACKER_CLEANUP_FAILED)
            cleanupOutcome = SurveyUploadedArtifactCleanup.Outcome.RETRY_CLEANUP
        }

        val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

        assertEquals(SurveyFinalizationResult.StagedPending(File(directory, "survey-uuid.json"), reused = true), result)
        assertEquals(1, operations.cleanupCalls.get())
        assertTrue(operations.cleanedFile!!.exists())
        assertFalse(operations.events.contains("voice"))
        assertFalse(operations.events.contains("log"))
    }

    @Test
    fun finalize_lateUploadedActiveWorkDefersWithoutCancellationOrReplacement() = runBlocking {
        val staged = payload("active.json", "answer", "2026-10-30")
        val operations = FakeOperations(directory).apply {
            pendingFile = staged
            reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.SKIP_UPLOADED)
            cleanupOperations = FingerprintCleanupOperations(fingerprint(staged), active = true)
        }

        assertEquals(
            SurveyFinalizationResult.StagedPending(staged, reused = true),
            finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)
        )
        assertTrue(staged.exists())
        assertEquals(1, operations.cleanupCalls.get())
        assertFalse(operations.events.contains("voice"))
    }

    @Test
    fun finalize_unsafeReconciliationOutcomesFailWithoutArtifacts() = runBlocking {
        val unsafeActions = listOf(
            SurveyUploadWork.SurveyWorkAction.DEFER_ENQUEUE_TIMEOUT,
            SurveyUploadWork.SurveyWorkAction.DEFER_UNKNOWN_STATE,
            SurveyUploadWork.SurveyWorkAction.DEFER_ENQUEUED_MISSING,
            SurveyUploadWork.SurveyWorkAction.DEFER_SUCCEEDED_WITHOUT_LEDGER,
            SurveyUploadWork.SurveyWorkAction.INVALID_ARTIFACT,
            SurveyUploadWork.SurveyWorkAction.DEFER_ARTIFACT_FAILURE,
            SurveyUploadWork.SurveyWorkAction.DEFER_TRACKER_FAILURE,
            SurveyUploadWork.SurveyWorkAction.DEFER_TRACKER_WRITE,
            SurveyUploadWork.SurveyWorkAction.DEFER_LEDGER_FAILURE,
            SurveyUploadWork.SurveyWorkAction.DEFER_BUILD_FAILURE,
            SurveyUploadWork.SurveyWorkAction.DEFER_ENQUEUE_FAILURE,
            SurveyUploadWork.SurveyWorkAction.DEFER_LEGACY_HISTORY
        )

        unsafeActions.forEach { action ->
            val operations = FakeOperations(directory).apply { reconciliationResult = reconciliation(action) }
            val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

            assertTrue("$action should fail", result is SurveyFinalizationResult.Failure)
            assertEquals(0, operations.cleanupCalls.get())
            assertFalse(operations.events.contains("voice"))
            assertFalse(operations.events.contains("log"))
        }
    }

    @Test
    fun finalize_unconfirmedNewOrRecoveryWithoutSubmissionFails() = runBlocking {
        listOf(
            SurveyUploadWork.SurveyWorkAction.ENQUEUE_NEW,
            SurveyUploadWork.SurveyWorkAction.RECOVER_NEW,
            SurveyUploadWork.SurveyWorkAction.ENQUEUED_TRACKER_UNCONFIRMED
        ).forEach { action ->
            val operations = FakeOperations(directory).apply { reconciliationResult = reconciliation(action) }
            val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

            assertTrue(result is SurveyFinalizationResult.Failure)
            assertFalse(operations.events.contains("voice"))
            assertFalse(operations.events.contains("log"))
        }
    }

    @Test
    fun incomplete_exitRetainsDataOnFailureAndReusesTheStagedFileOnRetry() = runBlocking {
        val operations = FakeOperations(directory).apply {
            stageFailure = IllegalStateException("disk full")
            reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.DEFER_ENQUEUE_FAILURE)
        }
        val finalizer = finalizer(operations)
        val exit = snapshot().copy(
            status = SurveyCompletionStatus.INCOMPLETE,
            extraMeta = mapOf("session_free_text" to "Draft note")
        )

        val diskError = SurveyFinalizationStatePolicy.complete(finalizer.finalize(exit, config(), tag(), STAMP))
        assertEquals(SurveyFinalizationState.Error("disk full"), diskError)
        assertFalse(SurveyFinalizationStatePolicy.isAccepted(diskError))
        assertTrue(directory.listFiles().orEmpty().isEmpty())
        assertEquals(0, operations.reconcileCalls.get())

        operations.stageFailure = null
        val queueError = SurveyFinalizationStatePolicy.complete(finalizer.finalize(exit, config(), tag(), STAMP))
        assertTrue(queueError is SurveyFinalizationState.Error && queueError.staged)
        assertFalse(SurveyFinalizationStatePolicy.isAccepted(queueError))
        val staged = directory.listFiles().orEmpty().single()
        assertEquals(exit.surveyId, PendingSurveyUploads.surveyIdFromFile(staged))
        val payload = SurveyExportJsonBuilder.build(exit, STAMP)
        assertEquals(payload, staged.readText())

        operations.reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.ENQUEUE_NEW, enqueued = true)
        val result = finalizer.finalize(exit, config(), tag(), "different-stamp")
        assertEquals(SurveyFinalizationResult.Queued(staged, reused = true), result)
        assertTrue(SurveyFinalizationStatePolicy.isAccepted(SurveyFinalizationStatePolicy.complete(result)))
        assertEquals(staged, directory.listFiles().orEmpty().single())
        assertEquals(payload, staged.readText())
        assertEquals(2, operations.stageCalls.get())
        assertEquals(2, operations.reconcileCalls.get())
    }

    @Test
    fun finalize_optionalArtifactFailuresRemainBestEffortAfterSafeReconciliation() = runBlocking {
        val operations = FakeOperations(directory).apply {
            reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.KEEP_TRACKED)
            voiceFailure = IllegalStateException("voice")
            logFailure = IllegalStateException("log")
            traceFailure = IllegalStateException("trace")
        }

        val result = finalizer(operations).finalize(snapshot(), config(), tag(), STAMP)

        assertTrue(result is SurveyFinalizationResult.Queued)
        assertEquals(listOf("lookup", "stage", "reconcile", "voice", "log", "trace"), operations.events)
    }

    @Test
    fun finalize_concurrentFinishStagesOnceThenReusesPendingFile() = runBlocking {
        val operations = FakeOperations(directory).apply {
            reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.KEEP_TRACKED)
            blockStage = true
        }
        val finalizer = finalizer(operations)
        val first = async(Dispatchers.Default) { finalizer.finalize(snapshot(), config(), tag(), STAMP) }
        assertTrue(operations.stageEntered.await(2, TimeUnit.SECONDS))
        val second = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            finalizer.finalize(snapshot(), config(), tag(), STAMP)
        }
        assertEquals(1, operations.pendingLookupCalls.get())
        assertEquals(1, operations.stageCalls.get())
        assertEquals(0, operations.reconcileCalls.get())
        operations.allowStage.countDown()

        assertTrue(first.await() is SurveyFinalizationResult.Queued)
        assertTrue(second.await() is SurveyFinalizationResult.Queued)
        assertEquals(1, operations.stageCalls.get())
        assertEquals(2, operations.reconcileCalls.get())
        assertEquals(1, directory.listFiles().orEmpty().count { it.extension == "json" })
    }

    private fun finalizer(operations: FakeOperations): SurveyUploadFinalizer =
        SurveyUploadFinalizer(operations, testOnly = true)

    @Test fun restart_recovery_preserves_snapshot_and_never_exits_on_save_or_reconciliation_failure() = runBlocking {
        val operations = FakeOperations(directory).apply {
            stageFailure = IllegalStateException("disk full")
            recordings = listOf(SurveyRecording("kept.wav", RecordingIdentity("recording", RecordingPrompt(
                "survey-uuid", "Q1", RecordingPrompt.Kind.ORIGINAL, "Question")),
                TranscriptionOutcome.from(Result.success("recorded answer"))))
        }
        val finalizer = finalizer(operations)
        val recovery = com.negi.survey.vm.SurveyRestartRecovery()
        val survey = snapshot().copy(status = SurveyCompletionStatus.INCOMPLETE,
            followups = mapOf("Q1" to listOf(com.negi.survey.vm.SurveyViewModel.FollowupEntry("Follow-up", "Response", 1L, 2L))),
            audioRefs = listOf(com.negi.survey.vm.SurveyViewModel.AudioRef("survey-uuid", "Q1", "kept.wav", 1L, 44L)),
            extraMeta = mapOf("session_free_text" to "retained note"))
        var exits = 0
        suspend fun attempt() = recovery.saveBeforeRestart(
            save = { finalizer.finalizeForRestart(survey, config(), tag(), STAMP) }, restart = { exits++ })
        assertFalse(attempt())
        assertEquals(0, exits)
        assertEquals(mapOf("Q1" to "Answer"), survey.answers)
        assertEquals("disk full", recovery.state.value.error)
        operations.stageFailure = null
        operations.reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.DEFER_ENQUEUE_FAILURE)
        assertFalse(attempt())
        assertEquals(0, exits)
        operations.reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.KEEP_TRACKED)
        assertTrue(attempt())
        assertEquals(1, exits)
        val json = checkNotNull(operations.reconciledFile).readText()
        assertTrue(json.contains("Answer"))
        assertTrue(json.contains("retained note"))
        assertTrue(json.contains("Follow-up"))
        assertTrue(json.contains("Response"))
        assertTrue(json.contains("kept.wav"))
        assertTrue(json.contains(survey.surveyId))
        assertEquals(2, operations.stageCalls.get()) // failed disk write, then successful durable staging
    }

    @Test fun restart_rejects_an_older_immutable_export_and_keeps_current_answers() = runBlocking {
        val operations = FakeOperations(directory)
        val finalizer = finalizer(operations)
        val original = snapshot().copy(status = SurveyCompletionStatus.INCOMPLETE)
        assertTrue(finalizer.finalize(original, null, tag(), STAMP) is SurveyFinalizationResult.StagedPending)
        val current = original.copy(answers = mapOf("Q1" to "new accepted answer"))
        var exits = 0
        val recovery = com.negi.survey.vm.SurveyRestartRecovery()
        assertFalse(recovery.saveBeforeRestart(
            save = { finalizer.finalizeForRestart(current, config(), tag(), STAMP) }, restart = { exits++ }))
        assertEquals(0, exits)
        assertEquals("new accepted answer", current.answers["Q1"])
        assertEquals(1, operations.stageCalls.get())
        assertFalse(File(directory, original.surveyId + ".json").readText().contains("new accepted answer"))
    }

    @Test fun restart_rejects_uploaded_state_without_a_verifiable_current_export() = runBlocking {
        val operations = FakeOperations(directory).apply { uploaded = true }
        val result = finalizer(operations).finalizeForRestart(snapshot(), config(), tag(), STAMP)
        assertTrue(result is SurveyFinalizationResult.Failure)
    }

    @Test fun restart_cannot_bypass_pending_recording_on_uploaded_survey() = runBlocking {
        val operations = FakeOperations(directory)
        val finalizer = finalizer(operations)
        val snapshot = snapshot()
        assertTrue(finalizer.finalize(snapshot, null, tag(), STAMP) is SurveyFinalizationResult.StagedPending)
        operations.uploaded = true
        val recording = RecordingIdentity("pending", RecordingPrompt(snapshot.surveyId, "Q1", RecordingPrompt.Kind.ORIGINAL, "Question"))
        assertTrue(SurveyRecordingGate.begin(recording))
        try {
            assertTrue(finalizer.finalizeForRestart(snapshot, null, tag(), STAMP) is SurveyFinalizationResult.Failure)
        } finally { SurveyRecordingGate.end(recording) }
    }

    @Test fun restart_snapshot_comparison_preserves_all_respondent_fields() {
        val json = SurveyExportJsonBuilder.build(snapshot(), STAMP)
        assertTrue(sameRestartSnapshot(json, json.replace(STAMP, "new stamp")))
        assertFalse(sameRestartSnapshot(json, json.replace("Answer", "changed answer")))
        assertFalse(sameRestartSnapshot(json, json.replace("Question", "changed question")))
    }

    @Test fun projectedNoteRestartReusesCompletedJsonAndRejectsEditsWithoutRewriting() = runBlocking {
        val operations = FakeOperations(directory)
        val finalizer = finalizer(operations)
        val completed = snapshot().copy(
            questions = mapOf("Q1" to "Question", "Entry" to "Survey note question"),
            answers = mapOf("Q1" to "Answer", "Entry" to "Current note"),
            extraMeta = mapOf("session_free_text" to "Current note")
        )
        val result = finalizer.finalize(completed, null, tag(), STAMP) as SurveyFinalizationResult.StagedPending
        val bytes = result.file.readBytes()
        val incomplete = completed.copy(status = SurveyCompletionStatus.INCOMPLETE)
        assertTrue(finalizer.finalizeForRestart(incomplete, config(), tag(), STAMP) is SurveyFinalizationResult.Queued)
        val changed = incomplete.copy(
            answers = incomplete.answers + ("Entry" to "Edited note"),
            extraMeta = mapOf("session_free_text" to "Edited note")
        )
        assertTrue(finalizer.finalizeForRestart(changed, config(), tag(), STAMP) is SurveyFinalizationResult.Failure)
        assertTrue(bytes.contentEquals(result.file.readBytes()))
        assertEquals(1, operations.stageCalls.get())
    }

    @Test fun metadataOnlyHistoricalArtifactIsReusedForRetryButFailsProjectedRestart() = runBlocking {
        val operations = FakeOperations(directory)
        val finalizer = finalizer(operations)
        val historical = snapshot().copy(extraMeta = mapOf("session_free_text" to "Current note"))
        val result = finalizer.finalize(historical, null, tag(), STAMP) as SurveyFinalizationResult.StagedPending
        val bytes = result.file.readBytes()
        val projected = historical.copy(
            questions = historical.questions + ("Entry" to "Survey note question"),
            answers = historical.answers + ("Entry" to "Current note"),
            status = SurveyCompletionStatus.INCOMPLETE
        )
        assertTrue(finalizer.finalize(projected, null, tag(), STAMP) is SurveyFinalizationResult.StagedPending)
        assertTrue(finalizer.finalizeForRestart(projected, config(), tag(), STAMP) is SurveyFinalizationResult.Failure)
        assertTrue(bytes.contentEquals(result.file.readBytes()))
        assertEquals(1, operations.stageCalls.get())
    }

    private fun snapshot(surveyId: String = "survey-uuid") = SurveyFinalizationSnapshot(
        surveyId = surveyId,
        questions = mapOf("Q1" to "Question"),
        answers = mapOf("Q1" to "Answer"),
        followups = emptyMap(),
        audioRefs = emptyList(),
        aiOutcomesJson = "{}",
        extraMeta = emptyMap()
    )

    private fun config() = GitHubUploader.GitHubConfig("owner", "repo", "token")

    private fun tag() = DeviceUploadTag("Device_CODE")

    private fun payload(name: String, answer: String, exportedAt: String) = File(directory, name).apply {
        writeText("{\"survey_id\":\"survey-uuid\",\"answer\":\"$answer\",\"exported_at\":\"$exportedAt\"}")
    }

    private fun fingerprint(file: File) = SurveyUploadIdempotency.payloadFingerprint(file.readBytes())

    private class FakeOperations(private val directory: File) : SurveyFinalizationOperations {
        var recordings: List<SurveyRecording> = emptyList()
        var uploaded = false
        var pendingFile: File? = null
        var reconciliationResult = reconciliation(SurveyUploadWork.SurveyWorkAction.ENQUEUE_NEW, enqueued = true)
        var stageFailure: Exception? = null
        var cleanupOutcome = SurveyUploadedArtifactCleanup.Outcome.CLEANED
        var cleanupOperations: SurveyUploadedArtifactCleanup.Operations? = null
        var voiceFailure: Exception? = null
        var logFailure: Exception? = null
        var traceFailure: Exception? = null
        var blockStage = false
        val stageEntered = CountDownLatch(1)
        val allowStage = CountDownLatch(1)
        val events = mutableListOf<String>()
        val pendingLookupCalls = AtomicInteger()
        val stageCalls = AtomicInteger()
        val reconcileCalls = AtomicInteger()
        val cleanupCalls = AtomicInteger()
        var pendingLookupSurveyId: String? = null
        var reconciledFile: File? = null
        var reconciledSurveyId: String? = null
        var cleanedFile: File? = null

        override fun isUploaded(surveyId: String): Boolean = uploaded

        override fun reserveCanonicalSurveyRoute(surveyId: String): Boolean = true

        override fun hasCanonicalSurveyRoute(surveyId: String): Boolean = true

        override fun findPendingSurveyFile(surveyId: String): File? {
            events += "lookup"
            pendingLookupCalls.incrementAndGet()
            pendingLookupSurveyId = surveyId
            return pendingFile ?: directory.listFiles().orEmpty()
                .filter { it.extension == "json" && it.readText().contains(surveyId) }
                .sortedBy { it.name }
                .firstOrNull()
        }

        override fun stageSurveyJson(
            snapshot: SurveyFinalizationSnapshot,
            tag: DeviceUploadTag,
            stamp: String
        ): File {
            events += "stage"
            stageCalls.incrementAndGet()
            stageEntered.countDown()
            if (blockStage) check(allowStage.await(2, TimeUnit.SECONDS))
            stageFailure?.let { throw it }
            return File(directory, snapshot.surveyId + ".json").apply {
                check(!exists()) { "duplicate stage" }
                writeText(SurveyExportJsonBuilder.build(snapshot, stamp, recordings))
            }
        }

        override fun matchesRestartSnapshot(file: File, snapshot: SurveyFinalizationSnapshot, tag: DeviceUploadTag, stamp: String): Boolean =
            sameRestartSnapshot(SurveyExportJsonBuilder.build(snapshot, stamp, recordings), file.readText())

        override fun reconcileSurveyJson(
            config: GitHubUploader.GitHubConfig,
            file: File,
            surveyId: String
        ): SurveyUploadWork.SurveyWorkReconcileResult {
            events += "reconcile"
            reconcileCalls.incrementAndGet()
            reconciledFile = file
            reconciledSurveyId = surveyId
            return reconciliationResult
        }

        override fun cleanupUploadedSurveyArtifact(
            surveyId: String,
            file: File
        ): SurveyUploadedArtifactCleanup.Outcome {
            events += "cleanup"
            cleanupCalls.incrementAndGet()
            cleanedFile = file
            cleanupOperations?.let {
                return SurveyUploadedArtifactCleanup.cleanup(surveyId, file, it)
            }
            if (cleanupOutcome == SurveyUploadedArtifactCleanup.Outcome.CLEANED) file.delete()
            return cleanupOutcome
        }

        override suspend fun scheduleVoiceArtifacts(config: GitHubUploader.GitHubConfig) {
            events += "voice"
            voiceFailure?.let { throw it }
        }

        override suspend fun scheduleLogArtifact(
            config: GitHubUploader.GitHubConfig,
            surveyId: String,
            exportedAtStamp: String
        ) {
            events += "log"
            logFailure?.let { throw it }
        }

        override suspend fun scheduleDiagnosticTraceArtifacts(
            config: GitHubUploader.GitHubConfig,
            surveyId: String
        ) {
            events += "trace"
            traceFailure?.let { throw it }
        }
    }

    private class FingerprintCleanupOperations(
        private val ledgerFingerprint: String?,
        private val active: Boolean = false,
        private val deleteSucceeds: Boolean = true,
    ) : SurveyUploadedArtifactCleanup.Operations {
        override fun ledgerPayloadFingerprint(surveyId: String) = ledgerFingerprint
        override fun isOwnedPendingFile(file: File) = true
        override fun hasOtherActiveWork(surveyId: String, file: File) = active
        override fun payloadFingerprint(file: File, surveyId: String): String? {
            val content = file.readText()
            return SurveyUploadIdempotency.validateLocalPayload(surveyId, content)
                ?.let { SurveyUploadIdempotency.payloadFingerprint(file.readBytes()) }
        }
        override fun delete(file: File) = deleteSucceeds && file.delete()
    }

    private companion object {
        const val STAMP = "2026-09-22_11-37-48"

        fun reconciliation(
            action: SurveyUploadWork.SurveyWorkAction,
            enqueued: Boolean = false
        ) = SurveyUploadWork.SurveyWorkReconcileResult(
            normalizedSurveyId = "survey-uuid",
            logicalWorkName = "logical-work",
            legacyWorkName = "legacy-work",
            decision = SurveyUploadWork.SurveyWorkDecision(action, "$action reason"),
            enqueued = enqueued
        )
    }
}
