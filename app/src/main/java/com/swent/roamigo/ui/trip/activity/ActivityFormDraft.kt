// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import androidx.lifecycle.SavedStateHandle
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityDraftError
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Draft values as typed or picked. A suggestion may omit the date independently of the time. */
internal data class FormDraftFields(
    val name: String = "",
    val place: TripLocation? = null,
    val date: LocalDate? = null,
    val time: LocalTime? = null,
    val description: String = "",
)

private const val KEY_NAME = "activity_form_name"
private const val KEY_DATE = "activity_form_date"
private const val KEY_TIME = "activity_form_time"
private const val KEY_PLACE_NAME = "activity_form_place_name"
private const val KEY_PLACE_LATITUDE = "activity_form_place_latitude"
private const val KEY_PLACE_LONGITUDE = "activity_form_place_longitude"
private const val KEY_PLACE_COUNTRY = "activity_form_place_country"
private const val KEY_DESCRIPTION = "activity_form_description"

// Dates and times are stored as ISO strings, which a saved-state Bundle can always hold.
/** Saves the form's fields in the saved state, so the draft survives the process being killed. */
internal fun SavedStateHandle.storeDraft(fields: FormDraftFields) {
  this[KEY_NAME] = fields.name
  this[KEY_DATE] = fields.date?.toString()
  this[KEY_TIME] = fields.time?.toString()
  this[KEY_PLACE_NAME] = fields.place?.name
  this[KEY_PLACE_LATITUDE] = fields.place?.latitude
  this[KEY_PLACE_LONGITUDE] = fields.place?.longitude
  this[KEY_PLACE_COUNTRY] = fields.place?.countryCode
  this[KEY_DESCRIPTION] = fields.description
}

/** Returns the fields saved by [storeDraft], or `null` when nothing was changed yet. */
internal fun SavedStateHandle.restoreDraft(): FormDraftFields? {
  // The draft always writes a name key, even when both scheduling fields are empty.
  if (!contains(KEY_NAME) && !contains(KEY_DATE)) return null
  val placeName = get<String>(KEY_PLACE_NAME)
  val latitude = get<Double>(KEY_PLACE_LATITUDE)
  val longitude = get<Double>(KEY_PLACE_LONGITUDE)
  return FormDraftFields(
      name = get<String>(KEY_NAME).orEmpty(),
      date = get<String>(KEY_DATE)?.let(LocalDate::parse),
      time = get<String>(KEY_TIME)?.let(LocalTime::parse),
      place =
          if (placeName == null || latitude == null || longitude == null) null
          else TripLocation(latitude, longitude, placeName, get(KEY_PLACE_COUNTRY)),
      description = get<String>(KEY_DESCRIPTION).orEmpty(),
  )
}

// A draft always has a location, so a missing place is validated as an empty one and reported as
// MISSING_PLACE. This keeps every rule in ActivityDraft.validate.
internal val NO_PLACE = TripLocation(Double.NaN, Double.NaN, "")

/** Combines the local selection only when both parts are present. */
internal fun proposedStart(date: LocalDate?, time: LocalTime?, zone: ZoneId): Instant? =
    if (date == null || time == null) null else date.atTime(time).atZone(zone).toInstant()

/** Applies the text normalization shared by activity and suggestion submissions. */
internal fun formDraft(
    name: String,
    description: String,
    location: TripLocation,
    start: Instant?,
    end: Instant? = null,
): ActivityDraft =
    ActivityDraft(name.trim(), description.trim().ifEmpty { null }, location, start, end)

/** Maps domain violations to fields, distinguishing a missing place from an invalid selection. */
internal fun List<ActivityDraftError>.toFormErrors(placeChosen: Boolean): List<ActivityFormError> =
    map {
      when (it) {
        ActivityDraftError.BlankName -> ActivityFormError.BLANK_NAME
        ActivityDraftError.NameTooLong -> ActivityFormError.NAME_TOO_LONG
        ActivityDraftError.DescriptionTooLong -> ActivityFormError.DESCRIPTION_TOO_LONG
        ActivityDraftError.BlankLocationName,
        ActivityDraftError.LocationNameTooLong,
        ActivityDraftError.InvalidLocationCoordinates ->
            if (placeChosen) ActivityFormError.INVALID_PLACE else ActivityFormError.MISSING_PLACE
        // The form never sets an end without a start, so both mean the start is missing.
        ActivityDraftError.MissingStartTime,
        ActivityDraftError.EndWithoutStart -> ActivityFormError.MISSING_TIME
        ActivityDraftError.EndBeforeStart -> ActivityFormError.END_BEFORE_START
      }
    }
    .distinct()
