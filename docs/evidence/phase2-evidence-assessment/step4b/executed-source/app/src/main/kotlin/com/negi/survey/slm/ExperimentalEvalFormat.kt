package com.negi.survey.slm

import com.google.ai.edge.litertlm.ResponseFormat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Immutable, explicitly requested EVAL-only format. Production requests default to null. */
data class ExperimentalEvalFormat(val schema: String, val outputTokenCap: Int? = null) {
    init {
        require(outputTokenCap == null || outputTokenCap == 256) { "Experimental EVAL cap must be 256." }
        require(Json.parseToJsonElement(schema) is JsonObject) { "EVAL schema must be a JSON object." }
    }

    fun requireEval(phase: PromptPhase?) {
        require(phase == PromptPhase.EVAL) { "Experimental format requires an explicit EVAL phase." }
    }

    internal fun toResponseFormat(): ResponseFormat = ResponseFormat.json(schema)
}

/** The SDK may drop response formats when automatic tool calling has tools. */
internal fun requireResponseFormatToolsAllowed(enabled: Boolean, tools: List<*>) {
    require(!enabled || tools.isEmpty()) { "Experimental EVAL response format cannot be combined with tools." }
}

/** Resolves one request only; ordinary and FOLLOWUP requests retain their existing clamp. */
internal fun effectiveRequestOutputCap(requested: Int = 64, format: ExperimentalEvalFormat? = null): Int =
    format?.outputTokenCap ?: requested.coerceIn(1, 64)
