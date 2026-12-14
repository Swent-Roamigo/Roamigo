// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.OutgoingTripInvitation
import com.swent.roamigo.model.users.User
import java.time.Instant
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
  fun emptyListIsNotAProfileFailure() {
    assertEquals(ProfileAvailability.COMPLETE, profileAvailability(emptyList()))
  }
}
