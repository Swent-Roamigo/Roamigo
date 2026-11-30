// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.ui.components.bestPatternFormatter
import com.swent.roamigo.ui.components.rememberTimeFormatter
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.trip.activity.ActivityDateDialog
import com.swent.roamigo.ui.trip.activity.ActivityFormField
import com.swent.roamigo.ui.trip.activity.ActivityTimeDialog
import com.swent.roamigo.ui.trip.activity.DAY_SKELETON
import com.swent.roamigo.ui.trip.activity.ErrorText
import com.swent.roamigo.ui.trip.activity.FormTextField
import com.swent.roamigo.ui.trip.activity.OutsideTripWarning
import com.swent.roamigo.ui.trip.activity.PickerField

/** Stable semantics for the suggestion form. */
internal object SuggestionFormTags {
  const val SCREEN = "suggestion_form"
  const val NAME = "suggestion_name"
  const val PLACE = "suggestion_place"
  const val DATE = "suggestion_date"
  const val TIME = "suggestion_time"
  const val DESCRIPTION = "suggestion_description"
  const val SUBMIT = "suggestion_submit"
  const val DISCARD = "suggestion_discard"
}

/** Renders the suggestion form and forwards edits without owning a copy of the draft. */
@Composable
internal fun SuggestionFormScreen(
    state: SuggestionFormUiState,
    onEdit: ((SuggestionFields) -> SuggestionFields) -> Unit,
    onPlace: () -> Unit,
    onSubmit: () -> Unit,
    onClose: () -> Unit,
) {
  val fields = state.fields
  val enabled = state.canSubmit
  val locale = LocalConfiguration.current.locales[0]
  val dayFormat = remember(locale) { bestPatternFormatter(locale, DAY_SKELETON) }
  val timeFormat = rememberTimeFormatter()
  var picker by rememberSaveable { mutableStateOf<ActivityFormField?>(null) }
  val failure = state.submission.message
  val feedback = remember { BringIntoViewRequester() }
  LaunchedEffect(failure) { if (failure != null) feedback.bringIntoView() }

  Column(
      Modifier.fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .safeDrawingPadding()
          .imePadding()
          .padding(horizontal = Spacing.screenPadding, vertical = Spacing.medium)
          .testTag(SuggestionFormTags.SCREEN),
      verticalArrangement = Arrangement.spacedBy(Spacing.medium),
  ) {
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Spacing.large),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClose, enabled = state.canClose) {
          Icon(Icons.Default.Close, stringResource(R.string.activity_form_close))
        }
        Column(Modifier.padding(start = Spacing.small)) {
          Text(
              stringResource(R.string.trip_add_suggestion),
              style = MaterialTheme.typography.headlineSmall,
          )
          Text(
              stringResource(R.string.suggestion_subtitle),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
      FormTextField(
          stringResource(R.string.suggestion_name),
          stringResource(R.string.suggestion_name_hint),
          fields.name,
          { name -> onEdit { it.copy(name = name) } },
          state.errorFor(ActivityFormField.NAME),
          enabled,
          SuggestionFormTags.NAME,
      )
      PickerField(
          stringResource(R.string.suggestion_place),
          fields.place?.name ?: stringResource(R.string.activity_form_place_placeholder),
          Icons.Outlined.LocationOn,
          onPlace,
          enabled,
          SuggestionFormTags.PLACE,
          isPlaceholder = fields.place == null,
          error = state.errorFor(ActivityFormField.PLACE),
      )
      Text(
          stringResource(R.string.suggestion_schedule_hint),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      PickerField(
          stringResource(R.string.suggestion_date),
          fields.date?.format(dayFormat) ?: stringResource(R.string.suggestion_date_hint),
          Icons.Outlined.CalendarToday,
          { picker = ActivityFormField.DATE },
          enabled,
          SuggestionFormTags.DATE,
          isPlaceholder = fields.date == null,
          error = state.errorFor(ActivityFormField.DATE),
          trailing =
              clearSelection(fields.date != null, R.string.suggestion_clear_date, enabled) {
                onEdit { it.copy(date = null) }
              },
      )
      if (state.outsideTrip) {
        OutsideTripWarning(
            stringResource(
                R.string.activity_form_outside_trip,
                state.trip.startDate.format(dayFormat),
                state.trip.endDate.format(dayFormat),
            )
        )
      }
      PickerField(
          stringResource(R.string.suggestion_time),
          fields.time?.format(timeFormat)
              ?: stringResource(R.string.activity_form_time_placeholder),
          Icons.Outlined.Schedule,
          { picker = ActivityFormField.TIME },
          enabled,
          SuggestionFormTags.TIME,
          isPlaceholder = fields.time == null,
          error = state.errorFor(ActivityFormField.TIME),
          trailing =
              clearSelection(fields.time != null, R.string.activity_form_time_clear, enabled) {
                onEdit { it.copy(time = null) }
              },
      )
      FormTextField(
          stringResource(R.string.suggestion_description),
          stringResource(R.string.activity_form_description_placeholder),
          fields.description,
          { description -> onEdit { it.copy(description = description) } },
          state.errorFor(ActivityFormField.DESCRIPTION),
          enabled,
          SuggestionFormTags.DESCRIPTION,
          singleLine = false,
      )
      if (failure != null)
          ErrorText(stringResource(failure), Modifier.bringIntoViewRequester(feedback))
      if (state.submission == SuggestionSubmission.FINISHED) {
        Text(stringResource(R.string.suggestion_added), style = MaterialTheme.typography.bodyMedium)
      }
    }
    Button(
        onSubmit,
        Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag(SuggestionFormTags.SUBMIT),
        enabled = enabled,
    ) {
      if (state.saving) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(Spacing.small))
      }
      Text(
          stringResource(
              when {
                state.saving -> R.string.suggestion_saving
                state.submission.retryable -> R.string.suggestion_retry
                else -> R.string.suggestion_submit
              }
          )
      )
    }
  }
  when (picker) {
    ActivityFormField.DATE ->
        ActivityDateDialog(
            fields.date ?: state.trip.startDate,
            { date -> onEdit { it.copy(date = date) } },
            { picker = null },
        )
    ActivityFormField.TIME ->
        ActivityTimeDialog(
            fields.time,
            { time -> onEdit { it.copy(time = time) } },
            { picker = null },
        )
    else -> Unit
  }
}

private fun clearSelection(
    visible: Boolean,
    label: Int,
    enabled: Boolean,
    onClick: () -> Unit,
): (@Composable () -> Unit)? =
    if (!visible) null
    else {
      {
        IconButton(onClick, enabled = enabled) { Icon(Icons.Default.Close, stringResource(label)) }
      }
    }
