// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.activity

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.swent.roamigo.R
import com.swent.roamigo.ui.components.DestructiveConfirmationDialog
import java.io.Serializable

// Each opening has its own identity so callbacks cannot affect a later opening of the same overlay.
/**
 * What covers the activity form: a picker or a dialog. It is saved with the state so the form
 * returns to it after process death.
 */
internal class FormOverlay(val kind: Kind) : Serializable {
  /** What can be shown above the form. */
  enum class Kind {
    PlacePicker,
    DiscardConfirmation,
    CallerConfirmation,
  }
}

/**
 * Keeps the active picker or discard prompt across state restoration. The caller owns the draft and
 * supplies the picker content, including Back handling while the picker is shown. A caller with its
 * own confirmation can supply [overlayState] and render that prompt inside [form].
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
    overlayState: MutableState<FormOverlay?> = rememberSaveable { mutableStateOf(null) },
    form: @Composable (openPicker: () -> Unit, close: () -> Unit) -> Unit,
) {
  var overlay by overlayState
  val activeOverlay = overlay
  val latestCanOpenPicker by rememberUpdatedState(canOpenPicker)
  val latestCanClose by rememberUpdatedState(canClose)
  val latestNeedsDiscard by rememberUpdatedState(needsDiscard)
  val latestOnClose by rememberUpdatedState(onClose)

  if (activeOverlay?.kind == FormOverlay.Kind.PlacePicker) {
    picker { if (overlay === activeOverlay) overlay = null }
    return
  }

  val close: () -> Unit = {
    if (overlay == null && latestCanClose()) {
      if (latestNeedsDiscard()) {
        overlay = FormOverlay(FormOverlay.Kind.DiscardConfirmation)
      } else {
        latestOnClose()
      }
    }
  }
  BackHandler(onBack = close)
  form(
      {
        if (overlay == null && latestCanOpenPicker()) {
          overlay = FormOverlay(FormOverlay.Kind.PlacePicker)
        }
      },
      close,
  )
  if (activeOverlay?.kind == FormOverlay.Kind.DiscardConfirmation) {
    DestructiveConfirmationDialog(
        title = stringResource(R.string.activity_form_discard_title),
        message = stringResource(discardMessage),
        confirmLabel = stringResource(R.string.discard_changes_confirm),
        dismissLabel = stringResource(R.string.discard_changes_keep_editing),
        onConfirm = {
          if (overlay === activeOverlay) {
            overlay = null
            if (latestCanClose()) latestOnClose()
          }
        },
        onDismiss = { if (overlay === activeOverlay) overlay = null },
        confirmTestTag = ActivityFormTestTags.DISCARD_CONFIRM,
    )
  }
}
