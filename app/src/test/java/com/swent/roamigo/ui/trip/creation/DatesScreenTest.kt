// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
package com.swent.roamigo.ui.trip.creation

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.R
import com.swent.roamigo.model.destination.sampleDestination
import com.swent.roamigo.model.trip.TripCreationException
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.creation.components.CreateTripScaffoldTestTags
import com.swent.roamigo.ui.trip.creation.components.DateSummary
import com.swent.roamigo.ui.trip.creation.components.DateSummaryTestTags
import com.swent.roamigo.ui.trip.creation.components.TripCalendarTestTags
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatesScreenTest {
  @get:Rule val composeRule = createComposeRule()

  private val futureMonth = YearMonth.now().plusMonths(1)

  @Test
  fun validDraftShowsOnlyDateControlsAndEnablesCreation() {
    showScreen()

    composeRule.onNodeWithTag(DatesScreenTestTags.SCREEN).assertExists()
    composeRule.onNodeWithTag(TripCalendarTestTags.PREVIOUS_MONTH).assertExists()
    composeRule.onNodeWithTag(TripCalendarTestTags.NEXT_MONTH).assertExists()
    // The flexible-dates switch and the solo/group choice had no effect and were removed.
    composeRule.onAllNodes(hasRole(Role.Switch)).assertCountEquals(0)
    composeRule.onAllNodes(hasRole(Role.RadioButton)).assertCountEquals(0)
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsEnabled()
  }

  @Test
  fun shortScreenCanScrollToTheDateSummaryWhileKeepingCreateActionVisible() {
    showScreen(modifier = Modifier.size(width = 390.dp, height = 480.dp))

    composeRule
        .onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION)
        .assertIsDisplayed()
        .assertIsEnabled()
    composeRule
        .onNodeWithTag(DatesScreenTestTags.SCREEN)
        .performScrollToNode(hasTestTag(DateSummaryTestTags.DURATION_SUMMARY))
    composeRule.onNodeWithTag(DateSummaryTestTags.DURATION_SUMMARY).assertIsDisplayed()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsDisplayed()
  }

  @Test
  fun monthNavigationForwardsActionsAndRendersUpdatedMonthsAcrossYearBoundary() {
    val currentMonth = YearMonth.now()
    val december = YearMonth.of(currentMonth.year + 1, 12)
    val january = december.plusMonths(1)
    var state by mutableStateOf(validDraft().copy(visibleMonth = currentMonth))
    var previousRequests = 0
    var nextRequests = 0
    showScreen(
        state = { state },
        onPreviousMonth = { previousRequests++ },
        onNextMonth = { nextRequests++ },
    )

    composeRule.onNodeWithTag(TripCalendarTestTags.dayFor(currentMonth.atDay(1))).assertExists()
    composeRule.onNodeWithTag(TripCalendarTestTags.PREVIOUS_MONTH).assertIsNotEnabled()
    composeRule.onNodeWithTag(TripCalendarTestTags.NEXT_MONTH).performClick()
    composeRule.runOnIdle {
      assertEquals(1, nextRequests)
      state = state.copy(visibleMonth = december)
    }
    composeRule.onNodeWithTag(TripCalendarTestTags.dayFor(december.atDay(1))).assertExists()
    composeRule.onNodeWithTag(TripCalendarTestTags.NEXT_MONTH).performClick()
    composeRule.runOnIdle {
      assertEquals(2, nextRequests)
      state = state.copy(visibleMonth = january)
    }
    composeRule.onNodeWithTag(TripCalendarTestTags.dayFor(january.atDay(1))).assertExists()
    composeRule.onNodeWithTag(TripCalendarTestTags.PREVIOUS_MONTH).performClick()
    composeRule.runOnIdle {
      assertEquals(1, previousRequests)
      state = state.copy(visibleMonth = december)
    }
    composeRule.onNodeWithTag(TripCalendarTestTags.dayFor(december.atDay(1))).assertExists()
    composeRule.onNodeWithTag(TripCalendarTestTags.dayFor(january.atDay(1))).assertDoesNotExist()
  }

  @Test
  fun selectedDatesAcrossMonthsShowDateRangeAndInclusiveDuration() {
    val start = futureMonth.atEndOfMonth()
    val end = futureMonth.plusMonths(1).atDay(2)
    val state = validDraft().copy(startDate = start, endDate = end)
    showScreen(state = { state })

    val context = ApplicationProvider.getApplicationContext<Context>()
    val dateFormatter =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.ENGLISH)
    val expectedDateRange =
        context.getString(
            R.string.c2_date_range,
            start.format(dateFormatter),
            end.format(dateFormatter),
        )
    val expectedDuration =
        context.getString(
            R.string.c2_duration_summary,
            context.resources.getQuantityString(R.plurals.c2_trip_days, 3, 3),
            context.resources.getQuantityString(R.plurals.c2_trip_nights, 2, 2),
        )
    composeRule.onNodeWithTag(DateSummaryTestTags.DATE_RANGE).assertTextEquals(expectedDateRange)
    composeRule
        .onNodeWithTag(DateSummaryTestTags.DURATION_SUMMARY)
        .assertTextEquals(expectedDuration)
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsEnabled()
  }

  @Test
  fun dateSelectionsAreForwardedWhileRangeIsIncomplete() {
    val selectedDates = mutableListOf<LocalDate>()
    val start = futureMonth.atDay(8)
    val state = validDraft().copy(startDate = start, endDate = start, isSelectingEndDate = true)
    showScreen(state = { state }, onSelectDate = selectedDates::add)

    composeRule.onNodeWithTag(TripCalendarTestTags.dayFor(start)).performClick()
    composeRule.onNodeWithTag(TripCalendarTestTags.dayFor(futureMonth.atDay(12))).performClick()
    composeRule.onNodeWithTag(TripCalendarTestTags.dayFor(futureMonth.atDay(4))).performClick()

    composeRule.runOnIdle {
      assertEquals(listOf(start, futureMonth.atDay(12), futureMonth.atDay(4)), selectedDates)
    }
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsNotEnabled()
  }

  @Test
  fun pastCalendarDaysAreDisabledAndDoNotEmitSelection() {
    val pastMonth = YearMonth.now().minusMonths(1)
    val selectedDates = mutableListOf<LocalDate>()
    showScreen(
        state = { validDraft().copy(visibleMonth = pastMonth) },
        onSelectDate = selectedDates::add,
    )

    composeRule
        .onNodeWithTag(TripCalendarTestTags.dayFor(pastMonth.atDay(1)))
        .assertIsNotEnabled()
        .performClick()

    composeRule.runOnIdle { assertTrue(selectedDates.isEmpty()) }
  }

  @Test
  fun clickingCreateTripEmitsCallbackAndKeepsTheActionEnabled() {
    var createRequests = 0
    showScreen(onCreateTrip = { createRequests++ })

    composeRule
        .onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION)
        .assertIsEnabled()
        .performClick()

    composeRule.runOnIdle { assertEquals(1, createRequests) }
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsEnabled()
  }

  @Test
  fun eachCreationErrorShowsItsMessageAndTheMatchingAction() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    var error by mutableStateOf<TripCreationException?>(null)
    showScreen(state = { validDraft().copy(creationError = error) })

    val cases =
        listOf(
            TripCreationException.NotAuthenticated() to
                (R.string.create_trip_auth_error to R.string.create_trip_sign_in),
            TripCreationException.PermissionDenied() to
                (R.string.create_trip_permission_error to R.string.c2_create_trip),
            TripCreationException.Validation(emptyList()) to
                (R.string.create_trip_validation_error to R.string.c2_create_trip),
            TripCreationException.Network() to
                (R.string.create_trip_network_error to R.string.create_trip_retry),
            TripCreationException.Unknown(null) to
                (R.string.create_trip_unknown_error to R.string.create_trip_retry),
        )
    cases.forEach { (exception, expected) ->
      val (message, action) = expected
      composeRule.runOnIdle { error = exception }
      composeRule.onNodeWithText(context.getString(message)).assertIsDisplayed()
      composeRule
          .onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION)
          .assertTextEquals(context.getString(action))
    }
  }

  @Test
  fun dateSummaryAppliesTheCallersModifier() {
    composeRule.setContent {
      RoamigoTheme { DateSummary(state = validDraft(), modifier = Modifier.testTag(SUMMARY_HOST)) }
    }

    composeRule.onNodeWithTag(SUMMARY_HOST).assertIsDisplayed()
    composeRule.onNodeWithTag(DateSummaryTestTags.DURATION_SUMMARY).assertIsDisplayed()
  }

  private fun showScreen(
      state: () -> CreateTripUiState = { validDraft() },
      modifier: Modifier = Modifier,
      onCreateTrip: () -> Unit = {},
      onPreviousMonth: () -> Unit = {},
      onNextMonth: () -> Unit = {},
      onSelectDate: (LocalDate) -> Unit = {},
  ) {
    composeRule.setContent {
      Box(modifier) {
        RoamigoTheme {
          DatesScreen(
              uiState = state(),
              onBack = {},
              onClose = {},
              onCreateTrip = onCreateTrip,
              onPreviousMonth = onPreviousMonth,
              onNextMonth = onNextMonth,
              onSelectDate = onSelectDate,
          )
        }
      }
    }
  }

  private fun validDraft() =
      CreateTripUiState(
          selectedDestinations = listOf(sampleDestination("Lisbon")),
          visibleMonth = futureMonth,
          startDate = futureMonth.atDay(5),
          endDate = futureMonth.atDay(8),
      )

  private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

  private companion object {
    const val SUMMARY_HOST = "date_summary_host"
  }
}
