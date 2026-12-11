package com.negi.survey.screens

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.negi.survey.MicrophonePermissionNotice
import com.negi.survey.MicrophonePermissionState
import com.negi.survey.vm.QuestionSpeaker
import com.negi.survey.vm.RecordingPrompt
import com.negi.survey.vm.SurveyViewModel

/** Plain dictation using the existing recorder; it never submits an AI turn. */
@Composable
internal fun TranscriptionOnlyInput(
    survey: SurveyViewModel,
    speech: SpeechController,
    speaker: QuestionSpeaker,
    permission: MicrophonePermissionState?,
) {
    val node by survey.currentNode.collectAsStateWithLifecycle()
    val surveyId by survey.surveyUuid.collectAsStateWithLifecycle()
    val presentation by survey.questionPresentation.collectAsStateWithLifecycle()
    val recording by speech.isRecording.collectAsStateWithLifecycle()
    val transcribing by speech.isTranscribing.collectAsStateWithLifecycle()
    val transcript by speech.partialText.collectAsStateWithLifecycle()
    val error by speech.errorMessage.collectAsStateWithLifecycle()
    val admission by survey.pendingTextTranscript.collectAsStateWithLifecycle()
    val prompt = RecordingPrompt(
        surveyId, node.id, RecordingPrompt.Kind.ORIGINAL, node.question,
        branchRevision = survey.nodeStateRevision(node.id),
    )
    LaunchedEffect(recording, transcribing, transcript, error, admission) {
        val owner = admission
        if (owner != null && !speech.isRecording.value && !speech.isTranscribing.value) {
            survey.finishTextTranscript(
                owner, speech.recordingPrompt,
                speech.partialText.value.takeIf { speech.errorMessage.value == null },
            )
        }
    }

    MicrophonePermissionNotice(permission)
    TextButton(
        enabled = recording || (!transcribing && permission?.granted != false && !survey.navigationLocked()),
        onClick = {
            if (speech.isRecording.value) {
                speech.stopRecording()
            } else if (!speech.isTranscribing.value && !survey.navigationLocked() && permission?.refresh() != false) {
                val owner = survey.beginTextTranscript(prompt, presentation) ?: return@TextButton
                try {
                    toggleSpeechRecordingWithTtsInterlock(speech, speaker, prompt)
                } finally {
                    // Permission loss, a busy recorder, or a thrown start must not strand the lease.
                    if (!speech.isRecording.value || speech.recordingPrompt != prompt) {
                        survey.finishTextTranscript(owner, null, null)
                    }
                }
            }
        },
    ) {
        Text(if (recording) "Stop recording" else if (transcribing || admission != null) "Transcribing…" else "Record answer")
    }
    if (error != null) Text(error.orEmpty())
}
