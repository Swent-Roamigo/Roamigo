// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.atZone
import com.swent.roamigo.model.toDomainInstant
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.activity.ActivityChangeException
import com.swent.roamigo.model.trip.activity.ActivityCreationException
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityDraftError
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.toActivity
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Holds one activity form in [mode]. Navigation is left to the caller through [consumeResult].
 *
 * The form adds itinerary activities, so a start time is required: the date may be prefilled, but
 * the user must choose the time. Dates and times are read in [zone], since trips have no time zone
 * of their own.
 *
 * The draft and its activity ID are kept in [savedState], so the form survives process death while
 * the user is in the place picker, and a retry after it still reuses the same ID.
 */
class ActivityFormViewModel(
    private val repository: ActivityRepository,
    private val mode: ActivityFormMode,
    trip: ActivityFormTrip,
    private val savedState: SavedStateHandle,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {
  private val editedActivity = (mode as? ActivityFormMode.Edit)?.activity

  // One ID per form: a retry after a failure, even one whose write reached the server, finds the
  // activity already stored instead of creating a second one.
  private val activityId: String =
      editedActivity?.uid
          ?: savedState[KEY_ACTIVITY_ID]
          ?: UUID.randomUUID().toString().also { savedState[KEY_ACTIVITY_ID] = it }

  private val initialFields =
      when (mode) {
        is ActivityFormMode.Create -> ActivityFormFields(date = mode.defaultDate ?: trip.startDate)
        is ActivityFormMode.Edit -> mode.activity.toFields(zone, trip.startDate)
      }

  // Errors appear once the user tries to save, then follow every change.
  private var saveAttempted: Boolean = savedState[KEY_SAVE_ATTEMPTED] ?: false
    set(value) {
      field = value
      savedState[KEY_SAVE_ATTEMPTED] = value
    }

  private val _uiState =
      MutableStateFlow(
          (savedState.restoreFields() ?: initialFields).let { fields ->
            ActivityFormUiState(
                    isEdit = editedActivity != null,
                    trip = trip,
                    fields = fields,
                    errors = if (saveAttempted) fields.errors() else emptyList(),
                )
                .showing(fields)
          }
      )
  /** The state the form screen renders. */
  val uiState: StateFlow<ActivityFormUiState> = _uiState.asStateFlow()

  /** Changes the activity name. */
  fun updateName(name: String) = edit { it.copy(name = name) }

  /** Changes the day of the activity. */
  fun updateDate(date: LocalDate) = edit { it.copy(date = date) }

  /**
   * Changes the start time, or removes it with `null`. The duration is kept, so a set end moves
   * with the start.
   */
  fun updateTime(time: LocalTime?) = edit { it.copy(time = time) }

  /** Changes how long the activity lasts, or removes its end with `null`. */
  fun updateDuration(duration: Duration?) = edit { it.copy(duration = duration) }

  /** Sets the place picked in the place picker. */
  fun updatePlace(place: TripLocation) = edit { it.copy(place = place) }

  /** Changes the optional description. */
  fun updateDescription(description: String) = edit { it.copy(description = description) }

  /** Claims the outcome of the last save once, so it is not handled again on recomposition. */
  fun consumeResult(): ActivityFormResult? =
      _uiState.getAndUpdate { it.copy(pendingResult = null) }.pendingResult

  /**
   * Validates the fields and saves them. Invalid values only show their errors. In Create mode,
   * when a retry finds the activity already stored with other values, the form shows them with
   * [ActivityFormFailure.ALREADY_SAVED] instead of reporting a save. In Edit mode the stored
   * activity takes the entered values, or [ActivityFormFailure.REMOVED] is shown when another
   * member removed it meanwhile.
   */
  fun save() {
    val state = _uiState.value
    if (!state.canSave) return
    saveAttempted = true
    val errors = state.fields.errors()
    val draft = state.fields.toDraft(zone, editedActivity)
    if (errors.isNotEmpty() || draft == null) {
      _uiState.update { it.copy(errors = errors, failure = null) }
      return
    }
    // Set before launching so that a second tap cannot start a concurrent write.
    _uiState.update {
      it.copy(saveStatus = ActivityFormSaveStatus.SAVING, errors = emptyList(), failure = null)
    }
    viewModelScope.launch {
      try {
        val stored = store(draft)
        if (stored.keepsOlderValuesThan(draft)) {
          showAlreadySaved(stored)
        } else {
          _uiState.update {
            it.copy(
                saveStatus = ActivityFormSaveStatus.SAVED,
                pendingResult = ActivityFormResult.Saved(stored.uid),
            )
          }
        }
      } catch (cancelled: CancellationException) {
        _uiState.update { it.copy(saveStatus = ActivityFormSaveStatus.IDLE) }
        throw cancelled
      } catch (callerBug: IllegalArgumentException) {
        // An invalid trip or activity ID is a programming error, not something the user can retry.
        throw callerBug
      } catch (failure: Exception) {
        showFailure(failure)
      }
    }
  }

  private suspend fun store(draft: ActivityDraft): Activity =
      when (mode) {
        is ActivityFormMode.Create -> repository.createActivity(mode.tripId, activityId, draft)
        is ActivityFormMode.Edit -> repository.updateActivity(mode.tripId, activityId, draft)
      }

  // Only a creation retry can return values stored by an earlier attempt: an update always stores
  // the draft it was given.
  private fun Activity.keepsOlderValuesThan(draft: ActivityDraft): Boolean =
      mode is ActivityFormMode.Create && !matches(draft)

  private fun showFailure(failure: Exception) {
    val rejected =
        when (failure) {
          is ActivityCreationException.Validation -> failure.errors
          is ActivityChangeException.Validation -> failure.errors
          else -> null
        }
    _uiState.update {
      if (rejected != null) {
        it.copy(
            saveStatus = ActivityFormSaveStatus.IDLE,
            errors = rejected.toFormErrors(placeChosen = true),
        )
      } else {
        it.copy(saveStatus = ActivityFormSaveStatus.IDLE, failure = failure.toFormFailure())
      }
    }
  }

  // A retry after a write that reached the server returns the first version, which createActivity
  // cannot change. Showing it keeps the form from reporting changes that were never stored.
  private fun showAlreadySaved(stored: Activity) {
    val fields = stored.toFields(zone, _uiState.value.fields.date)
    savedState.storeFields(fields)
    _uiState.update {
      it.showing(fields)
          .copy(
              saveStatus = ActivityFormSaveStatus.IDLE,
              failure = ActivityFormFailure.ALREADY_SAVED,
          )
    }
  }

  private fun edit(transform: (ActivityFormFields) -> ActivityFormFields) {
    val state = _uiState.value
    if (!state.canSave) return
    val fields = transform(state.fields)
    savedState.storeFields(fields)
    _uiState.value =
        state
            .showing(fields)
            .copy(errors = if (saveAttempted) fields.errors() else emptyList(), failure = null)
  }

  // Every value derived from the fields is set here, so none can go stale when the fields change.
  private fun ActivityFormUiState.showing(fields: ActivityFormFields) =
      copy(fields = fields, isDirty = fields != initialFields, end = fields.end())

  private fun ActivityFormFields.errors(): List<ActivityFormError> =
      draftAt(place ?: NO_PLACE, zone, editedActivity)
          .validate(startRequired = true)
          .toFormErrors(placeChosen = place != null)

  // Read from the draft, so the shown end is the one that would be stored, across DST changes too.
  private fun ActivityFormFields.end(): LocalDateTime? =
      draftAt(place ?: NO_PLACE, zone, editedActivity).endTime?.atZone(zone)?.toLocalDateTime()

  companion object {
    /** Builds the form's ViewModel; the place picker gets its own repository from the Route. */
    fun factory(
        repository: ActivityRepository,
        mode: ActivityFormMode,
        trip: ActivityFormTrip,
        zone: ZoneId = ZoneId.systemDefault(),
    ) = viewModelFactory {
      initializer { ActivityFormViewModel(repository, mode, trip, createSavedStateHandle(), zone) }
    }
  }
}

private const val KEY_ACTIVITY_ID = "activity_form_id"
private const val KEY_SAVE_ATTEMPTED = "activity_form_save_attempted"
private const val KEY_NAME = "activity_form_name"
private const val KEY_DATE = "activity_form_date"
private const val KEY_TIME = "activity_form_time"
private const val KEY_DURATION = "activity_form_duration"
private const val KEY_PLACE_NAME = "activity_form_place_name"
private const val KEY_PLACE_LATITUDE = "activity_form_place_latitude"
private const val KEY_PLACE_LONGITUDE = "activity_form_place_longitude"
private const val KEY_PLACE_COUNTRY = "activity_form_place_country"
private const val KEY_DESCRIPTION = "activity_form_description"

// Dates and times are stored as ISO strings, which a saved-state Bundle can always hold.
private fun SavedStateHandle.storeFields(fields: ActivityFormFields) {
  this[KEY_NAME] = fields.name
  this[KEY_DATE] = fields.date.toString()
  this[KEY_TIME] = fields.time?.toString()
  this[KEY_DURATION] = fields.duration?.toString()
  this[KEY_PLACE_NAME] = fields.place?.name
  this[KEY_PLACE_LATITUDE] = fields.place?.latitude
  this[KEY_PLACE_LONGITUDE] = fields.place?.longitude
  this[KEY_PLACE_COUNTRY] = fields.place?.countryCode
  this[KEY_DESCRIPTION] = fields.description
}

/** Returns the fields saved by [storeFields], or `null` when nothing was changed yet. */
private fun SavedStateHandle.restoreFields(): ActivityFormFields? {
  val date = get<String>(KEY_DATE)?.let(LocalDate::parse) ?: return null
  val placeName = get<String>(KEY_PLACE_NAME)
  val latitude = get<Double>(KEY_PLACE_LATITUDE)
  val longitude = get<Double>(KEY_PLACE_LONGITUDE)
  return ActivityFormFields(
      name = get<String>(KEY_NAME).orEmpty(),
      date = date,
      time = get<String>(KEY_TIME)?.let(LocalTime::parse),
      duration = get<String>(KEY_DURATION)?.let(Duration::parse),
      place =
          if (placeName == null || latitude == null || longitude == null) null
          else TripLocation(latitude, longitude, placeName, get(KEY_PLACE_COUNTRY)),
      description = get<String>(KEY_DESCRIPTION).orEmpty(),
  )
}

// A draft always has a location, so a missing place is validated as an empty one and reported as
// MISSING_PLACE. This keeps every rule in ActivityDraft.validate.
private val NO_PLACE = TripLocation(Double.NaN, Double.NaN, "")

/**
 * Converts the entered values into a draft, or returns `null` without a place.
 *
 * Without a time the draft has no start, which validation reports instead of assuming midnight. The
 * end is the start plus the chosen duration, so moving the start moves the end too.
 */
internal fun ActivityFormFields.toDraft(zone: ZoneId, edited: Activity?): ActivityDraft? =
    place?.let {
      draftAt(it, zone, edited)
    }

private fun ActivityFormFields.draftAt(
    location: TripLocation,
    zone: ZoneId,
    edited: Activity?,
): ActivityDraft {
  val editedStart = edited?.startTime?.toDomainInstant()
  val editedStartAt = editedStart?.atZone(zone)
  // In a daylight-saving overlap the same local time exists twice, and rebuilding it would pick the
  // earlier one, so an unchanged start keeps its stored instant.
  val start =
      if (
          editedStartAt != null &&
              date == editedStartAt.toLocalDate() &&
              time == editedStartAt.toLocalTime()
      ) {
        editedStart
      } else {
        time?.let { date.atTime(it).atZone(zone).toInstant() }
      }
  // Adding the duration to the instant keeps the real length when the day changes its offset.
  return ActivityDraft(
      name = name.trim(),
      description = description.trim().ifEmpty { null },
      location = location,
      startTime = start,
      endTime = start?.let { begin -> duration?.let { begin + it } },
  )
}

/** How long this activity lasts, or `null` without both a start and an end. */
private fun Activity.length(): Duration? {
  val start = startTime ?: return null
  val end = endTime ?: return null
  return Duration.between(start.toDomainInstant(), end.toDomainInstant())
}

// The stored activity matches when it is exactly what the repository would create from [draft].
private fun Activity.matches(draft: ActivityDraft): Boolean =
    this == draft.toActivity(uid, tripId, createdByUserId, creationTime)

/** Shows this activity in the form; an activity without a start is shown on [fallbackDate]. */
private fun Activity.toFields(zone: ZoneId, fallbackDate: LocalDate): ActivityFormFields {
  val start = startTime?.atZone(zone)
  return ActivityFormFields(
      name = name,
      date = if (start == null) fallbackDate else start.toLocalDate(),
      time = start?.toLocalTime(),
      duration = length(),
      place = location,
      description = description.orEmpty(),
  )
}

private fun List<ActivityDraftError>.toFormErrors(placeChosen: Boolean): List<ActivityFormError> =
    map {
      when (it) {
        ActivityDraftError.BlankName -> ActivityFormError.BLANK_NAME
        ActivityDraftError.NameTooLong -> ActivityFormError.NAME_TOO_LONG
        ActivityDraftError.DescriptionTooLong -> ActivityFormError.DESCRIPTION_TOO_LONG
        ActivityDraftError.BlankLocationName,
        ActivityDraftError.InvalidLocationCoordinates ->
            if (placeChosen) ActivityFormError.INVALID_PLACE else ActivityFormError.MISSING_PLACE
        // The form never sets an end without a start, so both mean the start is missing.
        ActivityDraftError.MissingStartTime,
        ActivityDraftError.EndWithoutStart -> ActivityFormError.MISSING_TIME
        ActivityDraftError.EndBeforeStart -> ActivityFormError.END_BEFORE_START
      }
    }
    .distinct()

private fun Exception.toFormFailure(): ActivityFormFailure =
    when (this) {
      is ActivityCreationException.NotAuthenticated,
      is ActivityChangeException.NotAuthenticated -> ActivityFormFailure.NOT_SIGNED_IN
      is ActivityCreationException.PermissionDenied,
      is ActivityChangeException.PermissionDenied -> ActivityFormFailure.PERMISSION_DENIED
      is ActivityCreationException.Network,
      is ActivityChangeException.Network -> ActivityFormFailure.NETWORK
      is ActivityChangeException.NotFound -> ActivityFormFailure.REMOVED
      else -> ActivityFormFailure.UNKNOWN
    }
