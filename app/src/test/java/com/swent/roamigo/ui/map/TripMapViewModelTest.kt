// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.photo.FakePhotoRepository
import com.swent.roamigo.model.photo.PhotoRepository
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripPlanRead
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import com.swent.roamigo.model.trip.activity.ActivitySnapshotSource
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.PayloadActivityRepository
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.ui.photos.PhotographerNamesState
import com.swent.roamigo.ui.trip.TripActivityState
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TripMapViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val store = ViewModelStore()

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @After
  fun tearDown() {
    store.clear()
    dispatcher.scheduler.runCurrent()
    Dispatchers.resetMain()
  }

  @Test
  fun initialLoad_goesFromLoadingToLoaded() = runTest {
    val trip = trip(TRIP_ID, listOf(PARIS))
    val pendingTrips = CompletableDeferred<List<Trip>>()
    val viewModel = createViewModel(repository { pendingTrips.await() })

    runCurrent()
    assertEquals(TripMapUiState.Loading, viewModel.uiState.value)

    pendingTrips.complete(listOf(trip(OTHER_TRIP_ID), trip))
    advanceUntilIdle()

    assertEquals(
        TripMapUiState.Loaded(
            trip = trip,
            viewport = TripMapViewport.Centered(PARIS.latitude, PARIS.longitude),
            members = mapOf(ALICE.uid to MemberDisplayInfo("Alice", "A", ALICE_AVATAR)),
            activitiesLoadState = ActivitiesLoadState.LOADED,
            photosLoadState = PhotosLoadState.LOADED,
            resolvedMemberNames = mapOf(ALICE.uid to "Alice"),
        ),
        viewModel.uiState.value,
    )
  }

  @Test
  fun failedLoad_showsError_andRetryLoadsTheTrip() = runTest {
    val trip = trip(TRIP_ID, listOf(PARIS))
    val retryResult = CompletableDeferred<List<Trip>>()
    var requests = 0
    val viewModel =
        createViewModel(
            repository {
              requests++
              if (requests == 1) throw IllegalStateException("Load failed")
              retryResult.await()
            }
        )
    advanceUntilIdle()
    assertEquals(
        TripMapUiState.Error(TripMapViewModel.LOAD_FAILED_MESSAGE),
        viewModel.uiState.value,
    )

    viewModel.retryTrip()
    runCurrent()
    assertEquals(TripMapUiState.Loading, viewModel.uiState.value)

    retryResult.complete(listOf(trip))
    advanceUntilIdle()

    assertEquals(2, requests)
    assertTrue(viewModel.uiState.value is TripMapUiState.Loaded)
    assertEquals(trip, (viewModel.uiState.value as TripMapUiState.Loaded).trip)
  }

  @Test
  fun failedLoad_showsFixedMessage_insteadOfTheTechnicalOne() = runTest {
    val viewModel =
        createViewModel(
            FakeTripRepository(
                failure = IllegalStateException("FirebaseFirestoreException: PERMISSION_DENIED")
            )
        )

    advanceUntilIdle()

    assertEquals(
        TripMapUiState.Error(TripMapViewModel.LOAD_FAILED_MESSAGE),
        viewModel.uiState.value,
    )
  }

  @Test
  fun signedOutPlanDoesNotRenderTripDetailsOrAFreshnessTime() = runTest {
    val viewModel = createViewModel(FakeTripRepository(currentUserId = null))
    advanceUntilIdle()

    assertTrue(viewModel.uiState.value is TripMapUiState.Error)
    assertEquals(null, viewModel.lastConfirmedAt.value)
  }

  @Test
  fun missingTrip_showsNotFoundError() = runTest {
    val viewModel = createViewModel(FakeTripRepository(trips = listOf(trip(OTHER_TRIP_ID))))

    advanceUntilIdle()

    assertEquals(
        TripMapUiState.Error(TripMapViewModel.TRIP_NOT_FOUND_MESSAGE, notFound = true),
        viewModel.uiState.value,
    )
  }

  @Test
  fun unavailableTripOffline_hasItsOwnErrorState() = runTest {
    val repository =
        object : TripRepository by FakeTripRepository() {
          override suspend fun readTripPlan(tripId: String): TripPlanRead =
              TripPlanRead(TripReadResult.UnavailableOffline)
        }
    val viewModel = createViewModel(repository)

    advanceUntilIdle()

    assertEquals(
        TripMapUiState.Error(
            TripMapViewModel.TRIP_UNAVAILABLE_OFFLINE_MESSAGE,
            unavailableOffline = true,
        ),
        viewModel.uiState.value,
    )
  }

  @Test
  fun refreshAddsNewMemberProfilesAndRemovesOldOnes() = runTest {
    val original = trip(TRIP_ID, listOf(PARIS))
    val mia = User("mia", "Mia", null)
    var snapshot = original
    var reads = 0
    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(original)) {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            reads++
            return TripPlanRead(TripReadResult.ServerConfirmed(snapshot))
          }
        }
    val model = createViewModel(repository, FakeUserRepository(ALICE, listOf(mia)))
    advanceUntilIdle()
    assertEquals(1, reads)
    snapshot = original.copy(memberIds = listOf(ALICE.uid, mia.uid))
    model.refreshTrip()
    advanceUntilIdle()
    val joined = model.uiState.value as TripMapUiState.Loaded
    assertEquals(snapshot.memberIds.toSet(), joined.members.keys)
    assertEquals(MemberDisplayInfo("Mia", "M", null), joined.members[mia.uid])
    assertEquals("Mia", joined.photographerNames[mia.uid])
    snapshot = original
    model.refreshTrip()
    advanceUntilIdle()
    val removed = model.uiState.value as TripMapUiState.Loaded
    assertEquals(setOf(ALICE.uid), removed.members.keys)
    assertEquals(setOf(ALICE.uid), removed.photographerNames.keys)
  }

  @Test
  fun refreshPreservesUnavailableProfilesAndReplacesChangedNames() = runTest {
    val original = trip(TRIP_ID, listOf(PARIS))
    val mia = User("mia", "Mia", null)
    var snapshot = original
    var profiles = listOf(ALICE)
    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(original)) {
          override suspend fun readTripPlan(tripId: String): TripPlanRead =
              TripPlanRead(TripReadResult.ServerConfirmed(snapshot))
        }
    val model = createViewModel(repository, userRepository { profiles })
    advanceUntilIdle()
    snapshot = original.copy(memberIds = listOf(ALICE.uid, mia.uid))
    model.refreshTrip()
    advanceUntilIdle()
    val missing = model.uiState.value as TripMapUiState.Loaded
    assertEquals(snapshot.memberIds.toSet(), missing.members.keys)
    assertNull(missing.photographerNames[mia.uid])
    assertEquals(setOf(ALICE.uid), missing.memberProfiles.resolved?.keys)
    profiles = listOf(ALICE, mia)
    model.refreshTrip()
    advanceUntilIdle()
    val known = model.uiState.value as TripMapUiState.Loaded
    assertEquals("Mia", known.photographerNames[mia.uid])
    profiles = listOf(ALICE)
    model.refreshTrip()
    advanceUntilIdle()
    val unavailable = model.uiState.value as TripMapUiState.Loaded
    assertEquals(known.members[mia.uid], unavailable.members[mia.uid])
    assertEquals("Mia", unavailable.photographerNames[mia.uid])
    profiles = listOf(ALICE, User("mia", "Maria", null))
    model.refreshTrip()
    advanceUntilIdle()
    val renamed = model.uiState.value as TripMapUiState.Loaded
    assertEquals(MemberDisplayInfo("Maria", "M", null), renamed.members[mia.uid])
    assertEquals("Maria", renamed.photographerNames[mia.uid])
    profiles = listOf(ALICE, User("mia", "", null))
    model.refreshTrip()
    advanceUntilIdle()
    val blank = model.uiState.value as TripMapUiState.Loaded
    assertNull(blank.photographerNames[mia.uid])
    assertTrue(mia.uid in blank.members)
  }

  @Test
  fun lateProfileRefreshCannotOverwriteNewerNames() = runTest {
    val original = trip(TRIP_ID, listOf(PARIS))
    val oldRead = CompletableDeferred<Unit>()
    var reads = 0
    val model =
        createViewModel(
            FakeTripRepository(trips = listOf(original)),
            userRepository {
              when (++reads) {
                1 -> listOf(ALICE)
                2 -> {
                  withContext(NonCancellable) { oldRead.await() }
                  listOf(User(ALICE.uid, "Old", null))
                }
                else -> listOf(User(ALICE.uid, "New", null))
              }
            },
        )
    advanceUntilIdle()
    model.refreshTrip()
    runCurrent()
    assertEquals(2, reads)
    try {
      model.refreshTrip()
      advanceUntilIdle()
      assertEquals(
          "New",
          (model.uiState.value as TripMapUiState.Loaded).photographerNames[ALICE.uid],
      )
    } finally {
      oldRead.complete(Unit)
    }
    advanceUntilIdle()
    assertEquals("New", (model.uiState.value as TripMapUiState.Loaded).photographerNames[ALICE.uid])
    assertEquals(3, reads)
  }

  @Test
  fun refreshFailureKeepsTheLoadedPlanAndLastConfirmation() = runTest {
    val trip = trip(TRIP_ID, listOf(PARIS))
    var reads = 0
    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(trip)) {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            reads++
            if (reads > 1) throw IOException("Offline during refresh")
            return TripPlanRead(
                TripReadResult.ServerConfirmed(trip),
                lastConfirmedAt = Instant.EPOCH,
            )
          }
        }
    val viewModel = createViewModel(repository)
    advanceUntilIdle()
    val loadedState = viewModel.uiState.value

    viewModel.refreshTrip()
    advanceUntilIdle()

    assertEquals(loadedState, viewModel.uiState.value)
    assertEquals(Instant.EPOCH, viewModel.lastConfirmedAt.value)
    assertEquals(2, reads)
  }

  @Test
  fun refreshUpdatesTheLoadedTripAndConfirmationTime() = runTest {
    val cachedTrip = trip(TRIP_ID, listOf(PARIS))
    val refreshedTrip = cachedTrip.copy(name = "Updated trip")
    val confirmedAt = Instant.parse("2026-12-09T10:15:30Z")
    var reads = 0
    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(cachedTrip)) {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            reads++
            return if (reads == 1) {
              TripPlanRead(TripReadResult.Cached(cachedTrip))
            } else {
              TripPlanRead(
                  TripReadResult.ServerConfirmed(refreshedTrip),
                  lastConfirmedAt = confirmedAt,
              )
            }
          }
        }
    val viewModel = createViewModel(repository)
    advanceUntilIdle()

    viewModel.refreshTrip()
    advanceUntilIdle()

    assertEquals(refreshedTrip, (viewModel.uiState.value as TripMapUiState.Loaded).trip)
    assertEquals(confirmedAt, viewModel.lastConfirmedAt.value)
    assertEquals(2, reads)
  }

  @Test
  fun refreshAcceptsCachedTripAndPreservesItsConfirmationTime() = runTest {
    val originalTrip = trip(TRIP_ID, listOf(PARIS))
    val cachedTrip = originalTrip.copy(name = "Cached update")
    val confirmedAt = Instant.parse("2026-12-08T10:15:30Z")
    var reads = 0
    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(originalTrip)) {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            reads++
            return if (reads == 1) {
              TripPlanRead(
                  TripReadResult.ServerConfirmed(originalTrip),
                  lastConfirmedAt = confirmedAt,
              )
            } else {
              TripPlanRead(TripReadResult.Cached(cachedTrip), lastConfirmedAt = confirmedAt)
            }
          }
        }
    val viewModel = createViewModel(repository)
    advanceUntilIdle()

    viewModel.refreshTrip()
    advanceUntilIdle()

    assertEquals(cachedTrip, (viewModel.uiState.value as TripMapUiState.Loaded).trip)
    assertEquals(confirmedAt, viewModel.lastConfirmedAt.value)
    assertEquals(2, reads)
  }

  @Test
  fun refreshWithoutAnAvailableTripKeepsTheLoadedPlanAndTimestamp() = runTest {
    val originalTrip = trip(TRIP_ID, listOf(PARIS))
    val confirmedAt = Instant.parse("2026-12-08T10:15:30Z")
    var reads = 0
    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(originalTrip)) {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            reads++
            return if (reads == 1) {
              TripPlanRead(
                  TripReadResult.ServerConfirmed(originalTrip),
                  lastConfirmedAt = confirmedAt,
              )
            } else {
              TripPlanRead(TripReadResult.UnavailableOffline)
            }
          }
        }
    val viewModel = createViewModel(repository)
    advanceUntilIdle()
    val loadedState = viewModel.uiState.value

    viewModel.refreshTrip()
    advanceUntilIdle()

    assertEquals(loadedState, viewModel.uiState.value)
    assertEquals(confirmedAt, viewModel.lastConfirmedAt.value)
    assertEquals(2, reads)
  }

  @Test
  fun retryCancelsAnInFlightSilentRefresh() = runTest {
    val originalTrip = trip(TRIP_ID, listOf(PARIS))
    val refreshedTrip = originalTrip.copy(name = "Refreshed trip")
    var reads = 0
    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(originalTrip)) {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            reads++
            return when (reads) {
              1 -> TripPlanRead(TripReadResult.ServerConfirmed(originalTrip))
              2 -> awaitCancellation()
              else -> TripPlanRead(TripReadResult.ServerConfirmed(refreshedTrip))
            }
          }
        }
    val viewModel = createViewModel(repository)
    advanceUntilIdle()

    viewModel.refreshTrip()
    runCurrent()
    viewModel.retryTrip()
    advanceUntilIdle()

    assertEquals(refreshedTrip, (viewModel.uiState.value as TripMapUiState.Loaded).trip)
    assertEquals(3, reads)
  }

  @Test
  fun refreshWhileLoadingDoesNotStartASecondRead() = runTest {
    val pendingTrips = CompletableDeferred<List<Trip>>()
    var reads = 0
    val viewModel =
        createViewModel(
            repository {
              reads++
              pendingTrips.await()
            }
        )
    runCurrent()

    viewModel.refreshTrip()
    runCurrent()

    assertEquals(1, reads)
    assertEquals(TripMapUiState.Loading, viewModel.uiState.value)
    pendingTrips.complete(listOf(trip(TRIP_ID)))
    advanceUntilIdle()
  }

  @Test
  fun tripWithOneDestination_isCenteredOnIt() = runTest {
    val viewModel =
        createViewModel(FakeTripRepository(trips = listOf(trip(TRIP_ID, listOf(PARIS)))))

    advanceUntilIdle()

    assertEquals(
        TripMapViewport.Centered(PARIS.latitude, PARIS.longitude),
        (viewModel.uiState.value as TripMapUiState.Loaded).viewport,
    )
  }

  @Test
  fun tripWithSeveralDestinations_fitsAllOfThem() = runTest {
    val viewModel =
        createViewModel(FakeTripRepository(trips = listOf(trip(TRIP_ID, listOf(PARIS, LONDON)))))

    advanceUntilIdle()

    assertEquals(
        TripMapViewport.FitAll(
            listOf(
                MapCoordinate(PARIS.latitude, PARIS.longitude),
                MapCoordinate(LONDON.latitude, LONDON.longitude),
            )
        ),
        (viewModel.uiState.value as TripMapUiState.Loaded).viewport,
    )
  }

  @Test
  fun tripWithoutLocations_hasNoViewport() = runTest {
    val viewModel = createViewModel(FakeTripRepository(trips = listOf(trip(TRIP_ID))))

    advanceUntilIdle()

    assertEquals(
        TripMapViewport.None,
        (viewModel.uiState.value as TripMapUiState.Loaded).viewport,
    )
  }

  @Test
  fun viewportIncludesDestinationsAcceptedActivitiesAndSuggestions() = runTest {
    val tokyo = TripLocation(latitude = 35.6762, longitude = 139.6503, name = "Tokyo")
    val accepted = activity("accepted").copy(location = LONDON)
    val suggestion = activity("suggestion", ActivityType.SUGGESTION).copy(location = tokyo)
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID, listOf(PARIS)))),
            activityRepository = FakeActivityRepository(listOf(accepted, suggestion)),
        )

    advanceUntilIdle()

    assertEquals(
        TripMapViewport.FitAll(
            listOf(
                MapCoordinate(PARIS.latitude, PARIS.longitude),
                MapCoordinate(LONDON.latitude, LONDON.longitude),
                MapCoordinate(tokyo.latitude, tokyo.longitude),
            )
        ),
        (viewModel.uiState.value as TripMapUiState.Loaded).viewport,
    )
  }

  @Test
  fun suggestionWithInvalidCoordinates_isLeftOutOfMarkersAndViewport() = runTest {
    val invalid =
        activity("invalid", ActivityType.SUGGESTION)
            .copy(location = TripLocation(latitude = Double.NaN, longitude = 0.0, name = "?"))
    val suggestion = activity("suggestion", ActivityType.SUGGESTION).copy(location = LONDON)
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID))),
            activityRepository = FakeActivityRepository(listOf(invalid, suggestion)),
        )

    advanceUntilIdle()

    val state = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(listOf(suggestion.toTripMarkerUiState()), state.activityMarkers)
    assertEquals(TripMapViewport.Centered(LONDON.latitude, LONDON.longitude), state.viewport)
    assertEquals(ActivitiesLoadState.LOADED, state.activitiesLoadState)
  }

  @Test
  fun activityStart_isShownInTheGivenZone() = runTest {
    // Its quarter-hour offset matches no developer's or CI's zone, so the default cannot pass.
    val kathmandu = ZoneId.of("Asia/Kathmandu")
    // 1 January 2026 at 12:00 UTC.
    val lunch = activity("lunch").copy(startTime = Timestamp(1_767_268_800, 0))
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID))),
            activityRepository = FakeActivityRepository(listOf(lunch)),
            zone = kathmandu,
        )

    advanceUntilIdle()

    val state = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(LocalDateTime.of(2026, 1, 1, 17, 45), state.activityMarkers.single().start)
  }

  @Test
  fun tripWithoutDestinations_centersOnItsSuggestion() = runTest {
    val suggestion = activity("suggestion", ActivityType.SUGGESTION).copy(location = LONDON)
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID))),
            activityRepository = FakeActivityRepository(listOf(suggestion)),
        )

    advanceUntilIdle()

    assertEquals(
        TripMapViewport.Centered(LONDON.latitude, LONDON.longitude),
        (viewModel.uiState.value as TripMapUiState.Loaded).viewport,
    )
  }

  @Test
  fun colocatedDestinationsActivitiesAndSuggestions_useOneViewportCoordinate() = runTest {
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID, listOf(PARIS)))),
            activityRepository =
                FakeActivityRepository(
                    listOf(
                        activity("accepted"),
                        activity("suggestion", ActivityType.SUGGESTION),
                    )
                ),
        )

    advanceUntilIdle()

    assertEquals(
        TripMapViewport.Centered(PARIS.latitude, PARIS.longitude),
        (viewModel.uiState.value as TripMapUiState.Loaded).viewport,
    )
  }

  @Test
  fun retryTrip_cancelsTheRunningLoadAndIgnoresItsResult() = runTest {
    val firstResult = CompletableDeferred<List<Trip>>()
    val latestResult = CompletableDeferred<List<Trip>>()
    var firstRequestCancelled = false
    var requests = 0
    val viewModel =
        createViewModel(
            repository {
              requests++
              if (requests == 1) {
                try {
                  firstResult.await()
                } finally {
                  firstRequestCancelled = true
                }
              } else {
                latestResult.await()
              }
            }
        )
    runCurrent()

    viewModel.retryTrip()
    runCurrent()

    assertTrue(firstRequestCancelled)
    firstResult.complete(listOf(trip(TRIP_ID, listOf(LONDON))))
    runCurrent()
    assertEquals(TripMapUiState.Loading, viewModel.uiState.value)

    val latest = trip(TRIP_ID, listOf(PARIS))
    latestResult.complete(listOf(latest))
    advanceUntilIdle()

    assertEquals(latest, (viewModel.uiState.value as TripMapUiState.Loaded).trip)
  }

  @Test
  fun retryTrip_cancelledLoadCannotPublishItsConfirmationTime() = runTest {
    val reads = mutableListOf<CompletableDeferred<TripPlanRead>>()
    val trip = trip(TRIP_ID, listOf(PARIS))
    val repository =
        object : TripRepository by FakeTripRepository() {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            val result = CompletableDeferred<TripPlanRead>()
            reads += result
            return withContext(NonCancellable) { result.await() }
          }
        }
    val viewModel = createViewModel(repository)
    runCurrent()

    viewModel.retryTrip()
    runCurrent()
    reads[1].complete(
        TripPlanRead(
            TripReadResult.ServerConfirmed(trip),
            lastConfirmedAt = Instant.EPOCH.plusSeconds(2),
        )
    )
    advanceUntilIdle()
    reads[0].complete(
        TripPlanRead(
            TripReadResult.ServerConfirmed(trip),
            lastConfirmedAt = Instant.EPOCH.plusSeconds(1),
        )
    )
    advanceUntilIdle()

    assertEquals(Instant.EPOCH.plusSeconds(2), viewModel.lastConfirmedAt.value)
  }

  @Test
  fun initialLoad_populatesActivitiesAndSuggestionsForTheSelectedTrip() = runTest {
    val accepted = activity("accepted")
    val suggestion = activity("suggestion", ActivityType.SUGGESTION)
    val otherTripActivity = activity("other", tripId = OTHER_TRIP_ID)
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID), trip(OTHER_TRIP_ID))),
            activityRepository =
                FakeActivityRepository(listOf(suggestion, accepted, otherTripActivity)),
        )

    advanceUntilIdle()

    val state = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(
        listOf(suggestion.toTripMarkerUiState(), accepted.toTripMarkerUiState()),
        state.activityMarkers,
    )
    assertEquals(MemberDisplayInfo("Alice", "A", ALICE_AVATAR), state.members[ALICE.uid])
  }

  @Test
  fun slowActivityLoad_showsTheTripAndProfilesBeforeMarkersAreAvailable() = runTest {
    val pendingActivities = CompletableDeferred<List<Activity>>()
    val requestedTripIds = mutableListOf<String>()
    val viewModel =
        createViewModel(
            repository { listOf(trip(TRIP_ID)) },
            activityRepository =
                activityRepository { tripId ->
                  requestedTripIds += tripId
                  pendingActivities.await()
                },
        )

    runCurrent()

    assertEquals(listOf(TRIP_ID), requestedTripIds)
    val before = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(TRIP_ID, before.trip.uid)
    assertEquals(ActivitiesLoadState.LOADING, before.activitiesLoadState)
    assertTrue(before.activityMarkers.isEmpty())
    assertEquals(MemberDisplayInfo("Alice", "A", ALICE_AVATAR), before.members[ALICE.uid])

    val suggestion = activity("suggestion", ActivityType.SUGGESTION)
    pendingActivities.complete(listOf(suggestion))
    advanceUntilIdle()

    val state = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(listOf(suggestion.toTripMarkerUiState()), state.activityMarkers)
  }

  @Test
  fun failedActivityLoad_keepsTripAndMembersAndActivityRetryLoadsMarkers() = runTest {
    val trip = trip(TRIP_ID, listOf(PARIS))
    val accepted = activity("accepted").copy(location = LONDON)
    var tripRequests = 0
    var activityRequests = 0
    val viewModel =
        createViewModel(
            repository {
              tripRequests++
              listOf(trip)
            },
            activityRepository =
                activityRepository {
                  activityRequests++
                  if (activityRequests == 1) throw IllegalStateException("Activities unavailable")
                  listOf(accepted)
                },
        )

    advanceUntilIdle()

    val failedState = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(trip, failedState.trip)
    assertEquals(ActivitiesLoadState.ERROR, failedState.activitiesLoadState)
    assertEquals(emptyList<TripMarkerUiState>(), failedState.activityMarkers)
    assertEquals(
        TripMapViewport.Centered(PARIS.latitude, PARIS.longitude),
        failedState.viewport,
    )
    assertEquals(MemberDisplayInfo("Alice", "A", ALICE_AVATAR), failedState.members[ALICE.uid])

    viewModel.retryActivities()
    advanceUntilIdle()

    val state = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(1, tripRequests)
    assertEquals(2, activityRequests)
    assertEquals(ActivitiesLoadState.LOADED, state.activitiesLoadState)
    assertEquals(listOf(accepted.toTripMarkerUiState()), state.activityMarkers)
    assertEquals(
        TripMapViewport.FitAll(
            listOf(
                MapCoordinate(PARIS.latitude, PARIS.longitude),
                MapCoordinate(LONDON.latitude, LONDON.longitude),
            )
        ),
        state.viewport,
    )
  }

  @Test
  fun failedActivityLoad_withoutDestinationsStillLoadsTheTrip() = runTest {
    val viewModel =
        createViewModel(
            repository { listOf(trip(TRIP_ID)) },
            activityRepository =
                activityRepository { throw IllegalStateException("Activities unavailable") },
        )

    advanceUntilIdle()

    val state = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(TRIP_ID, state.trip.uid)
    assertEquals(TripMapViewport.None, state.viewport)
    assertEquals(ActivitiesLoadState.ERROR, state.activitiesLoadState)
    assertTrue(state.activityMarkers.isEmpty())
  }

  @Test
  fun retryTrip_replacesOldMarkersAndUpdatesAnAcceptedSuggestion() = runTest {
    val accepted = activity("accepted")
    val suggestion = activity("suggestion", ActivityType.SUGGESTION)
    var activities = listOf(accepted, suggestion)
    val viewModel =
        createViewModel(
            repository { listOf(trip(TRIP_ID)) },
            activityRepository = activityRepository { activities },
        )
    advanceUntilIdle()
    assertEquals(
        listOf(accepted.toTripMarkerUiState(), suggestion.toTripMarkerUiState()),
        (viewModel.uiState.value as TripMapUiState.Loaded).activityMarkers,
    )

    val newlyAccepted = suggestion.copy(activityType = ActivityType.ACCEPTED)
    activities = listOf(newlyAccepted)
    viewModel.retryTrip()
    advanceUntilIdle()

    val state = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(listOf(newlyAccepted.toTripMarkerUiState()), state.activityMarkers)
  }

  @Test
  fun retryTrip_duringActivityLoad_cancelsItAndIgnoresItsResult() = runTest {
    val firstActivities = CompletableDeferred<List<Activity>>()
    val latestActivities = CompletableDeferred<List<Activity>>()
    var firstLoadCancelled = false
    var requests = 0
    val viewModel =
        createViewModel(
            repository { listOf(trip(TRIP_ID)) },
            activityRepository =
                activityRepository {
                  requests++
                  if (requests == 1) {
                    try {
                      firstActivities.await()
                    } finally {
                      firstLoadCancelled = true
                    }
                  } else {
                    latestActivities.await()
                  }
                },
        )
    runCurrent()

    viewModel.retryTrip()
    runCurrent()

    assertTrue(firstLoadCancelled)
    firstActivities.complete(listOf(activity("outdated", ActivityType.SUGGESTION)))
    runCurrent()
    val pending = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(ActivitiesLoadState.LOADING, pending.activitiesLoadState)
    assertTrue(pending.activityMarkers.isEmpty())

    val latest = activity("latest")
    latestActivities.complete(listOf(latest))
    advanceUntilIdle()

    val state = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(listOf(latest.toTripMarkerUiState()), state.activityMarkers)
  }

  @Test
  fun retryTrip_cancelsAnActivityRefreshBeforeLoadingNewMarkers() = runTest {
    val pendingActivities = CompletableDeferred<List<Activity>>()
    val latest = activity("latest", ActivityType.SUGGESTION)
    var activityRequests = 0
    var refreshCancelled = false
    val viewModel =
        createViewModel(
            repository { listOf(trip(TRIP_ID)) },
            activityRepository =
                activityRepository {
                  when (++activityRequests) {
                    1 -> emptyList()
                    2 ->
                        try {
                          pendingActivities.await()
                        } finally {
                          refreshCancelled = true
                        }
                    else -> listOf(latest)
                  }
                },
        )
    advanceUntilIdle()

    viewModel.retryActivities()
    runCurrent()
    viewModel.retryTrip()
    advanceUntilIdle()

    assertTrue(refreshCancelled)
    pendingActivities.complete(listOf(activity("outdated")))
    runCurrent()

    val state = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(listOf(latest.toTripMarkerUiState()), state.activityMarkers)
    assertEquals(ActivitiesLoadState.LOADED, state.activitiesLoadState)
  }

  @Test
  fun retryActivities_preservesTheTripWhileLoadingAndUpdatesItsViewport() = runTest {
    val pendingActivities = CompletableDeferred<List<Activity>>()
    val original = activity("original")
    var tripRequests = 0
    var activityRequests = 0
    val viewModel =
        createViewModel(
            repository {
              tripRequests++
              listOf(trip(TRIP_ID, listOf(PARIS)))
            },
            activityRepository =
                activityRepository {
                  activityRequests++
                  if (activityRequests == 1) listOf(original) else pendingActivities.await()
                },
        )
    advanceUntilIdle()
    val before = viewModel.uiState.value as TripMapUiState.Loaded

    viewModel.retryActivities()
    runCurrent()

    assertEquals(
        before.copy(activitiesLoadState = ActivitiesLoadState.LOADING),
        viewModel.uiState.value,
    )

    val suggestion = activity("suggestion", ActivityType.SUGGESTION).copy(location = LONDON)
    pendingActivities.complete(listOf(suggestion))
    advanceUntilIdle()

    assertEquals(1, tripRequests)
    assertEquals(
        before.copy(
            activityMarkers = listOf(suggestion.toTripMarkerUiState()),
            viewport =
                TripMapViewport.FitAll(
                    listOf(
                        MapCoordinate(PARIS.latitude, PARIS.longitude),
                        MapCoordinate(LONDON.latitude, LONDON.longitude),
                    )
                ),
            activitiesLoadState = ActivitiesLoadState.LOADED,
        ),
        viewModel.uiState.value,
    )
  }

  @Test
  fun retryActivities_failureKeepsExistingDataAndAnotherRetryCanLoadAnEmptyList() = runTest {
    var failActivities = false
    var activities = listOf(activity("original"))
    val viewModel =
        createViewModel(
            repository { listOf(trip(TRIP_ID, listOf(PARIS))) },
            activityRepository =
                activityRepository {
                  if (failActivities) throw IllegalStateException("Activities unavailable")
                  activities
                },
        )
    advanceUntilIdle()
    val before = viewModel.uiState.value as TripMapUiState.Loaded
    val retained = ActivitySnapshot(activities, ActivitySnapshotSource.UNKNOWN)
    assertEquals(TripActivityState.Current(retained), viewModel.activityState.value)

    failActivities = true
    viewModel.retryActivities()
    advanceUntilIdle()

    assertEquals(
        before.copy(activitiesLoadState = ActivitiesLoadState.ERROR),
        viewModel.uiState.value,
    )

    assertEquals(TripActivityState.Failed(retained), viewModel.activityState.value)

    failActivities = false
    activities = emptyList()
    viewModel.retryActivities()
    advanceUntilIdle()

    assertEquals(
        before.copy(
            activityMarkers = emptyList(),
            activitiesLoadState = ActivitiesLoadState.LOADED,
        ),
        viewModel.uiState.value,
    )
  }

  @Test
  fun retryActivities_cancelsThePreviousActivityRequest() = runTest {
    val firstActivities = CompletableDeferred<List<Activity>>()
    val latestActivities = CompletableDeferred<List<Activity>>()
    var requests = 0
    var firstLoadCancelled = false
    val viewModel =
        createViewModel(
            repository { listOf(trip(TRIP_ID)) },
            activityRepository =
                activityRepository {
                  when (++requests) {
                    1 -> emptyList()
                    2 ->
                        try {
                          firstActivities.await()
                        } finally {
                          firstLoadCancelled = true
                        }
                    else -> latestActivities.await()
                  }
                },
        )
    advanceUntilIdle()

    viewModel.retryActivities()
    runCurrent()
    viewModel.retryActivities()
    runCurrent()

    assertTrue(firstLoadCancelled)
    firstActivities.complete(listOf(activity("outdated")))
    val latest = activity("latest", ActivityType.SUGGESTION)
    latestActivities.complete(listOf(latest))
    advanceUntilIdle()

    val state = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(listOf(latest.toTripMarkerUiState()), state.activityMarkers)
    assertEquals(ActivitiesLoadState.LOADED, state.activitiesLoadState)
  }

  @Test
  fun metadataChangesReachSharedStateWithoutRebuildingMapMarkers() = runTest {
    val original = activity("cached")
    val cached = ActivitySnapshot(listOf(original), ActivitySnapshotSource.CACHED)
    val updates = MutableStateFlow<TripReadResult<ActivitySnapshot>>(TripReadResult.Cached(cached))
    val repository =
        object : ActivityRepository by FakeActivityRepository() {
          override fun observeActivitySnapshots(
              tripId: String
          ): Flow<TripReadResult<ActivitySnapshot>> = updates
        }
    val model =
        createViewModel(repository { listOf(trip(TRIP_ID)) }, activityRepository = repository)
    runCurrent()

    assertEquals(TripActivityState.Current(cached), model.activityState.value)
    val map = model.uiState.value as TripMapUiState.Loaded
    model.selectActivity(original.uid)
    val selected = model.uiState.value

    val confirmed = cached.copy(source = ActivitySnapshotSource.SERVER_CONFIRMED)
    updates.value = TripReadResult.ServerConfirmed(confirmed)
    runCurrent()

    assertEquals(TripActivityState.Current(confirmed), model.activityState.value)
    assertSame(selected, model.uiState.value)
    assertSame(map.activityMarkers, (selected as TripMapUiState.Loaded).activityMarkers)
  }

  @Test
  fun offlineCacheMissRevokesConfirmationAndRecoversWithoutRestarting() = runTest {
    val original = activity("london").copy(location = LONDON)
    val markerId = original.toTripMarkerUiState().id
    val snapshot = ActivitySnapshot(listOf(original), ActivitySnapshotSource.SERVER_CONFIRMED)
    val updates =
        MutableStateFlow<TripReadResult<ActivitySnapshot>>(TripReadResult.UnavailableOffline)
    var observations = 0
    val activities =
        object : ActivityRepository by FakeActivityRepository() {
          override fun observeActivitySnapshots(
              tripId: String
          ): Flow<TripReadResult<ActivitySnapshot>> = flow {
            observations++
            emitAll(updates)
          }
        }
    val model =
        createViewModel(
            repository { listOf(trip(TRIP_ID, listOf(PARIS))) },
            activityRepository = activities,
        )
    runCurrent()
    assertEquals(TripActivityState.Unavailable(null), model.activityState.value)
    assertEquals(
        ActivitiesLoadState.UNAVAILABLE,
        (model.uiState.value as TripMapUiState.Loaded).activitiesLoadState,
    )

    updates.value = TripReadResult.ServerConfirmed(snapshot)
    runCurrent()
    model.selectActivity(markerId)
    val confirmedMap = model.uiState.value as TripMapUiState.Loaded
    assertEquals(TripActivityState.Current(snapshot), model.activityState.value)

    updates.value = TripReadResult.UnavailableOffline
    runCurrent()
    assertEquals(
        TripActivityState.Unavailable(snapshot.copy(source = ActivitySnapshotSource.UNKNOWN)),
        model.activityState.value,
    )
    val offlineMap = model.uiState.value as TripMapUiState.Loaded
    assertSame(confirmedMap.activityMarkers, offlineMap.activityMarkers)
    assertSame(confirmedMap.viewport, offlineMap.viewport)
    assertEquals(markerId, offlineMap.selectedActivityId)

    for (source in
        listOf(
            ActivitySnapshotSource.CACHED,
            ActivitySnapshotSource.PENDING_WRITES,
            ActivitySnapshotSource.UNKNOWN,
        )) {
      val cached = snapshot.copy(source = source)
      updates.value = TripReadResult.Cached(cached)
      runCurrent()
      assertEquals(TripActivityState.Current(cached), model.activityState.value)
    }
    updates.value = TripReadResult.ServerConfirmed(snapshot)
    runCurrent()
    assertEquals(TripActivityState.Current(snapshot), model.activityState.value)
    assertEquals(1, observations)
    assertEquals(1, updates.subscriptionCount.value)
  }

  @Test
  fun authorizationFailuresDiscardActivitiesSelectionAndActivityViewport() = runTest {
    val original = activity("london").copy(location = LONDON)
    val markerId = original.toTripMarkerUiState().id
    val snapshot = ActivitySnapshot(listOf(original), ActivitySnapshotSource.SERVER_CONFIRMED)
    val updates =
        MutableStateFlow<TripReadResult<ActivitySnapshot>>(TripReadResult.ServerConfirmed(snapshot))
    val activities =
        object : ActivityRepository by FakeActivityRepository() {
          override fun observeActivitySnapshots(
              tripId: String
          ): Flow<TripReadResult<ActivitySnapshot>> = updates
        }
    val model =
        createViewModel(
            repository { listOf(trip(TRIP_ID, listOf(PARIS))) },
            activityRepository = activities,
        )
    for ((result, reason) in
        listOf(
            TripReadResult.PermissionDenied to TripActivityState.Invalidated.PERMISSION_DENIED,
            TripReadResult.SignedOut to TripActivityState.Invalidated.SIGNED_OUT,
        )) {
      updates.value = TripReadResult.ServerConfirmed(snapshot)
      runCurrent()
      model.selectActivity(markerId)
      assertEquals(markerId, (model.uiState.value as TripMapUiState.Loaded).selectedActivityId)

      updates.value = result
      runCurrent()
      assertEquals(reason, model.activityState.value)
      val map = model.uiState.value as TripMapUiState.Loaded
      assertEquals(ActivitiesLoadState.INVALIDATED, map.activitiesLoadState)
      assertTrue(map.activityMarkers.isEmpty())
      assertNull(map.selectedActivityId)
      assertEquals(
          tripMapViewportOf(listOf(MapCoordinate(PARIS.latitude, PARIS.longitude))),
          map.viewport,
      )
    }
  }

  @Test
  fun rapidRetryWaitsForCleanupAndRetainsTheDisplayedSnapshot() = runTest {
    val cleanup = CompletableDeferred<Unit>()
    val cached = ActivitySnapshot(listOf(activity("retained")), ActivitySnapshotSource.CACHED)
    val replacement = ActivitySnapshot(emptyList(), ActivitySnapshotSource.SERVER_CONFIRMED)
    var requests = 0
    var active = 0
    val repository =
        object : ActivityRepository by FakeActivityRepository() {
          override fun observeActivitySnapshots(
              tripId: String
          ): Flow<TripReadResult<ActivitySnapshot>> = flow {
            active++
            assertEquals(1, active)
            try {
              if (++requests == 1) {
                emit(TripReadResult.Cached(cached))
                awaitCancellation()
              } else {
                emit(TripReadResult.ServerConfirmed(replacement))
              }
            } finally {
              if (requests == 1) withContext(NonCancellable) { cleanup.await() }
              active--
            }
          }
        }
    val model =
        createViewModel(repository { listOf(trip(TRIP_ID)) }, activityRepository = repository)
    runCurrent()
    try {
      model.retryActivities()
      runCurrent()
      model.retryActivities()
      runCurrent()

      assertEquals(1, requests)
      assertEquals(TripActivityState.Retrying(cached), model.activityState.value)
      assertEquals(1, (model.uiState.value as TripMapUiState.Loaded).activityMarkers.size)
    } finally {
      cleanup.complete(Unit)
    }
    runCurrent()
    assertEquals(2, requests)
    assertEquals(0, active)
    assertEquals(TripActivityState.Current(replacement), model.activityState.value)
    assertTrue((model.uiState.value as TripMapUiState.Loaded).activityMarkers.isEmpty())
  }

  @Test
  fun liveActivities_addUpdateAndRemoveMarkersWithoutReloadingTheTrip() = runTest {
    val original = activity("original")
    val suggestion = activity("suggestion", ActivityType.SUGGESTION)
    val updates = MutableStateFlow(listOf(original, suggestion))
    var tripRequests = 0
    val observedTripIds = mutableListOf<String>()
    val trips =
        object : TripRepository by FakeTripRepository() {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            tripRequests++
            return TripPlanRead(TripReadResult.ServerConfirmed(trip(TRIP_ID, listOf(PARIS))))
          }

          override suspend fun getActivitiesForTrip(tripId: String): List<Activity> =
              error("The map must observe activities instead of reading them once")
        }
    val activities =
        object : PayloadActivityRepository() {
          override fun observeActivities(tripId: String): Flow<List<Activity>> {
            observedTripIds += tripId
            return updates
          }
        }
    val viewModel = createViewModel(trips, activityRepository = activities)
    advanceUntilIdle()
    val before = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(listOf(original, suggestion).toTripMarkerUiStates(), before.activityMarkers)

    val accepted = suggestion.copy(activityType = ActivityType.ACCEPTED, location = LONDON)
    val added = activity("added")
    updates.value = listOf(accepted, added)
    advanceUntilIdle()

    assertEquals(
        before.copy(
            activityMarkers = listOf(accepted, added).toTripMarkerUiStates(),
            viewport =
                TripMapViewport.FitAll(
                    listOf(
                        MapCoordinate(PARIS.latitude, PARIS.longitude),
                        MapCoordinate(LONDON.latitude, LONDON.longitude),
                    )
                ),
        ),
        viewModel.uiState.value,
    )

    updates.value = emptyList()
    advanceUntilIdle()

    assertEquals(before.copy(activityMarkers = emptyList()), viewModel.uiState.value)
    assertEquals(1, tripRequests)
    assertEquals(listOf(TRIP_ID), observedTripIds)
  }

  @Test
  fun liveActivityFailure_preservesMarkersAndRetryResumesObservation() = runTest {
    val original = activity("original")
    val recovered = activity("recovered", ActivityType.SUGGESTION)
    val updates = MutableStateFlow(listOf(recovered))
    val failure = CompletableDeferred<Unit>()
    var subscriptions = 0
    val activities =
        object : PayloadActivityRepository() {
          override fun observeActivities(tripId: String): Flow<List<Activity>> = flow {
            if (++subscriptions == 1) {
              emit(listOf(original))
              failure.await()
              error("Activities unavailable")
            }
            emitAll(updates)
          }
        }
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID))),
            activityRepository = activities,
        )
    advanceUntilIdle()
    val before = viewModel.uiState.value as TripMapUiState.Loaded

    failure.complete(Unit)
    advanceUntilIdle()

    assertEquals(
        before.copy(activitiesLoadState = ActivitiesLoadState.ERROR),
        viewModel.uiState.value,
    )

    viewModel.retryActivities()
    advanceUntilIdle()
    assertEquals(
        before.copy(activityMarkers = listOf(recovered.toTripMarkerUiState())),
        viewModel.uiState.value,
    )

    updates.value = emptyList()
    advanceUntilIdle()

    assertEquals(
        before.copy(activityMarkers = emptyList(), viewport = TripMapViewport.None),
        viewModel.uiState.value,
    )
    assertEquals(2, subscriptions)
  }

  @Test
  fun activityObserver_isReplacedOnRetriesAndCancelledWhenViewModelIsCleared() = runTest {
    val updates = MutableStateFlow(emptyList<Activity>())
    var cancellations = 0
    val activities =
        object : PayloadActivityRepository() {
          override fun observeActivities(tripId: String): Flow<List<Activity>> = flow {
            try {
              emitAll(updates)
            } finally {
              cancellations++
            }
          }
        }
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID))),
            activityRepository = activities,
        )
    advanceUntilIdle()
    assertEquals(1, updates.subscriptionCount.value)

    viewModel.retryActivities()
    advanceUntilIdle()
    assertEquals(1, updates.subscriptionCount.value)
    assertEquals(1, cancellations)

    viewModel.retryTrip()
    advanceUntilIdle()
    assertEquals(1, updates.subscriptionCount.value)
    assertEquals(2, cancellations)

    store.clear()
    runCurrent()
    assertEquals(0, updates.subscriptionCount.value)
    assertEquals(3, cancellations)
  }

  @Test
  fun factory_createsTripMapViewModel_andRejectsOtherClasses() {
    val factory =
        TripMapViewModel.factory(
            TRIP_ID,
            FakeTripRepository(),
            FakeActivityRepository(),
            FakeUserRepository(ALICE),
            FakePhotoRepository(),
        )

    assertTrue(factory.create(TripMapViewModel::class.java) is TripMapViewModel)
    assertThrows(IllegalArgumentException::class.java) {
      factory.create(OtherViewModel::class.java)
    }
  }

  @Test
  fun memberWithFullProfile_showsTheirNameAndAvatar() = runTest {
    assertEquals(
        MemberDisplayInfo(displayName = "Alice", initial = "A", avatarUrl = ALICE_AVATAR),
        loadMembers(ALICE.uid)[ALICE.uid],
    )
  }

  @Test
  fun memberWithBlankName_fallsBackToTheirUserIdInitial() = runTest {
    val nameless = User(uid = "bob-id", displayName = "  ", profilePictureUrl = BOB_AVATAR)

    assertEquals(
        MemberDisplayInfo(displayName = "B", initial = "B", avatarUrl = BOB_AVATAR),
        loadMembers(nameless.uid, users = listOf(nameless))[nameless.uid],
    )
  }

  @Test
  fun memberWithoutAvatar_hasNoAvatarUrl() = runTest {
    val noAvatar = User(uid = "bob-id", displayName = "Bob", profilePictureUrl = null)
    val blankAvatar = User(uid = "carol-id", displayName = "Carol", profilePictureUrl = " ")

    val members = loadMembers(noAvatar.uid, blankAvatar.uid, users = listOf(noAvatar, blankAvatar))

    assertEquals(MemberDisplayInfo("Bob", "B", null), members[noAvatar.uid])
    assertEquals(MemberDisplayInfo("Carol", "C", null), members[blankAvatar.uid])
  }

  @Test
  fun memberWithoutProfile_fallsBackToTheirUserIdInitial() = runTest {
    val members = loadMembers(ALICE.uid, "zoe-id")

    assertEquals(setOf(ALICE.uid, "zoe-id"), members.keys)
    assertEquals(MemberDisplayInfo("Z", "Z", null), members["zoe-id"])
  }

  @Test
  fun failedUserLookup_stillLoadsTheMap_withFallbackForEveryMember() = runTest {
    val viewModel =
        createViewModel(
            FakeTripRepository(
                trips = listOf(trip(TRIP_ID, memberIds = listOf(ALICE.uid, "bob-id")))
            ),
            FakeUserRepository(ALICE, failure = IllegalStateException("Users unavailable")),
        )

    advanceUntilIdle()
    val loaded = viewModel.uiState.value as TripMapUiState.Loaded
    assertNull(loaded.resolvedMemberNames)
    assertNull(loaded.memberProfiles.resolved)
    assertTrue(loaded.photographerNames.isEmpty())

    assertEquals(
        mapOf(
            ALICE.uid to MemberDisplayInfo("A", "A", null),
            "bob-id" to MemberDisplayInfo("B", "B", null),
        ),
        (viewModel.uiState.value as TripMapUiState.Loaded).members,
    )
  }

  @Test
  fun successfulEmptyLookupAllowsAnonymousVoters() = runTest {
    val model =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID))),
            userRepository { emptyList() },
        )
    advanceUntilIdle()

    val loaded = model.uiState.value as TripMapUiState.Loaded
    assertEquals(emptyMap<String, String>(), loaded.resolvedMemberNames)
    assertEquals(emptyMap<String, MemberDisplayInfo>(), loaded.memberProfiles.resolved)
  }

  @Test
  fun refreshRecoversFromInitialFailureAndKeepsProfilesOnLaterFailure() = runTest {
    var reads = 0
    val model =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID))),
            userRepository {
              reads++
              if (reads == 2) listOf(ALICE) else error("Profiles unavailable")
            },
        )
    advanceUntilIdle()
    assertNull((model.uiState.value as TripMapUiState.Loaded).memberProfiles.resolved)

    model.refreshTrip()
    advanceUntilIdle()
    val recovered = model.uiState.value as TripMapUiState.Loaded
    assertEquals(mapOf(ALICE.uid to "Alice"), recovered.photographerNames)
    assertEquals(
        mapOf(ALICE.uid to MemberDisplayInfo("Alice", "A", ALICE_AVATAR)),
        recovered.memberProfiles.resolved,
    )

    model.refreshTrip()
    advanceUntilIdle()
    val retained = model.uiState.value as TripMapUiState.Loaded
    assertEquals(recovered.memberProfiles, retained.memberProfiles)
    assertEquals(recovered.photographerNames, retained.photographerNames)
    assertEquals(3, reads)
  }

  @Test
  fun slowUserLookup_showsTheMapWithFallbackMembers_thenTheirProfiles() = runTest {
    val trip = trip(TRIP_ID, listOf(PARIS), memberIds = listOf(ALICE.uid, "bob-id"))
    val pendingUsers = CompletableDeferred<List<User>>()
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip)),
            userRepository { pendingUsers.await() },
        )
    runCurrent()

    val viewport = TripMapViewport.Centered(PARIS.latitude, PARIS.longitude)
    assertEquals(
        TripMapUiState.Loaded(
            trip = trip,
            viewport = viewport,
            members =
                mapOf(
                    ALICE.uid to MemberDisplayInfo("A", "A", null),
                    "bob-id" to MemberDisplayInfo("B", "B", null),
                ),
            activitiesLoadState = ActivitiesLoadState.LOADED,
            photosLoadState = PhotosLoadState.LOADED,
            photographerNamesState = PhotographerNamesState.LOADING,
        ),
        viewModel.uiState.value,
    )

    pendingUsers.complete(listOf(ALICE, BOB))
    advanceUntilIdle()

    assertEquals(
        TripMapUiState.Loaded(
            trip = trip,
            viewport = viewport,
            members =
                mapOf(
                    ALICE.uid to MemberDisplayInfo("Alice", "A", ALICE_AVATAR),
                    "bob-id" to MemberDisplayInfo("Bob", "B", BOB_AVATAR),
                ),
            activitiesLoadState = ActivitiesLoadState.LOADED,
            photosLoadState = PhotosLoadState.LOADED,
            resolvedMemberNames = mapOf(ALICE.uid to "Alice", "bob-id" to "Bob"),
        ),
        viewModel.uiState.value,
    )
  }

  @Test
  fun photographerNamesAreLoadingUntilTheProfileLookupEnds_evenWithoutAProfile() = runTest {
    val pendingUsers = CompletableDeferred<List<User>>()
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID))),
            userRepository { pendingUsers.await() },
        )
    runCurrent()
    val loading = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(PhotographerNamesState.LOADING, loading.photographerNamesState)
    assertTrue(loading.photographerNames.isEmpty())

    pendingUsers.complete(emptyList())
    advanceUntilIdle()

    val loaded = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(PhotographerNamesState.LOADED, loaded.photographerNamesState)
    assertNull(loaded.photographerNames[ALICE.uid])
  }

  @Test
  fun failedProfileLookupMarksTheNamesUnavailable() = runTest {
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID))),
            userRepository { throw IOException("Profiles unavailable") },
        )
    advanceUntilIdle()

    val loaded = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(PhotographerNamesState.UNAVAILABLE, loaded.photographerNamesState)
    assertTrue(loaded.photographerNames.isEmpty())
  }

  @Test
  fun failedRefreshOfProfilesKeepsKnownNamesAndAReconnectRefreshReadsThemAgain() = runTest {
    val original = trip(TRIP_ID, listOf(PARIS))
    val mia = User("mia", "Mia", null)
    val snapshot = original.copy(memberIds = listOf(ALICE.uid, mia.uid))
    var offline = false
    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(original)) {
          override suspend fun readTripPlan(tripId: String): TripPlanRead =
              TripPlanRead(TripReadResult.ServerConfirmed(snapshot))
        }
    val viewModel =
        createViewModel(
            repository,
            userRepository {
              if (offline) throw IOException("Offline")
              listOf(ALICE)
            },
        )
    advanceUntilIdle()

    offline = true
    viewModel.refreshTrip()
    advanceUntilIdle()
    val failed = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(PhotographerNamesState.UNAVAILABLE, failed.photographerNamesState)
    assertEquals(mapOf(ALICE.uid to "Alice"), failed.photographerNames)

    offline = false
    viewModel.refreshTrip()
    advanceUntilIdle()
    val recovered = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(PhotographerNamesState.LOADED, recovered.photographerNamesState)
    assertEquals(mapOf(ALICE.uid to "Alice"), recovered.photographerNames)
  }

  @Test
  fun refreshWithANewMemberLoadsNamesAgain() = runTest {
    val original = trip(TRIP_ID, listOf(PARIS))
    val mia = User("mia", "Mia", null)
    var snapshot = original
    var pendingUsers = CompletableDeferred(listOf(ALICE))
    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(original)) {
          override suspend fun readTripPlan(tripId: String): TripPlanRead =
              TripPlanRead(TripReadResult.ServerConfirmed(snapshot))
        }
    val viewModel = createViewModel(repository, userRepository { pendingUsers.await() })
    advanceUntilIdle()
    assertEquals(
        PhotographerNamesState.LOADED,
        (viewModel.uiState.value as TripMapUiState.Loaded).photographerNamesState,
    )

    snapshot = original.copy(memberIds = listOf(ALICE.uid, mia.uid))
    pendingUsers = CompletableDeferred()
    viewModel.refreshTrip()
    runCurrent()
    val refreshing = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(PhotographerNamesState.LOADING, refreshing.photographerNamesState)
    assertEquals("Alice", refreshing.photographerNames[ALICE.uid])

    pendingUsers.complete(listOf(ALICE, mia))
    advanceUntilIdle()
    val refreshed = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(PhotographerNamesState.LOADED, refreshed.photographerNamesState)
    assertEquals("Mia", refreshed.photographerNames[mia.uid])
  }

  @Test
  fun failedRefreshDoesNotStopTheProfileLookupInProgress() = runTest {
    val pendingUsers = CompletableDeferred<List<User>>()
    var reads = 0
    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(trip(TRIP_ID))) {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            if (++reads > 1) throw IOException("Offline during refresh")
            return TripPlanRead(TripReadResult.ServerConfirmed(trip(TRIP_ID)))
          }
        }
    val viewModel = createViewModel(repository, userRepository { pendingUsers.await() })
    runCurrent()

    viewModel.refreshTrip()
    advanceUntilIdle()
    pendingUsers.complete(listOf(ALICE))
    advanceUntilIdle()

    val loaded = viewModel.uiState.value as TripMapUiState.Loaded
    assertEquals(PhotographerNamesState.LOADED, loaded.photographerNamesState)
    assertEquals("Alice", loaded.photographerNames[ALICE.uid])
  }

  @Test
  fun retryTrip_duringUserLookup_cancelsItAndIgnoresItsResult() = runTest {
    val firstUsers = CompletableDeferred<List<User>>()
    val latestUsers = CompletableDeferred<List<User>>()
    var firstLookupCancelled = false
    var lookups = 0
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID))),
            userRepository {
              lookups++
              if (lookups == 1) {
                try {
                  firstUsers.await()
                } finally {
                  firstLookupCancelled = true
                }
              } else {
                latestUsers.await()
              }
            },
        )
    runCurrent()

    viewModel.retryTrip()
    runCurrent()

    assertTrue(firstLookupCancelled)
    firstUsers.complete(listOf(ALICE.copy(displayName = "Outdated")))
    runCurrent()
    val fallback = mapOf(ALICE.uid to MemberDisplayInfo("A", "A", null))
    assertEquals(fallback, (viewModel.uiState.value as TripMapUiState.Loaded).members)

    latestUsers.complete(listOf(ALICE))
    advanceUntilIdle()

    assertEquals(
        mapOf(ALICE.uid to MemberDisplayInfo("Alice", "A", ALICE_AVATAR)),
        (viewModel.uiState.value as TripMapUiState.Loaded).members,
    )
  }

  @Test
  fun profilesFinishingBeforeActivityRetry_preserveBothResults() = runTest {
    assertConcurrentProfileAndActivityLoads(profilesFirst = true, activityFails = false)
  }

  @Test
  fun profilesFinishingAfterActivityRetry_preserveBothResults() = runTest {
    assertConcurrentProfileAndActivityLoads(profilesFirst = false, activityFails = false)
  }

  @Test
  fun profilesFinishingBeforeFailedActivityRetry_preserveProfilesAndActivityError() = runTest {
    assertConcurrentProfileAndActivityLoads(profilesFirst = true, activityFails = true)
  }

  @Test
  fun profilesFinishingAfterFailedActivityRetry_preserveProfilesAndActivityError() = runTest {
    assertConcurrentProfileAndActivityLoads(profilesFirst = false, activityFails = true)
  }

  private fun TestScope.assertConcurrentProfileAndActivityLoads(
      profilesFirst: Boolean,
      activityFails: Boolean,
  ) {
    val pendingUsers = CompletableDeferred<List<User>>()
    val pendingActivities = CompletableDeferred<List<Activity>>()
    val original = activity("original")
    val accepted = activity("accepted").copy(location = LONDON)
    val suggestion =
        activity("suggestion", ActivityType.SUGGESTION)
            .copy(location = TripLocation(latitude = 35.6762, longitude = 139.6503, name = "Tokyo"))
    var tripRequests = 0
    var activityRequests = 0
    val viewModel =
        createViewModel(
            repository {
              tripRequests++
              listOf(trip(TRIP_ID, listOf(PARIS)))
            },
            activityRepository =
                activityRepository {
                  activityRequests++
                  if (activityRequests == 1) listOf(original) else pendingActivities.await()
                },
            userRepository = userRepository { pendingUsers.await() },
        )
    runCurrent()
    val initial = viewModel.uiState.value as TripMapUiState.Loaded
    val profiles = mapOf(ALICE.uid to MemberDisplayInfo("Alice", "A", ALICE_AVATAR))
    val names = mapOf(ALICE.uid to "Alice")

    viewModel.retryActivities()
    runCurrent()
    assertEquals(
        initial.copy(activitiesLoadState = ActivitiesLoadState.LOADING),
        viewModel.uiState.value,
    )

    if (profilesFirst) {
      pendingUsers.complete(listOf(ALICE))
      runCurrent()
      assertEquals(
          initial.copy(
              members = profiles,
              resolvedMemberNames = names,
              photographerNamesState = PhotographerNamesState.LOADED,
              activitiesLoadState = ActivitiesLoadState.LOADING,
          ),
          viewModel.uiState.value,
      )
    }

    if (activityFails) {
      pendingActivities.completeExceptionally(IllegalStateException("Activities unavailable"))
    } else {
      pendingActivities.complete(listOf(accepted, suggestion))
    }
    runCurrent()
    val expected =
        if (activityFails) {
          initial.copy(activitiesLoadState = ActivitiesLoadState.ERROR)
        } else {
          initial.copy(
              activityMarkers = listOf(accepted, suggestion).toTripMarkerUiStates(),
              viewport =
                  TripMapViewport.FitAll(
                      listOf(PARIS, LONDON, suggestion.location).map {
                        MapCoordinate(it.latitude, it.longitude)
                      }
                  ),
              activitiesLoadState = ActivitiesLoadState.LOADED,
          )
        }
    assertEquals(
        expected.copy(
            members = if (profilesFirst) profiles else initial.members,
            resolvedMemberNames = if (profilesFirst) names else null,
            photographerNamesState =
                if (profilesFirst) PhotographerNamesState.LOADED
                else PhotographerNamesState.LOADING,
        ),
        viewModel.uiState.value,
    )

    if (!profilesFirst) {
      pendingUsers.complete(listOf(ALICE))
    }
    advanceUntilIdle()

    assertEquals(
        expected.copy(
            members = profiles,
            resolvedMemberNames = names,
            photographerNamesState = PhotographerNamesState.LOADED,
        ),
        viewModel.uiState.value,
    )
    assertEquals(1, tripRequests)
    assertEquals(2, activityRequests)
  }

  private class OtherViewModel : ViewModel()

  /** Loads a trip with the given members and returns their display information. */
  private fun TestScope.loadMembers(
      vararg memberIds: String,
      users: List<User> = emptyList(),
  ): Map<String, MemberDisplayInfo> {
    val viewModel =
        createViewModel(
            FakeTripRepository(trips = listOf(trip(TRIP_ID, memberIds = memberIds.toList()))),
            FakeUserRepository(ALICE, users),
        )
    advanceUntilIdle()
    return (viewModel.uiState.value as TripMapUiState.Loaded).members
  }

  private fun createViewModel(
      repository: TripRepository,
      userRepository: UserRepository = FakeUserRepository(ALICE),
      activityRepository: ActivityRepository = FakeActivityRepository(),
      photoRepository: PhotoRepository = FakePhotoRepository(),
      zone: ZoneId = ZoneId.systemDefault(),
  ): TripMapViewModel =
      TripMapViewModel(
              tripId = TRIP_ID,
              tripRepository = repository,
              activityRepository = activityRepository,
              userRepository = userRepository,
              photoRepository = photoRepository,
              zone = zone,
          )
          .also {
            store.put("map", it)
            it.onMapShown()
          }

  private fun repository(load: suspend () -> List<Trip>): TripRepository =
      object : TripRepository by FakeTripRepository() {
        override suspend fun readTripPlan(tripId: String): TripPlanRead =
            TripPlanRead(TripReadResult.ServerConfirmed(load().singleOrNull { it.uid == tripId }))
      }

  private fun activityRepository(load: suspend (String) -> List<Activity>): ActivityRepository =
      object : PayloadActivityRepository() {
        override fun observeActivities(tripId: String): Flow<List<Activity>> = flow {
          emit(load(tripId))
        }
      }

  private fun userRepository(load: suspend () -> List<User>): UserRepository =
      object : UserRepository by FakeUserRepository(ALICE) {
        override suspend fun getUsers(userIds: Set<String>): List<User> = load()
      }

  private fun activity(
      id: String,
      type: ActivityType = ActivityType.ACCEPTED,
      tripId: String = TRIP_ID,
  ): Activity =
      Activity(
          uid = id,
          tripId = tripId,
          activityType = type,
          name = "$id activity",
          description = null,
          location = PARIS,
          startTime = Timestamp(0, 0),
          endTime = null,
          createdByUserId = ALICE.uid,
          creationTime = Timestamp(0, 0),
      )

  private fun trip(
      id: String,
      destinations: List<TripLocation> = emptyList(),
      memberIds: List<String> = listOf(ALICE.uid),
  ): Trip =
      Trip(
          uid = id,
          name = "$id trip",
          description = null,
          destinations = destinations,
          startDate = Timestamp(0, 0),
          endDate = Timestamp(0, 0),
          flexibleDates = false,
          travelMode = TravelMode.SOLO,
          travelerCount = 1,
          ownerId = memberIds.firstOrNull().orEmpty(),
          memberIds = memberIds,
          status = TripStatus.PLANNED,
          createdAt = Timestamp(0, 0),
      )

  private companion object {
    const val TRIP_ID = "trip-1"
    const val OTHER_TRIP_ID = "trip-2"
    val PARIS = TripLocation(latitude = 48.8566, longitude = 2.3522, name = "Paris")
    val LONDON = TripLocation(latitude = 51.5074, longitude = -0.1278, name = "London")
    const val ALICE_AVATAR = "https://example.com/alice.png"
    const val BOB_AVATAR = "https://example.com/bob.png"
    val ALICE = User(uid = "alice-id", displayName = "Alice", profilePictureUrl = ALICE_AVATAR)
    val BOB = User(uid = "bob-id", displayName = "Bob", profilePictureUrl = BOB_AVATAR)
  }
}
