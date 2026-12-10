// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.firestore.Source
import com.swent.roamigo.EmulatorMember
import com.swent.roamigo.emulatorCall
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthRepositoryFirebase
import com.swent.roamigo.model.destination.FakeDestinationRepository
import com.swent.roamigo.model.notification.NotificationRepositoryFirestore
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.navigation.Route
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.waitFor
import com.swent.roamigo.waitUntilGone
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Direct invitations through real callable functions, rules and two isolated Auth sessions. */
@RunWith(AndroidJUnit4::class)
class DirectInvitationEndToEndTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private lateinit var owner: EmulatorMember
  private lateinit var recipient: EmulatorMember
  private lateinit var navController: NavHostController
  private val tripId = "direct-e2e-${UUID.randomUUID()}"
  private val tripName = "Lisbon direct invitation"

  @Before
  fun setUp(): Unit = runBlocking {
    withTimeout(60_000) {
      owner = EmulatorMember.signIn(rule.activity, "direct-owner", "Alex")
      recipient = EmulatorMember.signIn(rule.activity, "direct-recipient", "Mia")
      val request = owner.friends.sendFriendRequest(recipient.uid)
      recipient.friends.acceptFriendRequest(owner.uid, request.uid)
      val start = Instant.now().plus(1, ChronoUnit.DAYS)
      owner.trips.createTrip(
          tripId,
          TripDraft(
              name = tripName,
              destinations = listOf(TripLocation(38.7223, -9.1393, "Lisbon", "PT")),
              startDate = start,
              endDate = start.plus(3, ChronoUnit.DAYS),
              flexibleDates = false,
              travelMode = TravelMode.SOLO,
              travelerCount = 1,
          ),
      )
    }
  }

  @After
  fun tearDown() {
    try {
      if (::recipient.isInitialized) recipient.close()
    } finally {
      if (::owner.isInitialized) owner.close()
    }
  }

  @Test
  fun acceptingFromNotificationJoinsExactlyOnceAndRefreshesTrips() {
    val key = send()
    val notification = hasTestTag(C.Tag.notifications_row_prefix + notificationId(key))
    launchAs(recipient)
    openProfile()
    rule.onNodeWithTag(C.Tag.profile_notifications_row).performScrollTo().performClick()
    waitForRoute(Route.NOTIFICATIONS)
    rule.waitFor(notification)
    rule.onNode(notification).performClick()
    waitForRoute(Route.INCOMING_INVITATIONS)
    assertMembership(false)
    respond(key, accept = true)
    waitForRoute(Route.TRIP_DETAILS)
    rule.waitFor(hasText(tripName))
    assertMembership(true)
    assertTrue(emulatorCall { recipient.invitations.listIncomingInvitations() }.isEmpty())
    assertTrue(emulatorCall { owner.invitations.listSentInvitations(tripId) }.isEmpty())
    assertEquals(tripId, emulatorCall { recipient.invitations.acceptDirectInvitation(key) })
    assertMembership(true)
    back()
    waitForRoute(Route.TRIPS)
    rule.waitFor(hasTestTag(C.Tag.trips_main_trip_card))
    rule.waitFor(hasText(tripName))
  }

  @Test
  fun decliningFromProfileDoesNotJoin() {
    val key = send()
    launchAs(recipient)
    openIncoming()
    respond(key, accept = false)
    rule.waitFor(hasText("You have no pending trip invitations."))
    assertMembership(false)
    assertTrue(emulatorCall { recipient.invitations.listIncomingInvitations() }.isEmpty())
    assertTrue(emulatorCall { owner.invitations.listSentInvitations(tripId) }.isEmpty())
    assertEquals(null, emulatorCall { recipient.trips.getCurrentTrip(tripId) })
  }

  @Test
  fun revokingWhileRecipientSeesTheInvitationPreventsAcceptance() {
    val key = send()
    launchAs(recipient)
    openIncoming()
    val tag = C.Tag.incoming_invites_accept_prefix + key.invitationId
    rule.waitFor(hasTestTag(tag))
    emulatorCall { owner.invitations.revokeDirectInvitation(key) }
    // The row is stale: the callable, not the UI, must reject the action.
    respond(key, accept = true)
    rule.waitFor(hasText("You have no pending trip invitations."))
    assertMembership(false)
    assertEquals(null, emulatorCall { recipient.trips.getCurrentTrip(tripId) })
    assertTrue(emulatorCall { owner.invitations.listSentInvitations(tripId) }.isEmpty())
  }

  @Test
  fun organiserSendsFromMembersAndRefreshShowsAcceptedMember() {
    launchAs(owner)
    // Set up the Members destination directly; the send and refresh actions use the real UI.
    rule.runOnUiThread { navController.navigate(Route.members(tripId)) }
    waitForRoute(Route.MEMBERS)
    val row = C.Tag.trip_members_row_prefix + recipient.uid
    rule.waitFor(hasTestTag(C.Tag.trip_members_row_prefix + owner.uid))
    rule.onNodeWithTag(row).assertDoesNotExist()
    rule.onNodeWithTag(C.Tag.trip_members_invite).performClick()
    rule.waitFor(hasTestTag(C.Tag.invite_friends_tab))
    rule.onNodeWithTag(C.Tag.invite_friends_tab).performClick()
    val sendTag = C.Tag.invite_friend_send_prefix + recipient.uid
    rule.waitFor(hasTestTag(sendTag))
    rule.onNodeWithTag(sendTag).performClick()
    rule.waitFor(hasTestTag(C.Tag.invite_friend_revoke_prefix + recipient.uid))
    val key = emulatorCall { recipient.invitations.listIncomingInvitations().single().key }
    assertMembership(false)
    assertEquals(tripId, emulatorCall { recipient.invitations.acceptDirectInvitation(key) })
    assertMembership(true)
    // ModalBottomSheet owns a dialog window; dispatch Back to that window, not the Activity.
    Espresso.pressBack()
    rule.waitUntilGone(hasTestTag(C.Tag.invite_sheet))
    waitForRoute(Route.MEMBERS)
    rule
        .onNodeWithTag(C.Tag.trip_members_list)
        .performScrollToNode(hasTestTag(C.Tag.trip_members_refresh))
    rule.onNodeWithTag(C.Tag.trip_members_refresh).performClick()
    rule.waitFor(hasTestTag(row))
    rule.onNodeWithTag(row).assertIsDisplayed()
    rule.waitFor(hasText(recipient.displayName) and hasAnyAncestor(hasTestTag(row)))
  }

  private fun send(): DirectInvitationKey = emulatorCall {
    owner.invitations.sendDirectInvitation(tripId, recipient.uid).key
  }

  // The send callable commits the invitation and its inbox entry in the same transaction.
  private fun notificationId(key: DirectInvitationKey): String = emulatorCall {
    val matches =
        recipient.db
            .collection("users")
            .document(recipient.uid)
            .collection("notifications")
            .whereEqualTo("requestId", key.requestId)
            .get(Source.SERVER)
            .await()
            .documents
            .filter {
              it.getString("type") == "TRIP_INVITATION_RECEIVED" &&
                  it.getString("invitationId") == key.invitationId
            }
    assertEquals(
        "Expected one inbox entry for the sent invitation. Rebuild Functions before starting the emulators.",
        1,
        matches.size,
    )
    matches.single().id
  }

  private fun launchAs(member: EmulatorMember) {
    rule.setContent {
      navController = rememberNavController()
      RoamigoTheme {
        TestRoamigoApp(
            friendRepository = member.friends,
            voteRepository = VoteRepositoryFirestore(member.db),
            destinationRepository = FakeDestinationRepository(),
            tripRepository = member.trips,
            authRepository = AuthRepositoryFirebase(member.auth),
            userRepository = member.users,
            invitationService = member.invitations,
            notificationRepository = NotificationRepositoryFirestore(member.db, member.auth),
            navController = navController,
        )
      }
    }
    waitForRoute(Route.TRIPS)
    rule.waitFor(hasTestTag(C.Tag.trips_profile_avatar))
  }

  private fun openProfile() {
    rule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    waitForRoute(Route.PROFILE)
  }

  private fun openIncoming() {
    openProfile()
    rule.onNodeWithTag(C.Tag.incoming_invites_profile).performScrollTo()
    rule
        .onNode(hasAnyAncestor(hasTestTag(C.Tag.incoming_invites_profile)) and hasText("View"))
        .performClick()
    waitForRoute(Route.INCOMING_INVITATIONS)
  }

  private fun respond(key: DirectInvitationKey, accept: Boolean) {
    val prefix =
        if (accept) C.Tag.incoming_invites_accept_prefix else C.Tag.incoming_invites_decline_prefix
    val tag = prefix + key.invitationId
    rule.waitFor(hasTestTag(C.Tag.incoming_invites_row_prefix + key.invitationId))
    rule.onNodeWithTag(C.Tag.incoming_invites_list).performScrollToNode(hasTestTag(tag))
    rule.onNodeWithTag(tag).performClick()
  }

  private fun waitForRoute(route: String) {
    rule.waitUntil(30_000) {
      rule.runOnUiThread {
        ::navController.isInitialized &&
            navController.currentDestination?.route == route &&
            navController.currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED
      }
    }
  }

  private fun back() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

  /** Both representations must agree, without reading cached or locally pending membership. */
  private fun assertMembership(joined: Boolean) = emulatorCall {
    val expected = if (joined) setOf(owner.uid, recipient.uid) else setOf(owner.uid)
    val trip = requireNotNull(owner.trips.getCurrentTrip(tripId))
    val documents =
        owner.db
            .collection("trips")
            .document(tripId)
            .collection("members")
            .get(Source.SERVER)
            .await()
            .documents
    assertEquals(expected, trip.memberIds.toSet())
    assertEquals(expected.size, trip.memberIds.size)
    assertEquals(expected, documents.map { requireNotNull(it.getString("userId")) }.toSet())
    assertEquals(expected.size, documents.size)
    assertTrue(documents.none { it.metadata.hasPendingWrites() })
  }
}
