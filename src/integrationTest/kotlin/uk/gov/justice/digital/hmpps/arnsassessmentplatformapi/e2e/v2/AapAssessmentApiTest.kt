package uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.e2e.v2

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.reactive.server.expectBody
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.CreateAssessmentCommand
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.result.CreateAssessmentCommandResult
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.common.UserDetails
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.controller.request.CommandsRequest
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.controller.response.CommandsResponse
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.domain.san.hook.PrepopulateFromOasys
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.e2e.IntegrationTestBase
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.e2e.queries.QueryApiHelper.executeAssessmentQuery
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.model.SingleValue
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.entity.IdentifierType
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.query.result.AssessmentVersionQueryResult
import wiremock.com.fasterxml.jackson.databind.ObjectMapper
import java.util.UUID

@DisplayName("Create Assessment API Tests v2")
class AapAssessmentApiTest : IntegrationTestBase() {

  @Test
  fun `create assessment`() {
    val testCrn = UUID.randomUUID().toString()
    val assessmentCommandRequest = CommandsRequest(
      commands = listOf(
        CreateAssessmentCommand(
          UserDetails("test-user", "Test User"),
          assessmentType = "CUSTODY",
          formVersion = "2.0",
          identifiers = mapOf(IdentifierType.CRN to testCrn),
          flags = listOf("SAN_BETA"),
        ),
      ),
    )

    val commandsResponse = webTestClient.post().uri("/command")
      .bodyValue(assessmentCommandRequest)
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isOk
      .expectBody<CommandsResponse>()
      .returnResult().responseBody

    assertThat(commandsResponse?.commands?.size).isOne()
    val result = commandsResponse?.commands?.first()?.result
    assertThat(result?.success).isTrue()

    val commandResult = result as CreateAssessmentCommandResult
    val queryResponse = executeAssessmentQuery(webTestClient, commandResult.assessmentUuid)
    assertThat(queryResponse?.queries).size().isEqualTo(1)

    val assessmentVersion = queryResponse?.queries?.get(0)?.result as AssessmentVersionQueryResult
    assertThat(assessmentVersion.assessmentType).isEqualTo("CUSTODY")
  }

  @Test
  fun `create assessment prepop`() {
    val oasysData = mapOf("accommodation_type" to "SETTLED", "score" to 3)
    val hook = PrepopulateFromOasys(data = oasysData)
    val testCrn = UUID.randomUUID().toString()
    val assessmentCommandRequest = CommandsRequest(
      commands = listOf(
        CreateAssessmentCommand(
          UserDetails("test-user", "Test User"),
          assessmentType = "CUSTODY",
          formVersion = "v2.0",
          identifiers = mapOf(IdentifierType.CRN to testCrn),
          flags = listOf("SAN_BETA"),
          hooks = listOf(hook),
        ),
      ),
    )

    val commandsResponse = webTestClient.post().uri("/command")
      .bodyValue(assessmentCommandRequest)
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isOk
      .expectBody<CommandsResponse>()
      .returnResult().responseBody

    assertThat(commandsResponse?.commands?.size).isOne()
    val result = commandsResponse?.commands?.first()?.result
    assertThat(result?.success).isTrue()

    val commandResult = result as CreateAssessmentCommandResult
    val queryResponse = executeAssessmentQuery(webTestClient, commandResult.assessmentUuid)
    assertThat(queryResponse?.queries).size().isEqualTo(1)

    val assessmentVersion = queryResponse?.queries?.get(0)?.result as AssessmentVersionQueryResult
    assertThat(assessmentVersion.assessmentType).isEqualTo("CUSTODY")

    val actualMap = assessmentVersion.properties["oasys_prepopulation_data"]
    assertThat(actualMap).isEqualTo(SingleValue(ObjectMapper().writeValueAsString(oasysData)))
  }
}
