// AI assistance was used for implementation support.
package com.swent.roamigo.ui.friends

import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripStatus
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedTripsTest {
  private val zone: ZoneId = ZoneOffset.UTC
  private val today = LocalDate.of(2026, 12, 13)

  private fun trip(name: String, start: LocalDate, end: LocalDate, vararg members: String): Trip {
    fun LocalDate.stamp() = Timestamp(atStartOfDay(zone).toInstant().epochSecond, 0)
    return Trip(
        uid = name,
        name = name,
        description = null,
        destinations = emptyList(),
        startDate = start.stamp(),
        endDate = end.stamp(),
        flexibleDates = false,
        travelMode = TravelMode.GROUP,
        travelerCount = members.size,
        ownerId = "me",
        memberIds = listOf("me") + members,
        status = TripStatus.ACTIVE,
        createdAt = Timestamp(0, 0),
    )
  }

  private fun sharedTripNamesOf(
      trips: List<Trip>,
      friends: Set<String>,
      today: LocalDate,
      zone: ZoneId,
  ) = sharedTrips(trips, friends, today, zone).mapValues { it.value.name }

  private fun names(vararg trips: Trip, friends: Set<String> = setOf("bob")) =
      sharedTripNamesOf(trips.toList(), friends, today, zone)

  @Test
  fun aFriendWithNoSharedTripHasNoEntry() {
    val solo = trip("Solo", today.minusDays(1), today.plusDays(1))
    assertEquals(emptyMap<String, String>(), names(solo))
  }

  @Test
  fun theTripUnderWayWinsOverPastAndUpcomingOnes() {
    val past = trip("Past", today.minusDays(30), today.minusDays(20), "bob")
    val now = trip("Now", today.minusDays(1), today.plusDays(1), "bob")
    val next = trip("Next", today.plusDays(10), today.plusDays(12), "bob")
    assertEquals(mapOf("bob" to "Now"), names(past, now, next))
  }

  @Test
  fun aTripEndingOrStartingTodayIsUnderWay() {
    val ends = trip("Ends", today.minusDays(3), today, "bob")
    assertEquals(mapOf("bob" to "Ends"), names(ends))
    val starts = trip("Starts", today, today.plusDays(3), "bob")
    assertEquals(mapOf("bob" to "Starts"), names(starts))
  }

  @Test
  fun withoutACurrentTripTheLatestPastOneIsShown() {
    val old = trip("Old", today.minusDays(90), today.minusDays(80), "bob")
    val recent = trip("Recent", today.minusDays(20), today.minusDays(10), "bob")
    val next = trip("Next", today.plusDays(10), today.plusDays(12), "bob")
    assertEquals(mapOf("bob" to "Recent"), names(old, recent, next))
  }

  @Test
  fun withOnlyUpcomingTripsTheNextOneIsShown() {
    val later = trip("Later", today.plusDays(40), today.plusDays(45), "bob")
    val soon = trip("Soon", today.plusDays(5), today.plusDays(8), "bob")
    assertEquals(mapOf("bob" to "Soon"), names(later, soon))
  }

  @Test
  fun eachFriendGetsOnlyTheTripsTheyBelongTo() {
    val withBob = trip("With Bob", today.minusDays(1), today.plusDays(1), "bob")
    val withCarol = trip("With Carol", today.minusDays(1), today.plusDays(1), "carol")
    assertEquals(
        mapOf("bob" to "With Bob", "carol" to "With Carol"),
        names(withBob, withCarol, friends = setOf("bob", "carol", "dana")),
    )
  }

  @Test
  fun theTripDayFollowsTheZoneSoATripStartingTomorrowAtNightIsNotUnderWay() {
    val tokyo = ZoneId.of("Asia/Tokyo")
    // 16:00 UTC on 13 Dec is already 14 Dec in Tokyo, so this trip has not started there.
    val start = Timestamp(today.atTime(16, 0).toEpochSecond(ZoneOffset.UTC), 0)
    val end = Timestamp(today.plusDays(2).atTime(16, 0).toEpochSecond(ZoneOffset.UTC), 0)
    val tomorrowInTokyo =
        trip("Tomorrow", today, today.plusDays(2), "bob").copy(startDate = start, endDate = end)
    // Under way in either zone, so it only loses if the conversion wrongly counts the first trip.
    val past = trip("Past", today.minusDays(5), today.minusDays(1), "bob")

    // In UTC the first trip is under way today and wins; in Tokyo it is still upcoming, so the
    // latest past trip is shown instead.
    assertEquals(
        mapOf("bob" to "Tomorrow"),
        sharedTripNamesOf(listOf(tomorrowInTokyo, past), setOf("bob"), today, ZoneOffset.UTC),
    )
    assertEquals(
        mapOf("bob" to "Past"),
        sharedTripNamesOf(listOf(tomorrowInTokyo, past), setOf("bob"), today, tokyo),
    )
  }

  @Test
  fun ofTwoTripsUnderWayTheOneThatStartedLastWins() {
    val earlier = trip("Earlier", today.minusDays(6), today.plusDays(3), "bob")
    val later = trip("Later", today.minusDays(1), today.plusDays(1), "bob")
    assertEquals(mapOf("bob" to "Later"), names(earlier, later))
    assertEquals(mapOf("bob" to "Later"), names(later, earlier))
  }

  @Test
  fun ofTwoPastTripsTheOneThatEndedLastWinsEvenIfItStartedEarlier() {
    val longTrip = trip("Long", today.minusDays(60), today.minusDays(5), "bob")
    val shortTrip = trip("Short", today.minusDays(20), today.minusDays(15), "bob")
    assertEquals(mapOf("bob" to "Long"), names(longTrip, shortTrip))
    assertEquals(mapOf("bob" to "Long"), names(shortTrip, longTrip))
  }

  @Test
  fun eachTripSaysWhetherItIsUnderWayPastOrComing() {
    val now = trip("Now", today.minusDays(1), today.plusDays(1), "bob")
    val past = trip("Past", today.minusDays(20), today.minusDays(10), "carol")
    val next = trip("Next", today.plusDays(5), today.plusDays(8), "dana")
    val result = sharedTrips(listOf(now, past, next), setOf("bob", "carol", "dana"), today, zone)
    assertEquals(
        mapOf(
            "bob" to SharedTrip("Now", SharedTripTiming.NOW),
            "carol" to SharedTrip("Past", SharedTripTiming.LAST),
            "dana" to SharedTrip("Next", SharedTripTiming.NEXT),
        ),
        result,
    )
  }
}
