package com.negi.survey.whisper

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import com.whispercpp.whisper.WhisperCpuConfig
import org.json.JSONObject
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Direct real-device smoke test for the bundled Whisper model.
 *
 * This test intentionally does not start MainActivity, AppViewModel,
 * HeavyInitializer, LiteRT-LM, or any survey UI.
 */
@RunWith(AndroidJUnit4::class)
class WhisperEngineInstrumentationTest {

    private val context =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

    private val testContext =
        InstrumentationRegistry.getInstrumentation().context

    private var fixtureFile: File? = null

    @Test
    fun bundledSmallModelTranscribesEnglishFixture() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val model = args.getString("whisperModel") ?: MODEL_ASSET_PATH
        val language = args.getString("whisperLanguage") ?: "en"
        val printTimestamp = args.getString("whisperPrintTimestamp")?.toBooleanStrict() ?: false
        val translate = args.getString("whisperTranslate")?.toBooleanStrict() ?: false
        val repetitions = args.getString("whisperRepetitions")?.toInt() ?: 1
        val warmups = args.getString("whisperWarmups")?.toInt() ?: 0
        require(repetitions in 1..10 && warmups in 0..3)
        val fixture = args.getString("whisperFixtureFile")?.let {
            require(File(it).name == it) { "Fixture must be a file in target filesDir" }
            File(context.filesDir, it).also { file -> require(file.isFile) }
        } ?: copyFixtureToCache()

        for (iteration in 0 until warmups + repetitions) {
            WhisperEngine.release()
            val beforePss = pssKb()
            val initStart = SystemClock.elapsedRealtime()
            val init = WhisperEngine.ensureInitializedFromAsset(context, model)
            val initMs = SystemClock.elapsedRealtime() - initStart
            assertTrue("Whisper model initialization failed: ${init.exceptionOrNull()}", init.isSuccess)
            assertTrue(WhisperEngine.isInitializedForAsset(model))
            val loadedPss = pssKb()
            val start = SystemClock.elapsedRealtime()
            val transcription = WhisperEngine.transcribeWaveFile(
                file = fixture, lang = language, translate = translate, printTimestamp = printTimestamp,
                targetSampleRate = 16_000,
            )
            val transcribeMs = SystemClock.elapsedRealtime() - start
            assertTrue("Whisper transcription failed: ${transcription.exceptionOrNull()}", transcription.isSuccess)
            val text = transcription.getOrThrow()
            assertFalse("Whisper returned a blank transcription", text.isBlank())
            if (printTimestamp) {
                assertTrue("Timestamp-requesting callers must receive formatted segment times",
                    Regex("""\[\d{2}:\d{2}:\d{2}\.\d{3} - \d{2}:\d{2}:\d{2}\.\d{3}\]""").containsMatchIn(text))
            }
            val transcribedPss = pssKb()
            val nativeBytes = Debug.getNativeHeapAllocatedSize()
            val releaseStart = SystemClock.elapsedRealtime()
            WhisperEngine.release()
            val releaseMs = SystemClock.elapsedRealtime() - releaseStart
            assertFalse("Released model is still published", WhisperEngine.isInitializedForAsset(model))
            val record = JSONObject()
                .put("warmup", iteration < warmups)
                .put("repetition", iteration - warmups + 1)
                .put("model", model).put("language", language)
                .put("translate", translate).put("printTimestamp", printTimestamp)
                .put("threads", WhisperCpuConfig.preferredThreadCount)
                .put("initMs", initMs).put("transcribeMs", transcribeMs).put("releaseMs", releaseMs)
                .put("beforePssKb", beforePss).put("loadedPssKb", loadedPss)
                .put("transcribedPssKb", transcribedPss).put("releasedPssKb", pssKb())
                .put("nativeAllocatedBytes", nativeBytes).put("transcript", text)
            InstrumentationRegistry.getInstrumentation().sendStatus(
                0, Bundle().apply { putString("stream", "ISSUE202_ASR $record\n") },
            )
        }
    }

    private fun pssKb(): Int = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss

    @After
    fun releaseWhisperContext() {
        runBlocking {
            WhisperEngine.release()
        }
        fixtureFile?.delete()
    }

    private fun copyFixtureToCache(): File {
        val output = File.createTempFile("whisper-smoke-", ".wav", context.cacheDir)
        testContext.assets.open(FIXTURE_ASSET_PATH).use { input ->
            FileOutputStream(output).use { fileOutput ->
                input.copyTo(fileOutput)
            }
        }
        fixtureFile = output
        return output
    }

    private companion object {
        const val MODEL_ASSET_PATH = "models/ggml-small-q5_1.bin"

        // Copied from whisper.cpp/samples/jfk.wav; the submodule is MIT licensed.
        const val FIXTURE_ASSET_PATH = "whisper/jfk.wav"
    }
}
