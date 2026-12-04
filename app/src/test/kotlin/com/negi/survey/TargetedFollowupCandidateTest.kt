package com.negi.survey

import com.negi.survey.config.SurveyConfigLoader
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class TargetedFollowupCandidateTest {
    @Test fun only_q13_followup_prompt_changes() {
        val config = SurveyConfigLoader.fromFileStrictValidated(File("src/main/assets/survey_config_sw_10.yaml").absolutePath)
        assertEquals(config, TargetedFollowupCandidate.configuration(config, "F0"))
        val candidate = TargetedFollowupCandidate.configuration(config, "F1")
        assertEquals(config, candidate.copy(prompts = config.prompts))
        config.prompts.zip(candidate.prompts).forEach { (old, new) ->
            assertEquals(old, if (old.nodeId == "Q13") new.copy(followupPrompt = old.followupPrompt) else new)
        }
        assertEquals(TargetedFollowupCandidate.template, candidate.resolveFollowupPrompt("Q13"))
        assertEquals(2, candidate.aiInteraction.maxFollowups)
        listOf("{{QUESTION}}", "{{ANSWER}}", "{{HISTORY}}", "{{EVAL_JSON}}").forEach { assertTrue(TargetedFollowupCandidate.template.contains(it)) }
    }
}
