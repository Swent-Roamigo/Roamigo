// AI assistance was used for implementation support.
package com.swent.roamigo.ui.heatmap

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.resources.C

/** A small card with the user's travel heatmap that opens the full map when clicked. */
@Composable
fun TravelHeatmapPreview(
    uiState: TravelHeatmapUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val description = stringResource(R.string.heatmap_open)

  val counts = (uiState as? TravelHeatmapUiState.Success)?.visitCounts.orEmpty()

  Box(
      modifier =
          modifier
              .fillMaxWidth()
              .testTag(C.Tag.trip_history_world_map)
              .semantics { contentDescription = description }
              .clickable(onClick = onClick),
  ) {
    DottedWorldMap(visitCounts = counts)

    when (uiState) {
      TravelHeatmapUiState.Loading -> {
        val loadingDescription = stringResource(R.string.heatmap_loading)

        CircularProgressIndicator(
            modifier =
                Modifier.align(Alignment.Center)
                    .size(28.dp)
                    .testTag(C.Tag.heatmap_loading)
                    .semantics { stateDescription = loadingDescription },
        )
      }

      TravelHeatmapUiState.Error -> {
        Text(
            text = stringResource(R.string.heatmap_load_error),
            modifier = Modifier.align(Alignment.Center).testTag(C.Tag.heatmap_error),
            color = MaterialTheme.colorScheme.error,
        )
      }

      is TravelHeatmapUiState.Success -> Unit
    }
  }
}
