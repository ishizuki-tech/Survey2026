package com.negi.survey.vm

import com.negi.survey.net.SurveyFinalizationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Restart permission is earned by local finalization, never by native cleanup or remote delivery. */
internal class SurveyRestartRecovery {
    internal data class State(val saving: Boolean = false, val error: String? = null)
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    suspend fun saveBeforeRestart(
        save: suspend () -> SurveyFinalizationResult,
        restart: () -> Unit,
    ): Boolean = mutex.withLock {
        mutableState.value = State(saving = true)
        try {
            when (val result = save()) {
                is SurveyFinalizationResult.Failure -> {
                    mutableState.value = State(error = result.message)
                    false
                }
                is SurveyFinalizationResult.Queued,
                is SurveyFinalizationResult.StagedPending,
                SurveyFinalizationResult.AlreadyUploaded -> {
                    // The existing finalizer stages mandatory JSON and reconciles scheduling.
                    // It never waits for the remote survey upload to complete.
                    restart()
                    mutableState.value = State()
                    true
                }
            }
        } catch (cancelled: CancellationException) {
            mutableState.value = State(error = "Save interrupted. Your answers remain available; retry saving.")
            throw cancelled
        } catch (error: Exception) {
            mutableState.value = State(error = error.message ?: "Could not save survey.")
            false
        }
    }
}
