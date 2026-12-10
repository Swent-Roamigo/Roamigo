// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.members

import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.FakeTripDeletionService
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripDeletionException
import com.swent.roamigo.model.trip.TripMember
import com.swent.roamigo.model.trip.TripMemberRole
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TripMembersViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val now = Timestamp.now()
  private val trip =
      Trip(
          uid = "trip",
          name = "Lisbon",
          description = null,
          destinations = emptyList(),
          startDate = now,
          endDate = now,
          flexibleDates = false,
          travelMode = TravelMode.GROUP,
          travelerCount = 2,
          ownerId = "alex",
          memberIds = listOf("alex", "sam"),
          status = TripStatus.PLANNED,
          createdAt = now,
      )
  private val members =
      listOf(
          TripMember("alex", TripMemberRole.OWNER, now),
          TripMember("sam", TripMemberRole.EDITOR, now),
          TripMember("sam", TripMemberRole.EDITOR, now),
      )

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After fun tearDown() = Dispatchers.resetMain()

  private fun viewModel(
      failure: Exception? = null,
      currentUserId: String? = null,
      loadedTrip: Trip = trip,
      deletionService: FakeTripDeletionService? = null,
  ) =
      TripMembersViewModel(
          "trip",
          FakeTripRepository(
              trips = listOf(loadedTrip),
              membersByTripId = mapOf("trip" to members),
          ),
          FakeUserRepository(
              User("alex", "Alex", null),
              listOf(User("sam", "Sam", null)),
              failure,
          ),
          currentUserId = currentUserId,
          deletionService = deletionService,
      )

  @Test
  fun returningToMembersAndManualRefreshReadNewMembership() =
      runTest(dispatcher) {
        var snapshot = members
        var reads = 0
        val repository =
            object : TripRepository by FakeTripRepository(trips = listOf(trip)) {
              override suspend fun getMembersForTrip(tripId: String): List<TripMember> {
                reads++
                return snapshot
              }
            }
        val model =
            TripMembersViewModel(
                "trip",
                repository,
                FakeUserRepository(User("alex", "Alex", null)),
                currentUserId = "alex",
            )
        model.refreshOnResume()
        advanceUntilIdle()
        assertEquals(1, reads)
        assertEquals(
            listOf("alex", "sam"),
            (model.uiState.value as TripMembersUiState.Loaded).members.map { it.userId },
        )
        snapshot = members + TripMember("mia", TripMemberRole.EDITOR, now)
        model.refreshOnResume()
        advanceUntilIdle()
        assertEquals(
            listOf("alex", "sam", "mia"),
            (model.uiState.value as TripMembersUiState.Loaded).members.map { it.userId },
        )
        snapshot = members
        model.retry()
        advanceUntilIdle()
        assertEquals(
            listOf("alex", "sam"),
            (model.uiState.value as TripMembersUiState.Loaded).members.map { it.userId },
        )
        assertEquals(3, reads)
      }

  @Test
  fun aLateOlderMembersReadCannotReplaceTheNewerSnapshot() =
      runTest(dispatcher) {
        val oldRead = CompletableDeferred<Unit>()
        val newer = members + TripMember("mia", TripMemberRole.EDITOR, now)
        var reads = 0
        val repository =
            object : TripRepository by FakeTripRepository(trips = listOf(trip)) {
              override suspend fun getMembersForTrip(tripId: String): List<TripMember> {
                return if (++reads == 1) {
                  withContext(NonCancellable) { oldRead.await() }
                  members
                } else newer
              }
            }
        val model =
            TripMembersViewModel("trip", repository, FakeUserRepository(User("alex", "Alex", null)))
        advanceUntilIdle()
        model.retry()
        advanceUntilIdle()
        val latest = model.uiState.value as TripMembersUiState.Loaded
        assertEquals(listOf("alex", "sam", "mia"), latest.members.map { it.userId })
        oldRead.complete(Unit)
        advanceUntilIdle()
        assertEquals(latest, model.uiState.value)
      }

  @Test
  fun aLateOlderMembersFailureCannotReplaceTheNewerSnapshot() =
      runTest(dispatcher) {
        val oldRead = CompletableDeferred<Unit>()
        val newer = members + TripMember("mia", TripMemberRole.EDITOR, now)
        var reads = 0
        val repository =
            object : TripRepository by FakeTripRepository(trips = listOf(trip)) {
              override suspend fun getMembersForTrip(tripId: String): List<TripMember> {
                return if (++reads == 1) {
                  withContext(NonCancellable) {
                    oldRead.await()
                    throw java.io.IOException("Old request failed")
                  }
                } else newer
              }
            }
        val model =
            TripMembersViewModel("trip", repository, FakeUserRepository(User("alex", "Alex", null)))
        try {
          advanceUntilIdle()
          assertEquals(1, reads)
          model.retry()
          advanceUntilIdle()
          val latest = model.uiState.value as TripMembersUiState.Loaded
          assertEquals(listOf("alex", "sam", "mia"), latest.members.map { it.userId })
          oldRead.complete(Unit)
          advanceUntilIdle()
          assertEquals(latest, model.uiState.value)
          assertEquals(2, reads)
        } finally {
          oldRead.complete(Unit)
        }
      }

  @Test
  fun loadsDistinctMembersWithTheOrganiserMarked() =
      runTest(dispatcher) {
        val model = viewModel()
        advanceUntilIdle()

        assertEquals(
            TripMembersUiState.Loaded(
                listOf(
                    TripMemberUiModel("alex", "Alex", isOrganiser = true),
                    TripMemberUiModel("sam", "Sam", isOrganiser = false),
                )
            ),
            model.uiState.value,
        )
      }

  @Test
  fun reportsAnErrorWithoutTechnicalDetailsWhenLoadingFails() =
      runTest(dispatcher) {
        val model = viewModel(failure = IOException("backend detail"))
        advanceUntilIdle()

        assertEquals(TripMembersUiState.Error, model.uiState.value)
      }

  @Test
  fun aMissingTripIsAnErrorAndNotAnEmptyMemberList() =
      runTest(dispatcher) {
        val model =
            TripMembersViewModel(
                "trip",
                FakeTripRepository(trips = emptyList(), membersByTripId = mapOf("trip" to members)),
                FakeUserRepository(User("alex", "Alex", null), listOf(User("sam", "Sam", null))),
            )
        advanceUntilIdle()

        assertEquals(TripMembersUiState.Error, model.uiState.value)
      }

  @Test
  fun theSignedInUserKeepsTheirAccountNameWhenTheProfileSourceDoesNotKnowThem() =
      runTest(dispatcher) {
        val model =
            TripMembersViewModel(
                "trip",
                FakeTripRepository(
                    trips = listOf(trip),
                    membersByTripId = mapOf("trip" to members),
                ),
                // Knows Sam only, like the placeholder repository that does not know the account.
                FakeUserRepository(
                    User("someone", "Someone", null),
                    listOf(User("sam", "Sam", null)),
                ),
                currentUserId = "alex",
                currentUserName = "Alex Account",
            )
        advanceUntilIdle()

        assertEquals(
            TripMembersUiState.Loaded(
                listOf(
                    TripMemberUiModel("alex", "Alex Account", isOrganiser = true),
                    TripMemberUiModel("sam", "Sam", isOrganiser = false),
                ),
                canInvite = true,
            ),
            model.uiState.value,
        )
      }

  @Test
  fun aProfileNameIsPreferredOverTheAccountName() =
      runTest(dispatcher) {
        val model =
            TripMembersViewModel(
                "trip",
                FakeTripRepository(
                    trips = listOf(trip),
                    membersByTripId = mapOf("trip" to members),
                ),
                FakeUserRepository(User("alex", "Alex", null), listOf(User("sam", "Sam", null))),
                currentUserId = "alex",
                currentUserName = "Account Name",
            )
        advanceUntilIdle()

        val loaded = model.uiState.value as TripMembersUiState.Loaded
        assertEquals("Alex", loaded.members.first().name)
      }

  @Test
  fun invitationPermissionUsesAuthoritativeTripMembership() =
      runTest(dispatcher) {
        val cases =
            listOf(
                Triple(trip, "alex", true),
                Triple(trip, "sam", false),
                Triple(trip.copy(memberIds = listOf("sam")), "alex", false),
                Triple(trip.copy(ownerId = "sam"), "alex", false),
                Triple(trip, null, false),
                Triple(trip, "", false),
            )

        for ((candidate, userId, expected) in cases) {
          val model = viewModel(currentUserId = userId, loadedTrip = candidate)
          advanceUntilIdle()

          val loaded = model.uiState.value as TripMembersUiState.Loaded
          assertEquals(expected, loaded.canInvite)
        }
      }

  @Test
  fun onlyTheOwnerCanDeleteAndOnlyWhenDeletionIsAvailable() =
      runTest(dispatcher) {
        val cases =
            listOf(
                Triple("alex", FakeTripDeletionService(), true),
                Triple("sam", FakeTripDeletionService(), false),
                Triple("alex", null, false),
            )

        for ((userId, service, expected) in cases) {
          val model = viewModel(currentUserId = userId, deletionService = service)
          advanceUntilIdle()

          val loaded = model.uiState.value as TripMembersUiState.Loaded
          assertEquals(expected, loaded.canDelete)
        }
      }

  @Test
  fun deletionAsksForConfirmationAndCancelDeletesNothing() =
      runTest(dispatcher) {
        val service = FakeTripDeletionService()
        val model = viewModel(currentUserId = "alex", deletionService = service)

        model.requestDeletion()
        assertEquals(TripDeletionUiState.Confirming, model.deletion.value)
        model.dismissDeletion()
        advanceUntilIdle()

        assertEquals(TripDeletionUiState.Idle, model.deletion.value)
        assertEquals(emptyList<String>(), service.deleted)
      }

  @Test
  fun aConfirmedDeletionIsSentOnceAndEndsDeleted() =
      runTest(dispatcher) {
        val service = FakeTripDeletionService().apply { gate = CompletableDeferred() }
        val model = viewModel(currentUserId = "alex", deletionService = service)

        model.requestDeletion()
        model.confirmDeletion()
        model.confirmDeletion()
        model.dismissDeletion()
        advanceUntilIdle()
        assertEquals(TripDeletionUiState.Deleting, model.deletion.value)

        service.gate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(TripDeletionUiState.Deleted, model.deletion.value)
        assertEquals(listOf("trip"), service.deleted)
      }

  @Test
  fun aFailedDeletionCanBeRetried() =
      runTest(dispatcher) {
        val service = FakeTripDeletionService(TripDeletionException.Unavailable())
        val model = viewModel(currentUserId = "alex", deletionService = service)

        model.requestDeletion()
        model.confirmDeletion()
        advanceUntilIdle()
        assertEquals(TripDeletionUiState.Failed(notAllowed = false), model.deletion.value)

        service.failure = null
        model.confirmDeletion()
        advanceUntilIdle()

        assertEquals(TripDeletionUiState.Deleted, model.deletion.value)
        assertEquals(listOf("trip"), service.deleted)
      }

  @Test
  fun aRefusedDeletionTellsTheUserTheyAreNotAllowedAndIsNotSentAgain() =
      runTest(dispatcher) {
        val service = FakeTripDeletionService(TripDeletionException.NotAllowed())
        val model = viewModel(currentUserId = "alex", deletionService = service)

        model.requestDeletion()
        model.confirmDeletion()
        advanceUntilIdle()
        assertEquals(TripDeletionUiState.Failed(notAllowed = true), model.deletion.value)

        // Even if the server would now accept it, a refused user is not sent again.
        service.failure = null
        model.confirmDeletion()
        advanceUntilIdle()

        assertEquals(TripDeletionUiState.Failed(notAllowed = true), model.deletion.value)
        assertEquals(emptyList<String>(), service.deleted)
      }

  @Test
  fun deletionIsNotSentWithoutConfirmation() =
      runTest(dispatcher) {
        val service = FakeTripDeletionService()
        val model = viewModel(currentUserId = "alex", deletionService = service)

        model.confirmDeletion()
        advanceUntilIdle()

        assertEquals(TripDeletionUiState.Idle, model.deletion.value)
        assertEquals(emptyList<String>(), service.deleted)
      }

  @Test
  fun askingAgainWhileTheDeletionRunsChangesNothing() =
      runTest(dispatcher) {
        val service = FakeTripDeletionService().apply { gate = CompletableDeferred() }
        val model = viewModel(currentUserId = "alex", deletionService = service)

        model.requestDeletion()
        model.confirmDeletion()
        model.requestDeletion()
        advanceUntilIdle()

        assertEquals(TripDeletionUiState.Deleting, model.deletion.value)
        service.gate?.complete(Unit)
      }

  @Test
  fun aFailureCanBeDismissed() =
      runTest(dispatcher) {
        val model =
            viewModel(
                currentUserId = "alex",
                deletionService = FakeTripDeletionService(TripDeletionException.Unavailable()),
            )

        model.requestDeletion()
        model.confirmDeletion()
        advanceUntilIdle()
        model.dismissDeletion()

        assertEquals(TripDeletionUiState.Idle, model.deletion.value)
      }

  @Test
  fun withoutADeletionServiceConfirmingDoesNothing() =
      runTest(dispatcher) {
        val model = viewModel(currentUserId = "alex")

        model.requestDeletion()
        model.confirmDeletion()
        advanceUntilIdle()

        assertEquals(TripDeletionUiState.Confirming, model.deletion.value)
      }

  @Test
  fun theFactoryPassesTheDeletionService() =
      runTest(dispatcher) {
        val service = FakeTripDeletionService()
        val model =
            TripMembersViewModel.factory(
                    "trip",
                    FakeTripRepository(
                        trips = listOf(trip),
                        membersByTripId = mapOf("trip" to members),
                    ),
                    FakeUserRepository(
                        User("alex", "Alex", null),
                        listOf(User("sam", "Sam", null)),
                    ),
                    currentUserId = "alex",
                    deletionService = service,
                )
                .create(TripMembersViewModel::class.java)
        advanceUntilIdle()

        assertEquals(true, (model.uiState.value as TripMembersUiState.Loaded).canDelete)
        model.requestDeletion()
        model.confirmDeletion()
        advanceUntilIdle()
        assertEquals(listOf("trip"), service.deleted)
      }
}
