// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.itinerary

import androidx.lifecycle.ViewModelStore
import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.place.PlacePhoto
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.activity.ActivityChangeKind
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import com.swent.roamigo.model.trip.activity.ActivitySnapshotSource
import com.swent.roamigo.model.trip.activity.ActivitySyncFailure
import com.swent.roamigo.model.trip.activity.ActivitySyncOutcome
import com.swent.roamigo.model.trip.activity.ActivitySyncState
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.model.trip.activity.newSuggestionPair
import com.swent.roamigo.model.trip.activity.sampleActivity
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.ui.trip.TripActivityObservation
import com.swent.roamigo.ui.trip.TripActivityState
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ItineraryViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val subscribers = CoroutineScope(dispatcher + SupervisorJob())
  private val store = ViewModelStore()
  private val observation = ControlledActivityObservation()
  private val votes = InMemoryVoteRepository()
  private lateinit var viewModel: ItineraryViewModel
  private val photo = PlacePhoto("https://upload.wikimedia.org/a.jpg", "https://en.wikipedia.org/a")
  private val photos = RecordingPhotos(photo)

  /**
   * Answers every lookup with [photo] and remembers what was asked, as "place|activity|lat|lon".
   */
  private class RecordingPhotos(private val photo: PlacePhoto?) : PlacePhotoRepository {
    val asked = mutableListOf<String>()

    override suspend fun findPhoto(
        placeName: String,
        activityName: String,
        latitude: Double,
        longitude: Double,
    ): PlacePhoto? {
      asked += "$placeName|$activityName|$latitude|$longitude"
      return photo
    }

    override suspend fun findPhotos(
        query: String,
        latitude: Double,
        longitude: Double,
        placeNames: List<String>,
    ): List<PlacePhoto?> = placeNames.map { photo }
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @After
  fun tearDown() {
    subscribers.cancel()
    store.clear()
    Dispatchers.resetMain()
  }

  private fun createViewModel(
      today: LocalDate = DAY_1,
      hidden: Flow<Set<String>> = flowOf(emptySet()),
      photos: PlacePhotoRepository? = null,
      activities: ActivityRepository? = null,
  ) {
    val clock = Clock.fixed(today.atTime(12, 0).atZone(ZONE).toInstant(), ZONE)
    viewModel = ItineraryViewModel(TRIP_ID, observation, votes, clock, hidden, photos, activities)
    subscribers.launch { viewModel.uiState.collect() }
    store.put("itinerary", viewModel)
  }

  private fun ready() = viewModel.uiState.value as ItineraryUiState.Ready

  /**
   * Reports [syncState] for the trip and records the changes the user dismissed, or fails to
   * dismiss them with [dismissalError].
   */
  private class SyncStates : ActivityRepository by FakeActivityRepository() {
    val syncState = MutableStateFlow(ActivitySyncState())
    val dismissed = mutableListOf<Set<String>>()
    var dismissalError: IOException? = null

    override fun observeSyncState(tripId: String): Flow<ActivitySyncState> = syncState

    override suspend fun dismissSyncFailures(tripId: String, operationIds: Set<String>) {
      dismissalError?.let { throw it }
      dismissed += operationIds
      syncState.value =
          syncState.value.copy(
              outcomes = syncState.value.outcomes.filterNot { it.operationId in operationIds }
          )
    }
  }

  private fun outcome(
      operationId: String,
      activityId: String,
      failure: ActivitySyncFailure?,
      kind: ActivityChangeKind = ActivityChangeKind.Edit,
  ) = ActivitySyncOutcome(operationId, activityId, kind, failure)

  @Test
  fun aRefusedChangeIsShownOnItsActivityUntilALaterChangeIsConfirmed() =
      runTest(dispatcher) {
        val sync = SyncStates()
        observation.activities = listOf(activity("museum", DAY_1.atTime(9, 0)))
        sync.syncState.value =
            ActivitySyncState(
                outcomes = listOf(outcome("e1", "museum", ActivitySyncFailure.Conflict))
            )
        createViewModel(activities = sync)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        assertEquals(ActivitySyncFailure.Conflict, ready().activities.single().syncFailure)
        assertEquals(emptySet<String>(), ready().unplacedFailures)

        sync.syncState.value =
            sync.syncState.value.copy(
                outcomes = sync.syncState.value.outcomes + outcome("e2", "museum", null)
            )
        runCurrent()

        assertEquals(null, ready().activities.single().syncFailure)
      }

  @Test
  fun refusedChangesOfActivitiesNotInThePlanAreToldTogetherAndDismissedTogether() =
      runTest(dispatcher) {
        val sync = SyncStates()
        observation.activities = listOf(activity("museum", DAY_1.atTime(9, 0)))
        sync.syncState.value =
            ActivitySyncState(
                outcomes =
                    listOf(
                        outcome(
                            "cafe",
                            "cafe",
                            ActivitySyncFailure.PermissionDenied,
                            ActivityChangeKind.Create,
                        ),
                        outcome("e1", "museum", ActivitySyncFailure.InvalidDetails),
                        outcome(
                            "r1",
                            "gone",
                            ActivitySyncFailure.NotFound,
                            ActivityChangeKind.Remove,
                        ),
                    )
            )
        createViewModel(activities = sync)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        assertEquals(setOf("cafe", "r1"), ready().unplacedFailures)

        viewModel.dismissUnplacedSyncFailures()
        runCurrent()
        assertEquals(listOf(setOf("cafe", "r1")), sync.dismissed)
        assertEquals(emptySet<String>(), ready().unplacedFailures)

        viewModel.dismissSyncFailure("museum")
        runCurrent()
        assertEquals(setOf("e1"), sync.dismissed.last())
        assertEquals(null, ready().activities.single().syncFailure)
      }

  @Test
  fun everyRefusedChangeOfAnActivityIsDismissedTogetherWithTheLatestReasonShown() =
      runTest(dispatcher) {
        val sync = SyncStates()
        observation.activities = listOf(activity("museum", DAY_1.atTime(9, 0)))
        sync.syncState.value =
            ActivitySyncState(
                outcomes =
                    listOf(
                        outcome("e1", "museum", ActivitySyncFailure.InvalidDetails),
                        outcome("e2", "museum", ActivitySyncFailure.Conflict),
                    )
            )
        createViewModel(activities = sync)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        assertEquals(ActivitySyncFailure.Conflict, ready().activities.single().syncFailure)
        viewModel.dismissSyncFailure("museum")
        runCurrent()

        assertEquals(listOf(setOf("e1", "e2")), sync.dismissed)
        assertEquals(null, ready().activities.single().syncFailure)
      }

  @Test
  fun dismissingARefusalLeavesAnEarlierConfirmedChangeOfTheActivityAlone() =
      runTest(dispatcher) {
        val sync = SyncStates()
        observation.activities = listOf(activity("museum", DAY_1.atTime(9, 0)))
        sync.syncState.value =
            ActivitySyncState(
                outcomes =
                    listOf(
                        outcome("e1", "museum", failure = null),
                        outcome("e2", "museum", ActivitySyncFailure.Conflict),
                    )
            )
        createViewModel(activities = sync)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        viewModel.dismissSyncFailure("museum")
        runCurrent()

        assertEquals(listOf(setOf("e2")), sync.dismissed)
      }

  @Test
  fun dismissingUnplacedRefusalsBeforeThePlanIsShownForgetsNothing() =
      runTest(dispatcher) {
        val sync = SyncStates()
        observation.activityState.value = TripActivityState.Retrying(null)
        sync.syncState.value =
            ActivitySyncState(
                outcomes = listOf(outcome("cafe", "cafe", ActivitySyncFailure.PermissionDenied))
            )
        createViewModel(activities = sync)
        runCurrent()
        assertEquals(ItineraryUiState.Loading, viewModel.uiState.value)

        viewModel.dismissUnplacedSyncFailures()
        runCurrent()

        assertEquals(emptyList<Set<String>>(), sync.dismissed)
      }

  @Test
  fun aDismissalThatFailsIsToldOnceAndKeepsTheRefusedChangeVisible() =
      runTest(dispatcher) {
        showRefusedMuseumWhoseDismissalFails()
        assertFalse(ready().dismissFailed)

        viewModel.dismissSyncFailure("museum")
        runCurrent()

        assertTrue(ready().dismissFailed)
        assertEquals(ActivitySyncFailure.NotFound, ready().activities.single().syncFailure)

        viewModel.onDismissFailureShown()
        runCurrent()

        assertFalse(ready().dismissFailed)
        assertEquals(ActivitySyncFailure.NotFound, ready().activities.single().syncFailure)
      }

  @Test
  fun dismissingAgainAfterAFailureClearsTheMessageWithTheNotice() =
      runTest(dispatcher) {
        val sync = showRefusedMuseumWhoseDismissalFails()
        viewModel.dismissSyncFailure("museum")
        runCurrent()
        assertTrue(ready().dismissFailed)

        sync.dismissalError = null
        viewModel.dismissSyncFailure("museum")
        runCurrent()

        assertFalse(ready().dismissFailed)
        assertEquals(null, ready().activities.single().syncFailure)
      }

  private fun TestScope.showRefusedMuseumWhoseDismissalFails(): SyncStates {
    val sync = SyncStates()
    sync.dismissalError = IOException("disk full")
    sync.syncState.value =
        ActivitySyncState(outcomes = listOf(outcome("e1", "museum", ActivitySyncFailure.NotFound)))
    observation.activities = listOf(activity("museum", DAY_1.atTime(9, 0)))
    createViewModel(activities = sync)
    viewModel.setTripDates(DAY_1, DAY_2)
    runCurrent()
    return sync
  }

  @Test
  fun dismissingWithoutARefusedChangeAsksNothing() =
      runTest(dispatcher) {
        val sync = SyncStates()
        observation.activities = listOf(activity("museum", DAY_1.atTime(9, 0)))
        sync.syncState.value =
            ActivitySyncState(outcomes = listOf(outcome("e1", "museum", failure = null)))
        createViewModel(activities = sync)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        viewModel.dismissSyncFailure("museum")
        viewModel.dismissSyncFailure("unknown")
        viewModel.dismissUnplacedSyncFailures()
        runCurrent()

        assertEquals(emptyList<Set<String>>(), sync.dismissed)
        assertEquals(null, ready().activities.single().syncFailure)
      }

  @Test
  fun withoutAnActivityRepositoryNothingIsRefusedOrDismissed() =
      runTest(dispatcher) {
        observation.activities = listOf(activity("museum", DAY_1.atTime(9, 0)))
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        viewModel.dismissSyncFailure("museum")
        runCurrent()

        assertEquals(null, ready().activities.single().syncFailure)
        assertEquals(emptySet<String>(), ready().unplacedFailures)
      }

  @Test
  fun listsOnlyAcceptedActivitiesOfTheSelectedDayInStartOrder() =
      runTest(dispatcher) {
        observation.activities =
            listOf(
                activity("late", DAY_1.atTime(18, 0)),
                activity("early", DAY_1.atTime(9, 30)),
                activity("idea", DAY_1.atTime(10, 0), ActivityType.SUGGESTION),
                activity("next day", DAY_2.atTime(8, 0)),
            )
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        val state = ready()
        assertEquals(DAY_1, state.selectedDay)
        assertEquals(listOf("early", "late"), state.activities.map { it.id })
        assertEquals(LocalTime.of(9, 30), state.activities.first().startTime)
        assertEquals("Lisbon", state.activities.first().locationName)
      }

  @Test
  fun activitiesAtTheSameTimeStayInTheOrderTheyWereAdded() =
      runTest(dispatcher) {
        val nine = DAY_1.atTime(9, 0)
        observation.activities =
            listOf(
                activity("b-added-last", nine).copy(creationTime = Timestamp(300, 0)),
                activity("z-added-first", nine).copy(creationTime = Timestamp(100, 0)),
                activity("a-added-second", nine).copy(creationTime = Timestamp(200, 0)),
            )
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        assertEquals(
            listOf("z-added-first", "a-added-second", "b-added-last"),
            ready().activities.map { it.id },
        )
      }

  @Test
  fun eachRowGetsThePhotoOfItsPlaceWhenItIsFound() =
      runTest(dispatcher) {
        observation.activities = listOf(activity("early", DAY_1.atTime(9, 30)))
        createViewModel(photos = photos)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        assertEquals(listOf("Lisbon|early|38.7|-9.1"), photos.asked)
        assertEquals(photo, ready().activities.single().photo)
      }

  @Test
  fun aPhotoIsAskedForOncePerRowEvenWhenThePlanChangesAround() =
      runTest(dispatcher) {
        observation.activities = listOf(activity("early", DAY_1.atTime(9, 30)))
        createViewModel(photos = photos)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        observation.activities =
            listOf(activity("early", DAY_1.atTime(9, 30)), activity("late", DAY_1.atTime(18, 0)))
        runCurrent()

        assertEquals(listOf("Lisbon|early|38.7|-9.1", "Lisbon|late|38.7|-9.1"), photos.asked)
      }

  @Test
  fun anActivityWhosePlaceChangesIsLookedUpAgainAndShowsItsNewPhoto() =
      runTest(dispatcher) {
        observation.activities = listOf(activity("early", DAY_1.atTime(9, 30)))
        createViewModel(photos = photos)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        observation.activities =
            listOf(
                activity("early", DAY_1.atTime(9, 30))
                    .copy(location = TripLocation(41.4, 2.15, "Park Güell"))
            )
        runCurrent()

        assertEquals("Park Güell|early|41.4|2.15", photos.asked.last())
        assertEquals(photo, ready().activities.single().photo)
        assertEquals("Park Güell", ready().activities.single().locationName)
      }

  @Test
  fun aRowWithoutAPhotoHasNoneAndIsNotAskedForAgainUntilRetry() =
      runTest(dispatcher) {
        val none = RecordingPhotos(null)
        observation.activities = listOf(activity("early", DAY_1.atTime(9, 30)))
        createViewModel(photos = none)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()
        assertEquals(null, ready().activities.single().photo)

        observation.activities = observation.activities
        runCurrent()
        assertEquals(1, none.asked.size)

        viewModel.retry()
        runCurrent()
        assertEquals(2, none.asked.size)
      }

  @Test
  fun hiddenActivitiesAreLeftOutUntilShownAgain() =
      runTest(dispatcher) {
        observation.activities =
            listOf(activity("lunch", DAY_1.atTime(12, 0)), activity("dinner", DAY_1.atTime(19, 0)))
        val hidden = MutableStateFlow(setOf("lunch"))
        createViewModel(hidden = hidden)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()
        assertEquals(listOf("dinner"), ready().activities.map { it.id })

        hidden.value = setOf("lunch", "dinner")
        runCurrent()
        assertEquals(false, ready().hasActivities)

        hidden.value = emptySet()
        runCurrent()
        assertEquals(listOf("lunch", "dinner"), ready().activities.map { it.id })
      }

  @Test
  fun offersEveryTripDayAndDaysOutsideTheTripThatHaveActivities() =
      runTest(dispatcher) {
        val outside = DAY_1.plusDays(5)
        observation.activities = listOf(activity("after", outside.atTime(10, 0)))
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        assertEquals(listOf(DAY_1, DAY_2, outside), ready().days)
      }

  @Test
  fun opensOnTodayDuringTheTripOtherwiseOnTheFirstPlannedDay() =
      runTest(dispatcher) {
        observation.activities = listOf(activity("museum", DAY_2.atTime(10, 0)))
        createViewModel(today = DAY_1.minusDays(30))
        viewModel.setTripDates(DAY_1, DAY_2.plusDays(1))
        runCurrent()
        assertEquals(DAY_2, ready().selectedDay)

        store.clear()
        createViewModel(today = DAY_2.plusDays(1))
        viewModel.setTripDates(DAY_1, DAY_2.plusDays(1))
        runCurrent()
        assertEquals(DAY_2.plusDays(1), ready().selectedDay)
      }

  @Test
  fun todayOutsideTheTripDoesNotOpenEvenWithAnActivity() =
      runTest(dispatcher) {
        val today = DAY_2.plusDays(3)
        observation.activities =
            listOf(activity("museum", DAY_2.atTime(10, 0)), activity("late", today.atTime(20, 0)))
        createViewModel(today = today)
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        assertEquals(DAY_2, ready().selectedDay)
        assertTrue(today in ready().days)
      }

  @Test
  fun anEmptyTripOpensOnItsFirstDayAndSaysItHasNoActivity() =
      runTest(dispatcher) {
        createViewModel(today = DAY_1.minusDays(30))
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        val state = ready()
        assertEquals(DAY_1, state.selectedDay)
        assertFalse(state.hasActivities)
        assertTrue(state.activities.isEmpty())
      }

  @Test
  fun selectingADayShowsItsActivitiesAndAVanishedDayFallsBack() =
      runTest(dispatcher) {
        val outside = DAY_2.plusDays(3)
        observation.activities =
            listOf(activity("a", DAY_1.atTime(9, 0)), activity("b", outside.atTime(9, 0)))
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        viewModel.selectDay(outside)
        runCurrent()
        assertEquals(listOf("b"), ready().activities.map { it.id })

        // Removing the only activity outside the trip removes its day, so selection falls back.
        observation.activities = listOf(activity("a", DAY_1.atTime(9, 0)))
        runCurrent()
        assertEquals(DAY_1, ready().selectedDay)
        assertEquals(listOf(DAY_1, DAY_2), ready().days)
      }

  @Test
  fun keepsTheShownDayWhenActivitiesChangeElsewhereOrItBecomesEmpty() =
      runTest(dispatcher) {
        val lastDay = DAY_2.plusDays(1)
        observation.activities = listOf(activity("museum", DAY_2.atTime(10, 0)))
        createViewModel(today = DAY_1.minusDays(30))
        viewModel.setTripDates(DAY_1, lastDay)
        runCurrent()
        assertEquals(DAY_2, ready().selectedDay)

        // An earlier activity would now be the first planned day, but the plan stays where it is.
        observation.activities += activity("market", DAY_1.atTime(9, 0))
        runCurrent()
        assertEquals(DAY_2, ready().selectedDay)
        assertEquals(listOf("museum"), ready().activities.map { it.id })

        observation.activities = listOf(activity("market", DAY_1.atTime(9, 0)))
        runCurrent()
        assertEquals(DAY_2, ready().selectedDay)
        assertEquals(listOf(DAY_1, DAY_2, lastDay), ready().days)
        assertTrue(ready().activities.isEmpty())
        assertTrue(ready().hasActivities)
      }

  @Test
  fun theOpeningDayWaitsForTheTripDates() =
      runTest(dispatcher) {
        observation.activities = listOf(activity("museum", DAY_2.atTime(10, 0)))
        createViewModel(today = DAY_1)
        runCurrent()
        assertEquals(DAY_2, ready().selectedDay)

        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()
        assertEquals(DAY_1, ready().selectedDay)
      }

  @Test
  fun followsLiveChangesIncludingAConvertedSuggestion() =
      runTest(dispatcher) {
        val idea = activity("idea", DAY_1.atTime(11, 0), ActivityType.SUGGESTION)
        observation.activities = listOf(idea)
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()
        assertTrue(ready().activities.isEmpty())

        observation.activities = listOf(idea.copy(activityType = ActivityType.ACCEPTED))
        runCurrent()
        assertEquals(listOf("idea"), ready().activities.map { it.id })

        observation.activities = emptyList()
        runCurrent()
        assertFalse(ready().hasActivities)
        assertEquals(DAY_1, ready().selectedDay)
        assertEquals(listOf(DAY_1, DAY_2), ready().days)
      }

  @Test
  fun groupsByLocalDayInTheClockZone() =
      runTest(dispatcher) {
        // 23:30 UTC on day 1 is already 00:30 on day 2 in Lisbon summer time (UTC+1).
        val lateUtc = DAY_1.atTime(23, 30).toInstant(ZoneOffset.UTC)
        observation.activities =
            listOf(sampleActivity("night", tripId = TRIP_ID, startTime = lateUtc))
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        viewModel.selectDay(DAY_2)
        runCurrent()

        assertEquals(listOf("night"), ready().activities.map { it.id })
        assertEquals(LocalTime.of(0, 30), ready().activities.single().startTime)
      }

  @Test
  fun skipsAcceptedActivitiesWithoutAStartTime() =
      runTest(dispatcher) {
        observation.activities =
            listOf(
                activity("legacy", DAY_1.atTime(9, 0)).copy(startTime = null),
                activity("ok", DAY_1.atTime(10, 0)),
            )
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        assertEquals(listOf("ok"), ready().activities.map { it.id })
      }

  @Test
  fun aReversedTripRangeStillOffersItsFirstDay() =
      runTest(dispatcher) {
        createViewModel()
        viewModel.setTripDates(DAY_2, DAY_1)
        runCurrent()

        assertEquals(listOf(DAY_2), ready().days)
      }

  @Test
  fun aFailedFirstLoadShowsAnErrorAndRetryRecovers() =
      runTest(dispatcher) {
        observation.activityState.value = TripActivityState.Failed(null)
        createViewModel()
        runCurrent()
        assertEquals(ItineraryUiState.Error, viewModel.uiState.value)

        viewModel.retry()
        runCurrent()
        assertEquals(ItineraryUiState.Loading, viewModel.uiState.value)
        observation.activities = listOf(activity("a", DAY_1.atTime(9, 0)))
        runCurrent()
        assertEquals(listOf("a"), ready().activities.map { it.id })
        assertEquals(1, observation.retries)
      }

  @Test
  fun aFailureAfterLoadingKeepsThePlanAndRetryClearsTheWarning() =
      runTest(dispatcher) {
        observation.activities = listOf(activity("a", DAY_1.atTime(9, 0)))
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        observation.activityState.value =
            TripActivityState.Failed(observation.activityState.value.snapshot)
        runCurrent()
        assertTrue(ready().refreshFailed)
        assertEquals(listOf("a"), ready().activities.map { it.id })

        viewModel.retry()
        runCurrent()
        assertFalse(ready().refreshFailed)
      }

  @Test
  fun initialOfflineMissIsNotAnEmptyPlanAndAuthorizationLossClearsRows() =
      runTest(dispatcher) {
        observation.activityState.value = TripActivityState.Unavailable(null)
        createViewModel()
        runCurrent()
        assertEquals(ItineraryUiState.Unavailable, viewModel.uiState.value)

        observation.activities = listOf(activity("a", DAY_1.atTime(9, 0)))
        runCurrent()
        assertEquals(listOf("a"), ready().activities.map { it.id })

        observation.activityState.value = TripActivityState.Invalidated.PERMISSION_DENIED
        runCurrent()
        assertEquals(ItineraryUiState.TripNotFound, viewModel.uiState.value)
      }

  @Test
  fun offlineRetainedRowsWarnButAnEmptyRetainedPayloadStaysUnavailable() =
      runTest(dispatcher) {
        createViewModel()
        runCurrent()
        assertTrue(ready().activities.isEmpty())
        observation.activityState.value =
            TripActivityState.Unavailable(observation.activityState.value.snapshot)
        runCurrent()
        assertEquals(ItineraryUiState.Unavailable, viewModel.uiState.value)

        observation.activities = listOf(activity("lunch", DAY_1.atTime(9, 0)))
        runCurrent()
        observation.activityState.value =
            TripActivityState.Unavailable(observation.activityState.value.snapshot)
        runCurrent()
        assertEquals(listOf("lunch"), ready().activities.map { it.id })
        assertTrue(ready().refreshFailed)

        observation.activities = listOf(activity("dinner", DAY_1.atTime(18, 0)))
        runCurrent()
        assertEquals(listOf("dinner"), ready().activities.map { it.id })
        assertFalse(ready().refreshFailed)
      }

  @Test
  fun stopsObservingWhenNobodyIsSubscribed() =
      runTest(dispatcher) {
        createViewModel()
        runCurrent()
        assertEquals(1, observation.activityState.subscriptionCount.value)
        assertEquals(1, votes.activeObservers)

        subscribers.cancel()
        dispatcher.scheduler.advanceTimeBy(5_001)
        runCurrent()
        assertEquals(0, observation.activityState.subscriptionCount.value)
        assertEquals(0, votes.activeObservers)
      }

  @Test
  fun countsSuggestionsWhoseCurrentVoteRoundIsOpen() =
      runTest(dispatcher) {
        val revoted = suggestionVote("revoted", VoteStatus.CLOSED, nextRound = "round-2")
        votes.snapshots.value =
            Result.success(
                listOf(
                    suggestionVote("open"),
                    suggestionVote("decided", VoteStatus.CLOSED),
                    revoted,
                    laterRound("revoted", "round-2"),
                    suggestionVote("pending-round", VoteStatus.CLOSED, nextRound = "late"),
                )
            )
        observation.activities =
            listOf("open", "decided", "revoted", "pending-round", "no-vote-yet").map {
              suggestion(it)
            } + suggestion("legacy").copy(linkedVoteId = null)
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()
        assertEquals(2, ready().waitingSuggestions)

        viewModel.selectDay(DAY_2)
        runCurrent()
        assertEquals(DAY_2, ready().selectedDay)
        assertEquals(2, ready().waitingSuggestions)
        assertEquals(1, observation.activityState.subscriptionCount.value)
        assertEquals(1, votes.activeObservers)
        assertEquals(1, votes.maximumObservers)

        viewModel.selectDay(DAY_1)
        runCurrent()

        // Closing the second round settles the revoted suggestion.
        votes.snapshots.value =
            Result.success(
                votes.snapshots.value.getOrThrow().map {
                  if (it.uid == "round-2") it.copy(status = VoteStatus.CLOSED) else it
                }
            )
        runCurrent()
        assertEquals(1, ready().waitingSuggestions)

        // The activity update may arrive before the vote update from a different listener.
        observation.activities =
            observation.activities.map {
              if (it.uid == "open") {
                val start = DAY_1.atTime(9, 0).toInstant(ZoneOffset.UTC)
                it.copy(
                    activityType = ActivityType.ACCEPTED,
                    startTime = Timestamp(start.epochSecond, start.nano),
                )
              } else it
            }
        runCurrent()
        assertEquals(0, ready().waitingSuggestions)
        assertEquals(listOf("open"), ready().activities.map { it.id })
      }

  @Test
  fun hidingActivitiesDoesNotChangeWhichVoteLineagesAreValid() =
      runTest(dispatcher) {
        val open = suggestion("open")
        val conflict =
            activity("conflict", DAY_1.atTime(9, 0)).copy(linkedVoteId = open.linkedVoteId)
        observation.activities = listOf(open, conflict)
        votes.snapshots.value = Result.success(listOf(suggestionVote("open")))
        val hidden = MutableStateFlow(setOf(conflict.uid))
        createViewModel(hidden = hidden)
        runCurrent()
        assertEquals(0, ready().waitingSuggestions)

        observation.activities = listOf(open)
        runCurrent()
        assertEquals(1, ready().waitingSuggestions)

        hidden.value = setOf(open.uid)
        runCurrent()
        assertEquals(0, ready().waitingSuggestions)
      }

  @Test
  fun anOpenRoundWithAMissingSuccessorOrUnacknowledgedChildDoesNotCount() =
      runTest(dispatcher) {
        val initial = suggestionVote("broken")
        val child = laterRound("broken", "round-2")
        observation.activities = listOf(suggestion("broken"))
        votes.snapshots.value = Result.success(listOf(initial.copy(nextRoundVoteId = child.uid)))
        createViewModel()
        runCurrent()
        assertEquals(0, ready().waitingSuggestions)

        votes.snapshots.value = Result.success(listOf(initial, child))
        runCurrent()
        assertEquals(0, ready().waitingSuggestions)

        votes.snapshots.value =
            Result.success(
                listOf(initial.copy(status = VoteStatus.CLOSED, nextRoundVoteId = child.uid), child)
            )
        runCurrent()
        assertEquals(1, ready().waitingSuggestions)

        observation.activityState.value = TripActivityState.Invalidated.PERMISSION_DENIED
        runCurrent()
        assertEquals(ItineraryUiState.TripNotFound, viewModel.uiState.value)
      }

  // The timeout turns an endless walk of the rounds into a failure instead of a hung build.
  @Test(timeout = CYCLE_TIMEOUT_MILLIS)
  fun cyclicRoundsDoNotCountAsWaiting() =
      runTest(dispatcher) {
        votes.snapshots.value =
            Result.success(
                listOf(
                    suggestionVote("loop", VoteStatus.CLOSED, nextRound = "round-2"),
                    laterRound("loop", "round-2")
                        .copy(
                            nextRoundVoteId = initialSuggestionVoteId("loop"),
                        ),
                )
            )
        observation.activities = listOf(suggestion("loop"))
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        assertEquals(0, ready().waitingSuggestions)
      }

  @Test
  fun aVoteFailureHidesTheCountWithoutWarningAboutThePlan() =
      runTest(dispatcher) {
        votes.snapshots.value = Result.success(listOf(suggestionVote("open")))
        observation.activities = listOf(activity("a", DAY_1.atTime(9, 0)), suggestion("open"))
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()
        assertEquals(1, ready().waitingSuggestions)

        val loaded = votes.snapshots.value
        votes.snapshots.value = Result.failure(IllegalStateException("unreadable vote"))
        runCurrent()
        assertEquals(0, ready().waitingSuggestions)
        assertEquals(listOf("a"), ready().activities.map { it.id })
        assertFalse(ready().refreshFailed)

        // Retry restarts the votes listener too, which brings the count back.
        votes.snapshots.value = loaded
        viewModel.retry()
        runCurrent()
        assertEquals(1, ready().waitingSuggestions)
        assertEquals(1, observation.retries)
        assertEquals(1, votes.activeObservers)
        assertEquals(1, votes.maximumObservers)
      }

  @Test
  fun votesFailingFromTheStartShowThePlanWithoutACount() =
      runTest(dispatcher) {
        votes.snapshots.value = Result.failure(IllegalStateException("denied"))
        observation.activities = listOf(activity("a", DAY_1.atTime(9, 0)), suggestion("open"))
        createViewModel()
        viewModel.setTripDates(DAY_1, DAY_2)
        runCurrent()

        assertEquals(listOf("a"), ready().activities.map { it.id })
        assertEquals(0, ready().waitingSuggestions)
        assertFalse(ready().refreshFailed)
      }

  private fun activity(
      id: String,
      start: LocalDateTime,
      type: ActivityType = ActivityType.ACCEPTED,
  ) = sampleActivity(id, tripId = TRIP_ID, startTime = start.atZone(ZONE).toInstant(), type = type)

  /** A suggestion and its initial vote, built exactly as suggestion creation stores them. */
  private fun suggestionPair(id: String) =
      ActivityDraft(id, null, TripLocation(38.7, -9.1, "Lisbon"), null, null)
          .newSuggestionPair(TRIP_ID, id, initialSuggestionVoteId(id), "alex")

  private fun suggestion(id: String) = suggestionPair(id).activity

  private fun suggestionVote(
      suggestionId: String,
      status: VoteStatus = VoteStatus.OPEN,
      nextRound: String? = null,
  ) = suggestionPair(suggestionId).vote.copy(status = status, nextRoundVoteId = nextRound)

  /** The second round of [suggestionId]'s vote, linked to its initial vote like a revote. */
  private fun laterRound(suggestionId: String, roundId: String) =
      suggestionPair(suggestionId)
          .vote
          .copy(
              uid = roundId,
              parentVoteId = initialSuggestionVoteId(suggestionId),
              round = 2,
              suggestionId = null,
          )

  private class ControlledActivityObservation : TripActivityObservation {
    override val activityState =
        MutableStateFlow<TripActivityState>(
            TripActivityState.Current(ActivitySnapshot(emptyList(), ActivitySnapshotSource.UNKNOWN))
        )
    var retries = 0
      private set

    var activities: List<Activity>
      get() = activityState.value.snapshot?.activities.orEmpty()
      set(value) {
        activityState.value =
            TripActivityState.Current(ActivitySnapshot(value, ActivitySnapshotSource.UNKNOWN))
      }

    override fun retryActivities() {
      retries++
      activityState.value = TripActivityState.Retrying(activityState.value.snapshot)
    }
  }

  private companion object {
    const val TRIP_ID = "trip"
    const val CYCLE_TIMEOUT_MILLIS = 10_000L
    val ZONE: ZoneId = ZoneId.of("Europe/Lisbon")
    val DAY_1: LocalDate = LocalDate.of(2026, 7, 11)
    val DAY_2: LocalDate = DAY_1.plusDays(1)
  }
}
