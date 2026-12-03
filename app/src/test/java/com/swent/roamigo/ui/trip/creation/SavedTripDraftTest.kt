// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.creation

import androidx.lifecycle.SavedStateHandle
import com.swent.roamigo.model.destination.Destination
import com.swent.roamigo.model.destination.sampleDestination
import com.swent.roamigo.model.trip.MAX_GROUP_TRAVELER_COUNT
import com.swent.roamigo.model.trip.MIN_GROUP_TRAVELER_COUNT
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SavedTripDraftTest {
  private val today = LocalDate.of(2026, 12, 3)

  @Test
  fun restoredCalendarOpensOnTheStartMonth() {
    val restored = restore(startDate = LocalDate.of(2027, 2, 10))

    assertEquals(YearMonth.of(2027, 2), restored.visibleMonth)
  }

  @Test
  fun pastDatesAreReplacedByARangeStartingToday() {
    val handle = savedDraft(startDate = LocalDate.of(2026, 10, 10))
    handle[CreateTripSavedStateKeys.SELECTING_END_DATE] = true

    val restored = (handle.restoreTripDraft(today) as SavedTripDraft.Restored).state

    assertEquals(today, restored.startDate)
    assertEquals(today.plusDays(DEFAULT_TRIP_DURATION_DAYS - 1), restored.endDate)
    assertFalse(restored.isSelectingEndDate)
    assertEquals(YearMonth.from(today), restored.visibleMonth)
    assertEquals(listOf(sampleDestination("Lisbon")), restored.selectedDestinations)
  }

  @Test
  fun startDateTodayIsKept() {
    val restored = restore(startDate = today)

    assertEquals(today, restored.startDate)
    assertEquals(today.plusDays(2), restored.endDate)
  }

  @Test
  fun nothingSavedRestoresNothing() {
    assertEquals(SavedTripDraft.None, SavedStateHandle().restoreTripDraft(today))
  }

  @Test
  fun endDateBeforeStartDateIsUnreadable() {
    assertUnreadable(CreateTripSavedStateKeys.END_DATE, "2027-01-01")
  }

  @Test
  fun travelerCountOutsideTheModeBoundsIsUnreadable() {
    assertUnreadable(CreateTripSavedStateKeys.TRAVELER_COUNT, MIN_GROUP_TRAVELER_COUNT - 1)
    assertUnreadable(CreateTripSavedStateKeys.TRAVELER_COUNT, MAX_GROUP_TRAVELER_COUNT + 1)
  }

  @Test
  fun destinationWithoutANameOrValidCoordinatesIsUnreadable() {
    assertUnreadable(CreateTripSavedStateKeys.DESTINATION_NAMES, arrayListOf(" "))
    assertUnreadable(CreateTripSavedStateKeys.DESTINATION_LATITUDES, doubleArrayOf(Double.NaN))
    assertUnreadable(
        CreateTripSavedStateKeys.DESTINATION_LONGITUDES,
        doubleArrayOf(Double.POSITIVE_INFINITY),
    )
  }

  @Test
  fun repeatedDestinationIsUnreadable() {
    val handle = savedDraft(listOf(sampleDestination("Lisbon"), sampleDestination("Porto")))
    handle[CreateTripSavedStateKeys.DESTINATION_IDS] =
        arrayListOf(sampleDestination("Lisbon").stableId, sampleDestination("Lisbon").stableId)

    assertEquals(SavedTripDraft.Unreadable, handle.restoreTripDraft(today))
  }

  @Test
  fun fieldOfTheWrongTypeIsUnreadable() {
    assertUnreadable(CreateTripSavedStateKeys.DESTINATION_NAMES, arrayListOf(1))
    assertUnreadable(CreateTripSavedStateKeys.TRAVELER_COUNT, "3")
  }

  private fun assertUnreadable(key: String, value: Any) {
    val handle = savedDraft()
    handle[key] = value

    assertEquals(SavedTripDraft.Unreadable, handle.restoreTripDraft(today))
  }

  private fun savedDraft(
      destinations: List<Destination> = listOf(sampleDestination("Lisbon")),
      startDate: LocalDate = LocalDate.of(2027, 2, 10),
  ): SavedStateHandle =
      SavedStateHandle().apply {
        saveTripDraft(
            CreateTripUiState(
                selectedDestinations = destinations,
                startDate = startDate,
                endDate = startDate.plusDays(2),
            )
        )
      }

  private fun restore(startDate: LocalDate): CreateTripUiState {
    val saved = savedDraft(startDate = startDate).restoreTripDraft(today)
    return (saved as SavedTripDraft.Restored).state
  }
}
