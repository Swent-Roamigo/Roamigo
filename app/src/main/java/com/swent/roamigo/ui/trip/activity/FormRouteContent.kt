// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.activity

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.ui.components.DestructiveConfirmationDialog
import com.swent.roamigo.ui.placepicker.PlacePickerRoute

/** Hosts the full-screen picker, which leaves the rest of the form untouched. */
@Composable
internal fun FormRouteContent(
    placeRepository: PlaceRepository,
    place: TripLocation?,
    onPlacePicked: (TripLocation) -> Unit,
    canOpenPicker: () -> Boolean,
    canClose: () -> Boolean,
    needsDiscard: () -> Boolean,
    onClose: () -> Unit,
    discardMessage: Int,
    modifier: Modifier = Modifier,
    form: @Composable (openPicker: () -> Unit, close: () -> Unit) -> Unit,
) {
  val latestCanOpenPicker by rememberUpdatedState(canOpenPicker)
  var pickingPlace by rememberSaveable { mutableStateOf(false) }
  var confirmingDiscard by rememberSaveable { mutableStateOf(false) }
  if (pickingPlace) {
    PlacePickerRoute(
        placeRepository = placeRepository,
        initialLocation = place,
        onPlacePicked = {
          onPlacePicked(it)
          pickingPlace = false
        },
        onCancel = { pickingPlace = false },
        modifier = modifier,
    )
    return
  }
  val close: () -> Unit = {
    if (canClose()) {
      if (needsDiscard()) confirmingDiscard = true else onClose()
    }
  }
  BackHandler(onBack = close)
  form({ if (latestCanOpenPicker()) pickingPlace = true }, close)
  if (confirmingDiscard) {
    DestructiveConfirmationDialog(
        title = stringResource(R.string.activity_form_discard_title),
        message = stringResource(discardMessage),
        confirmLabel = stringResource(R.string.discard_changes_confirm),
        dismissLabel = stringResource(R.string.discard_changes_keep_editing),
        onConfirm = {
          confirmingDiscard = false
          if (canClose()) onClose()
        },
        onDismiss = { confirmingDiscard = false },
        confirmTestTag = ActivityFormTestTags.DISCARD_CONFIRM,
    )
  }
}
