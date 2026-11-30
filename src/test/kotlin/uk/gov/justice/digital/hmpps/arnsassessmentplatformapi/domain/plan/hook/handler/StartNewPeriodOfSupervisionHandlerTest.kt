package uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.domain.plan.hook.handler

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.aggregate.assessment.AssessmentAggregate
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.aggregate.assessment.AssessmentState
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.clock.Clock
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.RequestableCommand
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.UpdateAssessmentPropertiesCommand
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.handler.common.CommandHandlerServiceBundle
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.common.UserDetails
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.common.toReference
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.domain.plan.exception.AssessmentNotPlanException
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.domain.plan.hook.StartNewPeriodOfSupervision
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.CollectionCreatedEvent
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.CollectionItemAddedEvent
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.CollectionItemAnswersUpdatedEvent
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.CollectionItemPropertiesUpdatedEvent
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.CollectionItemRemovedEvent
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.bus.EventBus
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.model.Collection
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.model.CollectionItem
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.model.SingleValue
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.PersistenceContext
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.entity.AggregateEntity
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.entity.AssessmentEntity
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.entity.AuthSource
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.entity.EventEntity
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.entity.TimelineEntity
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.entity.UserDetailsEntity
import java.time.LocalDateTime
import java.util.UUID

class StartNewPeriodOfSupervisionHandlerTest {
  private val now: LocalDateTime = LocalDateTime.now()

  private val handler = StartNewPeriodOfSupervisionHandler()

  private val persistenceContext: PersistenceContext = mockk()
  private val eventBus: EventBus = mockk()
  private val clock: Clock = mockk()
  private val services = CommandHandlerServiceBundle(persistenceContext, eventBus, clock)

  private val commandUser = UserDetails("FOO_USER", "Foo User", AuthSource.NOT_SPECIFIED)
  private val userEntity = UserDetailsEntity(1, UUID.randomUUID(), "FOO_USER", "Foo User", AuthSource.NOT_SPECIFIED)

  private val timeline = mutableListOf<TimelineEntity>()
  private val handledEvents = mutableListOf<EventEntity<*>>()

  private fun goalItem(status: String, hasNotesCollection: Boolean = true) = CollectionItem(
    uuid = UUID.randomUUID(),
    createdAt = now,
    updatedAt = now,
    answers = mutableMapOf("target_date" to SingleValue("2026-06-01")),
    properties = mutableMapOf("status" to SingleValue(status)),
    collections = if (hasNotesCollection) {
      mutableListOf(Collection(UUID.randomUUID(), now, now, "NOTES", mutableListOf()))
    } else {
      mutableListOf()
    },
  )

  private fun agreementItem() = CollectionItem(
    uuid = UUID.randomUUID(),
    createdAt = now,
    updatedAt = now,
    answers = mutableMapOf(),
    properties = mutableMapOf("status" to SingleValue("AGREED")),
    collections = mutableListOf(),
  )

  private fun givenAssessment(
    type: String = "SENTENCE_PLAN",
    goals: List<CollectionItem> = emptyList(),
    agreements: List<CollectionItem> = emptyList(),
  ): AssessmentEntity {
    val assessment = AssessmentEntity(type = type, createdAt = now)
    val aggregate = AssessmentAggregate().apply {
      formVersion = "1"
      collections.add(Collection(UUID.randomUUID(), now, now, "GOALS", goals.toMutableList()))
      if (agreements.isNotEmpty()) {
        collections.add(Collection(UUID.randomUUID(), now, now, "PLAN_AGREEMENTS", agreements.toMutableList()))
      }
    }
    val aggregateState = AssessmentState(
      AggregateEntity(updatedAt = now, eventsFrom = now, eventsTo = now, assessment = assessment, data = aggregate),
    )

    every { persistenceContext.findAssessment(assessment.uuid) } returns assessment
    every { persistenceContext.getAggregateState(assessment, AssessmentAggregate::class, null) } returns aggregateState

    return assessment
  }

  private fun commandFor(assessment: AssessmentEntity, autosaved: Boolean = false): RequestableCommand = UpdateAssessmentPropertiesCommand(
    user = commandUser,
    assessmentUuid = assessment.uuid.toReference(),
    added = mapOf("PLAN_TYPE" to SingleValue("NEW_PERIOD_OF_SUPERVISION")),
    removed = emptyList(),
    hooks = listOf(StartNewPeriodOfSupervision()),
    autosaved = autosaved,
  )

  private inline fun <reified T> eventsOfType() = handledEvents.map { it.data }.filterIsInstance<T>()

  @BeforeEach
  fun setUp() {
    every { persistenceContext.findUserDetails(commandUser) } returns userEntity
    every { persistenceContext.timeline } returns timeline
    every { clock.requestDateTime() } returns now
    every { eventBus.handle(capture(handledEvents)) } returns mockk(relaxed = true)
  }

  @Test
  fun `it stores the type of the hook it is built to handle`() {
    assertThat(handler.type).isEqualTo(StartNewPeriodOfSupervision::class)
  }

  @Test
  fun `it removes active and future goals and clears agreements`() {
    val activeGoal = goalItem("ACTIVE")
    val futureGoal = goalItem("FUTURE")
    val removedGoal = goalItem("REMOVED")
    val agreement = agreementItem()
    val assessment = givenAssessment(goals = listOf(activeGoal, futureGoal, removedGoal), agreements = listOf(agreement))

    handler.handle(StartNewPeriodOfSupervision(), commandFor(assessment), services)

    val propertyUpdates = eventsOfType<CollectionItemPropertiesUpdatedEvent>()
    assertThat(propertyUpdates.map { it.collectionItemUuid }).containsExactly(activeGoal.uuid, futureGoal.uuid)
    assertThat(propertyUpdates).allMatch {
      it.added == mapOf("status" to SingleValue("REMOVED"), "status_date" to SingleValue(now.toString()))
    }

    val answerUpdates = eventsOfType<CollectionItemAnswersUpdatedEvent>()
    assertThat(answerUpdates.map { it.collectionItemUuid }).containsExactly(activeGoal.uuid, futureGoal.uuid)
    assertThat(answerUpdates).allMatch { it.removed == listOf("target_date") && it.added.isEmpty() }

    val notesAdded = eventsOfType<CollectionItemAddedEvent>()
    assertThat(notesAdded.map { it.collectionUuid })
      .containsExactly(activeGoal.collections.first().uuid, futureGoal.collections.first().uuid)

    assertThat(eventsOfType<CollectionCreatedEvent>()).isEmpty()
    assertThat(eventsOfType<CollectionItemRemovedEvent>().map { it.collectionItemUuid }).containsExactly(agreement.uuid)
  }

  @Test
  fun `it does not touch removed or achieved goals`() {
    val assessment = givenAssessment(goals = listOf(goalItem("REMOVED"), goalItem("ACHIEVED")))

    handler.handle(StartNewPeriodOfSupervision(), commandFor(assessment), services)

    assertThat(handledEvents).isEmpty()
  }

  @Test
  fun `it records a NEW_PERIOD_OF_SUPERVISION timeline item with the number of goals removed`() {
    val assessment = givenAssessment(goals = listOf(goalItem("ACTIVE"), goalItem("FUTURE"), goalItem("ACHIEVED")))

    handler.handle(StartNewPeriodOfSupervision(), commandFor(assessment), services)

    assertThat(timeline).hasSize(1)
    with(timeline.single()) {
      assertThat(customType).isEqualTo("NEW_PERIOD_OF_SUPERVISION")
      assertThat(customData).isEqualTo(mapOf("Goals removed" to 2))
      assertThat(this.assessment).isEqualTo(assessment)
      assertThat(user).isEqualTo(userEntity)
      assertThat(createdAt).isEqualTo(now)
    }
  }

  @Test
  fun `it throws when the assessment is not a sentence plan`() {
    val assessment = givenAssessment(type = "OTHER_ASSESSMENT", goals = listOf(goalItem("ACTIVE")))

    assertThrows<AssessmentNotPlanException> {
      handler.handle(StartNewPeriodOfSupervision(), commandFor(assessment), services)
    }

    verify(exactly = 0) { eventBus.handle(any<EventEntity<*>>()) }
    assertThat(timeline).isEmpty()
  }

  @Test
  fun `it creates a NOTES collection before adding the note when the goal has none`() {
    val goal = goalItem("ACTIVE", hasNotesCollection = false)
    val assessment = givenAssessment(goals = listOf(goal))

    handler.handle(StartNewPeriodOfSupervision(), commandFor(assessment), services)

    assertThat(handledEvents).hasSize(4)
    val created = eventsOfType<CollectionCreatedEvent>().single()
    assertThat(created.name).isEqualTo("NOTES")
    assertThat(created.parentCollectionItemUuid).isEqualTo(goal.uuid)

    val noteIndex = handledEvents.indexOfFirst { it.data is CollectionItemAddedEvent }
    val createdIndex = handledEvents.indexOfFirst { it.data is CollectionCreatedEvent }
    assertThat(createdIndex).isLessThan(noteIndex)
    assertThat(eventsOfType<CollectionItemAddedEvent>().single().collectionUuid).isEqualTo(created.collectionUuid)
  }

  @Test
  fun `it adds a generic system removal note`() {
    val assessment = givenAssessment(goals = listOf(goalItem("ACTIVE")))

    handler.handle(StartNewPeriodOfSupervision(), commandFor(assessment), services)

    val note = eventsOfType<CollectionItemAddedEvent>().single()
    assertThat(note.answers).isEqualTo(
      mapOf(
        "note" to SingleValue("Automatically removed as the previous supervision period has ended."),
        "created_by" to SingleValue("System"),
      ),
    )
    assertThat(note.properties).isEqualTo(
      mapOf("type" to SingleValue("REMOVED"), "created_at" to SingleValue(now.toString())),
    )
  }

  @Test
  fun `it raises events against the resolved assessment and user, preserving autosave metadata`() {
    val assessment = givenAssessment(goals = listOf(goalItem("ACTIVE")))

    handler.handle(StartNewPeriodOfSupervision(), commandFor(assessment, autosaved = true), services)

    assertThat(handledEvents).isNotEmpty.allMatch {
      it.assessment == assessment && it.user == userEntity && it.createdAt == now && it.autosaved
    }
  }
}
