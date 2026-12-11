package com.negi.survey.screens

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
    val prompt = RecordingPrompt(
        surveyId, node.id, RecordingPrompt.Kind.ORIGINAL, node.question,
        branchRevision = survey.nodeStateRevision(node.id),
    )
    // Survives composition recreation without accepting a different visit's transcript.
    var awaitingTranscript by rememberSaveable(surveyId, node.id, presentation) { mutableStateOf(false) }

    LaunchedEffect(recording, transcribing, transcript, error, awaitingTranscript) {
        if (awaitingTranscript && !speech.isRecording.value && !speech.isTranscribing.value) {
            if (speech.recordingPrompt == prompt && speech.errorMessage.value == null) {
                survey.acceptTextTranscript(prompt, presentation, speech.partialText.value)
            }
            awaitingTranscript = false
        }
    }

    MicrophonePermissionNotice(permission)
    TextButton(
        enabled = recording || (!transcribing && permission?.granted != false && !survey.navigationLocked()),
        onClick = {
            if (speech.isRecording.value) {
                speech.stopRecording()
            } else if (!speech.isTranscribing.value && !survey.navigationLocked() && permission?.refresh() != false) {
                toggleSpeechRecordingWithTtsInterlock(speech, speaker, prompt)
                awaitingTranscript = speech.isRecording.value && speech.recordingPrompt == prompt
            }
        },
    ) {
        Text(if (recording) "Stop recording" else if (transcribing) "Transcribing…" else "Record answer")
    }
    if (error != null) Text(error.orEmpty())
}
