// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.R
import com.swent.roamigo.model.place.FakePlaceRepository
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.TRIP_ID
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.day
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.place
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.trip
import com.swent.roamigo.ui.trip.activity.ActivityFormTestTags
import com.swent.roamigo.ui.trip.activity.selectPlaceInPicker
import com.swent.roamigo.ui.trip.activity.waitForTag
import java.time.LocalTime
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class SuggestionFormUiTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val candidate = PlaceCandidate("market", "Market", "Lisbon")
  private var closes = 0

  private fun openForm(repository: SuggestionVoteRepository = FakeActivityRepository()) {
    val places = FakePlaceRepository(search = { _, _ -> listOf(candidate) })
    compose.setContent {
      RoamigoTheme {
        SuggestionFormRoute(repository, places, TRIP_ID, trip, onClose = { closes++ }, onSaved = {})
      }
    }
  }

  private fun label(id: Int) = compose.activity.getString(id)

  private fun text(id: Int) = compose.onNodeWithText(label(id))

  private fun node(tag: String) = compose.onNodeWithTag(tag)

  private fun close() = compose.onNodeWithContentDescription(label(R.string.activity_form_close))

  @Test
  fun labelsIdentifyRequiredAndOptionalFieldsAndEmptySubmissionShowsRequiredErrors() {
    openForm()
    text(R.string.suggestion_name).assertIsDisplayed()
    for ((tag, labelId) in
        listOf(
            SuggestionFormTags.PLACE to R.string.suggestion_place,
            SuggestionFormTags.DATE to R.string.suggestion_date,
            SuggestionFormTags.TIME to R.string.suggestion_time,
        )) {
      node(tag)
          .performScrollTo()
          .assert(
              SemanticsMatcher.expectValue(
                  SemanticsProperties.ContentDescription,
                  listOf(label(labelId)),
              )
          )
    }
    text(R.string.suggestion_description).performScrollTo().assertIsDisplayed()

    node(SuggestionFormTags.SUBMIT).performClick()
    text(R.string.suggestion_missing_name).performScrollTo().assertIsDisplayed()
    text(R.string.suggestion_missing_place).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun proposedDateAndTimeCanBeSelectedAndClearedIndependently() {
    openForm()
    confirmPicker(SuggestionFormTags.DATE, ActivityFormTestTags.DATE_DIALOG)
    node(SuggestionFormTags.SUBMIT).performClick()
    text(R.string.suggestion_missing_time).performScrollTo().assertIsDisplayed()

    confirmPicker(SuggestionFormTags.TIME, ActivityFormTestTags.TIME_DIALOG)
    text(R.string.suggestion_missing_time).assertDoesNotExist()
    clear(R.string.suggestion_clear_date)
    text(R.string.suggestion_missing_date).performScrollTo().assertIsDisplayed()
    clear(R.string.activity_form_time_clear)
    text(R.string.suggestion_missing_date).assertDoesNotExist()
  }

  private fun confirmPicker(field: String, dialog: String) {
    node(field).performScrollTo().performClick()
    compose.waitForTag(dialog)
    text(R.string.activity_form_dialog_confirm).performClick()
  }

  private fun clear(id: Int) {
    compose.onNodeWithContentDescription(label(id)).performScrollTo().performClick()
  }

  @Test
  fun outsideTripProposalDisplaysTheWarning() {
    val fields = SuggestionFields("Market", place, day.minusMonths(1), LocalTime.NOON)
    compose.setContent {
      RoamigoTheme { SuggestionFormScreen(SuggestionFormUiState(trip, fields), {}, {}, {}, {}) }
    }

    node(ActivityFormTestTags.OUTSIDE_TRIP).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun savingDisablesEditingClosingAndSubmitting() {
    val gate = CompletableDeferred<Unit>()
    val storage = FakeActivityRepository()
    openForm { tripId, id, draft ->
      gate.await()
      storage.createSuggestionWithVote(tripId, id, draft)
    }
    node(SuggestionFormTags.NAME).performTextInput("Market")
    node(SuggestionFormTags.PLACE).performScrollTo().performClick()
    compose.selectPlaceInPicker(candidate)
    node(SuggestionFormTags.SUBMIT).performClick()

    text(R.string.suggestion_saving).assertIsDisplayed()
    node(SuggestionFormTags.SUBMIT).assertIsNotEnabled()
    close().assertIsNotEnabled()
    node(SuggestionFormTags.NAME).assertIsNotEnabled()
    node(SuggestionFormTags.PLACE).assertIsNotEnabled()
    compose.runOnIdle {
      compose.activity.onBackPressedDispatcher.onBackPressed()
      assertEquals(0, closes)
    }
    gate.complete(Unit)
  }

  @Test
  @Config(qualifiers = "w320dp-h480dp")
  fun smallPortraitFormKeepsSubmitVisibleWhileScrolling() = verifyScrollableForm()

  @Test
  @Config(qualifiers = "w640dp-h320dp-land")
  fun landscapeFormKeepsSubmitVisibleWhileScrolling() = verifyScrollableForm()

  private fun verifyScrollableForm() {
    openForm()
    node(SuggestionFormTags.SUBMIT).assertIsDisplayed()
    node(SuggestionFormTags.DESCRIPTION).performScrollTo().assertIsDisplayed()
    node(SuggestionFormTags.SUBMIT).assertIsDisplayed()
  }

  @Test
  fun cancellingDiscardKeepsTheDraftAndConfirmingCloses() {
    openForm()
    node(SuggestionFormTags.NAME).performTextInput("Market")
    close().performClick()
    node(SuggestionFormTags.DISCARD).assertIsDisplayed()
    text(R.string.discard_changes_keep_editing).performClick()
    compose.onNodeWithText("Market").assertIsDisplayed()
    compose.runOnIdle { assertEquals(0, closes) }

    close().performClick()
    node(SuggestionFormTags.DISCARD).performClick()
    compose.runOnIdle { assertEquals(1, closes) }
  }

  @Test
  fun closingAnUntouchedFormDoesNotAskForConfirmation() {
    openForm()
    close().performClick()
    node(SuggestionFormTags.DISCARD).assertDoesNotExist()
    compose.runOnIdle { assertEquals(1, closes) }
  }
}
