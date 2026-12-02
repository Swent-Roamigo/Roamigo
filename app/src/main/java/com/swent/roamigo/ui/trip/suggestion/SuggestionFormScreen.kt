// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.swent.roamigo.R
import com.swent.roamigo.ui.trip.activity.ActivityFormContent
import com.swent.roamigo.ui.trip.activity.ActivityFormDateField
import com.swent.roamigo.ui.trip.activity.ActivityFormField
import com.swent.roamigo.ui.trip.activity.ActivityFormTestTags
import com.swent.roamigo.ui.trip.activity.ActivityFormTimeField
import com.swent.roamigo.ui.trip.activity.FormTextField
import com.swent.roamigo.ui.trip.activity.OutsideTripWarning
import com.swent.roamigo.ui.trip.activity.PickerField
import com.swent.roamigo.ui.trip.activity.rememberFormDayFormatter

/** Renders one suggestion draft and forwards actions to the caller. */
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
  ActivityFormContent(
      title = stringResource(R.string.trip_add_suggestion),
      subtitle = stringResource(R.string.suggestion_trip_context, state.trip.name),
      submitLabel =
          stringResource(
              when {
                state.saving -> R.string.suggestion_saving
                state.submission.retryable -> R.string.suggestion_retry
                else -> R.string.suggestion_submit
              }
          ),
      enabled = enabled,
      isSaving = state.saving,
      failure = state.submission.message,
      onSubmit = onSubmit,
      onClose = onClose,
      closeEnabled = state.canClose,
  ) {
    FormTextField(
        stringResource(R.string.suggestion_name),
        stringResource(R.string.suggestion_name_hint),
        fields.name,
        { name -> onEdit { it.copy(name = name) } },
        state.errorFor(ActivityFormField.NAME),
        enabled,
        ActivityFormTestTags.NAME,
    )
    PickerField(
        stringResource(R.string.suggestion_place),
        fields.place?.name ?: stringResource(R.string.activity_form_place_placeholder),
        Icons.Outlined.LocationOn,
        onPlace,
        enabled,
        ActivityFormTestTags.PLACE,
        isPlaceholder = fields.place == null,
        error = state.errorFor(ActivityFormField.PLACE),
    )
    ActivityFormDateField(
        date = fields.date,
        onDateChange = { date -> onEdit { it.copy(date = date) } },
        enabled = enabled,
        initialDate = state.trip.startDate,
        label = R.string.suggestion_date,
        error = state.errorFor(ActivityFormField.DATE),
        onClear = { onEdit { it.copy(date = null) } },
    )
    if (state.outsideTrip) {
      val dayFormat = rememberFormDayFormatter()
      OutsideTripWarning(
          stringResource(
              R.string.activity_form_outside_trip,
              state.trip.startDate.format(dayFormat),
              state.trip.endDate.format(dayFormat),
          )
      )
    }
    ActivityFormTimeField(
        fields.time,
        { time -> onEdit { it.copy(time = time) } },
        enabled,
        state.errorFor(ActivityFormField.TIME),
        label = R.string.suggestion_time,
    )
    FormTextField(
        stringResource(R.string.suggestion_description),
        stringResource(R.string.activity_form_description_placeholder),
        fields.description,
        { description -> onEdit { it.copy(description = description) } },
        state.errorFor(ActivityFormField.DESCRIPTION),
        enabled,
        ActivityFormTestTags.DESCRIPTION,
        singleLine = false,
    )
    Text(
        stringResource(R.string.trip_add_suggestion_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (state.submission == SuggestionSubmission.FINISHED) {
      Text(stringResource(R.string.suggestion_added), style = MaterialTheme.typography.bodyMedium)
    }
  }
}
