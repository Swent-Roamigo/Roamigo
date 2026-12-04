// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.activity

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.swent.roamigo.R
import com.swent.roamigo.ui.components.DestructiveConfirmationDialog

private enum class FormOverlay {
  None,
  PlacePicker,
  DiscardConfirmation,
}

/**
 * Keeps the active picker or discard prompt across state restoration. The caller owns the draft and
 * supplies the picker content, including Back handling while the picker is shown.
 *
 * The picker and close policies are read at action time because a callback queued by the form can
 * run after its ViewModel has started saving.
 */
@Composable
internal fun FormRouteContent(
    canOpenPicker: () -> Boolean,
    canClose: () -> Boolean,
    needsDiscard: () -> Boolean,
    onClose: () -> Unit,
    @StringRes discardMessage: Int,
    picker: @Composable (closePicker: () -> Unit) -> Unit,
    form: @Composable (openPicker: () -> Unit, close: () -> Unit) -> Unit,
) {
  var overlay by rememberSaveable { mutableStateOf(FormOverlay.None) }
  val latestCanOpenPicker by rememberUpdatedState(canOpenPicker)
  val latestCanClose by rememberUpdatedState(canClose)
  val latestNeedsDiscard by rememberUpdatedState(needsDiscard)
  val latestOnClose by rememberUpdatedState(onClose)

  if (overlay == FormOverlay.PlacePicker) {
    picker { if (overlay == FormOverlay.PlacePicker) overlay = FormOverlay.None }
    return
  }

  val close: () -> Unit = {
    if (overlay == FormOverlay.None && latestCanClose()) {
      if (latestNeedsDiscard()) overlay = FormOverlay.DiscardConfirmation else latestOnClose()
    }
  }
  BackHandler(onBack = close)
  form(
      {
        if (overlay == FormOverlay.None && latestCanOpenPicker()) overlay = FormOverlay.PlacePicker
      },
      close,
  )
  if (overlay == FormOverlay.DiscardConfirmation) {
    DestructiveConfirmationDialog(
        title = stringResource(R.string.activity_form_discard_title),
        message = stringResource(discardMessage),
        confirmLabel = stringResource(R.string.discard_changes_confirm),
        dismissLabel = stringResource(R.string.discard_changes_keep_editing),
        onConfirm = {
          if (overlay == FormOverlay.DiscardConfirmation) {
            overlay = FormOverlay.None
            if (latestCanClose()) latestOnClose()
          }
        },
        onDismiss = { overlay = FormOverlay.None },
        confirmTestTag = ActivityFormTestTags.DISCARD_CONFIRM,
    )
  }
}
