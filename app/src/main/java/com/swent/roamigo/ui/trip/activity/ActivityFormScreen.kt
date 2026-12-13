// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.ui.components.markNotImplemented
import com.swent.roamigo.ui.components.rememberDayFormatter
import com.swent.roamigo.ui.components.rememberTimeFormatter
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.theme.Warning
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Minimum height of the primary action, large enough to tap with a thumb. */
private val PRIMARY_ACTION_MIN_HEIGHT = 50.dp

/** Minimum height of a picker field, matching an outlined text field. */
private val FIELD_MIN_HEIGHT = 56.dp

/** Size of the progress indicator inside the primary action. */
private val PROGRESS_SIZE = 24.dp

/** Stroke width of the progress indicator inside the primary action. */
private val PROGRESS_STROKE_WIDTH = 2.dp

/** Border width of a picker field, matching an outlined text field. */
private val FIELD_BORDER_WIDTH = 1.dp

/** Lines the header subtitle may take before a long trip name is cut short. */
private const val SUBTITLE_MAX_LINES = 2

/** Lines the description field shows before it scrolls. */
private const val DESCRIPTION_MIN_LINES = 3

/** Renders the activity form from [state] and forwards every change and action. */
@Composable
fun ActivityFormScreen(
    state: ActivityFormUiState,
    onNameChange: (String) -> Unit,
    onDateChange: (LocalDate) -> Unit,
    onTimeChange: (LocalTime?) -> Unit,
    onDurationChange: (Duration?) -> Unit,
    onPlaceClick: () -> Unit,
    onDescriptionChange: (String) -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val fields = state.fields
  val enabled = state.canSave
  val dayFormat = rememberDayFormatter()
  ActivityFormContent(
      title =
          stringResource(
              if (state.isEdit) R.string.activity_edit else R.string.activity_form_title_new
          ),
      subtitle =
          stringResource(
              R.string.activity_form_subtitle,
              state.trip.name,
              fields.date.format(dayFormat),
          ),
      submitLabel =
          stringResource(
              when {
                state.isEdit -> R.string.activity_form_save_changes
                state.isSaving -> R.string.activity_form_adding
                else -> R.string.activity_form_add
              }
          ),
      enabled = enabled,
      isSaving = state.isSaving,
      failure = state.failure?.message,
      onSubmit = onSave,
      onClose = onClose,
      modifier = modifier,
      afterFields = {
        if (state.isEdit) {
          // Kept apart from the primary action, as in UX-26, so a delete is never a mistaken tap.
          TextButton(
              onClick = onDelete,
              enabled = enabled,
              colors =
                  ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
              modifier =
                  Modifier.fillMaxWidth()
                      .testTag(ActivityFormTestTags.DELETE)
                      .markNotImplemented(onDelete),
          ) {
            Text(stringResource(R.string.activity_form_delete))
          }
        }
      },
  ) {
    FormTextField(
        label = stringResource(R.string.activity_form_name),
        placeholder = stringResource(R.string.activity_form_name_placeholder),
        value = fields.name,
        onValueChange = onNameChange,
        error = state.errorFor(ActivityFormField.NAME)?.message,
        enabled = enabled,
        tag = ActivityFormTestTags.NAME,
    )
    ActivityFormDateField(fields.date, onDateChange, enabled, initialDate = fields.date)
    if (state.isOutsideTrip) {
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
        onTimeChange,
        enabled,
        state.errorFor(ActivityFormField.TIME)?.message,
    )
    ActivityFormDurationField(
        duration = fields.duration,
        end = state.end,
        endsOnAnotherDay = state.endsOnAnotherDay,
        onDurationChange = onDurationChange,
        enabled = enabled,
        error = state.errorFor(ActivityFormField.DURATION)?.message,
    )
    PickerField(
        label = stringResource(R.string.activity_form_place),
        value = fields.place?.name ?: stringResource(R.string.activity_form_place_placeholder),
        isPlaceholder = fields.place == null,
        icon = Icons.Outlined.LocationOn,
        onClick = onPlaceClick,
        enabled = enabled,
        tag = ActivityFormTestTags.PLACE,
        error = state.errorFor(ActivityFormField.PLACE)?.message,
    )
    FormTextField(
        label = stringResource(R.string.activity_form_description),
        placeholder = stringResource(R.string.activity_form_description_placeholder),
        value = fields.description,
        onValueChange = onDescriptionChange,
        error = state.errorFor(ActivityFormField.DESCRIPTION)?.message,
        enabled = enabled,
        tag = ActivityFormTestTags.DESCRIPTION,
        singleLine = false,
    )
  }
}

/**
 * Hosts an activity or suggestion form with scrolling fields and a pinned primary action.
 *
 * [fields] supplies the fields in reading order and can include explanatory text or additional
 * scheduling fields. [afterFields] puts feature-specific actions below any save failure and inside
 * the scroll area. [failure] identifies the message to bring into view when saving fails.
 * [closeEnabled] lets a feature hold the form open while its confirmed result is pending.
 */
@Composable
internal fun ActivityFormContent(
    title: String,
    subtitle: String,
    submitLabel: String,
    enabled: Boolean,
    isSaving: Boolean,
    @StringRes failure: Int?,
    onSubmit: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    closeEnabled: Boolean = !isSaving,
    afterFields: @Composable () -> Unit = {},
    fields: @Composable () -> Unit,
) {
  val failureRequester = remember { BringIntoViewRequester() }
  // The failure sits below the fields, so show it when a save fails while the user is further up.
  LaunchedEffect(failure) { if (failure != null) failureRequester.bringIntoView() }
  Column(
      modifier
          .fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .safeDrawingPadding()
          .imePadding()
          .padding(horizontal = Spacing.screenPadding, vertical = Spacing.medium)
          .testTag(ActivityFormTestTags.SCREEN),
      verticalArrangement = Arrangement.spacedBy(Spacing.medium),
  ) {
    // Only the primary action stays pinned: with the keyboard open, little height is left for the
    // fields.
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Spacing.large),
    ) {
      Header(title, subtitle, closeEnabled = closeEnabled, onClose = onClose)
      fields()
      failure?.let {
        ErrorText(
            stringResource(it),
            Modifier.bringIntoViewRequester(failureRequester).testTag(ActivityFormTestTags.FAILURE),
        )
      }
      afterFields()
    }
    Button(
        onClick = onSubmit,
        enabled = enabled,
        modifier =
            Modifier.fillMaxWidth()
                .heightIn(min = PRIMARY_ACTION_MIN_HEIGHT)
                .testTag(ActivityFormTestTags.SUBMIT),
    ) {
      if (isSaving) {
        CircularProgressIndicator(
            Modifier.size(PROGRESS_SIZE),
            strokeWidth = PROGRESS_STROKE_WIDTH,
        )
        Spacer(Modifier.width(Spacing.small))
      }
      Text(submitLabel)
    }
  }
}

/**
 * Shows a day and commits changes only on confirmation. [initialDate] only seeds an empty picker.
 * Supply [onClear] for a form that can return to an empty date.
 */
@Composable
internal fun ActivityFormDateField(
    date: LocalDate?,
    onDateChange: (LocalDate) -> Unit,
    enabled: Boolean,
    initialDate: LocalDate,
    @StringRes label: Int = R.string.activity_form_date,
    @StringRes error: Int? = null,
    onClear: (() -> Unit)? = null,
) {
  val dayFormat = rememberDayFormatter()
  var pickingDate by rememberSaveable { mutableStateOf(false) }
  PickerField(
      label = stringResource(label),
      value = date?.format(dayFormat) ?: stringResource(R.string.suggestion_date_hint),
      isPlaceholder = date == null,
      icon = Icons.Outlined.CalendarToday,
      onClick = { pickingDate = true },
      enabled = enabled,
      tag = ActivityFormTestTags.DATE,
      error = error,
      trailing =
          if (date != null && onClear != null) {
            {
              IconButton(onClick = onClear, enabled = enabled) {
                Icon(Icons.Default.Close, stringResource(R.string.suggestion_clear_date))
              }
            }
          } else null,
  )
  if (pickingDate) {
    ActivityDateDialog(date ?: initialDate, onDateChange, onDismiss = { pickingDate = false })
  }
}

/**
 * Shows the optional duration chips and, once the start is known, when the activity ends. The day
 * of [end] is shown too when [endsOnAnotherDay].
 */
@Composable
internal fun ActivityFormDurationField(
    duration: Duration?,
    end: LocalDateTime?,
    endsOnAnotherDay: Boolean,
    onDurationChange: (Duration?) -> Unit,
    enabled: Boolean,
    @StringRes error: Int?,
    modifier: Modifier = Modifier,
) {
  val timeFormat = rememberTimeFormatter()
  val dayFormat = rememberDayFormatter()
  LabeledField(
      stringResource(R.string.activity_form_duration),
      error,
      announceLabel = true,
      modifier = modifier,
  ) {
    ActivityDurationChips(
        duration = duration,
        endText =
            end?.let {
              if (endsOnAnotherDay) {
                stringResource(
                    R.string.activity_form_duration_ends_on,
                    it.format(dayFormat),
                    it.format(timeFormat),
                )
              } else {
                stringResource(R.string.activity_form_duration_ends_at, it.format(timeFormat))
              }
            },
        onDurationChange = onDurationChange,
        enabled = enabled,
    )
  }
}

/** Shows a start time, with the option to clear a chosen value or open the time picker. */
@Composable
internal fun ActivityFormTimeField(
    time: LocalTime?,
    onTimeChange: (LocalTime?) -> Unit,
    enabled: Boolean,
    @StringRes error: Int?,
    @StringRes label: Int = R.string.activity_form_time,
) {
  val timeFormat = rememberTimeFormatter()
  var pickingTime by rememberSaveable { mutableStateOf(false) }
  Column(verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
    PickerField(
        label = stringResource(label),
        value = time?.format(timeFormat) ?: stringResource(R.string.activity_form_time_placeholder),
        isPlaceholder = time == null,
        icon = Icons.Outlined.Schedule,
        onClick = { pickingTime = true },
        enabled = enabled,
        tag = ActivityFormTestTags.TIME,
        error = error,
        trailing =
            if (time == null) null
            else {
              {
                IconButton(
                    onClick = { onTimeChange(null) },
                    enabled = enabled,
                    modifier = Modifier.testTag(ActivityFormTestTags.TIME_CLEAR),
                ) {
                  Icon(Icons.Default.Close, stringResource(R.string.activity_form_time_clear))
                }
              }
            },
    )
    // A tap on a usual time replaces the dialog, which is the longest step of the form.
    if (time == null) {
      FlowRow(
          Modifier.testTag(ActivityFormTestTags.TIME_SUGGESTIONS),
          horizontalArrangement = Arrangement.spacedBy(Spacing.small),
      ) {
        SUGGESTED_START_TIMES.forEach { suggestion ->
          SuggestionChip(
              onClick = { onTimeChange(suggestion) },
              label = { Text(suggestion.format(timeFormat)) },
              enabled = enabled,
              modifier = Modifier.testTag(ActivityFormTestTags.timeSuggestion(suggestion)),
          )
        }
      }
    }
  }
  if (pickingTime) {
    ActivityTimeDialog(time, onTimeChange, onDismiss = { pickingTime = false })
  }
}

/** Start times offered as one-tap choices while none is chosen: morning to evening. */
private val SUGGESTED_START_TIMES: List<LocalTime> =
    listOf(LocalTime.of(9, 0), LocalTime.of(12, 0), LocalTime.of(15, 0), LocalTime.of(19, 0))

@Composable
private fun Header(title: String, subtitle: String, closeEnabled: Boolean, onClose: () -> Unit) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    IconButton(
        onClick = onClose,
        enabled = closeEnabled,
        modifier = Modifier.testTag(ActivityFormTestTags.CLOSE),
    ) {
      Icon(Icons.Default.Close, stringResource(R.string.activity_form_close))
    }
    Column(Modifier.padding(start = Spacing.small)) {
      Text(
          title,
          style = MaterialTheme.typography.headlineSmall,
      )
      Text(
          subtitle,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = SUBTITLE_MAX_LINES,
          overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

/** Renders a labeled form input and its optional inline validation message. */
@Composable
internal fun FormTextField(
    label: String,
    placeholder: String,
    value: String,
    onValueChange: (String) -> Unit,
    @StringRes error: Int?,
    enabled: Boolean,
    tag: String,
    singleLine: Boolean = true,
) {
  // A content description would replace the typed text for TalkBack, so the label is read on its
  // own just before the field.
  LabeledField(label, error, announceLabel = true) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder) },
        isError = error != null,
        enabled = enabled,
        singleLine = singleLine,
        minLines = if (singleLine) 1 else DESCRIPTION_MIN_LINES,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
  }
}

/** Renders a labeled picker launcher, with an optional trailing action such as clearing a value. */
@Composable
internal fun PickerField(
    label: String,
    value: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean,
    tag: String,
    isPlaceholder: Boolean = false,
    @StringRes error: Int? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
  val colors = MaterialTheme.colorScheme
  LabeledField(label, error) {
    OutlinedCard(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        border =
            BorderStroke(FIELD_BORDER_WIDTH, if (error != null) colors.error else colors.outline),
        modifier =
            Modifier.fillMaxWidth().heightIn(min = FIELD_MIN_HEIGHT).testTag(tag).semantics {
              contentDescription = label
              // Read after the label, as the card's description replaces the text it shows.
              stateDescription = value
            },
    ) {
      Row(
          Modifier.heightIn(min = FIELD_MIN_HEIGHT)
              .padding(start = Spacing.large, end = Spacing.small),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(icon, contentDescription = null, tint = colors.onSurfaceVariant)
        Text(
            value,
            color = if (isPlaceholder) colors.onSurfaceVariant else colors.onSurface,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f).padding(horizontal = Spacing.medium),
        )
        trailing?.invoke()
      }
    }
  }
}

@Composable
private fun LabeledField(
    label: String,
    @StringRes error: Int?,
    modifier: Modifier = Modifier,
    announceLabel: Boolean = false,
    field: @Composable () -> Unit,
) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        // Unless announced here, the field itself carries the label for accessibility services.
        modifier = if (announceLabel) Modifier else Modifier.clearAndSetSemantics {},
    )
    field()
    error?.let { ErrorText(stringResource(it)) }
  }
}

/** Announces that the chosen day is outside the trip without blocking submission. */
@Composable
internal fun OutsideTripWarning(text: String) {
  Row(
      Modifier.fillMaxWidth().testTag(ActivityFormTestTags.OUTSIDE_TRIP).semantics(
          mergeDescendants = true
      ) {
        liveRegion = LiveRegionMode.Polite
      },
      horizontalArrangement = Arrangement.spacedBy(Spacing.small),
  ) {
    Icon(Icons.Outlined.Info, contentDescription = null, tint = Warning)
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(1f),
    )
  }
}

@Composable
private fun ErrorText(text: String, modifier: Modifier = Modifier) {
  Text(
      text,
      color = MaterialTheme.colorScheme.error,
      style = MaterialTheme.typography.bodyMedium,
      modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
  )
}
