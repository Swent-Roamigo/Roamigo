// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.profile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.notification.FakeNotificationRepository
import com.swent.roamigo.model.notification.NotificationRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.isNotImplemented
import com.swent.roamigo.ui.theme.RoamigoTheme
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

@RunWith(AndroidJUnit4::class)
class ProfileRouteTest {
  @get:Rule val composeRule = createComposeRule()

  private val emptyInbox = FakeNotificationRepository()

  private val locations = FakeLocationRepository()

  private val auth =
      FakeAuthRepository(
          AuthenticatedUser("sam", "Sam", "sam@epfl.ch", null),
          initiallySignedIn = true,
      )

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun notificationChevronPointsTowardTheEndInBothLayoutDirections() {
    var direction by mutableStateOf(LayoutDirection.Ltr)
    composeRule.setContent {
      CompositionLocalProvider(LocalLayoutDirection provides direction) {
        RoamigoTheme {
          ProfileRoute(
              locationRepository = locations,
              authRepository = auth,
              notificationRepository = emptyInbox,
              onSignedOut = {},
              onNotificationsClick = {},
          )
        }
      }
    }

    assertTrue("The LTR chevron should point right", chevronTipIsOnRight())
    composeRule.runOnIdle { direction = LayoutDirection.Rtl }
    assertTrue("The RTL chevron should point left", !chevronTipIsOnRight())
  }

  private fun chevronTipIsOnRight(): Boolean {
    composeRule.onNodeWithTag(C.Tag.profile_notifications_row).performScrollTo()
    val pixels =
        composeRule
            .onNodeWithTag(C.Tag.profile_notifications_chevron, useUnmergedTree = true)
            .captureToImage()
            .toPixelMap()
    // Only the tip crosses the glyph's center line, with blank padding on both ends.
    val center = pixels.height / 2
    val background = pixels[0, center].luminance()
    val tip = (0 until pixels.width).maxBy { x -> abs(pixels[x, center].luminance() - background) }
    assertTrue(
        "The chevron should be visible",
        abs(pixels[tip, center].luminance() - background) > 0.05f,
    )
    return tip >= pixels.width / 2
  }

  @Test
  fun signedOutProfileDoesNotSubscribeToTheNotificationRepository() {
    val signedOutAuth = FakeAuthRepository(AuthenticatedUser("sam", "Sam", null, null))
    val notifications = mock(NotificationRepository::class.java)
    composeRule.setContent {
      RoamigoTheme {
        ProfileRoute(
            locationRepository = locations,
            authRepository = signedOutAuth,
            onSignedOut = {},
            notificationRepository = notifications,
        )
      }
    }

    composeRule.onNodeWithTag(C.Tag.profile_name).assertTextEquals("Traveler")
    composeRule.runOnIdle { verifyNoInteractions(notifications) }
  }

  @Test
  fun defaultNavigationActionsKeepProfileVisibleAndExplainUnfinishedDestinations() {
    var signOutEvents = 0
    composeRule.setContent {
      RoamigoTheme {
        ProfileRoute(
            locationRepository = locations,
            authRepository = auth,
            notificationRepository = emptyInbox,
            onSignedOut = { signOutEvents++ },
        )
      }
    }

    listOf(C.Tag.trips_navigation_trips, C.Tag.trips_navigation_friends).forEach { tag ->
      ShadowToast.reset()
      composeRule.onNodeWithTag(tag).assert(isNotImplemented).performClick()
      composeRule.runOnIdle {
        assertEquals(
            RuntimeEnvironment.getApplication().getString(R.string.feature_not_implemented),
            ShadowToast.getTextOfLatestToast(),
        )
      }
      composeRule.onNodeWithTag(C.Tag.profile_name).assertTextEquals("Sam")
    }
    composeRule.onNodeWithTag(C.Tag.trips_navigation_map).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_title).assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(0, signOutEvents) }
  }

  @Test
  fun suppliedNavigationCallbacksAndModifierReachTheScreen() {
    val actions = mutableListOf<String>()
    composeRule.setContent {
      RoamigoTheme {
        ProfileRoute(
            locationRepository = locations,
            authRepository = auth,
            notificationRepository = emptyInbox,
            onSignedOut = {},
            modifier = Modifier.height(300.dp).testTag("compact_profile"),
            onTripsClick = { actions.add("trips") },
            onFriendsClick = { actions.add("friends") },
            onMapClick = { actions.add("map") },
        )
      }
    }

    composeRule.onNodeWithTag("compact_profile").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.profile_log_out).assertIsDisplayed()
    composeRule.onNodeWithText("View").performScrollTo().performClick()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_map).performClick()
    composeRule.runOnIdle { assertEquals(listOf("friends", "trips", "friends", "map"), actions) }
  }

  @Test
  fun switchingProfileScopesKeepsAccountsAndSignOutSeparate() {
    val firstOwner =
        object : ViewModelStoreOwner {
          override val viewModelStore = ViewModelStore()
        }
    val otherOwner =
        object : ViewModelStoreOwner {
          override val viewModelStore = ViewModelStore()
        }
    val otherAuth =
        FakeAuthRepository(
            AuthenticatedUser("taylor", "Taylor", "taylor@epfl.ch", null),
            initiallySignedIn = true,
        )
    var showOther by mutableStateOf(false)
    val signedOutAccounts = mutableListOf<String>()
    try {
      composeRule.setContent {
        CompositionLocalProvider(
            LocalViewModelStoreOwner provides if (showOther) otherOwner else firstOwner
        ) {
          val accountId = if (showOther) "taylor" else "sam"
          RoamigoTheme {
            ProfileRoute(
                locationRepository = locations,
                authRepository = if (showOther) otherAuth else auth,
                notificationRepository = emptyInbox,
                onSignedOut = { signedOutAccounts.add(accountId) },
            )
          }
        }
      }

      composeRule.onNodeWithTag(C.Tag.profile_name).assertTextEquals("Sam")
      composeRule.runOnIdle { showOther = true }
      composeRule.onNodeWithTag(C.Tag.profile_name).assertTextEquals("Taylor")
      composeRule.onNodeWithTag(C.Tag.profile_log_out).assertIsEnabled().performClick()
      composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
      composeRule.waitUntil { signedOutAccounts.isNotEmpty() }
      composeRule.runOnIdle {
        assertEquals(listOf("taylor"), signedOutAccounts)
        assertNull(otherAuth.getCurrentUser())
        assertEquals("sam", auth.getCurrentUser()?.uid)
        showOther = false
      }

      composeRule.onNodeWithTag(C.Tag.profile_name).assertTextEquals("Sam")
      composeRule.onNodeWithTag(C.Tag.profile_log_out).assertIsEnabled()
      composeRule.runOnIdle {
        assertEquals(listOf("taylor"), signedOutAccounts)
        assertEquals("sam", auth.getCurrentUser()?.uid)
      }
    } finally {
      composeRule.runOnUiThread {
        firstOwner.viewModelStore.clear()
        otherOwner.viewModelStore.clear()
      }
    }
  }

  @Test
  fun recompositionRetainsSignedOutStateAndDoesNotRepeatNavigation() {
    var modifier by mutableStateOf<Modifier>(Modifier)
    var parentUpdates by mutableStateOf(0)
    var accountReads = 0
    var signOutRequests = 0
    var signOutEvents = 0
    val repository =
        object : AuthRepository by auth {
          override fun getCurrentUser(): AuthenticatedUser? {
            accountReads++
            return auth.getCurrentUser()
          }

          override fun signOut(): Result<Unit> {
            signOutRequests++
            return auth.signOut()
          }
        }
    val onSignedOut: () -> Unit = { signOutEvents++ }
    composeRule.setContent {
      RoamigoTheme {
        Column {
          Text("Parent updates: $parentUpdates")
          ProfileRoute(
              locationRepository = locations,
              authRepository = repository,
              notificationRepository = emptyInbox,
              onSignedOut = onSignedOut,
              modifier = modifier,
          )
        }
      }
    }

    composeRule.onNodeWithTag(C.Tag.profile_name).assertTextEquals("Sam")
    val initialAccountReads = composeRule.runOnIdle { accountReads }
    composeRule.runOnIdle { parentUpdates++ }
    composeRule.onNodeWithText("Parent updates: 1").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.profile_name).assertTextEquals("Sam")
    composeRule.runOnIdle {
      assertEquals(initialAccountReads, accountReads)
      assertEquals(0, signOutRequests)
      assertEquals(0, signOutEvents)
    }

    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    composeRule.waitUntil { signOutEvents == 1 }
    composeRule.runOnIdle { modifier = Modifier.testTag("recomposed_profile") }

    composeRule.onNodeWithTag("recomposed_profile").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.profile_name).assertTextEquals("Sam")
    composeRule.onNodeWithTag(C.Tag.profile_log_out).assertIsNotEnabled().performClick()
    composeRule.runOnIdle {
      assertEquals(initialAccountReads, accountReads)
      assertEquals(1, signOutRequests)
      assertEquals(1, signOutEvents)
    }
  }

  @Test
  fun logOutStaysDisabledUntilSharingIsStoppedAndTheUserSignedOut() {
    val removal = CompletableDeferred<Unit>()
    locations.hasPermission = true
    runBlocking { locations.startSharing("lisbon") }
    locations.stopAllSharingGate = removal
    var signOutEvents = 0
    composeRule.setContent {
      RoamigoTheme {
        ProfileRoute(
            locationRepository = locations,
            authRepository = auth,
            notificationRepository = emptyInbox,
            onSignedOut = { signOutEvents++ },
        )
      }
    }

    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    composeRule.waitUntil { locations.stopAllSharingCalls == 1 }
    composeRule.onNodeWithTag(C.Tag.profile_log_out).assertIsNotEnabled()
    composeRule.runOnIdle {
      assertEquals("sam", auth.getCurrentUser()?.uid)
      assertEquals(0, signOutEvents)
    }

    composeRule.runOnIdle { removal.complete(Unit) }
    composeRule.waitUntil { signOutEvents == 1 }
    composeRule.runOnIdle {
      assertNull(auth.getCurrentUser())
      assertTrue(locations.sharedTripIds.isEmpty())
      assertEquals(1, locations.stopAllSharingCalls)
      assertEquals(1, auth.signOutCalls)
    }
  }

  @Test
  fun bottomBarCannotLeaveProfileWhileSharingIsBeingStopped() {
    val removal = CompletableDeferred<Unit>()
    locations.stopAllSharingGate = removal
    var navigations = 0
    var signOutEvents = 0
    composeRule.setContent {
      RoamigoTheme {
        ProfileRoute(
            locationRepository = locations,
            authRepository = auth,
            notificationRepository = emptyInbox,
            onSignedOut = { signOutEvents++ },
            onTripsClick = { navigations++ },
            onFriendsClick = { navigations++ },
            onMapClick = { navigations++ },
        )
      }
    }

    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    composeRule.waitUntil { locations.stopAllSharingCalls == 1 }
    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_map).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_signing_out_progress).assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(0, navigations)
      assertEquals("sam", auth.getCurrentUser()?.uid)
    }

    composeRule.runOnIdle { removal.complete(Unit) }
    composeRule.waitUntil { signOutEvents == 1 }
    composeRule.runOnIdle {
      assertNull(auth.getCurrentUser())
      assertEquals(0, navigations)
    }
  }

  @Test
  fun signingOutLookupReadsTheViewModelOfProfileRoute() {
    val owner =
        object : ViewModelStoreOwner {
          override val viewModelStore = ViewModelStore()
        }
    val removal = CompletableDeferred<Unit>()
    locations.stopAllSharingGate = removal
    var signOutEvents = 0
    fun lookup() = isProfileSigningOut(owner, auth, emptyInbox, locations) { auth.signOut() }
    try {
      composeRule.setContent {
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
          RoamigoTheme {
            ProfileRoute(
                locationRepository = locations,
                authRepository = auth,
                notificationRepository = emptyInbox,
                onSignedOut = { signOutEvents++ },
            )
          }
        }
      }

      composeRule.onNodeWithTag(C.Tag.profile_name).assertTextEquals("Sam")
      composeRule.runOnIdle { assertFalse(lookup()) }
      composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
      composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
      composeRule.waitUntil { locations.stopAllSharingCalls == 1 }
      // A lookup with another key or factory would create a fresh ViewModel that is not signing
      // out.
      composeRule.runOnIdle { assertTrue(lookup()) }

      composeRule.runOnIdle { removal.complete(Unit) }
      composeRule.waitUntil { signOutEvents == 1 }
      composeRule.runOnIdle { assertTrue(lookup()) }
    } finally {
      composeRule.runOnUiThread { owner.viewModelStore.clear() }
    }
  }

  @Test
  fun stillSignedInIsReportedOnEntryAndAfterAFailedSignOutOnly() {
    val removal = CompletableDeferred<Unit>()
    locations.stopAllSharingGate = removal
    auth.signOutFailure = IllegalStateException("offline")
    var stillSignedInEvents = 0
    var signOutEvents = 0
    composeRule.setContent {
      RoamigoTheme {
        ProfileRoute(
            locationRepository = locations,
            authRepository = auth,
            notificationRepository = emptyInbox,
            onSignedOut = { signOutEvents++ },
            onStillSignedIn = { stillSignedInEvents++ },
        )
      }
    }
    composeRule.runOnIdle { assertEquals(1, stillSignedInEvents) }

    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    composeRule.waitUntil { locations.stopAllSharingCalls == 1 }
    composeRule.runOnIdle { assertEquals(1, stillSignedInEvents) }

    composeRule.runOnIdle { removal.complete(Unit) }
    composeRule.waitUntil { stillSignedInEvents == 2 }
    assertEquals(1, auth.signOutCalls)

    auth.signOutFailure = null
    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    composeRule.waitUntil { signOutEvents == 1 }
    composeRule.runOnIdle { assertEquals(2, stillSignedInEvents) }
  }
}
