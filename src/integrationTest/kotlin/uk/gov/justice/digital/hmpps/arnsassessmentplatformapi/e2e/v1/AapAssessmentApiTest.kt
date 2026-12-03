package uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.e2e.v1

import org.assertj.core.api.Assertions
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.reactive.server.expectBody
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.CreateAssessmentCommand
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.result.CreateAssessmentCommandResult
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.common.UserDetails
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.controller.request.CommandsRequest
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.controller.response.CommandsResponse
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.e2e.IntegrationTestBase
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.e2e.queries.QueryApiHelper
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.entity.IdentifierType
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.query.result.AssessmentVersionQueryResult
import java.util.UUID

@DisplayName("Create Assessment API Tests v1")
class AapAssessmentApiTest : IntegrationTestBase() {

  @Test
  fun `create assessment`() {
    val testCrn = UUID.randomUUID().toString()
    val assessmentCommandRequest = CommandsRequest(
      commands = listOf(
        CreateAssessmentCommand(
          UserDetails("test-user", "Test User"),
          assessmentType = "COMMUNITY",
          formVersion = "1.0",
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

    Assertions.assertThat(commandsResponse?.commands?.size).isOne()
    val result = commandsResponse?.commands?.first()?.result
    Assertions.assertThat(result).isInstanceOf(CreateAssessmentCommandResult::class.java)
    Assertions.assertThat(result?.success).isTrue()

    val commandResult = result as CreateAssessmentCommandResult
    val queryResponse = QueryApiHelper.executeAssessmentQuery(webTestClient, commandResult.assessmentUuid)
    Assertions.assertThat(queryResponse?.queries).size().isEqualTo(1)
    Assertions.assertThat(queryResponse?.queries[0]?.result).isInstanceOf(AssessmentVersionQueryResult::class.java)

    val assessmentVersion = queryResponse?.queries?.get(0)?.result as AssessmentVersionQueryResult
    Assertions.assertThat(assessmentVersion.assessmentType).isEqualTo("COMMUNITY")
  }
}
