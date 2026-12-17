// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.swent.roamigo.model.destination.DestinationPhoto
import com.swent.roamigo.model.destination.DestinationRepository
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.sortedByStartDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * ViewModel responsible for loading trips and exposing [TripOverviewMapUiState].
 *
 * With a [destinationRepository] each trip also gets the photo kept for its first destination. It
 * reads kept photos only, so it never searches or waits on the network, and the list is shown
 * before any photo arrives.
 */
class TripOverviewMapViewModel(
    private val tripRepository: TripRepository,
    private val destinationRepository: DestinationRepository? = null,
) : ViewModel() {
  private val _uiState = MutableStateFlow(TripOverviewMapUiState(isLoading = true))
  val uiState: StateFlow<TripOverviewMapUiState> = _uiState.asStateFlow()

  private var loadTripsJob: Job? = null
  private var photosJob: Job? = null

  // What was found for each city, misses included, so a reload does not ask again.
  private val photosByDestination = mutableMapOf<String, DestinationPhoto?>()

  init {
    loadTrips()
  }

  /** Loads trip markers, cancelling any previous load so only the latest request updates the UI. */
  fun loadTrips() {
    loadTripsJob?.cancel()
    photosJob?.cancel()
    loadTripsJob = viewModelScope.launch {
      _uiState.value = _uiState.value.copy(isLoading = true, errorMessage = null)
      val result = runCatching { tripRepository.getTrips() }
      result.fold(
          onSuccess = { trips ->
            // One pin per trip, at its first destination: the trip's own Map tab shows the rest.
            // The trip list follows the marker order, and the repository returns trips unordered.
            val markers =
                trips.sortedByStartDate().mapNotNull { it.toTripMarkerUiStates().firstOrNull() }
            _uiState.value = TripOverviewMapUiState(markers = markers, isLoading = false)
            loadPhotos(trips)
          },
          onFailure = { error ->
            if (error is CancellationException) throw error
            _uiState.value =
                TripOverviewMapUiState(
                    markers = emptyList(),
                    isLoading = false,
                    errorMessage = error.localizedMessage,
                )
          },
      )
    }
  }

  private fun loadPhotos(trips: List<Trip>) {
    val repository = destinationRepository ?: return
    // The row names the first destination, so that is the city whose photo it shows.
    val ids = trips.mapNotNull { trip ->
      trip.destinations.firstOrNull()?.destinationId?.let { trip.uid to it }
    }
    if (ids.isEmpty()) return
    photosJob = viewModelScope.launch {
      for ((_, id) in ids) {
        if (id in photosByDestination) continue
        photosByDestination[id] =
            try {
              repository.findCachedPhoto(id)
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Exception) {
              // A photo is only decoration: the row stays usable without one. The failure is not
              // remembered, so a reload can recover; only answers, including "none", are kept.
              continue
            }
      }
      val photos = buildMap {
        ids.forEach { (tripId, id) -> photosByDestination[id]?.let { put(tripId, it) } }
      }
      _uiState.value = _uiState.value.copy(photos = photos)
    }
  }
}
