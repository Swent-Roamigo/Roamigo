// AI assistance was used for implementation support.
package com.swent.roamigo.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.destination.sampleDestinationRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.trip.FakeTripDeletionService
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripMember
import com.swent.roamigo.model.trip.TripMemberRole
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.navigation.Route
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Deleting a trip from its Members screen leaves the trip for Trips home, which no longer shows it.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1600dp")
class RoamigoAppTripDeletionTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

  private val now = Instant.now()
  private lateinit var navController: NavHostController

  private fun timestamp(instant: Instant) = Timestamp(instant.epochSecond, 0)

  private val trip =
      Trip(
          uid = "main-trip",
          name = "Lisbon",
          description = null,
          destinations = listOf(TripLocation(38.72, -9.14, "Lisbon")),
          startDate = timestamp(now.minusSeconds(86_400)),
          endDate = timestamp(now.plusSeconds(3 * 86_400)),
          flexibleDates = false,
          travelMode = TravelMode.GROUP,
          travelerCount = 2,
          ownerId = "alex",
          memberIds = listOf("alex"),
          status = TripStatus.ACTIVE,
          createdAt = timestamp(now),
      )

  private val trips =
      FakeTripRepository(
          trips = listOf(trip),
          membersByTripId =
              mapOf(trip.uid to listOf(TripMember("alex", TripMemberRole.OWNER, trip.createdAt))),
      )
  private val deletion = FakeTripDeletionService(onDeleted = trips::removeTrip)

  @Test
  fun deletingTheTripReturnsToTripsHomeWhichNoLongerShowsIt() {
    composeRule.setContent {
      navController = rememberNavController()
      RoamigoTheme {
        TestRoamigoApp(
            voteRepository = InMemoryVoteRepository(),
            tripRepository = trips,
            destinationRepository = sampleDestinationRepository(),
            authRepository =
                FakeAuthRepository(
                    AuthenticatedUser("alex", "Alex", null, null),
                    initiallySignedIn = true,
                ),
            friendRepository = FakeFriendRepository("alex", FakeFriendRepository.Store()),
            navController = navController,
            locationRepository = FakeLocationRepository(),
            tripDeletionService = deletion,
        )
      }
    }
    composeRule.waitUntil(5_000) { mainTripCardShown() }
    composeRule.runOnUiThread {
      navController.navigate(Route.tripDetails(trip.uid))
      navController.navigate(Route.members(trip.uid))
    }
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag(C.Tag.trip_members_delete).fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.onNodeWithTag(C.Tag.trip_members_delete).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_delete_confirm).performClick()

    composeRule.waitUntil(5_000) { navController.currentDestination?.route == Route.TRIPS }
    assertEquals(listOf(trip.uid), deletion.deleted)
    composeRule.runOnIdle {
      val routes = navController.currentBackStack.value.mapNotNull { it.destination.route }
      assertTrue(routes.none { it == Route.TRIP_DETAILS || it == Route.MEMBERS })
    }
    composeRule.waitUntil(5_000) { !mainTripCardShown() }
  }

  private fun mainTripCardShown() =
      composeRule.onAllNodesWithTag(C.Tag.trips_main_trip_card).fetchSemanticsNodes().isNotEmpty()
}
