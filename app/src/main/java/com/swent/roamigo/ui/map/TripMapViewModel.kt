// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.map

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.swent.roamigo.model.photo.PhotoRepository
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import com.swent.roamigo.model.trip.activity.ActivitySnapshotSource
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.ui.photos.PhotographerNamesState
import com.swent.roamigo.ui.trip.TripActivityObservation
import com.swent.roamigo.ui.trip.TripActivityState
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Loads a trip and implements [TripActivityObservation], sharing its activities across all trip
 * tabs. The activity listener starts after a successful trip load and runs until the scope is
 * cleared, the listener fails or is retried. Gallery photos are observed separately.
 *
 * The viewport covers destinations, activities and suggestions. Member profiles may load later.
 * Gallery photos load only once the map has been shown, see [onMapShown], since the trip screen
 * creates this ViewModel for every tab.
 *
 * @param tripId identifier of the trip to show.
 * @param tripRepository the repository providing the user's trips.
 * @param activityRepository the repository providing live activity and suggestion updates.
 * @param userRepository the repository providing the members' profiles.
 * @param photoRepository the repository providing the trip's gallery photos.
 * @param zone time zone in which activity and suggestion times are shown.
 */
class TripMapViewModel(
    private val tripId: String,
    private val tripRepository: TripRepository,
    private val activityRepository: ActivityRepository,
    private val userRepository: UserRepository,
    private val photoRepository: PhotoRepository,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel(), TripActivityObservation {
  private val _uiState = MutableStateFlow<TripMapUiState>(TripMapUiState.Loading)
  val uiState: StateFlow<TripMapUiState> = _uiState.asStateFlow()
  private val _lastConfirmedAt = MutableStateFlow<Instant?>(null)
  val lastConfirmedAt: StateFlow<Instant?> = _lastConfirmedAt.asStateFlow()

  private val _activityState = MutableStateFlow<TripActivityState>(TripActivityState.Loading)
  override val activityState: StateFlow<TripActivityState> = _activityState.asStateFlow()
  private val activityListener = Mutex()

  private var tripLoadJob: Job? = null
  private var activitiesObserveJob: Job? = null
  private var photosObserveJob: Job? = null
  private var profilesJob: Job? = null
  private var photosRequested = false

  init {
    retryTrip()
  }

  /**
   * Loads the trip again and resets [activityState] to [TripActivityState.Loading]. Only the latest
   * load can update the UI.
   *
   * The trip is shown as soon as it is fetched, with fallback information for every member.
   * Activities and member profiles load independently. Activity failures leave the trip usable and
   * can be retried separately.
   */
  fun retryTrip() {
    tripLoadJob?.cancel()
    activitiesObserveJob?.cancel()
    photosObserveJob?.cancel()
    profilesJob?.cancel()
    _uiState.value = TripMapUiState.Loading
    publishActivities(TripActivityState.Loading)
    tripLoadJob = viewModelScope.launch {
      try {
        val plan = tripRepository.readTripPlan(tripId)
        val trip =
            when (val result = plan.trip) {
              is TripReadResult.ServerConfirmed -> result.value
              is TripReadResult.Cached -> result.value
              else -> null
            }
        currentCoroutineContext().ensureActive()
        _lastConfirmedAt.value = plan.lastConfirmedAt
        if (trip == null) {
          val unavailableOffline = plan.trip == TripReadResult.UnavailableOffline
          _uiState.value =
              if (unavailableOffline) {
                TripMapUiState.Error(TRIP_UNAVAILABLE_OFFLINE_MESSAGE, unavailableOffline = true)
              } else {
                TripMapUiState.Error(TRIP_NOT_FOUND_MESSAGE, notFound = true)
              }
          return@launch
        }
        val loaded =
            TripMapUiState.Loaded(
                trip = trip,
                viewport =
                    tripMapViewportOf(
                        trip.destinations.map { MapCoordinate(it.latitude, it.longitude) }
                    ),
                members =
                    trip.memberIds.associateWith { userId -> memberDisplayInfo(userId, null) },
                photographerNamesState = PhotographerNamesState.LOADING,
            )
        _uiState.value = loaded
        observeActivities()
        if (photosRequested) observePhotos()

        loadMemberProfiles(trip.memberIds)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        // Repository messages can expose backend details, so users only see a fixed message.
        Log.w(TAG, "Could not load trip $tripId", e)
        _uiState.value = TripMapUiState.Error(LOAD_FAILED_MESSAGE)
      }
    }
  }

  /** Refreshes the current plan without hiding its loaded state while the request is in flight. */
  fun refreshTrip() {
    if (_uiState.value !is TripMapUiState.Loaded) return
    tripLoadJob?.cancel()
    tripLoadJob = viewModelScope.launch {
      try {
        val plan = tripRepository.readTripPlan(tripId)
        val trip =
            when (val result = plan.trip) {
              is TripReadResult.ServerConfirmed -> result.value
              is TripReadResult.Cached -> result.value
              else -> null
            } ?: return@launch
        currentCoroutineContext().ensureActive()
        _lastConfirmedAt.value = plan.lastConfirmedAt
        updateLoaded { loaded ->
          loaded.copy(
              trip = trip,
              members =
                  trip.memberIds.associateWith {
                    loaded.members[it] ?: memberDisplayInfo(it, null)
                  },
              resolvedMemberNames = loaded.resolvedMemberNames?.filterKeys { it in trip.memberIds },
          )
        }
        loadMemberProfiles(trip.memberIds)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        Log.w(TAG, "Could not refresh trip $tripId", e)
      }
    }
  }

  /**
   * Restarts activity and suggestion observation without reloading the trip.
   *
   * Cancels the previous observer and preserves the trip, members and existing markers while
   * loading or on failure. Calls made before the trip is loaded have no effect.
   */
  override fun retryActivities() {
    if (_uiState.value !is TripMapUiState.Loaded) return
    publishActivities(TripActivityState.Retrying(displaySnapshot()))
    observeActivities()
  }

  private fun observeActivities() {
    activitiesObserveJob?.cancel()
    activitiesObserveJob = viewModelScope.launch {
      // Wait for listener cleanup even if several retries cancel waiting jobs in quick succession.
      activityListener.withLock {
        try {
          activityRepository.observeActivitySnapshots(tripId).collect { result ->
            currentCoroutineContext().ensureActive()
            val state =
                when (result) {
                  is TripReadResult.ServerConfirmed ->
                      TripActivityState.Current(
                          result.value.copy(source = ActivitySnapshotSource.SERVER_CONFIRMED)
                      )
                  is TripReadResult.Cached ->
                      TripActivityState.Current(result.value.withoutConfirmation())
                  TripReadResult.UnavailableOffline ->
                      TripActivityState.Unavailable(displaySnapshot())
                  TripReadResult.PermissionDenied -> TripActivityState.Invalidated.PERMISSION_DENIED
                  TripReadResult.SignedOut -> TripActivityState.Invalidated.SIGNED_OUT
                }
            publishActivities(state)
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          currentCoroutineContext().ensureActive()
          Log.w(TAG, "Could not load activities for trip $tripId", e)
          publishActivities(TripActivityState.Failed(displaySnapshot()))
        }
      }
    }
  }

  private fun displaySnapshot(): ActivitySnapshot? =
      _activityState.value.snapshot?.withoutConfirmation()

  private fun publishActivities(state: TripActivityState) {
    val previous = _activityState.value.snapshot?.activities
    val activities = state.snapshot?.activities
    _activityState.value = state
    val status =
        when (state) {
          TripActivityState.Loading,
          is TripActivityState.Retrying -> ActivitiesLoadState.LOADING
          is TripActivityState.Current -> ActivitiesLoadState.LOADED
          is TripActivityState.Unavailable -> ActivitiesLoadState.UNAVAILABLE
          is TripActivityState.Failed -> ActivitiesLoadState.ERROR
          is TripActivityState.Invalidated -> ActivitiesLoadState.INVALIDATED
        }
    updateLoaded { loaded ->
      if (activities == previous) loaded.copy(activitiesLoadState = status)
      else {
        val markers = activities.orEmpty().toTripMarkerUiStates(zone)
        val coordinates =
            (loaded.trip.destinations.map { MapCoordinate(it.latitude, it.longitude) } +
                    markers.map { MapCoordinate(it.latitude, it.longitude) })
                .distinct()
        loaded.copy(
            activityMarkers = markers,
            viewport = tripMapViewportOf(coordinates),
            selectedActivityId =
                loaded.selectedActivityId?.takeIf { id -> markers.any { it.id == id } },
            activitiesLoadState = status,
        )
      }
    }
  }

  /**
   * Restarts photo observation, retaining current markers during loading and failure.
   *
   * Calls before the trip loads have no effect.
   */
  fun retryPhotos() {
    if (_uiState.value !is TripMapUiState.Loaded) return
    observePhotos()
  }

  /**
   * Starts observing the gallery the first time the map is shown, so opening another tab of the
   * trip does not download its photos. Later calls have no effect: once started, photos are
   * restarted only by [retryPhotos] or [retryTrip].
   */
  fun onMapShown() {
    photosRequested = true
    if (_uiState.value is TripMapUiState.Loaded && photosObserveJob == null) {
      observePhotos()
    }
  }

  /**
   * Opens the photo group at [coordinate] in the viewer. Coordinates without a current group are
   * ignored, e.g. a tap on a marker removed by a gallery update.
   */
  fun selectPhotoGroup(coordinate: MapCoordinate) {
    updateLoaded { state ->
      if (state.photoMarkers.any { it.coordinate == coordinate }) {
        state.copy(selectedPhotoCoordinate = coordinate)
      } else {
        state
      }
    }
  }

  /** Closes the photo viewer and returns to the map. */
  fun closePhotoViewer() {
    updateLoaded { it.copy(selectedPhotoCoordinate = null) }
  }

  /**
   * Opens the popup of the activity or suggestion whose marker has [markerId], replacing any open
   * one. IDs without a current marker are ignored, e.g. a tap on a marker removed by an update.
   */
  fun selectActivity(markerId: String) {
    updateLoaded { state ->
      if (state.activityMarkers.any { it.id == markerId }) {
        state.copy(selectedActivityId = markerId)
      } else {
        state
      }
    }
  }

  /** Closes the activity popup, if one is open. */
  fun clearActivitySelection() {
    updateLoaded { it.copy(selectedActivityId = null) }
  }

  private fun observePhotos() {
    photosObserveJob?.cancel()
    photosObserveJob = viewModelScope.launch {
      updateLoaded { it.copy(photosLoadState = PhotosLoadState.LOADING) }
      try {
        photoRepository.tripPhotos(tripId).collect { photos ->
          currentCoroutineContext().ensureActive()
          val markers = photos.toPhotoMarkerUiStates()
          updateLoaded { it.withPhotoMarkers(markers) }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        Log.w(TAG, "Could not load photos for trip $tripId", e)
        updateLoaded { it.copy(photosLoadState = PhotosLoadState.ERROR) }
      }
    }
  }

  /** Applies [transform] to the state while it shows this trip, and leaves other states alone. */
  private inline fun updateLoaded(
      crossinline transform: (TripMapUiState.Loaded) -> TripMapUiState.Loaded
  ) {
    _uiState.update { state ->
      if (state is TripMapUiState.Loaded && state.trip.uid == tripId) transform(state) else state
    }
  }

  /**
   * Loads the profiles of [memberIds] in a job of its own, so that a failed trip refresh cannot
   * cancel it and leave the names loading. Only the latest load may update the names.
   */
  private fun loadMemberProfiles(memberIds: List<String>) {
    profilesJob?.cancel()
    updateLoaded { it.copy(photographerNamesState = PhotographerNamesState.LOADING) }
    profilesJob = viewModelScope.launch { refreshMemberProfiles(memberIds) }
  }

  private suspend fun refreshMemberProfiles(memberIds: List<String>) {
    val profiles = loadProfiles(memberIds)
    currentCoroutineContext().ensureActive()
    if (profiles == null) {
      // A failed read is not the same as a member without a profile: it is told apart, the names
      // already known are kept, and they are read again when the trip is refreshed, e.g. online.
      updateLoaded { it.copy(photographerNamesState = PhotographerNamesState.UNAVAILABLE) }
      return
    }
    updateLoaded { loaded ->
      val members = memberIds.associateWith { id ->
        profiles[id]?.let { memberDisplayInfo(id, it) }
            ?: loaded.members[id]
            ?: memberDisplayInfo(id, null)
      }
      val names =
          profiles
              .mapNotNull { (id, user) ->
                user.displayName.trim().takeIf { it.isNotEmpty() }?.let { id to it }
              }
              .toMap()
      loaded.copy(
          members = members,
          resolvedMemberNames =
              (loaded.resolvedMemberNames.orEmpty().filterKeys { it !in profiles } + names)
                  .filterKeys { it in memberIds },
          photographerNamesState = PhotographerNamesState.LOADED,
      )
    }
  }

  /** The members' profiles, keyed by user ID, or null when they could not be read. */
  private suspend fun loadProfiles(memberIds: List<String>): Map<String, User>? =
      try {
        userRepository.getUsers(memberIds.toSet()).associateBy { it.uid }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // Keep the last successful profiles, or leave voter avatars hidden until a refresh.
        null
      }

  companion object {

    internal const val TRIP_NOT_FOUND_MESSAGE = "This trip could not be found."

    internal const val TRIP_UNAVAILABLE_OFFLINE_MESSAGE = "This trip is unavailable offline."

    internal const val LOAD_FAILED_MESSAGE = "Unable to load the trip."

    private const val TAG = "TripMapViewModel"

    /**
     * Creates a factory that supplies the dependencies required by [TripMapViewModel].
     *
     * @param tripId identifier of the trip to show.
     * @param tripRepository the repository providing the user's trips.
     * @param activityRepository the repository providing live activity and suggestion updates.
     * @param userRepository the repository providing the members' profiles.
     * @param photoRepository the repository providing the trip's gallery photos.
     * @return a factory capable of creating [TripMapViewModel] instances.
     */
    fun factory(
        tripId: String,
        tripRepository: TripRepository,
        activityRepository: ActivityRepository,
        userRepository: UserRepository,
        photoRepository: PhotoRepository,
    ): ViewModelProvider.Factory =
        object : ViewModelProvider.Factory {

          @Suppress("UNCHECKED_CAST")
          override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(TripMapViewModel::class.java)) {
              return TripMapViewModel(
                  tripId = tripId,
                  tripRepository = tripRepository,
                  activityRepository = activityRepository,
                  userRepository = userRepository,
                  photoRepository = photoRepository,
              )
                  as T
            }

            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
          }
        }
  }
}

private fun ActivitySnapshot.withoutConfirmation(): ActivitySnapshot =
    if (source == ActivitySnapshotSource.SERVER_CONFIRMED)
        copy(source = ActivitySnapshotSource.UNKNOWN)
    else this

/**
 * Shows the latest gallery [markers]. The open group stays selected only while it is still in the
 * gallery, so the viewer closes when its photos are removed.
 */
private fun TripMapUiState.Loaded.withPhotoMarkers(
    markers: List<PhotoMarkerUiState>
): TripMapUiState.Loaded =
    copy(
        photoMarkers = markers,
        photosLoadState = PhotosLoadState.LOADED,
        selectedPhotoCoordinate =
            selectedPhotoCoordinate?.takeIf { selected ->
              markers.any { it.coordinate == selected }
            },
    )

/**
 * Builds the display information of a trip member.
 *
 * @param userId identifier of the member.
 * @param user profile of the member, or null if it could not be found.
 * @return the member's name and avatar, falling back to their user ID's initial and the default
 *   avatar.
 */
internal fun memberDisplayInfo(userId: String, user: User?): MemberDisplayInfo {
  val displayName =
      user?.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: userId.take(1).uppercase()
  return MemberDisplayInfo(
      displayName = displayName,
      initial = displayName.take(1).uppercase(),
      avatarUrl = user?.profilePictureUrl?.takeIf { it.isNotBlank() },
  )
}
