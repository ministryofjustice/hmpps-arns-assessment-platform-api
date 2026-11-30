package uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.domain.plan.hook.handler

import org.springframework.stereotype.Component
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.aggregate.assessment.AssessmentAggregate
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.aggregate.assessment.AssessmentState
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.RequestableCommand
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.command.handler.common.CommandHandlerServiceBundle
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.domain.plan.exception.AssessmentNotPlanException
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.domain.plan.hook.StartNewPeriodOfSupervision
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.CollectionCreatedEvent
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.CollectionItemAddedEvent
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.CollectionItemAnswersUpdatedEvent
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.CollectionItemPropertiesUpdatedEvent
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.CollectionItemRemovedEvent
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.event.Event
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.hook.handler.HookHandler
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.model.SingleValue
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.entity.EventEntity
import uk.gov.justice.digital.hmpps.arnsassessmentplatformapi.persistence.entity.TimelineEntity
import java.util.UUID

@Component
class StartNewPeriodOfSupervisionHandler : HookHandler<StartNewPeriodOfSupervision> {
  override val type = StartNewPeriodOfSupervision::class

  override fun handle(
    hook: StartNewPeriodOfSupervision,
    command: RequestableCommand,
    services: CommandHandlerServiceBundle,
  ) {
    val assessment = services.persistenceContext.findAssessment(command.assessmentUuid.value)
    if (assessment.type != SENTENCE_PLAN) throw AssessmentNotPlanException(assessment.uuid)

    val aggregate = (services.persistenceContext.getAggregateState(assessment, AssessmentAggregate::class, null) as AssessmentState)
      .getForRead().data
    val user = services.persistenceContext.findUserDetails(command.user)
    val now = services.clock.requestDateTime()

    val goalsToRemove = aggregate.collections.firstOrNull { it.name == GOALS }?.items
      ?.filter { (it.properties["status"] as? SingleValue)?.value in STATUSES_TO_REMOVE }
      .orEmpty()

    val goalEvents = goalsToRemove.flatMap { goal ->
      val existingNotesUuid = goal.collections.firstOrNull { it.name == NOTES }?.uuid
      val notesUuid = existingNotesUuid ?: UUID.randomUUID()

      listOfNotNull(
        CollectionItemPropertiesUpdatedEvent(
          collectionItemUuid = goal.uuid,
          added = mapOf(
            "status" to SingleValue("REMOVED"),
            "status_date" to SingleValue(now.toString()),
          ),
          removed = emptyList(),
        ),
        CollectionItemAnswersUpdatedEvent(
          collectionItemUuid = goal.uuid,
          added = emptyMap(),
          removed = listOf("target_date"),
        ),
        if (existingNotesUuid == null) CollectionCreatedEvent(notesUuid, NOTES, goal.uuid) else null,
        CollectionItemAddedEvent(
          collectionItemUuid = UUID.randomUUID(),
          collectionUuid = notesUuid,
          answers = mapOf(
            "note" to SingleValue(REMOVAL_NOTE),
            "created_by" to SingleValue("System"),
          ),
          properties = mapOf(
            "type" to SingleValue("REMOVED"),
            "created_at" to SingleValue(now.toString()),
          ),
          index = null,
        ),
      )
    }

    val agreementEvents = aggregate.collections.firstOrNull { it.name == PLAN_AGREEMENTS }?.items
      ?.map { CollectionItemRemovedEvent(it.uuid) }
      .orEmpty()

    (goalEvents + agreementEvents).forEach { event: Event ->
      services.eventBus.handle(
        EventEntity(
          user = user,
          assessment = assessment,
          data = event,
          createdAt = now,
          autosaved = command.autosaved,
        ),
      ).createTimeline(null)
    }

    services.persistenceContext.timeline.add(
      TimelineEntity(
        createdAt = now,
        user = user,
        assessment = assessment,
        customType = "NEW_PERIOD_OF_SUPERVISION",
        customData = mapOf("Goals removed" to goalsToRemove.size),
      ),
    )
  }

  companion object {
    private const val SENTENCE_PLAN = "SENTENCE_PLAN"
    private const val GOALS = "GOALS"
    private const val NOTES = "NOTES"
    private const val PLAN_AGREEMENTS = "PLAN_AGREEMENTS"
    private val STATUSES_TO_REMOVE = setOf("ACTIVE", "FUTURE")
    const val REMOVAL_NOTE = "Automatically removed as the previous supervision period has ended."
  }
}
