// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.ui.components.NotImplemented
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.day
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.place
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.trip
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w390dp-h844dp")
class ActivityFormScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val createState =
      ActivityFormUiState(isEdit = false, trip = trip, fields = ActivityFormFields(date = day))
  private val editState =
      ActivityFormUiState(
          isEdit = true,
          trip = trip,
          fields =
              ActivityFormFields(
                  name = "Dinner at Time Out Market",
                  date = day,
                  time = LocalTime.of(19, 30),
                  place = place,
                  description = "Bring cash",
              ),
      )

  private val events = mutableListOf<Any>()

  // setContent can only run once per test, so later calls only swap the state.
  private var shown by mutableStateOf<ActivityFormUiState?>(null)

  private fun show(state: ActivityFormUiState, modifier: Modifier = Modifier) {
    val first = shown == null
    shown = state
    if (!first) return
    compose.setContent {
      val current = shown ?: return@setContent
      RoamigoTheme {
        ActivityFormScreen(
            state = current,
            // Typed text is kept, as the ViewModel does, so a field never reverts on focus loss.
            onNameChange = {
              events += "name:$it"
              shown = current.copy(fields = current.fields.copy(name = it))
            },
            onDateChange = { events += it },
            onTimeChange = { events += (it ?: "no time") },
            onDurationChange = { events += (it ?: "no duration") },
            onPlaceClick = { events += "place" },
            onDescriptionChange = {
              events += "description:$it"
              shown = current.copy(fields = current.fields.copy(description = it))
            },
            onSave = { events += "save" },
            onClose = { events += "close" },
            onDelete = { events += "delete" },
            modifier = modifier,
        )
      }
    }
  }

  // Modes

  @Test
  fun createModeShowsEveryFieldAndNoDeleteAction() {
    show(createState)
    compose.onNodeWithText("New activity").assertIsDisplayed()
    compose.onNodeWithText("Lisbon → Porto · Tue, Oct 13").assertIsDisplayed()
    listOf(
            ActivityFormTestTags.NAME,
            ActivityFormTestTags.DATE,
            ActivityFormTestTags.TIME,
            ActivityFormTestTags.PLACE,
            ActivityFormTestTags.DESCRIPTION,
        )
        .forEach { compose.onNodeWithTag(it).performScrollTo().assertIsDisplayed() }
    compose.onNodeWithText("Add a start time").assertExists()
    compose.onNodeWithText("Choose a place").assertExists()
    compose.onNodeWithTag(ActivityFormTestTags.TIME_CLEAR).assertDoesNotExist()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).assertTextContains("Add activity")
    compose.onNodeWithTag(ActivityFormTestTags.DELETE).assertDoesNotExist()
    compose.onNodeWithText("Delete activity").assertDoesNotExist()
  }

  @Test
  fun activityFieldsKeepTheirVerticalOrderInBothModes() {
    listOf(createState, editState).forEach { state ->
      show(state)
      val fields =
          listOf(
              ActivityFormTestTags.NAME,
              ActivityFormTestTags.DATE,
              ActivityFormTestTags.TIME,
              ActivityFormTestTags.PLACE,
              ActivityFormTestTags.DESCRIPTION,
          ) + if (state.isEdit) listOf(ActivityFormTestTags.DELETE) else emptyList()
      val positions = fields.map { compose.onNodeWithTag(it).fetchSemanticsNode().positionInRoot.y }
      assertTrue(positions.zipWithNext().all { (above, below) -> above < below })
    }
  }

  @Test
  fun editModeShowsPrefilledValuesSaveChangesAndDelete() {
    show(editState)
    compose.onNodeWithText("Edit activity").assertIsDisplayed()
    compose.onNodeWithText("Dinner at Time Out Market").assertExists()
    // Locale data may put a narrow no-break space before "PM".
    compose.onNodeWithText("7:30", substring = true).assertExists()
    compose.onNodeWithText("Time Out Market").assertExists()
    compose.onNodeWithText("Bring cash").assertExists()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).assertTextContains("Save changes")
    compose
        .onNodeWithTag(ActivityFormTestTags.DELETE)
        .performScrollTo()
        .assertIsDisplayed()
        .performClick()
    assertEquals(listOf<Any>("delete"), events)
  }

  @Test
  fun timeFollowsTheSystem24HourSettingLikeThePicker() {
    Settings.System.putString(compose.activity.contentResolver, Settings.System.TIME_12_24, "24")
    show(editState)
    compose.onNodeWithText("19:30").assertExists()
  }

  @Test
  fun pickersAnnounceTheirLabelAndValue() {
    show(editState)
    compose
        .onNodeWithContentDescription(compose.activity.getString(R.string.suggestion_clear_date))
        .assertDoesNotExist()
    mapOf(
            ActivityFormTestTags.DATE to ("Date" to "Tue, Oct 13"),
            ActivityFormTestTags.PLACE to ("Place" to "Time Out Market"),
        )
        .forEach { (tag, announced) -> compose.onNodeWithTag(tag).assertAnnounces(announced) }
    // Locale data may put a narrow no-break space before "PM".
    val time = compose.onNodeWithTag(ActivityFormTestTags.TIME).fetchSemanticsNode().config
    assertEquals(listOf("Time"), time[SemanticsProperties.ContentDescription])
    assertTrue(time[SemanticsProperties.StateDescription].startsWith("7:30"))
    show(createState)
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).assertAnnounces("Place" to "Choose a place")
  }

  @Test
  fun textFieldsAnnounceTheirLabelThenWhatWasTyped() {
    show(editState)
    mapOf(
            ActivityFormTestTags.NAME to ("Activity" to "Dinner at Time Out Market"),
            ActivityFormTestTags.DESCRIPTION to ("Description" to "Bring cash"),
        )
        .forEach { (tag, announced) ->
          val (label, typed) = announced
          compose.onNodeWithText(label).assertExists()
          compose
              .onNodeWithTag(tag)
              .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
              .assert(hasText(typed))
        }
    compose.onNodeWithContentDescription("Close").assertExists()
  }

  // Saving and messages

  @Test
  fun buttonIsDisabledWhileSaving() {
    show(createState.copy(fields = editState.fields, saveStatus = ActivityFormSaveStatus.SAVING))
    compose
        .onNodeWithTag(ActivityFormTestTags.SUBMIT)
        .assertIsNotEnabled()
        .assertTextContains("Adding activity…")
    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).assertIsNotEnabled()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
    assertEquals(emptyList<Any>(), events)
  }

  @Test
  fun buttonIsDisabledOnceSaved() {
    show(createState.copy(saveStatus = ActivityFormSaveStatus.SAVED))
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).assertIsNotEnabled()
  }

  @Test
  fun fieldErrorsAreShown() {
    show(
        createState.copy(
            errors =
                listOf(
                    ActivityFormError.BLANK_NAME,
                    ActivityFormError.END_BEFORE_START,
                    ActivityFormError.MISSING_PLACE,
                    ActivityFormError.DESCRIPTION_TOO_LONG,
                )
        )
    )
    listOf(
            "Enter a name for the activity.",
            "This activity would end before it starts. Choose another duration.",
            "Choose a place for the activity.",
            "This description is too long. Shorten it.",
        )
        .forEach { compose.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
  }

  @Test
  fun saveFailureIsShownAndTheButtonStaysAvailableForARetry() {
    show(createState.copy(failure = ActivityFormFailure.NETWORK))
    compose
        .onNodeWithTag(ActivityFormTestTags.FAILURE)
        .assertIsDisplayed()
        .assertTextContains("Could not save the activity", substring = true)
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).assertIsEnabled().performClick()
    assertEquals(listOf<Any>("save"), events)
  }

  @Test
  fun dateOutsideTheTripShowsAWarningOnlyThen() {
    show(createState)
    compose.onNodeWithTag(ActivityFormTestTags.OUTSIDE_TRIP).assertDoesNotExist()
    show(createState.copy(fields = ActivityFormFields(date = trip.endDate.plusDays(2))))
    compose
        .onNodeWithTag(ActivityFormTestTags.OUTSIDE_TRIP)
        .assertIsDisplayed()
        .assertTextContains("You can still save it.", substring = true)
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).assertIsEnabled()
  }

  // Callbacks

  @Test
  fun changesAndActionsAreForwarded() {
    show(editState.copy(isEdit = false, fields = editState.fields.copy(name = "")))
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Dinner")
    compose
        .onNodeWithTag(ActivityFormTestTags.DESCRIPTION)
        .performScrollTo()
        .performTextReplacement("Bring snacks")
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performScrollTo().performClick()
    compose.onNodeWithTag(ActivityFormTestTags.TIME_CLEAR).performScrollTo().performClick()
    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performScrollTo().performClick()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
    assertEquals(
        listOf<Any>("name:Dinner", "description:Bring snacks", "place", "no time", "close", "save"),
        events,
    )
  }

  @Test
  fun dateDialogReturnsTheDayChosenInThePicker() {
    show(createState)
    compose.onNodeWithTag(ActivityFormTestTags.DATE).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DATE_DIALOG).assertExists()
    compose.onNode(hasText("Tuesday, October 20, 2026") and hasClickAction()).performClick()
    compose.onNodeWithText("OK").performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DATE_DIALOG).assertDoesNotExist()
    assertEquals(listOf<Any>(day.withDayOfMonth(20)), events)
  }

  @Test
  fun cancellingTheDateDialogChangesNothing() {
    show(createState)
    compose.onNodeWithTag(ActivityFormTestTags.DATE).performClick()
    compose.onNode(hasText("Tuesday, October 20, 2026") and hasClickAction()).performClick()
    compose.onNodeWithText("Cancel").performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DATE_DIALOG).assertDoesNotExist()
    assertEquals(emptyList<Any>(), events)
  }

  @Test
  fun timeDialogReturnsTheHourChosenOnTheClock() {
    show(editState)
    compose.onNodeWithTag(ActivityFormTestTags.TIME).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.TIME_DIALOG).assertExists()
    // The picker opens on 7:30 PM; choosing 9 on the clock keeps PM and the minutes.
    compose.onNodeWithTag(ActivityFormTestTags.TIME_MODE).performClick()
    compose.onNodeWithContentDescription("9 o'clock").performClick()
    compose.onNodeWithText("OK").performClick()
    compose.onNodeWithTag(ActivityFormTestTags.TIME_DIALOG).assertDoesNotExist()
    assertEquals(listOf<Any>(LocalTime.of(21, 30)), events)
  }

  @Test
  fun aSuggestedTimeIsOneTapAndOnlyOfferedWhileNoTimeIsChosen() {
    show(createState)
    compose.onNodeWithTag(ActivityFormTestTags.TIME_SUGGESTIONS).assertExists()

    compose
        .onNodeWithTag(ActivityFormTestTags.timeSuggestion(LocalTime.of(15, 0)))
        .performScrollTo()
        .performClick()
    assertEquals(listOf<Any>(LocalTime.of(15, 0)), events)

    show(editState)
    compose.onNodeWithTag(ActivityFormTestTags.TIME_SUGGESTIONS).assertDoesNotExist()
  }

  @Test
  fun timeDialogOpensOnTheKeyboardInsteadOfTheClockDial() {
    show(createState)
    compose.onNodeWithTag(ActivityFormTestTags.TIME).performClick()

    compose.onNodeWithContentDescription("Use the clock").assertExists()
    compose.onNodeWithContentDescription("9 o'clock").assertDoesNotExist()
  }

  @Test
  fun timeDialogWithoutATimeStartsAtNineInTheMorning() {
    show(createState)
    compose.onNodeWithTag(ActivityFormTestTags.TIME).performClick()
    compose.onNodeWithText("OK").performClick()
    assertEquals(listOf<Any>(LocalTime.of(9, 0)), events)
  }

  @Test
  fun pickerFieldsAreNoLongerPlaceholders() {
    show(createState)
    listOf(ActivityFormTestTags.DATE, ActivityFormTestTags.TIME).forEach {
      compose.onNodeWithTag(it).assert(SemanticsMatcher.keyNotDefined(NotImplemented))
    }
  }

  @Test
  fun disabledFormIgnoresTaps() {
    show(editState.copy(saveStatus = ActivityFormSaveStatus.SAVING))
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DELETE).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.TIME_CLEAR).performClick()
    assertEquals(emptyList<Any>(), events)
    show(editState)
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    assertEquals(listOf<Any>("place"), events)
  }

  // Duration

  @Test
  fun newActivityHasNoDurationSelectedAndNoEnd() {
    show(createState)
    compose.onNodeWithText("Duration (optional)").performScrollTo().assertIsDisplayed()
    listOf("30 min", "1 h", "2 h", "Custom").forEach {
      compose.onNodeWithText(it).assertExists().assertIsNotSelected()
    }
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_END).assertDoesNotExist()
  }

  @Test
  fun tappingAChipChoosesItsDurationAndTappingItAgainRemovesTheEnd() {
    show(createState)
    compose
        .onNodeWithTag(ActivityFormTestTags.durationChip(Duration.ofHours(1)))
        .performScrollTo()
        .performClick()
    show(
        editState.copy(
            fields = editState.fields.copy(duration = Duration.ofHours(1)),
            end = LocalDateTime.of(2026, 10, 13, 20, 30),
        )
    )
    compose
        .onNodeWithTag(ActivityFormTestTags.durationChip(Duration.ofHours(1)))
        .assertIsSelected()
        .performClick()
    assertEquals(listOf<Any>(Duration.ofHours(1), "no duration"), events)
  }

  @Test
  fun customChipOpensTheDurationDialogAndReturnsTheTypedLength() {
    show(createState)
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_CUSTOM).performScrollTo().performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_DIALOG).assertExists()
    val inDialog = hasAnyAncestor(hasTestTag(ActivityFormTestTags.DURATION_DIALOG))
    // The second field of the dialog holds the minutes; the form's own text fields are left out.
    compose.onAllNodes(hasSetTextAction() and inDialog)[1].performTextReplacement("45")
    compose.onNodeWithText("OK").performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_DIALOG).assertDoesNotExist()
    // The dialog opens at one hour, so typing the minutes gives 1 h 45.
    assertEquals(listOf<Any>(Duration.ofMinutes(105)), events)
  }

  @Test
  fun cancellingTheDurationDialogChangesNothing() {
    show(createState)
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_CUSTOM).performScrollTo().performClick()
    compose.onNodeWithText("Cancel").performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_DIALOG).assertDoesNotExist()
    assertEquals(emptyList<Any>(), events)
  }

  @Test
  fun selectedCustomChipReopensTheDialogOnItsLength() {
    show(editState.copy(fields = editState.fields.copy(duration = Duration.ofMinutes(45))))
    compose
        .onNodeWithTag(ActivityFormTestTags.DURATION_CUSTOM)
        .performScrollTo()
        .assertIsSelected()
        .performClick()
    val inDialog = hasAnyAncestor(hasTestTag(ActivityFormTestTags.DURATION_DIALOG))
    compose.onAllNodes(hasSetTextAction() and inDialog)[1].performTextReplacement("50")
    compose.onNodeWithText("OK").performClick()
    // The dialog starts on 0 h 45, so changing the minutes keeps the hours.
    assertEquals(listOf<Any>(Duration.ofMinutes(50)), events)
  }

  @Test
  fun selectedCustomLengthCanBeRemovedFromTheDialog() {
    show(editState.copy(fields = editState.fields.copy(duration = Duration.ofMinutes(45))))
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_CUSTOM).performScrollTo().performClick()
    compose.onNodeWithText("Remove").performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_DIALOG).assertDoesNotExist()
    assertEquals(listOf<Any>("no duration"), events)
  }

  @Test
  fun customDialogOpenedWithoutACustomLengthOffersNoRemove() {
    show(editState.copy(fields = editState.fields.copy(duration = Duration.ofHours(1))))
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_CUSTOM).performScrollTo().performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_DIALOG).assertExists()
    compose.onNodeWithText("Remove").assertDoesNotExist()
  }

  @Test
  fun chosenDurationShowsWhenTheActivityEnds() {
    Settings.System.putString(compose.activity.contentResolver, Settings.System.TIME_12_24, "24")
    show(
        editState.copy(
            fields = editState.fields.copy(duration = Duration.ofMinutes(90)),
            end = LocalDateTime.of(2026, 10, 13, 21, 0),
        )
    )
    compose.onNodeWithTag(ActivityFormTestTags.DURATION_END).assertTextEquals("Ends at 21:00")
    show(
        editState.copy(
            fields = editState.fields.copy(duration = Duration.ofHours(4)),
            end = LocalDateTime.of(2026, 10, 14, 0, 30),
        )
    )
    compose
        .onNodeWithTag(ActivityFormTestTags.DURATION_END)
        .assertTextEquals("Ends on Wed, Oct 14 at 00:30")
  }

  @Test
  fun storedLengthThatIsNotAPresetGetsItsOwnSelectedChip() {
    show(editState.copy(fields = editState.fields.copy(duration = Duration.ofMinutes(45))))
    compose
        .onNodeWithTag(ActivityFormTestTags.DURATION_CUSTOM)
        .assertIsSelected()
        .assertTextContains("45 min")
    compose.onNodeWithText("Custom").assertDoesNotExist()
  }

  @Test
  fun chipsAreReadInWholeWords() {
    show(createState)
    listOf("30 minutes", "1 hour", "2 hours", "Custom duration").forEach {
      compose.onNodeWithContentDescription(it).assertExists()
    }
    show(createState.copy(fields = createState.fields.copy(duration = Duration.ofMinutes(90))))
    compose.onNodeWithContentDescription("1 hour 30 minutes").assertExists()
  }

  @Test
  fun endErrorIsShownUnderTheDuration() {
    show(createState.copy(errors = listOf(ActivityFormError.END_BEFORE_START)))
    compose
        .onNodeWithText("This activity would end before it starts. Choose another duration.")
        .performScrollTo()
        .assertIsDisplayed()
  }

  @Test
  fun durationFieldAppliesTheCallerModifier() {
    compose.setContent {
      RoamigoTheme {
        ActivityFormDurationField(
            duration = null,
            end = null,
            endsOnAnotherDay = false,
            onDurationChange = {},
            enabled = true,
            error = null,
            modifier = Modifier.testTag(DURATION_HOST),
        )
      }
    }
    compose.onNodeWithTag(DURATION_HOST).assertIsDisplayed()
  }

  @Test
  fun disabledFormIgnoresDurationTaps() {
    show(createState.copy(saveStatus = ActivityFormSaveStatus.SAVING))
    compose
        .onNodeWithTag(ActivityFormTestTags.durationChip(Duration.ofHours(1)))
        .performScrollTo()
        .assertIsNotEnabled()
        .performClick()
    assertEquals(emptyList<Any>(), events)
  }

  // Small screens and landscape

  @Test
  @Config(qualifiers = "en-rUS-w320dp-h480dp")
  fun primaryActionIsReachableOnASmallScreen() {
    assertActionsReachable()
  }

  @Test
  @Config(qualifiers = "en-rUS-w320dp-h480dp", fontScale = 1.5f)
  fun primaryActionIsReachableOnASmallScreenWithLargeText() {
    assertActionsReachable()
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h360dp-land")
  fun primaryActionIsReachableInLandscape() {
    assertActionsReachable()
  }

  private fun assertActionsReachable() {
    show(
        editState.copy(
            errors = listOf(ActivityFormError.BLANK_NAME),
            failure = ActivityFormFailure.NETWORK,
        )
    )
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).assertIsDisplayed()
    listOf(
            ActivityFormTestTags.FAILURE,
            ActivityFormTestTags.DELETE,
            ActivityFormTestTags.DESCRIPTION,
            ActivityFormTestTags.DURATION_CUSTOM,
            ActivityFormTestTags.NAME,
            ActivityFormTestTags.CLOSE,
        )
        .forEach {
          compose.onNodeWithTag(it).performScrollTo().assertIsDisplayed()
          compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).assertIsDisplayed()
        }
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
    assertEquals(listOf<Any>("save"), events)
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h360dp-land")
  fun fieldsStayUsableAboveTheKeyboardInLandscape() {
    // Robolectric shows no keyboard, so the screen gets the height the keyboard leaves free.
    show(
        editState.copy(
            trip = trip.copy(name = "A very long trip name ".repeat(LONG_NAME_REPEATS)),
            failure = ActivityFormFailure.NETWORK,
        ),
        Modifier.height(HEIGHT_ABOVE_KEYBOARD),
    )
    compose.onNodeWithTag(ActivityFormTestTags.FAILURE).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).assertIsDisplayed()
  }

  private fun SemanticsNodeInteraction.assertAnnounces(announced: Pair<String, String>) =
      assert(
              SemanticsMatcher.expectValue(
                  SemanticsProperties.ContentDescription,
                  listOf(announced.first),
              )
          )
          .assert(
              SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, announced.second)
          )

  private companion object {
    /** Tag the duration field test puts on the field through its modifier. */
    const val DURATION_HOST = "duration host"

    /** Height left on a 360dp-high phone in landscape once the keyboard is open. */
    val HEIGHT_ABOVE_KEYBOARD = 160.dp

    /** Repeats that make the trip name longer than the subtitle can show. */
    const val LONG_NAME_REPEATS = 10
  }
}
