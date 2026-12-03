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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.R
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.ui.theme.Spacing

/**
 * Loads the accepted activity [activityId] of [tripId], then shows it in the activity form in Edit
 * mode.
 *
 * The form needs the stored activity to start: [ActivityFormMode.Edit] fills its fields, keeps an
 * unchanged start instant and the activity's length from it. So this route reads the activity first
 * and only then hands it to [ActivityFormRoute], which does everything else, including saving, the
 * place picker and the discard confirmation.
 *
 * @param trip the trip shown in the form header.
 * @param onClose called when the user leaves without saving, or when the activity cannot be opened.
 * @param onActivitySaved called once with the ID of the changed activity.
 * @param onActivityDeleted called once the user confirmed deleting the activity.
 */
@Composable
fun EditActivityRoute(
    activityRepository: ActivityRepository,
    tripRepository: TripRepository,
    placeRepository: PlaceRepository,
    tripId: String,
    activityId: String,
    trip: ActivityFormTrip,
    onClose: () -> Unit,
    onActivitySaved: (String) -> Unit,
    onActivityDeleted: (Activity) -> Unit,
    modifier: Modifier = Modifier,
) {
  val loader: EditActivityViewModel =
      viewModel(factory = EditActivityViewModel.factory(activityRepository, tripId, activityId))
  val state by loader.uiState.collectAsStateWithLifecycle()
  when (val current = state) {
    is EditActivityUiState.Loaded ->
        ActivityFormRoute(
            activityRepository = activityRepository,
            tripRepository = tripRepository,
            placeRepository = placeRepository,
            mode = ActivityFormMode.Edit(tripId, current.activity),
            trip = trip,
            onClose = onClose,
            onActivitySaved = onActivitySaved,
            modifier = modifier,
            onDelete = { onActivityDeleted(current.activity) },
        )
    is EditActivityUnavailable ->
        EditActivityScreen(current, onRetry = loader::load, onClose = onClose, modifier)
  }
}

/** Shows that the activity to edit is loading, or why it cannot be opened. */
@Composable
internal fun EditActivityScreen(
    state: EditActivityUnavailable,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
  Column(
      modifier
          .fillMaxSize()
          .padding(Spacing.screenPadding)
          .testTag(ActivityFormTestTags.EDIT_LOAD_SCREEN),
      verticalArrangement = Arrangement.spacedBy(Spacing.medium, Alignment.CenterVertically),
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    when (state) {
      EditActivityUnavailable.Loading -> {
        CircularProgressIndicator()
        Text(stringResource(R.string.activity_edit_loading))
      }
      EditActivityUnavailable.Failed -> {
        Text(stringResource(R.string.activity_edit_load_failed), textAlign = TextAlign.Center)
        Button(
            onClick = onRetry,
            modifier = Modifier.testTag(ActivityFormTestTags.EDIT_LOAD_RETRY),
        ) {
          Text(stringResource(R.string.activity_edit_retry))
        }
      }
      EditActivityUnavailable.NotFound ->
          Text(stringResource(R.string.activity_edit_not_found), textAlign = TextAlign.Center)
    }
    // Leaving is always possible, but offered as a button only once loading has stopped.
    if (state != EditActivityUnavailable.Loading) {
      TextButton(
          onClick = onClose,
          modifier = Modifier.testTag(ActivityFormTestTags.EDIT_LOAD_CLOSE),
      ) {
        Text(stringResource(R.string.activity_edit_back))
      }
    }
  }
}
