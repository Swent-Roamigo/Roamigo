// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.users.User
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.profile.ProfileScreen
import com.swent.roamigo.ui.profile.ProfileUiState
import com.swent.roamigo.ui.theme.RoamigoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileScreenTest {
  @get:Rule val composeRule = createComposeRule()

  private val state = ProfileUiState(User("u1", "Sam", null), "sam@epfl.ch")

  private fun show(
      modifier: Modifier = Modifier,
      onTripsClick: () -> Unit = {},
      onFriendsClick: () -> Unit = {},
      onEditNameClick: (() -> Unit)? = null,
      onChangePictureClick: (() -> Unit)? = null,
  ) {
    composeRule.setContent {
      RoamigoTheme {
        ProfileScreen(
            state,
            onTripsClick = onTripsClick,
            onFriendsClick = onFriendsClick,
            modifier = modifier,
            onEditNameClick = onEditNameClick,
            onChangePictureClick = onChangePictureClick,
        )
      }
    }
  }

  @Test
  fun showsAccountDetailsFromState() {
    show()
    composeRule.onNodeWithTag(C.Tag.profile_title).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.profile_avatar).assertTextEquals(state.user.displayName.take(1))
    composeRule.onNodeWithTag(C.Tag.profile_name).assertTextEquals(state.user.displayName)
    composeRule
        .onNodeWithTag(C.Tag.profile_email)
        .assertTextContains(requireNotNull(state.email), substring = true)
    // The row only carries the tag; its text lives in child nodes.
    composeRule
        .onNodeWithTag(C.Tag.profile_location_sharing_row)
        .assert(hasAnyDescendant(hasText("Off by default · you turn it on per trip")))
  }

  @Test
  fun locationSharingCardIsInformationalOnly() {
    show()

    composeRule.onNodeWithTag(C.Tag.profile_location_sharing_row).assertHasNoClickAction()
  }

  @Test
  fun hasNoFriendsRowBecauseFriendsIsATab() {
    show()

    composeRule.onNodeWithText("View").assertDoesNotExist()
    composeRule
        .onNodeWithText("heatmaps visible to friends only", substring = true)
        .assertDoesNotExist()
  }

  @Test
  fun emailLineSaysItIsAGoogleAccount() {
    show()

    composeRule.onNodeWithTag(C.Tag.profile_email).assertTextEquals("sam@epfl.ch · Google account")
  }

  @Test
  fun backArrowGoesToTripsHome() {
    var trips = 0
    show(onTripsClick = { trips++ })

    composeRule.onNodeWithTag(C.Tag.profile_back).performClick()

    assertEquals(1, trips)
  }

  @Test
  fun backArrowIsDisabledWhileSigningOut() {
    var trips = 0
    composeRule.setContent {
      RoamigoTheme { ProfileScreen(state.copy(signingOut = true), onTripsClick = { trips++ }) }
    }

    composeRule.onNodeWithTag(C.Tag.profile_back).assertIsNotEnabled().performClick()

    assertEquals(0, trips)
  }

  @Test
  fun notificationsShortcutDisappearsWhenTheProfileSignsOut() {
    val profile = mutableStateOf(state)
    composeRule.setContent {
      RoamigoTheme {
        ProfileScreen(state = profile.value, unreadCount = 2, onNotificationsClick = {})
      }
    }
    composeRule.onNodeWithTag(C.Tag.profile_notifications_row).performScrollTo().assertIsDisplayed()

    composeRule.runOnIdle { profile.value = state.copy(signedOut = true) }

    composeRule.onNodeWithTag(C.Tag.profile_notifications_row).assertDoesNotExist()
  }

  @Test
  fun showsThePhotoWhenTheAccountHasOne() {
    val withPhoto = state.copy(user = User("u1", "Sam", "https://img/sam.png"))
    composeRule.setContent { RoamigoTheme { ProfileScreen(withPhoto) } }

    composeRule.onNodeWithTag(C.Tag.profile_photo).assertExists()
    composeRule.onNodeWithTag(C.Tag.profile_avatar).assertIsDisplayed()
  }

  @Test
  fun showsNoPhotoWhenTheAccountHasNone() {
    show()
    composeRule.onAllNodesWithTag(C.Tag.profile_photo).assertCountEquals(0)
  }

  @Test
  fun hidesTheEmailWhenTheAccountHasNone() {
    composeRule.setContent { RoamigoTheme { ProfileScreen(state.copy(email = null)) } }

    composeRule.onNodeWithTag(C.Tag.profile_name).assertIsDisplayed()
    composeRule.onAllNodesWithTag(C.Tag.profile_email).assertCountEquals(0)
  }

  @Test
  fun showsActionsAndFooter() {
    show()
    composeRule.onNodeWithTag(C.Tag.profile_log_out).assertIsDisplayed()
    listOf(
            C.Tag.trips_navigation_trips,
            C.Tag.trips_navigation_map,
            C.Tag.trips_navigation_friends,
        )
        .forEach { composeRule.onNodeWithTag(it).assertIsDisplayed() }
  }

  @Test
  fun nameAndPictureOpenTheirSettingOnlyWhenTheirActionsAreProvided() {
    var edits = 0
    var changes = 0
    show(onEditNameClick = { edits++ }, onChangePictureClick = { changes++ })

    composeRule.onNodeWithText("Display name").performClick()
    composeRule.onNodeWithText("Profile picture").performClick()

    assertEquals(1, edits)
    assertEquals(1, changes)
  }

  @Test
  fun nameAndPictureAreShownWithoutATapTargetWhenThereIsNoAction() {
    show()

    composeRule.onNodeWithText("Display name").assertIsDisplayed().assertHasNoClickAction()
    composeRule.onNodeWithText("Profile picture").assertIsDisplayed().assertHasNoClickAction()
  }

  @Test
  fun worksWithDefaultCallbacksAndModifier() {
    composeRule.setContent { RoamigoTheme { ProfileScreen(state) } }

    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()

    composeRule.onNodeWithTag(C.Tag.profile_title).assertIsDisplayed()
  }

  @Test
  fun tripsTabInvokesCallback() {
    var tripsClicks = 0
    show(onTripsClick = { tripsClicks++ })

    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()

    assertEquals(1, tripsClicks)
  }

  @Test
  fun contentScrollsAndLogOutStaysReachableOnSmallScreens() {
    show(Modifier.height(300.dp))

    composeRule
        .onNodeWithTag(C.Tag.profile_location_sharing_row)
        .performScrollTo()
        .assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.profile_log_out).assertIsDisplayed()
  }

  @Test
  fun friendsTabInvokesCallback() {
    var friendsClicks = 0

    show(onFriendsClick = { friendsClicks++ })

    // Friends tab in the bottom navigation.
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()
    assertEquals(1, friendsClicks)
  }

  @Test
  fun logOutAsksForConfirmationBeforeSigningOut() {
    var signOuts = 0
    composeRule.setContent {
      RoamigoTheme { ProfileScreen(state = state, onSignOutClick = { signOuts++ }) }
    }

    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithText("Log out of Roamigo?").assertIsDisplayed()
    composeRule.onNodeWithText("Stay signed in").performClick()
    assertEquals(0, signOuts)

    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    assertEquals(1, signOuts)
  }

  @Test
  fun logOutButtonIsDisabledWhileSigningOut() {
    composeRule.setContent { RoamigoTheme { ProfileScreen(state = state.copy(signingOut = true)) } }

    composeRule.onNodeWithTag(C.Tag.profile_log_out).assertIsNotEnabled().performClick()

    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).assertDoesNotExist()
  }

  @Test
  fun signingOutShowsProgressAndKeepsTheUserOnProfile() {
    val profile = mutableStateOf(state.copy(signingOut = true))
    var navigations = 0
    var outerBacks = 0
    var pressBack: () -> Unit = {}
    composeRule.setContent {
      RoamigoTheme {
        // Registered before ProfileScreen's handler, so it only runs when Profile does not consume
        // Back.
        BackHandler { outerBacks++ }
        val dispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current)
        pressBack = { dispatcher.onBackPressedDispatcher.onBackPressed() }
        ProfileScreen(
            state = profile.value,
            onTripsClick = { navigations++ },
            onFriendsClick = { navigations++ },
            onMapClick = { navigations++ },
            onEditNameClick = { navigations++ },
            onChangePictureClick = { navigations++ },
            onNotificationsClick = { navigations++ },
        )
      }
    }

    composeRule.onNodeWithText("Signing out…").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.profile_signing_out_progress).assertIsDisplayed()
    composeRule.onNodeWithText("Log out").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.profile_notifications_row).assertDoesNotExist()
    composeRule.onNodeWithText("Display name").assertHasNoClickAction()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_map).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()
    composeRule.runOnIdle { pressBack() }
    composeRule.runOnIdle {
      assertEquals(0, navigations)
      assertEquals(0, outerBacks)
    }

    // Once the wait ends without signing out (e.g. it failed), navigation works again.
    composeRule.runOnIdle { profile.value = state }
    composeRule.onNodeWithText("Signing out…").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.profile_signing_out_progress).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()
    composeRule.runOnIdle { pressBack() }
    composeRule.runOnIdle {
      assertEquals(1, navigations)
      assertEquals(1, outerBacks)
    }
  }

  @Test
  fun everyCardAndLogOutStayReachableOnASmallScreenWithTheLargestFont() {
    composeRule.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        RoamigoTheme {
          Box(Modifier.height(360.dp)) {
            ProfileScreen(
                state,
                onNotificationsClick = {},
                onIncomingInvitationsClick = {},
            )
          }
        }
      }
    }

    listOf(
            C.Tag.profile_location_sharing_row,
            C.Tag.profile_notifications_row,
            C.Tag.incoming_invites_profile,
        )
        .forEach { composeRule.onNodeWithTag(it).performScrollTo().assertIsDisplayed() }
    // The button is pinned below the scrolling cards, so it needs no scrolling.
    composeRule.onNodeWithTag(C.Tag.profile_log_out).assertIsDisplayed()
  }

  @Test
  fun incomingInvitationsShortcutIsHiddenDuringAndAfterSignOut() {
    val profile = mutableStateOf(state)

    composeRule.setContent {
      RoamigoTheme {
        ProfileScreen(
            state = profile.value,
            onIncomingInvitationsClick = {},
        )
      }
    }

    composeRule.onNodeWithTag(C.Tag.incoming_invites_profile).performScrollTo().assertIsDisplayed()

    composeRule.runOnIdle { profile.value = state.copy(signingOut = true) }

    composeRule.onNodeWithTag(C.Tag.incoming_invites_profile).assertDoesNotExist()

    // A failed sign-out must make the shortcut available again.
    composeRule.runOnIdle { profile.value = state }

    composeRule.onNodeWithTag(C.Tag.incoming_invites_profile).performScrollTo().assertIsDisplayed()

    composeRule.runOnIdle { profile.value = state.copy(signedOut = true) }

    composeRule.onNodeWithTag(C.Tag.incoming_invites_profile).assertDoesNotExist()
  }
}
