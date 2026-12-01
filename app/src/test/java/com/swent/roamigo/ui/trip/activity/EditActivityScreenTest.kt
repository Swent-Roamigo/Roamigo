// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.ui.theme.RoamigoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS-w390dp-h844dp")
class EditActivityScreenTest {
  @get:Rule val compose = createComposeRule()

  private var retries = 0
  private var closes = 0

  private fun show(state: EditActivityUnavailable) {
    compose.setContent {
      RoamigoTheme { EditActivityScreen(state, onRetry = { retries++ }, onClose = { closes++ }) }
    }
  }

  @Test
  fun loadingOffersNeitherRetryNorBack() {
    show(EditActivityUnavailable.Loading)

    compose.onNodeWithText("Opening the activity…").assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.EDIT_LOAD_RETRY).assertDoesNotExist()
    compose.onNodeWithTag(ActivityFormTestTags.EDIT_LOAD_CLOSE).assertDoesNotExist()
  }

  @Test
  fun aFailedReadOffersRetryAndBack() {
    show(EditActivityUnavailable.Failed)

    compose.onNodeWithText("couldn't open this activity", substring = true).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.EDIT_LOAD_RETRY).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.EDIT_LOAD_CLOSE).performClick()
    compose.runOnIdle {
      assertEquals(1, retries)
      assertEquals(1, closes)
    }
  }

  @Test
  fun aMissingActivityOnlyOffersBack() {
    show(EditActivityUnavailable.NotFound)

    compose.onNodeWithText("no longer in the plan", substring = true).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.EDIT_LOAD_RETRY).assertDoesNotExist()
    compose.onNodeWithText("Back to the plan").performClick()
    compose.runOnIdle {
      assertEquals(0, retries)
      assertEquals(1, closes)
    }
  }
}
