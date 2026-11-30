// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.R
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.ui.theme.Spacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Loads the accepted activity [activityId] of [tripId], then shows it in the activity form in Edit
 * mode.
 *
 * The activity is read once: a change by another member while the form is open does not replace
 * what the user is typing.
 *
 * @param trip the trip shown in the form header.
 * @param onClose called when the user leaves without saving, or when the activity cannot be opened.
 * @param onActivitySaved called once with the ID of the changed activity.
 */
@Composable
fun EditActivityRoute(
    activityRepository: ActivityRepository,
    placeRepository: PlaceRepository,
    tripId: String,
    activityId: String,
    trip: ActivityFormTrip,
    onClose: () -> Unit,
    onActivitySaved: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
  val loader: EditActivityViewModel =
      viewModel(factory = EditActivityViewModel.factory(activityRepository, tripId, activityId))
  val state by loader.uiState.collectAsStateWithLifecycle()
  when (val loaded = state) {
    is EditActivityUiState.Loaded ->
        ActivityFormRoute(
            activityRepository = activityRepository,
            placeRepository = placeRepository,
            mode = ActivityFormMode.Edit(tripId, loaded.activity),
            trip = trip,
            onClose = onClose,
            onActivitySaved = onActivitySaved,
            modifier = modifier,
        )
    else -> EditActivityLoadScreen(loaded, onRetry = loader::load, onClose = onClose, modifier)
  }
}

/** Shows that the edited activity is loading, or why it cannot be opened. */
@Composable
internal fun EditActivityLoadScreen(
    state: EditActivityUiState,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
  Column(
      modifier.fillMaxSize().padding(Spacing.screenPadding).testTag(EditActivityTestTags.SCREEN),
      verticalArrangement = Arrangement.spacedBy(Spacing.medium, Alignment.CenterVertically),
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    when (state) {
      EditActivityUiState.Loading -> {
        CircularProgressIndicator()
        Text(stringResource(R.string.activity_edit_loading))
      }
      EditActivityUiState.Failed -> {
        Text(stringResource(R.string.activity_edit_load_failed), textAlign = TextAlign.Center)
        Button(onClick = onRetry, modifier = Modifier.testTag(EditActivityTestTags.RETRY)) {
          Text(stringResource(R.string.itinerary_retry))
        }
      }
      EditActivityUiState.NotFound ->
          Text(stringResource(R.string.activity_edit_not_found), textAlign = TextAlign.Center)
      is EditActivityUiState.Loaded -> Unit
    }
    if (state != EditActivityUiState.Loading) {
      TextButton(onClick = onClose, modifier = Modifier.testTag(EditActivityTestTags.CLOSE)) {
        Text(stringResource(R.string.activity_edit_back))
      }
    }
  }
}

/** Test tags of [EditActivityLoadScreen]. */
object EditActivityTestTags {
  const val SCREEN = "edit_activity_load_screen"
  const val RETRY = "edit_activity_retry"
  const val CLOSE = "edit_activity_close"
}

/** Where loading the edited activity stands. */
sealed interface EditActivityUiState {
  /** The activity is being read. */
  data object Loading : EditActivityUiState

  /** Reading failed, for example while offline; retrying may work. */
  data object Failed : EditActivityUiState

  /** The trip has no accepted activity with this ID, for example because it was removed. */
  data object NotFound : EditActivityUiState

  /** The activity to show in the form. */
  data class Loaded(val activity: Activity) : EditActivityUiState
}

/** Reads the activity [activityId] of [tripId] once, for [EditActivityRoute]. */
class EditActivityViewModel(
    private val repository: ActivityRepository,
    private val tripId: String,
    private val activityId: String,
) : ViewModel() {
  private val _uiState = MutableStateFlow<EditActivityUiState>(EditActivityUiState.Loading)
  /** The state [EditActivityRoute] renders. */
  val uiState: StateFlow<EditActivityUiState> = _uiState.asStateFlow()

  init {
    load()
  }

  /** Reads the activity again, after a failure; ignored once it is loaded. */
  fun load() {
    if (_uiState.value is EditActivityUiState.Loaded) return
    _uiState.value = EditActivityUiState.Loading
    viewModelScope.launch {
      _uiState.value =
          try {
            repository
                .observeActivities(tripId)
                .first()
                .find { it.uid == activityId && it.activityType == ActivityType.ACCEPTED }
                ?.let { EditActivityUiState.Loaded(it) } ?: EditActivityUiState.NotFound
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            EditActivityUiState.Failed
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
