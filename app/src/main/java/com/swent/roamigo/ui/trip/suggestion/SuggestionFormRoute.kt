// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import com.swent.roamigo.R
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.FormRouteContent

/** Hosts the suggestion draft and delivers the confirmed repository result to its destination. */
@Composable
internal fun SuggestionFormRoute(
    repository: SuggestionVoteRepository,
    placeRepository: PlaceRepository,
    tripId: String,
    trip: ActivityFormTrip,
    onClose: () -> Unit,
    isCurrent: () -> Boolean,
    onSaved: () -> Unit,
) {
  val factory =
      remember(repository, tripId, trip) {
        SuggestionFormViewModel.factory(repository, tripId, trip)
      }
  val form: SuggestionFormViewModel = viewModel(factory = factory)
  val state by form.uiState.collectAsStateWithLifecycle()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val currentIsCurrent by rememberUpdatedState(isCurrent)
  val currentOnSaved by rememberUpdatedState(onSaved)
  val result = state.pendingResult
  // Keep a background completion pending until navigation can handle it synchronously.
  LaunchedEffect(result, lifecycle) {
    if (result is SuggestionFormResult.Saved) {
      lifecycle.withResumed {
        if (currentIsCurrent() && form.consumeSaved() != null) currentOnSaved()
      }
    }
  }
  FormRouteContent(
      placeRepository = placeRepository,
      place = state.fields.place,
      onPlacePicked = { place -> form.edit { it.copy(place = place) } },
      canClose = { form.uiState.value.canClose },
      needsDiscard = { form.uiState.value.needsDiscard },
      onClose = onClose,
      discardMessage = R.string.suggestion_discard,
  ) { openPicker, close ->
    SuggestionFormScreen(
        state = state,
        onEdit = form::edit,
        onPlace = { if (form.uiState.value.canSubmit) openPicker() },
        onSubmit = form::submit,
        onClose = close,
    )
  }
}
