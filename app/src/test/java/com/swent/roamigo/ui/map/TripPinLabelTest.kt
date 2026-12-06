// AI assistance was used for implementation support.
package com.swent.roamigo.ui.map

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripPinLabelTest {
  @get:Rule val composeRule = createComposeRule()

  private val today = LocalDate.of(2026, 12, 6)

  private fun marker(start: LocalDate?, end: LocalDate?, title: String = "Lisbon → Porto") =
      TripMarkerUiState(
          id = "m",
          tripId = "t",
          title = title,
          locationName = "Porto",
          latitude = 0.0,
          longitude = 0.0,
          startDate = start,
          endDate = end,
      )

  private fun label(marker: TripMarkerUiState) {
    composeRule.setContent { RoamigoTheme { Text(pinLabel(marker, today)) } }
  }

  @Test
  fun namesTheTripAndHowFarAwayItIs() {
    label(marker(today.plusDays(3), today.plusDays(10)))

    composeRule.onNodeWithText("Lisbon → Porto · in 3 days").assertIsDisplayed()
  }

  @Test
  fun saysInOneDayInTheSingular() {
    label(marker(today.plusDays(1), today.plusDays(4)))

    composeRule.onNodeWithText("Lisbon → Porto · in 1 day").assertIsDisplayed()
  }

  @Test
  fun aTripThatEndedYesterdayIsPast() {
    label(marker(today.minusDays(5), today.minusDays(1)))

    composeRule.onNodeWithText("Lisbon → Porto · past").assertIsDisplayed()
  }

  @Test
  fun aTripEndingTodayIsStillInProgress() {
    label(marker(today.minusDays(2), today))

    composeRule.onNodeWithText("Lisbon → Porto · in progress").assertIsDisplayed()
  }

  @Test
  fun aTripStartingTodayIsInProgress() {
    label(marker(today, today.plusDays(3)))

    composeRule.onNodeWithText("Lisbon → Porto · in progress").assertIsDisplayed()
  }

  @Test
  fun aTripMoreThanTwoWeeksAwayIsPlanning() {
    label(marker(today.plusDays(SOON_DAYS + 1), today.plusDays(30)))

    composeRule.onNodeWithText("Lisbon → Porto · planning").assertIsDisplayed()
  }

  @Test
  fun aTripTwoWeeksAwayStillCountsDown() {
    label(marker(today.plusDays(SOON_DAYS), today.plusDays(30)))

    composeRule.onNodeWithText("Lisbon → Porto · in 14 days").assertIsDisplayed()
  }

  @Test
  fun fallsBackToThePlaceWhenTheMarkerHasNoDates() {
    label(marker(start = null, end = null))

    composeRule.onNodeWithText("Porto").assertIsDisplayed()
  }

  @Test
  fun fallsBackToThePlaceWhenOnlyOneDateIsKnown() {
    label(marker(start = today, end = null))

    composeRule.onNodeWithText("Porto").assertIsDisplayed()
  }
}
