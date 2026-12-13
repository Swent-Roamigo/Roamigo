// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/** A time picker opened on an activity without a time starts at this hour. */
private const val DEFAULT_PICKER_HOUR = 12

/** Lets the user pick one of the trip's saved places. */
@Composable
internal fun SavedPlacesDialog(
    places: List<TripLocation>,
    onSelect: (TripLocation) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
  AlertDialog(
      modifier = modifier.testTag(ActivityFormTestTags.SAVED_PLACES_DIALOG),
      onDismissRequest = onDismiss,
      title = { Text(stringResource(R.string.activity_form_saved_places)) },
      text = {
        if (places.isEmpty()) {
          Text(stringResource(R.string.activity_form_no_saved_places))
        } else {
          LazyColumn(Modifier.heightIn(max = 240.dp)) {
            itemsIndexed(places) { index, place ->
              TextButton(
                  onClick = { onSelect(place) },
                  modifier = Modifier.testTag(ActivityFormTestTags.savedPlace(index)),
              ) {
                Text(place.name)
              }
            }
          }
        }
      },
      confirmButton = {
        TextButton(onClick = onDismiss) {
          Text(stringResource(R.string.activity_form_dialog_cancel))
        }
      },
  )
}

/** Lets the user choose the day of the activity, starting on [date]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActivityDateDialog(
    date: LocalDate,
    onPick: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
  // The Material date picker works with midnight UTC for each day.
  val pickerState =
      rememberDatePickerState(date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
  DatePickerDialog(
      onDismissRequest = onDismiss,
      confirmButton = {
        TextButton(
            onClick = {
              pickerState.selectedDateMillis?.let {
                onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate())
              }
              onDismiss()
            },
            // Typed text that is not a valid date leaves no selection to confirm.
            enabled = pickerState.selectedDateMillis != null,
        ) {
          Text(stringResource(R.string.activity_form_dialog_confirm))
        }
      },
      dismissButton = {
        TextButton(onClick = onDismiss) {
          Text(stringResource(R.string.activity_form_dialog_cancel))
        }
      },
      modifier = modifier.testTag(ActivityFormTestTags.DATE_DIALOG),
  ) {
    DatePicker(pickerState)
  }
}

/**
 * Lets the user choose the start time, starting on [time] or at noon when there is none. The user
 * can switch between the clock and typing the time.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActivityTimeDialog(
    time: LocalTime?,
    onPick: (LocalTime) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val pickerState =
      rememberTimePickerState(
          initialHour = time?.hour ?: DEFAULT_PICKER_HOUR,
          initialMinute = time?.minute ?: 0,
          is24Hour = DateFormat.is24HourFormat(LocalContext.current),
      )
  // Typing is the default: the dial starts at noon and takes several taps to set a minute.
  var typing by rememberSaveable { mutableStateOf(true) }
  TimePickerDialog(
      onDismissRequest = onDismiss,
      title = { Text(stringResource(R.string.activity_form_time_dialog_title)) },
      modeToggleButton = {
        IconButton(
            onClick = { typing = !typing },
            modifier = Modifier.testTag(ActivityFormTestTags.TIME_MODE),
        ) {
          if (typing) {
            Icon(Icons.Outlined.Schedule, stringResource(R.string.activity_form_time_use_clock))
          } else {
            Icon(Icons.Outlined.Keyboard, stringResource(R.string.activity_form_time_use_keyboard))
          }
        }
      },
      confirmButton = {
        TextButton(
            onClick = {
              onPick(LocalTime.of(pickerState.hour, pickerState.minute))
              onDismiss()
            }
        ) {
          Text(stringResource(R.string.activity_form_dialog_confirm))
        }
      },
      dismissButton = {
        TextButton(onClick = onDismiss) {
          Text(stringResource(R.string.activity_form_dialog_cancel))
        }
      },
      modifier = modifier.testTag(ActivityFormTestTags.TIME_DIALOG),
  ) {
    if (typing) TimeInput(pickerState) else TimePicker(pickerState)
  }
}

/** A custom duration picker without a duration starts at one hour. */
private val DEFAULT_CUSTOM_DURATION: Duration = Duration.ofHours(1)

/** The longest duration the time input can show: 23 h 59. */
private val MAX_CUSTOM_DURATION: Duration = Duration.ofDays(1).minusMinutes(1)

/**
 * Lets the user type how long the activity lasts, in hours and minutes, starting on [duration] or
 * one hour. A zero length cannot be confirmed, since an activity without an end has no duration.
 * The input stops at 23 h 59, so a longer [duration] starts there instead of failing.
 *
 * @param onRemove removes the end instead, offered when the dialog edits an existing length.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActivityDurationDialog(
    duration: Duration?,
    onPick: (Duration) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onRemove: (() -> Unit)? = null,
) {
  val (initialHours, initialMinutes) =
      minOf(duration ?: DEFAULT_CUSTOM_DURATION, MAX_CUSTOM_DURATION).toHoursAndMinutes()
  // In 24-hour mode the time input reads as hours and minutes, up to 23 h 59.
  val pickerState =
      rememberTimePickerState(
          initialHour = initialHours,
          initialMinute = initialMinutes,
          is24Hour = true,
      )
  val picked = Duration.ofHours(pickerState.hour.toLong()).plusMinutes(pickerState.minute.toLong())
  TimePickerDialog(
      onDismissRequest = onDismiss,
      title = { Text(stringResource(R.string.activity_form_duration_dialog_title)) },
      confirmButton = {
        TextButton(
            onClick = {
              onPick(picked)
              onDismiss()
            },
            enabled = !picked.isZero,
        ) {
          Text(stringResource(R.string.activity_form_dialog_confirm))
        }
      },
      dismissButton = {
        Row {
          onRemove?.let { remove ->
            TextButton(
                onClick = {
                  remove()
                  onDismiss()
                }
            ) {
              Text(stringResource(R.string.activity_form_duration_remove))
            }
          }
          TextButton(onClick = onDismiss) {
            Text(stringResource(R.string.activity_form_dialog_cancel))
          }
        }
      },
      modifier = modifier.testTag(ActivityFormTestTags.DURATION_DIALOG),
  ) {
    TimeInput(pickerState)
  }
}
