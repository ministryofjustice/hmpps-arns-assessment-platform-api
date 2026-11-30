package uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.integration.scenarios

import org.springframework.http.MediaType
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.AddCollectionItemCommand
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.CreateAssessmentCommand
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.CreateCollectionCommand
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.RequestableCommand
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.UpdateAssessmentPropertiesCommand
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.result.CreateAssessmentCommandResult
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.common.Reference
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.common.toReference
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.controller.request.CommandsRequest
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.controller.response.QueriesResponse
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.domain.plan.hook.StartNewPeriodOfSupervision
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.model.SingleValue
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.query.AssessmentVersionQuery
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.query.UuidIdentifier
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.query.result.AssessmentVersionQueryResult
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class StartNewPeriodOfSupervisionTest : IntegrationTestBase() {

  private fun createAssessment(type: String, vararg goalStatuses: Pair<String, Boolean>, agreements: Int = 0): UUID {
    val commands = mutableListOf<RequestableCommand>()
    val ref = { command: RequestableCommand -> Reference("@${commands.indexOf(command)}") }

    val assessment = CreateAssessmentCommand(user = testUserDetails, assessmentType = type, formVersion = "1")
      .apply(commands::add)

    val goals = CreateCollectionCommand(
      user = testUserDetails,
      assessmentUuid = ref(assessment),
      name = "GOALS",
      parentCollectionItemUuid = null,
    ).apply(commands::add)

    goalStatuses.forEach { (status, withNotes) ->
      val goal = AddCollectionItemCommand(
        user = testUserDetails,
        assessmentUuid = ref(assessment),
        collectionUuid = ref(goals),
        answers = mapOf("title" to SingleValue("$status goal"), "target_date" to SingleValue("2026-06-01")),
        properties = mapOf("status" to SingleValue(status)),
        index = null,
      ).apply(commands::add)

      if (withNotes) {
        CreateCollectionCommand(
          user = testUserDetails,
          assessmentUuid = ref(assessment),
          name = "NOTES",
          parentCollectionItemUuid = ref(goal),
        ).apply(commands::add)
      }
    }

    if (agreements > 0) {
      val planAgreements = CreateCollectionCommand(
        user = testUserDetails,
        assessmentUuid = ref(assessment),
        name = "PLAN_AGREEMENTS",
        parentCollectionItemUuid = null,
      ).apply(commands::add)

      repeat(agreements) {
        AddCollectionItemCommand(
          user = testUserDetails,
          assessmentUuid = ref(assessment),
          collectionUuid = ref(planAgreements),
          answers = emptyMap(),
          properties = mapOf("status" to SingleValue("AGREED")),
          index = null,
        ).apply(commands::add)
      }
    }

    return assertIs<CreateAssessmentCommandResult>(command(*commands.toTypedArray()).commands.first().result).assessmentUuid
  }

  private fun startNewPeriodOfSupervision(assessmentUuid: UUID) = UpdateAssessmentPropertiesCommand(
    user = testUserDetails,
    assessmentUuid = assessmentUuid.toReference(),
    added = mapOf("PLAN_TYPE" to SingleValue("NEW_PERIOD_OF_SUPERVISION")),
    removed = emptyList(),
    hooks = listOf(StartNewPeriodOfSupervision()),
  )

  private fun fetch(assessmentUuid: UUID) = assertIs<AssessmentVersionQueryResult>(
    query(AssessmentVersionQuery(user = testUserDetails, assessmentIdentifier = UuidIdentifier(assessmentUuid)))
      .expectStatus().isOk
      .expectBody(QueriesResponse::class.java)
      .returnResult()
      .responseBody!!
      .queries.first().result,
  )

  @Test
  fun `removes active and future goals, notes why, and clears plan agreements`() {
    val assessmentUuid = createAssessment(
      "SENTENCE_PLAN",
      "ACTIVE" to false,
      "FUTURE" to true,
      "ACHIEVED" to true,
      agreements = 2,
    )

    command(startNewPeriodOfSupervision(assessmentUuid))

    val plan = fetch(assessmentUuid)
    assertEquals(SingleValue("NEW_PERIOD_OF_SUPERVISION"), plan.properties["PLAN_TYPE"])

    val (active, future, achieved) = plan.collections.single { it.name == "GOALS" }.items

    listOf(active, future).forEach { goal ->
      assertEquals(SingleValue("REMOVED"), goal.properties["status"])
      assertNull(goal.answers["target_date"])

      val note = goal.collections.single { it.name == "NOTES" }.items.single()
      assertEquals(SingleValue("Automatically removed as the previous supervision period has ended."), note.answers["note"])
      assertEquals(SingleValue("System"), note.answers["created_by"])
      assertEquals(SingleValue("REMOVED"), note.properties["type"])
    }

    assertEquals(SingleValue("ACHIEVED"), achieved.properties["status"])
    assertEquals(SingleValue("2026-06-01"), achieved.answers["target_date"])
    assertEquals(0, achieved.collections.single { it.name == "NOTES" }.items.size)

    assertEquals(0, plan.collections.single { it.name == "PLAN_AGREEMENTS" }.items.size)
  }

  @Test
  fun `rejects the request when the assessment is not a sentence plan`() {
    val assessmentUuid = createAssessment("TEST", "ACTIVE" to true)

    webTestClient.post().uri("/command")
      .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
      .headers(setAuthorisation(roles = listOf("ROLE_AAP__FRONTEND_RW")))
      .bodyValue(CommandsRequest(commands = listOf(startNewPeriodOfSupervision(assessmentUuid))))
      .exchange()
      .expectStatus().isBadRequest

    val assessment = fetch(assessmentUuid)
    assertEquals(SingleValue("ACTIVE"), assessment.collections.single { it.name == "GOALS" }.items.single().properties["status"])
    assertNull(assessment.properties["PLAN_TYPE"])
  }
}
