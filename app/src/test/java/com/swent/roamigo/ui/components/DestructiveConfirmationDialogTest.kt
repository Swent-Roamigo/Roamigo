// AI assistance was used for implementation support.
package com.swent.roamigo.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.swent.roamigo.ui.theme.RoamigoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class DestructiveConfirmationDialogTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val events = mutableListOf<String>()

  private fun show(
      modifier: Modifier = Modifier,
      confirmEnabled: Boolean = true,
      dismissEnabled: Boolean = true,
      hasConfirmAction: Boolean = true,
  ) {
    compose.setContent {
      RoamigoTheme {
        DestructiveConfirmationDialog(
            title = "Discard this draft?",
            message = "Your changes will be lost.",
            confirmLabel = "Discard",
            dismissLabel = "Keep editing",
            onConfirm = if (hasConfirmAction) ({ events += "confirm" }) else null,
            onDismiss = { events += "dismiss" },
            confirmTestTag = CONFIRM_TAG,
            modifier = modifier,
            confirmEnabled = confirmEnabled,
            dismissEnabled = dismissEnabled,
        )
      }
    }
  }

  @Test
  fun showsTheTextsAndTheCallerLabels() {
    show()
    compose.onNodeWithText("Discard this draft?").assertIsDisplayed()
    compose.onNodeWithText("Your changes will be lost.").assertIsDisplayed()
    compose.onNodeWithTag(CONFIRM_TAG).assertTextEquals("Discard")
    compose.onNodeWithText("Keep editing").assertIsDisplayed()
  }

  @Test
  fun eachButtonCallsItsOwnCallback() {
    show()
    compose.onNodeWithText("Keep editing").performClick()
    compose.onNodeWithTag(CONFIRM_TAG).performClick()
    compose.runOnIdle { assertEquals(listOf("dismiss", "confirm"), events) }
  }

  @Test
  fun appliesTheCallerModifier() {
    show(Modifier.semantics { contentDescription = "dialog host" })
    compose.onNodeWithContentDescription("dialog host").assertExists()
  }

  @Test
  fun disabledConfirmationCannotInvokeTheDestructiveAction() {
    show(confirmEnabled = false)
    compose.onNodeWithTag(CONFIRM_TAG).assertIsNotEnabled().performTouchInput { click() }
    compose.runOnIdle { assertEquals(emptyList<String>(), events) }
    compose.onNodeWithText("Keep editing").performClick()
    compose.runOnIdle { assertEquals(listOf("dismiss"), events) }
  }

  @Test
  fun absentConfirmationActionLeavesOnlyDismissal() {
    show(hasConfirmAction = false)
    compose.onNodeWithTag(CONFIRM_TAG).assertDoesNotExist()
    compose.onNodeWithText("Discard").assertDoesNotExist()
    compose.onNodeWithText("Keep editing").performClick()
    compose.runOnIdle { assertEquals(listOf("dismiss"), events) }
  }

  @Test
  fun disabledDismissalStillAllowsConfirmation() {
    show(dismissEnabled = false)
    compose.onNodeWithText("Keep editing").assertIsNotEnabled().performTouchInput { click() }
    compose.runOnIdle { assertEquals(emptyList<String>(), events) }
    compose.onNodeWithTag(CONFIRM_TAG).performClick()
    compose.runOnIdle { assertEquals(listOf("confirm"), events) }
  }

  @Test
  fun bothDisabledActionsIgnoreTouch() {
    show(confirmEnabled = false, dismissEnabled = false)
    compose.onNodeWithTag(CONFIRM_TAG).assertIsNotEnabled().performTouchInput { click() }
    compose.onNodeWithText("Keep editing").assertIsNotEnabled().performTouchInput { click() }
    compose.runOnIdle { assertEquals(emptyList<String>(), events) }
  }

  @Test
  fun standaloneDestructiveActionUsesDefaultParameters() {
    compose.setContent {
      RoamigoTheme { DestructiveTextButton(label = "Remove", onClick = { events += "remove" }) }
    }
    compose.onNodeWithText("Remove").assertIsDisplayed().performClick()
    compose.runOnIdle { assertEquals(listOf("remove"), events) }
  }

  @Test
  fun standaloneDisabledDestructiveActionCannotBeActivated() {
    compose.setContent {
      RoamigoTheme {
        DestructiveTextButton(
            label = "Remove",
            onClick = { events += "remove" },
            enabled = false,
        )
      }
    }
    compose.onNodeWithText("Remove").assertIsNotEnabled().performTouchInput { click() }
    compose.runOnIdle { assertEquals(emptyList<String>(), events) }
  }

  private companion object {
    const val CONFIRM_TAG = "destructive_test_confirm"
  }
}
