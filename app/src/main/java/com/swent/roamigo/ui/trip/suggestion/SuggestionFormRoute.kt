// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import com.swent.roamigo.R
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.ui.placepicker.PlacePickerRoute
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.FormRouteContent

/**
 * Hosts the suggestion draft and delivers the confirmed repository result to its destination.
 *
 * [onAccountInvalidated] must navigate away without exposing the obsolete trip or draft. The
 * callback is delivered only while this destination is current and resumed.
 */
@Composable
internal fun SuggestionFormRoute(
    repository: SuggestionVoteRepository,
    placeRepository: PlaceRepository,
    tripId: String,
    trip: ActivityFormTrip,
    onClose: () -> Unit,
    isCurrent: () -> Boolean,
    onSaved: () -> Unit,
    session: SuggestionFormSession,
    onAccountInvalidated: () -> Unit,
) {
  val form: SuggestionFormViewModel =
      viewModel(factory = SuggestionFormViewModel.factory(repository, tripId, trip, session))
  val state by form.uiState.collectAsStateWithLifecycle()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val currentIsCurrent by rememberUpdatedState(isCurrent)
  val currentOnSaved by rememberUpdatedState(onSaved)
  val currentOnAccountInvalidated by rememberUpdatedState(onAccountInvalidated)
  if (state.accountInvalidated || !form.isOriginatingAccountCurrent()) {
    // A system Back while the invalidated form is leaving must not restore the old trip entry.
    BackHandler {}
    LaunchedEffect(lifecycle) {
      form.ensureOriginatingAccount()
      lifecycle.withResumed { if (currentIsCurrent()) currentOnAccountInvalidated() }
    }
    return
  }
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
      canOpenPicker = { form.ensureOriginatingAccount() && form.uiState.value.canSubmit },
      canClose = { form.ensureOriginatingAccount() && form.uiState.value.canClose },
      needsDiscard = { form.uiState.value.needsDiscard },
      onClose = onClose,
      discardMessage = R.string.suggestion_discard,
      picker = { closePicker ->
        PlacePickerRoute(
            placeRepository = placeRepository,
            initialLocation = state.fields.place,
            onPlacePicked = { place ->
              form.edit { it.copy(place = place) }
              closePicker()
            },
            onCancel = closePicker,
        )
      },
  ) { openPicker, close ->
    SuggestionFormScreen(
        state = state,
        onEdit = form::edit,
        onPlace = openPicker,
        onSubmit = form::submit,
        onClose = close,
    )
  }
}
