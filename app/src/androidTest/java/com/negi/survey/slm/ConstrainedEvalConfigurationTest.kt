package com.negi.survey.slm

import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ToolProvider
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Tests configuration and rejected direct entry points without constructing an Engine or a model. */
class ConstrainedEvalConfigurationTest {
    private val model = Model("unused", "/no-model")

    @Test fun direct_initializers_reject_tools_before_accessing_context_or_runtime() = runBlocking {
        val context = mockk<android.content.Context>()
        val tools = listOf<Any>(mockk<ToolProvider>())
        val before = LiteRtLM.nativeRuntimePoisonErrorOrNull()
        assertThrows(IllegalArgumentException::class.java) {
            LiteRtLM.initialize(context, model, false, false, {}, tools = tools, enableResponseFormat = true)
        }
        try {
            LiteRtLM.initializeIfNeeded(context, model, false, false, tools = tools, enableResponseFormat = true)
            fail("direct suspend initializer")
        } catch (_: IllegalArgumentException) { }
        io.mockk.verify { context wasNot io.mockk.Called }
        assertSame(before, LiteRtLM.nativeRuntimePoisonErrorOrNull())
        assertNull(LiteRtLM.generationAtSessionSafepoint(model))
    }

    @Test fun direct_send_checks_the_actual_snapshot_before_accessing_native_objects() = runBlocking {
        val tool = mockk<ToolProvider>()
        val instance = mockk<LiteRtLmInstance>()
        io.mockk.every { instance.conversationConfigSnapshot } returns
            ConversationConfig(tools = listOf(tool), enableResponseFormat = true)
        val keyMethod = LiteRtLM::class.java.getDeclaredMethod("runtimeKey", Model::class.java).apply { isAccessible = true }
        val key = keyMethod.invoke(LiteRtLM, model) as String
        val field = LiteRtLM::class.java.getDeclaredField("instances").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val instances = field.get(LiteRtLM) as MutableMap<String, LiteRtLmInstance>
        check(!instances.containsKey(key))
        val statesField = LiteRtLM::class.java.getDeclaredField("runStates").apply { isAccessible = true }
        val states = statesField.get(LiteRtLM) as Map<*, *>
        val stateBefore = states[key]
        instances[key] = instance
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        var error: String? = null
        var started = 0
        try {
            LiteRtLM.runInference(model, "same prompt", { _, _ -> }, { done.complete(Unit) },
                onError = { error = it }, onRunStarted = { started++ }, evalFormat = ExperimentalEvalFormat("{}"))
            kotlinx.coroutines.withTimeout(5_000) { done.await() }
            assertTrue(error.orEmpty().contains("cannot be combined with tools"))
            assertEquals(0, started)
            assertSame(instance, instances[key])
            assertSame(stateBefore, states[key])
            io.mockk.verify(exactly = 0) { instance.conversation; instance.engine; instance.runtimeIdentity }
        } finally {
            assertSame(instance, instances.remove(key))
        }
    }

    @Test fun actual_conversation_config_equality_includes_enablement_and_keeps_schema_request_scoped() {
        val method = LiteRtLM::class.java.getDeclaredMethod("buildConversationConfig", Model::class.java,
            Message::class.java, List::class.java, SamplingProfile::class.java, Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        fun config(enabled: Boolean, tools: List<Any> = emptyList()) =
            method.invoke(LiteRtLM, model, null, tools, null, enabled) as ConversationConfig
        val ordinary = config(false)
        val constrained = config(true)
        assertFalse(ordinary.enableResponseFormat); assertTrue(constrained.enableResponseFormat)
        assertNotEquals(ordinary, constrained)
        assertEquals(constrained, config(true))
        assertEquals(ordinary, config(false))
        val tool = mockk<ToolProvider>()
        assertEquals(listOf(tool), config(false, listOf(tool)).tools)
        val error = assertThrows(java.lang.reflect.InvocationTargetException::class.java) { config(true, listOf(tool)) }
        assertTrue(error.cause is IllegalArgumentException)
        val a = ExperimentalEvalFormat("{\"type\":\"object\"}").toResponseFormat()
        val b = ExperimentalEvalFormat("{\"type\":\"boolean\"}").toResponseFormat()
        assertNotEquals(a.schemaOrPattern, b.schemaOrPattern)
        assertEquals(constrained, config(true))
    }
}
