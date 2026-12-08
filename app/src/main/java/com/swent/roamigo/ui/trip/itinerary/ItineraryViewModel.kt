// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.itinerary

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
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.ui.trip.TripActivityObservation
import com.swent.roamigo.ui.trip.TripActivityState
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
import kotlinx.coroutines.flow.distinctUntilChanged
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
 * The repository listeners only run while the UI is subscribed. Dates use the [clock]'s zone, which
 * is also the zone used for the trip's start and end dates. The activities in [hiddenActivityIds],
 * whose removal is pending or stored, are left out.
 *
 * With [placePhotos], each row of the plan gets the photo of its place as it is found. A lookup is
 * asked once per place and activity name, so scrolling a row back into view does not repeat it, and
 * an activity whose place is changed is looked up again.
 */
class ItineraryViewModel(
    private val tripId: String,
    private val activityRepository: ActivityRepository,
    private val voteRepository: VoteRepository,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val hiddenActivityIds: Flow<Set<String>> = flowOf(emptySet()),
    private val placePhotos: PlacePhotoRepository? = null,
    private val activityObservation: TripActivityObservation? = null,
) : ViewModel() {
  private val tripDays = MutableStateFlow<List<LocalDate>>(emptyList())
  private val chosenDay = MutableStateFlow<LocalDate?>(null)
  private val attempts = MutableStateFlow(0)

  // The answers found so far, a missing photo included, and the lookups already started.
  private val photos = MutableStateFlow<Map<PhotoQuery, PlacePhoto?>>(emptyMap())
  private val requestedPhotos = mutableSetOf<PhotoQuery>()

  // The opening rule picks the day once; live updates then keep it on screen while it still exists,
  // so that adding or removing an activity elsewhere does not move the selection.
  private var shownDay: LocalDate? = null

  private val activities =
      activityObservation
          ?.activityState
          ?.map { LiveValue(it.snapshot?.activities, it is TripActivityState.Failed) }
          ?.distinctUntilChanged()
          ?: attempts.observeKeepingLast { activityRepository.observeActivities(tripId) }

  // Votes only feed the suggestion count. Their listener stops on any unreadable vote of the trip,
  // which Retry cannot fix, so a failure hides the count instead of warning about a plan that is
  // still up to date.
  private val votes = attempts.observeKeepingLast { voteRepository.observeVotes(tripId) }

  val uiState: StateFlow<ItineraryUiState> =
      combine(activities, votes, tripDays, chosenDay, hiddenActivityIds) {
              activities,
              votes,
              days,
              chosen,
              hidden ->
            val loaded = activities.value?.filterNot { it.uid in hidden }
            when {
              loaded != null ->
                  readyState(
                      loaded,
                      votes.value.takeUnless { votes.failed },
                      days,
                      chosen,
                      activities.failed,
                  )
              activities.failed -> ItineraryUiState.Error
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
          .stateIn(
              viewModelScope,
              SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
              ItineraryUiState.Loading,
          )

  /** Offers every day from [start] to [end] as a chip, even days with nothing planned. */
  fun setTripDates(start: LocalDate, end: LocalDate) {
    // A malformed range still offers its first day rather than no day at all.
    val last = if (end.isBefore(start)) start else end
    tripDays.value =
        generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
  }

  /** Shows the activities of [day]. */
  fun selectDay(day: LocalDate) {
    chosenDay.value = day
  }

  /** Restarts observation after a failure, and asks again for the photos that were not found. */
  fun retry() {
    requestedPhotos.removeAll(photos.value.filterValues { it == null }.keys)
    activityObservation?.retryActivities()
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

  // Legacy suggestions without a linked vote have nothing to vote on.
  private fun List<Activity>.suggestionVoteIds(): List<String> = mapNotNull {
    if (it.activityType == ActivityType.SUGGESTION) it.linkedVoteId else null
  }

  private fun readyState(
      activities: List<Activity>,
      votes: List<Vote>?,
      tripDays: List<LocalDate>,
      chosen: LocalDate?,
      failed: Boolean,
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
            .sortedWith(compareBy<PlanEntry> { it.start.toInstant() }.thenBy { it.activity.uid })
            .map {
              ItineraryActivity(
                  id = it.activity.uid,
                  name = it.activity.name,
                  location = it.activity.location,
                  startTime = it.start.toLocalTime(),
              )
            }
    // While the votes are unknown, no suggestion is known to be waiting.
    val waitingSuggestions =
        votes?.let { activities.suggestionVoteIds().countSuggestionsWithOpenRound(it) } ?: 0
    return ItineraryUiState.Ready(
        days,
        selected,
        rows,
        entries.isNotEmpty(),
        failed,
        waitingSuggestions,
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

  private data class PlanEntry(val activity: Activity, val start: ZonedDateTime)

  companion object {
    /**
     * How long the plan keeps listening after leaving the screen, so a quick tab switch doesn't
     * restart it.
     */
    internal const val STOP_TIMEOUT_MILLIS = 5_000L

    /**
     * Creates the ViewModel for [tripId] backed by [activityRepository] and [voteRepository],
     * leaving out the activities in [hiddenActivityIds].
     */
    fun factory(
        tripId: String,
        activityRepository: ActivityRepository,
        voteRepository: VoteRepository,
        hiddenActivityIds: Flow<Set<String>>,
        placePhotos: PlacePhotoRepository? = null,
        activityObservation: TripActivityObservation? = null,
    ): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        ItineraryViewModel(
            tripId,
            activityRepository,
            voteRepository,
            hiddenActivityIds = hiddenActivityIds,
            placePhotos = placePhotos,
            activityObservation = activityObservation,
        )
      }
    }
  }
}

/**
 * Counts the suggestions, given by the IDs of their initial votes, whose current round is still
 * open. A revote continues the suggestion's vote through [Vote.nextRoundVoteId].
 */
private fun List<String>.countSuggestionsWithOpenRound(votes: List<Vote>): Int {
  val votesById = votes.associateBy { it.uid }
  return count { initialVoteId ->
    currentRound(initialVoteId, votesById)?.status == VoteStatus.OPEN
  }
}

private fun currentRound(initialVoteId: String, votesById: Map<String, Vote>): Vote? {
  var vote = votesById[initialVoteId] ?: return null
  val visited = mutableSetOf(vote.uid)
  while (true) {
    // A next round that has not arrived yet leaves the latest known round as the current one.
    val next = vote.nextRoundVoteId?.let(votesById::get) ?: return vote
    if (!visited.add(next.uid)) return vote
    vote = next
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
