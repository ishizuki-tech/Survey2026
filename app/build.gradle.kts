// file: app/build.gradle.kts
import com.android.build.api.dsl.ApplicationExtension
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.gradle.api.GradleException
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.Exec
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)

    // AGP 9+ uses built-in Kotlin for Android projects.
    // Do not apply org.jetbrains.kotlin.android here.
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/* ============================================================================
 * Shared helpers
 * ========================================================================== */

// UTC keeps the packaged test label independent of the builder's local timezone.
// A configuration input makes the label update even with Gradle configuration caching.
abstract class UiTestBuildDate : ValueSource<String, ValueSourceParameters.None> {
    override fun obtain(): String =
        LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("uu-MM-dd", Locale.ROOT))
}

/** True when running under CI. */
val isCi: Boolean =
    System.getenv("CI")?.equals("true", ignoreCase = true) == true

/** Load optional repository-local Gradle properties. */
val gradleLocalProps: Properties = Properties().apply {
    val file = rootProject.file("gradle.properties.local")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

/** Load Android local.properties. */
val localProps: Properties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

/**
 * Resolve a property in this order:
 * 1. Gradle property
 * 2. gradle.properties.local
 * 3. local.properties
 * 4. default
 */
fun prop(name: String, default: String = ""): String {
    providers.gradleProperty(name).orNull
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { return it }

    gradleLocalProps.getProperty(name)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { return it }

    localProps.getProperty(name)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { return it }

    return default
}

/**
 * Parses an explicit Gradle boolean instead of inferring policy from a build variant.
 *
 * An invalid value must fail configuration: silently treating a typo as false could
 * accidentally ship an APK with the wrong diagnostic-content policy.
 */
fun requiredBooleanProperty(name: String, default: Boolean = false): Boolean {
    val value = providers.gradleProperty(name).orNull?.trim().orEmpty()
    if (value.isEmpty()) return default
    return when {
        value.equals("true", ignoreCase = true) -> true
        value.equals("false", ignoreCase = true) -> false
        else -> throw GradleException("$name must be either true or false when set; was '$value'.")
    }
}

/** Return the first non-blank property from the supplied names. */
fun propAny(vararg names: String, default: String = ""): String {
    for (name in names) {
        val value = prop(name).trim()
        if (value.isNotEmpty()) return value
    }
    return default
}

/**
 * Resolve from Gradle/local properties first, then environment variables.
 *
 * Do not log the returned value because it may contain a secret.
 */
fun propOrEnv(
    propertyNames: List<String>,
    environmentNames: List<String>,
    default: String = "",
): String {
    for (name in propertyNames) {
        val value = prop(name).trim()
        if (value.isNotEmpty()) return value
    }

    for (name in environmentNames) {
        val value = System.getenv(name)?.trim().orEmpty()
        if (value.isNotEmpty()) return value
    }

    return default
}

/** Escape a Java string literal used by BuildConfig. */
fun quote(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

private data class EncryptedHfTokenMaterial(
    val ciphertextB64: String,
    val nonceB64: String,
    val keyPartAB64: String,
    val keyPartBB64: String,
)

/** Encrypt a token for APK transport without retaining plaintext in BuildConfig. */
private fun encryptHfToken(plaintext: String): EncryptedHfTokenMaterial {
    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().encoded
    val keyPartA = ByteArray(key.size).also(SecureRandom()::nextBytes)
    val keyPartB = ByteArray(key.size) { index -> (key[index].toInt() xor keyPartA[index].toInt()).toByte() }
    val nonce = ByteArray(12).also(SecureRandom()::nextBytes)
    val plaintextBytes = plaintext.toByteArray(Charsets.UTF_8)

    return try {
        val ciphertext = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            doFinal(plaintextBytes)
        }
        EncryptedHfTokenMaterial(
            ciphertextB64 = Base64.getEncoder().encodeToString(ciphertext),
            nonceB64 = Base64.getEncoder().encodeToString(nonce),
            keyPartAB64 = Base64.getEncoder().encodeToString(keyPartA),
            keyPartBB64 = Base64.getEncoder().encodeToString(keyPartB),
        )
    } finally {
        plaintextBytes.fill(0)
        key.fill(0)
        keyPartA.fill(0)
        keyPartB.fill(0)
        nonce.fill(0)
    }
}

/** Keep versionName predictable and Android-safe. */
fun sanitizeVersionName(raw: String): String =
    raw.trim()
        .replace("\\s+".toRegex(), "")
        .take(64)

/** Resolve versionName from Gradle property, CI environment, or fallback. */
fun resolveVersionName(): String {
    val fromGradle =
        providers.gradleProperty("app.versionName").orNull?.trim()
    val fromEnv =
        System.getenv("CI_APP_VERSION_NAME")?.trim()
    val fromLocal =
        prop("app.versionName").trim()

    val raw = when {
        !fromGradle.isNullOrBlank() -> fromGradle
        !fromEnv.isNullOrBlank() -> fromEnv
        fromLocal.isNotBlank() -> fromLocal
        else -> "0.0.1"
    }

    return sanitizeVersionName(raw)
}

/** Resolve versionCode from Gradle property, CI environment, or fallback. */
fun resolveVersionCode(): Int {
    val fromGradle =
        providers.gradleProperty("app.versionCode").orNull?.toIntOrNull()
    val fromEnv =
        System.getenv("CI_VERSION_CODE")?.toIntOrNull()
    val fromRunNumber =
        System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()

    return fromGradle ?: fromEnv ?: fromRunNumber ?: 1
}

/** Human-readable build timestamp, captured once when Gradle configures this build. */
fun buildTimestampNow(): String =
    OffsetDateTime.now()
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm xxx"))

/** Resolve a short (7-char) git commit SHA from CI env, or `git rev-parse` as a fallback. */
fun resolveGitCommitSha(): String {
    val fromEnv =
        System.getenv("GITHUB_SHA")?.trim()

    if (!fromEnv.isNullOrBlank()) {
        return fromEnv.take(7)
    }

    return runCatching {
        val process =
            ProcessBuilder(
                "git",
                "rev-parse",
                "--short=7",
                "HEAD",
            )
                .directory(rootProject.projectDir)
                .redirectErrorStream(true)
                .start()

        val output =
            process.inputStream
                .bufferedReader()
                .readText()
                .trim()

        process.waitFor()

        output.takeIf { it.isNotBlank() }
    }.getOrNull() ?: "unknown"
}

/* ============================================================================
 * Setup tasks
 * ========================================================================== */

/** Parse submodule paths from .gitmodules. */
fun parseGitmodulesSubmodulePaths(gitmodules: File): List<String> {
    if (!gitmodules.exists()) return emptyList()

    val pathPattern = Regex("^path\\s*=\\s*(.+)$")

    return gitmodules.readLines()
        .mapNotNull { line ->
            pathPattern.find(line.trim())
                ?.groupValues
                ?.getOrNull(1)
                ?.trim()
        }
        .filter { it.isNotBlank() }
        .distinct()
}

/** True when a submodule directory exists and contains files. */
fun looksInitialized(dir: File): Boolean =
    dir.exists() &&
            dir.isDirectory &&
            (dir.listFiles()?.isNotEmpty() == true)

tasks.register<Exec>("checkSubmodule") {
    description = "Initialize missing Git submodules recursively"
    group = "setup"

    val gitmodules = rootProject.file(".gitmodules")

    // Prefer .gitmodules as the source of truth.
    val candidatePaths =
        parseGitmodulesSubmodulePaths(gitmodules)
            .ifEmpty { listOf("whisper.cpp") }

    fun missingPaths(): List<String> =
        candidatePaths.filterNot { path ->
            looksInitialized(rootProject.file(path))
        }

    val stdout = ByteArrayOutputStream()
    val stderr = ByteArrayOutputStream()

    onlyIf {
        val missing = missingPaths()

        if (missing.isNotEmpty()) {
            logger.lifecycle(
                "Submodules missing -> running git submodule update --init --recursive"
            )
            logger.lifecycle(
                "Missing: ${missing.joinToString(", ")}"
            )
        }

        missing.isNotEmpty()
    }

    workingDir = rootProject.projectDir

    commandLine(
        "git",
        "submodule",
        "update",
        "--init",
        "--recursive",
    )

    environment("GIT_TERMINAL_PROMPT", "0")

    isIgnoreExitValue = true
    standardOutput = stdout
    errorOutput = stderr

    doLast {
        val outText = stdout.toString().trim()
        val errText = stderr.toString().trim()

        if (outText.isNotEmpty()) {
            logger.lifecycle(outText)
        }

        if (errText.isNotEmpty()) {
            logger.warn(errText)
        }

        val exitCode =
            executionResult.orNull?.exitValue ?: 0

        if (exitCode != 0) {
            val message =
                "Submodule initialization failed (exit=$exitCode)."

            if (isCi) {
                throw GradleException(
                    "$message See logs above."
                )
            }

            logger.warn(
                "$message Continuing locally."
            )
            return@doLast
        }

        val remaining = missingPaths()

        if (remaining.isNotEmpty()) {
            val message =
                "Submodule initialization completed, but some submodules are still missing: " +
                        remaining.joinToString(", ")

            if (isCi) {
                throw GradleException(message)
            }

            logger.warn(message)
        } else {
            logger.lifecycle(
                "Submodule check completed."
            )
        }
    }
}

tasks.register<Exec>("downloadModel") {
    description = "Download required local model files"
    group = "setup"

    val scriptInModule = file("download_models.sh")
    val scriptInRoot = rootProject.file("download_models.sh")

    val script = when {
        scriptInModule.exists() -> scriptInModule
        scriptInRoot.exists() -> scriptInRoot
        else -> scriptInModule
    }

    val stdout = ByteArrayOutputStream()
    val stderr = ByteArrayOutputStream()

    val skipByProperty =
        prop("skipModelDownload", "false")
            .equals("true", ignoreCase = true)

    val skipByEnvironment =
        System.getenv("SKIP_MODEL_DOWNLOAD")
            ?.trim() == "1"

    onlyIf {
        when {
            skipByProperty || skipByEnvironment -> {
                logger.lifecycle(
                    "Model download skipped."
                )
                false
            }

            !script.exists() -> {
                logger.warn(
                    "download_models.sh not found in app/ or repository root. " +
                            "Skipping model download."
                )
                false
            }

            else -> true
        }
    }

    doFirst {
        if (!script.canExecute()) {
            script.setExecutable(true)
        }

        val hfToken = propOrEnv(
            propertyNames = listOf("hf.token"),
            environmentNames = listOf("HF_TOKEN"),
        )

        if (hfToken.isNotBlank()) {
            environment(
                "HF_TOKEN",
                hfToken,
            )
        }
    }

    workingDir = script.parentFile
    commandLine(
        "bash",
        script.absolutePath,
    )

    isIgnoreExitValue = true
    standardOutput = stdout
    errorOutput = stderr

    doLast {
        val outText = stdout.toString().trim()
        val errText = stderr.toString().trim()

        if (outText.isNotEmpty()) {
            logger.lifecycle(outText)
        }

        if (errText.isNotEmpty()) {
            logger.warn(errText)
        }

        val exitCode =
            executionResult.orNull?.exitValue ?: 0

        if (exitCode != 0) {
            throw GradleException(
                "Model download failed (exit=$exitCode). See logs above."
            )
        }

        logger.lifecycle(
            "Model download task finished."
        )
    }
}

tasks.register<Exec>("verifySwahiliAsrModel") {
    description = "Verify the exact CV14 Swahili Whisper model before APK packaging"
    group = "verification"
    dependsOn("downloadModel")
    workingDir = projectDir
    commandLine("bash", file("verify_swahili_asr_model.sh").absolutePath)
}

tasks.named("preBuild").configure {
    dependsOn(
        "checkSubmodule",
        "verifySwahiliAsrModel",
    )
}

/* ============================================================================
 * Kotlin
 * ========================================================================== */

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

/* ============================================================================
 * Android
 * ========================================================================== */

extensions.configure<ApplicationExtension> {
    val appId =
        prop(
            "appId",
            "com.negi.survey",
        )
    val localBuild =
        providers.gradleProperty("localBuild").orNull.equals("true", ignoreCase = true)
    // Dedicated, package-isolated target for Issue #86 Android instrumentation only. It is
    // intentionally independent from localBuild so it cannot replace either existing package.
    val issue86Instrumentation =
        providers.gradleProperty("issue86Instrumentation").orNull.equals("true", ignoreCase = true)
    val issue86ApplicationId = "com.negi.survey.issue86.it"
    val issue86TestApplicationId = "com.negi.survey.issue86.it.test"
    // Opt-in package for the side-by-side Issue #157 D+A comparison.
    val issue157Da = requiredBooleanProperty("issue157Da")
    require(!issue157Da || (!localBuild && !issue86Instrumentation)) {
        "issue157Da cannot be combined with localBuild or issue86Instrumentation."
    }
    val isolatedBuild = localBuild || issue86Instrumentation || issue157Da
    val disableGitHubUploads = issue86Instrumentation || issue157Da
    // This is deliberately independent from build type, CI, upload routing, signing, and secrets.
    // Full diagnostics remain the default unless a real Production APK explicitly opts in.
    val diagnosticsProduction = requiredBooleanProperty("diagnostics.production")
    val applicationIdForBuild =
        when {
            issue157Da -> "com.negi.survey.da"
            issue86Instrumentation -> issue86ApplicationId
            localBuild -> "com.negi.survey.local"
            else -> appId
        }
    val appLabelResource = when {
        issue157Da -> "@string/app_name_da"
        isolatedBuild -> "@string/app_name_local"
        else -> "@string/app_name"
    }

    /* ------------------------------------------------------------------------
     * GitHub configuration
     * ---------------------------------------------------------------------- */

    val ghOwner = propOrEnv(
        propertyNames =
            listOf(
                "github.owner",
                "gh.owner",
            ),
        environmentNames =
            listOf("GH_OWNER"),
        default = if (localBuild) "ishizuki-tech" else "",
    )

    val ghRepo = propOrEnv(
        propertyNames =
            listOf(
                "github.repo",
                "gh.repo",
            ),
        environmentNames =
            listOf("GH_REPO"),
        default = if (localBuild) "SurveyExports-Dev" else "SurveyExports",
    )

    val ghBranch = propOrEnv(
        propertyNames =
            listOf(
                "github.branch",
                "gh.branch",
            ),
        environmentNames =
            listOf("GH_BRANCH"),
        default = "main",
    )

    val ghPathPrefix = propOrEnv(
        propertyNames =
            listOf(
                "github.pathPrefix",
                "gh.pathPrefix",
            ),
        environmentNames =
            listOf("GH_PATH_PREFIX"),
    )

    val ghToken = propOrEnv(
        propertyNames =
            listOf(
                "github.token",
                "gh.token",
            ),
        environmentNames =
            listOf("GH_TOKEN"),
    )
    // Apply isolation after property/environment resolution so neither can enable routing.
    val effectiveGhOwner = if (disableGitHubUploads) "" else ghOwner
    val effectiveGhRepo = if (disableGitHubUploads) "" else ghRepo
    val effectiveGhBranch = if (disableGitHubUploads) "" else ghBranch
    val effectiveGhPathPrefix = if (disableGitHubUploads) "" else ghPathPrefix
    val effectiveGhToken = if (disableGitHubUploads) "" else ghToken

    /* ------------------------------------------------------------------------
     * Hugging Face configuration
     * ---------------------------------------------------------------------- */

    val hfToken = propOrEnv(
        propertyNames =
            listOf("hf.token"),
        environmentNames =
            listOf("HF_TOKEN"),
    )

    /* ------------------------------------------------------------------------
     * Supabase configuration
     * ---------------------------------------------------------------------- */

    val supabaseUrl = propOrEnv(
        propertyNames =
            listOf("supabase.url"),
        environmentNames =
            listOf("SUPABASE_URL"),
    )

    val supabaseAnonKey = propOrEnv(
        propertyNames =
            listOf("supabase.anonKey"),
        environmentNames =
            listOf("SUPABASE_ANON_KEY"),
    )

    val supabaseLogBucket = propOrEnv(
        propertyNames =
            listOf("supabase.logBucket"),
        environmentNames =
            listOf("SUPABASE_LOG_BUCKET"),
        default = "logs",
    )

    val supabaseLogPrefix = propOrEnv(
        propertyNames =
            listOf("supabase.logPrefix"),
        environmentNames =
            listOf("SUPABASE_LOG_PREFIX"),
        default = "surveyapp",
    )

    /* ------------------------------------------------------------------------
     * Secret embedding policy
     * ---------------------------------------------------------------------- */

    // Debug builds may embed development credentials when explicitly enabled.
    val embedDebugSecrets =
        !issue157Da && prop(
            "debug.embedSecrets",
            "true",
        ).equals(
            "true",
            ignoreCase = true,
        )

    // Internal release builds may embed GitHub and HF credentials only when explicitly enabled.
    val allowReleaseSecrets =
        !issue157Da && prop(
            "release.allowSecrets",
            "false",
        ).equals(
            "true",
            ignoreCase = true,
        )

    val encryptedHfToken =
        if ((embedDebugSecrets || allowReleaseSecrets) && hfToken.isNotBlank()) {
            encryptHfToken(hfToken)
        } else {
            null
        }

    namespace = appId
    compileSdk = 37

    defaultConfig {
        applicationId = applicationIdForBuild
        if (issue86Instrumentation) {
            testApplicationId = issue86TestApplicationId
        }
        manifestPlaceholders["appLabel"] = appLabelResource
        manifestPlaceholders["appIcon"] = "@mipmap/ic_launcher"
        manifestPlaceholders["allowAppBackup"] = (!issue157Da).toString()
        buildConfigField("boolean", "ISSUE157_DA", issue157Da.toString())
        minSdk = 26
        targetSdk = 36

        val resolvedVersionName =
            resolveVersionName()

        val resolvedVersionCode =
            resolveVersionCode()

        versionName = resolvedVersionName
        versionCode = resolvedVersionCode

        buildConfigField(
            "String",
            "DISPLAY_VERSION",
            quote(
                "$resolvedVersionName with WhisperCpp"
            ),
        )

        buildConfigField(
            "String",
            "BUILD_TIMESTAMP",
            quote(buildTimestampNow()),
        )

        buildConfigField(
            "String",
            "GIT_COMMIT_SHA",
            quote(resolveGitCommitSha()),
        )

        buildConfigField(
            "boolean",
            "DIAGNOSTICS_PRODUCTION",
            diagnosticsProduction.toString(),
        )

        // This is intentionally true only for the dedicated Issue #86 isolated APK.  It gates
        // process-death test seams in production sources; neither production nor local builds
        // can enable them through runtime arguments or preferences.
        buildConfigField(
            "boolean",
            "ISSUE86_PROCESS_DEATH_HARNESS",
            issue86Instrumentation.toString(),
        )

        // Keep an explicit opt-out for selector-cycle regression testing.
        buildConfigField("boolean", "CROSS_SURVEY_REUSE", providers.gradleProperty("slm.crossSurveyReuse").getOrElse("true").equals("true", true).toString())

        testInstrumentationRunner =
            "androidx.test.runner.AndroidJUnitRunner"

        testInstrumentationRunnerArguments[
            "clearPackageData"
        ] = "true"

        testInstrumentationRunnerArguments[
            "useTestStorageService"
        ] = "true"

        testInstrumentationRunnerArguments[
            "numShards"
        ] = "1"
    }

    sourceSets.getByName("test").kotlin.srcDir("src/testShared/kotlin")
    sourceSets.getByName("androidTest").kotlin.srcDir("src/testShared/kotlin")

    testBuildType = "debug"

    testOptions {
        execution =
            "ANDROIDX_TEST_ORCHESTRATOR"

        animationsDisabled = true
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility =
            JavaVersion.VERSION_17

        targetCompatibility =
            JavaVersion.VERSION_17
    }

    buildTypes {
        debug {
            // Keep the default applicationId stable for MediaStore ownership.
            applicationIdSuffix = providers.gradleProperty("app.applicationIdSuffix").orNull
            if (applicationIdSuffix == ".uitest") {
                sourceSets.getByName("debug").res.srcDir("src/uiTestLauncher/res")
                val buildDate = providers.of(UiTestBuildDate::class.java) {}.get()
                manifestPlaceholders["appLabel"] = "Survey UI $buildDate"
                manifestPlaceholders["appIcon"] = "@mipmap/ic_launcher_ui_test"
            }

            buildConfigField(
                "String",
                "GH_OWNER",
                quote(effectiveGhOwner),
            )

            buildConfigField(
                "String",
                "GH_REPO",
                quote(effectiveGhRepo),
            )

            buildConfigField(
                "String",
                "GH_BRANCH",
                quote(effectiveGhBranch),
            )

            buildConfigField(
                "String",
                "GH_PATH_PREFIX",
                quote(effectiveGhPathPrefix),
            )

            buildConfigField(
                "String",
                "GH_UPLOAD_MODE",
                quote(if (isolatedBuild) "local" else "production"),
            )

            buildConfigField(
                "String",
                "GH_TOKEN",
                quote(
                    if (embedDebugSecrets && !disableGitHubUploads) {
                        effectiveGhToken
                    } else {
                        ""
                    }
                ),
            )

            buildConfigField("String", "HF_TOKEN_CIPHERTEXT_B64", quote(if (embedDebugSecrets) encryptedHfToken?.ciphertextB64.orEmpty() else ""))
            buildConfigField("String", "HF_TOKEN_NONCE_B64", quote(if (embedDebugSecrets) encryptedHfToken?.nonceB64.orEmpty() else ""))
            buildConfigField("String", "HF_TOKEN_KEY_PART_A_B64", quote(if (embedDebugSecrets) encryptedHfToken?.keyPartAB64.orEmpty() else ""))
            buildConfigField("String", "HF_TOKEN_KEY_PART_B_B64", quote(if (embedDebugSecrets) encryptedHfToken?.keyPartBB64.orEmpty() else ""))

            buildConfigField(
                "String",
                "SUPABASE_URL",
                quote(if (issue157Da) "" else supabaseUrl),
            )

            buildConfigField(
                "String",
                "SUPABASE_ANON_KEY",
                quote(if (issue157Da) "" else supabaseAnonKey),
            )

            buildConfigField(
                "String",
                "SUPABASE_LOG_BUCKET",
                quote(if (issue157Da) "" else supabaseLogBucket),
            )

            buildConfigField(
                "String",
                "SUPABASE_LOG_PATH_PREFIX",
                quote(if (issue157Da) "" else supabaseLogPrefix),
            )
        }

        release {
            isMinifyEnabled = false

            proguardFiles(
                getDefaultProguardFile(
                    "proguard-android-optimize.txt"
                ),
                "proguard-rules.pro",
            )

            buildConfigField(
                "String",
                "GH_OWNER",
                quote(effectiveGhOwner),
            )

            buildConfigField(
                "String",
                "GH_REPO",
                quote(effectiveGhRepo),
            )

            buildConfigField(
                "String",
                "GH_BRANCH",
                quote(effectiveGhBranch),
            )

            buildConfigField(
                "String",
                "GH_PATH_PREFIX",
                quote(effectiveGhPathPrefix),
            )

            buildConfigField(
                "String",
                "GH_UPLOAD_MODE",
                quote(if (isolatedBuild) "local" else "production"),
            )

            // Allow the GitHub token only for explicitly enabled internal releases.
            buildConfigField(
                "String",
                "GH_TOKEN",
                quote(
                    if (allowReleaseSecrets && !disableGitHubUploads) {
                        effectiveGhToken
                    } else {
                        ""
                    }
                ),
            )

            buildConfigField("String", "HF_TOKEN_CIPHERTEXT_B64", quote(if (allowReleaseSecrets) encryptedHfToken?.ciphertextB64.orEmpty() else ""))
            buildConfigField("String", "HF_TOKEN_NONCE_B64", quote(if (allowReleaseSecrets) encryptedHfToken?.nonceB64.orEmpty() else ""))
            buildConfigField("String", "HF_TOKEN_KEY_PART_A_B64", quote(if (allowReleaseSecrets) encryptedHfToken?.keyPartAB64.orEmpty() else ""))
            buildConfigField("String", "HF_TOKEN_KEY_PART_B_B64", quote(if (allowReleaseSecrets) encryptedHfToken?.keyPartBB64.orEmpty() else ""))

            buildConfigField(
                "String",
                "SUPABASE_URL",
                quote(if (issue157Da) "" else supabaseUrl),
            )

            buildConfigField(
                "String",
                "SUPABASE_ANON_KEY",
                quote(if (issue157Da) "" else supabaseAnonKey),
            )

            buildConfigField(
                "String",
                "SUPABASE_LOG_BUCKET",
                quote(if (issue157Da) "" else supabaseLogBucket),
            )

            buildConfigField(
                "String",
                "SUPABASE_LOG_PATH_PREFIX",
                quote(if (issue157Da) "" else supabaseLogPrefix),
            )

            // Debug signing is available only as an explicit local/CI opt-in.
            if (
                prop(
                    "release.useDebugSigning",
                    "false",
                ).equals(
                    "true",
                    ignoreCase = true,
                )
            ) {
                signingConfig =
                    signingConfigs.getByName("debug")
            }
        }
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/INDEX.LIST",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "/META-INF/LICENSE.md",
                "/META-INF/LICENSE-notice.md",
                "META-INF/*.kotlin_module",
            )
        }
    }
}

/* ============================================================================
 * Dependencies
 * ========================================================================== */

dependencies {
    implementation(
        project(":nativelib")
    )

    // Compose BOM.
    implementation(
        platform(libs.androidx.compose.bom)
    )

    androidTestImplementation(
        platform(libs.androidx.compose.bom)
    )

    // Compose.
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.foundation)
    implementation(libs.androidx.compose.foundation.layout)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.runtime.saveable)

    // Debug/preview.
    debugImplementation(
        libs.androidx.ui.tooling
    )

    debugImplementation(
        libs.androidx.ui.test.manifest
    )

    // Navigation.
    implementation(libs.nav3.runtime)
    implementation(libs.nav3.ui)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.accompanist.navigation.animation)

    // Kotlin, coroutines, serialization.
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kaml)

    // AndroidX core.
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.activity.ktx)

    // Lifecycle.
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(
        libs.androidx.lifecycle.viewmodel.navigation3.android
    )
    implementation(libs.androidx.lifecycle.process)

    // Persistence.
    implementation(libs.androidx.room.ktx)

    // WorkManager.
    implementation(libs.androidx.work.runtime.ktx)

    // Networking.
    implementation(libs.okhttp)
    implementation(libs.okhttp.dnsoverhttps)

    // Security.
    implementation(libs.androidx.security.crypto)

    // Media.
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)

    // On-device SLM: LiteRT-LM only.
    implementation(libs.litertlm)

    // Test utilities.
    androidTestImplementation(
        libs.androidx.documentfile
    )

    // JVM tests.
    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(kotlin("test"))

    // Android instrumentation tests.
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.ui.test.junit4)
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.mockk.android)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.runner)

    androidTestUtil(
        libs.androidx.test.orchestrator
    )
}

/* ============================================================================
 * Diagnostic tasks
 * ========================================================================== */

tasks.register("printAndroidTestArgs") {
    group = "verification"

    description =
        "Print resolved default instrumentation runner arguments."

    doLast {
        println(
            "=== Default Instrumentation Args ==="
        )

        val androidExt =
            project.extensions
                .getByType<ApplicationExtension>()

        val args =
            androidExt.defaultConfig
                .testInstrumentationRunnerArguments

        args.forEach { (key, value) ->
            println(
                " - $key = $value"
            )
        }

        println(
            "==================================="
        )

        println(
            "Override example: " +
                    "-Pandroid.testInstrumentationRunnerArguments.numShards=2"
        )
    }
}

tasks.register("checkSingleConnectedDevice") {
    group = "verification"

    description =
        "Fail when more than one Android device/emulator is connected."

    doLast {
        val adbCheck =
            ProcessBuilder(
                "bash",
                "-lc",
                "command -v adb >/dev/null 2>&1",
            ).start()

        adbCheck.waitFor()

        if (adbCheck.exitValue() != 0) {
            throw GradleException(
                "adb is not available on PATH. " +
                        "Install Android platform-tools or add adb to PATH."
            )
        }

        val process =
            ProcessBuilder(
                "adb",
                "devices",
            )
                .redirectErrorStream(true)
                .start()

        val output =
            process.inputStream
                .bufferedReader()
                .readText()

        process.waitFor()

        val devices =
            output.lineSequence()
                .drop(1)
                .map { it.trim() }
                .filter {
                    it.isNotEmpty() &&
                            it.contains("\tdevice")
                }
                .toList()

        println(
            "Connected devices: ${devices.size}"
        )

        devices.forEach {
            println(
                " - $it"
            )
        }

        if (devices.size > 1) {
            throw GradleException(
                "More than one device/emulator is connected. " +
                        "Keep exactly one to avoid duplicate test runs."
            )
        }
    }
}

tasks.register("printAssets") {
    group = "diagnostic"

    description =
        "Print all assets included in app/src/main/assets."

    doLast {
        val assetsDir =
            file("src/main/assets")

        if (!assetsDir.exists()) {
            println(
                "No assets directory found."
            )
            return@doLast
        }

        val assetFiles =
            assetsDir.walkTopDown()
                .filter { it.isFile }
                .toList()

        if (assetFiles.isEmpty()) {
            println(
                "Assets directory is empty."
            )
        } else {
            println(
                "Found ${assetFiles.size} asset files under: " +
                        assetsDir.absolutePath
            )

            assetFiles.forEach { assetFile ->
                println(
                    " - ${assetFile.relativeTo(assetsDir)} " +
                            "(${assetFile.length()} bytes)"
                )
            }
        }
    }
}
