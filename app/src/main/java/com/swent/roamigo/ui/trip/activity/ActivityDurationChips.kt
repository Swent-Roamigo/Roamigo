// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.swent.roamigo.R
import com.swent.roamigo.ui.theme.Spacing
import java.time.Duration

/** The lengths offered as chips, covering most planned activities without a picker. */
internal val ACTIVITY_DURATION_PRESETS: List<Duration> =
    listOf(30L, 60L, 90L, 120L, 180L, 240L).map(Duration::ofMinutes)

/**
 * Lets the user pick how long the activity lasts among [ACTIVITY_DURATION_PRESETS]. Tapping the
 * selected chip again removes the end, since the end is optional.
 *
 * A [duration] that is not a preset, such as one stored before chips existed, gets its own selected
 * chip, so editing an activity never hides or silently changes its length.
 *
 * @param endText when the activity ends with the chosen duration, or `null` when unknown.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActivityDurationChips(
    duration: Duration?,
    endText: String?,
    onDurationChange: (Duration?) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
  val choices =
      if (duration == null || duration in ACTIVITY_DURATION_PRESETS) ACTIVITY_DURATION_PRESETS
      else (ACTIVITY_DURATION_PRESETS + duration).sorted()
  Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
    // Wraps instead of scrolling, so every choice stays visible on small displays.
    FlowRow(
        Modifier.testTag(ActivityFormTestTags.DURATION),
        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
    ) {
      choices.forEach { choice ->
        val selected = choice == duration
        val description = durationDescription(choice)
        FilterChip(
            selected = selected,
            onClick = { onDurationChange(if (selected) null else choice) },
            label = { Text(durationLabel(choice)) },
            enabled = enabled,
            modifier =
                Modifier.testTag(ActivityFormTestTags.durationChip(choice)).semantics {
                  contentDescription = description
                },
        )
      }
    }
    if (endText != null) {
      Text(
          endText,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier =
              Modifier.testTag(ActivityFormTestTags.DURATION_END).semantics {
                liveRegion = LiveRegionMode.Polite
              },
      )
    }
  }
}

/** A short chip label, such as "30 min", "2 h" or "1 h 30". */
@Composable
private fun durationLabel(duration: Duration): String {
  val hours = duration.toHours().toInt()
  val minutes = duration.toMinutesPart()
  return when {
    hours == 0 -> stringResource(R.string.activity_form_duration_minutes, minutes)
    minutes == 0 -> stringResource(R.string.activity_form_duration_hours, hours)
    else -> stringResource(R.string.activity_form_duration_hours_minutes, hours, minutes)
  }
}

/** The label read by accessibility services, with whole words instead of "h" and "min". */
@Composable
private fun durationDescription(duration: Duration): String {
  val hours = duration.toHours().toInt()
  val minutes = duration.toMinutesPart()
  val hoursText = pluralStringResource(R.plurals.activity_form_duration_hours_long, hours, hours)
  val minutesText =
      pluralStringResource(R.plurals.activity_form_duration_minutes_long, minutes, minutes)
  return when {
    hours == 0 -> minutesText
    minutes == 0 -> hoursText
    else -> stringResource(R.string.activity_form_duration_long, hoursText, minutesText)
  }
}
