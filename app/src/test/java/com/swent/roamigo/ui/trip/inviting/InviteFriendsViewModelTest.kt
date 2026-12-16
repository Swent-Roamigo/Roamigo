// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.google.firebase.Timestamp
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.friends.Friendship
import com.swent.roamigo.model.friends.otherUserId
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.MAX_GROUP_TRAVELER_COUNT
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.FakeTripInvitationService
import com.swent.roamigo.model.trip.inviting.InvitationException
import com.swent.roamigo.model.trip.inviting.OutgoingTripInvitation
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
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
class InviteFriendsViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val models = ViewModelStore()

  private val auth =
      FakeAuthRepository(
          AuthenticatedUser("alice", "Alice", null, null),
          initiallySignedIn = true,
      )

  private val store = FakeFriendRepository.Store()
  private val friends = FakeFriendRepository("alice", store)
  private val fake = FakeTripInvitationService()

  private val users =
      FakeUserRepository(
          User("alice", "Alice", null),
          listOf(
              User("bob", "Same name", "https://example.com/bob.jpg"),
              User("carol", "Same name", ""),
              User("blank", " ", null),
          ),
      )

  private val time = Timestamp(1_800_000_000L, 0)

  private var trip =
      Trip(
          "trip",
          "Lisbon",
          null,
          emptyList(),
          time,
          time,
          false,
          TravelMode.GROUP,
          3,
          "alice",
          listOf("alice"),
          TripStatus.PLANNED,
          time,
      )

  private val trips =
      object : TripRepository by FakeTripRepository() {
        override suspend fun getTrip(tripId: String): Trip? = trip.takeIf { it.uid == tripId }
      }

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After
  fun tearDown() {
    models.clear()
    Dispatchers.resetMain()
  }

  private suspend fun befriend(vararg ids: String) {
    for (id in ids) {
      val request = friends.sendFriendRequest(id)

      FakeFriendRepository(id, store).acceptFriendRequest("alice", request.uid)
    }
  }

  private fun model(
      service: TripInvitationService = fake,
      userRepository: UserRepository = users,
  ) =
      ViewModelProvider(
              models,
              InviteFriendsViewModel.factory(
                  "trip",
                  "alice",
                  service,
                  friends,
                  trips,
                  userRepository,
                  auth,
              ),
          )[InviteFriendsViewModel::class.java]
          .also { it.refresh() }

  private fun InviteFriendsViewModel.row(id: String) =
      uiState.value.friends.single { it.userId == id }

  @Test
  fun profileFailuresPreserveEstablishedFriendships() =
      runTest(dispatcher) {
        befriend("bob")
        var failure: Exception? = IllegalStateException("offline")
        val repository =
            object : UserRepository by users {
              override suspend fun getUsers(userIds: Set<String>): List<User> {
                failure?.let { throw it }
                return users.getUsers(userIds)
              }
            }
        val vm = model(userRepository = repository)
        runCurrent()
        assertNull(vm.row("bob").name)
        assertTrue(vm.uiState.value.canAct)
        assertEquals(ProfileAvailability.UNAVAILABLE, vm.uiState.value.profileAvailability)
        vm.send("bob")
        runCurrent()
        assertTrue(fake.directSentFor.isEmpty())

        failure = CancellationException("Cancelled task")
        vm.refresh()
        runCurrent()
        assertNull(vm.row("bob").name)

        failure = null
        vm.refresh()
        runCurrent()
        assertEquals("Same name", vm.row("bob").name)
        assertEquals(ProfileAvailability.COMPLETE, vm.uiState.value.profileAvailability)
        vm.send("bob")
        runCurrent()
        assertEquals(listOf("trip" to "bob"), fake.directSentFor)
      }

  @Test
  fun missingProfilesPreservePendingAndMemberStatusAndAllowRevocation() =
      runTest(dispatcher) {
        befriend("unknown", "blank")
        trip = trip.copy(memberIds = listOf("alice", "blank"))
        val key = DirectInvitationKey("invitation", "generation")
        fake.sentInvitations += OutgoingTripInvitation(key, "trip", "unknown", Instant.MAX)
        val vm = model()
        runCurrent()
        assertEquals(ProfileAvailability.COMPLETE, vm.uiState.value.profileAvailability)
        assertTrue(vm.row("blank").isMember)
        assertEquals(key, vm.row("unknown").pendingKey)
        vm.revoke("unknown", key)
        runCurrent()
        assertEquals(listOf(key), fake.directRevoked)
        assertNull(vm.row("unknown").pendingKey)
        assertEquals(ProfileAvailability.UNAVAILABLE, vm.uiState.value.profileAvailability)
        vm.send("unknown")
        runCurrent()
        assertTrue(fake.directSentFor.isEmpty())
      }

  @Test
  fun invitationErrorsHaveAppropriateFeedback() {
    assertEquals(R.string.direct_invite_full, invitationActionError(InvitationException.Full()))
    assertEquals(
        R.string.direct_invite_not_allowed,
        invitationActionError(InvitationException.NotAllowed()),
    )
    assertEquals(
        R.string.direct_invite_action_failed,
        invitationActionError(IllegalStateException()),
    )
  }

  @Test
  fun loadsEstablishedFriendsWithFallbacksAndMembershipPrecedence() =
      runTest(dispatcher) {
        befriend("bob", "carol", "unknown", "blank")

        friends.sendFriendRequest("pending-friend")

        trip = trip.copy(memberIds = listOf("alice", "carol"))

        fake.sentInvitations +=
            OutgoingTripInvitation(
                DirectInvitationKey("old", "r1"),
                "trip",
                "carol",
                Instant.MAX,
            )

        val vm = model()

        assertEquals(InvitationLoadState.LOADING, vm.uiState.value.loadState)

        runCurrent()

        assertEquals(
            listOf("bob", "carol", "blank", "unknown"),
            vm.uiState.value.friends.map { it.userId },
        )

        assertNull(vm.row("unknown").name)
        assertNull(vm.row("blank").name)
        assertNull(vm.row("carol").photoUrl)
        assertEquals("https://example.com/bob.jpg", vm.row("bob").photoUrl)

        assertEquals(vm.row("bob").name, vm.row("carol").name)
        assertTrue(vm.row("carol").isMember)
        assertNull(vm.row("carol").pendingKey)

        assertEquals(ProfileAvailability.PARTIAL, vm.uiState.value.profileAvailability)
        vm.send("unknown")
        vm.send("blank")
        vm.send("carol")
        vm.send("alice")
        vm.send("pending-friend")
        vm.revoke("carol", DirectInvitationKey("old", "r1"))
        vm.revoke("stranger", DirectInvitationKey("old", "r1"))

        runCurrent()

        assertTrue(fake.directSentFor.isEmpty())
        assertTrue(fake.directRevoked.isEmpty())
      }

  @Test
  fun sendsOnceAndRevokesOnlyTheDisplayedGeneration() =
      runTest(dispatcher) {
        befriend("bob")

        val vm = model()
        runCurrent()

        val gate = CompletableDeferred<Unit>()
        fake.gate = gate

        vm.send("bob")
        vm.send("bob")
        runCurrent()

        assertEquals("bob", vm.uiState.value.processingUserId)
        assertFalse(vm.uiState.value.canAct)
        vm.revoke("bob", DirectInvitationKey("old", "r1"))
        assertEquals(listOf("trip" to "bob"), fake.directSentFor)

        gate.complete(Unit)
        runCurrent()

        val key = requireNotNull(vm.row("bob").pendingKey)

        vm.send("bob")
        vm.revoke("bob", key.copy(requestId = "obsolete"))
        runCurrent()

        assertTrue(fake.directRevoked.isEmpty())

        vm.revoke("bob", key)
        vm.revoke("bob", key)
        runCurrent()

        assertEquals(listOf(key), fake.directRevoked)
        assertNull(vm.row("bob").pendingKey)
        assertEquals(1, fake.directSentFor.size)
      }

  @Test
  fun nonOwnerDoesNotReadOrMutateSentInvitations() =
      runTest(dispatcher) {
        befriend("bob")

        val original = trip
        val vm = model()

        for (invalidTrip in
            listOf(
                original.copy(ownerId = "bob", memberIds = listOf("alice", "bob")),
                original.copy(memberIds = listOf("bob")),
                original.copy(uid = "missing"),
            )) {
          trip = invalidTrip
          vm.refresh()
          runCurrent()

          assertEquals(InvitationLoadState.NOT_ALLOWED, vm.uiState.value.loadState)
          vm.send("bob")
          runCurrent()

          assertTrue(fake.sentInvitationsRequestedFor.isEmpty())
          assertTrue(fake.directSentFor.isEmpty())
        }
      }

  @Test
  fun capacityUsesActualMemberCountNotPlannedTravelerCount() =
      runTest(dispatcher) {
        befriend("bob")

        trip =
            trip.copy(memberIds = listOf("alice") + List(MAX_GROUP_TRAVELER_COUNT - 1) { "m$it" })

        val vm = model()
        runCurrent()

        assertTrue(vm.uiState.value.isFull)

        vm.send("bob")
        runCurrent()

        assertTrue(fake.directSentFor.isEmpty())
      }

  @Test
  fun membershipAndFriendshipChangesAreReconciledOnRefresh() =
      runTest(dispatcher) {
        befriend("bob", "carol")

        val vm = model()
        runCurrent()

        val relation =
            friends.getFriends().single { "carol" in listOf(it.firstUserId, it.secondUserId) }

        friends.removeFriend("carol", relation.uid)

        trip = trip.copy(memberIds = listOf("alice", "bob"))

        vm.refresh()
        runCurrent()

        assertEquals(listOf("bob"), vm.uiState.value.friends.map { it.userId })
        assertTrue(vm.row("bob").isMember)
      }

  @Test
  fun offlineLoadCanRecoverToAnEmptyFriendsList() =
      runTest(dispatcher) {
        fake.failure = InvitationException.Unavailable()

        val vm = model()
        runCurrent()

        assertEquals(InvitationLoadState.FAILED, vm.uiState.value.loadState)
        assertFalse(vm.uiState.value.canAct)

        fake.failure = null
        vm.refresh()
        runCurrent()

        assertEquals(InvitationLoadState.READY, vm.uiState.value.loadState)
        assertTrue(vm.uiState.value.friends.isEmpty())
      }

  @Test
  fun confirmedSendSurvivesFailedRefreshWithoutAllowingAnotherSend() =
      runTest(dispatcher) {
        befriend("bob", "carol")

        val service =
            object : TripInvitationService by fake {
              override suspend fun sendDirectInvitation(
                  tripId: String,
                  inviteeUserId: String,
              ): OutgoingTripInvitation =
                  fake.sendDirectInvitation(tripId, inviteeUserId).also {
                    fake.failure = InvitationException.Unavailable()
                  }
            }

        val vm = model(service)
        runCurrent()

        vm.send("bob")
        runCurrent()

        assertEquals(fake.sentInvitations.single().key, vm.row("bob").pendingKey)
        assertNull(vm.row("carol").pendingKey)
        assertEquals(InvitationLoadState.FAILED, vm.uiState.value.loadState)
        assertNull(vm.uiState.value.actionError)

        vm.send("bob")

        fake.failure = null
        vm.refresh()
        runCurrent()

        assertEquals(1, fake.directSentFor.size)
        assertTrue(vm.uiState.value.canAct)
      }

  @Test
  fun backendConflictRefreshesMembershipAndReportsTheFailure() =
      runTest(dispatcher) {
        befriend("bob")

        val service =
            object : TripInvitationService by fake {
              override suspend fun sendDirectInvitation(
                  tripId: String,
                  inviteeUserId: String,
              ): OutgoingTripInvitation {
                trip = trip.copy(memberIds = listOf("alice", "bob"))
                throw InvitationException.Conflict()
              }
            }

        val vm = model(service)
        runCurrent()

        vm.send("bob")
        runCurrent()

        assertTrue(vm.row("bob").isMember)
        assertEquals(R.string.direct_invite_conflict, vm.uiState.value.actionError)
      }

  @Test
  fun obsoleteInvitationIsRemovedAfterFailedRevocation() =
      runTest(dispatcher) {
        befriend("bob")

        val key = DirectInvitationKey("invitation", "generation")

        fake.sentInvitations += OutgoingTripInvitation(key, "trip", "bob", Instant.MAX)

        val vm = model()
        runCurrent()

        fake.sentInvitations.clear()

        vm.revoke("bob", key)
        runCurrent()

        assertNull(vm.row("bob").pendingKey)
        assertEquals(R.string.direct_invite_invalid, vm.uiState.value.actionError)
      }

  @Test
  fun accountChangeClearsRowsAndCancelsInFlightWork() =
      runTest(dispatcher) {
        befriend("bob")

        val vm = model()
        runCurrent()

        val gate = CompletableDeferred<Unit>()
        fake.gate = gate

        vm.send("bob")
        runCurrent()

        auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null))
        assertFalse(vm.isSessionActive())

        runCurrent()

        gate.complete(Unit)
        assertFalse(vm.isSessionActive())

        vm.refresh()
        runCurrent()

        assertEquals(
            InviteFriendsUiState(loadState = InvitationLoadState.SESSION_ENDED),
            vm.uiState.value,
        )

        assertTrue(fake.sentInvitations.isEmpty())
      }

  @Test
  fun automaticRefreshPreservesActionErrorUntilManualRefresh() =
      runTest(dispatcher) {
        befriend("bob")

        val key = DirectInvitationKey("invitation", "generation")

        fake.sentInvitations += OutgoingTripInvitation(key, "trip", "bob", Instant.MAX)

        val vm = model()
        runCurrent()

        fake.sentInvitations.clear()

        vm.revoke("bob", key)
        runCurrent()

        assertEquals(
            R.string.direct_invite_invalid,
            vm.uiState.value.actionError,
        )

        vm.refreshOnResume()
        runCurrent()

        assertEquals(
            R.string.direct_invite_invalid,
            vm.uiState.value.actionError,
        )

        vm.refresh()
        runCurrent()

        assertNull(vm.uiState.value.actionError)
      }

  @Test
  fun cancelledRepositoryCallAllowsRetryWhenSessionIsStillActive() =
      runTest(dispatcher) {
        fake.failure = CancellationException("Cancelled task")

        val vm = model()
        runCurrent()

        assertEquals(
            InvitationLoadState.FAILED,
            vm.uiState.value.loadState,
        )
        assertFalse(vm.uiState.value.canAct)

        fake.failure = null

        vm.refresh()
        runCurrent()

        assertEquals(
            InvitationLoadState.READY,
            vm.uiState.value.loadState,
        )
        assertTrue(vm.uiState.value.canAct)
      }

  @Test
  fun confirmedRevokeSurvivesFailedRefresh() =
      runTest(dispatcher) {
        befriend("bob")

        val key = DirectInvitationKey("invitation", "generation")

        fake.sentInvitations += OutgoingTripInvitation(key, "trip", "bob", Instant.MAX)

        val service =
            object : TripInvitationService by fake {
              override suspend fun revokeDirectInvitation(key: DirectInvitationKey) {
                fake.revokeDirectInvitation(key)
                fake.failure = InvitationException.Unavailable()
              }
            }

        val vm = model(service)
        runCurrent()

        vm.revoke("bob", key)
        runCurrent()

        assertNull(vm.row("bob").pendingKey)
        assertNull(vm.uiState.value.actionError)
        assertFalse(vm.uiState.value.canAct)

        assertEquals(
            InvitationLoadState.FAILED,
            vm.uiState.value.loadState,
        )

        vm.send("bob")
        runCurrent()

        assertTrue(fake.directSentFor.isEmpty())

        fake.failure = null

        vm.refresh()
        runCurrent()

        assertTrue(vm.uiState.value.canAct)
        assertNull(vm.row("bob").pendingKey)
        assertEquals(listOf(key), fake.directRevoked)
      }

  @Test
  fun friendshipResolvesOnlyItsOwnParticipants() {
    val friendship = Friendship("request", "alice", "bob", Instant.EPOCH)
    assertEquals("bob", friendship.otherUserId("alice"))
    assertEquals("alice", friendship.otherUserId("bob"))
    assertNull(friendship.otherUserId("charlie"))
  }

  @Test
  fun failedAuthObservationEndsTheSession() =
      runTest(dispatcher) {
        val brokenAuth =
            object : AuthRepository by auth {
              override fun observeCurrentUser() = flow<AuthenticatedUser?> { error("Unavailable") }
            }
        var ended = false
        val session = DirectInvitationSession(brokenAuth, "alice", this) { ended = true }
        session.observe()
        runCurrent()
        assertTrue(ended)
        assertFalse(session.isCurrent())
      }
}
