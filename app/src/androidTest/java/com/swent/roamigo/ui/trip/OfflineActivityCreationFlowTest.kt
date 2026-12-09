// AI assistance was used for test development.
package com.swent.roamigo.ui.trip

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.RoamigoApplication
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.photo.FakePhotoRepository
import com.swent.roamigo.model.place.FakePlaceRepository
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.model.trip.activity.ActivityCreationStatus
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.OfflineActivityRepository
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.weather.FakeWeatherRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormMode
import com.swent.roamigo.ui.trip.activity.ActivityFormRoute
import com.swent.roamigo.ui.trip.activity.ActivityFormTestTags
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.ActivityFormViewModel
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineActivityCreationFlowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun choosingASavedPlaceAndSavingOfflineAddsAnActivityToThePlan() {
    val zone = ZoneId.systemDefault()
    val day = LocalDate.now(zone)
    val timestamp = Timestamp(Date.from(day.atStartOfDay(zone).toInstant()))
    val end = Timestamp(Date.from(day.plusDays(2).atStartOfDay(zone).toInstant()))
    val castle = TripLocation(38.71, -9.13, "Lisbon Castle", "PT")
    val trip =
        Trip(
            UUID.randomUUID().toString(),
            "Lisbon weekend",
            null,
            listOf(castle),
            timestamp,
            end,
            false,
            TravelMode.SOLO,
            1,
            "owner",
            listOf("owner"),
            TripStatus.ACTIVE,
            timestamp,
        )
    val connectivity =
        object : ConnectivityRepository {
          override val isOnline = flowOf(false)
        }
    val baseTrips = FakeTripRepository(trips = listOf(trip))
    val tripRepo =
        object : TripRepository by baseTrips {
          override suspend fun readTrip(tripId: String) =
              TripReadResult.Cached(trip.takeIf { it.uid == tripId })

          override suspend fun readTripPlan(tripId: String) =
              baseTrips.readTripPlan(tripId).copy(trip = readTrip(tripId))
        }
    val remote = FakeActivityRepository(currentUserId = "owner")
    val application = compose.activity.application as RoamigoApplication
    val queue = application.activityCreationQueue
    val activities =
        OfflineActivityRepository(
            remote,
            tripRepo,
            queue,
            connectivity,
            { "owner" },
            {},
        )
    val auth = FakeAuthRepository(AuthenticatedUser("owner", "Alex", null, null), true)
    val profile = FakeUserRepository(User("owner", "Alex", null))
    val votes = InMemoryVoteRepository()
    val photos = FakePhotoRepository(compose.activity.cacheDir)
    val weather = FakeWeatherRepository(destinationToday = day)
    val formTrip = ActivityFormTrip(trip.name, day, day.plusDays(2))
    val mode = ActivityFormMode.Create(trip.uid, day)
    val factory = viewModelFactory {
      initializer {
        ActivityFormViewModel(activities, tripRepo, mode, formTrip, SavedStateHandle()).apply {
          updateName("Explore the castle")
          updateTime(LocalTime.of(11, 30))
        }
      }
    }
    val editing = mutableStateOf(false)
    compose.setContent {
      RoamigoTheme {
        if (editing.value) {
          ActivityFormRoute(
              activityRepository = activities,
              tripRepository = tripRepo,
              placeRepository = FakePlaceRepository(),
              mode = mode,
              trip = formTrip,
              onClose = { editing.value = false },
              onActivitySaved = { editing.value = false },
              viewModelFactory = factory,
              connectivityRepository = connectivity,
          )
        } else {
          TripRoute(
              tripId = trip.uid,
              fromHistory = false,
              openMap = false,
              authRepository = auth,
              tripRepository = tripRepo,
              activityRepository = activities,
              userRepository = profile,
              voteRepository = votes,
              photoRepository = photos,
              connectivityRepository = connectivity,
              locationRepository = null,
              weatherRepository = weather,
              onBack = {},
              onAuthenticationRequired = {},
              onOpenVote = { _, _ -> },
              onCreateVote = {},
              onCreateActivity = { _, _ -> editing.value = true },
              onMembersClick = {},
              onTripsClick = {},
              onMapClick = {},
              onFriendsClick = {},
          )
        }
      }
    }

    waitFor("Offline")
    compose.onNodeWithTag(C.Tag.itinerary_add_activity).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performScrollTo().performClick()
    compose.waitUntil(timeoutMillis = 15_000) {
      compose
          .onAllNodes(hasTestTag(ActivityFormTestTags.SAVED_PLACES_DIALOG))
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    compose.onNodeWithTag(ActivityFormTestTags.savedPlace(0)).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
    waitFor("Explore the castle", substring = true)
    compose.onNodeWithText("Explore the castle", substring = true).assertIsDisplayed()
    val saved = runBlocking { queue.observe("owner").first().single { it.key.tripId == trip.uid } }
    compose.onNodeWithTag(C.Tag.itineraryActivity(saved.key.activityId)).assertIsDisplayed()
    assertEquals(castle, saved.draft.location)
    assertEquals(ActivityCreationStatus.Waiting, saved.status)
    runBlocking { assertTrue(remote.observeActivities(trip.uid).first().isEmpty()) }
  }

  private fun waitFor(text: String, substring: Boolean = false) {
    compose.waitUntil(timeoutMillis = 15_000) {
      compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }
  }
}
