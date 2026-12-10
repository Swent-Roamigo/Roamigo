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
import com.swent.roamigo.model.trip.inviting.FakeTripInvitationService
import com.swent.roamigo.model.trip.inviting.InvitationException
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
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
  private val service = FakeTripInvitationService()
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
      tripRepository: TripRepository =
          FakeTripRepository(
              trips = listOf(loadedTrip),
              membersByTripId = mapOf("trip" to members),
          ),
      deletionService: FakeTripDeletionService? = null,
  ) =
      TripMembersViewModel(
          "trip",
          tripRepository,
          FakeUserRepository(
              User("alex", "Alex", null),
              listOf(User("sam", "Sam", null)),
              failure,
          ),
          service,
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
                invitationService = service,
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
            TripMembersViewModel(
                "trip",
                repository,
                FakeUserRepository(User("alex", "Alex", null)),
                invitationService = service,
            )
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
            TripMembersViewModel(
                "trip",
                repository,
                FakeUserRepository(User("alex", "Alex", null)),
                invitationService = service,
            )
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
  fun aLateOlderProfileReadCannotReplaceTheNewerSnapshot() =
      runTest(dispatcher) {
        var reads = 0
        var oldRead: Continuation<List<User>>? = null

        val alex = User("alex", "Alex", null)
        val oldProfiles = listOf(alex, User("sam", "Sam", null))
        val newProfiles = listOf(alex, User("sam", "Samuel", null))

        val users =
            object : UserRepository by FakeUserRepository(alex) {
              override suspend fun getUsers(userIds: Set<String>): List<User> {
                return if (++reads == 1) {
                  // Deliberately simulate a non-cooperative repository call.
                  suspendCoroutine { oldRead = it }
                } else {
                  newProfiles
                }
              }
            }

        val model =
            TripMembersViewModel(
                "trip",
                FakeTripRepository(
                    trips = listOf(trip),
                    membersByTripId = mapOf("trip" to members),
                ),
                users,
                invitationService = service,
            )

        try {
          advanceUntilIdle()
          assertEquals(1, reads)
          checkNotNull(oldRead)

          model.retry()
          advanceUntilIdle()

          val latest = model.uiState.value as TripMembersUiState.Loaded
          assertEquals(2, reads)
          assertEquals(
              "Samuel",
              latest.members.single { it.userId == "sam" }.name,
          )

          val continuation = checkNotNull(oldRead)
          oldRead = null
          continuation.resume(oldProfiles)
          advanceUntilIdle()

          assertEquals(latest, model.uiState.value)
          assertEquals(2, reads)
        } finally {
          oldRead?.resume(oldProfiles)
          advanceUntilIdle()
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
                service,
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
                service,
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
                canRemove = true,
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
                service,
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
  fun theOrganiserRemovesAMemberAndTheyLeaveTheList() =
      runTest(dispatcher) {
        val model = viewModel(currentUserId = "alex")
        advanceUntilIdle()

        model.removeMember("sam")
        advanceUntilIdle()

        assertEquals(listOf("trip" to "sam"), service.removedMembers)
        val loaded = model.uiState.value as TripMembersUiState.Loaded
        assertEquals(listOf("alex"), loaded.members.map { it.userId })
        assertEquals(null, loaded.removingUserId)
        assertEquals(false, loaded.removalFailed)
      }

  @Test
  fun aRemovalThatWorkedIsNotUndoneByAFailingReload() =
      runTest(dispatcher) {
        val delegate =
            FakeTripRepository(trips = listOf(trip), membersByTripId = mapOf("trip" to members))
        var readsFail = false
        val repository =
            object : TripRepository by delegate {
              override suspend fun getMembersForTrip(tripId: String): List<TripMember> {
                if (readsFail) throw IOException("offline")
                return delegate.getMembersForTrip(tripId)
              }
            }
        val model = viewModel(currentUserId = "alex", tripRepository = repository)
        advanceUntilIdle()
        readsFail = true

        model.removeMember("sam")
        advanceUntilIdle()

        // A reload after the removal would fail and turn the list into an error.
        assertEquals(
            listOf("alex"),
            (model.uiState.value as TripMembersUiState.Loaded).members.map { it.userId },
        )
      }

  @Test
  fun whenTheBackendSaysNotAllowedTheScreenIsReloadedInsteadOfOfferingARetry() =
      runTest(dispatcher) {
        val model = viewModel(currentUserId = "alex")
        advanceUntilIdle()
        service.failure = InvitationException.NotAllowed()

        model.removeMember("sam")
        advanceUntilIdle()

        val loaded = model.uiState.value as TripMembersUiState.Loaded
        assertEquals(false, loaded.removalFailed)
        assertEquals(null, loaded.removingUserId)
        assertEquals(listOf("alex", "sam"), loaded.members.map { it.userId })
      }

  @Test
  fun theRemovalShowsAsInProgressWhileTheBackendAnswers() =
      runTest(dispatcher) {
        val model = viewModel(currentUserId = "alex")
        advanceUntilIdle()
        service.gate = CompletableDeferred()

        model.removeMember("sam")
        advanceUntilIdle()
        assertEquals("sam", (model.uiState.value as TripMembersUiState.Loaded).removingUserId)

        // A second removal while one runs is ignored, so a double tap cannot send two.
        model.removeMember("alex")
        advanceUntilIdle()
        assertEquals(listOf("trip" to "sam"), service.removedMembers)

        service.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(null, (model.uiState.value as TripMembersUiState.Loaded).removingUserId)
      }

  @Test
  fun aFailedRemovalKeepsTheMemberAndSaysSo() =
      runTest(dispatcher) {
        val model = viewModel(currentUserId = "alex")
        advanceUntilIdle()
        service.failure = InvitationException.Unavailable()

        model.removeMember("sam")
        advanceUntilIdle()

        val loaded = model.uiState.value as TripMembersUiState.Loaded
        assertEquals(listOf("alex", "sam"), loaded.members.map { it.userId })
        assertEquals(true, loaded.removalFailed)
        assertEquals(null, loaded.removingUserId)

        model.dismissRemovalFailure()
        assertEquals(false, (model.uiState.value as TripMembersUiState.Loaded).removalFailed)
      }

  @Test
  fun aMemberWhoIsNotTheOrganiserCannotRemoveAnyone() =
      runTest(dispatcher) {
        val model = viewModel(currentUserId = "sam")
        advanceUntilIdle()

        model.removeMember("alex")
        advanceUntilIdle()

        assertEquals(emptyList<Pair<String, String>>(), service.removedMembers)
        assertEquals(false, (model.uiState.value as TripMembersUiState.Loaded).canRemove)
      }

  @Test
  fun aCancelledRemovalIsNotReportedAsAFailure() =
      runTest(dispatcher) {
        val model = viewModel(currentUserId = "alex")
        advanceUntilIdle()
        service.failure = kotlinx.coroutines.CancellationException("screen left")

        model.removeMember("sam")
        advanceUntilIdle()

        val loaded = model.uiState.value as TripMembersUiState.Loaded
        assertEquals(null, loaded.removingUserId)
        assertEquals(false, loaded.removalFailed)
        assertEquals(listOf("alex", "sam"), loaded.members.map { it.userId })
        model.retry()
        advanceUntilIdle()

        assertEquals(loaded, model.uiState.value)
      }

  @Test
  fun removingOrDismissingBeforeTheMembersAreKnownDoesNothing() =
      runTest(dispatcher) {
        // Still loading: no member list exists yet, so nothing can be removed or dismissed.
        val loading = viewModel(currentUserId = "alex")
        loading.removeMember("sam")
        loading.dismissRemovalFailure()
        assertEquals(TripMembersUiState.Loading, loading.uiState.value)
        advanceUntilIdle()
        assertEquals(emptyList<Pair<String, String>>(), service.removedMembers)

        // A failed load has no members either.
        val failed = viewModel(failure = IOException("offline"), currentUserId = "alex")
        advanceUntilIdle()
        failed.removeMember("sam")
        failed.dismissRemovalFailure()
        advanceUntilIdle()
        assertEquals(TripMembersUiState.Error, failed.uiState.value)
        assertEquals(emptyList<Pair<String, String>>(), service.removedMembers)
      }

  @Test
  fun refreshesAndOtherRemovalsAreIgnoredWhileRemovalIsPending() =
      runTest(dispatcher) {
        var snapshot = members + TripMember("mia", TripMemberRole.EDITOR, now)
        var reads = 0
        val repository =
            object : TripRepository by FakeTripRepository(trips = listOf(trip)) {
              override suspend fun getMembersForTrip(tripId: String): List<TripMember> {
                reads++
                return snapshot
              }
            }

        val model =
            viewModel(
                currentUserId = "alex",
                tripRepository = repository,
            )

        model.refreshOnResume()
        advanceUntilIdle()
        assertEquals(1, reads)

        val gate = CompletableDeferred<Unit>()
        service.gate = gate

        try {
          model.removeMember("sam")
          advanceUntilIdle()

          val removing = model.uiState.value as TripMembersUiState.Loaded
          assertEquals("sam", removing.removingUserId)

          // Manual refresh must not reset the removal state.
          model.retry()
          advanceUntilIdle()
          assertEquals(removing, model.uiState.value)
          assertEquals(1, reads)

          // Returning to the screen must not reset it either.
          model.refreshOnResume()
          advanceUntilIdle()
          assertEquals(removing, model.uiState.value)
          assertEquals(1, reads)

          // Another valid member cannot be removed concurrently.
          model.removeMember("mia")
          advanceUntilIdle()
          assertEquals(listOf("trip" to "sam"), service.removedMembers)

          // Simulate the server committing the removal.
          snapshot = snapshot.filterNot { it.userId == "sam" }
          gate.complete(Unit)
          advanceUntilIdle()

          val loaded = model.uiState.value as TripMembersUiState.Loaded
          assertEquals(listOf("alex", "mia"), loaded.members.map { it.userId })
          assertEquals(null, loaded.removingUserId)
          assertEquals(false, loaded.removalFailed)

          // Manual and automatic refresh work again after completion.
          model.retry()
          advanceUntilIdle()
          assertEquals(2, reads)
          assertEquals(loaded, model.uiState.value)

          model.refreshOnResume()
          advanceUntilIdle()
          assertEquals(3, reads)
          assertEquals(loaded, model.uiState.value)
        } finally {
          gate.complete(Unit)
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
        val deletions = FakeTripDeletionService()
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
                    service,
                    currentUserId = "alex",
                    deletionService = deletions,
                )
                .create(TripMembersViewModel::class.java)
        advanceUntilIdle()

        assertEquals(true, (model.uiState.value as TripMembersUiState.Loaded).canDelete)
        model.requestDeletion()
        model.confirmDeletion()
        advanceUntilIdle()
        assertEquals(listOf("trip"), deletions.deleted)
      }
}
