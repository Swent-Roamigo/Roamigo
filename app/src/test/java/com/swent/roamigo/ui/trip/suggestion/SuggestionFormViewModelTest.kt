// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.lifecycle.SavedStateHandle
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.toDomainInstant
import com.swent.roamigo.model.toFirebaseTimestamp
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityCreationException
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityDraftError
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.MAX_ACTIVITY_DESCRIPTION_LENGTH
import com.swent.roamigo.model.trip.activity.MAX_ACTIVITY_NAME_LENGTH
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.model.trip.activity.SuggestionWithVote
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.ui.navigationTestTrip
import com.swent.roamigo.ui.trip.activity.ActivityFormError
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.TRIP_ID
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.day
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.place
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.trip
import java.io.IOException
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

  private fun form(handle: SavedStateHandle = SavedStateHandle()) = boundForm(handle)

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
    val handle = SavedStateHandle()
    val form = form(handle)
    form.edit { validFields }
    lateinit var original: SuggestionWithVote
    repository.afterCreate = {
      original = it
      throw ActivityCreationException.Network()
    }
    form.submit()
    runCurrent()

    form.edit { it.copy(name = "Museum", date = day, time = LocalTime.NOON) }
    repository.afterCreate = { it }
    form.submit()
    runCurrent()

    assertEquals(2, repository.requests.size)
    assertEquals(repository.requests[0].id, repository.requests[1].id)
    assertEquals("Museum", repository.requests[1].draft.name)
    assertEquals(original, repository.result)
    assertEquals("Market", repository.result?.activity?.name)
    assertNull(repository.result?.activity?.startTime)
    assertEquals(listOf("Market"), repository.storedNames())
    assertEquals(
        SuggestionSubmission.ALREADY_SAVED,
        form.uiState.value.submission,
    )
    for (instance in listOf(form, form(handle.snapshot()))) {
      val state = instance.uiState.value
      assertEquals(SuggestionSubmission.ALREADY_SAVED, state.submission)
      assertEquals(R.string.suggestion_already_saved, state.submission.message)
      assertNull(state.pendingResult)
      assertNull(instance.consumeSaved())
      assertFalse(state.canSubmit)
      assertTrue(state.canClose)
      assertTrue(state.needsDiscard)
      assertEquals(
          validFields.copy(name = "Museum", date = day, time = LocalTime.NOON),
          state.fields,
      )
      instance.submit()
    }
    runCurrent()
    assertEquals(2, repository.requests.size)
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
  fun signInFailureAllowsEditingAndRetryAfterRestorationWithTheOriginalId() = runTest {
    val handle = SavedStateHandle()
    val first = form(handle)
    first.edit { validFields }
    repository.beforeCreate = { throw ActivityCreationException.NotAuthenticated() }
    first.submit()
    runCurrent()

    assertEquals(SuggestionSubmission.SIGN_IN, first.uiState.value.submission)
    assertEquals(validFields, first.uiState.value.fields)
    assertTrue(first.uiState.value.canSubmit)
    assertNull(handle.get<String>("completion"))
    assertTrue(repository.storedNames().isEmpty())
    val edited = validFields.copy(description = "Try the pastries")
    first.edit { edited }

    val restored = form(handle.snapshot())
    assertTrue(restored.uiState.value.canSubmit)
    assertEquals(edited, restored.uiState.value.fields)
    repository.beforeCreate = {}
    restored.submit()
    restored.submit()
    runCurrent()

    val originalId = repository.requests.first().id
    assertEquals(listOf(originalId, originalId), repository.requests.map { it.id })
    assertEquals(listOf("Market"), repository.storedNames())
    assertEquals(edited.description, repository.result?.activity?.description)
    assertEquals(originalId, repository.result?.vote?.suggestionId)
    assertEquals(repository.result?.activity?.linkedVoteId, repository.result?.vote?.uid)
    assertEquals(originalId, restored.consumeSaved())
  }

  @Test
  fun legacySignInCompletionRestoresAsEditable() {
    val handle = SavedStateHandle(mapOf("id" to "original"))
    form(handle).edit { validFields }
    handle["completion"] = SuggestionSubmission.SIGN_IN.name

    val restored = form(handle.snapshot())
    assertEquals(SuggestionSubmission.EDITING, restored.uiState.value.submission)
    assertEquals(validFields, restored.uiState.value.fields)
    assertTrue(restored.uiState.value.canSubmit)
  }

  @Test
  fun invalidStoredIdDisablesSubmissionAndAllowsExit() = runTest {
    val handle = SavedStateHandle(mapOf("id" to "invalid/id"))
    val first = form(handle)
    first.edit { validFields }
    first.submit()
    runCurrent()

    for (instance in listOf(first, form(handle.snapshot()))) {
      val state = instance.uiState.value
      assertEquals(SuggestionSubmission.INVALID_REQUEST, state.submission)
      assertEquals(R.string.suggestion_invalid_request, state.submission.message)
      assertEquals(validFields, state.fields)
      assertFalse(state.canSubmit)
      assertTrue(state.canClose)
      assertTrue(state.needsDiscard)
      assertNull(state.pendingResult)
      assertNull(instance.consumeSaved())
      repeat(2) { instance.submit() }
    }
    runCurrent()
    assertEquals("invalid/id", repository.requests.single().id)
    assertTrue(repository.storedNames().isEmpty())
  }

  @Test
  fun unexpectedFailureRemainsRetryable() = runTest {
    val form = form()
    form.edit { validFields }
    repository.beforeCreate = { error("unexpected") }
    form.submit()
    runCurrent()

    assertEquals(SuggestionSubmission.UNKNOWN, form.uiState.value.submission)
    assertTrue(form.uiState.value.canSubmit)
    repository.beforeCreate = {}
    form.submit()
    runCurrent()
    assertEquals(repository.requests.first(), repository.requests.last())
    assertEquals(repository.requests.first().id, form.consumeSaved())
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
    assertEquals(SuggestionFormResult.Saved(id), first.uiState.value.pendingResult)

    val snapshot = handle.snapshot()
    val restored = form(snapshot)
    assertEquals(SuggestionFormResult.Saved(id), restored.uiState.value.pendingResult)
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
    assertTrue(restored.uiState.value.canClose)
    assertFalse(restored.uiState.value.needsDiscard)
    assertNull(restored.uiState.value.pendingResult)
    assertNull(restored.consumeSaved())
    restored.submit()
    runCurrent()
    assertEquals(1, repository.requests.size)
  }

  @Test
  fun cancellingTheSubmitJobPreservesTheDraftWithoutFailureFeedback() = runTest {
    val handle = SavedStateHandle()
    val form = form(handle)
    form.edit { validFields }
    lateinit var caller: Job
    var completion: Throwable? = null
    repository.beforeCreate = {
      caller = currentCoroutineContext().job
      caller.invokeOnCompletion { completion = it }
      awaitCancellation()
    }
    form.submit()
    runCurrent()
    assertTrue(caller.isActive)
    assertTrue(form.uiState.value.saving)

    val cancellation = CancellationException("cancel caller")
    caller.cancel(cancellation)
    runCurrent()
    assertTrue(caller.isCancelled)
    assertEquals(cancellation, completion)
    assertEquals(SuggestionSubmission.EDITING, form.uiState.value.submission)
    assertNull(form.uiState.value.submission.message)
    assertEquals(validFields, form.uiState.value.fields)
    assertNull(form.consumeSaved())
    assertNull(handle.get<String>("completion"))

    repository.beforeCreate = {}
    form.submit()
    runCurrent()
    assertEquals(repository.requests.first(), repository.requests.last())
    assertEquals(repository.requests.first().id, form.consumeSaved())
  }

  @Test
  fun nestedTimeoutInAnActiveSubmitJobIsRetryable() = runTest {
    val form = form()
    form.edit { validFields }
    lateinit var caller: Job
    repository.beforeCreate = {
      caller = currentCoroutineContext().job
      withTimeout(100) { awaitCancellation() }
    }
    form.submit()
    runCurrent()
    assertTrue(caller.isActive)
    testScheduler.advanceTimeBy(100)
    runCurrent()

    assertTrue(caller.isCompleted)
    assertFalse(caller.isCancelled)
    assertEquals(SuggestionSubmission.NETWORK, form.uiState.value.submission)
    assertEquals(validFields, form.uiState.value.fields)
    assertTrue(form.uiState.value.canSubmit)
    assertNull(form.consumeSaved())

    repository.beforeCreate = {}
    form.submit()
    runCurrent()
    assertEquals(repository.requests.first(), repository.requests.last())
    assertEquals(repository.requests.first().id, form.consumeSaved())
  }

  @Test
  fun cancelledOperationAfterPersistenceRetriesTheOriginalPair() = runTest {
    val form = form()
    form.edit { validFields }
    lateinit var caller: Job
    lateinit var original: SuggestionWithVote
    repository.beforeCreate = { caller = currentCoroutineContext().job }
    repository.afterCreate = {
      original = it
      throw CancellationException("repository task cancelled")
    }
    form.submit()
    runCurrent()

    assertTrue(caller.isCompleted)
    assertFalse(caller.isCancelled)
    assertEquals(SuggestionSubmission.UNKNOWN, form.uiState.value.submission)
    assertEquals(validFields, form.uiState.value.fields)
    assertTrue(form.uiState.value.canSubmit)
    assertNull(form.consumeSaved())

    repository.afterCreate = { it }
    form.submit()
    runCurrent()
    assertEquals(repository.requests.first(), repository.requests.last())
    assertEquals(original, repository.result)
    assertEquals(listOf("Market"), repository.storedNames())
    assertEquals(original.activity.uid, form.consumeSaved())
  }

  private val original = AuthenticatedUser("member", "Original", null, null)
  private val replacement = AuthenticatedUser("other", "Replacement", null, null)
  private val auth = FakeAuthRepository(original, initiallySignedIn = true)
  private var today = trip.endDate
  private val currentTrip =
      navigationTestTrip(
              TRIP_ID,
              trip.name,
              memberIds = listOf(original.uid, replacement.uid),
          )
          .copy(endDate = trip.endDate.atStartOfDay(zone).toInstant().toFirebaseTimestamp())
  private var lookup: suspend () -> Trip? = { currentTrip }

  private fun boundForm(
      handle: SavedStateHandle = SavedStateHandle(),
      userId: String? = original.uid,
      repositoryAuth: AuthRepository = auth,
      readOnly: Boolean = false,
  ): SuggestionFormViewModel {
    val trips =
        object : TripRepository by FakeTripRepository() {
          override suspend fun getCurrentTrip(tripId: String): Trip? {
            assertEquals(TRIP_ID, tripId)
            return lookup()
          }
        }
    return SuggestionFormViewModel(
        repository,
        TRIP_ID,
        trip,
        handle,
        SuggestionFormSession(repositoryAuth, trips, userId, readOnly),
        zone,
        today = { today },
    )
  }

  @Test
  fun submittingTheDayAfterOpeningOnTheLastTripDayKeepsTheDraftAndId() = runTest {
    val handle = SavedStateHandle()
    val form = boundForm(handle)
    form.edit { validFields }
    val id = handle.get<String>("id")
    today = today.plusDays(1)

    form.submit()
    runCurrent()

    assertEquals(SuggestionSubmission.TRIP_UNWRITABLE, form.uiState.value.submission)
    assertEquals(validFields, form.uiState.value.fields)
    assertEquals(id, handle.get<String>("id"))
    assertTrue(form.uiState.value.canClose)
    assertTrue(form.uiState.value.needsDiscard)
    assertTrue(repository.requests.isEmpty())

    lookup = {
      currentTrip.copy(endDate = today.atStartOfDay(zone).toInstant().toFirebaseTimestamp())
    }
    form.submit()
    runCurrent()
    assertEquals(id, repository.requests.single().id)
    assertEquals(id, form.consumeSaved())
  }

  @Test
  fun shortenedTripEndDateIsCheckedEvenWhenFormDatesAreStillValid() = runTest {
    val form = boundForm()
    form.edit { validFields }
    lookup = {
      currentTrip.copy(
          endDate = today.minusDays(1).atStartOfDay(zone).toInstant().toFirebaseTimestamp()
      )
    }

    form.submit()
    runCurrent()

    assertEquals(SuggestionSubmission.TRIP_UNWRITABLE, form.uiState.value.submission)
    assertTrue(repository.requests.isEmpty())
  }

  @Test
  fun confirmedUnavailableTripPreventsWrites() = runTest {
    val form = boundForm()
    form.edit { validFields }
    lookup = { null }

    form.submit()
    runCurrent()

    assertEquals(SuggestionSubmission.TRIP_UNWRITABLE, form.uiState.value.submission)
    assertTrue(form.uiState.value.canSubmit)
    assertEquals(validFields, form.uiState.value.fields)
    assertTrue(repository.requests.isEmpty())
  }

  @Test
  fun failedTripVerificationPreservesDraftAndRetriesWithOriginalId() = runTest {
    val handle = SavedStateHandle()
    val form = boundForm(handle)
    form.edit { validFields }
    val id = handle.get<String>("id")

    for (failure in listOf(IOException("offline"), IllegalStateException("pending trip changes"))) {
      lookup = { throw failure }

      form.submit()
      runCurrent()

      assertEquals(SuggestionSubmission.TRIP_CHECK_FAILED, form.uiState.value.submission)
      assertTrue(form.uiState.value.canSubmit)
      assertEquals(validFields, form.uiState.value.fields)
      assertEquals(id, handle.get<String>("id"))
      assertTrue(repository.requests.isEmpty())
    }

    lookup = { currentTrip }
    form.submit()
    runCurrent()
    assertEquals(id, repository.requests.single().id)
    assertEquals(id, form.consumeSaved())
  }

  @Test
  fun failedTripLookupCannotShowFeedbackAfterAnAccountChange() = runTest {
    val form = boundForm(repositoryAuth = laggingAuth())
    val gate = CompletableDeferred<Unit>()
    lookup = {
      gate.await()
      throw IOException("offline")
    }
    form.edit { validFields }
    form.submit()
    runCurrent()
    assertTrue(form.uiState.value.saving)

    auth.setCurrentAccount(replacement)
    gate.complete(Unit)
    runCurrent()

    assertTrue(form.uiState.value.accountInvalidated)
    assertNull(form.uiState.value.submission.message)
    assertEquals(SuggestionFields(), form.uiState.value.fields)
    assertTrue(repository.requests.isEmpty())
  }

  @Test
  fun explicitReadOnlyRestrictionPreventsEvenTheTripLookup() = runTest {
    val form = boundForm(readOnly = true)
    form.edit { validFields }
    lookup = { throw AssertionError("read-only form should not look up its trip") }

    form.submit()
    runCurrent()

    assertEquals(SuggestionSubmission.TRIP_UNWRITABLE, form.uiState.value.submission)
    assertTrue(repository.requests.isEmpty())
  }

  @Test
  fun tripLookupAndSubmissionAreOneInFlightOperation() = runTest {
    val form = boundForm()
    val gate = CompletableDeferred<Unit>()
    var lookups = 0
    lookup = {
      lookups++
      gate.await()
      currentTrip
    }
    form.edit { validFields }

    form.submit()
    runCurrent()
    assertTrue(form.uiState.value.saving)
    assertFalse(form.uiState.value.canClose)
    form.submit()
    runCurrent()
    assertEquals(1, lookups)
    assertTrue(repository.requests.isEmpty())

    gate.complete(Unit)
    runCurrent()
    assertEquals(repository.requests.single().id, form.consumeSaved())
  }

  @Test
  fun observedSignOutCancelsSuspendedTripValidationWithoutWriting() = runTest {
    val form = boundForm()
    var cancelled = false
    lookup = {
      try {
        awaitCancellation()
      } finally {
        cancelled = true
      }
    }
    form.edit { validFields }
    form.submit()
    runCurrent()

    auth.signOut()
    runCurrent()

    assertTrue(cancelled)
    assertTrue(form.uiState.value.accountInvalidated)
    assertTrue(repository.requests.isEmpty())
  }

  @Test
  fun accountIsRecheckedAfterSuspendedLookupEvenBeforeTheObserverUpdates() = runTest {
    val form = boundForm(repositoryAuth = laggingAuth())
    val gate = CompletableDeferred<Unit>()
    lookup = {
      gate.await()
      currentTrip
    }
    form.edit { validFields }
    form.submit()
    runCurrent()

    auth.setCurrentAccount(replacement)
    gate.complete(Unit)
    runCurrent()

    assertTrue(form.uiState.value.accountInvalidated)
    assertEquals(SuggestionFields(), form.uiState.value.fields)
    assertTrue(repository.requests.isEmpty())
  }

  @Test
  fun switchingAccountsCancelsPendingSubmissionAndCannotReactivateTheDraft() = runTest {
    val handle = SavedStateHandle()
    val form = boundForm(handle)
    var cancelled = false
    repository.beforeCreate = {
      try {
        awaitCancellation()
      } finally {
        cancelled = true
      }
    }
    form.edit { validFields }
    form.submit()
    runCurrent()
    assertEquals(1, repository.requests.size)

    auth.setCurrentAccount(replacement)
    runCurrent()
    assertTrue(cancelled)
    assertNull(form.consumeSaved())
    assertEquals(SuggestionFields(), form.uiState.value.fields)
    auth.setCurrentAccount(original)
    form.edit { validFields }
    form.submit()
    runCurrent()
    assertTrue(form.uiState.value.accountInvalidated)
    assertEquals(SuggestionFields(), form.uiState.value.fields)
    assertEquals(1, repository.requests.size)
    assertTrue(boundForm(handle.snapshot()).uiState.value.accountInvalidated)
  }

  @Test
  fun accountChangeBeforeTheSubmitCoroutineRunsSkipsTheTripRepository() = runTest {
    val form = boundForm(repositoryAuth = laggingAuth())
    form.edit { validFields }
    lookup = { throw AssertionError("stale submission reached trip lookup") }

    form.submit()
    auth.setCurrentAccount(replacement)
    runCurrent()

    assertTrue(form.uiState.value.accountInvalidated)
    assertTrue(repository.requests.isEmpty())
  }

  @Test
  fun committedPairCannotDeliverSuccessAfterAuthChangesBeforeTheObserver() = runTest {
    val form = boundForm(repositoryAuth = laggingAuth())
    form.edit { validFields }
    repository.afterCreate = { pair ->
      auth.setCurrentAccount(replacement)
      pair
    }

    form.submit()
    runCurrent()

    assertEquals(listOf("Market"), repository.storedNames())
    assertTrue(form.uiState.value.accountInvalidated)
    assertNull(form.consumeSaved())
  }

  @Test
  fun repositoryFailuresFromAnOldAccountCannotRestoreItsDraftOrFeedback() = runTest {
    val failures =
        listOf(
            CancellationException("remote task interrupted"),
            ActivityCreationException.Validation(listOf(ActivityDraftError.BlankLocationName)),
            ActivityCreationException.NotAuthenticated(),
        )
    for (failure in failures) {
      auth.setCurrentAccount(original)
      val form = boundForm(repositoryAuth = laggingAuth())
      form.edit { validFields }
      repository.beforeCreate = {
        auth.setCurrentAccount(replacement)
        throw failure
      }

      form.submit()
      runCurrent()

      assertTrue(form.uiState.value.accountInvalidated)
      assertEquals(SuggestionFields(), form.uiState.value.fields)
      assertNull(form.uiState.value.submission.message)
    }
  }

  @Test
  fun pendingResultCannotBeConsumedByAReplacementAccount() = runTest {
    val handle = SavedStateHandle()
    val form = boundForm(handle, repositoryAuth = laggingAuth())
    form.edit { validFields }
    form.submit()
    runCurrent()
    assertNotNull(form.uiState.value.pendingResult)

    auth.setCurrentAccount(replacement)

    assertNull(form.consumeSaved())
    assertNull(form.uiState.value.pendingResult)
    assertTrue(form.uiState.value.accountInvalidated)
    auth.setCurrentAccount(original)
    assertNull(boundForm(handle.snapshot()).consumeSaved())
  }

  private fun laggingAuth(): AuthRepository {
    val observer = MutableStateFlow<AuthenticatedUser?>(original)
    return object : AuthRepository by auth {
      override fun observeCurrentUser() = observer
    }
  }

  @Test
  fun restorationRequiresTheOriginalAccountAndKeepsItsDraftAndId() = runTest {
    val handle = SavedStateHandle()
    boundForm(handle).edit { validFields }
    val originalId = handle.get<String>("id")
    val restoredHandle = handle.snapshot()
    auth.setCurrentAccount(replacement)
    val wrongAccount = boundForm(restoredHandle.snapshot())
    val missingAccount = boundForm(restoredHandle.snapshot(), userId = null)
    listOf(wrongAccount, missingAccount).forEach {
      assertTrue(it.uiState.value.accountInvalidated)
      assertEquals(SuggestionFields(), it.uiState.value.fields)
      it.submit()
    }
    runCurrent()
    assertTrue(repository.requests.isEmpty())

    auth.setCurrentAccount(original)
    val restored = boundForm(restoredHandle)
    assertEquals(validFields, restored.uiState.value.fields)
    restored.submit()
    runCurrent()
    assertEquals(originalId, restored.consumeSaved())
  }

  private fun SavedStateHandle.snapshot() = SavedStateHandle(keys().associateWith { get<Any?>(it) })

  private data class Request(val tripId: String, val id: String, val draft: ActivityDraft)

  private class RecordingRepository(
      private val fake: FakeActivityRepository = FakeActivityRepository(currentUserId = "member"),
  ) : SuggestionVoteRepository by fake {
    val requests = mutableListOf<Request>()
    var beforeCreate: suspend () -> Unit = {}
    var afterCreate: (SuggestionWithVote) -> SuggestionWithVote = { it }
    var result: SuggestionWithVote? = null

    suspend fun storedNames() = fake.observeActivities(TRIP_ID).first().map { it.name }

    override suspend fun createSuggestionWithVote(
        tripId: String,
        suggestionId: String,
        draft: ActivityDraft,
        expectedAuthorId: String,
    ): SuggestionWithVote {
      requests += Request(tripId, suggestionId, draft)
      beforeCreate()
      return afterCreate(
              fake.createSuggestionWithVote(tripId, suggestionId, draft, expectedAuthorId)
          )
          .also { result = it }
    }
  }
}
