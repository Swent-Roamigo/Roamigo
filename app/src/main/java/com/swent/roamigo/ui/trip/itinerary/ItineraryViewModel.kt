// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.itinerary

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.atZone
import com.swent.roamigo.model.place.PlacePhoto
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.ActivitySyncFailure
import com.swent.roamigo.model.trip.activity.ActivitySyncState
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.trip.voting.resolveSuggestionVoteLineages
import com.swent.roamigo.ui.trip.TripActivityObservation
import com.swent.roamigo.ui.trip.TripActivityState
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Observes a trip's accepted activities and groups them by local day for the Plan tab, and counts
 * the suggestions whose vote is still open.
 *
 * Activities come from [activityObservation]. The vote listener runs while the UI is subscribed.
 * Dates use the [clock]'s zone, including the trip's start and end dates. The activities in
 * [hiddenActivityIds], whose removal is pending or stored, are left out.
 *
 * With [placePhotos], each row of the plan gets the photo of its place as it is found. A lookup is
 * asked once per place and activity name, so scrolling a row back into view does not repeat it, and
 * an activity whose place is changed is looked up again.
 *
 * With [activityRepository], each row also tells when the server refused the latest change of the
 * activity saved offline, until the user dismisses it.
 */
class ItineraryViewModel(
    private val tripId: String,
    private val activityObservation: TripActivityObservation,
    private val voteRepository: VoteRepository,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val hiddenActivityIds: Flow<Set<String>> = flowOf(emptySet()),
    private val placePhotos: PlacePhotoRepository? = null,
    private val activityRepository: ActivityRepository? = null,
) : ViewModel() {
  private val tripDays = MutableStateFlow<List<LocalDate>>(emptyList())
  private val chosenDay = MutableStateFlow<LocalDate?>(null)
  private val attempts = MutableStateFlow(0)

  // The answers found so far, a missing photo included, and the lookups already started.
  private val photos = MutableStateFlow<Map<PhotoQuery, PlacePhoto?>>(emptyMap())
  private val requestedPhotos = mutableSetOf<PhotoQuery>()

  private val dismissFailed = MutableStateFlow(false)

  // The opening rule picks the day once; live updates then keep it on screen while it still exists,
  // so that adding or removing an activity elsewhere does not move the selection.
  private var shownDay: LocalDate? = null

  private val activities = activityObservation.activityState

  // Votes only feed the suggestion count. Their listener stops on any unreadable vote of the trip,
  // which Retry cannot fix, so a failure hides the count instead of warning about a plan that is
  // still up to date.
  private val votes = attempts.observeKeepingLast { voteRepository.observeVotes(tripId) }

  private val plan =
      combine(activities, votes) { latestActivities, latestVotes ->
        // Cached data can populate this browsing hint. Actions and confirmed absence require
        // independent freshness and eligibility checks.
        val openSuggestionIds =
            latestVotes.value
                ?.takeUnless { latestVotes.failed }
                ?.let {
                  resolveSuggestionVoteLineages(
                          tripId,
                          latestActivities.snapshot?.activities.orEmpty(),
                          it,
                      )
                      .currentRoundsByActivityId
                      .filterValues { vote -> vote.status == VoteStatus.OPEN }
                      .keys
                }
                .orEmpty()
        PlanInputs(latestActivities, openSuggestionIds)
      }

  private val rejections: StateFlow<Map<String, Rejection>> =
      (activityRepository?.observeSyncState(tripId) ?: flowOf(ActivitySyncState()))
          .map { it.rejectionsByActivity() }
          .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyMap())

  val uiState: StateFlow<ItineraryUiState> =
      combine(plan, tripDays, chosenDay, hiddenActivityIds, rejections) {
              inputs,
              days,
              chosen,
              hidden,
              rejected ->
            val activityState = inputs.activities
            val loaded = activityState.snapshot?.activities?.filterNot { it.uid in hidden }
            val unavailable = activityState is TripActivityState.Unavailable
            val failed = activityState is TripActivityState.Failed
            when {
              activityState is TripActivityState.Invalidated -> ItineraryUiState.TripNotFound
              unavailable && loaded.isNullOrEmpty() -> ItineraryUiState.Unavailable
              loaded != null -> {
                val waiting = loaded.count {
                  it.activityType == ActivityType.SUGGESTION && it.uid in inputs.openSuggestionIds
                }
                readyState(loaded, waiting, days, chosen, failed || unavailable, rejected)
              }
              failed -> ItineraryUiState.Error
              else -> ItineraryUiState.Loading
            }
          }
          .onEach { state -> if (state is ItineraryUiState.Ready) state.activities.requestPhotos() }
          .combine(photos) { state, found ->
            if (state is ItineraryUiState.Ready) {
              state.copy(
                  activities = state.activities.map { it.copy(photo = found[it.photoQuery]) }
              )
            } else {
              state
            }
          }
          .combine(dismissFailed) { state, failed ->
            if (state is ItineraryUiState.Ready) state.copy(dismissFailed = failed) else state
          }
          .stateIn(
              viewModelScope,
              SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS, replayExpirationMillis = 0),
              ItineraryUiState.Loading,
          )

  /** Offers every day from [start] to [end] as a chip, even days with nothing planned. */
  fun setTripDates(start: LocalDate, end: LocalDate) {
    // A malformed range still offers its first day rather than no day at all.
    val last = if (end.isBefore(start)) start else end
    tripDays.value =
        generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
  }

  /** Forgets the refused changes of the activity [activityId] once the user has read them. */
  fun dismissSyncFailure(activityId: String) =
      dismiss(rejections.value[activityId]?.operationIds.orEmpty())

  /** Forgets the refused changes whose activity is not in the plan. */
  fun dismissUnplacedSyncFailures() {
    val plan = uiState.value as? ItineraryUiState.Ready ?: return
    dismiss(plan.unplacedFailures)
  }

  /** Forgets that a dismissal failed once the user was told, so it is not told again. */
  fun onDismissFailureShown() {
    dismissFailed.value = false
  }

  private fun dismiss(operationIds: Set<String>) {
    val repository = activityRepository ?: return
    if (operationIds.isEmpty()) return
    // An earlier failure no longer holds while this attempt runs.
    dismissFailed.value = false
    viewModelScope.launch {
      try {
        repository.dismissSyncFailures(tripId, operationIds)
      } catch (e: IOException) {
        // The failure stays on screen, so the user can dismiss it again.
        Log.w(TAG, "Could not dismiss refused changes", e)
        dismissFailed.value = true
      }
    }
  }

  /** Shows the activities of [day]. */
  fun selectDay(day: LocalDate) {
    chosenDay.value = day
  }

  /** Restarts observation after a failure, and asks again for the photos that were not found. */
  fun retry() {
    requestedPhotos.removeAll(photos.value.filterValues { it == null }.keys)
    activityObservation.retryActivities()
    attempts.value++
  }

  private fun List<ItineraryActivity>.requestPhotos() {
    val repository = placePhotos ?: return
    for (query in map { it.photoQuery }) {
      if (!requestedPhotos.add(query)) continue
      viewModelScope.launch {
        val photo =
            repository.findPhoto(
                query.placeName,
                query.activityName,
                query.latitude,
                query.longitude,
            )
        photos.update { it + (query to photo) }
      }
    }
  }

  private fun List<Activity>.toPlanEntries(): List<PlanEntry> = mapNotNull { activity ->
    // Accepted activities always have a start; skip legacy documents that do not.
    val start = activity.startTime ?: return@mapNotNull null
    if (activity.activityType != ActivityType.ACCEPTED) return@mapNotNull null
    PlanEntry(activity, start.atZone(clock.zone))
  }

  private fun readyState(
      activities: List<Activity>,
      waitingSuggestions: Int,
      tripDays: List<LocalDate>,
      chosen: LocalDate?,
      failed: Boolean,
      rejected: Map<String, Rejection>,
  ): ItineraryUiState.Ready {
    val entries = activities.toPlanEntries()
    val byDay = entries.groupBy { it.start.toLocalDate() }
    val days = (tripDays + byDay.keys).distinct().sorted()
    val today = LocalDate.now(clock)
    val selected =
        (chosen ?: shownDay)?.takeIf { it in days }
            ?: today.takeIf { it in tripDays }
            ?: byDay.keys.minOrNull()
            ?: days.firstOrNull()
    // Until the trip dates arrive, today can't count as a trip day, so the choice can't hold yet.
    if (tripDays.isNotEmpty()) shownDay = selected
    val rows =
        byDay[selected]
            .orEmpty()
            .sortedWith(
                compareBy<PlanEntry> { it.start.toInstant() }
                    // Activities at the same time stay in the order they were added.
                    .thenBy { it.activity.creationTime }
                    .thenBy { it.activity.uid }
            )
            .map {
              ItineraryActivity(
                  id = it.activity.uid,
                  name = it.activity.name,
                  location = it.activity.location,
                  startTime = it.start.toLocalTime(),
                  syncFailure = rejected[it.activity.uid]?.failure,
              )
            }
    val planIds = entries.map { it.activity.uid }.toSet()
    return ItineraryUiState.Ready(
        days,
        selected,
        rows,
        entries.isNotEmpty(),
        failed,
        waitingSuggestions,
        rejected.filterKeys { it !in planIds }.values.flatMap { it.operationIds }.toSet(),
    )
  }

  /** What a photo lookup depends on, so that an edited activity is looked up again. */
  private data class PhotoQuery(
      val placeName: String,
      val activityName: String,
      val latitude: Double,
      val longitude: Double,
  )

  private val ItineraryActivity.photoQuery: PhotoQuery
    get() = PhotoQuery(location.name, name, location.latitude, location.longitude)

  private data class PlanInputs(
      val activities: TripActivityState,
      val openSuggestionIds: Set<String>,
  )

  private data class PlanEntry(val activity: Activity, val start: ZonedDateTime)

  /** Why the latest change of an activity was refused, and every refused change of it. */
  private data class Rejection(val failure: ActivitySyncFailure, val operationIds: Set<String>)

  // A later change the server confirmed supersedes an earlier refusal, so only the latest counts.
  private fun ActivitySyncState.rejectionsByActivity(): Map<String, Rejection> =
      outcomes
          .groupBy { it.activityId }
          .mapNotNull { (activityId, changes) ->
            val failure = changes.last().failure ?: return@mapNotNull null
            val refused = changes.filter { it.failure != null }.map { it.operationId }.toSet()
            activityId to Rejection(failure, refused)
          }
          .toMap()

  companion object {
    /**
     * How long the plan keeps listening after leaving the screen, so a quick tab switch doesn't
     * restart it.
     */
    internal const val STOP_TIMEOUT_MILLIS = 5_000L

    /**
     * Creates the ViewModel for [tripId] backed by the shared [activityObservation] and
     * [voteRepository], leaving out the activities in [hiddenActivityIds].
     */
    fun factory(
        tripId: String,
        activityObservation: TripActivityObservation,
        voteRepository: VoteRepository,
        hiddenActivityIds: Flow<Set<String>>,
        placePhotos: PlacePhotoRepository? = null,
        activityRepository: ActivityRepository?,
    ): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        ItineraryViewModel(
            tripId,
            activityObservation,
            voteRepository,
            hiddenActivityIds = hiddenActivityIds,
            placePhotos = placePhotos,
            activityRepository = activityRepository,
        )
      }
    }
  }
}

/**
 * The latest value of a live source, or `null` before the first one, and whether its updates have
 * stopped after a failure.
 */
private data class LiveValue<T>(val value: T?, val failed: Boolean)

/**
 * Collects [source] and starts it again each time this counter changes, as a retry. A failure keeps
 * the last value and only sets [LiveValue.failed], so the screen can keep showing it with a
 * warning; the next attempt clears the flag.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private fun <T> Flow<Int>.observeKeepingLast(source: () -> Flow<T>): Flow<LiveValue<T>> =
    flatMapLatest {
      source()
          .map<T, (LiveValue<T>) -> LiveValue<T>> { value -> { LiveValue(value, false) } }
          .onStart { emit { it.copy(failed = false) } }
          .catch { emit { it.copy(failed = true) } }
    }
    // Each event is a change to the previous state, so a failure cannot erase the last value.
    .runningFold(LiveValue<T>(value = null, failed = false)) { last, change -> change(last) }

private const val TAG = "ItineraryViewModel"
