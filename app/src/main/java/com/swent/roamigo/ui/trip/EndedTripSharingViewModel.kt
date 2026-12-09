// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.trip

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.location.LocationRepository
import com.swent.roamigo.model.location.LocationSharingException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Stops sharing the user's location with a trip that has ended, when the trip map is not open to do
 * it, and tells the trip screen when the stop failed so that the user can try again.
 *
 * @param tripId identifier of the ended trip.
 * @param locationRepository the repository whose sharing is stopped.
 */
class EndedTripSharingViewModel(
    private val tripId: String,
    private val locationRepository: LocationRepository,
) : ViewModel() {

  private val _stopFailed = MutableStateFlow(false)

  /** Whether the last attempt to stop the sharing failed. */
  val stopFailed: StateFlow<Boolean> = _stopFailed.asStateFlow()

  private var stopJob: Job? = null

  /**
   * Stops the sharing. Once a stop succeeded or while one runs, later calls do nothing, so that the
   * screen can ask again, e.g. after a configuration change, without stopping twice. After a
   * failure, a call tries again.
   */
  fun stopSharing() {
    if (stopJob != null && !_stopFailed.value) return
    _stopFailed.value = false
    stopJob = viewModelScope.launch {
      try {
        locationRepository.stopSharing(tripId)
      } catch (e: LocationSharingException) {
        Log.w(TAG, "Could not stop sharing for an ended trip", e)
        _stopFailed.value = true
      }
    }
  }

  companion object {
    private const val TAG = "EndedTripSharing"

    internal fun factory(tripId: String, locationRepository: () -> LocationRepository) =
        viewModelFactory {
          initializer { EndedTripSharingViewModel(tripId, locationRepository()) }
        }
  }
}
