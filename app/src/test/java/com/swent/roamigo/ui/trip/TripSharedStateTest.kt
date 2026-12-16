// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.trip

import com.swent.roamigo.ui.map.MemberDisplayInfo
import com.swent.roamigo.ui.map.TripMapUiState
import com.swent.roamigo.ui.trip.itinerary.TripLoadError
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripSharedStateTest {
  private val zurich = ZoneId.of("Europe/Zurich")
  private val today = LocalDate.of(2026, 12, 15)

  @Test
  fun aTripStaysReadOnlyUntilItHasLoaded() {
    assertTrue(isTripReadOnly(null, fromHistory = false, today, zurich))
  }

  @Test
  fun anOngoingTripIsWritableUnlessOpenedFromHistory() {
    assertFalse(isTripReadOnly(sharedStateTrip(), fromHistory = false, today, zurich))
    assertTrue(isTripReadOnly(sharedStateTrip(), fromHistory = true, today, zurich))
  }

  @Test
  fun aTripEndsAtTheEndOfItsLastDayInTheUsersTimeZone() {
    // 23:30 UTC on the 14th is already the 15th in Zurich, so the trip's last day is today there.
    val end = Instant.parse("2026-12-14T23:30:00Z")

    assertFalse(isTripReadOnly(sharedStateTrip(end), fromHistory = false, today, zurich))
    assertTrue(isTripReadOnly(sharedStateTrip(end), fromHistory = false, today, ZoneOffset.UTC))
  }

  @Test
  fun votesStayOpenWhileTheTripLoadsAndCloseForAnEndedTripOrANonMember() {
    val ended = sharedStateTrip(end = Instant.parse("2026-12-01T12:00:00Z"))

    assertFalse(areTripVotesReadOnly(null, "me", fromHistory = false, today, zurich))
    assertFalse(areTripVotesReadOnly(sharedStateTrip(), "me", fromHistory = false, today, zurich))
    assertTrue(areTripVotesReadOnly(null, "me", fromHistory = true, today, zurich))
    assertTrue(areTripVotesReadOnly(ended, "me", fromHistory = false, today, zurich))
    assertTrue(
        areTripVotesReadOnly(sharedStateTrip(), "stranger", fromHistory = false, today, zurich)
    )
  }

  @Test
  fun theHeaderShowsLocalDatesAndCountsEachMemberOnce() {
    val friend = MemberDisplayInfo(displayName = "Friend", initial = "F", avatarUrl = null)

    val header =
        sharedStateTrip(memberIds = listOf("me", "friend", "friend"))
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
