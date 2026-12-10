// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.members

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.FakeTripDeletionService
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripMember
import com.swent.roamigo.model.trip.TripMemberRole
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.model.trip.inviting.FakeTripInvitationService
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripMembersRouteTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun returningToMembersAutomaticallyRefreshesMembership() {
    val now = Timestamp.now()
    val trip =
        Trip(
            uid = "trip",
            name = "Lisbon",
            description = null,
            destinations = emptyList(),
            startDate = now,
            endDate = now,
            flexibleDates = false,
            travelMode = TravelMode.GROUP,
            travelerCount = 2,
            ownerId = "alex",
            memberIds = listOf("alex"),
            status = TripStatus.PLANNED,
            createdAt = now,
        )

    var snapshot = listOf(TripMember("alex", TripMemberRole.OWNER, now))
    var reads = 0

    val repository =
        object : TripRepository by FakeTripRepository(trips = listOf(trip)) {
          override suspend fun getMembersForTrip(tripId: String): List<TripMember> {
            reads++
            return snapshot
          }
        }

    val users =
        FakeUserRepository(
            User("alex", "Alex", null),
            listOf(User("sam", "Sam", null)),
        )
    val invitations = FakeTripInvitationService()
    val deletion = FakeTripDeletionService()

    lateinit var navController: NavHostController

    rule.setContent {
      navController = rememberNavController()

      RoamigoTheme {
        NavHost(
            navController = navController,
            startDestination = "members",
        ) {
          composable("members") {
            TripMembersRoute(
                tripId = "trip",
                currentUserId = "alex",
                tripRepository = repository,
                userRepository = users,
                invitationService = invitations,
                onBack = {},
                onInviteClick = { navController.navigate("invite") },
                deletionService = deletion,
                onTripDeleted = {},
            )
          }
          composable("invite") { Text("Invite friends") }
        }
      }
    }

    fun waitForRoute(route: String) {
      rule.waitUntil(5_000) {
        rule.runOnUiThread {
          navController.currentDestination?.route == route &&
              navController.currentBackStackEntry?.lifecycle?.currentState ==
                  Lifecycle.State.RESUMED
        }
      }
    }

    val alexTag = C.Tag.trip_members_row_prefix + "alex"
    val samTag = C.Tag.trip_members_row_prefix + "sam"

    waitForRoute("members")

    rule.waitUntil(5_000) { rule.onAllNodesWithTag(alexTag).fetchSemanticsNodes().isNotEmpty() }

    rule.onNodeWithTag(alexTag).assertIsDisplayed()
    rule.onNodeWithTag(samTag).assertDoesNotExist()

    val originalEntry = rule.runOnUiThread {
      assertEquals(1, reads)
      navController.getBackStackEntry("members")
    }

    rule.onNodeWithTag(C.Tag.trip_members_invite).performClick()
    waitForRoute("invite")

    // Simulate another user joining while Members is not visible.
    rule.runOnUiThread {
      snapshot = snapshot + TripMember("sam", TripMemberRole.EDITOR, now)
      assertEquals(1, reads)
      check(navController.popBackStack())
    }

    waitForRoute("members")

    rule.waitUntil(5_000) { rule.onAllNodesWithTag(samTag).fetchSemanticsNodes().isNotEmpty() }

    rule.onNodeWithTag(alexTag).assertIsDisplayed()
    rule.onNodeWithTag(samTag).assertIsDisplayed()

    rule.runOnIdle {
      assertSame(
          originalEntry,
          navController.getBackStackEntry("members"),
      )
      assertEquals(2, reads)
    }
  }
}
