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
import org.junit.Test

class SavedTripDraftTest {
  private val currentMonth = YearMonth.of(2026, 12)

  @Test
  fun restoredCalendarOpensOnTheStartMonth() {
    val restored = restore(startDate = LocalDate.of(2027, 2, 10))

    assertEquals(YearMonth.of(2027, 2), restored.visibleMonth)
  }

  @Test
  fun restoredCalendarNeverOpensBeforeTheCurrentMonth() {
    val restored = restore(startDate = LocalDate.of(2026, 10, 10))

    assertEquals(currentMonth, restored.visibleMonth)
    assertEquals(LocalDate.of(2026, 10, 10), restored.startDate)
  }

  @Test
  fun nothingSavedRestoresNothing() {
    assertEquals(SavedTripDraft.None, SavedStateHandle().restoreTripDraft(currentMonth))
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

    assertEquals(SavedTripDraft.Unreadable, handle.restoreTripDraft(currentMonth))
  }

  @Test
  fun fieldOfTheWrongTypeIsUnreadable() {
    assertUnreadable(CreateTripSavedStateKeys.DESTINATION_NAMES, arrayListOf(1))
    assertUnreadable(CreateTripSavedStateKeys.TRAVELER_COUNT, "3")
  }

  private fun assertUnreadable(key: String, value: Any) {
    val handle = savedDraft()
    handle[key] = value

    assertEquals(SavedTripDraft.Unreadable, handle.restoreTripDraft(currentMonth))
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
    val saved = savedDraft(startDate = startDate).restoreTripDraft(currentMonth)
    return (saved as SavedTripDraft.Restored).state
  }
}
