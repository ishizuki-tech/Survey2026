package com.negi.survey

import android.content.Context
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.negi.survey.config.SurveyConfig
import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.slm.*
import com.negi.survey.vm.*
import kotlinx.serialization.json.*

internal data class FollowupRequest(val record: JsonObject, val prompt: String, val sampling: SamplingProfile?, val survey: SurveyViewModel)

/** Frozen correct EVAL data isolates FOLLOWUP; it is never presented as model-produced EVAL. */
internal object TargetedFollowupInputs {
    const val directory = "followup_quality_step6"
    const val frozenEval = """{"score":45,"missing_points":["allocation_decision_criterion"],"followup_needed":true}"""
    const val secondAnswer = "Naanza na chakula cha familia; bado sijasema kwa nini nachagua kiasi hicho."
    val fixtures = FollowupSemanticFixtures.forLanguage(FixtureLanguage.SWAHILI).filter { it.fixtureId in setOf("Q13_PARTIAL", "Q13_UNHELPFUL") }

    fun prepare(context: Context, config: SurveyConfig, fixture: SemanticFixture, arm: String,
        repo: Repository, model: Model? = null, first: String? = null): FollowupRequest {
        val canonical = SurveyConfigLoader.fromAssetsStrictValidated(context, "survey_config_sw_10.yaml")
        check(config == canonical && fixture == fixtures.single { it.fixtureId == fixture.fixtureId })
        val effective = TargetedFollowupCandidate.configuration(canonical, arm)
        val node = effective.graph.nodes.single { it.id == "Q13" }
        val survey = SurveyViewModel(NavBackStack<NavKey>(FlowHome), effective)
        survey.setQuestion(node.question, node.id)
        if (first != null) {
            check(SurveyAiPolicy.classifyQuestion(first, false, null, emptyList()) is FollowupAcceptance.Accepted)
            check(survey.addFollowupQuestion(node.id, first))
            survey.answerLastFollowup(node.id, secondAnswer)
        }
        val history = if (first == null) "" else "Follow-up 1: $first\nAnswer 1: $secondAnswer"
        val admission = SurveyAiPolicy.evaluateAdmission(frozenEval, false, null, survey.remainingFollowups(node.id), requiredComponentIds = node.requiredComponentCatalog.map { it.id })
        check(admission.decision == SurveyAiDecision.GENERATE)
        val resolved = survey.resolvedRequiredComponentsFor(node.id, admission.missingPoints)
        check(resolved.single().id == "allocation_decision_criterion")
        val prompt = repo.buildPrompt(survey.getFollowupPrompt(node.id, survey.getQuestion(node.id), fixture.answer, frozenEval, resolved), PromptPhase.FOLLOWUP)
        check(prompt.contains(node.question) && prompt.contains(fixture.answer) && prompt.contains(history) && prompt.contains(resolved.single().text))
        check(!prompt.contains(fixture.fixtureId) && !prompt.contains("semanticUnresolvedTarget"))
        val sampling = survey.samplingProfileFor(node.id, PromptPhase.FOLLOWUP)
        val k = checkNotNull(canonical.slm.topK); val p = checkNotNull(canonical.slm.topP).toFloat()
        val temp = sampling?.temperature ?: checkNotNull(canonical.slm.temperature).toFloat()
        val capacity = checkNotNull(canonical.slm.maxTokens)
        if (model != null) {
            check(model.getIntConfigValue(ConfigKey.TOP_K, -1) == k)
            check(model.getFloatConfigValue(ConfigKey.TOP_P, -1f) == p)
            check((sampling?.temperature ?: model.getFloatConfigValue(ConfigKey.TEMPERATURE, -1f)) == temp)
            check(model.getIntConfigValue(ConfigKey.MAX_TOKENS, -1) == capacity)
            check(model.getStringConfigValue(ConfigKey.ACCELERATOR, "") == "GPU")
        }
        val record = buildJsonObject {
            put("arm", arm); put("fixtureId", fixture.fixtureId); put("turn", if (first == null) 1 else 2)
            put("nodeId", node.id); put("language", "sw"); put("configAsset", "survey_config_sw_10.yaml")
            put("configSha256", ComponentAssessmentInputs.sha(context.assets.open("survey_config_sw_10.yaml").use { it.readBytes() }))
            put("question", node.question); put("answer", fixture.answer); put("answeredContext", history)
            put("firstQuestion", first?.let(::JsonPrimitive) ?: JsonNull)
            put("syntheticSecondAnswer", if (first == null) JsonNull else JsonPrimitive(secondAnswer))
            put("evalSource", "frozen-correct-experimental-input-zero-EVAL-inference"); put("frozenEval", frozenEval)
            put("missingComponent", "allocation_decision_criterion"); put("missingDescription", resolved.single().text)
            put("remainingFollowups", survey.remainingFollowups(node.id))
            putJsonObject("effective") { put("strictGpu", true); put("topK", k); put("topP", p); put("temperature", temp); put("engineMaxTokens", capacity); put("requestOutputTokenCap", 64) }
            put("schema", JsonNull); put("prompt", prompt); put("promptSha256", ComponentAssessmentInputs.sha(prompt))
        }
        return FollowupRequest(record, prompt, sampling, survey)
    }
}
