package com.negi.survey

import com.negi.survey.config.SurveyConfig

/** A single test-only Q13 candidate; canonical missing-component resolution stays in production. */
internal object TargetedFollowupCandidate {
    val template = """
        Original survey question: {{QUESTION}}
        Information already supplied by the respondent:
        Original answer: {{ANSWER}}
        Questions already asked and their corresponding answers: {{HISTORY}}
        Information still missing: use the resolved missing component Description below.
        EVAL_JSON: {{EVAL_JSON}}
        Next request: ask one short, natural Swahili question about the unresolved decision criterion for allocating harvested maize.
        Ask what guides the respondent's allocation decision. Listing uses or quantities alone does not explain the decision criterion.
        Use the original answer and answered pairs to identify what remains unexplained; do not ask again for a fact or reason already supplied, or repeat an earlier question in different words.
        Request only the remaining decision basis, without assuming a particular use, suggesting an answer, or adding explanations.
    """.trimIndent()

    fun configuration(config: SurveyConfig, arm: String): SurveyConfig {
        require(arm in setOf("F0", "F1"))
        return if (arm == "F0") config else config.copy(prompts = config.prompts.map {
            if (it.nodeId == "Q13") it.copy(followupPrompt = template) else it
        })
    }
}
