// AI assistance was used for implementation support.
package com.swent.roamigo.ui.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.swent.roamigo.R

/**
 * Asks the user whether to leave a form and lose its unsaved draft, with the same Discard and Keep
 * editing buttons in every form.
 *
 * @param title what is discarded, as a question.
 * @param message what the user loses by discarding.
 * @param onDiscard called when the user discards the draft.
 * @param onKeepEditing called when the user goes back to the form, including when the dialog is
 *   dismissed.
 * @param discardTestTag the test tag of the Discard button.
 * @param modifier applied to the dialog.
 */
@Composable
fun DiscardChangesDialog(
    @StringRes title: Int,
    @StringRes message: Int,
    onDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
    discardTestTag: String,
    modifier: Modifier = Modifier,
) {
  DestructiveConfirmationDialog(
      title = stringResource(title),
      message = stringResource(message),
      confirmLabel = stringResource(R.string.discard_changes_confirm),
      dismissLabel = stringResource(R.string.discard_changes_keep_editing),
      onConfirm = onDiscard,
      onDismiss = onKeepEditing,
      confirmTestTag = discardTestTag,
      modifier = modifier,
  )
}
