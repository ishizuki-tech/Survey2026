/*
 * =====================================================================
 *  IshizukiTech LLC — Android App Shell
 *  ---------------------------------------------------------------------
 *  File: MainActivity.kt
 *  Author: Shu Ishizuki
 *  License: MIT License
 *  © 2026 IshizukiTech LLC. All rights reserved.
 * =====================================================================
 */

@file:Suppress("unused", "UnusedImport")

package com.negi.survey

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.negi.survey.config.SurveyConfig
import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.net.GitHubUploader
import com.negi.survey.screens.SurveyActionButton
import com.negi.survey.screens.SurveyNavigationButtons
import com.negi.survey.screens.AiScreen
import com.negi.survey.screens.SurveyQuestionAutoRead
import com.negi.survey.screens.ConfigOptionUi
import com.negi.survey.screens.ConsentScrollState
import com.negi.survey.screens.DoneScreen
import com.negi.survey.screens.IntroScreen
import com.negi.survey.screens.LocalSurveyNavigationLocked
import com.negi.survey.screens.QuestionPlaybackButton
import com.negi.survey.screens.ReviewScreen
import com.negi.survey.screens.SpeechController
import com.negi.survey.screens.rememberConsentScrollState
import com.negi.survey.screens.toggleSpeechRecordingWithTtsInterlock
import com.negi.survey.runtime.HeavyRuntimeHandoff
import com.negi.survey.runtime.NoOpHeavyRuntimeHandoff
import com.negi.survey.slm.LiteRtLM
import com.negi.survey.slm.processNativeLifecycle
import com.negi.survey.slm.LiteRtPublicationHandoff
import com.negi.survey.slm.LiteRtRepository
import com.negi.survey.slm.Model
import com.negi.survey.slm.Repository
import com.negi.survey.slm.SLM
import com.negi.survey.slm.buildModelConfig
import com.negi.survey.slm.modelIdentityForPath
import com.negi.survey.ui.theme.SurveyNavTheme
import com.negi.survey.ui.theme.neutralEdge
import com.negi.survey.ui.theme.outdoorBackplate
import com.negi.survey.vm.StopQuestionSpeakerInBackground
import com.negi.survey.vm.AiViewModel
import com.negi.survey.vm.AppViewModel
import com.negi.survey.vm.DlState
import com.negi.survey.vm.DownloadGate
import com.negi.survey.vm.FlowAI
import com.negi.survey.vm.FlowDone
import com.negi.survey.vm.FlowHome
import com.negi.survey.vm.FlowInfo
import com.negi.survey.vm.FlowMulti
import com.negi.survey.vm.FlowNumber
import com.negi.survey.vm.FlowReview
import com.negi.survey.vm.FlowSingle
import com.negi.survey.vm.FlowStop
import com.negi.survey.vm.FlowText
import com.negi.survey.vm.NoOpQuestionSpeaker
import com.negi.survey.vm.NodeType
import com.negi.survey.vm.QuestionSpeaker
import com.negi.survey.vm.SurveyViewModel
import com.negi.survey.vm.decomposeSingleChoiceAnswer
import com.negi.survey.vm.composeSingleChoiceAnswer
import com.negi.survey.vm.isValidNumberAnswer
import com.negi.survey.vm.shouldShowOtherDetails
import com.negi.survey.vm.SurveySessionStore
import com.negi.survey.vm.SurveyCompletionStatus
import com.negi.survey.vm.SurveyFinalizationState
import com.negi.survey.vm.SurveyFinalizationStatePolicy
import com.negi.survey.vm.SurveyFinalizationViewModel
import com.negi.survey.vm.ProcessTtsReadiness
import com.negi.survey.vm.TtsReadinessStore
import com.negi.survey.vm.TtsReadinessKey
import com.negi.survey.vm.TtsController
import com.negi.survey.vm.allowsManualQuestionReplay
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.negi.survey.screens.TtsEngineMissingScreen
import com.negi.survey.vm.isTtsEngineInstalled
import com.negi.survey.vm.TtsVoiceCheck
import com.negi.survey.vm.checkTtsOfflineVoice
import com.negi.survey.vm.UploadStatusViewModel
import com.negi.survey.vm.UploadStatus
import com.negi.survey.vm.UploadStatusDetails
import com.negi.survey.vm.HOME_FREE_TEXT_QID
import com.negi.survey.vm.RecordingPrompt
import com.negi.survey.vm.WhisperSpeechController
import com.negi.survey.vm.toggleQuestionSpeaker
import java.util.Locale
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** IMPORTANT: Alias to avoid accidental collision with local types. */
import com.negi.survey.screens.ConfigDetails as ScreenConfigDetails

// -----------------------------------------------------------------------------
// Defaults
// -----------------------------------------------------------------------------

/** Default Whisper model path in assets when config omits it. */
private const val DEFAULT_WHISPER_ASSET_MODEL: String = "models/ggml-small-q5_1.bin"

/** Default Whisper language when config omits it. */
private const val DEFAULT_WHISPER_LANGUAGE: String = "en"

/** Default TTS language when config omits it. */
private const val DEFAULT_TTS_LANGUAGE: String = "en"

/** Bounded upload policy for internal GitHub Contents API uploads. */

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // CrashCapture + startup uploads are centralized in SurveyApp for stability.
        // Keep MainActivity focused on UI/session wiring.

        // Use application context to avoid accidentally retaining Activity.
        LiteRtLM.setApplicationContext(applicationContext)
        ProcessTtsReadiness.observeChanges(applicationContext)

        configureEdgeToEdge()

        setContent {
            SurveyNavTheme {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        // Keep the whole app above the IME when it shows.
                        .imePadding(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    AppRoot()
                }
            }
        }
    }

    /**
     * Configure edge-to-edge system bars.
     *
     * Preferred path:
     *  - enableEdgeToEdge() with explicit dark styles on a black background.
     *
     * Fallback path:
     *  - Use decorFitsSystemWindows(false) + icon appearance controls.
     */
    private fun configureEdgeToEdge() {
        val black = "#000000".toColorInt()
        val white = "#FFFFFF".toColorInt()
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        // Force edge-to-edge in both paths for consistency.
        WindowCompat.setDecorFitsSystemWindows(window, false)

        runCatching {
            enableEdgeToEdge(
                statusBarStyle = if (isDark) SystemBarStyle.dark(black) else SystemBarStyle.light(white, white),
                navigationBarStyle = if (isDark) SystemBarStyle.dark(black) else SystemBarStyle.light(white, white),
            )
        }.onFailure { t ->
            Log.w(TAG, "enableEdgeToEdge failed; using legacy insets path: ${t.message}", t)

            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = !isDark
                isAppearanceLightNavigationBars = !isDark
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { window.isNavigationBarContrastEnforced = false }
            }
        }
    }

    companion object {
        const val TAG = "MainActivity"
    }
}

/* ───────────────────────────── Visual Utilities ───────────────────────────── */

@Composable
private fun Modifier.neonEdgeThin(
    color: Color = MaterialTheme.colorScheme.primary,
    intensity: Float = 0.035f,
    corner: Dp = 20.dp
): Modifier = this.then(
    Modifier.drawBehind {
        val radius = size.minDimension * 0.45f
        val cr = corner.toPx()
        drawRoundRect(
            brush = Brush.radialGradient(
                colors = listOf(color.copy(alpha = intensity), Color.Transparent),
                center = center,
                radius = radius
            ),
            cornerRadius = CornerRadius(cr, cr)
        )
    }
)

/* ───────────────────────────── Init Gate ───────────────────────────── */

/**
 * A simple init gate composable that runs a suspend init and shows:
 * - Loading UI while running
 * - Error UI with retry on failure
 * - Content UI when init succeeds
 */
@Composable
fun InitGate(
    modifier: Modifier = Modifier,
    key: Any? = Unit,
    init: suspend (showProgress: () -> Unit) -> Unit,
    progressOnStart: Boolean = true,
    progressText: String = "Initializing…",
    subText: String = "Preparing on-device model and resources",
    onErrorMessage: (Throwable) -> String = { it.message ?: "Initialization failed" },
    /** Label for the error screen's action button; defaults to the generic "Retry". */
    retryLabel: (Throwable) -> String = { "Retry" },
    /**
     * Called when the error screen's action button is tapped. [defaultRetry] re-runs
     * [init] in place, which is what every caller gets unless it intercepts here —
     * e.g. to send the user somewhere else first for an error that a plain retry
     * can never recover from (see the SLM init call site for an example).
     */
    onRetry: (error: Throwable, defaultRetry: () -> Unit) -> Unit = { _, defaultRetry -> defaultRetry() },
    bypassInitialization: Boolean = false,
    content: @Composable () -> Unit
) {
    if (bypassInitialization) {
        content()
        return
    }
    val gate = remember(key) { InitializationUiState(progressOnStart) }
    val error = gate.error
    var initJob by remember(key) { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    fun kick() {
        initJob?.cancel()
        initJob = scope.launch { gate.run(progressOnStart, init) }
    }

    DisposableEffect(key) {
        onDispose { initJob?.cancel() }
    }

    LaunchedEffect(key) {
        kick()
    }

    val backplate = outdoorBackplate()

    when {
        gate.phase == InitializationUiState.Phase.LOADING -> {
            Box(
                modifier
                    .fillMaxSize()
                    .imePadding()
                    .background(backplate)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                    modifier = Modifier
                        .wrapContentWidth()
                        .neonEdgeThin()
                ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            color = MaterialTheme.colorScheme.outline,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                        Spacer(Modifier.height(14.dp))

                        Text(
                            text = progressText,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = subText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        error != null -> {
            Box(
                modifier
                    .fillMaxSize()
                    .imePadding()
                    .background(backplate)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                    modifier = Modifier
                        .wrapContentWidth()
                        .neonEdgeThin(
                            color = MaterialTheme.colorScheme.error,
                            intensity = 0.05f
                        )
                ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = onErrorMessage(error),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                            onClick = { onRetry(error) { kick() } }
                        ) {
                            Text(retryLabel(error))
                        }
                    }
                }
            }
        }

        gate.phase == InitializationUiState.Phase.READY -> content()
        // The runtime transition has not decided whether native acquisition is needed yet.
        // Never expose survey content or initialization progress optimistically.
        else -> Box(modifier.fillMaxSize().background(backplate))
    }
}

/**
 * Force-restarts the app: relaunches its main activity in a fresh task, then kills
 * this process. Used after a native runtime poisoning (see NATIVE_RUNTIME_POISON_MESSAGE)
 * that can never recover in the current process, no matter what is retried — only a
 * brand-new process clears the poisoned state.
 *
 * [Intent.makeRestartActivityTask] is the documented API for exactly this: it builds
 * an intent for the package's launch activity with the flags needed to replace the
 * current task cleanly. Killing this process afterward (rather than just finishing
 * the activity) is what actually resets the native/static state the poisoning lives in.
 */
private fun restartApp(context: Context) {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
    val component = launchIntent?.component
    if (component == null) {
        Log.e(MainActivity.TAG, "restartApp: no launch intent for ${context.packageName}; cannot restart")
        return
    }
    context.startActivity(Intent.makeRestartActivityTask(component))
    Runtime.getRuntime().exit(0)
}

/* ──────────────────────── Microphone Permission ─────────────────────────── */

/** Android permission observation is independent of the logical survey session. */
class MicrophonePermissionState(
    initialGranted: Boolean,
    private val permissionCheck: () -> Boolean,
    val request: () -> Unit,
    val openSettings: () -> Unit,
) {
    var granted by mutableStateOf(initialGranted)
        private set

    fun refresh(): Boolean = permissionCheck().also { granted = it }
}

@Composable
internal fun rememberMicrophonePermissionState(): MicrophonePermissionState {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val permission = Manifest.permission.RECORD_AUDIO
    val check = remember(context) {
        { ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED }
    }
    var requestInFlight by rememberSaveable { mutableStateOf(false) }
    val refreshTarget = remember { arrayOfNulls<MicrophonePermissionState>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requestInFlight = false
        refreshTarget[0]?.refresh()
    }
    val state = remember(context, launcher) {
        MicrophonePermissionState(
            initialGranted = check(),
            permissionCheck = check,
            request = {
                if (!check() && !requestInFlight) {
                    requestInFlight = true
                    launcher.launch(permission)
                }
            },
            openSettings = {
                context.startActivity(Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)
                ))
            },
        )
    }
    SideEffect { refreshTarget[0] = state }
    DisposableEffect(lifecycleOwner, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) state.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return state
}

/** Nonblocking actions shared by Survey Note and AI answer input. */
@Composable
internal fun MicrophonePermissionNotice(state: MicrophonePermissionState?) {
    if (state == null || state.granted) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(androidx.compose.ui.res.stringResource(R.string.microphone_unavailable),
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.TextButton(onClick = state.request, modifier = Modifier.weight(1f)) {
                Text(androidx.compose.ui.res.stringResource(R.string.microphone_allow))
            }
            androidx.compose.material3.TextButton(onClick = state.openSettings, modifier = Modifier.weight(1f)) {
                Text(androidx.compose.ui.res.stringResource(R.string.microphone_settings))
            }
        }
    }
}

/* ───────────────────────────── App Root ───────────────────────────── */

@Composable
private fun AppRoot() {
    AppNav()
}

/* ───────────────────────────── App Nav Root ───────────────────────────── */

@Composable
fun AppNav() {
    val appContext = LocalContext.current.applicationContext
    val activityVmOwner = checkNotNull(LocalViewModelStoreOwner.current) {
        "AppNav requires an Activity ViewModelStoreOwner"
    }
    val sessionStore: SurveySessionStore = viewModel(
        viewModelStoreOwner = activityVmOwner,
        key = "SurveySessionStore"
    )
    val uploadStatusViewModel: UploadStatusViewModel = viewModel(
        viewModelStoreOwner = activityVmOwner,
        key = "UploadStatusViewModel",
        factory = UploadStatusViewModel.factory(appContext as android.app.Application)
    )
    val uploadStatus by uploadStatusViewModel.status.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, uploadStatusViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) uploadStatusViewModel.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val options = remember(appContext) {
        val assetManager = appContext.assets
        val yamlFiles = listAssetYamlConfigs(assetManager)
            .filter { path ->
                val name = path.substringAfterLast('/').lowercase(Locale.US)
                (name.endsWith(".yaml") || name.endsWith(".yml")) &&
                        (name.startsWith("survey_") || name.startsWith("survey_config"))
            }
            .sorted()

        val mapped = yamlFiles.map { path ->
            val fileName = path.substringAfterLast('/')
            configOptionFromAsset(assetManager = assetManager, path = path, fileName = fileName)
        }

        mapped.ifEmpty {
            listOf(
                ConfigOptionUi(
                    id = "configs/survey_config1.yaml",
                    label = "Default config",
                    description = "Fallback survey configuration loaded from survey_config1.yaml."
                )
            )
        }
    }

    // Persist selection across configuration changes safely (store only the ID).
    var chosenId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectionEpoch by rememberSaveable { mutableIntStateOf(0) }

    val chosen: ConfigOptionUi? = remember(options, chosenId) {
        chosenId?.let { id -> options.firstOrNull { it.id == id } }
    }

    // Keyed states: when (chosenId/epoch) changes, these reset automatically.
    var config by remember(chosenId, selectionEpoch) { mutableStateOf<SurveyConfig?>(null) }
    var configLoading by remember(chosenId, selectionEpoch) { mutableStateOf(false) }
    var configError by remember(chosenId, selectionEpoch) { mutableStateOf<String?>(null) }

    if (chosen == null) {
        IntroScreen(
            options = options,
            defaultOptionId = options.firstOrNull()?.id,
            uploadStatus = uploadStatus,
            onUploadStatusActive = uploadStatusViewModel::refresh,
            onResolveUploadStatusDetails = uploadStatusViewModel::loadDetails,
            onClearCompletedSurveys = uploadStatusViewModel::clearCompletedSurveys,
            onStart = { option ->
                selectionEpoch += 1
                chosenId = option.id
                Log.d(MainActivity.TAG, "Intro -> Start session. epoch=$selectionEpoch, file=${option.id}")
            },
            onResolveConfigDetails = { configId ->
                resolveConfigDetailsFromAssets(
                    context = appContext,
                    configId = configId
                )
            }
        )
        return
    }

    val sessionKey = remember(chosen.id, selectionEpoch) {
        "${chosen.id}@$selectionEpoch"
    }

    LaunchedEffect(sessionKey) {
        configLoading = true
        configError = null
        try {
            SurveyConfigLoader.setDebug(
                format = BuildConfig.DEBUG,
                validate = BuildConfig.DEBUG,
                prompts = BuildConfig.DEBUG,
                // Avoid dumping complete system prompts into normal debug logs.
                dumpSystemPrompts = false
            )
            val loaded = withContext(Dispatchers.IO) {
                SurveyConfigLoader.fromAssetsStrictValidated(appContext, chosen.id)
            }
            config = loaded
            Log.d(MainActivity.TAG, "Config loaded. session=$sessionKey")
        } catch (t: Throwable) {
            config = null
            configError = t.message ?: "Failed to load survey configuration."
            Log.e(MainActivity.TAG, "Config load failed. session=$sessionKey", t)
        } finally {
            configLoading = false
        }
    }

    val backplate = outdoorBackplate()

    when {
        configLoading || (config == null && configError == null) -> {
            // Keep the timer scoped to this selection's pending presentation.
            var showLoadingIndicator by remember(sessionKey) { mutableStateOf(false) }
            LaunchedEffect(sessionKey) {
                delay(300L)
                showLoadingIndicator = true
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .background(backplate)
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                if (!showLoadingIndicator) return@Box

                Surface(
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                    modifier = Modifier
                        .wrapContentWidth()
                        .neonEdgeThin()
                ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            color = MaterialTheme.colorScheme.outline,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Loading survey configuration…",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Parsing YAML graph and SLM/Whisper metadata",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            return
        }

        configError != null -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .background(backplate)
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                    modifier = Modifier
                        .wrapContentWidth()
                        .neonEdgeThin(
                            color = MaterialTheme.colorScheme.error,
                            intensity = 0.05f
                        )
                ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = configError!!,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(12.dp))
                        SurveyActionButton(
                            primary = false,
                            onClick = {
                                Log.d(MainActivity.TAG, "Error -> Back to selector. session=$sessionKey")
                                sessionStore.clearSession(sessionKey)
                                chosenId = null
                            }
                        ) {
                            Text("Back to config selector")
                        }
                    }
                }
            }
            return
        }
    }

    val cfg = config!!

    val gateContext = LocalContext.current
    if (processNativeLifecycle.poisonErrorOrNull() == null && !SurveyTtsReadinessGate(cfg, sessionKey, sessionStore, onExit = {
            chosenId = null
            (gateContext as? android.app.Activity)?.finishAndRemoveTask()
        })) return
    val sessionTtsDisabled by sessionStore.ttsDisabledFor(sessionKey).collectAsStateWithLifecycle()

    val sessionVmOwner = remember(sessionStore, sessionKey) {
        sessionStore.ownerFor(sessionKey)
    }

    val appVm: AppViewModel = viewModel(
        viewModelStoreOwner = sessionVmOwner,
        key = "AppViewModel_$sessionKey",
        factory = AppViewModel.factoryFromOverrides(
            modelUrlOverride = cfg.modelDefaults.defaultModelUrl,
            fileNameOverride = cfg.modelDefaults.defaultFileName,
            timeoutMsOverride = cfg.modelDefaults.timeoutMs,
            uiThrottleMsOverride = cfg.modelDefaults.uiThrottleMs,
            uiMinDeltaBytesOverride = cfg.modelDefaults.uiMinDeltaBytes
        )
    )

    val state by appVm.state.collectAsStateWithLifecycle()

    LaunchedEffect(state) {
        if (state is DlState.Idle) {
            Log.d(MainActivity.TAG, "DownloadGate idle -> start download. session=$sessionKey")
            appVm.ensureModelDownloaded(appContext)
        }
    }

    DownloadGate(
        state = state,
        onRetry = {
            Log.d(MainActivity.TAG, "DownloadGate retry. session=$sessionKey")
            appVm.ensureModelDownloaded(appContext)
        },
        onManualModelSelected = { uri ->
            Log.d(MainActivity.TAG, "DownloadGate manual model selected. session=$sessionKey")
            appVm.useManuallySelectedModel(appContext, uri)
        },
        onSkipManualSelection = {
            Log.d(MainActivity.TAG, "DownloadGate manual selection skipped -> downloading. session=$sessionKey")
            appVm.proceedWithDownload(appContext)
        }
    ) { modelFile ->

        // Capture the installation, not just its reusable path, for late recovery callbacks.
        val installedModel = state as? DlState.Done
        val modelConfig = remember(cfg) { buildModelConfig(cfg.slm) }
        val slmModel = remember(modelFile.absolutePath, modelConfig, cfg.modelDefaults.defaultFileName) {
            val modelName = cfg.modelDefaults.defaultFileName
                ?.substringBeforeLast('.')
                ?.ifBlank { null }
                ?: "ondevice-slm"

            Model(
                name = modelName,
                taskPath = modelFile.absolutePath,
                config = modelConfig
            )
        }

        val heavyRuntimeCoordinator = (appContext as SurveyApp).heavyRuntimeCoordinator
        val nativeRestartRequired by processNativeLifecycle.restartRequired.collectAsStateWithLifecycle()

        InitGate(
            key = "slm_init@$sessionKey@${modelFile.absolutePath}",
            bypassInitialization = nativeRestartRequired != null,
            progressOnStart = !BuildConfig.CROSS_SURVEY_REUSE,
            progressText = "Initializing Small Language Model…",
            subText = "Setting up accelerated runtime and buffers",
            onErrorMessage = { "Failed to initialize model: ${it.message}" },
            retryLabel = { error ->
                if (AppViewModel.requiresNativeRuntimeRestart(error)) "Continue to save" else "Retry"
            },
            init = { showProgress ->
                // A recreated UI must reach the retained survey's save/restart recovery.
                // This bypass admits UI only; every native entry still rejects quarantine.
                if (processNativeLifecycle.poisonErrorOrNull() == null) withContext(Dispatchers.Default) {
                    try {
                        if (BuildConfig.CROSS_SURVEY_REUSE) {
                            com.negi.survey.slm.initializeSurveyRuntime(
                                appContext, slmModel, heavyRuntimeCoordinator,
                                onInitializationRequired = showProgress,
                            )
                        } else {
                            heavyRuntimeCoordinator.withLiteRt(
                                releaseLiteRt = { lease ->
                                    SLM.closeGenerationIfCurrent(lease, reason = "MainActivity")
                                },
                                generationLease = {
                                    checkNotNull(SLM.currentGenerationLease(slmModel))
                                },
                            ) {
                                val handoff = LiteRtPublicationHandoff()
                                try {
                                    LiteRtLM.initializeIfNeeded(
                                        context = appContext,
                                        model = slmModel,
                                        supportImage = false,
                                        supportAudio = false,
                                        publicationHandoff = handoff,
                                    )
                                } catch (error: Throwable) {
                                    handoff.abandon()?.let { lease ->
                                        withContext(NonCancellable) {
                                            LiteRtLM.closeGenerationIfCurrent(
                                                lease,
                                                reason = "MainActivity-abandoned-handoff",
                                            )
                                        }
                                    }
                                    throw error
                                }
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Throwable) {
                        if (processNativeLifecycle.poisonErrorOrNull() != null) return@withContext
                        throw e
                    }
                }
            }
        ) {
            val backStack = rememberNavBackStack(FlowHome)

            val repo: Repository = sessionStore.repositoryFor(sessionKey) {
                LiteRtRepository(
                    model = slmModel,
                    config = cfg,
                    appContext = appContext,
                    heavyRuntimeHandoff = heavyRuntimeCoordinator,
                )
            }

            /**
             * Initialize the LiteRT-LM Engine while the user is still on the home screen.
             *
             * This A-side build intentionally skips inference warm-up so the first real
             * Survey request measures the cold-inference path after Engine initialization.
             */
            LaunchedEffect(repo, sessionKey) {
                val warmUpStartedAt = SystemClock.elapsedRealtime()

                Log.d(
                    MainActivity.TAG,
                    "SLM Engine warm-up started. session=$sessionKey model=${slmModel.name}"
                )

                try {
                    repo.warmUp()

                    val elapsedMs =
                        SystemClock.elapsedRealtime() - warmUpStartedAt

                    /*
                     * Repository.warmUp() performs its own detailed success/failure
                     * logging. The method is intentionally best-effort and may return
                     * without throwing when Engine initialization cannot be completed,
                     * so this caller records only that the warm-up request finished.
                     */
                    Log.d(
                        MainActivity.TAG,
                        "SLM Engine warm-up finished. " +
                                "session=$sessionKey model=${slmModel.name} elapsedMs=$elapsedMs"
                    )
                } catch (ce: CancellationException) {
                    val elapsedMs =
                        SystemClock.elapsedRealtime() - warmUpStartedAt

                    Log.d(
                        MainActivity.TAG,
                        "SLM Engine warm-up cancelled. " +
                                "session=$sessionKey model=${slmModel.name} elapsedMs=$elapsedMs"
                    )

                    throw ce
                } catch (t: Throwable) {
                    val elapsedMs =
                        SystemClock.elapsedRealtime() - warmUpStartedAt

                    Log.w(
                        MainActivity.TAG,
                        "SLM Engine warm-up failed; continuing without warm-up. " +
                                "session=$sessionKey model=${slmModel.name} elapsedMs=$elapsedMs " +
                                "error=${t.message}",
                        t
                    )
                }
            }

            val vmSurvey: SurveyViewModel = viewModel(
                viewModelStoreOwner = sessionVmOwner,
                key = "SurveyViewModel_$sessionKey",
                factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        return SurveyViewModel(nav = backStack, config = cfg, traceContext = appContext) as T
                    }
                }
            )

            SideEffect {
                vmSurvey.attachNavigation(backStack)
            }

            val vmAI: AiViewModel = viewModel(
                viewModelStoreOwner = sessionVmOwner,
                key = "AiViewModel_${sessionKey}_${slmModel.name}",
                factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        return AiViewModel(repo) as T
                    }
                }
            )

            val resetToSelector: () -> Unit = {
                Log.d(MainActivity.TAG, "resetToSelector invoked. session=$sessionKey")
                sessionStore.clearSession(sessionKey)
                chosenId = null
            }

            val microphonePermission = if (cfg.whisper.enabled != false) {
                rememberMicrophonePermissionState()
            } else null
            SurveyNavHost(
                microphonePermission = microphonePermission,
                vmSurvey = vmSurvey,
                vmAI = vmAI,
                backStack = backStack,
                onResetToSelector = resetToSelector,
                onEndSurveySession = { (repo as LiteRtRepository).endSurveySession() },
                whisperMeta = cfg.whisper,
                ttsMeta = cfg.tts,
                sessionTtsDisabled = sessionTtsDisabled,
                sessionId = sessionKey,
                sessionVmOwner = sessionVmOwner,
                heavyRuntimeHandoff = heavyRuntimeCoordinator,
                uploadStatus = uploadStatus,
                onResolveUploadStatusDetails = uploadStatusViewModel::loadDetails,
                onClearCompletedSurveys = uploadStatusViewModel::clearCompletedSurveys
            )
        }
    }
}

/** Readiness and the Continue decision share the logical session owner, before runtime loading. */
@Composable
internal fun SurveyTtsReadinessGate(
    cfg: SurveyConfig,
    sessionKey: String,
    sessionStore: SurveySessionStore,
    onExit: () -> Unit,
    readiness: TtsReadinessStore = ProcessTtsReadiness.store,
    checkReadiness: (suspend (TtsReadinessKey) -> TtsVoiceCheck)? = null,
): Boolean {
    val appContext = LocalContext.current.applicationContext
    val ttsGateEngine = remember(cfg) { cfg.tts.engine?.trim()?.ifBlank { null } }
    val ttsGateLang = remember(cfg) {
        cfg.tts.language?.trim()?.lowercase(Locale.US)?.ifBlank { null } ?: DEFAULT_TTS_LANGUAGE
    }
    val ttsGateNeedsVoice = remember(cfg, ttsGateEngine) {
        (cfg.tts.enabled ?: true) && (cfg.tts.requireOfflineVoice ?: false) && ttsGateEngine != null
    }
    val ttsGateNeedsEngine = remember(cfg, ttsGateEngine) {
        (cfg.tts.enabled ?: true) && (cfg.tts.requireEngine ?: false) && ttsGateEngine != null
    }
    val ttsReadinessKey = remember(ttsGateEngine, ttsGateLang, ttsGateNeedsVoice, ttsGateNeedsEngine) {
        ttsGateEngine?.takeIf { ttsGateNeedsVoice || ttsGateNeedsEngine }?.let {
            TtsReadinessKey.create(it, ttsGateLang, ttsGateNeedsVoice, ttsGateNeedsEngine)
        }
    }
    // Seed the gate synchronously so a warm selection never composes the spinner.
    var ttsGateResult by remember(sessionKey, ttsReadinessKey) {
        mutableStateOf(
            if (ttsReadinessKey == null || readiness.isReady(ttsReadinessKey)) TtsVoiceCheck.OK else null
        )
    }
    val ttsDisabled by sessionStore.ttsDisabledFor(sessionKey).collectAsStateWithLifecycle()
    var ttsGateTick by remember(sessionKey, ttsReadinessKey) { mutableIntStateOf(0) }

    LaunchedEffect(sessionKey, ttsReadinessKey, ttsGateTick, ttsDisabled) {
        val key = ttsReadinessKey ?: return@LaunchedEffect
        if (ttsGateResult == TtsVoiceCheck.OK || ttsDisabled) return@LaunchedEffect
        val result = readiness.check(key) {
            val checked = if (checkReadiness != null) {
                checkReadiness(key)
            } else if (key.requiresOfflineVoice) {
                checkTtsOfflineVoice(appContext, key.enginePackage, key.language)
            } else if (isTtsEngineInstalled(appContext, key.enginePackage)) {
                TtsVoiceCheck.OK
            } else {
                TtsVoiceCheck.ENGINE_MISSING
            }
            if (ttsDisabled) throw CancellationException("TTS readiness was skipped")
            checked
        }
        Log.d(MainActivity.TAG, "TTS gate: engine=${key.enginePackage} lang=${key.language} result=$result session=$sessionKey")
        ttsGateResult = result
    }

    if (ttsGateResult != TtsVoiceCheck.OK && !ttsDisabled) {
        // The missing-voice flow sends the user to system settings outside the app.
        LifecycleResumeEffect(sessionKey, ttsReadinessKey) {
            if (ttsGateResult != null && ttsGateEngine != null) {
                ProcessTtsReadiness.invalidateVoiceData(ttsGateEngine)
                ttsGateTick++
            }
            onPauseOrDispose { }
        }
        val result = ttsGateResult
        if (result == null) {
            Box(
                modifier = Modifier.fillMaxSize().imePadding(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.outline)
            }
        } else {
            TtsEngineMissingScreen(
                enginePackage = ttsGateEngine.orEmpty(),
                languageCode = ttsGateLang,
                onContinueWithoutVoice = {
                    Log.w(MainActivity.TAG, "TTS gate failed ($result); continuing without read-aloud")
                    sessionStore.disableTts(sessionKey)
                },
                onExit = {
                    ttsGateEngine?.let(ProcessTtsReadiness::invalidateVoiceData)
                    sessionStore.clearSession(sessionKey)
                    onExit()
                },
                modifier = Modifier.fillMaxSize().imePadding()
            )
        }
        return false
    }

    return true
}

/* ───────────────────────────── No-op Speech ───────────────────────────── */

private class NoOpSpeechController(
    private val disabledReason: String = "Voice input is disabled."
) : SpeechController {

    private val _isRecording = MutableStateFlow(false)
    private val _isTranscribing = MutableStateFlow(false)
    private val _partialText = MutableStateFlow("")
    private val _error = MutableStateFlow<String?>(null)

    override val isRecording: StateFlow<Boolean> = _isRecording
    override val isTranscribing: StateFlow<Boolean> = _isTranscribing
    override val partialText: StateFlow<String> = _partialText
    override val errorMessage: StateFlow<String?> = _error

    override fun updateContext(surveyId: String?, questionId: String?) {
        // No-op
    }

    override fun startRecording() {
        _error.value = disabledReason
    }

    override fun stopRecording() {
        // No-op
    }

    override fun toggleRecording() {
        startRecording()
    }
}

/* ───────────────────────────── Survey Nav Host ───────────────────────────── */

@Composable
internal fun SurveyNavHost(
    vmSurvey: SurveyViewModel,
    vmAI: AiViewModel,
    backStack: NavBackStack<NavKey>,
    onResetToSelector: () -> Unit = {},
    onEndSurveySession: (suspend () -> Unit)? = null,
    whisperMeta: SurveyConfig.WhisperMeta = SurveyConfig.WhisperMeta(),
    ttsMeta: SurveyConfig.TtsMeta = SurveyConfig.TtsMeta(),
    sessionId: String = "session",
    sessionVmOwner: ViewModelStoreOwner? = null,
    heavyRuntimeHandoff: HeavyRuntimeHandoff = NoOpHeavyRuntimeHandoff,
    uploadStatus: UploadStatus = UploadStatus(),
    onResolveUploadStatusDetails: suspend () -> UploadStatusDetails,
    onClearCompletedSurveys: suspend (Set<String>) -> Unit,
    speechControllerOverride: SpeechController? = null,
    sessionTtsDisabled: Boolean = false,
    ttsFactoryOverride: ViewModelProvider.Factory? = null,
    microphonePermission: MicrophonePermissionState? = null,
) {
    val localContext = LocalContext.current
    val app = localContext.applicationContext as android.app.Application
    val appContext = app.applicationContext
    val owner = sessionVmOwner ?: LocalViewModelStoreOwner.current
    ?: error("Missing ViewModelStoreOwner")
    val finalizationVm: SurveyFinalizationViewModel = viewModel(
        viewModelStoreOwner = owner,
        key = "SurveyFinalizationViewModel_$sessionId",
        factory = SurveyFinalizationViewModel.factory(app)
    )
    val finalizationState by finalizationVm.state.collectAsStateWithLifecycle()
    val finishTag = remember(appContext) { com.negi.survey.utils.DeviceUploadTagProvider.from(appContext) }

    val voiceEnabled = remember(whisperMeta.enabled) { whisperMeta.enabled ?: true }
    val latestNode by vmSurvey.currentNode.collectAsStateWithLifecycle()

    /** The run UUID also scopes Q00 scroll restoration. */
    val surveyUuid by vmSurvey.surveyUuid.collectAsStateWithLifecycle()
    val consentScroll = rememberConsentScrollState(surveyUuid)

    /**
     * Defensive persistence:
     * - Some navigation paths may clear runFreeText unexpectedly (e.g., back to Home).
     * - Keep a session-level "shadow" and restore when Home re-enters with empty ViewModel state.
     */
    val runFreeText by vmSurvey.runFreeText.collectAsStateWithLifecycle()
    var runFreeTextShadow by rememberSaveable(sessionId) { mutableStateOf("") }

    LaunchedEffect(runFreeText) {
        if (runFreeTextShadow != runFreeText) {
            runFreeTextShadow = runFreeText
        }
    }

    // IMPORTANT:
    // - IME causes recompositions and size changes.
    // - imePadding() here prevents the whole nav content from being covered by the keyboard.
    val rootModifier = Modifier.fillMaxSize().imePadding()

    val assetPath = remember(whisperMeta.assetModelPath) {
        whisperMeta.assetModelPath?.ifBlank { null } ?: DEFAULT_WHISPER_ASSET_MODEL
    }

    val lang = remember(whisperMeta.language) {
        whisperMeta.language
            ?.trim()
            ?.lowercase(Locale.US)
            ?.ifBlank { null }
            ?: DEFAULT_WHISPER_LANGUAGE
    }

    val speechController: SpeechController = speechControllerOverride ?: if (voiceEnabled) {
        val factory = remember(appContext, assetPath, lang, vmSurvey) {
            WhisperSpeechController.provideFactory(
                appContext = appContext,
                assetModelPath = assetPath,
                languageCode = lang,
                heavyRuntimeHandoff = heavyRuntimeHandoff,
                onVoiceExported = { voice ->
                    vmSurvey.addAudioRef(
                        questionId = voice.questionId,
                        fileName = voice.fileName,
                        byteSize = voice.byteSize,
                        checksum = voice.checksum,
                        expectedSurveyId = voice.surveyId,
                        expectedNodeRevision = voice.branchRevision,
                    )
                }
            )
        }

        val whisperVm: WhisperSpeechController = viewModel(
            viewModelStoreOwner = owner,
            key = "WhisperSpeechController_${sessionId}_${assetPath}_$lang",
            factory = factory
        )

        whisperVm
    } else {
        remember {
            NoOpSpeechController("Voice input is disabled by configuration.")
        }
    }

    LaunchedEffect(microphonePermission?.granted, speechController) {
        if (microphonePermission?.granted == false) {
            (speechController as? WhisperSpeechController)?.onMicrophonePermissionLost()
        }
    }

    val speechTranscribing by speechController.isTranscribing.collectAsStateWithLifecycle()
    val speechRecording by speechController.isRecording.collectAsStateWithLifecycle()
    val pendingTextTranscript by vmSurvey.pendingTextTranscript.collectAsStateWithLifecycle()
    val slmLoading by vmAI.loading.collectAsStateWithLifecycle()
    val slmRunning by vmAI.executionRunning.collectAsStateWithLifecycle()
    val submissionPending by vmAI.submissionPending.collectAsStateWithLifecycle()
    val restartRequired by processNativeLifecycle.restartRequired.collectAsStateWithLifecycle()
    val restartSave by finalizationVm.restartRecovery.state.collectAsStateWithLifecycle()
    LaunchedEffect(restartRequired) {
        if (restartRequired != null) {
            // Cancel transient AI work only. Accepted survey data remains owned by vmSurvey.
            vmAI.cancel()
            vmAI.setSubmissionPending(false)
            if (speechController.isRecording.value) speechController.stopRecording()
        }
    }
    if (restartRequired != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {},
            title = { Text("Restart required") },
            text = { Text(restartSave.error ?: "AI processing stopped. Save your survey before restarting the app.") },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    enabled = !restartSave.saving && !speechTranscribing && !speechRecording,
                    onClick = {
                        finalizationVm.saveAndRestart(
                            vmSurvey.createFinalizationSnapshot(SurveyCompletionStatus.INCOMPLETE),
                            buildGitHubConfigOrNull(appContext), finishTag,
                            SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date()),
                        ) { restartApp(appContext) }
                    },
                ) { Text(if (restartSave.saving) "Saving…" else "Save and restart") }
            },
        )
    }
    val navigationLocked = speechTranscribing || pendingTextTranscript != null || slmLoading || slmRunning || submissionPending
    SideEffect {
        vmSurvey.bindNavigationToProcessing(speechController.isTranscribing, vmAI::blocksNavigation)
    }

    fun navigationLockedNow() = speechController.isTranscribing.value || vmAI.blocksNavigation() ||
        vmSurvey.navigationLocked()

    fun guardedNavigation(action: () -> Unit): () -> Unit = {
        if (!navigationLockedNow()) action()
    }

    LaunchedEffect(finalizationState, vmSurvey.currentNodeId) {
        if (
            !speechController.isTranscribing.value &&
            SurveyFinalizationStatePolicy.isAccepted(finalizationState) &&
            vmSurvey.currentNode.value.type == NodeType.REVIEW
        ) {
            vmSurvey.advanceToNext()
        }
    }

    LaunchedEffect(surveyUuid, latestNode.id) {
        // Keep SpeechController in sync with the current survey run + question id.
        runCatching { speechController.updateContext(surveyUuid, latestNode.id) }
    }

    /* ───────────────────────── Text-to-speech (question read-aloud) ───────────────────────── */

    val ttsEnabled = (ttsMeta.enabled ?: true) && !sessionTtsDisabled
    val ttsAutoPlay = remember(ttsMeta.autoPlay) { ttsMeta.autoPlay ?: true }

    val ttsLang = remember(ttsMeta.language) {
        ttsMeta.language
            ?.trim()
            ?.lowercase(Locale.US)
            ?.ifBlank { null }
            ?: DEFAULT_TTS_LANGUAGE
    }
    // Null when omitted from the YAML: the TTS engine's own rate/pitch settings apply.
    val ttsRate = remember(ttsMeta.speechRate) { ttsMeta.speechRate?.takeIf { it > 0f } }
    val ttsPitch = remember(ttsMeta.pitch) { ttsMeta.pitch?.takeIf { it > 0f } }
    val ttsEngine = remember(ttsMeta.engine) { ttsMeta.engine?.trim()?.ifBlank { null } }
    val ttsRequireEngine = remember(ttsMeta.requireEngine, ttsMeta.requireOfflineVoice) {
        (ttsMeta.requireEngine ?: false) || (ttsMeta.requireOfflineVoice ?: false)
    }

    // The required-engine check (and its error screen) runs earlier in AppNav, before the
    // SLM loads. Here we only note whether the engine exists so the controller binds to it.
    val ttsEngineInstalled = remember(ttsEngine) {
        ttsEngine?.let { isTtsEngineInstalled(appContext, it) } ?: true
    }

    val ttsController: QuestionSpeaker = if (ttsEnabled) {
        val ttsFactory = remember(appContext, ttsLang, ttsRate, ttsPitch, ttsEngine, ttsRequireEngine) {
            TtsController.provideFactory(
                appContext = appContext,
                languageCode = ttsLang,
                speechRate = ttsRate,
                pitch = ttsPitch,
                enginePackage = ttsEngine,
                requireEngine = ttsRequireEngine
            )
        }

        val ttsVm: TtsController = viewModel(
            viewModelStoreOwner = owner,
            key = "TtsController_${sessionId}_${ttsLang}_${ttsEngine.orEmpty()}_$ttsEngineInstalled",
            factory = ttsFactoryOverride ?: ttsFactory
        )

        ttsVm
    } else {
        remember(sessionTtsDisabled) {
            NoOpQuestionSpeaker(
                if (sessionTtsDisabled) "Read-aloud is disabled for this survey session."
                else "Text-to-speech is disabled by configuration."
            )
        }
    }

    val playbackLifecycle = LocalLifecycleOwner.current.lifecycle
    StopQuestionSpeakerInBackground(ttsController, playbackLifecycle)

    SurveyQuestionAutoRead(
        vmSurvey, vmAI, ttsController.takeIf { ttsEnabled }, speechController,
        ttsAutoPlay, playbackLifecycle
    )

    fun replayQuestion(nodeId: String, question: String) {
        if (ttsEnabled && vmSurvey.currentNodeId == nodeId && vmSurvey.currentNode.value.allowsManualQuestionReplay() &&
            !speechController.isRecording.value && !speechController.isTranscribing.value &&
            playbackLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            if (!ttsController.isReady.value) vmSurvey.noteQueuedOrdinaryReplay(nodeId)
            toggleQuestionSpeaker(ttsController, question, nodeId)
        }
    }

    val nextQuestion = guardedNavigation {
        runCatching { ttsController.stop() }
        vmSurvey.advanceToNext()
    }
    val previousQuestion = guardedNavigation {
        runCatching { ttsController.stop() }
        vmSurvey.backToPrevious()
    }

    fun canStopTextRecording() = vmSurvey.pendingTextTranscript.value != null &&
        speechController.isRecording.value && !speechController.isTranscribing.value && !vmAI.blocksNavigation()

    fun systemBack() {
        if (canStopTextRecording()) {
            speechController.stopRecording()
            return
        }
        if (navigationLockedNow() || !vmSurvey.canGoBack.value) return
        runCatching { speechController.stopRecording() }
        // A Back press while recording can stop capture. A second press can leave once it settles.
        if (navigationLockedNow()) return
        if (vmSurvey.currentNode.value.type == NodeType.AI) {
            runCatching { ttsController.stop() }
        }
        vmAI.resetStates()
        vmSurvey.backToPrevious()
    }

    CompositionLocalProvider(LocalSurveyNavigationLocked provides navigationLocked) {
        NavDisplay(
            modifier = rootModifier,
            onBack = ::systemBack,
            backStack = backStack,
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
            entryProvider = entryProvider {

                entry<FlowHome> {
                    val node by vmSurvey.currentNode.collectAsStateWithLifecycle()

                    // Restore the note if ViewModel was cleared unexpectedly when navigating back.
                    LaunchedEffect(runFreeTextShadow) {
                        val vmValue = vmSurvey.runFreeText.value
                        if (vmValue.isBlank() && runFreeTextShadow.isNotBlank()) {
                            Log.d(
                                MainActivity.TAG,
                                "FlowHome -> restoring runFreeText from shadow. len=${runFreeTextShadow.length}"
                            )
                            vmSurvey.setRunFreeText(runFreeTextShadow)
                        }
                    }

                    val exitVm: SurveyFinalizationViewModel = viewModel(
                        viewModelStoreOwner = owner,
                        key = "SurveyExitFinalizationViewModel_$sessionId",
                        factory = SurveyFinalizationViewModel.factory(app)
                    )
                    val exitState by exitVm.state.collectAsStateWithLifecycle()
                    val exitAccepted = SurveyFinalizationStatePolicy.isAccepted(exitState)
                    val exitError = exitState as? SurveyFinalizationState.Error
                    // A failed Review handoff can already own the immutable artifact for this ID.
                    val reviewHasExport = !SurveyFinalizationStatePolicy.mayStart(finalizationState) ||
                        (finalizationState as? SurveyFinalizationState.Error)?.staged == true
                    val homeExitScope = rememberCoroutineScope()
                    val homeExit = rememberSaveable(sessionId, saver = HomeSurveyExitState.Saver) {
                        HomeSurveyExitState()
                    }

                    suspend fun releaseSession() {
                        fun requireUnlocked() {
                            check(!speechController.isTranscribing.value)
                        }

                        homeExit.exit(
                            endSession = {
                                requireUnlocked()
                                if (BuildConfig.CROSS_SURVEY_REUSE && onEndSurveySession != null) {
                                    ttsController.stop()
                                    speechController.stopRecording()
                                    requireUnlocked()
                                    vmAI.resetStates()
                                    onEndSurveySession.invoke()
                                    heavyRuntimeHandoff.releaseWhisper()
                                } else {
                                    runCatching { heavyRuntimeHandoff.releaseCurrent() }
                                        .onFailure { t -> Log.w(MainActivity.TAG, "Failed to release SLM on Home exit.", t) }
                                    vmAI.resetStates()
                                }
                            },
                            onSuccess = {
                                requireUnlocked()
                                onResetToSelector()
                            },
                        )
                    }

                    LaunchedEffect(exitAccepted) {
                        if (exitAccepted) releaseSession()
                    }

                    HomeScreen(
                        vmSurvey = vmSurvey,
                        speechController = speechController,
                        ttsController = ttsController,
                        speechEnabled = voiceEnabled,
                        microphonePermission = microphonePermission,
                        title = node.title,
                        text = node.question,
                        sessionOpen = homeExit.canStart && !exitAccepted &&
                            exitState !is SurveyFinalizationState.Finishing && exitError?.staged != true,
                        exitEnabled = homeExit.canGoBack && !reviewHasExport &&
                            (SurveyFinalizationStatePolicy.mayStart(exitState) || homeExit.error != null),
                        exitInProgress = exitState is SurveyFinalizationState.Finishing || homeExit.running,
                        exitError = homeExit.error ?: exitError?.message ?: if (reviewHasExport) {
                            "Return to Review to finish the survey export."
                        } else {
                            null
                        },
                        onExit = guardedNavigation {
                            if (exitAccepted) {
                                homeExitScope.launch { releaseSession() }
                            } else if (vmSurvey.currentNode.value.type == NodeType.START) {
                                exitVm.finish(
                                    snapshot = vmSurvey.createFinalizationSnapshot(SurveyCompletionStatus.INCOMPLETE),
                                    config = buildGitHubConfigOrNull(appContext),
                                    tag = finishTag,
                                    stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
                                )
                            }
                        },
                        onNext = guardedNavigation {
                            if (vmSurvey.currentNode.value.type == NodeType.START) {
                                vmAI.resetStates(keepError = false)
                                vmSurvey.advanceToNext()
                            }
                        },
                        onUpdateFreeText = { v ->
                            runFreeTextShadow = v
                            vmSurvey.setRunFreeText(v)
                        }
                    )
                }

                entry<FlowInfo> {
                    val node by vmSurvey.currentNode.collectAsStateWithLifecycle()
                    val ttsSpeaking by ttsController.isSpeaking.collectAsStateWithLifecycle()

                    InfoNodeScreen(
                        title = node.title,
                        text = node.question,
                        onNext = nextQuestion,
                        onBack = previousQuestion,
                        onReplay = { replayQuestion(node.id, node.question) },
                        isSpeaking = ttsSpeaking,
                    )
                }

                entry<FlowStop> {
                    val node by vmSurvey.currentNode.collectAsStateWithLifecycle()

                    StopNodeScreen(
                        title = node.title,
                        message = node.question,
                        onRestart = guardedNavigation {
                            Log.d(MainActivity.TAG, "Stop -> Start New Survey requested")
                            vmAI.resetStates()
                            vmSurvey.resetToStart()
                            onResetToSelector()
                        },
                    )
                }

                entry<FlowText> {
                    val node by vmSurvey.currentNode.collectAsStateWithLifecycle()
                    val answers by vmSurvey.answers.collectAsStateWithLifecycle()
                    val ttsSpeaking by ttsController.isSpeaking.collectAsStateWithLifecycle()

                    TextNodeScreen(
                        questionId = node.id,
                        title = node.title,
                        question = node.question,
                        value = answers[node.id].orEmpty(),
                        onValueChange = { vmSurvey.setAnswer(it, node.id) },
                        onNext = nextQuestion,
                        onBack = previousQuestion,
                        onReplay = { replayQuestion(node.id, node.question) },
                        isSpeaking = ttsSpeaking,
                        interviewerInstruction = node.interviewerInstruction,
                        inputEnabled = !speechRecording && !speechTranscribing && pendingTextTranscript == null,
                        voiceControls = {
                            if (node.voiceInput && voiceEnabled) {
                                com.negi.survey.screens.TranscriptionOnlyInput(
                                    vmSurvey, speechController, ttsController, microphonePermission
                                )
                            }
                        },
                    )
                }

                entry<FlowSingle> {
                    val answers by vmSurvey.answers.collectAsStateWithLifecycle()
                    val node by vmSurvey.currentNode.collectAsStateWithLifecycle()
                    val ttsSpeaking by ttsController.isSpeaking.collectAsStateWithLifecycle()

                    SingleChoiceNodeScreen(
                        questionId = node.id,
                        title = node.title,
                        question = node.question,
                        options = node.options,
                        selected = vmSurvey.single.collectAsStateWithLifecycle().value,
                        onSelect = { vmSurvey.setSingleChoice(it) },
                        otherTextOption = node.otherTextOption,
                        initialOtherText = node.decomposeSingleChoiceAnswer(answers[node.id]).otherText,
                        answerRequired = node.answerRequired,
                        interviewerInstruction = node.interviewerInstruction,
                        replayEnabled = node.allowsManualQuestionReplay(),
                        onSubmit = submit@{ selection, otherText ->
                            if (speechController.isTranscribing.value || vmAI.blocksNavigation()) return@submit
                            node.composeSingleChoiceAnswer(selection, otherText)?.let { answer ->
                                runCatching { ttsController.stop() }
                                vmSurvey.submitSingleChoiceAnswer(answer, node.id)
                            }
                            if (!node.answerRequired && selection == null) {
                                vmSurvey.clearAnswer(node.id)
                                nextQuestion()
                            }
                        },
                        onBack = previousQuestion,
                        onReplay = { replayQuestion(node.id, node.question) },
                        isSpeaking = ttsSpeaking,
                        consentScroll = consentScroll.takeIf { node.id == "Q00" }
                    )
                }

                entry<FlowNumber> {
                    val node by vmSurvey.currentNode.collectAsStateWithLifecycle()
                    val answers by vmSurvey.answers.collectAsStateWithLifecycle()
                    val drafts by vmSurvey.numberDrafts.collectAsStateWithLifecycle()
                    val ttsSpeaking by ttsController.isSpeaking.collectAsStateWithLifecycle()
                    val answer = drafts[node.id] ?: answers[node.id].orEmpty()

                    NumberNodeScreen(
                        questionId = node.id,
                        title = node.title,
                        question = node.question,
                        value = answer,
                        specialOptions = node.specialOptions,
                        interviewerInstruction = node.interviewerInstruction,
                        onValueChange = { vmSurvey.updateNumberDraft(it.filter(Char::isDigit), node.id) },
                        onSpecialSelect = { vmSurvey.updateNumberDraft(it, node.id) },
                        canSubmit = node.isValidNumberAnswer(answer),
                        onNext = {
                            if (vmSurvey.currentNodeId == node.id &&
                                !speechController.isTranscribing.value && !vmAI.blocksNavigation()) {
                                runCatching { ttsController.stop() }
                                vmSurvey.submitNumberAnswer(node.id)
                            }
                        },
                        onBack = previousQuestion,
                        onReplay = { replayQuestion(node.id, node.question) },
                        isSpeaking = ttsSpeaking,
                    )
                }

                entry<FlowMulti> {
                    val node by vmSurvey.currentNode.collectAsStateWithLifecycle()
                    val selected by vmSurvey.multi.collectAsStateWithLifecycle()
                    val ttsSpeaking by ttsController.isSpeaking.collectAsStateWithLifecycle()

                    MultiChoiceNodeScreen(
                        title = node.title,
                        question = node.question,
                        options = node.options,
                        selected = selected,
                        onToggle = { vmSurvey.toggleMultiChoice(it) },
                        onNext = guardedNavigation {
                            runCatching { ttsController.stop() }
                            val ans = selected.toList().sorted().joinToString(", ")
                            vmSurvey.setAnswer(ans, node.id)
                            vmSurvey.advanceToNext()
                        },
                        onBack = previousQuestion,
                        onReplay = { replayQuestion(node.id, node.question) },
                        isSpeaking = ttsSpeaking
                    )
                }

                entry<FlowAI> {
                    val node by vmSurvey.currentNode.collectAsStateWithLifecycle()
                    AiScreen(
                        nodeId = node.id,
                        vmSurvey = vmSurvey,
                        vmAI = vmAI,
                        onNext = nextQuestion,
                        onBack = previousQuestion,
                        speechController = speechController.takeIf { voiceEnabled },
                        ttsController = ttsController.takeIf { ttsEnabled },
                        playbackLifecycle = playbackLifecycle,
                        microphonePermission = microphonePermission
                    )
                }

                entry<FlowReview> {
                    ReviewScreen(
                        vm = vmSurvey,
                        finalizationState = finalizationState,
                        onFinish = guardedNavigation {
                            if (vmSurvey.currentNode.value.type != NodeType.REVIEW) return@guardedNavigation
                            if (SurveyFinalizationStatePolicy.isAccepted(finalizationVm.state.value)) {
                                // A fresh Finish can leave an already exported Review without staging twice.
                                vmSurvey.advanceToNext()
                                return@guardedNavigation
                            }
                            val config = buildGitHubConfigOrNull(appContext)
                            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
                            finalizationVm.finish(
                                snapshot = vmSurvey.createFinalizationSnapshot(),
                                config = config,
                                tag = finishTag,
                                stamp = stamp
                            )
                        },
                        onBack = guardedNavigation { if (finalizationState !is SurveyFinalizationState.Finishing) vmSurvey.backToPrevious() }
                    )
                }

                entry<FlowDone> {
                    DoneScreen(
                        vm = vmSurvey,
                        uploadStatus = uploadStatus,
                        onResolveUploadStatusDetails = onResolveUploadStatusDetails,
                        onClearCompletedSurveys = onClearCompletedSurveys,
                        onRestart = guardedNavigation {
                            Log.d(MainActivity.TAG, "Done -> Restart requested (return to selector)")
                            vmAI.resetStates()
                            vmSurvey.resetToStart()
                            onResetToSelector()
                        },
                    )
                }
            }
        )
    }

    // Keep the callback registered at the root so Back cannot slip through before
    // Compose observes the recording-to-transcription transition.
    val backOwner = LocalOnBackPressedDispatcherOwner.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestBack by rememberUpdatedState<() -> Unit>(::systemBack)
    DisposableEffect(backOwner, lifecycleOwner, speechController, vmSurvey, vmAI) {
        val dispatcher = backOwner?.onBackPressedDispatcher ?: return@DisposableEffect onDispose {}
        val callback = object : OnBackPressedCallback(true) {
            private var gestureStartedWhileLocked = false

            override fun handleOnBackStarted(backEvent: BackEventCompat) {
                gestureStartedWhileLocked = navigationLockedNow()
            }

            override fun handleOnBackCancelled() {
                gestureStartedWhileLocked = false
            }

            override fun handleOnBackPressed() {
                val blocked = gestureStartedWhileLocked || navigationLockedNow()
                gestureStartedWhileLocked = false
                if (blocked && !canStopTextRecording()) return
                if (vmSurvey.canGoBack.value) {
                    latestBack()
                } else {
                    // Preserve the dispatcher's normal behavior at the unlocked root.
                    isEnabled = false
                    try {
                        dispatcher.onBackPressed()
                    } finally {
                        isEnabled = true
                    }
                }
            }
        }
        dispatcher.addCallback(lifecycleOwner, callback)
        onDispose { callback.remove() }
    }
}

/**
 * Build GitHub uploader config if configured.
 *
 * Note:
 * - Accept either "repo" or "owner/repo" in GH_REPO and normalize to "repo".
 * - Trim pathPrefix slashes for consistent remote paths.
 */
private fun buildGitHubConfigOrNull(context: Context): GitHubUploader.GitHubConfig? =
    com.negi.survey.net.V2ArtifactDelivery.config(context)

/* ───────────────────────────── Minimal Node Screens ───────────────────────────── */

@Composable
private fun InfoNodeScreen(
    title: String,
    text: String,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onReplay: () -> Unit = {},
    isSpeaking: Boolean = false,
) {
    val backplate = outdoorBackplate()
    val scroll = rememberScrollState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .background(backplate)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .wrapContentWidth()
                .neonEdgeThin(),
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 24.dp, vertical = 20.dp)
                    .verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (title.isNotBlank()) {
                    Text(text = title, style = MaterialTheme.typography.titleLarge)
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = text.ifBlank { "(no information text)" },
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    QuestionPlaybackButton(onReplay, isSpeaking)
                }

                Spacer(Modifier.height(10.dp))

                SurveyNavigationButtons(
                    primaryLabel = "Next",
                    onPrimary = onNext,
                    secondaryLabel = "Back",
                    onSecondary = onBack,
                )
            }
        }
    }
}

@Composable
private fun StopNodeScreen(
    title: String,
    message: String,
    onRestart: () -> Unit,
) {
    val backplate = outdoorBackplate()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .background(backplate)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .wrapContentWidth()
                .neonEdgeThin(),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (title.isNotBlank()) {
                    Text(text = title, style = MaterialTheme.typography.titleLarge)
                }
                if (message.isNotBlank()) {
                    Text(text = message, style = MaterialTheme.typography.bodyLarge)
                }

                Spacer(Modifier.height(10.dp))

                SurveyActionButton(
                    onClick = onRestart,
                    enabled = !LocalSurveyNavigationLocked.current,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Start New Survey")
                }
            }
        }
    }
}

/** Separate visual treatment prevents interviewer instructions from becoming spoken question text. */
@Composable
internal fun InterviewerGuidance(text: String) {
    if (text.isBlank()) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
    }
}

@Composable
internal fun TextNodeScreen(
    title: String,
    question: String,
    questionId: String = question,
    value: String,
    onValueChange: (String) -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onReplay: () -> Unit = {},
    isSpeaking: Boolean = false,
    interviewerInstruction: String = "",
    inputEnabled: Boolean = true,
    voiceControls: @Composable () -> Unit = {},
) {
    val backplate = outdoorBackplate()
    val scroll = rememberScrollState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .background(backplate)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .wrapContentWidth()
                .neonEdgeThin()
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 24.dp, vertical = 20.dp)
                    .verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (title.isNotBlank()) {
                    Text(text = title, style = MaterialTheme.typography.titleLarge)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = question.ifBlank { "(no question text)" },
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f)
                    )
                    QuestionPlaybackButton(onReplay, isSpeaking)
                }

                InterviewerGuidance(interviewerInstruction)
                voiceControls()
                SurveyQuestionTextField(
                    questionId = questionId,
                    value = value,
                    enabled = inputEnabled,
                    onValueChange = onValueChange,
                    autoFocus = true,
                    minLines = 3
                )

                Spacer(Modifier.height(10.dp))

                SurveyNavigationButtons(
                    primaryLabel = "Next",
                    onPrimary = onNext,
                    primaryEnabled = inputEnabled,
                    secondaryLabel = "Back",
                    secondaryEnabled = inputEnabled,
                    onSecondary = onBack
                )
            }
        }
    }
}

@Composable
internal fun SingleChoiceNodeScreen(
    title: String,
    question: String,
    questionId: String = question,
    options: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
    otherTextOption: String? = null,
    initialOtherText: String = "",
    onSubmit: (String?, String?) -> Unit,
    onBack: () -> Unit,
    onReplay: () -> Unit = {},
    isSpeaking: Boolean = false,
    consentScroll: ConsentScrollState? = null,
    interviewerInstruction: String = "",
    answerRequired: Boolean = true,
    replayEnabled: Boolean = true,
) {
    val isConsent = consentScroll != null
    val backplate = outdoorBackplate()
    val scroll = consentScroll?.scroll ?: rememberScrollState()
    val scrollInteraction = consentScroll?.scrollInteraction() ?: Modifier
    var otherText by rememberSaveable(question, otherTextOption) { mutableStateOf(initialOtherText) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .background(backplate)
            .then(if (isConsent) Modifier.statusBarsPadding() else Modifier)
            .padding(
                start = 24.dp, end = 24.dp,
                top = if (isConsent) 18.dp else 24.dp,
                bottom = if (isConsent) 12.dp else 24.dp
            ),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .wrapContentWidth()
                .neonEdgeThin()
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .padding(
                        top = if (isConsent) 0.dp else 20.dp,
                        bottom = if (isConsent) 8.dp else 20.dp
                    )
                    .then(scrollInteraction)
                    .verticalScroll(scroll)
                    .padding(top = if (isConsent) 20.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (title.isNotBlank()) {
                        Text(
                            text = title,
                            style = if (isConsent) MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp)
                            else MaterialTheme.typography.titleLarge,
                            color = if (isConsent) MaterialTheme.colorScheme.onSurface else Color.Unspecified,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    if (replayEnabled) QuestionPlaybackButton(onReplay, isSpeaking)
                }

                Text(
                    text = question.ifBlank { "(no question text)" },
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isConsent) MaterialTheme.colorScheme.onSurface else Color.Unspecified,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(8.dp))
                InterviewerGuidance(interviewerInstruction)

                if (options.isEmpty()) {
                    Text(
                        text = "(no options)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    options.forEach { opt ->
                        val isSelected = selected == opt
                        AnswerOption(
                            label = opt,
                            isSelected = isSelected,
                            onClick = { onSelect(if (isSelected) null else opt) }
                        )
                    }
                }

                if (shouldShowOtherDetails(selected, otherTextOption)) {
                    SurveyQuestionTextField(
                        questionId = questionId,
                        value = otherText,
                        onValueChange = { otherText = it },
                        label = { Text("Other details") },
                        singleLine = true,
                    )
                }

                Spacer(Modifier.height(10.dp))

                SurveyNavigationButtons(
                    primaryLabel = "Next",
                    onPrimary = { onSubmit(selected, otherText) },
                    primaryEnabled = (!answerRequired && selected == null) ||
                            (selected != null && (selected != otherTextOption || otherText.isNotBlank())),
                    secondaryLabel = "Back",
                    onSecondary = onBack
                )
            }
        }
    }
}

@Composable
internal fun NumberNodeScreen(
    title: String,
    question: String,
    questionId: String = question,
    value: String,
    specialOptions: List<String>,
    onValueChange: (String) -> Unit,
    onSpecialSelect: (String) -> Unit,
    canSubmit: Boolean,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onReplay: () -> Unit = {},
    isSpeaking: Boolean = false,
    interviewerInstruction: String = "",
) {
    val backplate = outdoorBackplate()
    val scroll = rememberScrollState()
    val isSpecialAnswer = value in specialOptions

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .background(backplate)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .wrapContentWidth()
                .neonEdgeThin(),
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 24.dp, vertical = 20.dp)
                    .verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (title.isNotBlank()) Text(text = title, style = MaterialTheme.typography.titleLarge)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = question.ifBlank { "(no question text)" },
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    QuestionPlaybackButton(onReplay, isSpeaking)
                }

                SurveyQuestionTextField(
                    questionId = questionId,
                    value = if (isSpecialAnswer) "" else value,
                    onValueChange = onValueChange,
                    autoFocus = true,
                    label = { Text("Number") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )

                InterviewerGuidance(interviewerInstruction)
                specialOptions.forEach { option ->
                    val isSelected = value == option
                    AnswerOption(
                        label = option,
                        isSelected = isSelected,
                        onClick = { if (isSelected) onValueChange("") else onSpecialSelect(option) }
                    )
                }

                Spacer(Modifier.height(10.dp))
                SurveyNavigationButtons(
                    primaryLabel = "Next",
                    onPrimary = onNext,
                    primaryEnabled = canSubmit,
                    secondaryLabel = "Back",
                    onSecondary = onBack,
                )
            }
        }
    }
}

@Composable
internal fun MultiChoiceNodeScreen(
    title: String,
    question: String,
    options: List<String>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onReplay: () -> Unit = {},
    isSpeaking: Boolean = false
) {
    val backplate = outdoorBackplate()
    val scroll = rememberScrollState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .background(backplate)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .wrapContentWidth()
                .neonEdgeThin()
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 24.dp, vertical = 20.dp)
                    .verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (title.isNotBlank()) {
                    Text(text = title, style = MaterialTheme.typography.titleLarge)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = question.ifBlank { "(no question text)" },
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f)
                    )
                    QuestionPlaybackButton(onReplay, isSpeaking)
                }

                Spacer(Modifier.height(8.dp))

                if (options.isEmpty()) {
                    Text(
                        text = "(no options)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    options.forEach { opt ->
                        AnswerOption(label = opt, isSelected = opt in selected, onClick = { onToggle(opt) })
                    }
                }

                Spacer(Modifier.height(10.dp))

                SurveyNavigationButtons(
                    primaryLabel = "Next",
                    onPrimary = onNext,
                    secondaryLabel = "Back",
                    onSecondary = onBack
                )
            }
        }
    }
}

@Composable
private fun SurveyQuestionTextField(
    questionId: String,
    value: String,
    onValueChange: (String) -> Unit,
    autoFocus: Boolean = false,
    label: (@Composable () -> Unit)? = null,
    singleLine: Boolean = false,
    minLines: Int = 1,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    enabled: Boolean = true,
) {
    val focusRequester = remember(questionId) { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var editorState by remember(questionId) {
        mutableStateOf(TextFieldValue(value, selection = TextRange(value.length)))
    }
    // Accept text from the answer owner while keeping the IME state when it echoes an edit.
    val previousState = editorState
    val editorValue = if (previousState.text == value) previousState else {
        previousState.copy(text = value, composition = null)
    }
    SideEffect {
        if (editorState == previousState) editorState = editorValue
    }

    LaunchedEffect(focusRequester, autoFocus) {
        if (autoFocus) {
            runCatching { focusRequester.requestFocus() }
            keyboardController?.show()
        }
    }

    OutlinedTextField(
        value = editorValue,
        enabled = enabled,
        onValueChange = { updated ->
            val textChanged = updated.text != editorState.text
            editorState = updated
            if (textChanged) onValueChange(updated.text)
        },
        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
        colors = questionFieldColors(),
        textStyle = MaterialTheme.typography.bodyLarge,
        label = label,
        singleLine = singleLine,
        minLines = minLines,
        keyboardOptions = keyboardOptions,
    )
}

@Composable
private fun questionFieldColors() = with(MaterialTheme.colorScheme) {
    OutlinedTextFieldDefaults.colors(
        cursorColor = onSurface,
        focusedBorderColor = outline,
        focusedLabelColor = onSurface
    )
}

@Composable
private fun AnswerOption(label: String, isSelected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // The surrounding card has tonal elevation. Options use the exact surface colors.
    CompositionLocalProvider(LocalTonalElevationEnabled provides false) {
        OutlinedButton(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .semantics { selected = isSelected },
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(if (isSelected) 2.dp else 1.dp, colors.outline),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = if (isSelected) colors.primaryContainer else colors.surface,
                contentColor = if (isSelected) colors.onPrimaryContainer else colors.onSurface
            ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            if (isSelected) {
                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(20.dp))
            } else {
                Spacer(Modifier.width(20.dp))
            }
        }
    }
}

/* ───────────────────────────── Home Screen ───────────────────────────── */

@Composable
private fun HomeFreeTextComposer(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    exitEnabled: Boolean = enabled,
    speechEnabled: Boolean,
    speechRecording: Boolean,
    speechTranscribing: Boolean,
    onToggleSpeech: (() -> Unit)?,
    onSend: () -> Unit,
    onExit: () -> Unit,
    speechStatusText: String?,
    speechStatusIsError: Boolean,
    exitError: String?,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val focusRequester = remember { FocusRequester() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(elevation = 8.dp, shape = CircleShape, clip = false)
                .background(
                    brush = Brush.linearGradient(
                        listOf(
                            cs.surfaceVariant.copy(alpha = 0.65f),
                            cs.surface.copy(alpha = 0.65f)
                        )
                    ),
                    shape = CircleShape
                )
                .neutralEdge(alpha = 0.14f, corner = 999.dp, stroke = 1.dp)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
                minLines = 1,
                maxLines = 5,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                colors = OutlinedTextFieldDefaults.colors(
                    cursorColor = cs.onSurface,
                    unfocusedContainerColor = Color.Transparent,
                    focusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent
                ),
                textStyle = MaterialTheme.typography.bodyMedium
            )

            if (speechEnabled && onToggleSpeech != null) {
                val tint = cs.onSurfaceVariant
                val micEnabled = (enabled || speechRecording) && !speechTranscribing

                IconButton(
                    onClick = onToggleSpeech,
                    enabled = micEnabled
                ) {
                    Crossfade(
                        targetState = speechRecording,
                        label = "mic-toggle-composer"
                    ) { rec ->
                        if (rec) {
                            Icon(
                                imageVector = Icons.Filled.Stop,
                                contentDescription = "Stop recording",
                                tint = tint
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Mic,
                                contentDescription = "Start recording",
                                tint = tint
                            )
                        }
                    }
                }
            }
        }

        if (speechStatusText != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = speechStatusText,
                style = MaterialTheme.typography.labelSmall,
                color = if (speechStatusIsError) cs.error else cs.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp)
            )
        }

        Spacer(Modifier.height(24.dp))
        SurveyNavigationButtons(
            primaryLabel = "Next",
            onPrimary = onSend,
            primaryEnabled = enabled,
            secondaryLabel = "Exit",
            onSecondary = onExit,
            secondaryEnabled = exitEnabled
        )
        if (!exitError.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(exitError, style = MaterialTheme.typography.bodyMedium, color = cs.error)
        }
    }
}

private enum class SurveyNoteAction { NEXT, EXIT }

@Composable
private fun HomeScreen(
    vmSurvey: SurveyViewModel,
    speechController: SpeechController,
    ttsController: QuestionSpeaker,
    speechEnabled: Boolean,
    microphonePermission: MicrophonePermissionState?,
    title: String,
    text: String,
    onNext: () -> Unit,
    onExit: () -> Unit,
    sessionOpen: Boolean,
    exitEnabled: Boolean,
    exitInProgress: Boolean,
    exitError: String?,
    onUpdateFreeText: (String) -> Unit
) {
    val backplate = outdoorBackplate()
    val focusManager = LocalFocusManager.current

    val surveyUuid by vmSurvey.surveyUuid.collectAsStateWithLifecycle()
    val freeText by vmSurvey.runFreeText.collectAsStateWithLifecycle()

    val isRecording by speechController.isRecording.collectAsStateWithLifecycle()
    val isCaptureActive by speechController.isCaptureActive.collectAsStateWithLifecycle()
    val isTranscribing by speechController.isTranscribing.collectAsStateWithLifecycle()
    val partialText by speechController.partialText.collectAsStateWithLifecycle()
    val speechError by speechController.errorMessage.collectAsStateWithLifecycle()

    val latestOnNext by rememberUpdatedState(onNext)
    val latestOnExit by rememberUpdatedState(onExit)
    var pendingAction by remember(surveyUuid) { mutableStateOf<SurveyNoteAction?>(null) }

    /** Monotonic deadline used by the explicit timeout watchdog below. */
    var actionDeadlineMs by remember(surveyUuid) { mutableLongStateOf(0L) }

    /** Incremented by the watchdog so the commit effect is re-evaluated at timeout. */
    var timeoutPulse by remember(surveyUuid) { mutableIntStateOf(0) }

    /** One pending voice-note commit is armed when a recording transitions to stopped. */
    var armCommit by remember(surveyUuid) { mutableStateOf(false) }

    /** Edge detector for recording state. */
    var prevRecording by remember(surveyUuid) { mutableStateOf(false) }

    /** Partial text snapshot from the beginning of the current recording cycle. */
    var partialAtRecordingStart by remember(surveyUuid) { mutableStateOf("") }

    /** True after transcription has been observed for the current stopped recording. */
    var sawTranscribingAfterStop by remember(surveyUuid) { mutableStateOf(false) }

    LaunchedEffect(isRecording) {
        if (!prevRecording && isRecording) {
            // Start a fresh recording cycle. Do not deduplicate against older recordings.
            partialAtRecordingStart = partialText.trim()
            sawTranscribingAfterStop = false
            armCommit = false
        }

        if (prevRecording && !isRecording) {
            // Recording just stopped. Wait for the transcription state/result to settle.
            armCommit = true
            sawTranscribingAfterStop = isTranscribing
        }

        prevRecording = isRecording
    }

    LaunchedEffect(isTranscribing, armCommit) {
        if (armCommit && isTranscribing) {
            sawTranscribingAfterStop = true
        }
    }

    /**
     * Real timeout watchdog.
     *
     * Merely comparing elapsedRealtime() inside another LaunchedEffect is not
     * sufficient because no recomposition is guaranteed to happen at the
     * deadline. This coroutine explicitly sleeps until the deadline and then
     * bumps timeoutPulse to force re-evaluation.
     */
    LaunchedEffect(pendingAction, actionDeadlineMs) {
        if (pendingAction == null || actionDeadlineMs <= 0L) {
            return@LaunchedEffect
        }

        val remainingMs =
            (actionDeadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

        if (remainingMs > 0L) {
            delay(remainingMs)
        }

        if (pendingAction != null) {
            timeoutPulse += 1
        }
    }

    /** Settle the voice note before advancing or taking the exit snapshot. */
    LaunchedEffect(
        pendingAction,
        actionDeadlineMs,
        timeoutPulse,
        armCommit,
        isRecording,
        isTranscribing,
        partialText,
        freeText,
        partialAtRecordingStart,
        sawTranscribingAfterStop
    ) {
        if (pendingAction == null && !armCommit) {
            return@LaunchedEffect
        }

        val now = SystemClock.elapsedRealtime()
        val timedOut =
            pendingAction != null &&
                    actionDeadlineMs > 0L &&
                    now >= actionDeadlineMs

        if (isTranscribing || speechController.isTranscribing.value ||
            (speechController.isRecording.value && !timedOut)
        ) {
            return@LaunchedEffect
        }

        val utterance = partialText.trim()
        val transcriptChanged = utterance != partialAtRecordingStart

        if (
            armCommit &&
            !timedOut &&
            !sawTranscribingAfterStop &&
            !transcriptChanged
        ) {
            /*
             * Some controllers have a small state gap between recording=false
             * and transcribing=true. Give that transition a short grace period.
             * Any state change in the keys above cancels this effect and restarts
             * it with fresh values.
             */
            delay(HOME_TRANSCRIPTION_SETTLE_GRACE_MS)
        }

        // A stop may have started since the last collected state or during the grace period.
        if (speechController.isTranscribing.value ||
            (speechController.isRecording.value && !timedOut)
        ) return@LaunchedEffect

        if (armCommit) {
            val settledUtterance = speechController.partialText.value.trim()
            val captured = speechController.recordingPrompt
            val ownsNote = captured == null ||
                (captured.kind == RecordingPrompt.Kind.SURVEY_NOTE && captured.surveyId == vmSurvey.surveyUuid.value)
            if (ownsNote && settledUtterance.isNotBlank()) {
                val merged = mergeFreeTextDraft(
                    existing = vmSurvey.runFreeText.value,
                    utterance = settledUtterance
                )
                vmSurvey.setRunFreeText(merged)
            }

            armCommit = false
            sawTranscribingAfterStop = false
        }

        val action = pendingAction
        if (action != null) {
            pendingAction = null
            actionDeadlineMs = 0L
            when (action) {
                SurveyNoteAction.NEXT -> latestOnNext()
                SurveyNoteAction.EXIT -> latestOnExit()
            }
        }
    }

    fun settleVoiceAndThen(action: SurveyNoteAction) {
        if (pendingAction != null || speechController.isTranscribing.value || vmSurvey.navigationLocked()) return
        if (speechController.isRecording.value) {
            if (!prevRecording) partialAtRecordingStart = speechController.partialText.value.trim()
            armCommit = true
        }
        pendingAction = action
        actionDeadlineMs = SystemClock.elapsedRealtime() + HOME_ACTION_TIMEOUT_MS
        runCatching { speechController.stopRecording() }
        focusManager.clearFocus(force = true)
    }

    val speechStatusIsError = !speechError.isNullOrBlank()
    val speechStatusText: String? = when {
        speechStatusIsError -> speechError

        exitInProgress -> "Saving survey…"

        pendingAction != null -> {
            val live = partialText.trim()
            if (live.isNotBlank()) {
                "Finalizing… $live"
            } else {
                "Finalizing voice note…"
            }
        }

        isRecording || isTranscribing -> {
            val live = partialText.trim()
            if (live.isNotBlank()) {
                live
            } else if (isRecording && isCaptureActive) {
                "(listening…)"
            } else if (isRecording) {
                "Starting microphone…"
            } else {
                "Transcribing…"
            }
        }

        else -> null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .background(backplate)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .wrapContentWidth()
                .neonEdgeThin()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge
                )

                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                MicrophonePermissionNotice(microphonePermission)
                HomeFreeTextComposer(
                    value = freeText,
                    onValueChange = onUpdateFreeText,
                    enabled = pendingAction == null && sessionOpen,
                    exitEnabled = pendingAction == null && exitEnabled,
                    speechEnabled = speechEnabled && microphonePermission?.granted != false,
                    speechRecording = isRecording,
                    speechTranscribing = isTranscribing,
                    onToggleSpeech = if (speechEnabled) {
                        toggle@{
                            if (speechController.isRecording.value) {
                                speechController.stopRecording()
                            } else {
                                if (microphonePermission?.refresh() == false) return@toggle
                                val promptText = text.ifBlank { title }
                                if (promptText.isNotBlank()) {
                                    val prompt = RecordingPrompt(
                                        vmSurvey.surveyUuid.value, HOME_FREE_TEXT_QID,
                                        RecordingPrompt.Kind.SURVEY_NOTE, promptText,
                                    )
                                    toggleSpeechRecordingWithTtsInterlock(speechController, ttsController, prompt)
                                }
                            }
                        }
                    } else {
                        null
                    },
                    onSend = {
                        if (sessionOpen) settleVoiceAndThen(SurveyNoteAction.NEXT)
                    },
                    speechStatusText = speechStatusText,
                    speechStatusIsError = speechStatusIsError,
                    exitError = exitError,
                    onExit = {
                        if (exitEnabled) {
                            if (sessionOpen) settleVoiceAndThen(SurveyNoteAction.EXIT) else onExit()
                        }
                    }
                )
            }
        }
    }
}

/** Survey Note fallback deadline for settling outside active transcription. */
private const val HOME_ACTION_TIMEOUT_MS: Long = 8_000L

/** Small grace period for recording=false -> transcribing=true state transitions. */
private const val HOME_TRANSCRIPTION_SETTLE_GRACE_MS: Long = 350L

/** Merge an utterance into the existing draft with a stable newline separator. */
private fun mergeFreeTextDraft(existing: String, utterance: String): String {
    val a = existing.trimEnd()
    val b = utterance.trim()
    if (b.isBlank()) return a
    if (a.isBlank()) return b
    return if (a.endsWith("\n")) a + b else "$a\n$b"
}

/* ───────────────────────────── Config UI Helpers ───────────────────────────── */
/* (The rest is kept as-is from your original file; do not omit.) */

/**
 * Human-friendly overrides for specific config file stems (filename without
 * extension, lowercased). Takes priority over the generic derivation rules
 * below. Add entries here when a config's auto-generated label (e.g. "Config
 * 10", "Sw 10") isn't the name we want shown in the picker.
 */
private val KNOWN_CONFIG_LABELS: Map<String, String> = mapOf(
    "survey_config10" to "English",
    "survey_config_sw_10" to "Swahili",
)

/**
 * Build a config option for the selection screen, preferring the YAML's own
 * top-level `title:` field (when present and non-blank) over the
 * filename-derived label.
 */
private fun configOptionFromAsset(
    assetManager: AssetManager,
    path: String,
    fileName: String
): ConfigOptionUi {
    val base = configOptionFromFileName(fileName = fileName).copy(id = path)

    val yamlTitle = runCatching {
        val raw = assetManager.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
        SurveyConfigLoader.fromString(text = raw, fileNameHint = fileName).title
    }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    return if (yamlTitle != null) base.copy(label = yamlTitle) else base
}

private fun configOptionFromFileName(fileName: String): ConfigOptionUi {
    val stem = fileName.replace(Regex("""(?i)\.ya?ml$"""), "")
    val lower = stem.lowercase(Locale.US)

    val isDemo = "demo" in lower
    val isFull = "full" in lower
    val isFaw = ("faw" in lower) || ("fall_armyworm" in lower) || ("armyworm" in lower)

    val configNumber = Regex("""(?:^|_)survey_config(\d+)(?:_|$)""")
        .find(lower)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()

    val baseLabel = when {
        KNOWN_CONFIG_LABELS.containsKey(lower) -> KNOWN_CONFIG_LABELS.getValue(lower)
        isDemo -> "Demo config"
        isFull -> "Full config"
        configNumber != null -> "Config $configNumber"
        else -> prettyNameFromFileStem(stem)
    }

    val label = if (isFaw && !baseLabel.contains("FAW")) {
        "$baseLabel — FAW"
    } else {
        baseLabel
    }

    val pretty = prettyNameFromFileStem(stem)
    val description = buildString {
        if (isFaw) append("FAW survey configuration. ") else append("Survey configuration. ")
        if (pretty.isNotBlank()) append("“$pretty”. ")
        append("Loaded from $fileName.")
    }

    return ConfigOptionUi(
        id = fileName,
        label = label,
        description = description
    )
}

private fun prettyNameFromFileStem(stem: String): String {
    val tokens = stem
        .replace('-', '_')
        .split('_')
        .filter { it.isNotBlank() }
        .filterNot { t ->
            val x = t.lowercase(Locale.US)
            x == "survey" ||
                    x == "config" ||
                    x == "configs" ||
                    x == "followup" ||
                    x == "followups" ||
                    x == "fu"
        }

    if (tokens.isEmpty()) return stem

    return tokens.joinToString(" ") { token ->
        token.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase() else ch.toString()
        }
    }
}

private fun listAssetYamlConfigs(assetManager: AssetManager): List<String> {
    val roots = listOf("", "configs", "surveys")
    val out = linkedSetOf<String>()
    val visitedDirs = hashSetOf<String>()

    fun walk(dir: String, depth: Int) {
        if (depth > 2 || !visitedDirs.add(dir)) {
            return
        }

        val items = runCatching {
            assetManager.list(dir)
        }.getOrNull() ?: return

        for (name in items) {
            val path = if (dir.isBlank()) name else "$dir/$name"

            if (
                name.endsWith(".yaml", ignoreCase = true) ||
                name.endsWith(".yml", ignoreCase = true)
            ) {
                out += path
                continue
            }

            // AssetManager.list() does not clearly distinguish files from directories.
            walk(path, depth + 1)
        }
    }

    roots.forEach { root ->
        walk(root, 0)
    }

    return out.toList()
}

/* ───────────────────────────── Config Details Resolver ───────────────────────────── */

private suspend fun resolveConfigDetailsFromAssets(
    context: Context,
    configId: String
): ScreenConfigDetails = withContext(Dispatchers.IO) {
    val base = configId.trim().trimStart('/')

    val hasExt =
        base.endsWith(".yaml", ignoreCase = true) ||
                base.endsWith(".yml", ignoreCase = true)

    val candidates = buildList {
        add(base)

        if (!hasExt) {
            add("$base.yaml")
            add("$base.yml")
        }

        if (!base.startsWith("configs/")) {
            add("configs/$base")
            if (!hasExt) {
                add("configs/$base.yaml")
                add("configs/$base.yml")
            }
        }

        if (!base.startsWith("surveys/")) {
            add("surveys/$base")
            if (!hasExt) {
                add("surveys/$base.yaml")
                add("surveys/$base.yml")
            }
        }
    }.distinct()

    val (assetName, yamlText) =
        readFirstAssetText(context.assets, candidates)

    val parsedResult = runCatching {
        SurveyConfigLoader.fromString(
            text = yamlText,
            fileNameHint = assetName
        )
    }

    val parsed = parsedResult.getOrNull()
    val meta = parsed?.let(::buildConfigDetailsMeta).orEmpty()

    val summary = if (parsed != null) {
        buildConfigDetailsSummary(
            assetName = assetName,
            config = parsed
        )
    } else {
        val message =
            parsedResult.exceptionOrNull()?.message
                ?.lineSequence()
                ?.firstOrNull()
                ?.take(180)
                .orEmpty()

        if (message.isBlank()) {
            "Loaded from assets: $assetName"
        } else {
            "Loaded from assets: $assetName — metadata parse failed: $message"
        }
    }

    ScreenConfigDetails(
        title = assetName,
        summary = summary,
        longText = yamlText,
        meta = meta
    )
}

private fun buildConfigDetailsMeta(
    config: SurveyConfig
): Map<String, String> = buildMap {
    config.modelDefaults.modelName
        ?.takeIf { it.isNotBlank() }
        ?.let { put("model_name", it) }

    config.modelDefaults.defaultFileName
        ?.takeIf { it.isNotBlank() }
        ?.let { put("default_file_name", it) }

    config.slm.accelerator
        ?.takeIf { it.isNotBlank() }
        ?.let { put("accelerator", it) }

    config.slm.maxTokens
        ?.let { put("max_tokens", it.toString()) }

    config.slm.topK
        ?.let { put("top_k", it.toString()) }

    config.slm.topP
        ?.let { put("top_p", it.toString()) }

    config.slm.temperature
        ?.let { put("temperature", it.toString()) }

    config.slm.followupOutputMode
        ?.takeIf { it.isNotBlank() }
        ?.let { put("followup_output_mode", it) }

    config.whisper.assetModelPath
        ?.takeIf { it.isNotBlank() }
        ?.let { put("whisper_model", it) }

    config.whisper.language
        ?.takeIf { it.isNotBlank() }
        ?.let { put("whisper_language", it) }
}

private fun buildConfigDetailsSummary(
    assetName: String,
    config: SurveyConfig
): String = buildString {
    val model =
        config.modelDefaults.modelName
            ?.takeIf { it.isNotBlank() }
            ?: config.modelDefaults.defaultFileName
                ?.takeIf { it.isNotBlank() }

    model?.let {
        append("model=$it  ")
    }

    config.slm.accelerator
        ?.takeIf { it.isNotBlank() }
        ?.let {
            append("accel=$it  ")
        }

    config.slm.maxTokens?.let {
        append("maxTokens=$it  ")
    }

    config.slm.topK?.let {
        append("topK=$it  ")
    }

    config.slm.topP?.let {
        append("topP=$it  ")
    }

    config.slm.temperature?.let {
        append("temp=$it")
    }

    if (isBlank()) {
        append("Loaded from assets: $assetName")
    }
}.trim()

private fun readFirstAssetText(
    assets: AssetManager,
    candidates: List<String>
): Pair<String, String> {
    var lastError: Exception? = null

    for (name in candidates) {
        try {
            val text = assets.open(name)
                .bufferedReader(Charsets.UTF_8)
                .use { reader ->
                    reader.readText()
                }

            return name to text
        } catch (e: Exception) {
            lastError = e
        }
    }

    throw IllegalArgumentException(
        "Config asset not found. Tried: ${candidates.joinToString()}",
        lastError
    )
}

/* ───────────────────────────── Placeholder Screen ───────────────────────────── */

@Composable
private fun PlaceholderScreen(
    title: String,
    subtitle: String
) {
    val backplate = outdoorBackplate()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .background(backplate)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            modifier = Modifier
                .wrapContentWidth()
                .neonEdgeThin()
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(text = title, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
