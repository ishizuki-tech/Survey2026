package com.negi.survey

import com.negi.survey.config.SurveyConfig

/** One frozen bilingual catalog-only override; never used by production callers. */
internal object AnimalsSemanticCandidate {
    const val ENGLISH = "Types of animals the respondent actually feeds white maize. A generic mention of livestock or an unresolved reference does not identify the animal types."
    const val SWAHILI = "Aina za wanyama ambao mhojiwa huwalisha mahindi meupe. Kutaja mifugo kwa ujumla au kutumia kiwakilishi kisicho na rejea wazi hakutaji aina za wanyama."

    fun fixtures(language: FixtureLanguage): List<SemanticFixture> = ConstrainedEvalContract.fixtures(language).filter {
        it.fixtureId in setOf("Q14b_PARTIAL_FREQUENCY", "Q14b_COMPLETE")
    }.also { check(it.size == 2) }

    fun description(language: FixtureLanguage): String = if (language == FixtureLanguage.SWAHILI) SWAHILI else ENGLISH

    fun configuration(original: SurveyConfig, language: FixtureLanguage, arm: String): SurveyConfig {
        require(arm in setOf("B0", "B1"))
        if (arm == "B0") return original
        val node = original.graph.nodes.single { it.id == "Q14b" }
        check(node.requiredComponentCatalog.count { it.id == "animals" } == 1)
        return original.copy(graph = original.graph.copy(nodes = original.graph.nodes.map {
            if (it.id != "Q14b") it else it.copy(requiredComponentCatalog = it.requiredComponentCatalog.map { component ->
                if (component.id == "animals") component.copy(text = description(language)) else component
            })
        }))
    }
}
