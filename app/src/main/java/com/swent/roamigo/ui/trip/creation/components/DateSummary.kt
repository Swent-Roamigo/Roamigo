// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
package com.swent.roamigo.ui.trip.creation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swent.roamigo.R
import com.swent.roamigo.ui.trip.creation.CreateTripUiState
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Test tags of [DateSummary]. */
internal object DateSummaryTestTags {
  const val DATE_RANGE = "c2_date_range"
  const val DURATION_SUMMARY = "c2_duration_summary"
}

/** The chosen date range and its length, or a prompt while the end date is still missing. */
@Composable
internal fun DateSummary(state: CreateTripUiState, modifier: Modifier = Modifier) {
  val dateFormatter = remember {
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.ENGLISH)
  }
  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    if (!state.isSelectingEndDate) {
      Text(
          modifier = Modifier.semantics { testTag = DateSummaryTestTags.DATE_RANGE },
          text =
              stringResource(
                  R.string.c2_date_range,
                  state.startDate.format(dateFormatter),
                  state.endDate.format(dateFormatter),
              ),
          style =
              MaterialTheme.typography.bodyMedium.copy(
                  fontSize = 15.sp,
                  fontWeight = FontWeight.SemiBold,
              ),
          color = MaterialTheme.colorScheme.onBackground,
      )
      Text(
          modifier = Modifier.semantics { testTag = DateSummaryTestTags.DURATION_SUMMARY },
          text =
              stringResource(
                  R.string.c2_duration_summary,
                  pluralStringResource(
                      R.plurals.c2_trip_days,
                      state.tripDays.toInt(),
                      state.tripDays.toInt(),
                  ),
                  pluralStringResource(
                      R.plurals.c2_trip_nights,
                      state.tripNights.toInt(),
                      state.tripNights.toInt(),
                  ),
              ),
          style =
              MaterialTheme.typography.bodySmall.copy(
                  fontSize = 12.sp,
                  fontWeight = FontWeight.Normal,
              ),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    } else {
      Text(
          text = stringResource(R.string.c2_select_end_date),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}
