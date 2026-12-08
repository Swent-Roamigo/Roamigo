// AI assistance was used for implementation support.
package com.swent.roamigo.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The sizes the tile is drawn at, so the screens that show it agree. */
object IconTileDefaults {
  /** Beside a row of text, such as an option in the Add menu. */
  val Size = 40.dp

  /** Above the text of an empty screen. */
  val EmptyStateSize = 64.dp
}

/**
 * A round tile with a decorative [icon]. It carries no content description because the text next to
 * it already says what it means.
 */
@Composable
fun IconTile(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tileSize: Dp = IconTileDefaults.Size,
) {
  Surface(
      modifier = modifier.size(tileSize),
      shape = CircleShape,
      color = MaterialTheme.colorScheme.surfaceVariant,
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(
          imageVector = icon,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(tileSize / 2),
      )
    }
  }
}
