// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.swent.roamigo.R
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.day
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w390dp-h844dp")
class SharedActivityFormPresentationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun text(resource: Int) = compose.onNodeWithText(compose.activity.getString(resource))

  @Test
  fun cancellingEmptyDatePickerLeavesTheDraftEmpty() {
    var date by mutableStateOf<LocalDate?>(null)
    compose.setContent { RoamigoTheme { ActivityFormDateField(date, { date = it }, true, day) } }

    text(R.string.suggestion_date_hint).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.DATE).performClick()
    compose.waitForTag(ActivityFormTestTags.DATE_DIALOG)
    text(R.string.activity_form_dialog_cancel).performClick()

    text(R.string.suggestion_date_hint).assertIsDisplayed()
    compose.runOnIdle { assertNull(date) }
  }

  @Test
  fun confirmingTheSeedAndClearingItRevealsDateError() {
    var date by mutableStateOf<LocalDate?>(null)
    compose.setContent {
      RoamigoTheme {
        ActivityFormDateField(
            date = date,
            onDateChange = { date = it },
            enabled = true,
            initialDate = day,
            error = if (date == null) R.string.suggestion_missing_date else null,
            onClear = { date = null },
        )
      }
    }

    text(R.string.suggestion_missing_date).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.DATE).performClick()
    compose.waitForTag(ActivityFormTestTags.DATE_DIALOG)
    text(R.string.activity_form_dialog_confirm).performClick()
    compose.runOnIdle { assertEquals(day, date) }
    text(R.string.suggestion_missing_date).assertDoesNotExist()

    compose
        .onNodeWithContentDescription(compose.activity.getString(R.string.suggestion_clear_date))
        .performClick()
    text(R.string.suggestion_date_hint).assertIsDisplayed()
    text(R.string.suggestion_missing_date).assertIsDisplayed()
  }

  @Test
  fun closeCanBeDisabledIndependentlyOfSubmission() {
    var canClose by mutableStateOf(false)
    var closes = 0
    compose.setContent {
      RoamigoTheme {
        ActivityFormContent(
            title = "Example",
            subtitle = "Trip",
            submitLabel = "Save",
            enabled = true,
            isSaving = false,
            failure = null,
            onSubmit = {},
            onClose = { closes++ },
            closeEnabled = canClose,
        ) {}
      }
    }

    val close = compose.onNodeWithTag(ActivityFormTestTags.CLOSE)
    close.assertIsNotEnabled()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).assertIsEnabled()
    compose.runOnIdle { canClose = true }
    close.assertIsEnabled().performClick()
    compose.runOnIdle { assertEquals(1, closes) }
  }

  @Test
  fun dateAndTimePickersAnnounceTheirConfiguredLabels() {
    compose.setContent {
      RoamigoTheme {
        ActivityFormContent(
            title = "Example",
            subtitle = "Trip",
            submitLabel = "Save",
            enabled = true,
            isSaving = false,
            failure = null,
            onSubmit = {},
            onClose = {},
        ) {
          ActivityFormDateField(day, {}, true, day, label = R.string.suggestion_date_hint)
          ActivityFormTimeField(
              null,
              {},
              true,
              error = null,
              label = R.string.activity_form_time_dialog_title,
          )
        }
      }
    }

    for ((tag, label) in
        listOf(
            ActivityFormTestTags.DATE to R.string.suggestion_date_hint,
            ActivityFormTestTags.TIME to R.string.activity_form_time_dialog_title,
        )) {
      compose
          .onNodeWithTag(tag)
          .assert(
              SemanticsMatcher.expectValue(
                  SemanticsProperties.ContentDescription,
                  listOf(compose.activity.getString(label)),
              )
          )
    }
  }
}
