// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import com.swent.roamigo.R
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.ui.components.DestructiveConfirmationDialog
import com.swent.roamigo.ui.placepicker.PlacePickerRoute
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip

/** Hosts the form and its place picker, and forwards confirmed creation to the navigation layer. */
@Composable
internal fun SuggestionFormRoute(
    repository: SuggestionVoteRepository,
    placeRepository: PlaceRepository,
    tripId: String,
    trip: ActivityFormTrip,
    onClose: () -> Unit,
    onSaved: () -> Unit,
) {
  val form: SuggestionFormViewModel =
      viewModel(
          factory =
              remember(repository, tripId, trip) {
                SuggestionFormViewModel.factory(repository, tripId, trip)
              }
      )
  val state by form.uiState.collectAsStateWithLifecycle()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val currentOnSaved by rememberUpdatedState(onSaved)
  LaunchedEffect(state.submission, lifecycle) {
    if (state.submission == SuggestionSubmission.SAVED) {
      lifecycle.withResumed { if (form.consumeSaved()) currentOnSaved() }
    }
  }

  var pickingPlace by rememberSaveable { mutableStateOf(false) }
  var discarding by rememberSaveable { mutableStateOf(false) }
  if (pickingPlace) {
    PlacePickerRoute(
        placeRepository = placeRepository,
        initialLocation = state.fields.place,
        onPlacePicked = { place ->
          form.edit { it.copy(place = place) }
          pickingPlace = false
        },
        onCancel = { pickingPlace = false },
    )
  } else {
    val close: () -> Unit = {
      val current = form.uiState.value
      if (current.canClose) {
        if (current.needsDiscard) discarding = true else onClose()
      }
    }
    BackHandler(onBack = close)
    SuggestionFormScreen(
        state,
        form::edit,
        { if (form.uiState.value.canSubmit) pickingPlace = true },
        form::submit,
        close,
    )
    if (discarding) {
      DestructiveConfirmationDialog(
          title = stringResource(R.string.activity_form_discard_title),
          message = stringResource(R.string.suggestion_discard),
          confirmLabel = stringResource(R.string.discard_changes_confirm),
          dismissLabel = stringResource(R.string.discard_changes_keep_editing),
          onConfirm = {
            discarding = false
            if (form.uiState.value.canClose) onClose()
          },
          onDismiss = { discarding = false },
          confirmTestTag = SuggestionFormTags.DISCARD,
      )
    }
  }
}
