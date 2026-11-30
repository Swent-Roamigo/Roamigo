// AI assistance was used for implementation support.
package com.swent.roamigo.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.destination.sampleDestinationRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.place.FakePlaceRepository
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.place.PlaceProximity
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.authentication.AuthenticationScreenTestTags
import com.swent.roamigo.ui.navigation.Route
import com.swent.roamigo.ui.placepicker.PlacePickerTestTags
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormTestTags
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.pickNoon
import com.swent.roamigo.ui.trip.activity.pickPlace
import com.swent.roamigo.ui.trip.activity.waitForTag
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opening the activity form from a trip, through the app's real navigation graph. */
@RunWith(AndroidJUnit4::class)
class ActivityFormNavigationTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

  private val tripId = "trip #1"
  // Characters that must survive being passed through the route.
  private val tripName = "Lisbon & Porto / 2026?"
  private val candidate = PlaceCandidate("market", "Time Out Market", "Lisbon")
  private val activities = FakeActivityRepository()
  private val places = FakePlaceRepository(search = { _, _ -> listOf(candidate) })
  private val auth =
      FakeAuthRepository(
          AuthenticatedUser("member", "Member", null, null),
          initiallySignedIn = true,
      )
  private lateinit var navController: NavHostController

  private fun openTrip(
      injectPlaces: Boolean = true,
      tripRepository: (TripRepository) -> TripRepository = { it },
  ) {
    val trip = navigationTestTrip(tripId, tripName)
    composeRule.setContent {
      navController = rememberNavController()
      RoamigoTheme {
        TestRoamigoApp(
            voteRepository = InMemoryVoteRepository(),
            destinationRepository = sampleDestinationRepository(),
            tripRepository = tripRepository(FakeTripRepository(trips = listOf(trip))),
            activityRepository = activities,
            authRepository = auth,
            navController = navController,
            locationRepository = FakeLocationRepository(),
            friendRepository = FakeFriendRepository("member"),
            placeRepository = if (injectPlaces) places else null,
        )
      }
    }
    composeRule.waitForTag(C.Tag.trips_main_trip_card)
    composeRule.onNodeWithTag(C.Tag.trips_main_trip_card).performClick()
    composeRule.waitForTag(C.Tag.trip_add_button)
  }

  private fun chooseAddAnActivity() {
    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    // The empty plan offers the same action, so only the add sheet's option is targeted.
    composeRule
        .onNode(hasText("Add an activity") and hasAnyAncestor(hasTestTag(C.Tag.trip_add_sheet)))
        .performClick()
  }

  private fun openActivityForm() {
    openTrip()
    chooseAddAnActivity()
    composeRule.waitForTag(ActivityFormTestTags.SCREEN)
  }

  private fun currentRoute() = navController.currentBackStackEntry?.destination?.route

  @Test
  fun addAnActivityOpensTheFormForThisTrip() {
    openActivityForm()

    composeRule.onNodeWithText(tripName, substring = true).assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(Route.NEW_ACTIVITY, currentRoute()) }
  }

  @Test
  fun thePlaceSearchLooksAroundTheDestinationOfTheTrip() {
    openActivityForm()

    composeRule.pickPlace(candidate)

    // The trip's destination is Lisbon, which has no country code, so only the ranking is set.
    composeRule.runOnIdle {
      assertEquals(PlaceProximity(38.7, -9.1), places.searchRequests.last().second)
      assertEquals(emptySet<String>(), places.searchCountries.last())
    }
  }

  @Test
  fun aTripThatCannotBeReadSearchesEverywhere() {
    openTrip { trips ->
      object : TripRepository by trips {
        override suspend fun getTrip(tripId: String): Trip? = throw IllegalStateException("offline")
      }
    }
    chooseAddAnActivity()
    composeRule.waitForTag(ActivityFormTestTags.SCREEN)

    composeRule.pickPlace(candidate)

    // The form still works, with the search as it was before it looked around the trip.
    composeRule.runOnIdle {
      assertEquals(null, places.searchRequests.last().second)
      assertEquals(emptySet<String>(), places.searchCountries.last())
    }
  }

  @Test
  fun aTripThatCannotBeFoundSearchesEverywhere() {
    openTrip { trips ->
      object : TripRepository by trips {
        override suspend fun getTrip(tripId: String): Trip? = null
      }
    }
    chooseAddAnActivity()
    composeRule.waitForTag(ActivityFormTestTags.SCREEN)

    composeRule.pickPlace(candidate)

    composeRule.runOnIdle { assertEquals(null, places.searchRequests.last().second) }
  }

  @Test
  fun leavingTheFormBeforeTheTripLoadsStopsLookingForItsDestination() {
    var cancelled = 0
    val neverLoads = CompletableDeferred<Trip?>()
    openTrip { trips ->
      object : TripRepository by trips {
        override suspend fun getTrip(tripId: String): Trip? =
            try {
              neverLoads.await()
            } catch (stopped: CancellationException) {
              cancelled++
              throw stopped
            }
      }
    }
    chooseAddAnActivity()
    composeRule.waitForTag(ActivityFormTestTags.SCREEN)

    composeRule.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()
    composeRule.waitForTag(C.Tag.trip_add_button)

    // The lookup was cancelled with the form, not left running or turned into "no destination".
    composeRule.runOnIdle { assertEquals(1, cancelled) }
  }

  @Test
  fun addingFromAnEmptyDayOfThePlanStartsTheFormOnThatDay() {
    val tomorrow = LocalDate.now().plusDays(1)
    openTrip()
    composeRule.onNodeWithTag(C.Tag.itineraryDay(tomorrow)).performClick()
    composeRule.onNodeWithTag(C.Tag.itinerary_add_activity).performClick()
    composeRule.waitForTag(ActivityFormTestTags.SCREEN)

    // The form reads its date to TalkBack as the field's state, here in the test's US locale.
    composeRule
        .onNodeWithTag(ActivityFormTestTags.DATE)
        .assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                tomorrow.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)),
            )
        )
  }

  @Test
  fun savedActivityIsStoredInTheTripAndTheTripIsShownAgain() {
    openActivityForm()
    composeRule.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Dinner")
    composeRule.pickNoon()
    composeRule.pickPlace(candidate)
    composeRule.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()

    composeRule.waitForTag(C.Tag.trip_add_button)
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, currentRoute())
      val stored = runBlocking { activities.observeActivities(tripId).first() }
      assertEquals(listOf("Dinner"), stored.map { it.name })
      assertEquals(listOf("Time Out Market"), stored.map { it.location.name })
    }
  }

  @Test
  fun closingAnUntouchedFormReturnsToTheTripWithoutStoringAnything() {
    openActivityForm()
    composeRule.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()

    composeRule.waitForTag(C.Tag.trip_add_button)
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, currentRoute())
      assertTrue(runBlocking { activities.observeActivities(tripId).first() }.isEmpty())
    }
  }

  @Test
  fun closingTwiceDuringTheExitOnlyLeavesTheForm() {
    openActivityForm()
    // Hold the exit animation so the second tap reaches the form that is already leaving.
    composeRule.mainClock.autoAdvance = false
    repeat(2) { composeRule.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick() }
    composeRule.mainClock.autoAdvance = true

    composeRule.waitForTag(C.Tag.trip_add_button)
    composeRule.runOnIdle { assertEquals(Route.TRIP_DETAILS, currentRoute()) }
  }

  @Test
  fun withoutAnInjectedPlaceRepositoryThePlacePickerStillOpens() {
    openTrip(injectPlaces = false)
    chooseAddAnActivity()
    composeRule.waitForTag(ActivityFormTestTags.SCREEN)
    composeRule.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()

    composeRule.onNodeWithTag(PlacePickerTestTags.QUERY).assertIsDisplayed()
  }

  @Test
  fun expiredSessionRedirectsOpeningTheFormToAuthentication() {
    openTrip()
    // The trip screen already redirects on its own actions, so this reaches the form's own check.
    composeRule.runOnIdle {
      auth.signOut()
      navController.navigate(
          Route.newActivity(tripId, ActivityFormTrip(tripName, LocalDate.now(), LocalDate.now()))
      )
    }

    composeRule.onNodeWithTag(AuthenticationScreenTestTags.heading).assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(Route.AUTHENTICATION, currentRoute()) }
  }
}
