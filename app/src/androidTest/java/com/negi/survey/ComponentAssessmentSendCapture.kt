package com.negi.survey

import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ResponseFormat
import com.negi.survey.slm.*
import io.mockk.*
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.*

/** Guards the actual SDK text-send boundary without replacing runtime ownership or callbacks. */
internal class ComponentAssessmentSendCapture(private val output: File, private val forward: Boolean) : AutoCloseable {
    @Volatile var approved: JsonObject? = null
    val captures = CopyOnWriteArrayList<JsonObject>()
    private val observed = CopyOnWriteArrayList<Conversation>()
    init {
        if (forward) {
            mockkObject(SLM)
            every { SLM.runInference(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
                check(arg<List<*>>(5).isEmpty() && arg<List<*>>(6).isEmpty()) { "Only text requests are approved." }
                val model = arg<Model>(0)
                val keyMethod = LiteRtLM::class.java.getDeclaredMethod("runtimeKey", Model::class.java).apply { isAccessible = true }
                val key = keyMethod.invoke(LiteRtLM, model) as String
                val field = LiteRtLM::class.java.getDeclaredField("instances").apply { isAccessible = true }
                val instance = (field.get(LiteRtLM) as Map<*, *>)[key] as LiteRtLmInstance
                approved?.takeIf { it["evalSource"] != null }?.let { expected ->
                    val effective = expected.getValue("effective").jsonObject
                    val sampler = checkNotNull(instance.conversationConfigSnapshot.samplerConfig)
                    check(sampler.topK == effective.getValue("topK").jsonPrimitive.int)
                    check(sampler.topP.toFloat() == effective.getValue("topP").jsonPrimitive.float)
                    check(sampler.temperature.toFloat() == effective.getValue("temperature").jsonPrimitive.float)
                    check(!instance.conversationConfigSnapshot.enableResponseFormat)
                }
                attach(instance.conversation)
                callOriginal()
            }
        }
    }
    fun attach(conversation: Conversation) {
        if (observed.any { it === conversation }) return
        observed += conversation
        // Instrument the existing object in place; do not copy, replace or close its native handle.
        mockkObject(conversation)
        every { conversation.sendMessageAsync(any<String>(), any<MessageCallback>(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            val expected = checkNotNull(approved) { "No validated request; SDK submission prohibited." }
            val text = arg<String>(0)
            val format = arg<ResponseFormat?>(8)
            check(arg<Map<*, *>>(2).isEmpty()) { "Unexpected SDK context." }
            check(text == expected.getValue("prompt").jsonPrimitive.content) { "SDK prompt identity mismatch." }
            check(arg<Int?>(6) == 64) { "SDK token cap mismatch." }
            check(format?.schemaOrPattern == expected.getValue("schema").takeUnless { it == JsonNull }?.toString()) { "SDK schema mismatch." }
            val record = buildJsonObject {
                expected.forEach { (k, v) -> put(k, v) }
                put("boundary", "Conversation.sendMessageAsync(String, MessageCallback, ..., ResponseFormat, ToolChoice)")
                put("sdkPromptSha256", ComponentAssessmentInputs.sha(text)); put("forwardedToNative", forward)
                put("sdkMaxOutputToken", arg<Int?>(6)?.let(::JsonPrimitive) ?: JsonNull)
                put("sdkSchema", format?.schemaOrPattern?.let(::JsonPrimitive) ?: JsonNull)
                put("nativeSamplerVerified", forward && expected["evalSource"] != null)
            }
            output.parentFile!!.mkdirs()
            FileOutputStream(output, true).use { it.write((record.toString()+"\n").toByteArray()); it.fd.sync() }
            captures += record
            if (forward) callOriginal() else Unit
        }
    }
    override fun close() {
        observed.forEach { unmockkObject(it) }
        if (forward) unmockkObject(SLM)
    }
}
