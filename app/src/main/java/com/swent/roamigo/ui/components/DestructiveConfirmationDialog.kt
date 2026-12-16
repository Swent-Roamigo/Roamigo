// AI assistance was used for implementation support.
package com.swent.roamigo.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/**
 * Asks the user to confirm an action that cannot be undone, such as discarding a draft.
 *
 * @param title the action, as a question.
 * @param message what the user loses by confirming.
 * @param confirmLabel the label of the destructive button, shown in the error color.
 * @param dismissLabel the label of the button that cancels the action.
 * @param onConfirm called when the user confirms the action; `null` hides the destructive button,
 *   for when confirming can no longer succeed.
 * @param onDismiss called when the user cancels, including when the dialog is dismissed.
 * @param confirmTestTag the test tag of the destructive button.
 * @param confirmEnabled whether the destructive button can be pressed, e.g. not while it runs.
 * @param dismissEnabled whether the user can cancel, e.g. not once a request cannot be called back.
 */
@Composable
fun DestructiveConfirmationDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: (() -> Unit)?,
    onDismiss: () -> Unit,
    confirmTestTag: String,
    modifier: Modifier = Modifier,
    confirmEnabled: Boolean = true,
    dismissEnabled: Boolean = true,
) {
  AlertDialog(
      onDismissRequest = { if (dismissEnabled) onDismiss() },
      title = { Text(title) },
      text = { Text(message) },
      confirmButton = {
        if (onConfirm != null) {
          DestructiveTextButton(
              label = confirmLabel,
              onClick = onConfirm,
              enabled = confirmEnabled,
              modifier = Modifier.testTag(confirmTestTag),
          )
        }
      },
      dismissButton = {
        TextButton(onClick = onDismiss, enabled = dismissEnabled) { Text(dismissLabel) }
      },
      modifier = modifier,
  )
}

/**
 * A text action for destructive operations, shared by confirmation dialogs and standalone actions.
 *
 * The caller supplies a localized label and owns confirmation and execution of the action. Disabled
 * actions retain their label but cannot be activated.
 *
 * @param label the visible action label.
 * @param onClick called when the enabled action is activated.
 * @param modifier caller-provided layout and semantics, including test tags.
 * @param enabled whether the action can be activated.
 */
@Composable
internal fun DestructiveTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
  TextButton(onClick = onClick, enabled = enabled, modifier = modifier) {
    Text(
        label,
        color =
            if (enabled) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}
