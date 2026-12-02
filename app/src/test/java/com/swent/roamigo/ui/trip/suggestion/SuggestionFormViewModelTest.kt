// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.lifecycle.SavedStateHandle
import com.swent.roamigo.model.toDomainInstant
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.activity.ActivityCreationException
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityDraftError
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.MAX_ACTIVITY_DESCRIPTION_LENGTH
import com.swent.roamigo.model.trip.activity.MAX_ACTIVITY_NAME_LENGTH
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.model.trip.activity.SuggestionWithVote
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.ui.trip.activity.ActivityFormError
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.TRIP_ID
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.day
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.place
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.trip
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SuggestionFormViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val zone = ZoneId.of("America/New_York")
  private val validFields = SuggestionFields("Market", place)
  private val repository = RecordingRepository()

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After fun tearDown() = Dispatchers.resetMain()

  private fun form(handle: SavedStateHandle = SavedStateHandle()) =
      SuggestionFormViewModel(repository, TRIP_ID, trip, handle, zone)

  @Test
  fun startsWithAnUntouchedUnscheduledDraft() {
    val state = form().uiState.value
    assertEquals(SuggestionFields(), state.fields)
    assertFalse(state.needsDiscard)
    assertTrue(state.errors.isEmpty())
  }

  @Test
  fun unscheduledSubmissionNormalizesTextAndReportsSuccessOnce() = runTest {
    val form = form()
    form.edit { validFields.copy(name = " Market ", description = "   ") }
    form.submit()
    runCurrent()

    val request = repository.requests.single()
    assertEquals(TRIP_ID, request.tripId)
    assertEquals(ActivityDraft("Market", null, place, null, null), request.draft)
    assertEquals(request.id, repository.result?.activity?.uid)
    assertEquals(repository.requests.last().id, form.consumeSaved())
    assertNull(form.consumeSaved())
    form.submit()
    runCurrent()
    assertEquals(1, repository.requests.size)
  }

  @Test
  fun outsideTripProposalUsesTheLocalZoneAndMatchesFirestoreMicroseconds() = runTest {
    val form = form()
    val date = trip.endDate.plusDays(2)
    val time = LocalTime.of(13, 45, 0, 123_456_789)
    form.edit { validFields.copy(date = date, time = time, description = " Visit the market ") }
    assertTrue(form.uiState.value.outsideTrip)
    form.submit()
    runCurrent()

    val expected = Instant.parse("2026-10-17T17:45:00.123456789Z")
    val draft = repository.requests.single().draft
    assertEquals(expected, draft.startTime)
    assertEquals("Visit the market", draft.description)
    assertEquals(
        expected.truncatedTo(ChronoUnit.MICROS),
        repository.result?.activity?.startTime?.toDomainInstant(),
    )
    assertEquals(repository.requests.last().id, form.consumeSaved())
  }

  @Test
  fun missingRequiredFieldsAndPartialSchedulesDoNotReachTheRepository() = runTest {
    val form = form()
    val cases =
        listOf(
            SuggestionFields() to
                listOf(ActivityFormError.BLANK_NAME, ActivityFormError.MISSING_PLACE),
            validFields.copy(name = "  ") to listOf(ActivityFormError.BLANK_NAME),
            validFields.copy(place = place.copy(latitude = Double.NaN)) to
                listOf(ActivityFormError.INVALID_PLACE),
            validFields.copy(
                name = "x".repeat(MAX_ACTIVITY_NAME_LENGTH + 1),
                description = "y".repeat(MAX_ACTIVITY_DESCRIPTION_LENGTH + 1),
            ) to listOf(ActivityFormError.NAME_TOO_LONG, ActivityFormError.DESCRIPTION_TOO_LONG),
            validFields.copy(date = day) to listOf(ActivityFormError.MISSING_TIME),
            validFields.copy(time = LocalTime.NOON) to listOf(ActivityFormError.MISSING_DATE),
        )
    for ((fields, errors) in cases) {
      form.edit { fields }
      form.submit()
      runCurrent()
      assertTrue(repository.requests.isEmpty())
      assertEquals(errors, form.uiState.value.errors)
    }
  }

  @Test
  fun clearingBothScheduleFieldsSubmitsWithoutATimestamp() = runTest {
    val form = form()
    form.edit { validFields.copy(date = day, time = LocalTime.NOON) }
    form.edit { it.copy(date = null) }
    form.edit { it.copy(time = null) }
    form.submit()
    runCurrent()
    assertNull(repository.requests.single().draft.startTime)
    assertEquals(repository.requests.last().id, form.consumeSaved())
  }

  @Test
  fun anInFlightSaveRejectsAnotherSubmitAndEdits() = runTest {
    val gate = CompletableDeferred<Unit>()
    repository.beforeCreate = { gate.await() }
    val form = form()
    form.edit { validFields }
    form.submit()
    form.submit()
    form.edit { it.copy(name = "Changed") }
    runCurrent()

    assertTrue(form.uiState.value.saving)
    assertFalse(form.uiState.value.canClose)
    assertEquals(validFields, form.uiState.value.fields)
    assertEquals(1, repository.requests.size)
    gate.complete(Unit)
    runCurrent()
    assertEquals(repository.requests.last().id, form.consumeSaved())
  }

  @Test
  fun networkFailurePreservesTheDraftAndRetryReusesTheId() = runTest {
    val form = form()
    form.edit { validFields }
    repository.beforeCreate = { throw ActivityCreationException.Network() }
    form.submit()
    runCurrent()

    assertEquals(
        SuggestionSubmission.NETWORK,
        form.uiState.value.submission,
    )
    assertEquals(validFields, form.uiState.value.fields)
    assertNull(form.consumeSaved())
    repository.beforeCreate = {}
    form.submit()
    runCurrent()

    assertEquals(2, repository.requests.size)
    assertEquals(repository.requests[0], repository.requests[1])
    assertEquals(repository.requests.last().id, form.consumeSaved())
  }

  @Test
  fun retryWithNewValuesReportsTheOriginalSaveWithoutDuplicatingTheSuggestion() = runTest {
    val form = form()
    form.edit { validFields }
    repository.afterCreate = { throw ActivityCreationException.Network() }
    form.submit()
    runCurrent()

    form.edit { it.copy(name = "Museum", date = day, time = LocalTime.NOON) }
    repository.afterCreate = { it }
    form.submit()
    runCurrent()

    assertEquals(2, repository.requests.size)
    assertEquals(repository.requests[0].id, repository.requests[1].id)
    assertEquals("Museum", repository.requests[1].draft.name)
    assertEquals("Market", repository.result?.activity?.name)
    assertNull(repository.result?.activity?.startTime)
    assertEquals(listOf("Market"), repository.storedNames())
    assertEquals(
        SuggestionSubmission.ALREADY_SAVED,
        form.uiState.value.submission,
    )
    assertNull(form.consumeSaved())
    assertFalse(form.uiState.value.canSubmit)
    assertEquals(
        validFields.copy(name = "Museum", date = day, time = LocalTime.NOON),
        form.uiState.value.fields,
    )
  }

  @Test
  fun closedVoteReturnedAfterACommitDoesNotInvalidateTheMatchingSuggestion() = runTest {
    val form = form()
    form.edit { validFields }
    repository.afterCreate = { throw ActivityCreationException.Network() }
    form.submit()
    runCurrent()

    repository.afterCreate = { pair ->
      pair.copy(vote = pair.vote.copy(status = VoteStatus.CLOSED))
    }
    form.submit()
    runCurrent()

    assertEquals(2, repository.requests.size)
    assertEquals(VoteStatus.CLOSED, repository.result?.vote?.status)
    assertEquals(repository.requests.last().id, form.consumeSaved())
  }

  @Test
  fun terminalFailuresKeepTheDraftAndDisableRetry() = runTest {
    val cases =
        listOf(
            ActivityCreationException.NotAuthenticated() to SuggestionSubmission.SIGN_IN,
            ActivityCreationException.PermissionDenied() to SuggestionSubmission.PERMISSION,
            ActivityCreationException.PairConflict() to SuggestionSubmission.CONFLICT,
            ActivityCreationException.TypeConflict(
                ActivityType.SUGGESTION,
                ActivityType.ACCEPTED,
            ) to SuggestionSubmission.CONFLICT,
        )
    for ((error, reason) in cases) {
      val form = form()
      form.edit { validFields }
      repository.beforeCreate = { throw error }
      form.submit()
      runCurrent()
      assertEquals(reason, form.uiState.value.submission)
      assertEquals(validFields, form.uiState.value.fields)
      assertFalse(form.uiState.value.canSubmit)
      assertNull(form.consumeSaved())
      form.submit()
      runCurrent()
    }
    assertEquals(cases.size, repository.requests.size)
  }

  @Test
  fun repositoryValidationAppearsUnderItsField() = runTest {
    val form = form()
    form.edit { validFields }
    repository.beforeCreate = {
      throw ActivityCreationException.Validation(listOf(ActivityDraftError.BlankLocationName))
    }
    form.submit()
    runCurrent()
    assertEquals(listOf(ActivityFormError.INVALID_PLACE), form.uiState.value.errors)
    assertEquals(validFields, form.uiState.value.fields)
  }

  @Test
  fun restoresUnscheduledDraftAndId() = runTest {
    assertRestored(
        validFields.copy(place = place.copy(countryCode = "PT"), description = "Try the pastries")
    )
  }

  @Test
  fun restoresScheduledDraftAndId() = runTest {
    assertRestored(validFields.copy(date = day, time = LocalTime.NOON, description = "Lunch"))
  }

  private fun TestScope.assertRestored(fields: SuggestionFields) {
    val handle = SavedStateHandle()
    val first = form(handle)
    first.edit { fields }
    repository.beforeCreate = { throw ActivityCreationException.Network() }
    first.submit()
    runCurrent()

    val restored = form(handle.snapshot())
    assertEquals(fields, restored.uiState.value.fields)
    repository.beforeCreate = {}
    restored.submit()
    runCurrent()
    assertEquals(2, repository.requests.size)
    assertEquals(repository.requests[0], repository.requests[1])
    assertEquals(repository.requests.last().id, restored.consumeSaved())
  }

  @Test
  fun partialSchedulesAndTheirErrorsSurviveRestoration() = runTest {
    for ((fields, expected) in
        listOf(
            validFields.copy(date = day) to ActivityFormError.MISSING_TIME,
            validFields.copy(time = LocalTime.NOON) to ActivityFormError.MISSING_DATE,
        )) {
      val handle = SavedStateHandle()
      val first = form(handle)
      first.edit { fields }
      first.submit()
      val restored = form(handle.snapshot())
      assertEquals(fields, restored.uiState.value.fields)
      assertEquals(listOf(expected), restored.uiState.value.errors)
      restored.edit { it.copy(date = null, time = null) }
      assertTrue(restored.uiState.value.errors.isEmpty())
    }
    runCurrent()
    assertTrue(repository.requests.isEmpty())
  }

  @Test
  fun confirmedSaveRemainsPendingAfterRestorationUntilConsumed() = runTest {
    val handle = SavedStateHandle()
    val first = form(handle)
    first.edit { validFields }
    first.submit()
    runCurrent()
    val id = repository.requests.single().id
    assertEquals(id, first.uiState.value.pendingResult)

    val snapshot = handle.snapshot()
    val restored = form(snapshot)
    assertEquals(id, restored.uiState.value.pendingResult)
    restored.submit()
    runCurrent()
    assertEquals(1, repository.requests.size)
    assertEquals(id, restored.consumeSaved())
    assertNull(restored.uiState.value.pendingResult)
    assertNull(restored.consumeSaved())
    assertNull(form(snapshot.snapshot()).consumeSaved())
  }

  @Test
  fun inFlightSaveRestoresEditableAndReusesItsId() = runTest {
    val handle = SavedStateHandle()
    val gate = CompletableDeferred<Unit>()
    repository.beforeCreate = { gate.await() }
    val first = form(handle)
    first.edit { validFields }
    first.submit()
    runCurrent()
    assertTrue(first.uiState.value.saving)

    val restored = form(handle.snapshot())
    assertTrue(restored.uiState.value.canSubmit)
    assertNull(restored.uiState.value.pendingResult)
    repository.beforeCreate = {}
    restored.submit()
    runCurrent()
    assertEquals(2, repository.requests.size)
    assertEquals(repository.requests.first(), repository.requests.last())
    assertEquals(repository.requests.first().id, restored.consumeSaved())
    gate.complete(Unit)
    runCurrent()
  }

  @Test
  fun completedSaveIsNotReplayedAfterRestoration() = runTest {
    val handle = SavedStateHandle()
    val first = form(handle)
    first.edit { validFields }
    first.submit()
    runCurrent()
    assertEquals(repository.requests.single().id, first.consumeSaved())

    val restored = form(handle.snapshot())
    assertEquals(SuggestionSubmission.FINISHED, restored.uiState.value.submission)
    assertNull(restored.consumeSaved())
    restored.submit()
    runCurrent()
    assertEquals(1, repository.requests.size)
  }

  @Test
  fun cancelledSaveDoesNotReportFailureOrConsumeTheDraft() = runTest {
    val form = form()
    form.edit { validFields }
    val cancellation = CancellationException("cancel")
    var completion: Throwable? = null
    repository.beforeCreate = {
      currentCoroutineContext().job.invokeOnCompletion { completion = it }
      throw cancellation
    }
    form.submit()
    runCurrent()
    assertEquals(cancellation, completion)
    assertEquals(SuggestionSubmission.EDITING, form.uiState.value.submission)
    assertEquals(validFields, form.uiState.value.fields)
    assertNull(form.consumeSaved())
  }

  private fun SavedStateHandle.snapshot() = SavedStateHandle(keys().associateWith { get<Any?>(it) })

  private data class Request(val tripId: String, val id: String, val draft: ActivityDraft)

  private class RecordingRepository : SuggestionVoteRepository {
    private val fake = FakeActivityRepository()
    val requests = mutableListOf<Request>()
    var beforeCreate: suspend () -> Unit = {}
    var afterCreate: (SuggestionWithVote) -> SuggestionWithVote = { it }
    var result: SuggestionWithVote? = null

    suspend fun storedNames() = fake.observeActivities(TRIP_ID).first().map { it.name }

    override suspend fun createSuggestionWithVote(
        tripId: String,
        suggestionId: String,
        draft: ActivityDraft,
    ): SuggestionWithVote {
      requests += Request(tripId, suggestionId, draft)
      beforeCreate()
      return afterCreate(fake.createSuggestionWithVote(tripId, suggestionId, draft)).also {
        result = it
      }
    }
  }
}
