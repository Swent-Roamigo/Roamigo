// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip

import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Test

class TripSortingTest {

  @Test
  fun sortedByStartDateOrdersTripsChronologically() {
    val trips = listOf(trip("late", 300), trip("early", 100), trip("middle", 200))

    assertEquals(listOf("early", "middle", "late"), trips.sortedByStartDate().map { it.uid })
  }

  @Test
  fun sortedByStartDateKeepsTheOrderOfTripsStartingTogether() {
    val trips = listOf(trip("later", 200), trip("first", 100), trip("second", 100))

    assertEquals(listOf("first", "second", "later"), trips.sortedByStartDate().map { it.uid })
  }

  private fun trip(id: String, startSeconds: Long): Trip =
      Trip(
          uid = id,
          name = id,
          description = null,
          destinations = emptyList(),
          startDate = Timestamp(startSeconds, 0),
          endDate = Timestamp(startSeconds, 0),
          flexibleDates = false,
          travelMode = TravelMode.SOLO,
          travelerCount = 1,
          ownerId = "user",
          memberIds = listOf("user"),
          status = TripStatus.PLANNED,
          createdAt = Timestamp(0, 0),
      )
}
