// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.creation

import androidx.lifecycle.SavedStateHandle
import com.swent.roamigo.model.destination.sampleDestination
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

  private fun restore(startDate: LocalDate): CreateTripUiState {
    val handle = SavedStateHandle()
    handle.saveTripDraft(
        CreateTripUiState(
            selectedDestinations = listOf(sampleDestination("Lisbon")),
            startDate = startDate,
            endDate = startDate.plusDays(2),
        )
    )
    val saved = handle.restoreTripDraft(currentMonth)
    return (saved as SavedTripDraft.Restored).state
  }
}
