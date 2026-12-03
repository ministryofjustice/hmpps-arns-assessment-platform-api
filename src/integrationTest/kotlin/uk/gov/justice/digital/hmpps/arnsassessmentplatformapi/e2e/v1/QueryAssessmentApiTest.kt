package uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.e2e.v1

import org.assertj.core.api.Assertions
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.e2e.IntegrationTestBase
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.e2e.queries.QueryApiHelper
import java.util.UUID

@DisplayName("AAP API Tests")
class QueryAssessmentApiTest : IntegrationTestBase() {
  val assessmentId: UUID = UUID.fromString(System.getenv("AAP_TEST_API_ASSESSMENT_ID") ?: "caff2f14-a083-41f0-8d26-638b30177511")

  @Test
  fun `query assessment`() {
    val queryResponse = QueryApiHelper.executeAssessmentQuery(webTestClient, assessmentId)
    Assertions.assertThat(queryResponse?.queries).isNotEmpty()
  }
}
