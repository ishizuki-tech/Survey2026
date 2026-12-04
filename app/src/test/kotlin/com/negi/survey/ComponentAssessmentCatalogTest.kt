package com.negi.survey

import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.negi.survey.config.SurveyConfigLoader
import com.negi.survey.vm.FlowHome
import com.negi.survey.vm.SurveyViewModel
import io.mockk.every
import io.mockk.mockkStatic
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ComponentAssessmentCatalogTest {
    @Test fun fresh_view_model_requires_explicit_question_registration_for_both_arm_inputs() =
        mockkStatic(Log::class, SystemClock::class, Process::class) {
            every { Log.println(any(), any(), any()) } returns 0
            every { Log.getStackTraceString(any()) } answers { firstArg<Throwable>().stackTraceToString() }
            every { Process.myPid() } returns 1
            every { Process.myTid() } returns 1
            every { SystemClock.uptimeMillis() } returns 0L
            every { SystemClock.elapsedRealtime() } returns 0L
            for (language in FixtureLanguage.entries) {
                val file = listOf(File("src/main/assets/${language.configAsset}"), File("app/src/main/assets/${language.configAsset}")).first { it.isFile }
                val config = SurveyConfigLoader.fromFileStrictValidated(file.absolutePath)
                for (fixture in ComponentAssessmentFixtures.fixtures(language)) {
                    val node = config.graph.nodes.single { it.id == fixture.nodeId }
                    val survey = SurveyViewModel(NavBackStack<NavKey>(FlowHome), config)
                    assertEquals("", survey.getQuestion(fixture.nodeId))
                    assertTrue(node.question.isNotBlank())
                    survey.setQuestion(node.question, fixture.nodeId)
                    val question = survey.getQuestion(fixture.nodeId)
                    assertEquals(node.question, question)
                    assertTrue(survey.getEvalPrompt(fixture.nodeId, question, fixture.answer).contains(question))
                    val candidate = ComponentAssessmentContract.prompt(question, fixture.answer, node.requiredComponentCatalog)
                    val input = Json.parseToJsonElement(candidate.substringAfter("\nINPUT:\n")).jsonObject
                    assertEquals(question, input["question"]!!.jsonPrimitive.content)
                }
            }
        }

    @Test fun freeze_actual_bilingual_catalogs_answers_and_expectations_before_inference() {
        val protocol = buildJsonArray {
            for (language in FixtureLanguage.entries) {
                val file = listOf(File("src/main/assets/${language.configAsset}"), File("app/src/main/assets/${language.configAsset}")).first { it.isFile }
                val config = SurveyConfigLoader.fromFileStrictValidated(file.absolutePath)
                val fixtures = ComponentAssessmentFixtures.fixtures(language)
                assertEquals(if (language == FixtureLanguage.SWAHILI) 8 else 4, fixtures.size)
                for (fixture in fixtures) {
                    val node = config.graph.nodes.single { it.id == fixture.nodeId }
                    val ids = node.requiredComponentCatalog.map { it.id }
                    assertEquals(if (fixture.nodeId == "Q14b") listOf("animals", "feeding_frequency") else listOf("seed_source", "source_reason"), ids)
                    val expected = ComponentAssessmentFixtures.expectedStatuses(fixture, ids)
                    assertEquals(ids.toSet(), expected.keys)
                    assertTrue(expected.values.all { it.isNotEmpty() })
                    ComponentAssessmentContract.schema(ids)
                    add(buildJsonObject {
                        put("language", language.code); put("fixtureId", fixture.fixtureId); put("nodeId", fixture.nodeId)
                        put("question", node.question); put("answer", fixture.answer)
                        put("expectedDecision", fixture.expectedDecision.name)
                        putJsonObject("expectedStatuses") { expected.forEach { (id, statuses) -> put(id, JsonArray(statuses.map(::JsonPrimitive))) } }
                        putJsonObject("catalog") { node.requiredComponentCatalog.forEach { put(it.id, it.text) } }
                        put("context", "")
                        put("expectationCaveat", if (fixture.fixtureId == "Q14b_PARTIAL") "Original frequency ambiguity preserved; animals missing, frequency may be supplied, missing or ambiguous." else "")
                    })
                }
            }
        }
        println("COMPONENT_PROTOCOL " + protocol)
        println("COMPONENT_INSTRUCTION " + JsonPrimitive(ComponentAssessmentContract.INSTRUCTION))
    }
}
