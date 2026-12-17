// AI assistance was used for implementation support.
package com.swent.roamigo.ui.components

import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * A text action for destructive operations, shared by confirmation dialogs and standalone actions.
 *
 * The caller supplies a localized label and owns confirmation and execution of the action. Disabled
 * actions use the standard Material disabled content color and cannot be activated.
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
  TextButton(
      onClick = onClick,
      enabled = enabled,
      modifier = modifier,
      colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
  ) {
    Text(label)
  }
}
