// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.creation

import androidx.lifecycle.SavedStateHandle
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.destination.FakeDestinationRepository
import com.swent.roamigo.model.destination.destinationFixture
import com.swent.roamigo.model.destination.sampleDestination
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripCreationException
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.TripRepository
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CreateTripViewModelTest {
  private val dispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun restoredUncertainSubmissionRetriesSameId() = runTest {
    val repository = RecordingRepository().apply { gate = CompletableDeferred() }
    val saved = SavedStateHandle()
    val first = draftViewModel(repository, saved)
    first.toggleDestination(sampleDestination("Lisbon"))
    first.createTrip()
    runCurrent()
    val initialId = repository.requests.single().first
    repository.gate = null
    val restored = draftViewModel(repository, saved)
    restored.createTrip()
    advanceUntilIdle()
    assertEquals(initialId, repository.requests.last().first)
    assertEquals(initialId, restored.uiState.value.createdTripId)
  }

  @Test
  fun restoredSubmissionWithAMissingOrUnknownZoneRetriesSameId() = runTest {
    for (zone in listOf(null, "Not/AZone")) {
      val repository = RecordingRepository().apply { gate = CompletableDeferred() }
      val saved = SavedStateHandle()
      val first = draftViewModel(repository, saved)
      first.toggleDestination(sampleDestination("Lisbon"))
      first.createTrip()
      runCurrent()
      val initialId = repository.requests.single().first
      repository.gate = null
      if (zone == null) saved.remove<String>(CreateTripSavedStateKeys.SUBMISSION_ZONE)
      else saved[CreateTripSavedStateKeys.SUBMISSION_ZONE] = zone

      val restored = draftViewModel(repository, processDeath(saved))
      restored.createTrip()
      advanceUntilIdle()

      assertEquals("zone $zone", initialId, repository.requests.last().first)
    }
  }

  @Test
  fun submissionSavedWithoutADraftIsNotReused() = runTest {
    val repository = RecordingRepository()
    val saved =
        SavedStateHandle(
            mapOf(
                CreateTripSavedStateKeys.SUBMISSION_ID to "stale-id",
                CreateTripSavedStateKeys.SUBMISSION_ZONE to ZoneId.systemDefault().id,
            )
        )
    val viewModel = draftViewModel(repository, saved)

    assertFalse(saved.contains(CreateTripSavedStateKeys.SUBMISSION_ID))
    assertFalse(saved.contains(CreateTripSavedStateKeys.SUBMISSION_ZONE))
    viewModel.toggleDestination(sampleDestination("Lisbon"))
    viewModel.createTrip()
    advanceUntilIdle()
    assertNotEquals("stale-id", repository.requests.single().first)
  }

  @Test
  fun editIgnoredWhileSubmittingDoesNotRewriteTheSavedDraft() = runTest {
    val repository = RecordingRepository().apply { gate = CompletableDeferred() }
    val saved = SavedStateHandle()
    val viewModel = draftViewModel(repository, saved)
    viewModel.toggleDestination(sampleDestination("Lisbon"))
    viewModel.createTrip()
    runCurrent()
    // Marks the saved state so a rewrite would show.
    saved.remove<Any?>(CreateTripSavedStateKeys.DESTINATION_IDS)

    viewModel.toggleDestination(sampleDestination("Porto"))

    assertFalse(saved.contains(CreateTripSavedStateKeys.DESTINATION_IDS))
  }

  @Test
  fun changedRestoredSubmissionUsesNewId() = runTest {
    val repository = RecordingRepository().apply { gate = CompletableDeferred() }
    val saved = SavedStateHandle()
    val first = draftViewModel(repository, saved)
    first.toggleDestination(sampleDestination("Lisbon"))
    first.createTrip()
    runCurrent()
    val initialId = repository.requests.single().first
    repository.gate = null
    val restored = draftViewModel(repository, saved)
    restored.toggleDestination(sampleDestination("Porto"))
    restored.createTrip()
    advanceUntilIdle()
    assertNotEquals(initialId, repository.requests.last().first)
  }

  @Test
  fun initialStateHasNoSelectedDestinations() {
    val viewModel =
        createTestCreateTripViewModel(
            repository = com.swent.roamigo.model.trip.FakeTripRepository(),
            destinationRepository = FakeDestinationRepository(),
        )

    assertTrue(viewModel.uiState.value.selectedDestinations.isEmpty())
    assertEquals(DestinationSearchStatus.INITIAL, viewModel.uiState.value.destinationSearchStatus)
  }

  @Test
  fun addingAndRemovingStructuredDestinationsKeepsIdentityAndRouteOrder() {
    val viewModel =
        createTestCreateTripViewModel(
            repository = com.swent.roamigo.model.trip.FakeTripRepository(),
            destinationRepository = FakeDestinationRepository(),
        )
    val lisbon = destinationFixture("geonames:2267057", "Lisbon", "Portugal", "PT", 2267057)
    val porto = destinationFixture("geonames:2735943", "Porto", "Portugal", "PT", 2735943)
    val paris = destinationFixture("geonames:2988507", "Paris", "France", "FR", 2988507)

    viewModel.toggleDestination(lisbon)
    viewModel.toggleDestination(porto)
    viewModel.toggleDestination(paris)
    viewModel.removeDestination(porto)

    assertEquals(listOf(lisbon, paris), viewModel.uiState.value.selectedDestinations)
    viewModel.toggleDestination(lisbon)
    assertEquals(listOf(paris), viewModel.uiState.value.selectedDestinations)
  }

  @Test
  fun creationMapsOrderedSuggestionsDatesAndOptionsAndPersistsAuthenticatedOwner() = runTest {
    val repository = RecordingRepository()
    val zone = ZoneId.of("Europe/Zurich")
    val viewModel = createTestCreateTripViewModel(repository, zone, FakeDestinationRepository())
    val start = LocalDate.of(LocalDate.now().year + 1, 3, 27)
    val end = start.plusDays(4)
    listOf("Prague", "Lisbon", "Barcelona", "Porto")
        .map(::sampleDestination)
        .forEach(viewModel::toggleDestination)
    viewModel.selectDate(start)
    viewModel.selectDate(end)

    viewModel.createTrip()
    advanceUntilIdle()

    val (id, draft) = repository.requests.single()
    assertEquals("Prague → Lisbon → Barcelona → Porto", draft.name)
    assertEquals(
        // Each destination keeps the id of the city it was picked from.
        listOf(
                TripLocation(50.0755, 14.4378, "Prague", "CZ"),
                TripLocation(38.7223, -9.1393, "Lisbon", "PT"),
                TripLocation(41.3874, 2.1686, "Barcelona", "ES"),
                TripLocation(41.1579, -8.6291, "Porto", "PT"),
            )
            .map { it.copy(destinationId = sampleDestination(it.name).stableId) },
        draft.destinations,
    )
    assertEquals(start.atStartOfDay(zone).toInstant(), draft.startDate)
    assertEquals(end.atStartOfDay(zone).toInstant(), draft.endDate)
    // The flow no longer asks for these: every new trip is a group trip that members join later.
    assertFalse(draft.flexibleDates)
    assertEquals(TravelMode.GROUP, draft.travelMode)
    assertEquals(DEFAULT_GROUP_SIZE, draft.travelerCount)
    assertTrue(draft.validate().isEmpty())
    assertEquals(id, viewModel.uiState.value.createdTripId)
    assertFalse(viewModel.uiState.value.isSubmitting)
    assertNull(viewModel.uiState.value.creationError)
    assertFalse(viewModel.uiState.value.canCreateTrip)
    assertEquals("owner", repository.getTrips().single().ownerId)
    assertEquals(listOf("owner"), repository.getTrips().single().memberIds)
    viewModel.createTrip()
    advanceUntilIdle()
    assertEquals(1, repository.requests.size)
  }

  @Test
  fun invalidDestinationsAreHandledBeforeSaving() = runTest {
    val repository = RecordingRepository()
    val viewModel =
        createTestCreateTripViewModel(
            repository,
            destinationRepository = FakeDestinationRepository(),
        )
    viewModel.toggleDestination(sampleDestination("Lisbon").copy(name = ""))
    viewModel.createTrip()
    advanceUntilIdle()
    assertTrue(repository.requests.isEmpty())
    assertTrue(viewModel.uiState.value.selectedDestinations.isEmpty())

    viewModel.toggleDestination(sampleDestination("Porto"))
    viewModel.createTrip()
    advanceUntilIdle()
    assertEquals("Porto", repository.requests.single().second.name)
  }

  @Test
  fun pendingSubmissionIgnoresRepeatedTapsAndFreezesDraft() = runTest {
    val repository = RecordingRepository().apply { gate = CompletableDeferred() }
    val viewModel =
        createTestCreateTripViewModel(
            repository,
            destinationRepository = FakeDestinationRepository(),
        )
    viewModel.toggleDestination(sampleDestination("Lisbon"))
    viewModel.createTrip()
    viewModel.createTrip()
    runCurrent()
    assertTrue(viewModel.uiState.value.isSubmitting)
    assertFalse(viewModel.uiState.value.canCreateTrip)
    val pendingState = viewModel.uiState.value
    viewModel.toggleDestination(sampleDestination("Porto"))
    viewModel.removeDestination(sampleDestination("Lisbon"))
    viewModel.updateDestinationQuery("Porto")
    viewModel.selectDate(LocalDate.now().plusDays(10))
    viewModel.showNextMonth()
    viewModel.showPreviousMonth()
    viewModel.createTrip()
    assertEquals(pendingState, viewModel.uiState.value)
    assertEquals(1, repository.requests.size)
    repository.gate!!.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, repository.getTrips().size)
  }

  @Test
  fun typedFailurePreservesDraftAndRetryReusesIdAndPayload() = runTest {
    val repository = RecordingRepository().apply { failure = TripCreationException.Network() }
    val viewModel =
        createTestCreateTripViewModel(
            repository,
            destinationRepository = FakeDestinationRepository(),
        )
    viewModel.toggleDestination(sampleDestination("Lisbon"))
    viewModel.createTrip()
    advanceUntilIdle()
    assertSame(repository.failure, viewModel.uiState.value.creationError)
    assertEquals(listOf(sampleDestination("Lisbon")), viewModel.uiState.value.selectedDestinations)
    assertFalse(viewModel.uiState.value.isSubmitting)
    assertTrue(viewModel.uiState.value.canCreateTrip)
    repository.failure = null
    viewModel.createTrip()
    advanceUntilIdle()
    assertEquals(repository.requests[0], repository.requests[1])
    assertEquals(1, repository.getTrips().size)
  }

  @Test
  fun editingAfterFailureCreatesANewSubmission() = runTest {
    val repository = RecordingRepository().apply { failure = TripCreationException.Network() }
    val viewModel =
        createTestCreateTripViewModel(
            repository,
            destinationRepository = FakeDestinationRepository(),
        )
    viewModel.toggleDestination(sampleDestination("Lisbon"))
    viewModel.createTrip()
    advanceUntilIdle()
    viewModel.toggleDestination(sampleDestination("Porto"))
    repository.failure = null
    viewModel.createTrip()
    advanceUntilIdle()
    assertNotEquals(repository.requests[0].first, repository.requests[1].first)
    assertEquals("Lisbon → Porto", repository.requests[1].second.name)
  }

  @Test
  fun authenticationAndPermissionFailuresNeverReportSuccess() = runTest {
    listOf(TripCreationException.NotAuthenticated(), TripCreationException.PermissionDenied())
        .forEach { failure ->
          val repository = RecordingRepository().apply { this.failure = failure }
          val viewModel =
              createTestCreateTripViewModel(
                  repository,
                  destinationRepository = FakeDestinationRepository(),
              )
          viewModel.toggleDestination(sampleDestination("Lisbon"))
          viewModel.createTrip()
          advanceUntilIdle()
          assertSame(failure, viewModel.uiState.value.creationError)
          assertNull(viewModel.uiState.value.createdTripId)
          assertFalse(viewModel.uiState.value.isSubmitting)
          assertTrue(repository.getTrips().isEmpty())
        }
  }

  @Test
  fun unexpectedFailureIsWrappedButCancellationIsNotShownAsAnError() = runTest {
    val repository = RecordingRepository().apply { failure = IllegalStateException("unexpected") }
    val viewModel =
        createTestCreateTripViewModel(
            repository,
            destinationRepository = FakeDestinationRepository(),
        )
    viewModel.toggleDestination(sampleDestination("Lisbon"))
    viewModel.createTrip()
    advanceUntilIdle()
    assertTrue(viewModel.uiState.value.creationError is TripCreationException.Unknown)
    assertSame(repository.failure, viewModel.uiState.value.creationError?.cause)
    repository.failure = CancellationException("cancelled")
    viewModel.createTrip()
    advanceUntilIdle()
    assertNull(viewModel.uiState.value.creationError)
    assertNull(viewModel.uiState.value.createdTripId)
    assertFalse(viewModel.uiState.value.isSubmitting)
  }

  @Test
  fun invalidGeoNamesCountryCodesAreOmittedFromTripDraft() = runTest {
    listOf("", "pt", "PRT", "P1").forEach { code ->
      val repository = RecordingRepository()
      val viewModel =
          createTestCreateTripViewModel(
              repository,
              destinationRepository = FakeDestinationRepository(),
          )

      viewModel.toggleDestination(sampleDestination("Lisbon").copy(countryCode = code))
      viewModel.createTrip()
      advanceUntilIdle()

      val draft = repository.requests.single().second

      assertNull(
          "Invalid country code '$code' should be omitted",
          draft.destinations.single().countryCode,
      )
    }
  }

  @Test
  fun recreatedFromSavedStateAloneGetsSelectionsBack() {
    val saved = SavedStateHandle()
    val first = draftViewModel(savedStateHandle = saved)
    val start = LocalDate.now().plusMonths(2)
    first.toggleDestination(sampleDestination("Lisbon"))
    first.toggleDestination(sampleDestination("Porto"))
    first.selectDate(start)
    first.selectDate(start.plusDays(4))

    val restored = draftViewModel(savedStateHandle = processDeath(saved))

    val before = first.uiState.value
    val after = restored.uiState.value
    assertEquals(before.selectedDestinations, after.selectedDestinations)
    assertEquals(start, after.startDate)
    assertEquals(start.plusDays(4), after.endDate)
    assertFalse(after.isSelectingEndDate)
    assertEquals(java.time.YearMonth.from(start), after.visibleMonth)
    assertFalse(after.draftRestoreFailed)
  }

  @Test
  fun recreatedFromSavedStateKeepsAHalfSelectedRange() {
    val saved = SavedStateHandle()
    val first = draftViewModel(savedStateHandle = saved)
    val start = LocalDate.now().plusDays(10)
    first.selectDate(start)

    val restored = draftViewModel(savedStateHandle = processDeath(saved))
    restored.selectDate(start.plusDays(3))

    assertEquals(start, restored.uiState.value.startDate)
    assertEquals(start.plusDays(3), restored.uiState.value.endDate)
  }

  @Test
  fun draftSavedWithTheRemovedTripOptionsIsRestoredAndCreatesAGroupTrip() = runTest {
    val repository = RecordingRepository()
    val saved = SavedStateHandle()
    draftViewModel(repository, saved).toggleDestination(sampleDestination("Lisbon"))
    // Keys written by earlier versions, which also asked for flexible dates and travelers.
    val (flexibleDates, travelMode, travelerCount) = CreateTripSavedStateKeys.REMOVED
    saved[flexibleDates] = true
    saved[travelMode] = "SOLO"
    saved[travelerCount] = 1

    val restored = draftViewModel(repository, processDeath(saved))
    assertFalse(restored.uiState.value.draftRestoreFailed)
    assertEquals(listOf(sampleDestination("Lisbon")), restored.uiState.value.selectedDestinations)
    restored.createTrip()
    advanceUntilIdle()

    // The old choices are ignored: they never changed anything.
    val draft = repository.requests.single().second
    assertFalse(draft.flexibleDates)
    assertEquals(TravelMode.GROUP, draft.travelMode)
    assertEquals(DEFAULT_GROUP_SIZE, draft.travelerCount)
  }

  @Test
  fun clearingADraftAlsoRemovesTheKeysOfRemovedOptions() {
    val saved = SavedStateHandle(CreateTripSavedStateKeys.REMOVED.associateWith { "old" })
    draftViewModel(savedStateHandle = saved).toggleDestination(sampleDestination("Lisbon"))

    saved.clearTripDraft()

    assertTrue(CreateTripSavedStateKeys.REMOVED.none { saved.contains(it) })
  }

  @Test
  fun unreadableSavedDraftIsClearedAndReported() {
    val saved = SavedStateHandle()
    draftViewModel(savedStateHandle = saved).toggleDestination(sampleDestination("Lisbon"))
    saved[CreateTripSavedStateKeys.START_DATE] = "not a date"
    saved[CreateTripSavedStateKeys.SUBMISSION_ID] = "stale-id"

    val restored = draftViewModel(savedStateHandle = saved)

    assertTrue(restored.uiState.value.draftRestoreFailed)
    assertTrue(restored.uiState.value.selectedDestinations.isEmpty())
    val clearedKeys =
        CreateTripSavedStateKeys.DRAFT +
            CreateTripSavedStateKeys.SUBMISSION_ID +
            CreateTripSavedStateKeys.SUBMISSION_ZONE
    assertTrue(clearedKeys.none { saved.contains(it) })
  }

  @Test
  fun createdTripStillOpensWhenTheDraftIsUnreadable() = runTest {
    val repository = RecordingRepository()
    val saved = SavedStateHandle()
    val first = draftViewModel(repository, saved)
    first.toggleDestination(sampleDestination("Lisbon"))
    first.createTrip()
    advanceUntilIdle()
    val createdId = first.uiState.value.createdTripId
    saved[CreateTripSavedStateKeys.START_DATE] = "not a date"

    val restored = draftViewModel(repository, processDeath(saved))

    assertEquals(createdId, restored.uiState.value.createdTripId)
    assertFalse(restored.uiState.value.draftRestoreFailed)
    restored.createTrip()
    advanceUntilIdle()
    assertEquals(1, repository.requests.size)
  }

  @Test
  fun inconsistentSavedDestinationsAreReported() {
    val saved = SavedStateHandle()
    draftViewModel(savedStateHandle = saved).toggleDestination(sampleDestination("Lisbon"))
    saved[CreateTripSavedStateKeys.DESTINATION_LATITUDES] = doubleArrayOf()

    val restored = draftViewModel(savedStateHandle = saved)

    assertTrue(restored.uiState.value.draftRestoreFailed)
    assertTrue(restored.uiState.value.selectedDestinations.isEmpty())
  }

  @Test
  fun typingASearchAfterAFailedRestoreHidesTheMessage() {
    val viewModel =
        draftViewModel(
            savedStateHandle =
                SavedStateHandle(mapOf(CreateTripSavedStateKeys.START_DATE to "not a date"))
        )
    assertTrue(viewModel.uiState.value.draftRestoreFailed)

    viewModel.updateDestinationQuery("L")

    assertFalse(viewModel.uiState.value.draftRestoreFailed)
  }

  @Test
  fun editingAfterAFailedRestoreHidesTheMessageAndSavesAgain() {
    val saved = SavedStateHandle(mapOf(CreateTripSavedStateKeys.START_DATE to "not a date"))
    val viewModel = draftViewModel(savedStateHandle = saved)
    assertTrue(viewModel.uiState.value.draftRestoreFailed)

    viewModel.toggleDestination(sampleDestination("Lisbon"))

    assertFalse(viewModel.uiState.value.draftRestoreFailed)
    val restored = draftViewModel(savedStateHandle = processDeath(saved))
    assertEquals(
        listOf(sampleDestination("Lisbon")),
        restored.uiState.value.selectedDestinations,
    )
  }

  @Test
  fun draftEditedAfterAFailedSubmissionUsesNewIdAfterRestore() = runTest {
    val repository = RecordingRepository().apply { failure = IllegalStateException("offline") }
    val saved = SavedStateHandle()
    val first = draftViewModel(repository, saved)
    first.toggleDestination(sampleDestination("Lisbon"))
    first.createTrip()
    advanceUntilIdle()
    val failedId = repository.requests.single().first
    first.toggleDestination(sampleDestination("Porto"))
    repository.failure = null

    val restored = draftViewModel(repository, processDeath(saved))
    restored.createTrip()
    advanceUntilIdle()

    assertEquals(2, restored.uiState.value.selectedDestinations.size)
    assertNotEquals(failedId, repository.requests.last().first)
  }

  private fun draftViewModel(
      repository: TripRepository = RecordingRepository(),
      savedStateHandle: SavedStateHandle,
  ) =
      createTestCreateTripViewModel(
          repository,
          destinationRepository = FakeDestinationRepository(),
          savedStateHandle = savedStateHandle,
      )

  /** Keeps only what the handle holds, as Android does when it recreates the process. */
  private fun processDeath(handle: SavedStateHandle) =
      SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) })

  private class RecordingRepository(
      private val delegate: TripRepository = FakeTripRepository(currentUserId = "owner")
  ) : TripRepository by delegate {
    val requests = mutableListOf<Pair<String, TripDraft>>()
    var failure: Exception? = null
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun createTrip(tripId: String, draft: TripDraft): Trip {
      requests += tripId to draft
      gate?.await()
      failure?.let { throw it }
      return delegate.createTrip(tripId, draft)
    }
  }
}
