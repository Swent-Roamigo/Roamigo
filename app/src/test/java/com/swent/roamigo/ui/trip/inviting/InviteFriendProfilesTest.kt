// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.OutgoingTripInvitation
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InviteFriendProfilesTest {
  @Test
  fun mapsOnlyRequestedIdsAndPreservesMembershipAndPendingGeneration() {
    val key = DirectInvitationKey("invitation", "generation")
    val rows =
        inviteRows(
            setOf("missing", "blank", "member", "pending", "eligible"),
            setOf("member"),
            listOf("member", "pending").associateWith {
              OutgoingTripInvitation(key, "trip", it, Instant.MAX)
            },
            listOf(
                    User("blank", " ", ""),
                    User("eligible", "Alice", null),
                    User("member", "Bob", null),
                    User("stranger", "Stranger", null),
                )
                .associateBy { it.uid },
        )
    assertEquals(
        listOf("eligible", "member", "blank", "missing", "pending"),
        rows.map { it.userId },
    )
    val byId = rows.associateBy { it.userId }
    assertTrue(byId.getValue("eligible").canSend)
    assertFalse(byId.getValue("member").canSend)
    assertNull(byId.getValue("member").pendingKey)
    assertEquals(key, byId.getValue("pending").pendingKey)
    assertFalse(byId.getValue("pending").canSend)
    assertFalse(byId.getValue("missing").canSend)
    assertNull(byId.getValue("blank").photoUrl)
    assertEquals(ProfileAvailability.PARTIAL, profileAvailability(rows))
  }

  @Test
  fun unidentifiedMembersAndPendingInviteesDoNotAffectAvailability() {
    val rows =
        listOf(
            InviteFriendRow(
                userId = "eligible",
                name = "Alice",
                photoUrl = null,
                isMember = false,
                pendingKey = null,
            ),
            InviteFriendRow(
                userId = "member",
                name = null,
                photoUrl = null,
                isMember = true,
                pendingKey = null,
            ),
            InviteFriendRow(
                userId = "pending",
                name = null,
                photoUrl = null,
                isMember = false,
                pendingKey = DirectInvitationKey("invitation", "generation"),
            ),
        )
    assertEquals(ProfileAvailability.COMPLETE, profileAvailability(rows))
    assertEquals(ProfileAvailability.COMPLETE, profileAvailability(rows.drop(1)))
    assertEquals(
        ProfileAvailability.UNAVAILABLE,
        profileAvailability(
            rows.drop(1) +
                InviteFriendRow(
                    userId = "unknown",
                    name = null,
                    photoUrl = null,
                    isMember = false,
                    pendingKey = null,
                )
        ),
    )
  }

  @Test
  fun emptyIdsSkipRepositoryLookup() = runTest {
    val repository =
        object : UserRepository by FakeUserRepository(User("alice", "Alice", null)) {
          override suspend fun getUsers(userIds: Set<String>): List<User> =
              throw AssertionError("Empty ids must not trigger a lookup")
        }
    assertTrue(loadInviteProfiles(repository, emptySet()).isEmpty())
  }

  @Test
  fun failedProfileLookupReturnsEmptyMap() = runTest {
    for (failure in
        listOf(IllegalStateException("offline"), CancellationException("cancelled task"))) {
      val repository = FakeUserRepository(User("alice", "Alice", null), failure = failure)
      assertTrue(loadInviteProfiles(repository, setOf("alice")).isEmpty())
    }
  }

  @Test
  fun successfulLookupReturnsAvailableProfilesById() = runTest {
    val alice = User("alice", "Alice", null)
    val repository = FakeUserRepository(alice)
    assertEquals(mapOf("alice" to alice), loadInviteProfiles(repository, setOf("alice", "missing")))
  }

  @Test
  fun sendEligibilityRequiresReadyIdleStateCapacityAndIdentifiableRecipient() {
    val row = InviteFriendRow("bob", "Bob", null, false, null)
    val state = InviteFriendsUiState(InvitationLoadState.READY, listOf(row))
    assertTrue(state.canSendTo(row))
    assertFalse(state.copy(isFull = true).canSendTo(row))
    assertFalse(state.copy(processingUserId = "other").canSendTo(row))
    for (loadState in InvitationLoadState.entries.filter { it != InvitationLoadState.READY }) {
      assertFalse(state.copy(loadState = loadState).canSendTo(row))
    }
    assertFalse(state.canSendTo(row.copy(name = null)))
    assertFalse(state.canSendTo(row.copy(name = " ")))
    assertFalse(state.canSendTo(row.copy(isMember = true)))
    assertFalse(state.canSendTo(row.copy(pendingKey = DirectInvitationKey("invite", "generation"))))
  }

  @Test
  fun emptyListIsNotAProfileFailure() {
    assertEquals(ProfileAvailability.COMPLETE, profileAvailability(emptyList()))
  }
}
