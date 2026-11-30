// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.activity.ActivityRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Where loading the activity to edit stands. */
sealed interface EditActivityUiState {
  /** The activity to show in the form. */
  data class Loaded(val activity: Activity) : EditActivityUiState
}

/** The activity cannot be shown in the form yet, or at all; [EditActivityScreen] says why. */
sealed interface EditActivityUnavailable : EditActivityUiState {
  /** The activity is being read. */
  data object Loading : EditActivityUnavailable

  /** Reading failed, for example while offline; retrying may work. */
  data object Failed : EditActivityUnavailable

  /** The trip has no accepted activity with this ID, for example because it was removed. */
  data object NotFound : EditActivityUnavailable
}

/**
 * Reads the accepted activity [activityId] of [tripId] once, for [EditActivityRoute].
 *
 * Reading once means a change by another member while the form is open never replaces what the user
 * is typing.
 */
class EditActivityViewModel(
    private val repository: ActivityRepository,
    private val tripId: String,
    private val activityId: String,
) : ViewModel() {
  private val _uiState = MutableStateFlow<EditActivityUiState>(EditActivityUnavailable.Loading)
  /** The state [EditActivityRoute] renders. */
  val uiState: StateFlow<EditActivityUiState> = _uiState.asStateFlow()

  private var reading: Job? = null

  init {
    load()
  }

  /** Reads the activity again after a failure; ignored while reading or once it is loaded. */
  fun load() {
    if (reading?.isActive == true || _uiState.value is EditActivityUiState.Loaded) return
    _uiState.value = EditActivityUnavailable.Loading
    reading = viewModelScope.launch {
      _uiState.value =
          try {
            repository.getAcceptedActivity(tripId, activityId)?.let {
              EditActivityUiState.Loaded(it)
            } ?: EditActivityUnavailable.NotFound
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (callerBug: IllegalArgumentException) {
            // An invalid trip or activity ID is a programming error, which Retry could never fix.
            throw callerBug
          } catch (_: Exception) {
            EditActivityUnavailable.Failed
          }
    }
  }

  companion object {
    /** Builds the ViewModel of [EditActivityRoute]. */
    fun factory(repository: ActivityRepository, tripId: String, activityId: String) =
        viewModelFactory {
          initializer { EditActivityViewModel(repository, tripId, activityId) }
        }
  }
}
