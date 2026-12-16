// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.trip

import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.ui.map.MemberDisplayInfo
import com.swent.roamigo.ui.map.TripMapUiState
import com.swent.roamigo.ui.trip.itinerary.TripLoadError
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripSharedStateTest {
  private val zurich = ZoneId.of("Europe/Zurich")
  private val today = LocalDate.of(2026, 12, 15)

  private fun trip(
      end: Instant = Instant.parse("2026-12-20T12:00:00Z"),
      memberIds: List<String> = listOf("me", "friend"),
  ) =
      Trip(
          uid = "trip",
          name = "Lisbon",
          description = null,
          destinations = emptyList(),
          startDate = Timestamp(Date.from(Instant.parse("2026-12-10T23:30:00Z"))),
          endDate = Timestamp(Date.from(end)),
          flexibleDates = false,
          travelMode = TravelMode.GROUP,
          travelerCount = memberIds.size,
          ownerId = "me",
          memberIds = memberIds,
          status = TripStatus.ACTIVE,
          createdAt = Timestamp(Instant.EPOCH.epochSecond, 0),
      )

  @Test
  fun aTripStaysReadOnlyUntilItHasLoaded() {
    assertTrue(isTripReadOnly(null, fromHistory = false, today, zurich))
  }

  @Test
  fun anOngoingTripIsWritableUnlessOpenedFromHistory() {
    assertFalse(isTripReadOnly(trip(), fromHistory = false, today, zurich))
    assertTrue(isTripReadOnly(trip(), fromHistory = true, today, zurich))
  }

  @Test
  fun aTripEndsAtTheEndOfItsLastDayInTheUsersTimeZone() {
    // 23:30 UTC on the 14th is already the 15th in Zurich, so the trip's last day is today there.
    val end = Instant.parse("2026-12-14T23:30:00Z")

    assertFalse(isTripReadOnly(trip(end), fromHistory = false, today, zurich))
    assertTrue(isTripReadOnly(trip(end), fromHistory = false, today, ZoneOffset.UTC))
  }

  @Test
  fun votesStayOpenWhileTheTripLoadsAndCloseForAnEndedTripOrANonMember() {
    val ended = trip(end = Instant.parse("2026-12-01T12:00:00Z"))

    assertFalse(areTripVotesReadOnly(null, "me", fromHistory = false, today, zurich))
    assertFalse(areTripVotesReadOnly(trip(), "me", fromHistory = false, today, zurich))
    assertTrue(areTripVotesReadOnly(null, "me", fromHistory = true, today, zurich))
    assertTrue(areTripVotesReadOnly(ended, "me", fromHistory = false, today, zurich))
    assertTrue(areTripVotesReadOnly(trip(), "stranger", fromHistory = false, today, zurich))
  }

  @Test
  fun theHeaderShowsLocalDatesAndCountsEachMemberOnce() {
    val friend = MemberDisplayInfo(displayName = "Friend", initial = "F", avatarUrl = null)

    val header =
        trip(memberIds = listOf("me", "friend", "friend"))
            .toHeader(mapOf("friend" to friend), zurich)

    assertEquals(LocalDate.of(2026, 12, 11), header.startDate)
    assertEquals(LocalDate.of(2026, 12, 20), header.endDate)
    assertEquals(2, header.memberCount)
    // A member whose profile has not loaded is counted but not shown.
    assertEquals(listOf(friend), header.members)
  }

  @Test
  fun anOfflineTripLoadIsReportedAsOfflineEvenWhenItIsAlsoNotFound() {
    val offline = TripMapUiState.Error("", notFound = true, unavailableOffline = true)

    assertEquals(TripLoadError.UNAVAILABLE_OFFLINE, offline.toTripLoadError())
    assertEquals(
        TripLoadError.NOT_FOUND,
        TripMapUiState.Error("", notFound = true).toTripLoadError(),
    )
    assertEquals(TripLoadError.FAILED, TripMapUiState.Error("").toTripLoadError())
  }
}
