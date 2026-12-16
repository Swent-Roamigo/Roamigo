// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.itinerary

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.place.FakePlacePhotoRepository
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.trip.activity.ActivityChangeException
import com.swent.roamigo.model.trip.activity.ActivityChangeKind
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import com.swent.roamigo.model.trip.activity.ActivitySnapshotSource
import com.swent.roamigo.model.trip.activity.ActivitySyncFailure
import com.swent.roamigo.model.trip.activity.ActivitySyncOutcome
import com.swent.roamigo.model.trip.activity.ActivitySyncState
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.sampleActivity
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.TripActivityObservation
import com.swent.roamigo.ui.trip.TripActivityState
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ItineraryRouteTest {
  @get:Rule val composeRule = createComposeRule()

  // The trip header loads separately from the activities, so the plan can render before its dates.
  @Test
  fun thePlanOffersEveryTripDayOnceTheTripDatesArrive() {
    val start = LocalDate.of(2030, 7, 10)
    val end = start.plusDays(2)
    var dates by mutableStateOf<Pair<LocalDate, LocalDate>?>(null)
    composeRule.setContent {
      RoamigoTheme {
        ItineraryRoute(
            tripId = "trip-id",
            activityObservation = rememberPlanObservation(remember { FakeActivityRepository() }),
            voteRepository = InMemoryVoteRepository(),
            tripStartDate = dates?.first,
            tripEndDate = dates?.second,
            onAddActivity = {},
            onOpenVotes = {},
        )
      }
    }

    composeRule.onNodeWithText(EMPTY_TRIP).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itineraryDay(start)).assertDoesNotExist()

    dates = start to end

    composeRule.onNodeWithTag(C.Tag.itineraryDay(start)).assertIsSelected()
    composeRule.onNodeWithTag(C.Tag.itineraryDay(start.plusDays(1))).assertExists()
    composeRule.onNodeWithTag(C.Tag.itineraryDay(end)).assertExists()
    composeRule.onNodeWithText(EMPTY_TRIP).assertIsDisplayed()
  }

  @Test
  fun offlinePlanShowsRetryAndDisplaysAnEmptyPlanOnlyAfterRecovery() {
    val start = LocalDate.of(2030, 7, 10)
    val votes = InMemoryVoteRepository()
    var tripRetries = 0
    var activityRetries = 0
    val observation =
        object : TripActivityObservation {
          override val activityState =
              MutableStateFlow<TripActivityState>(TripActivityState.Unavailable(null))

          override fun retryActivities() {
            activityRetries++
            activityState.value =
                TripActivityState.Current(
                    ActivitySnapshot(emptyList(), ActivitySnapshotSource.SERVER_CONFIRMED)
                )
          }
        }
    composeRule.setContent {
      RoamigoTheme {
        ItineraryRoute(
            tripId = "trip-id",
            activityObservation = observation,
            voteRepository = votes,
            tripStartDate = start,
            tripEndDate = start,
            onAddActivity = {},
            onOpenVotes = {},
            onRetryTrip = { tripRetries++ },
        )
      }
    }
    composeRule.onNodeWithText("The itinerary is unavailable offline.").assertIsDisplayed()
    composeRule.onNodeWithText(EMPTY_TRIP).assertDoesNotExist()

    composeRule.onNodeWithTag(C.Tag.itinerary_retry).performClick()

    composeRule.onNodeWithText(EMPTY_TRIP).assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(1, activityRetries)
      assertEquals(0, tripRetries)
    }
  }

  @Test
  fun retryingThePlanAloneLeavesTheTripLoaded() {
    var tripRetries = 0
    showRoute(
        FakeActivityRepository(failure = IllegalStateException("offline")),
        onRetryTrip = { tripRetries++ },
    )

    composeRule.onNodeWithTag(C.Tag.itinerary_retry).performClick()

    composeRule.runOnIdle { assertEquals(0, tripRetries) }
  }

  @Test
  fun retryingAFailedTripReloadsIt() {
    var tripRetries = 0
    showRoute(tripError = TripLoadError.FAILED, onRetryTrip = { tripRetries++ })

    composeRule.onNodeWithTag(C.Tag.itinerary_retry).performClick()

    composeRule.runOnIdle { assertEquals(1, tripRetries) }
  }

  @Test
  fun aTripThatCannotBeFoundOffersNoRetry() {
    showRoute(tripError = TripLoadError.NOT_FOUND)

    composeRule.onNodeWithText(TRIP_NOT_FOUND).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerary_retry).assertDoesNotExist()
  }

  @Test
  fun theRoutePassesEachRowsPlaceAndCoordinatesToThePhotoRepository() {
    val start = LocalDate.of(2030, 7, 10)
    val dinner =
        sampleActivity(
            id = "dinner",
            tripId = "trip-id",
            name = "Dinner",
            location = TripLocation(38.7, -9.1, "Time Out Market"),
            startTime = start.atTime(19, 0).atZone(ZoneId.systemDefault()).toInstant(),
            createdByUserId = "member",
        )
    val photos = FakePlacePhotoRepository()

    showRoute(FakeActivityRepository(listOf(dinner)), placePhotos = photos)

    composeRule.waitUntil(5_000) { photos.lookups.isNotEmpty() }
    composeRule.runOnIdle {
      assertEquals(listOf("Time Out Market|Dinner|38.7|-9.1"), photos.lookups)
    }
  }

  @Test
  fun aFailedRemovalShowsTheActivityAgainAndIsToldOnce() {
    val start = LocalDate.of(2030, 7, 10)
    val plan = FakeActivityRepository()
    val lunch = runBlocking {
      plan.createActivity(
          "trip-id",
          "lunch",
          ActivityDraft(
              "Lunch",
              null,
              TripLocation(38.7, -9.1, "Market"),
              start.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant(),
              null,
          ),
      )
    }
    val removals =
        ActivityRemovalViewModel(
            FakeActivityRepository(failure = ActivityChangeException.Network())
        )
    showRoute(plan, activityRemovals = removals)
    composeRule.onNodeWithTag(C.Tag.itineraryActivity(lunch.uid)).assertIsDisplayed()

    composeRule.runOnIdle {
      removals.remove(PendingActivityRemoval("trip-id", lunch.uid, lunch.name), 0)
    }

    composeRule.onNodeWithText("Couldn't remove “Lunch”", substring = true).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itineraryActivity(lunch.uid)).assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Dismiss").performClick()
    composeRule.onNodeWithText("Couldn't remove “Lunch”", substring = true).assertDoesNotExist()
    composeRule.runOnIdle { assertNull(removals.uiState.value.failedRemoval) }
  }

  @Test
  fun aDismissalThatFailsIsToldOnceAndKeepsTheNotice() {
    val refusals =
        object : ActivityRepository by FakeActivityRepository() {
          override fun observeSyncState(tripId: String) =
              flowOf(
                  ActivitySyncState(
                      outcomes =
                          listOf(
                              ActivitySyncOutcome(
                                  "cafe",
                                  "cafe",
                                  ActivityChangeKind.Create,
                                  ActivitySyncFailure.InvalidDetails,
                              )
                          )
                  )
              )

          override suspend fun dismissSyncFailures(tripId: String, operationIds: Set<String>) =
              throw IOException("disk full")
        }
    showRoute(syncRepository = refusals)

    composeRule.onNodeWithContentDescription("Dismiss the unsaved changes").performClick()

    composeRule.onNodeWithText("Couldn't dismiss this. Try again.").assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Dismiss").performClick()
    composeRule.onNodeWithText("Couldn't dismiss this. Try again.").assertDoesNotExist()
    composeRule.onNodeWithText("1 change made offline could not be saved.").assertIsDisplayed()

    // The message was consumed, so a second failure is told again.
    composeRule.onNodeWithContentDescription("Dismiss the unsaved changes").performClick()
    composeRule.onNodeWithText("Couldn't dismiss this. Try again.").assertIsDisplayed()
  }

  private fun showRoute(
      activityRepository: FakeActivityRepository = FakeActivityRepository(),
      tripError: TripLoadError? = null,
      onRetryTrip: () -> Unit = {},
      placePhotos: PlacePhotoRepository? = null,
      activityRemovals: ActivityRemovalViewModel? = null,
      syncRepository: ActivityRepository? = null,
  ) {
    val start = LocalDate.of(2030, 7, 10)
    composeRule.setContent {
      RoamigoTheme {
        ItineraryRoute(
            tripId = "trip-id",
            activityObservation = rememberPlanObservation(activityRepository),
            voteRepository = InMemoryVoteRepository(),
            tripStartDate = start,
            tripEndDate = start.plusDays(2),
            onAddActivity = {},
            onOpenVotes = {},
            tripError = tripError,
            onRetryTrip = onRetryTrip,
            placePhotos = placePhotos,
            activityRemovals = activityRemovals,
            activityRepository = syncRepository,
        )
      }
    }
  }

  @Composable
  private fun rememberPlanObservation(repository: FakeActivityRepository): TripActivityObservation {
    val observation =
        remember(repository) {
          object : TripActivityObservation {
            override val activityState =
                MutableStateFlow<TripActivityState>(TripActivityState.Loading)
            var attempt by mutableStateOf(0)

            override fun retryActivities() {
              attempt++
            }
          }
        }
    LaunchedEffect(observation, observation.attempt) {
      repository
          .observeActivities("trip-id")
          .catch { observation.activityState.value = TripActivityState.Failed(null) }
          .collect {
            observation.activityState.value =
                TripActivityState.Current(ActivitySnapshot(it, ActivitySnapshotSource.UNKNOWN))
          }
    }
    return observation
  }

  private companion object {
    const val TRIP_NOT_FOUND =
        "We couldn't open this trip. It may be private or no longer available."
    const val EMPTY_TRIP = "Nothing planned yet. Add the first activity for the group."
  }
}
