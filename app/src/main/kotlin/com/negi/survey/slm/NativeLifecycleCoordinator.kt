package com.negi.survey.slm

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One application lifecycle authority shared by the SDK wrapper, repository and recovery UI. */
internal val processNativeLifecycle = NativeLifecycleCoordinator()

internal const val NATIVE_RUNTIME_POISON_MESSAGE =
    "LiteRT-LM native runtime teardown could not be confirmed; process restart is required."

/** Stable failure published when native resource destruction cannot be confirmed. */
internal class NativeRuntimePoisonedException(
    cause: Throwable? = null,
) : IllegalStateException(NATIVE_RUNTIME_POISON_MESSAGE, cause)

/**
 * Pure lifecycle authorization state for the process-wide LiteRT-LM runtime.
 *
 * Phase 2 must use the lock order session mutex -> external state mutex -> this
 * coordinator's transition lock. The coordinator never acquires or waits for an
 * external mutex, and native operations must run without any of those locks held.
 */
internal class NativeLifecycleCoordinator {

    internal enum class Status {
        HEALTHY,
        TEARDOWN_IN_PROGRESS,
        POISONED,
    }

    internal enum class TeardownMode {
        CONVERSATION_REPLACEMENT,
        FULL_TEARDOWN,
        FAILED_ENGINE_REPLACEMENT,
    }

    internal enum class EngineLeaseRejection {
        ANOTHER_CREATION_IN_PROGRESS,
        NATIVE_OPERATION_IN_PROGRESS,
        TEARDOWN_IN_PROGRESS,
        POISONED,
    }

    /**
     * Opaque identities captured by a teardown operation.
     *
     * The coordinator compares close identities by reference, never by equals().
     */
    internal class TeardownMetadata(
        internal val runtimeIdentity: Any,
        closeIdentities: List<Any>,
        internal val replacementIdentity: Any? = null,
    ) {
        internal val closeIdentities: List<Any> = closeIdentities.toList()

        init {
            require(this.closeIdentities.isNotEmpty()) {
                "A teardown flight requires at least one close identity."
            }
            require(
                this.closeIdentities.indices.none { left ->
                    this.closeIdentities.indices.any { right ->
                        left < right &&
                            this.closeIdentities[left] === this.closeIdentities[right]
                    }
                }
            ) {
                "A teardown flight cannot contain the same close identity twice."
            }
        }
    }

    /** Opaque exclusive authorization for one Engine creation attempt. */
    internal class EngineCreationLease internal constructor(
        internal val initializationIdentity: Any,
    )

    /** Opaque shared identity for one teardown lifecycle operation. */
    internal class TeardownFlight internal constructor(
        internal val initialMode: TeardownMode,
        internal val metadata: TeardownMetadata,
        completion: Deferred<TeardownOutcome>,
    ) {
        internal val completion: Deferred<TeardownOutcome> = completion
    }

    /** Opaque one-shot authorization to publish a flight-owned replacement. */
    internal class ReplacementAuthorization internal constructor(
        internal val flight: TeardownFlight,
    )

    internal sealed interface EngineLeaseResult {
        data class Acquired(
            val lease: EngineCreationLease,
        ) : EngineLeaseResult

        data class Existing(
            val lease: EngineCreationLease,
        ) : EngineLeaseResult

        data class Rejected(
            val reason: EngineLeaseRejection,
            val poisonError: NativeRuntimePoisonedException? = null,
        ) : EngineLeaseResult
    }

    internal sealed interface TeardownStartResult {
        data class Started(
            val flight: TeardownFlight,
        ) : TeardownStartResult

        /**
         * The same process-wide runtime identity already owns a lifecycle flight.
         *
         * This does not prove that the existing flight covers a new caller's requested
         * teardown mode or resources. Such callers must join and then re-evaluate.
         */
        data class ExistingSameRuntime(
            val flight: TeardownFlight,
        ) : TeardownStartResult

        data object BusyOtherRuntime : TeardownStartResult

        data object EngineCreationInProgress : TeardownStartResult

        data class Poisoned(
            val error: NativeRuntimePoisonedException,
        ) : TeardownStartResult

        data object InvalidOwner : TeardownStartResult
    }

    internal sealed interface TeardownOutcome {
        data object ReplacementPublished : TeardownOutcome

        data object FullTeardownCompleted : TeardownOutcome

        data object TeardownCompletedWithoutReplacement : TeardownOutcome

        data class Poisoned(
            val error: NativeRuntimePoisonedException,
        ) : TeardownOutcome
    }

    /**
     * One-shot waiter notification produced by a completed lifecycle transition.
     *
     * The lifecycle owner must invoke [notifyWaiters] only after releasing its
     * external state mutex and session mutex. Notification never changes coordinator
     * state.
     */
    internal class TerminalSignal internal constructor(
        private val completion: CompletableDeferred<TeardownOutcome>,
        internal val outcome: TeardownOutcome,
    ) {
        private val notified = AtomicBoolean(false)

        internal fun notifyWaiters(): Boolean {
            if (!notified.compareAndSet(false, true)) return false
            completion.complete(outcome)
            return true
        }
    }

    /** Immutable diagnostic view; it never exposes the coordinator's mutable state record. */
    internal data class Snapshot(
        val status: Status,
        val hasEngineCreationLease: Boolean,
        val teardownFlight: TeardownFlight?,
        val teardownMode: TeardownMode?,
        val poisonError: NativeRuntimePoisonedException?,
    )

    private sealed interface State

    private data class Healthy(
        val engineCreationLease: EngineCreationLease?,
    ) : State

    private data class TeardownInProgress(
        val flight: TeardownFlight,
        val completion: CompletableDeferred<TeardownOutcome>,
        val mode: TeardownMode,
        val requiredCloseIdentities: List<Any>,
        val confirmedCloseIndices: Set<Int>,
        val replacementAuthorization: ReplacementAuthorization?,
    ) : State

    private data class Poisoned(
        val error: NativeRuntimePoisonedException,
    ) : State

    private val transitionLock = Any()
    private val state = AtomicReference<State>(Healthy(engineCreationLease = null))

    /** Publicly observable, process-lifetime failure; UI recreation cannot clear it. */
    private val recovery = MutableStateFlow<NativeRuntimePoisonedException?>(null)
    internal val restartRequired = recovery.asStateFlow()

    /** A deadline can affect only its still-active application operation. */
    internal class DeadlineLease internal constructor() { internal var active = true }

    internal fun beginDeadline(): DeadlineLease = synchronized(transitionLock) {
        requireAdmission()
        DeadlineLease()
    }

    internal fun finishDeadline(lease: DeadlineLease) {
        synchronized(transitionLock) { lease.active = false }
    }

    internal fun quarantineDeadline(lease: DeadlineLease, cause: Throwable): NativeRuntimePoisonedException? =
        quarantineOwned(cause, null, lease)

    internal enum class OperationKind { DISPATCH, CALLBACK, INITIALIZE, CREATE, CLOSE, DIAGNOSTIC }
    internal enum class OperationState { RESERVED, ENTERED, RETURNED, REVOKED }

    /** Exact references pin resources from reservation through return, including quarantine. */
    internal class OperationTicket internal constructor(
        val generation: Any,
        val resources: List<Any>,
        val kind: OperationKind,
    ) {
        internal var state = OperationState.RESERVED
    }

    internal class ManagedRun internal constructor(
        val generation: Any,
        val resources: List<Any>,
        val dispatch: OperationTicket,
    ) {
        internal var dispatchSucceeded = false
        internal var normalTerminal = false
        internal var callbacks = 0
        internal val settled = CompletableDeferred<Unit>()
    }

    private val operations = mutableSetOf<OperationTicket>()
    private val runs = mutableSetOf<ManagedRun>()

    internal fun requireAdmission() {
        poisonErrorOrNull()?.let { throw it }
    }

    /** Reservation and entry are separate linearization points. Neither invokes native code. */
    internal fun reserveOperation(
        generation: Any,
        resources: List<Any>,
        kind: OperationKind,
        flight: TeardownFlight? = null,
    ): OperationTicket = synchronized(transitionLock) {
        requireAdmission()
        if (kind == OperationKind.CREATE || kind == OperationKind.INITIALIZE) {
            check(runs.isEmpty()) { "Inference still owns the native runtime." }
        }
        val pinnedResources = if (kind == OperationKind.CLOSE) {
            val owner = flight?.let { exactFlightLocked(it) }
            check(owner != null) { "Close lacks exact teardown ownership." }
            check(resources.size == 1) { "One close reservation must identify exactly one close target." }
            val target = owner.requiredCloseIdentities.indexOfIdentity(resources.single())
            check(target >= 0 && target !in owner.confirmedCloseIndices) { "Close target is not owned or was already closed." }
            // Conversation uncertainty pins its Engine as well, including failed replacements.
            owner.requiredCloseIdentities
        } else resources
        if (kind == OperationKind.CLOSE) {
            check(runs.none { run -> run.resources.any { r -> pinnedResources.any { it === r } } }) {
                "Close conflicts with an outstanding inference operation."
            }
        }
        check(operations.none { op ->
            op.state in listOf(OperationState.RESERVED, OperationState.ENTERED) &&
                (kind == OperationKind.CLOSE || op.kind == OperationKind.CLOSE) &&
                op.resources.any { r -> pinnedResources.any { it === r } }
        }) { "Native operation conflicts with reserved or entered close." }
        OperationTicket(generation, pinnedResources.toList(), kind).also { operations.add(it) }
    }

    internal fun enterOperation(ticket: OperationTicket): Boolean = synchronized(transitionLock) {
        if (poisonErrorOrNull() != null || ticket.state != OperationState.RESERVED) return@synchronized false
        check(ticket in operations)
        ticket.state = OperationState.ENTERED
        true
    }

    internal fun returnOperation(ticket: OperationTicket) {
        synchronized(transitionLock) {
            check(ticket.state == OperationState.ENTERED)
            ticket.state = OperationState.RETURNED
            // Poison retains exact references even after a late return.
            if (poisonErrorOrNull() == null) operations.remove(ticket)
        }
    }

    internal fun beginManagedRun(generation: Any, resources: List<Any>): ManagedRun = synchronized(transitionLock) {
        requireAdmission()
        val healthy = state.get() as? Healthy
        check(healthy != null && healthy.engineCreationLease == null && runs.isEmpty()) {
            "Native lifecycle is unavailable for inference."
        }
        val dispatch = reserveOperation(generation, resources, OperationKind.DISPATCH)
        ManagedRun(generation, resources.toList(), dispatch).also { runs.add(it) }
    }

    internal fun enterCallback(
        run: ManagedRun,
        deliveryFromAcceptedCallback: Boolean = false,
    ): OperationTicket? = synchronized(transitionLock) {
        // An already accepted message may enqueue its UI delivery while a concurrent
        // normal terminal is being delivered. Its parent callback still pins the run.
        if (poisonErrorOrNull() != null || run !in runs ||
            (run.normalTerminal && !(deliveryFromAcceptedCallback && run.callbacks > 0))) return@synchronized null
        reserveOperation(run.generation, run.resources, OperationKind.CALLBACK).also {
            check(enterOperation(it))
            run.callbacks++
        }
    }

    internal fun leaveCallback(run: ManagedRun, ticket: OperationTicket) {
        val ready = synchronized(transitionLock) {
            returnOperation(ticket)
            run.callbacks--
            settleRunLocked(run)
        }
        if (ready) run.settled.complete(Unit)
    }

    internal fun normalTerminal(run: ManagedRun) {
        synchronized(transitionLock) { if (poisonErrorOrNull() == null) run.normalTerminal = true }
    }

    internal fun dispatchReturned(run: ManagedRun) {
        val ready = synchronized(transitionLock) {
            returnOperation(run.dispatch)
            run.dispatchSucceeded = true
            settleRunLocked(run)
        }
        if (ready) run.settled.complete(Unit)
    }

    private fun settleRunLocked(run: ManagedRun): Boolean {
        if (poisonErrorOrNull() != null || !run.dispatchSucceeded || !run.normalTerminal || run.callbacks != 0) return false
        return run in runs
    }

    /** Final managed release follows completion diagnostics and precedes any teardown callback. */
    internal fun finishManagedRun(run: ManagedRun): Boolean = synchronized(transitionLock) {
        if (!settleRunLocked(run)) return@synchronized false
        if (operations.any { op -> op.state in listOf(OperationState.RESERVED, OperationState.ENTERED) &&
                op.resources.any { r -> run.resources.any { it === r } } }) return@synchronized false
        runs.remove(run)
    }

    /** Quarantine precedes application completion and never initiates native destruction. */
    internal fun quarantine(cause: Throwable): NativeRuntimePoisonedException =
        checkNotNull(quarantineOwned(cause, null))

    /** A delayed cancellation cannot quarantine a run that already completed or a successor. */
    internal fun quarantineRun(run: ManagedRun, cause: Throwable): NativeRuntimePoisonedException? =
        quarantineOwned(cause, run)

    private fun quarantineOwned(cause: Throwable, expectedRun: ManagedRun?, deadline: DeadlineLease? = null): NativeRuntimePoisonedException? {
        var signal: TerminalSignal? = null
        val error = synchronized(transitionLock) {
            if (expectedRun != null && expectedRun !in runs) return@synchronized null
            if (deadline != null) {
                if (!deadline.active) return@synchronized null
                deadline.active = false
            }
            poisonErrorOrNull() ?: NativeRuntimePoisonedException(cause).also {
                val current = state.get()
                state.set(Poisoned(it))
                revokeReservationsLocked()
                recovery.value = it
                if (current is TeardownInProgress) {
                    signal = TerminalSignal(current.completion, TeardownOutcome.Poisoned(it))
                }
            }
        }
        signal?.notifyWaiters()
        return error
    }

    private fun revokeReservationsLocked() {
        operations.filter { it.state == OperationState.RESERVED }.forEach { it.state = OperationState.REVOKED }
    }

    /** Lock-free poison observation for callers that must fail before taking other locks. */
    internal fun poisonErrorOrNull(): NativeRuntimePoisonedException? =
        (state.get() as? Poisoned)?.error

    internal fun snapshot(): Snapshot {
        val current = state.get()
        return when (current) {
            is Healthy ->
                Snapshot(
                    status = Status.HEALTHY,
                    hasEngineCreationLease = current.engineCreationLease != null,
                    teardownFlight = null,
                    teardownMode = null,
                    poisonError = null,
                )

            is TeardownInProgress ->
                Snapshot(
                    status = Status.TEARDOWN_IN_PROGRESS,
                    hasEngineCreationLease = false,
                    teardownFlight = current.flight,
                    teardownMode = current.mode,
                    poisonError = null,
                )

            is Poisoned ->
                Snapshot(
                    status = Status.POISONED,
                    hasEngineCreationLease = false,
                    teardownFlight = null,
                    teardownMode = null,
                    poisonError = current.error,
                )
        }
    }

    /**
     * Acquire or recognize the exclusive cold Engine-creation lease.
     *
     * [onLeasePublished] runs under the transition lock after the exact lease is
     * installed. It may only record caller-local ownership; it must not suspend,
     * acquire external locks, call native code, or throw.
     */
    internal fun acquireEngineCreationLease(
        initializationIdentity: Any,
        onLeasePublished: (EngineCreationLease) -> Unit = {},
    ): EngineLeaseResult =
        synchronized(transitionLock) {
            when (val current = state.get()) {
                is Healthy -> {
                    val existing = current.engineCreationLease
                    when {
                        existing == null && (runs.isNotEmpty() || operations.any {
                            it.state == OperationState.RESERVED || it.state == OperationState.ENTERED
                        }) -> EngineLeaseResult.Rejected(EngineLeaseRejection.NATIVE_OPERATION_IN_PROGRESS)
                        existing == null -> {
                            val lease = EngineCreationLease(initializationIdentity)
                            state.set(Healthy(engineCreationLease = lease))
                            onLeasePublished(lease)
                            EngineLeaseResult.Acquired(lease)
                        }

                        existing.initializationIdentity === initializationIdentity -> {
                            onLeasePublished(existing)
                            EngineLeaseResult.Existing(existing)
                        }

                        else ->
                            EngineLeaseResult.Rejected(
                                EngineLeaseRejection.ANOTHER_CREATION_IN_PROGRESS
                            )
                    }
                }

                is TeardownInProgress ->
                    EngineLeaseResult.Rejected(
                        EngineLeaseRejection.TEARDOWN_IN_PROGRESS
                    )

                is Poisoned ->
                    EngineLeaseResult.Rejected(
                        reason = EngineLeaseRejection.POISONED,
                        poisonError = current.error,
                    )
            }
        }

    /**
     * Publish a fully-created Engine/Conversation pair and release the exact lease.
     *
     * Phase 2 must acquire its session mutex and external state mutex before calling
     * this method. [publish] runs at the coordinator transition's linearization point
     * and may only perform the short external mutation protected by that already-held
     * state mutex. It must not acquire the state mutex, suspend, call native code, wait,
     * or throw after making externally visible changes. If it throws before publishing,
     * the exact Engine lease remains installed. [onCommitted] runs immediately after
     * the coordinator publishes Healthy and must only record caller-local ownership.
     */
    internal fun completeEnginePublication(
        lease: EngineCreationLease,
        onCommitted: () -> Unit = {},
        publish: () -> Unit,
    ): Boolean =
        synchronized(transitionLock) {
            val current = state.get() as? Healthy ?: return@synchronized false
            if (current.engineCreationLease !== lease) return@synchronized false

            publish()
            state.set(Healthy(engineCreationLease = null))
            onCommitted()
            true
        }

    /** Release the exact lease when failure occurred before any native Engine existed. */
    internal fun failEngineCreationBeforeNativeState(
        lease: EngineCreationLease,
    ): Boolean =
        synchronized(transitionLock) {
            val current = state.get() as? Healthy ?: return@synchronized false
            if (current.engineCreationLease !== lease) return@synchronized false

            state.set(Healthy(engineCreationLease = null))
            true
        }

    /**
     * Poison native lifecycle ownership when Engine construction may have begun but
     * no closeable Engine reference was returned.
     */
    internal fun poisonEngineCreationLease(
        lease: EngineCreationLease,
        cause: Throwable,
    ): NativeRuntimePoisonedException? =
        synchronized(transitionLock) {
            val current = state.get() as? Healthy ?: return@synchronized null
            if (current.engineCreationLease !== lease) return@synchronized null

            val error = NativeRuntimePoisonedException(cause)
            state.set(Poisoned(error))
            revokeReservationsLocked()
            recovery.value = error
            error
        }

    /**
     * Atomically convert a failed Engine lease into teardown ownership.
     * No unrestricted Healthy state is published between these states.
     * [onStarted] has the same non-throwing, caller-local-only contract as the
     * Engine-lease publication callback.
     */
    internal fun convertFailedEngineLeaseToTeardown(
        lease: EngineCreationLease,
        metadata: TeardownMetadata,
        onStarted: (TeardownFlight) -> Unit = {},
    ): TeardownStartResult =
        synchronized(transitionLock) {
            val current = state.get() as? Healthy
                ?: return@synchronized invalidLeaseTransitionResultLocked(
                    requestedRuntimeIdentity = metadata.runtimeIdentity
                )

            if (current.engineCreationLease !== lease) {
                return@synchronized TeardownStartResult.InvalidOwner
            }

            startFlightLocked(
                mode = TeardownMode.FAILED_ENGINE_REPLACEMENT,
                metadata = metadata,
                onStarted = onStarted,
            )
        }

    /**
     * Start teardown only from unrestricted Healthy state.
     *
     * [onStarted] runs under the transition lock after the exact flight is
     * installed. It may only record caller-local ownership; it must not suspend,
     * acquire external locks, call native code, or throw.
     */
    internal fun startTeardown(
        mode: TeardownMode,
        metadata: TeardownMetadata,
        onStarted: (TeardownFlight) -> Unit = {},
    ): TeardownStartResult =
        synchronized(transitionLock) {
            when (val current = state.get()) {
                is Healthy -> {
                    if (runs.isNotEmpty()) {
                        TeardownStartResult.BusyOtherRuntime
                    } else if (current.engineCreationLease != null) {
                        TeardownStartResult.EngineCreationInProgress
                    } else {
                        startFlightLocked(mode, metadata, onStarted)
                    }
                }

                is TeardownInProgress ->
                    existingFlightResultLocked(
                        current = current,
                        requestedRuntimeIdentity = metadata.runtimeIdentity,
                    )

                is Poisoned ->
                    TeardownStartResult.Poisoned(current.error)
            }
        }

    /** Record one exact managed close returning successfully; no native quiescence is certified. */
    internal fun confirmClose(
        flight: TeardownFlight,
        closeIdentity: Any,
    ): Boolean =
        synchronized(transitionLock) {
            val current = exactFlightLocked(flight) ?: return@synchronized false
            val index = current.requiredCloseIdentities.indexOfIdentity(closeIdentity)
            if (index < 0 || index in current.confirmedCloseIndices) {
                return@synchronized false
            }

            state.set(
                current.copy(
                    confirmedCloseIndices = current.confirmedCloseIndices + index
                )
            )
            true
        }

    /** Publish poison only while the exact expected close remains unconfirmed. */
    internal fun poisonIfCloseUnconfirmed(
        flight: TeardownFlight,
        closeIdentity: Any,
        cause: Throwable? = null,
    ): TerminalSignal? =
        synchronized(transitionLock) {
            val current = exactFlightLocked(flight) ?: return@synchronized null
            val index = current.requiredCloseIdentities.indexOfIdentity(closeIdentity)
            if (index < 0 || index in current.confirmedCloseIndices) {
                return@synchronized null
            }

            poisonLocked(current, cause)
        }

    /** A close exception leaves native destruction unconfirmed and poisons the runtime. */
    internal fun recordCloseException(
        flight: TeardownFlight,
        closeIdentity: Any,
        cause: Throwable,
    ): TerminalSignal? = poisonIfCloseUnconfirmed(flight, closeIdentity, cause)

    /** Publish poison for another unrecoverable failure owned by the exact flight. */
    internal fun poisonFlight(
        flight: TeardownFlight,
        cause: Throwable? = null,
    ): TerminalSignal? =
        synchronized(transitionLock) {
            val current = exactFlightLocked(flight) ?: return@synchronized null
            poisonLocked(current, cause)
        }

    /** Claim the exact flight's single replacement-publication authorization. */
    internal fun authorizeReplacement(
        flight: TeardownFlight,
    ): ReplacementAuthorization? =
        synchronized(transitionLock) {
            val current = exactFlightLocked(flight) ?: return@synchronized null
            if (current.mode == TeardownMode.FULL_TEARDOWN) return@synchronized null
            if (!current.allClosesConfirmed()) return@synchronized null
            if (current.replacementAuthorization != null) return@synchronized null

            val authorization = ReplacementAuthorization(flight)
            state.set(current.copy(replacementAuthorization = authorization))
            authorization
        }

    /**
     * Publish a replacement and Healthy as one authorized transition.
     *
     * Phase 2 must acquire its session mutex and external state mutex before calling
     * this method. [publish] runs at the coordinator transition's linearization point
     * and may only perform the short external mutation protected by that already-held
     * state mutex. It must not acquire the state mutex, suspend, call native code, wait,
     * or throw after making externally visible changes. If it throws before publishing,
     * the exact flight remains installed and no successful terminal signal is produced.
     * [onCommitted] records caller-local ownership immediately after Healthy is published;
     * it must be short, non-blocking, and non-throwing.
     */
    internal fun finalizeReplacementPublication(
        authorization: ReplacementAuthorization,
        onCommitted: (TerminalSignal) -> Unit = {},
        publish: () -> Unit,
    ): TerminalSignal? =
        synchronized(transitionLock) {
            val current = exactFlightLocked(authorization.flight)
                ?: return@synchronized null
            if (current.replacementAuthorization !== authorization) {
                return@synchronized null
            }
            if (!current.allClosesConfirmed()) return@synchronized null

            val signal = TerminalSignal(
                completion = current.completion,
                outcome = TeardownOutcome.ReplacementPublished,
            )
            publish()
            state.set(Healthy(engineCreationLease = null))
            onCommitted(signal)
            signal
        }

    /** Complete managed teardown only after every required managed close returned successfully. */
    internal fun completeFullTeardown(
        flight: TeardownFlight,
    ): TerminalSignal? =
        synchronized(transitionLock) {
            val current = exactFlightLocked(flight) ?: return@synchronized null
            if (current.mode != TeardownMode.FULL_TEARDOWN) return@synchronized null
            if (!current.allClosesConfirmed()) return@synchronized null

            state.set(Healthy(engineCreationLease = null))
            TerminalSignal(
                completion = current.completion,
                outcome = TeardownOutcome.FullTeardownCompleted,
            )
        }

    /**
     * Complete failed-Engine teardown when no replacement native state was created.
     *
     * Conversation replacement cannot use this terminal path; its failure must escalate
     * to full Engine teardown.
     */
    internal fun completeFailedEngineTeardownWithoutReplacement(
        flight: TeardownFlight,
    ): TerminalSignal? =
        synchronized(transitionLock) {
            val current = exactFlightLocked(flight) ?: return@synchronized null
            if (current.mode != TeardownMode.FAILED_ENGINE_REPLACEMENT) {
                return@synchronized null
            }
            if (!current.allClosesConfirmed()) return@synchronized null

            state.set(Healthy(engineCreationLease = null))
            TerminalSignal(
                completion = current.completion,
                outcome = TeardownOutcome.TeardownCompletedWithoutReplacement,
            )
        }

    /**
     * Keep the same flight while escalating failed replacement creation to full teardown.
     * A previously issued replacement authorization becomes invalid immediately.
     */
    internal fun escalateReplacementFailureToFullTeardown(
        flight: TeardownFlight,
        additionalCloseIdentity: Any,
    ): Boolean =
        synchronized(transitionLock) {
            val current = exactFlightLocked(flight) ?: return@synchronized false
            if (current.mode == TeardownMode.FULL_TEARDOWN) return@synchronized false
            if (!current.allClosesConfirmed()) return@synchronized false
            if (current.requiredCloseIdentities.indexOfIdentity(additionalCloseIdentity) >= 0) {
                return@synchronized false
            }

            state.set(
                current.copy(
                    mode = TeardownMode.FULL_TEARDOWN,
                    requiredCloseIdentities =
                        current.requiredCloseIdentities + additionalCloseIdentity,
                    replacementAuthorization = null,
                )
            )
            true
        }

    private fun startFlightLocked(
        mode: TeardownMode,
        metadata: TeardownMetadata,
        onStarted: (TeardownFlight) -> Unit,
    ): TeardownStartResult.Started {
        val completion = CompletableDeferred<TeardownOutcome>()
        val flight =
            TeardownFlight(
                initialMode = mode,
                metadata = metadata,
                completion = completion,
            )

        state.set(
            TeardownInProgress(
                flight = flight,
                completion = completion,
                mode = mode,
                requiredCloseIdentities = metadata.closeIdentities,
                confirmedCloseIndices = emptySet(),
                replacementAuthorization = null,
            )
        )
        onStarted(flight)
        return TeardownStartResult.Started(flight)
    }

    private fun invalidLeaseTransitionResultLocked(
        requestedRuntimeIdentity: Any,
    ): TeardownStartResult =
        when (val current = state.get()) {
            is TeardownInProgress ->
                existingFlightResultLocked(current, requestedRuntimeIdentity)
            is Poisoned -> TeardownStartResult.Poisoned(current.error)
            is Healthy -> TeardownStartResult.InvalidOwner
        }

    private fun existingFlightResultLocked(
        current: TeardownInProgress,
        requestedRuntimeIdentity: Any,
    ): TeardownStartResult =
        if (current.flight.metadata.runtimeIdentity === requestedRuntimeIdentity) {
            TeardownStartResult.ExistingSameRuntime(current.flight)
        } else {
            TeardownStartResult.BusyOtherRuntime
        }

    private fun exactFlightLocked(
        flight: TeardownFlight,
    ): TeardownInProgress? {
        val current = state.get() as? TeardownInProgress ?: return null
        return current.takeIf { it.flight === flight }
    }

    private fun poisonLocked(
        current: TeardownInProgress,
        cause: Throwable?,
    ): TerminalSignal {
        val error = NativeRuntimePoisonedException(cause)
        state.set(Poisoned(error))
        revokeReservationsLocked()
        recovery.value = error
        return TerminalSignal(
            completion = current.completion,
            outcome = TeardownOutcome.Poisoned(error),
        )
    }

    private fun TeardownInProgress.allClosesConfirmed(): Boolean =
        confirmedCloseIndices.size == requiredCloseIdentities.size

    private fun List<Any>.indexOfIdentity(identity: Any): Int =
        indices.firstOrNull { this[it] === identity } ?: -1
}
