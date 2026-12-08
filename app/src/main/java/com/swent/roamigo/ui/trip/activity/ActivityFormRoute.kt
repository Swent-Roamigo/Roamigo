// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import com.swent.roamigo.R
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.place.PlaceSearchAreaState
import com.swent.roamigo.model.place.PopularPlaceRepository
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.ui.components.DestructiveConfirmationDialog
import com.swent.roamigo.ui.components.rememberNotImplementedAction
import com.swent.roamigo.ui.placepicker.PlacePickerRoute

/**
 * Connects the activity form in [mode] to its repositories. The place is chosen with the full
 * screen place picker, which leaves the rest of the form untouched.
 *
 * In Edit mode, "Delete activity" asks for confirmation, then leaves the form through [onDelete],
 * which removes the activity with a short Undo. Without [onDelete], it gives the unfinished-action
 * feedback.
 *
 * @param tripRepository where the form reads the trip's destinations, which the place search looks
 *   around. The picker reads its area once, so it is not opened until they are known.
 * @param trip the trip shown in the header, whose dates decide the outside-trip warning.
 * @param onClose called when the user leaves, after confirming if they changed something.
 * @param onActivitySaved called once with the ID of the created or changed activity, when the
 *   screen is resumed.
 * @param onDelete called once the user confirmed deleting the edited activity, or `null` when the
 *   form cannot delete.
 * @param placePhotos adds photos to the place search results; `null` shows none.
 * @param popularPlaces suggests the best-known places of the trip's city before anything is typed;
 *   `null` suggests none.
 * @param viewModelFactory replaces the default factory, for tests.
 */
@Composable
fun ActivityFormRoute(
    activityRepository: ActivityRepository,
    tripRepository: TripRepository,
    placeRepository: PlaceRepository,
    mode: ActivityFormMode,
    trip: ActivityFormTrip,
    onClose: () -> Unit,
    onActivitySaved: (String) -> Unit,
    modifier: Modifier = Modifier,
    placePhotos: PlacePhotoRepository? = null,
    popularPlaces: PopularPlaceRepository? = null,
    onDelete: (() -> Unit)? = null,
    viewModelFactory: ViewModelProvider.Factory? = null,
    connectivityRepository: ConnectivityRepository? = null,
) {
  val factory =
      remember(activityRepository, tripRepository, mode, trip) {
        ActivityFormViewModel.factory(activityRepository, tripRepository, mode, trip)
      }
  val form: ActivityFormViewModel = viewModel(factory = viewModelFactory ?: factory)
  val state by form.uiState.collectAsStateWithLifecycle()
  val online = connectivityRepository?.isOnline?.collectAsStateWithLifecycle(initialValue = true)
  val overlayState = rememberSaveable { mutableStateOf<FormOverlay?>(null) }
  var overlay by overlayState
  val activeOverlay = overlay
  val latestOnDelete by rememberUpdatedState(onDelete)
  val notImplemented = rememberNotImplementedAction()
  val currentOnActivitySaved by rememberUpdatedState(onActivitySaved)
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  // The caller ignores navigation while the screen is not resumed, so a save that ends while the
  // app is in the background is kept until the user returns rather than consumed and lost.
  LaunchedEffect(state.pendingResult, lifecycle) {
    if (state.pendingResult == null) return@LaunchedEffect
    lifecycle.withResumed {
      when (val result = form.consumeResult()) {
        is ActivityFormResult.Saved -> currentOnActivitySaved(result.activityId)
        null -> Unit
      }
    }
  }
  val confirmingDelete = activeOverlay?.kind == FormOverlay.Kind.CallerConfirmation
  if (confirmingDelete && onDelete == null) {
    SideEffect { if (overlay === activeOverlay) overlay = null }
  }
  FormRouteContent(
      canOpenPicker = { form.uiState.value.canSave },
      canClose = { !form.uiState.value.isSaving },
      // Ask only about changes that can still be saved. Saved or removed activities can exit.
      needsDiscard = { form.uiState.value.let { it.isDirty && it.canSave } },
      onClose = onClose,
      discardMessage = R.string.activity_form_discard_message,
      overlayState = overlayState,
      picker = { closePicker ->
        val searchArea = state.placeSearchArea
        if (searchArea is PlaceSearchAreaState.Loading) {
          val description = stringResource(R.string.place_picker_area_loading)
          Box(
              modifier.fillMaxSize().semantics { contentDescription = description },
              Alignment.Center,
          ) {
            CircularProgressIndicator()
          }
          BackHandler(onBack = closePicker)
        } else if (mode is ActivityFormMode.Create && online?.value == false) {
          AlertDialog(
              onDismissRequest = closePicker,
              title = { Text(stringResource(R.string.activity_form_saved_places)) },
              text = {
                if (state.savedPlaces.isEmpty()) {
                  Text(stringResource(R.string.activity_form_no_saved_places))
                } else {
                  LazyColumn(Modifier.heightIn(max = 240.dp)) {
                    items(state.savedPlaces) { place ->
                      TextButton(
                          onClick = {
                            form.updatePlace(place)
                            closePicker()
                          }
                      ) {
                        Text(place.name)
                      }
                    }
                  }
                }
              },
              confirmButton = {
                TextButton(onClick = closePicker) { Text(stringResource(android.R.string.cancel)) }
              },
          )
        } else {
          val area = (searchArea as? PlaceSearchAreaState.Ready)?.area
          PlacePickerRoute(
              placeRepository = placeRepository,
              onPlacePicked = {
                form.updatePlace(it)
                closePicker()
              },
              onCancel = closePicker,
              modifier = modifier,
              initialLocation = state.fields.place,
              proximity = area?.proximity,
              countryCodes = area?.countryCodes.orEmpty(),
              // What the user typed as the activity's name is the best guess for the place.
              initialQuery = state.fields.name,
              placePhotos = placePhotos,
              popularPlaces = popularPlaces,
              city = area?.city,
              countryCode = area?.cityCountryCode,
          )
        }
      },
  ) { openPicker, close ->
    ActivityFormScreen(
        state = state,
        onNameChange = form::updateName,
        onDateChange = form::updateDate,
        onTimeChange = form::updateTime,
        onDurationChange = form::updateDuration,
        onPlaceClick = openPicker,
        onDescriptionChange = form::updateDescription,
        onSave = form::save,
        onClose = close,
        onDelete =
            if (onDelete == null) notImplemented
            else {
              {
                if (overlay == null && form.uiState.value.canSave && latestOnDelete != null) {
                  overlay = FormOverlay(FormOverlay.Kind.CallerConfirmation)
                }
              }
            },
        modifier = modifier,
    )
    if (confirmingDelete && onDelete != null) {
      DestructiveConfirmationDialog(
          title = stringResource(R.string.activity_form_delete_title),
          message = stringResource(R.string.activity_form_delete_message),
          confirmLabel = stringResource(R.string.activity_form_delete_confirm),
          dismissLabel = stringResource(R.string.activity_form_delete_keep),
          onConfirm = {
            if (overlay === activeOverlay) {
              overlay = null
              if (form.uiState.value.canSave) latestOnDelete?.invoke()
            }
          },
          onDismiss = { if (overlay === activeOverlay) overlay = null },
          confirmTestTag = ActivityFormTestTags.DELETE_CONFIRM,
      )
    }
  }
}
