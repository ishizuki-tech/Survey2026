/*
 * =====================================================================
 *  IshizukiTech LLC — SLM Integration Framework
 *  ---------------------------------------------------------------------
 *  File: SurveyViewModel.kt
 *  Author: Shu Ishizuki (石附 支)
 *  License: MIT License
 *  © 2026 IshizukiTech LLC. All rights reserved.
 * =====================================================================
 *
 *  Summary:
 *  ---------------------------------------------------------------------
 *  Main ViewModel responsible for managing survey navigation and state.
 *
 *  2026-02 Update:
 *   • Add session-level free text note:
 *       - Draft note editable on Home screen (NOT exported directly).
 *       - Run note is snapshotted at run start (exported + shown on Done).
 *   • Run UUID is regenerated in resetToStart(), so draft must NOT be carried
 *     automatically to a different run.
 * =====================================================================
 */

@file:Suppress("MemberVisibilityCanBePrivate", "unused")

package com.negi.survey.vm

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import com.negi.survey.net.SurveyBranchStateStore
import androidx.lifecycle.ViewModel
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.negi.survey.config.NodeDTO
import com.negi.survey.config.RequiredComponent
import com.negi.survey.config.SurveyConfig
import com.negi.survey.slm.PromptPhase
import com.negi.survey.slm.SamplingProfile
import com.negi.survey.diagnostics.SurveyTrace
import com.negi.survey.diagnostics.SurveyTraceRegistry
import com.negi.survey.diagnostics.SurveyDiagnosticAttribution
import com.negi.survey.diagnostics.TraceIdentity
import com.negi.survey.diagnostics.AnswerTraceTransactions
import com.negi.survey.net.RuntimeLogStore
import android.content.Context
import com.negi.survey.utils.newTimeOrderedSurveyId
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

private const val TAG = "SurveyVM"

/* ───────────────────────────── Graph Model ───────────────────────────── */

enum class NodeType {
    START,
    INFO,
    STOP,
    TEXT,
    SINGLE_CHOICE,
    MULTI_CHOICE,
    NUMBER,
    AI,
    REVIEW,
    DONE
}

data class Node(
    val id: String,
    val type: NodeType,
    val title: String = "",
    val question: String = "",
    val options: List<String> = emptyList(),
    val readAloud: Boolean = true,
    val otherTextOption: String? = null,
    val specialOptions: List<String> = emptyList(),
    val numericRoutes: List<NumericRoute> = emptyList(),
    val nextId: String? = null,
    val nextIdByAnswer: Map<String, String> = emptyMap(),
    val interviewerInstruction: String = "",
    val voiceInput: Boolean = false,
    val answerRequired: Boolean = true,
)

data class NumericRoute(
    val lessThanOrEqual: Int,
    val nextId: String,
)

internal fun Node.resolveNextId(answer: String?): String? = when (type) {
    NodeType.SINGLE_CHOICE -> answer?.let { nextIdByAnswer[it] } ?: nextId
    NodeType.NUMBER -> {
        answer?.let { nextIdByAnswer[it] }
            ?: answer?.toIntOrNull()?.let { number ->
                numericRoutes.firstOrNull { number <= it.lessThanOrEqual }?.nextId
            }
            ?: nextId
    }
    else -> nextId
}

internal fun Node.isValidNumberAnswer(answer: String): Boolean =
    answer in specialOptions ||
            (answer.isNotEmpty() && answer.all(Char::isDigit) && answer.toIntOrNull() != null)

private fun Node.hasConditionalAnswerRoutes(): Boolean =
    (type == NodeType.SINGLE_CHOICE && nextIdByAnswer.isNotEmpty()) ||
        (type == NodeType.NUMBER && (numericRoutes.isNotEmpty() || nextIdByAnswer.isNotEmpty()))

internal fun shouldShowOtherDetails(selected: String?, otherTextOption: String?): Boolean =
    otherTextOption != null && selected == otherTextOption

internal fun Node.composeSingleChoiceAnswer(selected: String?, otherText: String?): String? {
    val choice = selected?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (choice != otherTextOption) return choice

    val detail = otherText?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return "$choice: $detail"
}

/** A saved choice and its optional detail, using the existing answer format. */
internal data class SingleChoiceSelection(val selected: String?, val otherText: String = "")

internal fun Node.decomposeSingleChoiceAnswer(answer: String?): SingleChoiceSelection {
    val saved = answer?.trim()?.takeIf { it.isNotEmpty() } ?: return SingleChoiceSelection(null)
    val other = otherTextOption?.takeIf { it in options }
    if (other != null && saved.startsWith("$other:")) {
        return SingleChoiceSelection(other, saved.removePrefix("$other:").trim())
    }
    return SingleChoiceSelection(saved.takeIf { it in options })
}

/* ───────────────────────────── Nav Keys ───────────────────────────── */

@Serializable object FlowHome : NavKey
@Serializable object FlowInfo : NavKey
@Serializable object FlowStop : NavKey
@Serializable object FlowText : NavKey
@Serializable object FlowSingle : NavKey
@Serializable object FlowMulti : NavKey
@Serializable object FlowNumber : NavKey
@Serializable object FlowAI : NavKey
@Serializable object FlowReview : NavKey
@Serializable object FlowDone : NavKey

/* ───────────────────────────── UI Events ───────────────────────────── */

sealed interface UiEvent {
    data class Snack(val message: String) : UiEvent
    data class Dialog(val title: String, val message: String) : UiEvent
}

/* ───────────────────────────── Prompt Mode ───────────────────────────── */

enum class PromptMode {
    ONE_STEP,
    TWO_STEP
}

/* ───────────────────────────── Main ViewModel ───────────────────────────── */

open class SurveyViewModel(
    private var nav: NavBackStack<NavKey>,
    private val config: SurveyConfig,
    private val traceContext: Context? = null,
    private val branchStateStore: SurveyBranchStateStore? = traceContext?.let(::SurveyBranchStateStore),
) : ViewModel() {

    companion object {
        private const val DEBUG_PROMPTS = true
        private const val DEBUG_RENDER = false

        private const val KEY_QUESTION = "QUESTION"
        private const val KEY_ANSWER = "ANSWER"
        private const val KEY_NODE_ID = "NODE_ID"
        private const val KEY_EVAL_JSON = "EVAL_JSON"

        private const val KEY_PREVIEW_LIMIT = 64

        /**
         * Export metadata key for the run-level free text note.
         *
         * IMPORTANT:
         * - Keep the key stable for backward compatibility across exporters.
         * - Despite the name, this value is the RUN note (snapshotted at run start).
         */
        private const val EXPORT_META_SESSION_FREE_TEXT = "session_free_text"

        /** Safety cap for free text to keep exports stable. */
        private const val SESSION_FREE_TEXT_MAX_CHARS: Int = 20_000
    }

    private val graph: Map<String, Node>
    val nodes: Map<String, Node>
        get() = graph

    private val startId: String = config.graph.startId.trim()
    private val nodeStack = ArrayDeque<String>()

    private val _sessionId = MutableStateFlow(0L)
    val sessionId: StateFlow<Long> = _sessionId.asStateFlow()

    private val _prefersTypedAiInput = MutableStateFlow(false)
    internal val prefersTypedAiInput = _prefersTypedAiInput.asStateFlow()

    internal fun setPrefersTypedAiInput(prefersType: Boolean) {
        _prefersTypedAiInput.value = prefersType
    }

    private val _surveyUuid = MutableStateFlow(newTimeOrderedSurveyId())
    val surveyUuid: StateFlow<String> = _surveyUuid.asStateFlow()
    private var trace: SurveyTrace? = traceContext?.let { SurveyTraceRegistry.start(it, _surveyUuid.value) }
    private val answerTraceIds = AnswerTraceTransactions()

    /** Starts one answer transaction; callers reuse its ID through evaluation and UI completion. */
    fun beginAnswerTransaction(questionId: String, inputSource: String): String {
        val id = answerTraceIds.begin(questionId, inputSource)
        trace?.event("ANSWER_TRANSACTION_STARTED", id, questionId, mapOf("inputSource" to inputSource))
        return id
    }

    fun answerTraceId(questionId: String): String? = answerTraceIds.current(questionId)

    fun traceEvent(name: String, answerTraceId: String? = null, questionId: String? = null, fields: Map<String, Any?> = emptyMap()) {
        trace?.event(name, answerTraceId, questionId, fields)
    }

    /**
     * Home draft note (editable on Home only).
     * An incomplete exit can export this before run activation.
     */
    private val _homeDraftFreeText = MutableStateFlow("")
    val homeDraftFreeText: StateFlow<String> = _homeDraftFreeText.asStateFlow()

    /**
     * Run note (snapshotted at run start).
     * This is exported and should remain stable for the current run.
     */
    private val _runNoteFreeText = MutableStateFlow("")
    val runNoteFreeText: StateFlow<String> = _runNoteFreeText.asStateFlow()

    /**
     * Public UI binding.
     *
     * Behavior:
     * - Before run activation: mirrors home draft.
     * - After run activation: mirrors run note (even if user navigates back to Home).
     *
     * This keeps existing UI code compatible while fixing "Back to Home clears note".
     */
    private val _runFreeText = MutableStateFlow("")
    val runFreeText: StateFlow<String> = _runFreeText.asStateFlow()

    /**
     * Run activation flag:
     * - false: user is on Home preparing draft (or just reset).
     * - true : user has started the run (moved past START at least once).
     */
    private val _isRunActive = MutableStateFlow(false)
    val isRunActive: StateFlow<Boolean> = _isRunActive.asStateFlow()

    private fun normalizeRunFreeText(text: String): String {
        return text
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .take(SESSION_FREE_TEXT_MAX_CHARS)
    }

    /**
     * Update the visible free-text note.
     *
     * Rules:
     * - If run is not active yet, update the Home draft.
     * - If run is active, update the Run note (so it persists across back navigation).
     */
    fun setRunFreeText(text: String) {
        val normalized = normalizeRunFreeText(text)
        if (_isRunActive.value) {
            _runNoteFreeText.value = normalized
            _runFreeText.value = normalized
            RuntimeLogStore.d(TAG, "setRunFreeText(run) -> len=${normalized.length}")
        } else {
            _homeDraftFreeText.value = normalized
            _runFreeText.value = normalized
            RuntimeLogStore.d(TAG, "setRunFreeText(draft) -> len=${normalized.length}")
        }
    }

    /**
     * Clear both draft and run note.
     */
    fun resetRunFreeText() {
        _homeDraftFreeText.value = ""
        _runNoteFreeText.value = ""
        _runFreeText.value = ""
        RuntimeLogStore.d(TAG, "resetRunFreeText -> cleared")
    }

    @Deprecated("Use resetRunFreeText()", ReplaceWith("resetRunFreeText()"))
    fun resetSessionFreeText() {
        resetRunFreeText()
    }

    /**
     * Export extra metadata for this run.
     *
     * IMPORTANT:
     * - Export the RUN note only (not the draft).
     */
    fun exportExtraMeta(): Map<String, String> = exportNote(_runNoteFreeText.value)

    private fun exportNote(note: String): Map<String, String> {
        val t = note.trim()
        if (t.isBlank()) return emptyMap()
        return linkedMapOf(EXPORT_META_SESSION_FREE_TEXT to t.take(SESSION_FREE_TEXT_MAX_CHARS))
    }

    /** Projects the authoritative note without changing ordinary answers or activating a run. */
    internal fun projectSurveyAnswers(
        answers: Map<String, String>,
        runNote: String,
        runActive: Boolean,
    ): Map<String, String> {
        if (!runActive) return answers
        val note = runNote.trim()
        // Preserve absent blank answers, but replace any existing START value when cleared.
        if (note.isEmpty() && startId !in answers) return answers
        return answers + (startId to note)
    }

    /** Captures immutable export data without activating or mutating the survey. */
    @Synchronized
    fun createFinalizationSnapshot(
        status: SurveyCompletionStatus = SurveyCompletionStatus.COMPLETED
    ): SurveyFinalizationSnapshot {
        check(!branchCommitPending && !branchCommitFailed) { "Retry saving the conditional answer before export." }
        val surveyId = _surveyUuid.value
        val runAudioRefs = getAudioRefsForRunFlat(surveyId).toList()
        val snapshotQuestions = questions.value
        val snapshotAnswers = projectSurveyAnswers(answers.value, _runNoteFreeText.value, _isRunActive.value)
        val exportQuestionIds = linkedSetOf<String>().apply {
            addAll(snapshotQuestions.keys)
            addAll(snapshotAnswers.keys)
            addAll(runAudioRefs.map { it.questionId })
        }
        return SurveyFinalizationSnapshot(
            surveyId = surveyId,
            questions = exportQuestionIds.associateWith { id ->
                snapshotQuestions[id] ?: graph[id]?.question.orEmpty()
            },
            answers = snapshotAnswers.toMap(),
            followups = followups.value.mapValues { (_, entries) -> entries.toList() },
            audioRefs = runAudioRefs,
            aiOutcomesJson = aiReasonsJson(),
            extraMeta = if (status == SurveyCompletionStatus.INCOMPLETE) {
                exportNote(_runFreeText.value)
            } else {
                exportExtraMeta()
            },
            status = status,
            nodeStateRevisions = nodeStateRevisions.toMap(),
            excludedNodeIds = inactiveBranchNodes.toSet(),
        )
    }

    private fun closeDiagnosticInterval() {
        traceContext?.let { SurveyDiagnosticAttribution.end(it, _surveyUuid.value) }
    }

    override fun onCleared() {
        closeDiagnosticInterval()
        super.onCleared()
    }

    internal fun slmTrace(
        phase: com.negi.survey.slm.PromptPhase,
        questionId: String,
        answerTraceId: String,
    ): ((com.negi.survey.slm.RepositoryTraceEvent) -> Unit)? =
        traceContext?.let {
            com.negi.survey.diagnostics.V2SlmTrace.observer(it, _surveyUuid.value, phase, questionId, answerTraceId)
        }

    private fun regenerateSurveyUuid() {
        _surveyUuid.value = newTimeOrderedSurveyId()
    }

    private val _currentNode = MutableStateFlow(
        Node(id = "Loading", type = NodeType.START)
    )
    val currentNode: StateFlow<Node> = _currentNode.asStateFlow()

    val currentNodeId: String
        get() = _currentNode.value.id

    // Navigation changes this value. Attaching a recreated Activity does not.
    private val _questionPresentation = MutableStateFlow(0L)
    internal val questionPresentation = _questionPresentation.asStateFlow()
    private var lastAutoPlayedTtsNodeId: String? = null
    private var queuedOrdinaryReplay: QuestionSpeechOwner? = null
    private val aiAutoReadTargets = mutableSetOf<QuestionPlaybackTarget>()

    private fun beginQuestionPresentation() {
        aiAutoReadTargets.clear()
        queuedOrdinaryReplay = null
        _questionPresentation.update { it + 1 }
    }

    @Synchronized
    internal fun questionSpeechOwner(): QuestionSpeechOwner {
        val node = currentNode.value
        return QuestionSpeechOwner(questionPresentation.value, sessionId.value, node.id, node.type)
    }

    @Synchronized
    internal fun ownsQuestionSpeech(owner: QuestionSpeechOwner): Boolean =
        owner == questionSpeechOwner() && nav.lastOrNull() == navKeyFor(currentNode.value)

    // Ordinary Replay can still use the speaker's pre-readiness queue.
    @Synchronized
    internal fun noteQueuedOrdinaryReplay(nodeId: String) {
        val owner = questionSpeechOwner()
        if (owner.nodeId == nodeId && ownsQuestionSpeech(owner)) {
            queuedOrdinaryReplay = owner
        }
    }

    @Synchronized
    internal fun claimQuestionAutoRead(
        owner: QuestionSpeechOwner,
        target: QuestionPlaybackTarget
    ): Boolean {
        if (!ownsQuestionSpeech(owner)) return false
        if (owner.nodeType == NodeType.AI) {
            if (!aiAutoReadTargets.add(target)) return false
        } else if (queuedOrdinaryReplay == owner || lastAutoPlayedTtsNodeId == owner.nodeId) {
            return false
        }
        lastAutoPlayedTtsNodeId = owner.nodeId
        return true
    }

    internal fun ownsAiPresentation(presentation: Long, session: Long, nodeId: String): Boolean =
        questionPresentation.value == presentation && sessionId.value == session &&
            currentNode.value.type == NodeType.AI && currentNodeId == nodeId

    private val _canGoBack = MutableStateFlow(false)
    val canGoBack: StateFlow<Boolean> = _canGoBack.asStateFlow()

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    fun emitSnack(message: String) {
        _events.tryEmit(UiEvent.Snack(message))
    }

    fun emitDialog(title: String, message: String) {
        _events.tryEmit(UiEvent.Dialog(title, message))
    }

    /* ───────────────────────────── Questions ───────────────────────────── */

    private val _questions = MutableStateFlow<Map<String, String>>(LinkedHashMap())
    val questions: StateFlow<Map<String, String>> = _questions.asStateFlow()

    @Synchronized
    fun setQuestion(text: String, key: String) {
        if (key.trim() in inactiveBranchNodes) return
        _questions.update { old ->
            old.mutableLinked().apply { put(key.trim(), text) }
        }
    }

    fun getQuestion(key: String): String = questions.value[key.trim()].orEmpty()

    fun resetQuestions() {
        _questions.value = LinkedHashMap()
    }

    /* ───────────────────────────── Answers ───────────────────────────── */

    private val _answers = MutableStateFlow<Map<String, String>>(LinkedHashMap())
    val answers: StateFlow<Map<String, String>> = _answers.asStateFlow()

    /** One recording's admission lease, retained with the survey across Activity recreation. */
    internal class TextTranscriptAdmission(val prompt: RecordingPrompt, val presentation: Long)

    private val _pendingTextTranscript = MutableStateFlow<TextTranscriptAdmission?>(null)
    internal val pendingTextTranscript = _pendingTextTranscript.asStateFlow()

    private val _submittedAiOriginals = MutableStateFlow<Set<String>>(emptySet())
    internal val submittedAiOriginals = _submittedAiOriginals.asStateFlow()

    /** Records acceptance before validation starts, independently of subsequent draft edits. */
    @Synchronized
    internal fun acceptAiOriginalAnswer(nodeId: String, text: String) {
        if (nodeId.trim() in inactiveBranchNodes) return
        setAnswer(text, nodeId)
        _submittedAiOriginals.update { it + nodeId.trim() }
    }

    private val nodeStateRevisions = mutableMapOf<String, Long>()
    private val inactiveBranchNodes = mutableSetOf<String>()
    private var branchCommitPending = false
    private var branchCommitFailed = false
    private var failedBranchChoice: Pair<String, String>? = null

    private val _numberDrafts = MutableStateFlow<Map<String, String>>(emptyMap())
    internal val numberDrafts = _numberDrafts.asStateFlow()

    /** Numeric screening edits become route changes only when Next commits the draft. */
    @Synchronized
    internal fun updateNumberDraft(text: String, key: String) {
        val id = key.trim()
        val node = graph[id] ?: return
        if (node.type != NodeType.NUMBER || navigationLocked() || id in inactiveBranchNodes) return
        if (node.hasConditionalAnswerRoutes()) _numberDrafts.update { it + (id to text) }
        else setAnswer(text, id)
    }

    @Synchronized
    internal fun submitNumberAnswer(key: String): Job? {
        val id = key.trim()
        val node = graph[id] ?: return null
        val text = _numberDrafts.value[id] ?: getAnswer(id)
        if (node.type != NodeType.NUMBER || !node.isValidNumberAnswer(text)) return null
        return submitConditionalAnswer(text, key)
    }

    /** Owns the disk transaction across Activity recreation; writes finish before route publication. */
    @Synchronized
    fun submitSingleChoiceAnswer(text: String, key: String, advance: Boolean = true): Job? =
        submitConditionalAnswer(text, key, advance)

    @Synchronized
    private fun submitConditionalAnswer(text: String, key: String, advance: Boolean = true): Job? {
        val id = key.trim()
        if (branchCommitPending || _pendingTextTranscript.value != null ||
            transcriptionState?.value == true || aiNavigationLocked()) return null
        val node = graph[id] ?: return null
        // A failed rename/fsync may already have committed the attempted choice. Finish that
        // exact transaction before accepting a different choice; never roll its revision back.
        if (branchCommitFailed && failedBranchChoice != (id to text)) {
            emitSnack("Retry Next with the previous choice before changing it.")
            return null
        }
        if (branchStateStore == null || !node.hasConditionalAnswerRoutes()) {
            if (branchCommitFailed) return null
            setAnswer(text, id)
            if (advance) advanceToNext()
            return null
        }
        if (id in inactiveBranchNodes) return null
        val selected = node.resolveNextId(text)
        val retained = reachableNodes(selected, id)
        val excluded = (listOfNotNull(node.nextId) + node.nextIdByAnswer.values + node.numericRoutes.map { it.nextId })
            .flatMap { reachableNodes(it, id) }.toSet() - retained
        val unchangedBranch = if (node.type == NodeType.NUMBER) {
            node.resolveNextId(getAnswer(id)) == selected
        } else getAnswer(id) == text
        val abandoned = if (unchangedBranch) emptySet() else excluded
        val revisions = nodeStateRevisions.toMutableMap().apply {
            if ("Q14b" in graph) putIfAbsent("Q14b", 0L)
            excluded.forEach { putIfAbsent(it, nodeStateRevision(it)) }
            abandoned.forEach { put(it, nodeStateRevision(it) + 1) }
        }
        // An unchanged outer route must not reactivate a nested gate's abandoned branch.
        val inactive = (if (unchangedBranch) inactiveBranchNodes else inactiveBranchNodes - retained) + excluded
        val state = SurveyBranchStateStore.State(surveyUuid.value,
            answers.value.filterKeys { graph[it]?.hasConditionalAnswerRoutes() == true } + (id to text),
            revisions, inactive)
        branchCommitPending = true
        return viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Cancellation cannot strand a committed disk state behind an unacknowledged live route.
            withContext(NonCancellable) {
                try {
                    withContext(Dispatchers.IO) { branchStateStore.commit(state) }
                    synchronized(this@SurveyViewModel) {
                        abandoned.forEach(::invalidateBranchNode)
                        nodeStateRevisions.clear()
                        nodeStateRevisions.putAll(state.revisions)
                        inactiveBranchNodes.clear()
                        inactiveBranchNodes.addAll(state.inactive)
                        _answers.update { old -> old.mutableLinked().apply { put(id, text) } }
                        _numberDrafts.update { it - id }
                        branchCommitPending = false
                        branchCommitFailed = false
                        failedBranchChoice = null
                        if (advance) advanceToNext()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    synchronized(this@SurveyViewModel) {
                        branchCommitPending = false
                        branchCommitFailed = true
                        failedBranchChoice = id to text
                        if (node.type == NodeType.NUMBER) _numberDrafts.update { it + (id to text) }
                        else _single.value = text
                        emitSnack("Could not save the conditional answer. Retry Next.")
                    }
                }
            }
        }
    }

    @Synchronized
    internal fun nodeStateRevision(nodeId: String): Long = nodeStateRevisions[nodeId] ?: 0L

    /** Check ownership and publish one AI turn atomically with branch edits and snapshots. */
    @Synchronized
    internal fun withNodeStateOwner(surveyId: String, nodeId: String, revision: Long, publish: () -> Unit) {
        if (surveyUuid.value == surveyId && nodeStateRevision(nodeId) == revision &&
            nodeId !in inactiveBranchNodes) publish()
    }

    /** Stored route edits invalidate only the abandoned branch, preserving shared successors. */
    @Synchronized
    fun setAnswer(text: String, key: String) {
        val id = key.trim()
        if (_pendingTextTranscript.value?.prompt?.questionId == id) return
        if (id in inactiveBranchNodes) return
        val node = graph[id]
        if (node?.type == NodeType.NUMBER && node.hasConditionalAnswerRoutes() && !node.isValidNumberAnswer(text)) return
        if (branchStateStore != null && node?.hasConditionalAnswerRoutes() == true) {
            submitConditionalAnswer(text, id, advance = false)
            return
        }
        if (node?.hasConditionalAnswerRoutes() == true) {
            val previous = node.resolveNextId(getAnswer(id))
            val selected = node.resolveNextId(text)
            if (previous != selected) {
                if (navigationLocked()) return
                val retained = reachableNodes(selected, id)
                inactiveBranchNodes.removeAll(retained)
                (reachableNodes(previous, id) - retained).forEach(::invalidateBranchNode)
            }
        }
        _answers.update { old -> old.mutableLinked().apply { put(id, text) } }
        _numberDrafts.update { it - id }
    }

    // Follow all configured edges so a shared successor's own conditional branches survive.
    private fun reachableNodes(start: String?, gateId: String): Set<String> {
        val visited = mutableSetOf<String>()
        val pending = ArrayDeque<String>()
        start?.let(pending::addLast)
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (id == gateId || !visited.add(id)) continue
            val node = graph[id] ?: continue
            node.nextId?.let(pending::addLast)
            node.nextIdByAnswer.values.forEach(pending::addLast)
            node.numericRoutes.forEach { pending.addLast(it.nextId) }
        }
        return visited
    }

    private fun invalidateBranchNode(id: String) {
        inactiveBranchNodes.add(id)
        nodeStateRevisions[id] = nodeStateRevision(id) + 1
        clearAnswer(id)
        _numberDrafts.update { it - id }
        _questions.update { it - id }
        _submittedAiOriginals.update { it - id }
        clearFollowups(id)
        answerTraceIds.remove(id)
        // Detach associations only. Immutable WAVs may be owned by V2 delivery or another
        // snapshot; their existing receipt-based cleanup retains ownership of the files.
        clearAudioRefs(id)
    }

    fun commitAnswer(questionId: String, inputSource: String): String? {
        val transaction = answerTraceIds.commit(questionId) ?: return null
        trace?.event("ANSWER_COMMITTED", transaction.id, questionId, mapOf("answer" to getAnswer(questionId), "inputSource" to transaction.inputSource))
        return transaction.id
    }

    /** Marks the one voice-to-submit handoff that must retain its mic-start transaction. */
    @Synchronized
    fun acceptVoiceTranscript(questionId: String, text: String) {
        if (questionId.trim() in inactiveBranchNodes) return
        setAnswer(text, questionId)
        answerTraceIds.markVoiceAccepted(questionId)
    }

    /** Consumed exactly once by the normal submit path. */
    fun consumeAcceptedVoiceTransaction(questionId: String): Boolean =
        answerTraceIds.consumeVoiceAccepted(questionId)

    fun getAnswer(key: String): String = answers.value[key.trim()].orEmpty()

    /** Locks actions before starting capture; each recording receives a distinct admission owner. */
    @Synchronized
    internal fun beginTextTranscript(prompt: RecordingPrompt, presentation: Long): TextTranscriptAdmission? {
        if (navigationLocked() || !ownsTextTranscript(prompt, presentation)) return null
        return TextTranscriptAdmission(prompt, presentation).also { _pendingTextTranscript.value = it }
    }

    private fun ownsTextTranscript(prompt: RecordingPrompt, presentation: Long): Boolean {
        val node = currentNode.value
        return node.type == NodeType.TEXT && node.voiceInput &&
            prompt.surveyId == surveyUuid.value && prompt.questionId == node.id &&
            prompt.kind == RecordingPrompt.Kind.ORIGINAL && prompt.text == node.question &&
            prompt.branchRevision == nodeStateRevision(node.id) &&
            presentation == questionPresentation.value
    }

    /** Publishes the owned answer before unlocking. Null text explicitly discards a failed/cancelled result. */
    @Synchronized
    internal fun finishTextTranscript(
        admission: TextTranscriptAdmission,
        capturedPrompt: RecordingPrompt?,
        text: String?,
    ): Boolean {
        if (_pendingTextTranscript.value !== admission) return false
        return try {
            if (capturedPrompt != admission.prompt || text.isNullOrBlank() ||
                !ownsTextTranscript(admission.prompt, admission.presentation)) false
            else {
                _answers.update { old -> old.mutableLinked().apply { put(admission.prompt.questionId, text) } }
                true
            }
        } finally {
            _pendingTextTranscript.value = null
        }
    }

    @Synchronized
    fun clearAnswer(key: String) {
        if (_pendingTextTranscript.value?.prompt?.questionId == key.trim()) return
        _answers.update { old ->
            old.mutableLinked().apply { remove(key.trim()) }
        }
    }

    fun resetAnswers() {
        _answers.value = LinkedHashMap()
        _numberDrafts.value = emptyMap()
        _submittedAiOriginals.value = emptySet()
    }

    /* ───────────────────────────── Choice Selections ───────────────────────────── */

    private val _single = MutableStateFlow<String?>(null)
    val single: StateFlow<String?> = _single.asStateFlow()

    fun setSingleChoice(opt: String?) {
        _single.value = opt
    }

    private val _multi = MutableStateFlow<Set<String>>(emptySet())
    val multi: StateFlow<Set<String>> = _multi.asStateFlow()

    fun toggleMultiChoice(opt: String) {
        _multi.update { cur ->
            cur.toMutableSet().apply {
                if (!add(opt)) remove(opt)
            }
        }
    }

    fun clearSelections() {
        _single.value = null
        _multi.value = emptySet()
    }

    /* ───────────────────────────── Follow-ups ───────────────────────────── */

    data class FollowupEntry(
        val question: String,
        val answer: String? = null,
        val askedAt: Long = System.currentTimeMillis(),
        val answeredAt: Long? = null
    )

    private val _followups = MutableStateFlow<Map<String, List<FollowupEntry>>>(LinkedHashMap())
    val followups: StateFlow<Map<String, List<FollowupEntry>>> = _followups.asStateFlow()

    val maxFollowups: Int get() = config.aiInteraction.maxFollowups

    private val _aiReasons = MutableStateFlow<Map<String, SurveyAiReason>>(emptyMap())
    val aiReasons: StateFlow<Map<String, SurveyAiReason>> = _aiReasons.asStateFlow()

    @Synchronized
    fun setAiReason(nodeId: String, reason: SurveyAiReason?) {
        if (reason != null && nodeId.trim() in inactiveBranchNodes) return
        _aiReasons.update { old ->
            if (reason == null) old - nodeId.trim() else old + (nodeId.trim() to reason)
        }
    }

    fun aiReasonsJson(): String = kotlinx.serialization.json.JsonObject(
        aiReasons.value.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value.wireValue) }
    ).toString()

    fun remainingFollowups(nodeId: String): Int =
        (maxFollowups - followups.value[nodeId.trim()].orEmpty().size).coerceAtLeast(0)

    fun requiredComponentsFor(nodeId: String): List<String> {
        val k = nodeId.trim()
        return config.graph.nodes
            .firstOrNull { it.id.trim() == k }
            ?.requiredComponents
            .orEmpty()
    }

    fun requiredComponentCatalogFor(nodeId: String): List<RequiredComponent> {
        val k = nodeId.trim()
        return config.graph.nodes
            .firstOrNull { it.id.trim() == k }
            ?.requiredComponentCatalog
            .orEmpty()
    }

    fun resolvedRequiredComponentsFor(nodeId: String, ids: List<String>): List<RequiredComponent> {
        val byId = requiredComponentCatalogFor(nodeId).associateBy { it.id }
        return ids.map { id -> byId[id] ?: return emptyList() }
    }

    private fun answeredHistory(nodeId: String): String =
        followups.value[nodeId.trim()].orEmpty().filter { !it.answer.isNullOrBlank() }
            .mapIndexed { index, entry ->
                "Follow-up ${index + 1}: ${entry.question}\nAnswer ${index + 1}: ${entry.answer}"
            }.joinToString("\n")

    @Synchronized
    fun addFollowupQuestion(
        nodeId: String,
        question: String,
        dedupAdjacent: Boolean = true
    ): Boolean {
        val k = nodeId.trim()
        if (k in inactiveBranchNodes) return false
        val q = question.trim()
        if (q.isBlank()) return false

        var added = false
        _followups.update { old ->
            added = false
            val mutable = old.mutableLinkedLists<FollowupEntry>()
            val list = mutable.getOrPut(k) { mutableListOf() }
            if (list.size < maxFollowups &&
                !(dedupAdjacent && list.any { SurveyAiPolicy.normalize(it.question) == SurveyAiPolicy.normalize(q) })) {
                list.add(FollowupEntry(question = q))
                added = true
            }
            mutable.toImmutableLists()
        }
        return added
    }

    fun answerLastFollowup(nodeId: String, answer: String) {
        val k = nodeId.trim()
        _followups.update { old ->
            val mutable = old.mutableLinkedLists<FollowupEntry>()
            val list = mutable[k] ?: return@update old
            val idx = list.indexOfLast { it.answer == null }
            if (idx < 0) return@update old
            list[idx] = list[idx].copy(
                answer = answer,
                answeredAt = System.currentTimeMillis()
            )
            mutable.toImmutableLists()
        }
    }

    fun answerFollowupAt(nodeId: String, index: Int, answer: String) {
        val k = nodeId.trim()
        _followups.update { old ->
            val mutable = old.mutableLinkedLists<FollowupEntry>()
            val list = mutable[k] ?: return@update old
            if (index !in list.indices) return@update old
            list[index] = list[index].copy(
                answer = answer,
                answeredAt = System.currentTimeMillis()
            )
            mutable.toImmutableLists()
        }
    }

    fun clearFollowups(nodeId: String) {
        val k = nodeId.trim()
        setAiReason(k, null)
        _followups.update { old ->
            val mutable = old.mutableLinkedLists<FollowupEntry>()
            mutable.remove(k)
            mutable.toImmutableLists()
        }
    }

    fun resetFollowups() {
        _aiReasons.value = emptyMap()
        _followups.value = LinkedHashMap()
    }

    /* ───────────────────────────── Recorded Audio Refs ───────────────────────────── */

    data class AudioRef(
        val surveyId: String,
        val questionId: String,
        val fileName: String,
        val createdAt: Long = System.currentTimeMillis(),
        val byteSize: Long? = null,
        val checksum: String? = null
    )

    private val _recordedAudioRefs = MutableStateFlow<Map<String, List<AudioRef>>>(LinkedHashMap())
    val recordedAudioRefs: StateFlow<Map<String, List<AudioRef>>> = _recordedAudioRefs.asStateFlow()

    @Synchronized
    fun addAudioRef(
        questionId: String,
        fileName: String,
        byteSize: Long? = null,
        checksum: String? = null,
        dedupByFileName: Boolean = true,
        expectedSurveyId: String = surveyUuid.value,
        expectedNodeRevision: Long = nodeStateRevision(questionId.trim()),
    ) {
        val qid = questionId.trim()
        val sid = expectedSurveyId
        if (sid != surveyUuid.value || qid in inactiveBranchNodes ||
            expectedNodeRevision != nodeStateRevision(qid)) return

        _recordedAudioRefs.update { old ->
            val mutable = old.mutableLinkedLists<AudioRef>()
            val list = mutable.getOrPut(qid) { mutableListOf() }

            val existsSameRun = list.any { it.fileName == fileName && it.surveyId == sid }
            if (!dedupByFileName || !existsSameRun) {
                list.add(
                    AudioRef(
                        surveyId = sid,
                        questionId = qid,
                        fileName = fileName,
                        byteSize = byteSize,
                        checksum = checksum
                    )
                )
            }

            mutable.toImmutableLists()
        }

        RuntimeLogStore.d(TAG, "addAudioRef -> q=$qid, file=$fileName, sid=$sid")
    }

    @Synchronized
    fun replaceAudioRef(
        questionId: String,
        fileName: String,
        byteSize: Long? = null,
        checksum: String? = null
    ) {
        val qid = questionId.trim()
        if (qid in inactiveBranchNodes) return
        val sid = surveyUuid.value

        _recordedAudioRefs.update { old ->
            val mutable = old.mutableLinkedLists<AudioRef>()
            mutable[qid] = mutableListOf(
                AudioRef(
                    surveyId = sid,
                    questionId = qid,
                    fileName = fileName,
                    byteSize = byteSize,
                    checksum = checksum
                )
            )
            mutable.toImmutableLists()
        }

        RuntimeLogStore.d(TAG, "replaceAudioRef -> q=$qid, file=$fileName, sid=$sid")
    }

    @Synchronized
    fun removeAudioRef(questionId: String, fileName: String) {
        val qid = questionId.trim()
        _recordedAudioRefs.update { old ->
            val mutable = old.mutableLinkedLists<AudioRef>()
            val list = mutable[qid] ?: return@update old

            list.removeAll { it.fileName == fileName }
            if (list.isEmpty()) mutable.remove(qid)

            mutable.toImmutableLists()
        }

        RuntimeLogStore.d(TAG, "removeAudioRef -> q=$qid, file=$fileName")
    }

    @Synchronized
    fun clearAudioRefs(questionId: String) {
        val qid = questionId.trim()
        _recordedAudioRefs.update { old ->
            val mutable = old.mutableLinkedLists<AudioRef>()
            mutable.remove(qid)
            mutable.toImmutableLists()
        }

        RuntimeLogStore.d(TAG, "clearAudioRefs -> q=$qid")
    }

    @Synchronized
    fun resetAudioRefs() {
        _recordedAudioRefs.value = LinkedHashMap()
        RuntimeLogStore.d(TAG, "resetAudioRefs -> cleared")
    }

    fun getAudioRefs(questionId: String): List<AudioRef> =
        recordedAudioRefs.value[questionId.trim()].orEmpty()

    fun getAudioRefsForRun(surveyId: String = surveyUuid.value): Map<String, List<AudioRef>> {
        return recordedAudioRefs.value
            .mapValues { (_, list) -> list.filter { it.surveyId == surveyId } }
            .filterValues { it.isNotEmpty() }
    }

    fun getAudioRefsForRunFlat(surveyId: String = surveyUuid.value): List<AudioRef> {
        return getAudioRefsForRun(surveyId)
            .values
            .flatten()
            .sortedBy { it.createdAt }
    }

    fun hasAudioRef(questionId: String, surveyId: String = surveyUuid.value): Boolean {
        return getAudioRefs(questionId).any { it.surveyId == surveyId }
    }

    /* ───────────────────────────── Prompt Helpers ───────────────────────────── */

    fun hasTwoStepPrompt(nodeId: String): Boolean {
        val k = nodeId.trim()
        if (k.isBlank()) return false

        val eval = config.resolveEvalPrompt(k)
        val follow = config.resolveFollowupPrompt(k)
        val has = !eval.isNullOrBlank() && !follow.isNullOrBlank()

        if (DEBUG_PROMPTS) {
            RuntimeLogStore.d(
                TAG,
                "hasTwoStepPrompt[$k] -> $has (eval=${eval?.length ?: 0}, fu=${follow?.length ?: 0})"
            )
        }
        return has
    }

    fun getPromptMode(nodeId: String): PromptMode =
        if (hasTwoStepPrompt(nodeId)) PromptMode.TWO_STEP else PromptMode.ONE_STEP

    fun getPrompt(nodeId: String, question: String, answer: String): String {
        val k = nodeId.trim()
        require(k.isNotBlank()) { "getPrompt: nodeId is blank" }

        val one = config.resolveOneStepPrompt(k)
        val eval = config.resolveEvalPrompt(k)

        val src = when {
            !one.isNullOrBlank() -> "one_step"
            !eval.isNullOrBlank() -> "eval_fallback"
            else -> "none"
        }

        val template = when (src) {
            "one_step" -> one!!
            "eval_fallback" -> eval!!
            else -> throw IllegalArgumentException(buildMissingPromptError(k, phase = "ONE_STEP"))
        }

        val rendered = renderTemplate(
            template = template,
            vars = linkedMapOf(
                KEY_QUESTION to question.trim(),
                KEY_ANSWER to answer.trim(),
                KEY_NODE_ID to k
            )
        )

        if (DEBUG_PROMPTS) {
            RuntimeLogStore.d(TAG, "getPrompt[$k] -> len=${rendered.length} (src=$src)")
        }

        return rendered
    }

    /**
     * Render the existing one-step prompt with the original main answer, then append
     * answered follow-up pairs so the model evaluates the accumulated information.
     */
    fun getAccumulatedPrompt(nodeId: String, question: String, mainAnswer: String): String {
        val base = getPrompt(nodeId, question, mainAnswer)
        val answered = followups.value[nodeId.trim()].orEmpty().filter { !it.answer.isNullOrBlank() }
        if (answered.isEmpty()) return base

        return buildString {
            append(base)
            append("\n\nAdditional clarification (evaluate together with the original Answer):")
            answered.forEachIndexed { index, entry ->
                append("\nFollow-up ")
                append(index + 1)
                append(": ")
                append(entry.question.trim())
                append("\nAnswer ")
                append(index + 1)
                append(": ")
                append(entry.answer!!.trim())
            }
        }
    }

    fun getEvalPrompt(nodeId: String, question: String, answer: String): String {
        val k = nodeId.trim()
        require(k.isNotBlank()) { "getEvalPrompt: nodeId is blank" }

        val template = config.resolveEvalPrompt(k)
            ?: throw IllegalArgumentException(buildMissingPromptError(k, phase = "EVAL"))

        val rendered = renderTemplate(
            template = template,
            vars = linkedMapOf(
                KEY_QUESTION to question.trim(),
                KEY_ANSWER to answer.trim(),
                "HISTORY" to answeredHistory(k),
                KEY_NODE_ID to k
            )
        )

        val catalog = requiredComponentCatalogFor(k)
        val requiredComponents = requiredComponentsFor(k)

        val output = if (catalog.isNotEmpty()) {
            buildString {
                append(rendered)
                append("\nRequired component catalog:")
                catalog.forEach { component ->
                    append("\n- ")
                    append(component.id)
                    append(": ")
                    append(component.text)
                }
            }
        } else if (requiredComponents.isEmpty()) {
            rendered
        } else {
            buildString {
                append(rendered)
                append("\nRequired components:")
                requiredComponents.forEachIndexed { index, component ->
                    append("\n")
                    append(index + 1)
                    append(". ")
                    append(component)
                }
            }
        }

        if (DEBUG_PROMPTS) {
            RuntimeLogStore.d(TAG, "getEvalPrompt[$k] -> len=${output.length}")
        }

        return output
    }

    /** Resolves an optional immutable sampler override for an inline two-step prompt. */
    fun samplingProfileFor(nodeId: String, phase: PromptPhase): SamplingProfile? {
        val sampling = config.resolvePhaseSampling(nodeId) ?: return null
        val temperature = when (phase) {
            PromptPhase.EVAL -> sampling.evalTemperature
            PromptPhase.FOLLOWUP -> sampling.followupTemperature
            PromptPhase.ONE_STEP -> null
        } ?: return null
        return SamplingProfile(temperature = temperature.toFloat())
    }

    fun getFollowupPrompt(
        nodeId: String,
        question: String,
        answer: String,
        evalJsonRaw: String,
        resolvedComponents: List<RequiredComponent> = emptyList(),
    ): String {
        val k = nodeId.trim()
        require(k.isNotBlank()) { "getFollowupPrompt: nodeId is blank" }

        val template = config.resolveFollowupPrompt(k)
            ?: throw IllegalArgumentException(buildMissingPromptError(k, phase = "FOLLOWUP"))

        val rendered = renderTemplate(
            template = template,
            vars = linkedMapOf(
                KEY_QUESTION to question.trim(),
                KEY_ANSWER to answer.trim(),
                "HISTORY" to answeredHistory(k),
                KEY_NODE_ID to k,
                KEY_EVAL_JSON to evalJsonRaw.trim()
            )
        )

        val output = if (resolvedComponents.isEmpty()) rendered else buildString {
            append(rendered)
            if (resolvedComponents.size == 1) {
                val component = resolvedComponents.single()
                append("\nResolved missing component:\nID: ${component.id}\nDescription: ${component.text}")
            } else {
                append("\nResolved missing components:")
                resolvedComponents.forEach { component ->
                    append("\n- ID: ${component.id}\n  Description: ${component.text}")
                }
            }
        }

        if (DEBUG_PROMPTS) {
            RuntimeLogStore.d(TAG, "getFollowupPrompt[$k] -> len=${output.length} evalLen=${evalJsonRaw.length}")
        }

        return output
    }

    private fun renderTemplate(template: String, vars: LinkedHashMap<String, String>): String {
        var out = template
        for ((key, value) in vars) {
            val k = Regex.escape(key)
            val pattern = Regex("\\{\\{\\s*$k\\s*\\}\\}")
            out = out.replace(pattern, value)
        }

        if (DEBUG_RENDER) {
            RuntimeLogStore.d(TAG, "renderTemplate -> inLen=${template.length} outLen=${out.length} keys=${vars.keys}")
        }

        if (DEBUG_PROMPTS) {
            val leftover = Regex("\\{\\{\\s*[A-Z0-9_]+\\s*\\}\\}").find(out)?.value
            if (leftover != null) {
                RuntimeLogStore.w(TAG, "renderTemplate -> unresolved placeholder detected: '$leftover' (outLen=${out.length})")
            }
        }

        return out
    }

    private fun buildMissingPromptError(nodeId: String, phase: String): String {
        val legacyIds = config.prompts.map { it.nodeId.trim() }.filter { it.isNotBlank() }.distinct().sorted()
        val evalIds = config.promptsEval.map { it.nodeId.trim() }.filter { it.isNotBlank() }.distinct().sorted()
        val followIds = config.promptsFollowup.map { it.nodeId.trim() }.filter { it.isNotBlank() }.distinct().sorted()

        val one = config.resolveOneStepPrompt(nodeId)
        val eval = config.resolveEvalPrompt(nodeId)
        val follow = config.resolveFollowupPrompt(nodeId)

        val previewLegacy = legacyIds.take(24).joinToString(",")
        val previewEval = evalIds.take(24).joinToString(",")
        val previewFollow = followIds.take(24).joinToString(",")

        return buildString {
            append("No prompt defined for nodeId=$nodeId (phase=$phase). ")
            append("resolved(one=${one?.length ?: 0}, eval=${eval?.length ?: 0}, follow=${follow?.length ?: 0}). ")
            append("counts(legacy=${legacyIds.size}, eval=${evalIds.size}, follow=${followIds.size}). ")
            append("knownIds(legacy=[$previewLegacy], eval=[$previewEval], follow=[$previewFollow]). ")
            append("Hint: if your YAML uses prompts_eval/prompts_followup, legacy prompts[] may be empty; ")
            append("this VM now reads resolvers, so validate config pair completeness for the node.")
        }
    }

    /* ───────────────────────────── Navigation ───────────────────────────── */

    private fun navKeyFor(node: Node): NavKey =
        when (node.type) {
            NodeType.START -> FlowHome
            NodeType.INFO -> FlowInfo
            NodeType.STOP -> FlowStop
            NodeType.TEXT -> FlowText
            NodeType.SINGLE_CHOICE -> FlowSingle
            NodeType.MULTI_CHOICE -> FlowMulti
            NodeType.NUMBER -> FlowNumber
            NodeType.AI -> FlowAI
            NodeType.REVIEW -> FlowReview
            NodeType.DONE -> FlowDone
        }

    /**
     * Activate the run if we are leaving Home for the first time after a reset.
     *
     * Behavior:
     * - Snapshot Home draft -> Run note.
     * - Clear Home draft to prevent carryover to future runs.
     * - Make runFreeText mirror the run note (so back-to-Home keeps the note visible).
     */
    @Synchronized
    private fun activateRunIfNeeded(reason: String) {
        val cur = _currentNode.value
        if (_isRunActive.value) return
        if (cur.type != NodeType.START) return
        if (nodeStack.size != 1) return

        val snap = normalizeRunFreeText(_homeDraftFreeText.value)
        _runNoteFreeText.value = snap
        _homeDraftFreeText.value = ""
        _runFreeText.value = snap
        _isRunActive.value = true
        traceContext?.let {
            SurveyDiagnosticAttribution.begin(it, _surveyUuid.value)
            RuntimeLogStore.rotate("survey_started")
        }

        RuntimeLogStore.d(
            TAG,
            "activateRunIfNeeded($reason) -> runNoteLen=${snap.length}, draftCleared=true, uuid=${_surveyUuid.value}"
        )
    }

    @Synchronized
    private fun push(node: Node) {
        _currentNode.value = node
        nodeStack.addLast(node.id)

        clearSelections()
        if (node.type == NodeType.SINGLE_CHOICE) _single.value = node.decomposeSingleChoiceAnswer(getAnswer(node.id)).selected

        nav.add(navKeyFor(node))
        beginQuestionPresentation()
        updateCanGoBack()

        RuntimeLogStore.d(TAG, "push -> ${node.id}, navSize=${nav.size}, stackSize=${nodeStack.size}")
        trace?.event("QUESTION_SHOWN", questionId = node.id, fields = mapOf(
            "nodeType" to node.type.name,
            "prompt" to node.question,
            "parentNodeId" to nodeStack.dropLast(1).lastOrNull()
        ))
    }

    private fun ensureQuestion(id: String) {
        val k = id.trim()
        if (getQuestion(k).isEmpty()) {
            val questionText = nodeOf(k).question
            if (questionText.isNotEmpty()) setQuestion(questionText, k)
        }
    }

    /**
     * Navigation3 restores a new back-stack object after an Activity recreation.
     * Keep this logical session ViewModel pointed at that restored object rather
     * than the disposed composition's stack.
     */
    @Synchronized
    fun attachNavigation(restoredNav: NavBackStack<NavKey>) {
        if (nav === restoredNav) return
        nav = restoredNav
        RuntimeLogStore.d(TAG, "attachNavigation -> navSize=${nav.size}")
    }

    private var transcriptionState: StateFlow<Boolean>? = null
    private var aiNavigationLocked: () -> Boolean = { false }

    /** Keep programmatic navigation on the same live state as the survey host. */
    @Synchronized
    internal fun bindNavigationToProcessing(
        transcription: StateFlow<Boolean>,
        aiLocked: () -> Boolean = { false },
    ) {
        transcriptionState = transcription
        aiNavigationLocked = aiLocked
    }

    @Synchronized
    internal fun navigationLocked(): Boolean = branchCommitPending || branchCommitFailed ||
        _pendingTextTranscript.value != null || transcriptionState?.value == true || aiNavigationLocked()

    @Synchronized
    fun goto(nodeId: String) {
        if (navigationLocked()) return
        val k = nodeId.trim()
        activateRunIfNeeded(reason = "goto:$k")
        val node = nodeOf(k)
        ensureQuestion(node.id)
        push(node)
    }

    @Synchronized
    fun replaceTo(nodeId: String) {
        if (navigationLocked()) return
        val k = nodeId.trim()
        activateRunIfNeeded(reason = "replaceTo:$k")
        val node = nodeOf(k)
        ensureQuestion(node.id)

        if (nodeStack.isNotEmpty()) {
            nodeStack.removeLast()
            nav.removeLastOrNull()
        }

        push(node)
        RuntimeLogStore.d(TAG, "replaceTo -> ${node.id}")
    }

    @Synchronized
    private fun resetNavToStart(start: Node) {
        val startKey = navKeyFor(start)
        while (nav.size > 0) nav.removeLastOrNull()
        nav.add(startKey)
        RuntimeLogStore.d(TAG, "resetNavToStart -> key=$startKey, navSize=${nav.size}")
    }

    /**
     * Start a brand-new run context (new UUID), returning to START node.
     *
     * preserveSessionFreeText:
     * - true  -> keep the currently visible Home note as a draft for the next run start.
     * - false -> clear both draft and run note.
     *
     * Note:
     * - Run note will be snapshotted when leaving START for the first time (activateRunIfNeeded()).
     * - This prevents draft carryover across different run UUIDs unless explicitly requested.
     */
    @Synchronized
    fun resetToStart(preserveSessionFreeText: Boolean = false) {
        if (navigationLocked()) return
        val keptDraft = if (preserveSessionFreeText) {
            normalizeRunFreeText(_runFreeText.value)
        } else {
            ""
        }

        closeDiagnosticInterval()
        regenerateSurveyUuid()
        answerTraceIds.clear()
        nodeStateRevisions.clear()
        inactiveBranchNodes.clear()
        trace = traceContext?.let { SurveyTraceRegistry.start(it, _surveyUuid.value) }

        resetQuestions()
        resetAnswers()
        resetFollowups()
        resetAudioRefs()
        clearSelections()
        _prefersTypedAiInput.value = false

        // A new run may visit the same node IDs, so allow their TTS to auto-play again.
        lastAutoPlayedTtsNodeId = null

        // Reset run lifecycle.
        _isRunActive.value = false
        _runNoteFreeText.value = ""

        // Draft for the next run start.
        _homeDraftFreeText.value = keptDraft
        _runFreeText.value = keptDraft

        nodeStack.clear()
        val start = nodeOf(startId)
        ensureQuestion(start.id)

        _currentNode.value = start
        nodeStack.addLast(start.id)

        resetNavToStart(start)

        updateCanGoBack()
        _sessionId.update { it + 1 }
        beginQuestionPresentation()

        RuntimeLogStore.d(
            TAG,
            "resetToStart -> ${start.id}, session=${_sessionId.value}, uuid=${_surveyUuid.value}, preserveDraft=$preserveSessionFreeText, draftLen=${keptDraft.length}"
        )
    }

    @Synchronized
    fun backToPrevious() {
        if (navigationLocked()) return
        if (nodeStack.size <= 1) {
            RuntimeLogStore.d(TAG, "backToPrevious: at root (no-op)")
            return
        }

        nav.removeLastOrNull()
        nodeStack.removeLast()

        val prevId = nodeStack.last()
        _currentNode.value = nodeOf(prevId)
        beginQuestionPresentation()
        updateCanGoBack()

        clearSelections()
        if (_currentNode.value.type == NodeType.SINGLE_CHOICE) {
            _single.value = _currentNode.value.decomposeSingleChoiceAnswer(getAnswer(prevId)).selected
        }

        RuntimeLogStore.d(
            TAG,
            "backToPrevious -> $prevId (runActive=${_isRunActive.value}, uiLen=${_runFreeText.value.length}, runLen=${_runNoteFreeText.value.length}, draftLen=${_homeDraftFreeText.value.length})"
        )
    }

    @Synchronized
    fun advanceToNext() {
        if (navigationLocked()) return
        val cur = _currentNode.value
        val nextId = cur.resolveNextId(getAnswer(cur.id)).orEmpty().trim()
        if (nextId.isBlank()) {
            RuntimeLogStore.d(TAG, "advanceToNext: no nextId from ${cur.id}")
            return
        }

        // Run activation happens exactly when leaving START for the first time.
        activateRunIfNeeded(reason = "advanceToNext:$nextId")

        if (!graph.containsKey(nextId)) {
            throw IllegalStateException(
                "nextId '$nextId' from node '${cur.id}' does not exist in graph. " +
                        "graphSize=${graph.size}, preview=${graph.keys.sorted().take(KEY_PREVIEW_LIMIT)}"
            )
        }

        ensureQuestion(nextId)
        push(nodeOf(nextId))
    }

    private fun nodeOf(id: String): Node {
        val k = id.trim()
        return graph[k] ?: error(buildNodeNotFoundError(k))
    }

    private fun buildNodeNotFoundError(id: String): String {
        val preview = graph.keys.sorted().take(KEY_PREVIEW_LIMIT)
        return buildString {
            append("Node not found: id='$id'. ")
            append("graphSize=${graph.size}. ")
            append("definedPreview=$preview")
            if (graph.size > preview.size) append(" ...(truncated)")
        }
    }

    private fun updateCanGoBack() {
        _canGoBack.value = nodeStack.size > 1
    }

    /* ───────────────────────────── Map Helpers ───────────────────────────── */

    private fun Map<String, String>.mutableLinked(): LinkedHashMap<String, String> =
        LinkedHashMap(this)

    private fun <T> Map<String, List<T>>.mutableLinkedLists(): LinkedHashMap<String, MutableList<T>> {
        val result = LinkedHashMap<String, MutableList<T>>()
        for ((key, value) in this) result[key] = value.toMutableList()
        return result
    }

    private fun <T> LinkedHashMap<String, MutableList<T>>.toImmutableLists(): Map<String, List<T>> =
        this.mapValues { (_, list) -> list.toList() }

    /* ───────────────────────────── DTO Mapping ───────────────────────────── */

    private fun NodeDTO.toVmNode(): Node {
        val rawType = this.type.trim()
        val t = when (rawType.uppercase()) {
            "START" -> NodeType.START
            "INFO", "INFORMATION" -> NodeType.INFO
            "STOP" -> NodeType.STOP
            "TEXT" -> NodeType.TEXT
            "SINGLE_CHOICE", "SINGLECHOICE", "RADIO" -> NodeType.SINGLE_CHOICE
            "MULTI_CHOICE", "MULTICHOICE", "CHECKBOX" -> NodeType.MULTI_CHOICE
            "NUMBER", "NUMERIC", "INTEGER" -> NodeType.NUMBER
            "AI", "LLM", "SLM" -> NodeType.AI
            "REVIEW" -> NodeType.REVIEW
            "DONE", "FINISH", "FINAL" -> NodeType.DONE
            else -> {
                RuntimeLogStore.w(TAG, "Unknown node type '$rawType' for id='${this.id}'. Defaulting to TEXT.")
                NodeType.TEXT
            }
        }

        return Node(
            id = this.id.trim(),
            type = t,
            title = this.title,
            question = this.question,
            options = this.options,
            readAloud = this.readAloud,
            interviewerInstruction = this.interviewerInstruction,
            voiceInput = this.voiceInput,
            answerRequired = this.answerRequired,
            otherTextOption = this.otherTextOption?.trim()?.takeIf { it.isNotEmpty() },
            specialOptions = this.specialOptions.map { it.trim() }.filter { it.isNotEmpty() },
            numericRoutes = this.numericRoutes.mapNotNull { route ->
                val threshold = route.lessThanOrEqual ?: return@mapNotNull null
                val destination = route.nextId?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                NumericRoute(threshold, destination)
            },
            nextId = this.nextId?.trim(),
            nextIdByAnswer = this.nextIdByAnswer.mapValues { (_, destination) -> destination.trim() }
        )
    }

    /* ───────────────────────────── Debug ───────────────────────────── */

    private fun debugDumpPromptSummary() {
        val legacyIds = config.prompts.map { it.nodeId.trim() }.filter { it.isNotBlank() }.distinct().sorted()
        val evalIds = config.promptsEval.map { it.nodeId.trim() }.filter { it.isNotBlank() }.distinct().sorted()
        val followIds = config.promptsFollowup.map { it.nodeId.trim() }.filter { it.isNotBlank() }.distinct().sorted()

        RuntimeLogStore.d(TAG, "promptSources -> legacy=${legacyIds.size}, eval=${evalIds.size}, follow=${followIds.size}")
        RuntimeLogStore.d(TAG, "promptSources.preview -> legacy=${legacyIds.take(24)}, eval=${evalIds.take(24)}, follow=${followIds.take(24)}")

        val aiNodeIds = graph.values.asSequence()
            .filter { it.type == NodeType.AI }
            .map { it.id.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
            .toList()

        if (aiNodeIds.isNotEmpty()) {
            val missing = aiNodeIds.filter { id ->
                val hasOne = !config.resolveOneStepPrompt(id).isNullOrBlank()
                val hasTwo = hasTwoStepPrompt(id)
                !(hasOne || hasTwo)
            }

            if (missing.isNotEmpty()) {
                RuntimeLogStore.e(TAG, "AI prompt coverage missing for nodeIds=${missing.take(64)} (count=${missing.size})")
            } else {
                RuntimeLogStore.d(TAG, "AI prompt coverage OK (aiCount=${aiNodeIds.size})")
            }
        }
    }

    private fun validateGraphOrThrow(dtos: List<NodeDTO>) {
        require(startId.isNotBlank()) { "graph.startId is blank" }

        val ids = dtos.map { it.id.trim() }
        val blank = ids.filter { it.isBlank() }.distinct()
        require(blank.isEmpty()) { "Graph contains blank node IDs after trim." }

        val dup = ids.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        require(dup.isEmpty()) { "Duplicate node IDs after trim: ${dup.sorted()}" }

        val idSet = ids.toSet()
        require(idSet.contains(startId)) {
            "startId '$startId' does not exist in graph. graphSize=${idSet.size}, preview=${idSet.sorted().take(KEY_PREVIEW_LIMIT)}"
        }

        val missingNext = dtos.asSequence()
            .flatMap { dto ->
                (listOfNotNull(dto.nextId) + dto.nextIdByAnswer.values).asSequence()
            }
            .map(String::trim)
            .filter { it.isNotBlank() }
            .filter { !idSet.contains(it) }
            .distinct()
            .sorted()
            .toList()

        require(missingNext.isEmpty()) {
            "Graph contains nextId references that do not exist: $missingNext"
        }
    }

    /* ───────────────────────────── Initialization ───────────────────────────── */

    init {
        val dtos = config.graph.nodes
        validateGraphOrThrow(dtos)

        graph = dtos
            .associateBy { it.id.trim() }
            .mapValues { (_, dto) -> dto.toVmNode() }

        val start = nodeOf(startId)
        ensureQuestion(start.id)

        _currentNode.value = start
        nodeStack.clear()
        nodeStack.addLast(start.id)

        val startKey = navKeyFor(start)
        val needsReset = (nav.size != 1) || (nav.getOrNull(0) != startKey)
        if (needsReset) {
            resetNavToStart(start)
        }

        updateCanGoBack()

        // Initialize note state.
        _isRunActive.value = false
        _homeDraftFreeText.value = ""
        _runNoteFreeText.value = ""
        _runFreeText.value = ""

        RuntimeLogStore.d(
            TAG,
            "init -> ${start.id}, session=${_sessionId.value}, uuid=${_surveyUuid.value}, navSize=${nav.size}, graphSize=${graph.size}"
        )

        if (DEBUG_PROMPTS) {
            val issues = try {
                config.validate()
            } catch (t: Throwable) {
                listOf("validate() crashed: ${t.message}")
            }
            RuntimeLogStore.d(TAG, "config.validate -> issues=${issues.size}")
            if (issues.isNotEmpty()) {
                issues.take(64).forEach { RuntimeLogStore.w(TAG, "  - $it") }
            }

            debugDumpPromptSummary()
        }
    }
}
