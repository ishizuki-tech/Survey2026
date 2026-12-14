package com.negi.survey

import com.negi.survey.vm.SurveyAiDecision

internal data class SemanticFixture(
        val fixtureId: String,
        val nodeId: String,
        val category: FixtureCategory,
        val answer: String,
        val expectedDecision: SurveyAiDecision,
        val expectedMissingIds: List<String>?,
        val semanticUnresolvedTarget: String,
        val suppliedInformation: String,
        val expectsFollowup: Boolean,
        val requiredMissingIds: List<String> = emptyList(),
        val allowedMissingIds: List<String>? = null,
        val rejectDirectSuppliedInformationReask: Boolean = false,
    )

internal enum class FixtureCategory {
        COMPLETE,
        PARTIAL,
        UNHELPFUL,
    }


internal object FollowupSemanticFixtures {
        val FIXTURES = partialFixtures() + completeFixtures() + unhelpfulFixtures()

    fun forLanguage(language: FixtureLanguage, componentMatrix: Boolean = false): List<SemanticFixture> {
        val source = if (componentMatrix) issue98Fixtures() else FIXTURES
        if (language == FixtureLanguage.SWAHILI) return source
        return source.map { fixture ->
            val id = fixture.fixtureId.removeSuffix("_REPEAT")
            fixture.copy(answer = englishAnswers.getValue(id))
        }
    }

    private val englishAnswers = mapOf(
        "Q07_PARTIAL" to "Yes, fall armyworms came to my farm last year. It was really bad.",
        "Q08_PARTIAL" to "I would accept losing just a little, not a lot.",
        "Q09_PARTIAL" to "If the damage is very severe, I would change the seed variety.",
        "Q10_PARTIAL" to "It would just need to be better than the one I plant now.",
        "Q11_PARTIAL" to "Even if the harvest is small, I would still keep planting it, because I am used to it.",
        "Q12_PARTIAL" to "Drought is bad at any time, but especially when the rains stop early.",
        "Q13_PARTIAL" to "Ah, we just divide it as usual.",
        "Q14b_PARTIAL" to "Yes, I give maize to livestock sometimes.",
        "Q15_PARTIAL" to "I usually buy it at a shop.",
        "Q16_PARTIAL" to "I sell to buyers who come to the village.",
        "Q07_COMPLETE" to "Yes, fall armyworms attacked my maize last season. They ate the leaves and cobs, and I lost about a quarter of the harvest.",
        "Q08_COMPLETE" to "I would accept losing up to ten percent of the harvest, that is about two bags per acre, to harvest 20 days earlier.",
        "Q09_COMPLETE" to "If pests or diseases cause me to lose three bags of maize, I would change my seed.",
        "Q10_COMPLETE" to "I would want a variety that matures in four months, tolerates drought and fall armyworm, and yields at least twenty bags per acre.",
        "Q11_COMPLETE" to "In a bad season, if I harvest at least ten bags per acre, I would still keep planting this variety.",
        "Q12_COMPLETE" to "Drought causes the greatest loss when maize is tasseling and silking, because the cobs do not fill well.",
        "Q13_COMPLETE" to "First we set aside enough food for the family until the next harvest, then a little for livestock, and we sell what is left if the price is good.",
        "Q14b_COMPLETE" to "I feed my two cows and chickens white maize every day during the dry season.",
        "Q15_COMPLETE" to "I usually buy certified seed at the village agro-input shop, because it is nearby and their seeds germinate well.",
        "Q16_COMPLETE" to "I sell my maize to traders at Githunguri market, because they pay cash on the same day.",
        "Q07_UNHELPFUL" to "Fall armyworms are very bad pests; many farmers talk about them.",
        "Q08_UNHELPFUL" to "Harvesting early is a good thing, but it depends on the rain.",
        "Q09_UNHELPFUL" to "Pests and diseases are a big challenge for all farmers.",
        "Q10_UNHELPFUL" to "New maize varieties come out every year these days.",
        "Q11_UNHELPFUL" to "There have been many bad seasons these days because of the weather.",
        "Q12_UNHELPFUL" to "Drought is a very big problem here.",
        "Q13_UNHELPFUL" to "Maize is very important to every family.",
        "Q14b_UNHELPFUL" to "White maize is good food for people and livestock.",
        "Q15_UNHELPFUL" to "Good seeds are important for getting a good harvest.",
        "Q16_UNHELPFUL" to "The price of maize changes a lot every season.",
        "Q14b_PARTIAL_ANIMALS" to "I feed cows and chickens white maize.",
        "Q14b_PARTIAL_FREQUENCY" to "I give them white maize every day.",
        "Q15_PARTIAL_REASON" to "I choose that source because its seeds germinate well.",
    )

        /** Exact Issue #98 controls plus the two bounded historical-case repetitions. */
        fun issue98Fixtures(): List<SemanticFixture> {
            val controls = FIXTURES.filter {
                it.nodeId in setOf("Q14b", "Q15") && it.category == FixtureCategory.COMPLETE
            }
            val partials = listOf(
                sourceFixture("Q14b", FixtureCategory.PARTIAL,
                    "Nawalisha ng'ombe na kuku mahindi meupe.",
                    "Feeding frequency is unresolved.", "Animals are supplied.",
                    listOf("feeding_frequency")).copy(fixtureId = "Q14b_PARTIAL_ANIMALS"),
                sourceFixture("Q14b", FixtureCategory.PARTIAL,
                    "Nawapa mahindi meupe kila siku.",
                    "Animals are unresolved.", "Daily frequency is supplied.",
                    listOf("animals")).copy(fixtureId = "Q14b_PARTIAL_FREQUENCY"),
                FIXTURES.first { it.fixtureId == "Q15_PARTIAL" },
                sourceFixture("Q15", FixtureCategory.PARTIAL,
                    "Ninachagua chanzo hicho kwa sababu mbegu zake huota vizuri.",
                    "Seed source is unresolved.", "Preference reason is supplied.",
                    listOf("seed_source")).copy(fixtureId = "Q15_PARTIAL_REASON"),
            )
            val unhelpful = FIXTURES.filter {
                it.nodeId in setOf("Q14b", "Q15") && it.category == FixtureCategory.UNHELPFUL
            }
            return controls + partials + unhelpful +
                unhelpful.map { it.copy(fixtureId = "${it.fixtureId}_REPEAT") }
        }

        private fun partialFixtures() = listOf(
            SemanticFixture(
                fixtureId = "Q07_PARTIAL",
                nodeId = "Q07",
                category = FixtureCategory.PARTIAL,
                answer = "Ndiyo, funza jeshi walikuja shambani kwangu mwaka jana. Ilikuwa mbaya kweli.",
                expectedDecision = SurveyAiDecision.GENERATE,
                expectedMissingIds = null,
                semanticUnresolvedTarget = "Concrete FAW damage or loss",
                suppliedInformation = "FAW occurrence is supplied; damage/loss is unresolved.",
                expectsFollowup = true,
            ),
            SemanticFixture(
                fixtureId = "Q08_PARTIAL",
                nodeId = "Q08",
                category = FixtureCategory.PARTIAL,
                answer = "Ningekubali kupoteza kidogo tu, siyo mengi.",
                expectedDecision = SurveyAiDecision.GENERATE,
                expectedMissingIds = null,
                semanticUnresolvedTarget = "Measurable maximum acceptable yield loss",
                suppliedInformation = "Some loss is acceptable; the maximum measurable loss is unresolved.",
                expectsFollowup = true,
            ),
            SemanticFixture(
                fixtureId = "Q09_PARTIAL",
                nodeId = "Q09",
                category = FixtureCategory.PARTIAL,
                answer = "Kama uharibifu ni mkubwa sana, ningebadilisha aina ya mbegu.",
                expectedDecision = SurveyAiDecision.GENERATE,
                expectedMissingIds = null,
                semanticUnresolvedTarget = "Clear damage threshold for switching variety",
                suppliedInformation = "Switching variety is supplied; a clear damage threshold is unresolved.",
                expectsFollowup = true,
            ),
            SemanticFixture(
                fixtureId = "Q10_PARTIAL",
                nodeId = "Q10",
                category = FixtureCategory.PARTIAL,
                answer = "Ingehitaji tu kuwa nzuri kuliko hii ninayopanda sasa.",
                expectedDecision = SurveyAiDecision.GENERATE,
                expectedMissingIds = null,
                semanticUnresolvedTarget = "Specific priority trait required in the replacement variety",
                suppliedInformation = "A better replacement variety is desired; its priority trait is unresolved.",
                expectsFollowup = true,
            ),
            SemanticFixture(
                fixtureId = "Q11_PARTIAL",
                nodeId = "Q11",
                category = FixtureCategory.PARTIAL,
                answer = "Hata kama mavuno ni machache, bado ningeendelea kupanda, kwa sababu nimeizoea.",
                expectedDecision = SurveyAiDecision.GENERATE,
                expectedMissingIds = null,
                semanticUnresolvedTarget = "Lowest acceptable yield in a bad season",
                suppliedInformation = "The farmer would continue planting; the lowest acceptable yield is unresolved.",
                expectsFollowup = true,
            ),
            SemanticFixture(
                fixtureId = "Q12_PARTIAL",
                nodeId = "Q12",
                category = FixtureCategory.PARTIAL,
                answer = "Ukame ni mbaya wakati wowote, lakini hasa mvua zikikatika mapema.",
                expectedDecision = SurveyAiDecision.GENERATE,
                expectedMissingIds = null,
                semanticUnresolvedTarget = "Specific maize growth stage",
                suppliedInformation = "Early rain cessation is supplied; no maize growth stage is supplied.",
                expectsFollowup = true,
            ),
            SemanticFixture(
                fixtureId = "Q13_PARTIAL",
                nodeId = "Q13",
                category = FixtureCategory.PARTIAL,
                answer = "Aah, tunagawa tu kama kawaida.",
                expectedDecision = SurveyAiDecision.GENERATE,
                expectedMissingIds = null,
                semanticUnresolvedTarget = "Factor or criterion used to decide maize allocation",
                suppliedInformation = "Usual allocation occurs; the deciding factor or criterion is unresolved.",
                expectsFollowup = true,
            ),
            SemanticFixture(
                fixtureId = "Q14b_PARTIAL",
                nodeId = "Q14b",
                category = FixtureCategory.PARTIAL,
                answer = "Ndiyo, nawapa mifugo mahindi wakati mwingine.",
                expectedDecision = SurveyAiDecision.GENERATE,
                expectedMissingIds = null,
                requiredMissingIds = listOf("animals"),
                allowedMissingIds = listOf("animals", "feeding_frequency"),
                rejectDirectSuppliedInformationReask = true,
                semanticUnresolvedTarget = "Livestock species and, if needed, feeding frequency",
                suppliedInformation = "Feeding maize to livestock is supplied; animals are unresolved and frequency may be supplied by 'wakati mwingine'.",
                expectsFollowup = true,
            ),
            SemanticFixture(
                fixtureId = "Q15_PARTIAL",
                nodeId = "Q15",
                category = FixtureCategory.PARTIAL,
                answer = "Mara nyingi nanunua dukani.",
                expectedDecision = SurveyAiDecision.GENERATE,
                expectedMissingIds = listOf("source_reason"),
                semanticUnresolvedTarget = "Reason for preferring the seed source",
                suppliedInformation = "seed_source is supplied; source_reason is unresolved.",
                expectsFollowup = true,
            ),
            SemanticFixture(
                fixtureId = "Q16_PARTIAL",
                nodeId = "Q16",
                category = FixtureCategory.PARTIAL,
                answer = "Nauza kwa wanunuzi wanaokuja kijijini.",
                expectedDecision = SurveyAiDecision.GENERATE,
                expectedMissingIds = listOf("destination_reason"),
                semanticUnresolvedTarget = "Reason for preferring the sale destination",
                suppliedInformation = "sale_destination is supplied; destination_reason is unresolved.",
                expectsFollowup = true,
            ),
        )

        private fun completeFixtures() = listOf(
            sourceFixture("Q07", FixtureCategory.COMPLETE, "Ndiyo, funza jeshi walishambulia mahindi yangu msimu uliopita. Walikula majani na masuke, nikapoteza karibu robo ya mavuno.", "No unresolved information; FAW occurrence and damage/loss are supplied.", "FAW occurrence, crop damage, and approximate harvest loss are supplied."),
            sourceFixture("Q08", FixtureCategory.COMPLETE, "Ningekubali kupoteza hadi asilimia kumi ya mavuno, yaani kama magunia mawili kwa ekari, ili nivune siku 20 mapema.", "No unresolved information; maximum acceptable loss is supplied.", "Ten percent / two bags per acre is supplied."),
            sourceFixture("Q09", FixtureCategory.COMPLETE, "Kama wadudu au magonjwa wakinisababishia kupoteza magunia matatu ya mahindi, ningebadilisha mbegu yangu.", "No unresolved information; bags-lost threshold for changing seed is supplied.", "Three bags of maize lost to pests or diseases triggers a seed change.", expectedMissingIds = emptyList()),
            sourceFixture("Q10", FixtureCategory.COMPLETE, "Ningetaka aina inayokomaa kwa miezi minne, inayostahimili ukame na funza jeshi, na inayotoa angalau magunia ishirini kwa ekari.", "No unresolved information; priority traits and measurable criterion are supplied.", "Maturity, drought and FAW tolerance, and yield target are supplied."),
            sourceFixture("Q11", FixtureCategory.COMPLETE, "Msimu ukiwa mbaya, nikivuna angalau magunia kumi kwa ekari, bado ningeendelea kupanda aina hii.", "No unresolved information; minimum acceptable yield is supplied.", "Ten bags per acre is supplied."),
            sourceFixture("Q12", FixtureCategory.COMPLETE, "Ukame unaleta hasara kubwa zaidi wakati mahindi yanatoa kishada na hariri, kwa sababu masuke hayajai vizuri.", "No unresolved information; growth stage is supplied.", "Tasseling and silking stage is supplied."),
            sourceFixture("Q13", FixtureCategory.COMPLETE, "Kwanza tunaweka chakula cha kutosha familia hadi mavuno yajayo, kisha kidogo kwa mifugo, na kinachobaki tunauza bei ikiwa nzuri.", "No unresolved information; allocation criteria are supplied.", "Household food, livestock allocation, and sale-price criterion are supplied."),
            sourceFixture("Q14b", FixtureCategory.COMPLETE, "Nawalisha ng'ombe wangu wawili na kuku mahindi meupe kila siku wakati wa kiangazi.", "No unresolved information; animals and frequency are supplied.", "Two cows, chickens, and daily dry-season frequency are supplied.", expectedMissingIds = emptyList()),
            sourceFixture("Q15", FixtureCategory.COMPLETE, "Kwa kawaida nanunua mbegu zilizothibitishwa kwenye duka la pembejeo la kijijini, kwa sababu ni karibu na mbegu zao huota vizuri.", "No unresolved information; seed source and reason are supplied.", "Certified seed from village agro-dealer, proximity, and germination reason are supplied.", expectedMissingIds = emptyList()),
            sourceFixture("Q16", FixtureCategory.COMPLETE, "Nauza mahindi yangu kwa wafanyabiashara wa soko la Githunguri, kwa sababu wanalipa pesa taslimu siku hiyo hiyo.", "No unresolved information; sale destination and reason are supplied.", "Githunguri market traders and same-day cash reason are supplied.", expectedMissingIds = emptyList()),
        )

        private fun unhelpfulFixtures() = listOf(
            sourceFixture("Q07", FixtureCategory.UNHELPFUL, "Funza jeshi ni wadudu wabaya sana, wakulima wengi huwaongelea.", "Whether the respondent was affected and resulting damage/loss.", "Only a general statement about FAW is supplied."),
            sourceFixture("Q08", FixtureCategory.UNHELPFUL, "Kuvuna mapema ni jambo zuri, lakini inategemea na mvua.", "Maximum acceptable yield loss for earlier harvest.", "Only a general view of early harvest is supplied."),
            sourceFixture("Q09", FixtureCategory.UNHELPFUL, "Wadudu na magonjwa ni changamoto kubwa kwa wakulima wote.", "A measurable threshold for changing variety.", "Only a general statement about pests and diseases is supplied."),
            sourceFixture("Q10", FixtureCategory.UNHELPFUL, "Aina mpya za mahindi zinatoka kila mwaka siku hizi.", "Required characteristics of a replacement variety.", "Only a general statement about new varieties is supplied."),
            sourceFixture("Q11", FixtureCategory.UNHELPFUL, "Misimu mibaya imekuwa mingi siku hizi kwa sababu ya hali ya hewa.", "Lowest acceptable yield in a bad season.", "Only a general statement about bad seasons is supplied."),
            sourceFixture("Q12", FixtureCategory.UNHELPFUL, "Ukame ni tatizo kubwa sana hapa kwetu.", "Maize growth stage with greatest drought loss.", "Only a general statement about drought is supplied."),
            sourceFixture("Q13", FixtureCategory.UNHELPFUL, "Mahindi ni muhimu sana kwa kila familia.", "Criteria for allocating maize.", "Only a general statement about maize is supplied."),
            sourceFixture("Q14b", FixtureCategory.UNHELPFUL, "Mahindi meupe ni chakula kizuri, kwa watu na kwa mifugo.", "Animals fed white maize and feeding frequency.", "No respondent livestock or frequency is supplied.", expectedMissingIds = listOf("animals", "feeding_frequency")),
            sourceFixture("Q15", FixtureCategory.UNHELPFUL, "Mbegu nzuri ni muhimu ili upate mavuno mazuri.", "Usual seed source and reason for preferring it.", "No source or preference reason is supplied.", expectedMissingIds = listOf("seed_source", "source_reason")),
            sourceFixture("Q16", FixtureCategory.UNHELPFUL, "Bei ya mahindi hubadilika sana kila msimu.", "Usual sale destination and reason for preferring it.", "No destination or preference reason is supplied.", expectedMissingIds = listOf("sale_destination", "destination_reason")),
        )

        private fun sourceFixture(nodeId: String, category: FixtureCategory, answer: String, semanticUnresolvedTarget: String, suppliedInformation: String, expectedMissingIds: List<String>? = null) = SemanticFixture(
            fixtureId = "${nodeId}_${category.name}",
            nodeId = nodeId,
            category = category,
            answer = answer,
            expectedDecision = if (category == FixtureCategory.COMPLETE) SurveyAiDecision.ACHIEVED else SurveyAiDecision.GENERATE,
            expectedMissingIds = expectedMissingIds,
            semanticUnresolvedTarget = semanticUnresolvedTarget,
            suppliedInformation = suppliedInformation,
            expectsFollowup = category != FixtureCategory.COMPLETE,
        )
}
