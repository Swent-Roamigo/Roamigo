// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip

import com.google.firebase.Timestamp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripOrganizerTest {
  private val now = Timestamp(0L, 0)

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
          ownerId = "alice",
          memberIds = listOf("alice", "bob"),
          status = TripStatus.PLANNED,
          createdAt = now,
      )

  @Test
  fun onlyTheOwnerWhoIsStillAMemberIsOrganizer() {
    assertTrue(trip.isOrganizer("alice"))
    assertFalse(trip.isOrganizer("bob"))
    assertFalse(trip.isOrganizer("stranger"))
    assertFalse(trip.copy(memberIds = listOf("bob")).isOrganizer("alice"))
    assertFalse(trip.copy(memberIds = emptyList()).isOrganizer("alice"))
  }

  @Test
  fun missingOrBlankIdentityNeverGrantsPermission() {
    assertFalse(trip.isOrganizer(null))
    assertFalse(trip.isOrganizer(""))
    assertFalse(trip.isOrganizer(" "))

    val malformed = trip.copy(ownerId = "", memberIds = listOf(""))
    assertFalse(malformed.isOrganizer(""))
  }

  @Test
  fun ownershipChangesAreReflectedByTheRule() {
    val transferred = trip.copy(ownerId = "bob")

    assertFalse(transferred.isOrganizer("alice"))
    assertTrue(transferred.isOrganizer("bob"))
  }
}
