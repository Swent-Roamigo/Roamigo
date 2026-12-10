// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.components

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.ui.theme.RoamigoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class AddToTripSheetTest {
  @get:Rule val composeRule = createComposeRule()
  private val events = mutableListOf<String>()

  private fun show(tripName: String? = null, canInvite: Boolean = false) {
    composeRule.setContent {
      RoamigoTheme {
        AddToTripSheet(
            onDismiss = { events += "dismiss" },
            onActivity = { events += "activity" },
            onSuggestion = { events += "suggestion" },
            onVote = { events += "vote" },
            tripName = tripName,
            onInvite = if (canInvite) ({ events += "invite" }) else null,
        )
      }
    }
  }

  @Test
  fun offersThreeActionsWithAHintEach() {
    show()

    listOf(
            "Add an activity" to "Put something in the plan for a day",
            "Suggest a place" to "The group can vote on it",
            "Start a vote" to "Ask the group to decide between options",
        )
        .forEach { (title, hint) ->
          composeRule.onNodeWithText(title).assertIsDisplayed()
          composeRule.onNodeWithText(hint).assertIsDisplayed()
        }
  }

  @Test
  fun titleNamesTheTripWhenItIsKnown() {
    show(tripName = "Lisbon → Porto")

    composeRule.onNodeWithText("Add to Lisbon → Porto").assertIsDisplayed()
  }

  @Test
  fun titleFallsBackWhenTheTripHasNoNameYet() {
    show(tripName = null)

    composeRule.onNodeWithText("Add to this trip").assertIsDisplayed()
  }

  @Test
  fun titleFallsBackWhenTheTripNameIsBlank() {
    show(tripName = "  ")

    composeRule.onNodeWithText("Add to this trip").assertIsDisplayed()
  }

  @Test
  fun everyOptionIsAnnouncedAsAButton() {
    show()

    listOf("Add an activity", "Suggest a place", "Start a vote").forEach {
      composeRule
          .onNode(
              hasText(it) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
          )
          .assertExists()
    }
  }

  @Test
  fun choosingAnActionClosesTheSheetThenRunsIt() {
    show()

    composeRule.onNodeWithText("Start a vote").performClick()

    composeRule.runOnIdle { assertEquals(listOf("dismiss", "vote"), events) }
  }

  @Test
  fun inviteIsHiddenWhenTheUserCannotInvite() {
    show()

    composeRule.onNodeWithText("Invite people").assertDoesNotExist()
  }

  @Test
  fun inviteIsTheFirstOptionWhenTheUserCanInvite() {
    show(canInvite = true)

    composeRule.onNodeWithText("Invite people").assertIsDisplayed()
    composeRule.onNodeWithText("Share a link or invite friends").assertIsDisplayed()
    composeRule
        .onNode(
            hasText("Invite people") and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        )
        .assertExists()
    val invite = composeRule.onNodeWithText("Invite people").getBoundsInRoot()
    val activity = composeRule.onNodeWithText("Add an activity").getBoundsInRoot()
    assertTrue(invite.bottom <= activity.top)
  }

  @Test
  fun choosingInviteClosesTheSheetThenOpensTheInvite() {
    show(canInvite = true)

    composeRule.onNodeWithText("Invite people").performClick()

    composeRule.runOnIdle { assertEquals(listOf("dismiss", "invite"), events) }
  }

  // Small_Phone (360 x 640 dp) turned to landscape.
  @Config(qualifiers = "w640dp-h360dp-land")
  @Test
  fun everyOptionIsReachableOnASmallPhoneInLandscape() {
    show(tripName = "Lisbon", canInvite = true)

    composeRule.onNodeWithText("Start a vote").performScrollTo().assertIsDisplayed()
  }
}
