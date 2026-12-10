// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.destination.sampleDestinationRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.notification.FakeNotificationRepository
import com.swent.roamigo.model.notification.Notification
import com.swent.roamigo.model.notification.NotificationEvent
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.FakeTripInvitationService
import com.swent.roamigo.model.trip.inviting.IncomingTripInvitation
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.navigation.Route
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS-w800dp-h1600dp")
class RoamigoAppIncomingInvitationsTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  private val auth =
      FakeAuthRepository(
          AuthenticatedUser("alex", "Alex", null, null),
          initiallySignedIn = true,
      )

  private val invitation =
      IncomingTripInvitation(
          key = DirectInvitationKey("invite", "generation-1"),
          tripId = "lisbon",
          tripName = "Lisbon",
          inviterUserId = "alice",
          inviterName = "Alice",
          expiresAt = Instant.parse("2100-01-01T00:00:00Z"),
      )

  private val service = FakeTripInvitationService().apply { incomingInvitations += invitation }

  private val notifications = FakeNotificationRepository()

  private lateinit var navController: NavHostController

  private fun start(
      invitationService: TripInvitationService = service,
      tripRepository: TripRepository = FakeTripRepository(),
  ) {
    rule.setContent {
      navController = rememberNavController()
      RoamigoTheme {
        TestRoamigoApp(
            voteRepository = InMemoryVoteRepository(),
            friendRepository = FakeFriendRepository("alex"),
            destinationRepository = sampleDestinationRepository(),
            authRepository = auth,
            invitationService = invitationService,
            tripRepository = tripRepository,
            notificationRepository = notifications,
            navController = navController,
        )
      }
    }
  }

  private fun openFromProfile(expectInvitation: Boolean = true) {
    rule.waitUntil {
      rule.onAllNodesWithTag(C.Tag.trips_profile_avatar).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    rule.waitUntil(5_000) {
      rule.runOnUiThread {
        navController.currentDestination?.route == Route.PROFILE &&
            navController.currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED
      }
    }
    rule.onNodeWithTag(C.Tag.incoming_invites_profile).performScrollTo()

    rule.onNodeWithText("Trip invitations").assertIsDisplayed()

    rule
        .onNode(
            hasAnyAncestor(hasTestTag(C.Tag.incoming_invites_profile)) and
                androidx.compose.ui.test.hasText("View")
        )
        .performClick()

    if (!expectInvitation) {
      rule.waitUntil {
        rule.onAllNodesWithTag(C.Tag.incoming_invites_screen).fetchSemanticsNodes().isNotEmpty()
      }
      return
    }
    rule.waitUntil {
      rule
          .onAllNodesWithTag(C.Tag.incoming_invites_accept_prefix + invitation.key.invitationId)
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
  }

  @Test
  fun acceptanceFinishingAfterBackRefreshesTripsWithoutUnexpectedNavigation() {
    interruptedAcceptance(loseResponse = false)
  }

  @Test
  fun uncertainAcceptanceSurvivesBackAndCanBeRetriedFromNewDestination() {
    interruptedAcceptance(loseResponse = true)
  }

  private fun interruptedAcceptance(loseResponse: Boolean) {
    val trips = FakeTripRepository(currentUserId = "alex")
    val started = CompletableDeferred<Unit>()
    val commit = CompletableDeferred<Unit>()
    val attempts = mutableListOf<DirectInvitationKey>()
    val delayedService =
        object : TripInvitationService by service {
          override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
            attempts += key
            // The real callable is idempotent for this exact accepted generation.
            if (attempts.size > 1) {
              check(key == invitation.key)
              return invitation.tripId
            }
            started.complete(Unit)
            commit.await()
            val id = service.acceptDirectInvitation(key)
            val start = Instant.now().plus(1, ChronoUnit.DAYS)
            trips.createTrip(
                id,
                TripDraft(
                    name = invitation.tripName,
                    destinations = listOf(TripLocation(38.7223, -9.1393, "Lisbon", "PT")),
                    startDate = start,
                    endDate = start.plus(3, ChronoUnit.DAYS),
                    flexibleDates = false,
                    travelMode = TravelMode.GROUP,
                    travelerCount = 2,
                ),
            )
            if (loseResponse) throw java.io.IOException("response lost after commit")
            return id
          }
        }
    start(delayedService, trips)
    openFromProfile()
    val tag = C.Tag.incoming_invites_accept_prefix + invitation.key.invitationId
    rule.onNodeWithTag(C.Tag.incoming_invites_list).performScrollToNode(hasTestTag(tag))
    rule.onNodeWithTag(tag).performClick()
    rule.waitUntil(5_000) { started.isCompleted }
    backTo(Route.PROFILE)
    backTo(Route.TRIPS)
    rule.onNodeWithTag(C.Tag.trips_main_trip_card).assertDoesNotExist()
    commit.complete(Unit)
    rule.waitUntil(5_000) {
      rule.onAllNodesWithTag(C.Tag.trips_main_trip_card).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithText(invitation.tripName).assertIsDisplayed()
    rule.runOnIdle { assertEquals(Route.TRIPS, navController.currentDestination?.route) }
    openFromProfile(expectInvitation = false)
    rule.runOnIdle {
      assertEquals(Route.INCOMING_INVITATIONS, navController.currentDestination?.route)
      assertEquals(listOf(invitation.key), service.directAccepted)
    }
    if (loseResponse) {
      rule
          .onNodeWithTag(C.Tag.incoming_invites_list)
          .performScrollToNode(hasTestTag(C.Tag.incoming_invites_retry))
      rule.onNodeWithTag(C.Tag.incoming_invites_retry).performClick()
      rule.waitUntil(5_000) {
        rule.runOnUiThread { navController.currentDestination?.route == Route.TRIP_DETAILS }
      }
      rule.runOnIdle { assertEquals(listOf(invitation.key, invitation.key), attempts) }
    } else {
      rule.onNodeWithText("You have no pending trip invitations.").assertIsDisplayed()
      rule.runOnIdle { assertEquals(listOf(invitation.key), attempts) }
    }
  }

  private fun backTo(route: String) {
    rule.waitUntil(5_000) {
      rule.runOnUiThread {
        navController.currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED
      }
    }
    rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
    rule.waitUntil(5_000) {
      rule.runOnUiThread {
        navController.currentDestination?.route == route &&
            navController.currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED
      }
    }
  }

  @Test
  fun incomingDestinationWithoutTripsRedirectsSafely() {
    start()
    rule.waitUntil(5_000) {
      rule.runOnUiThread { navController.currentDestination?.route == Route.TRIPS }
    }
    rule.runOnUiThread {
      navController.navigate(Route.INCOMING_INVITATIONS) {
        popUpTo(Route.TRIPS) { inclusive = true }
      }
    }
    rule.waitUntil(5_000) {
      rule.runOnUiThread { navController.currentDestination?.route == Route.TRIPS }
    }
    rule.onNodeWithTag(C.Tag.incoming_invites_screen).assertDoesNotExist()
    rule.runOnIdle {
      assertTrue(service.directAccepted.isEmpty())
      assertTrue(service.directDeclined.isEmpty())
      assertTrue(
          navController.currentBackStack.value.none {
            it.destination.route == Route.INCOMING_INVITATIONS
          }
      )
    }
  }

  @Test
  fun incomingDestinationLoadsAndDeclinesWithoutJoining() {
    start()
    openFromProfile()

    val tag = C.Tag.incoming_invites_decline_prefix + invitation.key.invitationId

    rule.onNodeWithTag(C.Tag.incoming_invites_list).performScrollToNode(hasTestTag(tag))
    rule.onNodeWithTag(tag).performClick()

    rule.waitUntil { service.directDeclined.size == 1 }

    rule.onNodeWithText("Invitation declined.").assertIsDisplayed()

    rule.onNodeWithText("You have no pending trip invitations.").assertIsDisplayed()

    rule.onNodeWithTag(tag).assertDoesNotExist()

    rule.runOnIdle {
      assertEquals(listOf(invitation.key), service.directDeclined)
      assertEquals(emptyList<DirectInvitationKey>(), service.directAccepted)
      assertEquals(Route.INCOMING_INVITATIONS, navController.currentDestination?.route)
      assertTrue(service.incomingInvitations.isEmpty())
    }
  }

  @Test
  fun acceptingInvitationOpensJoinedTripAndRequestsTripsRefresh() {
    start()
    openFromProfile()

    val tag = C.Tag.incoming_invites_accept_prefix + invitation.key.invitationId

    rule.onNodeWithTag(C.Tag.incoming_invites_list).performScrollToNode(hasTestTag(tag))
    rule.onNodeWithTag(tag).performClick()

    rule.waitUntil(5_000) {
      rule.runOnUiThread { navController.currentDestination?.route == Route.TRIP_DETAILS }
    }

    rule.runOnIdle {
      assertEquals(listOf(invitation.key), service.directAccepted)
      assertTrue(service.directDeclined.isEmpty())
      assertTrue(service.incomingInvitations.isEmpty())

      assertEquals(
          invitation.tripId,
          navController.currentBackStackEntry?.arguments?.getString("tripId"),
      )

      assertEquals(
          true,
          navController
              .getBackStackEntry(Route.TRIPS)
              .savedStateHandle
              .get<Boolean>("trip_created"),
      )

      val remaining = navController.currentBackStack.value.map { it.destination.route }

      assertTrue(Route.INCOMING_INVITATIONS !in remaining)
      assertTrue(Route.PROFILE !in remaining)
    }

    rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

    rule.waitUntil(5_000) {
      rule.runOnUiThread { navController.currentDestination?.route == Route.TRIPS }
    }
  }

  @Test
  fun changingAccountClosesIncomingDestination() {
    start()
    openFromProfile()

    rule.runOnIdle { auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null)) }

    rule.waitUntil { navController.currentDestination?.route == Route.AUTHENTICATION }

    rule.onNodeWithTag(C.Tag.incoming_invites_screen).assertDoesNotExist()

    assertEquals(emptyList<DirectInvitationKey>(), service.directAccepted)
    assertEquals(emptyList<DirectInvitationKey>(), service.directDeclined)
  }

  @Test
  fun invitationNotificationOpensIncomingInvitationsAndBackReturnsToInbox() {
    val notification =
        Notification(
            uid = "notification-1",
            recipientUserId = "alex",
            event =
                NotificationEvent.TripInvitationReceived(
                    invitation.key.invitationId,
                    invitation.key.requestId,
                    invitation.inviterUserId,
                    invitation.tripName,
                    invitation.inviterName,
                ),
            createdAt = Instant.now(),
            isRead = false,
        )

    notifications.entries.value = listOf(notification)

    start()

    rule.waitUntil {
      rule.onAllNodesWithTag(C.Tag.trips_profile_avatar).fetchSemanticsNodes().isNotEmpty()
    }

    rule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()

    rule.onNodeWithTag(C.Tag.profile_notifications_row).performScrollTo().performClick()

    val tag = C.Tag.notifications_row_prefix + notification.uid

    rule.waitUntil { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    rule.onNodeWithTag(tag).performClick()

    rule.onNodeWithTag(C.Tag.incoming_invites_screen).assertIsDisplayed()

    rule.onNodeWithText("Lisbon").assertIsDisplayed()

    rule.runOnIdle {
      assertEquals(
          Route.INCOMING_INVITATIONS,
          navController.currentDestination?.route,
      )
      assertTrue(notifications.writes.isEmpty())
      assertTrue(service.directAccepted.isEmpty())
      assertTrue(service.directDeclined.isEmpty())
    }

    rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

    rule.waitUntil {
      rule.runOnUiThread { navController.currentDestination?.route == Route.NOTIFICATIONS }
    }

    rule.onNodeWithTag(C.Tag.notifications_screen).assertIsDisplayed()
  }
}
