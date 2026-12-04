package com.negi.survey

import android.content.Context
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.negi.survey.config.SurveyConfig
import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.slm.*
import com.negi.survey.vm.*
import java.security.MessageDigest
import kotlinx.serialization.json.*

/** One immutable, fully rendered request. Expectations remain outside this object and prompt. */
internal data class ComponentRequest(val record: JsonObject, val prompt: String, val format: ExperimentalEvalFormat, val sampling: SamplingProfile?)

internal object ComponentAssessmentInputs {
    fun sha(value: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }
    fun sha(value: String): String = sha(value.toByteArray())

    fun prepare(context: Context, config: SurveyConfig, language: FixtureLanguage, fixture: SemanticFixture,
        arm: String, repo: Repository, model: Model? = null): ComponentRequest {
        require(arm in setOf("A1", "A2", "B0", "B1"))
        val semanticExperiment = arm in setOf("B0", "B1")
        val constrainedEval = arm != "A2"
        val canonical = SurveyConfigLoader.fromAssetsStrictValidated(context, language.configAsset)
        val original = (if (semanticExperiment) AnimalsSemanticCandidate.fixtures(language) else ComponentAssessmentFixtures.fixtures(language)).single { it.fixtureId == fixture.fixtureId }
        check(fixture == original) { "Fixture answer/node mismatch." }
        check(config == canonical) { "Wrong-language or changed configuration." }
        val effectiveConfig = if (semanticExperiment) AnimalsSemanticCandidate.configuration(canonical, language, arm) else canonical
        val node = effectiveConfig.graph.nodes.single { it.id == original.nodeId }
        check(node.question.isNotBlank() && original.answer.isNotBlank())
        check(node.requiredComponentCatalog.isNotEmpty())
        val survey = SurveyViewModel(NavBackStack<NavKey>(FlowHome), effectiveConfig)
        // Initialization may register START; the target must still be absent and no answers may carry over.
        check(survey.questions.value.keys.all { it == canonical.graph.startId })
        check(survey.getQuestion(node.id).isEmpty() && survey.answers.value.isEmpty() && survey.followups.value.isEmpty())
        survey.setQuestion(node.question, node.id)
        val question = survey.getQuestion(node.id)
        check(question == node.question && question.isNotBlank())
        val catalog = node.requiredComponentCatalog
        val ids = catalog.map { it.id }
        val prompt = if (constrainedEval) repo.buildPrompt(survey.getEvalPrompt(node.id, question, original.answer), PromptPhase.EVAL)
            else ComponentAssessmentContract.prompt(question, original.answer, catalog)
        check(prompt.contains(question) && prompt.contains(original.answer))
        check(!prompt.contains(original.fixtureId) && !prompt.contains("expectedStatuses") && !prompt.contains("expectedDecision"))
        val format = if (constrainedEval) ConstrainedEvalContract.format(PromptPhase.EVAL, ids)!! else ComponentAssessmentContract.format(ids)
        val sampling = survey.samplingProfileFor(node.id, PromptPhase.EVAL)
        val slm = canonical.slm
        val k = checkNotNull(slm.topK); val p = checkNotNull(slm.topP).toFloat()
        val temp = sampling?.temperature ?: checkNotNull(slm.temperature).toFloat()
        val capacity = checkNotNull(slm.maxTokens)
        if (model != null) {
            check(model.getIntConfigValue(ConfigKey.TOP_K, -1) == k)
            check(model.getFloatConfigValue(ConfigKey.TOP_P, -1f) == p)
            check((sampling?.temperature ?: model.getFloatConfigValue(ConfigKey.TEMPERATURE, -1f)) == temp)
            check(model.getIntConfigValue(ConfigKey.MAX_TOKENS, -1) == capacity)
            check(model.getStringConfigValue(ConfigKey.ACCELERATOR, "") == "GPU")
        }
        val record = buildJsonObject {
            put("arm", arm); put("language", language.code); put("fixtureId", original.fixtureId); put("nodeId", node.id)
            put("configAsset", language.configAsset); put("configSha256", sha(context.assets.open(language.configAsset).use { it.readBytes() }))
            put("question", question); put("answer", original.answer); put("answeredContext", "")
            put("contextReason", "Fresh independent survey; no answered followup pairs are planned in this matrix.")
            putJsonObject("catalog") { catalog.forEach { put(it.id, it.text) } }
            putJsonObject("effective") { put("configAsset", language.configAsset); put("strictGpu", true); put("topK", k); put("topP", p); put("temperature", temp); put("engineMaxTokens", capacity); put("requestOutputTokenCap", 64) }
            put("schema", Json.parseToJsonElement(format.schema)); put("prompt", prompt); put("promptSha256", sha(prompt))
        }
        return ComponentRequest(record, prompt, format, sampling)
    }

    fun validate(actual: JsonObject, approved: JsonObject) {
        check(actual == approved) { "Effective request differs from the approved pre-inference manifest." }
        check(actual.getValue("question").jsonPrimitive.content.isNotBlank())
        check(actual.getValue("answer").jsonPrimitive.content.isNotBlank())
        check(sha(actual.getValue("prompt").jsonPrimitive.content) == actual.getValue("promptSha256").jsonPrimitive.content)
    }
}
