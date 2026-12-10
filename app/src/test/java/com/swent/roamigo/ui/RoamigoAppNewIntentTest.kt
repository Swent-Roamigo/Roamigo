// AI assistance was used for implementation support.
package com.swent.roamigo.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.credentials.CustomCredential
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.authentication.FakeCredentialManager
import com.swent.roamigo.model.destination.sampleDestinationRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.trip.inviting.FakeTripInvitationService
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.navigation.Route
import com.swent.roamigo.ui.theme.RoamigoTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * MainActivity is singleTop, so an invitation link opened while the app is running reaches the
 * activity as a new intent, not as a new activity. The app has to follow it by itself.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1600dp")
class RoamigoAppNewIntentTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

  private val token = "AbCdEfGh_ijkLMNo-pQrSt"
  private val service = FakeTripInvitationService()
  private lateinit var navController: NavHostController

  private fun signedInAuth() =
      FakeAuthRepository(AuthenticatedUser("alex", "Alex", null, null), initiallySignedIn = true)

  private fun start(
      auth: FakeAuthRepository = signedInAuth(),
      locations: FakeLocationRepository = FakeLocationRepository(),
      pendingClear: CompletableDeferred<Unit>? = null,
      clearFailure: Exception? = null,
  ) {
    // Without it, clearing credentials during sign-out does not finish under Robolectric, so the
    // app never reaches Authentication.
    val credentialManager = FakeCredentialManager(composeRule.activity)
    credentialManager.pendingClear = pendingClear
    credentialManager.clearFailure = clearFailure
    composeRule.setContent {
      navController = rememberNavController()
      RoamigoTheme {
        TestRoamigoApp(
            voteRepository = InMemoryVoteRepository(),
            destinationRepository = sampleDestinationRepository(),
            friendRepository = FakeFriendRepository("alex"),
            authRepository = auth,
            navController = navController,
            locationRepository = locations,
            invitationService = service,
            credentialManager = credentialManager,
        )
      }
    }
  }

  private fun deliverNewIntent(link: String, newTask: Boolean = false) {
    val intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(link)).apply {
          if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    composeRule.runOnUiThread {
      // Activity.onNewIntent is protected, and the activity is only reachable through the rule.
      val method =
          ComponentActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java)
      method.isAccessible = true
      method.invoke(composeRule.activity, intent)
    }
  }

  private fun route() = composeRule.runOnUiThread { navController.currentDestination?.route }

  private fun waitForTag(tag: String) {
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
  }

  private fun openProfile() {
    waitForTag(C.Tag.trips_profile_avatar)
    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    composeRule.waitUntil(5_000) { route() == Route.PROFILE }
  }

  @Test
  fun aLinkOpenedWhileTheAppIsRunningOpensTheJoinScreen() {
    start()
    composeRule.waitUntil(5_000) { route() == Route.TRIPS }

    deliverNewIntent("roamigo://invite/$token")

    composeRule.waitUntil(5_000) { route() == Route.JOIN }
    composeRule.waitUntil(5_000) { service.previewed == listOf(token) }
  }

  @Test
  fun aLinkFromAnotherAppOpensOnTopOfTheCurrentScreenAndKeepsTheBackStack() {
    start()
    composeRule.waitUntil(5_000) { route() == Route.TRIPS }
    composeRule.runOnUiThread { navController.navigate(Route.NEW_TRIP) }
    composeRule.waitUntil(5_000) { route() == Route.NEW_TRIP }

    // A link tapped in WhatsApp or Gmail comes with a task of its own, which makes handleDeepLink
    // rebuild the back stack from the start destination and lose the form.
    deliverNewIntent("roamigo://invite/$token", newTask = true)

    composeRule.waitUntil(5_000) { route() == Route.JOIN }
    val stack = composeRule.runOnUiThread {
      navController.currentBackStack.value.map { it.destination.route }
    }
    assertTrue(stack.toString(), Route.NEW_TRIP in stack && Route.TRIPS in stack)
    composeRule.runOnUiThread { navController.popBackStack() }
    composeRule.waitUntil(5_000) { route() == Route.NEW_TRIP }
  }

  @Test
  fun aTruncatedLinkOpenedWhileRunningOpensTheJoinScreenLikeOneThatStartsTheApp() {
    start()
    composeRule.waitUntil(5_000) { route() == Route.TRIPS }

    deliverNewIntent("roamigo://invite/abc")

    composeRule.waitUntil(5_000) { route() == Route.JOIN }
    composeRule.waitUntil(5_000) { service.previewed == listOf("abc") }
  }

  @Test
  fun anIntentThatIsNotAnInvitationChangesNothing() {
    start()
    composeRule.waitUntil(5_000) { route() == Route.TRIPS }

    deliverNewIntent("https://example.com/invite/$token")
    composeRule.waitForIdle()

    assertEquals(Route.TRIPS, route())
    assertEquals(emptyList<String>(), service.previewed)
  }

  private fun signOutFromProfile() {
    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
  }

  private fun signInAgain(auth: FakeAuthRepository) {
    // Mirrors the onSignedIn callback passed to AuthenticationRoute in RoamigoApp.kt: navigate to
    // Permissions, popping Authentication. If sign-in stops going through Permissions, update this
    // helper, or these tests will no longer notice that the pending token isn't consumed.
    runBlocking { auth.signInWithGoogle(CustomCredential("test", Bundle())) }
    composeRule.runOnUiThread {
      navController.navigate(Route.PERMISSIONS) {
        popUpTo(Route.AUTHENTICATION) { inclusive = true }
      }
    }
    waitForTag(C.Tag.permissions_continue)
    composeRule.onNodeWithTag(C.Tag.permissions_continue).performClick()
  }

  private fun signInAgainAndExpectTheInvitation(auth: FakeAuthRepository) {
    assertEquals(emptyList<String>(), service.previewed)
    signInAgain(auth)
    composeRule.waitUntil(5_000) { route() == Route.JOIN }
    composeRule.waitUntil(5_000) { service.previewed == listOf(token) }
  }

  @Test
  fun aLinkReceivedWhileSigningOutIsKeptUntilTheUserSignsInAgain() {
    val auth = signedInAuth()
    val locations = FakeLocationRepository()
    val removal = CompletableDeferred<Unit>()
    locations.stopAllSharingGate = removal
    start(auth, locations)
    openProfile()
    signOutFromProfile()
    composeRule.waitUntil(5_000) { locations.stopAllSharingCalls == 1 }

    deliverNewIntent("roamigo://invite/$token")
    composeRule.waitForIdle()

    assertEquals(Route.PROFILE, route())
    composeRule.onNodeWithTag(C.Tag.profile_signing_out_progress).assertIsDisplayed()
    assertEquals(emptyList<String>(), service.previewed)

    removal.complete(Unit)
    composeRule.waitUntil(5_000) { route() == Route.AUTHENTICATION }
    assertNull(auth.getCurrentUser())
    signInAgainAndExpectTheInvitation(auth)
  }

  @Test
  fun aLinkReceivedAfterTheAuthSignOutButBeforeCredentialsAreClearedIsKeptUntilTheNextSignIn() {
    val auth = signedInAuth()
    val clearing = CompletableDeferred<Unit>()
    start(auth, pendingClear = clearing)
    openProfile()
    signOutFromProfile()
    // No user is signed in any more, but the sign-out is still clearing the credentials.
    composeRule.waitUntil(5_000) { auth.getCurrentUser() == null }

    deliverNewIntent("roamigo://invite/$token")
    composeRule.waitForIdle()

    assertEquals(Route.PROFILE, route())
    composeRule.onNodeWithTag(C.Tag.profile_signing_out_progress).assertIsDisplayed()
    assertEquals(emptyList<String>(), service.previewed)

    clearing.complete(Unit)
    composeRule.waitUntil(5_000) { route() == Route.AUTHENTICATION }
    signInAgainAndExpectTheInvitation(auth)
  }

  @Test
  fun aLinkReceivedOnProfileWhileNotSigningOutOpensTheJoinScreen() {
    start()
    openProfile()

    deliverNewIntent("roamigo://invite/$token")

    composeRule.waitUntil(5_000) { route() == Route.JOIN }
    composeRule.waitUntil(5_000) { service.previewed == listOf(token) }
  }

  @Test
  fun aLinkReceivedDuringAFailedSignOutOpensForTheAccountStillSignedIn() {
    val auth = signedInAuth()
    auth.signOutFailure = IllegalStateException("offline")
    val locations = FakeLocationRepository()
    val removal = CompletableDeferred<Unit>()
    locations.stopAllSharingGate = removal
    start(auth, locations)
    openProfile()
    signOutFromProfile()
    composeRule.waitUntil(5_000) { locations.stopAllSharingCalls == 1 }

    deliverNewIntent("roamigo://invite/$token")
    composeRule.waitForIdle()
    assertEquals(emptyList<String>(), service.previewed)

    removal.complete(Unit)
    composeRule.waitUntil(5_000) { route() == Route.JOIN }
    composeRule.waitUntil(5_000) { service.previewed == listOf(token) }
    assertEquals(1, auth.signOutCalls)
    assertEquals("alex", auth.getCurrentUser()?.uid)

    // The invitation was consumed, so the next sign-in, possibly by another account, ignores it.
    auth.signOutFailure = null
    composeRule.runOnUiThread { navController.popBackStack() }
    composeRule.waitUntil(5_000) { route() == Route.PROFILE }
    signOutFromProfile()
    composeRule.waitUntil(5_000) { route() == Route.AUTHENTICATION }
    signInAgain(auth)
    composeRule.waitUntil(5_000) { route() == Route.TRIPS }
    composeRule.waitForIdle()
    assertEquals(Route.TRIPS, route())
    assertEquals(listOf(token), service.previewed)
  }

  @Test
  fun aLinkReceivedDuringASignOutThatFailsAfterSigningOutIsDropped() {
    val auth = signedInAuth()
    val clearing = CompletableDeferred<Unit>()
    start(
        auth,
        pendingClear = clearing,
        clearFailure = IllegalStateException("credential provider unavailable"),
    )
    openProfile()
    signOutFromProfile()
    composeRule.waitUntil(5_000) { auth.getCurrentUser() == null }

    deliverNewIntent("roamigo://invite/$token")
    composeRule.waitForIdle()
    assertEquals(emptyList<String>(), service.previewed)

    // The sign-out reports a failure although no user is signed in any more.
    clearing.complete(Unit)
    composeRule.waitUntil(5_000) {
      composeRule
          .onAllNodesWithTag(C.Tag.profile_signing_out_progress)
          .fetchSemanticsNodes()
          .isEmpty()
    }
    composeRule.waitForIdle()
    assertEquals(Route.PROFILE, route())
    assertNull(auth.getCurrentUser())
    assertEquals(emptyList<String>(), service.previewed)

    // Dropped rather than kept, so whoever signs in next does not receive it.
    composeRule.runOnUiThread {
      navController.navigate(Route.AUTHENTICATION) { popUpTo(navController.graph.id) }
    }
    composeRule.waitUntil(5_000) { route() == Route.AUTHENTICATION }
    signInAgain(auth)
    composeRule.waitUntil(5_000) { route() == Route.TRIPS }
    composeRule.waitForIdle()
    assertEquals(Route.TRIPS, route())
    assertEquals(emptyList<String>(), service.previewed)
  }
}
