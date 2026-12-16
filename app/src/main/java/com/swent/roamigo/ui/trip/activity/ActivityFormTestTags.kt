// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import java.time.Duration
import java.time.LocalTime

/**
 * Stable semantics for the activity form and the screen that loads an activity to edit, shared by
 * their screen and route tests.
 */
internal object ActivityFormTestTags {
  const val SCREEN = "activity_form_screen"
  const val CLOSE = "activity_form_close"
  const val NAME = "activity_form_name"
  const val DATE = "activity_form_date"
  const val DATE_DIALOG = "activity_form_date_dialog"
  const val OUTSIDE_TRIP = "activity_form_outside_trip"
  const val TIME = "activity_form_time"
  const val TIME_DIALOG = "activity_form_time_dialog"
  const val TIME_MODE = "activity_form_time_mode"
  const val TIME_CLEAR = "activity_form_time_clear"
  const val TIME_SUGGESTIONS = "activity_form_time_suggestions"
  const val DURATION = "activity_form_duration"
  const val DURATION_END = "activity_form_duration_end"
  const val DURATION_CUSTOM = "activity_form_duration_custom"
  const val DURATION_DIALOG = "activity_form_duration_dialog"
  const val PLACE = "activity_form_place"
  const val SAVED_PLACES_DIALOG = "activity_form_saved_places_dialog"
  const val DESCRIPTION = "activity_form_description"
  const val FAILURE = "activity_form_failure"
  const val SUBMIT = "activity_form_submit"
  const val DELETE = "activity_form_delete"
  const val DISCARD_CONFIRM = "activity_form_discard_confirm"
  const val EDIT_LOAD_SCREEN = "activity_form_edit_load_screen"
  const val EDIT_LOAD_RETRY = "activity_form_edit_load_retry"
  const val EDIT_LOAD_CLOSE = "activity_form_edit_load_close"
  const val DELETE_CONFIRM = "activity_form_delete_confirm"

  /** The preset chip that sets [duration]. */
  fun durationChip(duration: Duration) = "activity_form_duration_${duration.toMinutes()}"

  /** The tag of the saved place at [index]. */
  fun savedPlace(index: Int) = "activity_form_saved_place_$index"

  /** The tag of the suggested start time chip for [time]. */
  fun timeSuggestion(time: LocalTime) =
      "activity_form_time_suggestion_%02d%02d".format(time.hour, time.minute)
}
