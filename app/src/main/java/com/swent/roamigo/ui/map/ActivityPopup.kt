// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mapbox.geojson.Point
import com.mapbox.maps.ViewAnnotationAnchor
import com.mapbox.maps.extension.compose.annotation.ViewAnnotation
import com.mapbox.maps.viewannotation.annotationAnchors
import com.mapbox.maps.viewannotation.geometry
import com.mapbox.maps.viewannotation.viewAnnotationOptions
import com.swent.roamigo.R
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.rememberDayFormatter
import com.swent.roamigo.ui.components.rememberTimeFormatter
import com.swent.roamigo.ui.theme.Spacing
import java.time.LocalDateTime

/**
 * The popup of the tapped [activity], attached to its coordinate so that it moves with the map
 * instead of taking a strip of the screen, which landscape has no room for.
 */
@Composable
internal fun ActivityPopupAnnotation(
    activity: TripMarkerUiState,
    onDirectionsClick: () -> Unit,
) {
  val gapPx = with(LocalDensity.current) { ActivityPopupGap.toPx().toDouble() }
  ViewAnnotation(
      options =
          viewAnnotationOptions {
            geometry(Point.fromLngLat(activity.longitude, activity.latitude))
            // The pin stands above its point, so the popup hangs below it. Near the left or right
            // edge of the map, Mapbox shifts it sideways instead of cutting it off. Mapbox's
            // positive offsets point up.
            annotationAnchors(
                {
                  anchor(ViewAnnotationAnchor.TOP)
                  offsetY(-gapPx)
                },
                {
                  anchor(ViewAnnotationAnchor.TOP_LEFT)
                  offsetY(-gapPx)
                },
                {
                  anchor(ViewAnnotationAnchor.TOP_RIGHT)
                  offsetY(-gapPx)
                },
            )
            // The popup is what the user is looking at, so other markers never hide it.
            allowOverlap(true)
            priority(ACTIVITY_POPUP_PRIORITY)
          }
  ) {
    ActivityPopup(
        marker = activity,
        onDirectionsClick = onDirectionsClick,
    )
  }
}

/**
 * What the group knows about the [marker]'s activity or suggestion above its Directions action,
 * kept narrow so that it stays compact on tablets. A suggestion says so, and its time reads as
 * proposed because the group has not agreed on it yet.
 */
@Composable
internal fun ActivityPopup(
    marker: TripMarkerUiState,
    onDirectionsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
  Surface(
      modifier =
          modifier.widthIn(max = ActivityPopupMaxWidth).testTag(C.Tag.trip_map_activity_popup),
      shape = MaterialTheme.shapes.medium,
      color = MaterialTheme.colorScheme.surface,
      shadowElevation = Spacing.extraSmall,
  ) {
    Column(
        modifier = Modifier.padding(horizontal = Spacing.cardPadding, vertical = Spacing.medium),
        verticalArrangement = Arrangement.spacedBy(Spacing.small),
    ) {
      ActivityPopupDetails(marker)
      Button(
          onClick = onDirectionsClick,
          modifier = Modifier.testTag(C.Tag.trip_map_activity_directions),
      ) {
        Text(stringResource(R.string.trip_map_activity_directions))
      }
    }
  }
}

private val ActivityPopupGap = 4.dp
private val ActivityPopupMaxWidth = 260.dp

@Composable
private fun ActivityPopupDetails(marker: TripMarkerUiState) {
  val isSuggestion = marker.kind == TripMarkerKind.SUGGESTION
  val time =
      marker.start?.let { start ->
        val span = timeSpan(start, marker.end)
        if (isSuggestion) stringResource(R.string.trip_map_suggestion_proposed_time, span) else span
      }
  Column(verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
    if (isSuggestion) {
      Text(
          text = stringResource(R.string.trip_map_suggestion_label),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.primary,
      )
    }
    Text(
        text = marker.title,
        style = MaterialTheme.typography.titleSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    // Activities are often named after their place, which would then be read twice.
    if (!marker.locationName.equals(marker.title, ignoreCase = true)) {
      PopupDetail(marker.locationName, maxLines = 1)
    }
    time?.let { PopupDetail(it, maxLines = 1) }
    marker.snippet?.takeIf { it.isNotBlank() }?.let { PopupDetail(it, maxLines = 2) }
  }
}

/**
 * When the activity takes place, such as "Sat, 12 Dec · 17:30". An end on the same day adds only
 * its time ("17:30–19:00"); an end on a later day repeats the day so the span cannot be misread.
 */
@Composable
private fun timeSpan(start: LocalDateTime, end: LocalDateTime?): String {
  val dayFormatter = rememberDayFormatter()
  val timeFormatter = rememberTimeFormatter()
  val startDay = dayFormatter.format(start)
  val startClock = timeFormatter.format(start)
  return when {
    end == null -> stringResource(R.string.trip_map_activity_time, startDay, startClock)
    end.toLocalDate() == start.toLocalDate() ->
        stringResource(
            R.string.trip_map_activity_time,
            startDay,
            stringResource(R.string.trip_map_time_range, startClock, timeFormatter.format(end)),
        )
    else ->
        stringResource(
            R.string.trip_map_date_time_range,
            stringResource(R.string.trip_map_activity_time, startDay, startClock),
            stringResource(
                R.string.trip_map_activity_time,
                dayFormatter.format(end),
                timeFormatter.format(end),
            ),
        )
  }
}

@Composable
private fun PopupDetail(text: String, maxLines: Int) {
  Text(
      text = text,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      maxLines = maxLines,
      overflow = TextOverflow.Ellipsis,
  )
}
