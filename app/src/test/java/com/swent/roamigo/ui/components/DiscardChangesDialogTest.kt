// AI assistance was used for implementation support.
package com.swent.roamigo.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.espresso.Espresso.pressBack
import com.swent.roamigo.R
import com.swent.roamigo.ui.theme.RoamigoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class DiscardChangesDialogTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val events = mutableListOf<String>()

  private fun show(modifier: Modifier = Modifier) {
    compose.setContent {
      RoamigoTheme {
        DiscardChangesDialog(
            title = R.string.vote_discard_title,
            message = R.string.vote_discard_message,
            onDiscard = { events += "discard" },
            onKeepEditing = { events += "keep" },
            discardTestTag = DISCARD_TAG,
            modifier = modifier,
        )
      }
    }
  }

  private fun text(id: Int) = compose.activity.getString(id)

  @Test
  fun showsTheFormTextsWithTheSharedLabels() {
    show()
    compose.onNodeWithText(text(R.string.vote_discard_title)).assertIsDisplayed()
    compose.onNodeWithText(text(R.string.vote_discard_message)).assertIsDisplayed()
    compose.onNodeWithTag(DISCARD_TAG).assertTextEquals(text(R.string.discard_changes_confirm))
    compose.onNodeWithText(text(R.string.discard_changes_keep_editing)).assertIsDisplayed()
  }

  @Test
  fun keepEditingAndDiscardCallTheirOwnCallbacks() {
    show()
    compose.onNodeWithText(text(R.string.discard_changes_keep_editing)).performClick()
    compose.onNodeWithTag(DISCARD_TAG).performClick()
    compose.runOnIdle { assertEquals(listOf("keep", "discard"), events) }
  }

  @Test
  fun dismissingTheDialogKeepsEditing() {
    show()
    compose.onNodeWithTag(DISCARD_TAG).assertExists()

    pressBack()

    compose.runOnIdle { assertEquals(listOf("keep"), events) }
  }

  @Test
  fun appliesTheCallerModifier() {
    show(Modifier.semantics { contentDescription = "dialog host" })
    compose.onNodeWithContentDescription("dialog host").assertExists()
  }

  private companion object {
    const val DISCARD_TAG = "discard_changes_test_discard"
  }
}
