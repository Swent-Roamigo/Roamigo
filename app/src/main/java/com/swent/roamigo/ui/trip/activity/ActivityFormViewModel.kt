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
import com.swent.roamigo.model.place.PlaceSearchAreaState
import com.swent.roamigo.model.place.placeSearchAreaOf
import com.swent.roamigo.model.toDomainInstant
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityChangeException
import com.swent.roamigo.model.trip.activity.ActivityCreationException
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.MAX_ACTIVITY_NAME_LENGTH
import com.swent.roamigo.model.trip.activity.toActivity
import com.swent.roamigo.model.trip.activity.toDraft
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
 * It also reads the trip's destinations once, for both modes, into
 * [ActivityFormUiState.placeSearchArea]: the place picker only reads its area when it opens, so it
 * waits for the answer.
 *
 * The draft and its activity ID are kept in [savedState], so the form survives process death while
 * the user is in the place picker, and a retry after it still reuses the same ID.
 */
class ActivityFormViewModel(
    private val repository: ActivityRepository,
    private val tripRepository: TripRepository,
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

  // Tells a name filled in from the place from one the user typed, which the place must not
  // replace.
  private var nameAutoFilled: Boolean = savedState[KEY_NAME_AUTOFILLED] ?: false
    set(value) {
      field = value
      savedState[KEY_NAME_AUTOFILLED] = value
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

  init {
    loadPlaceSearchArea()
  }

  /** Changes the activity name. */
  fun updateName(name: String) {
    nameAutoFilled = false
    edit { it.copy(name = name) }
  }

  /** Changes the day of the activity. */
  fun updateDate(date: LocalDate) = edit { it.copy(date = date) }

  /**
   * Changes the start time, or removes it with `null`. The duration is kept, so a set end moves
   * with the start.
   */
  fun updateTime(time: LocalTime?) = edit { it.copy(time = time) }

  /** Changes how long the activity lasts, or removes its end with `null`. */
  fun updateDuration(duration: Duration?) = edit { it.copy(duration = duration) }

  /**
   * Sets the place picked in the place picker. When creating, an activity is usually the place
   * itself, so a name that is still empty, or still the previous place's name, becomes the new
   * place's name, trimmed and cut to the name limit. A name the user wrote is kept, even when it
   * matches the previous place, and so is the name of an activity being edited.
   */
  fun updatePlace(place: TripLocation) = edit {
    val followsPlace =
        editedActivity == null &&
            (it.name.isBlank() || (nameAutoFilled && it.name == it.place?.name?.asActivityName()))
    if (followsPlace) nameAutoFilled = true
    it.copy(place = place, name = if (followsPlace) place.name.asActivityName() else it.name)
  }

  private fun String.asActivityName() = trim().take(MAX_ACTIVITY_NAME_LENGTH)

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

  private fun loadPlaceSearchArea() {
    viewModelScope.launch {
      val destinations =
          try {
            tripRepository.getTrip(mode.tripId)?.destinations.orEmpty()
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            // Searching everywhere is better than a form that cannot pick a place.
            emptyList()
          }
      _uiState.update {
        it.copy(
            placeSearchArea = PlaceSearchAreaState.Ready(placeSearchAreaOf(destinations)),
            savedPlaces = destinations.distinct(),
        )
      }
    }
  }

  private suspend fun store(draft: ActivityDraft): Activity =
      when (mode) {
        is ActivityFormMode.Create -> repository.createActivity(mode.tripId, activityId, draft)
        // Only the fields the user changed are sent, so other members' edits of the rest stay.
        is ActivityFormMode.Edit ->
            repository.updateActivity(mode.tripId, activityId, draft, shownOriginal(mode.activity))
      }

  // The details as the form first showed them, so a stored value it only shows differently, like
  // a padded description, is not sent as a change. An end the form cannot show because it comes
  // before the start, or without one, is still cleared, since it would make the patch invalid.
  private fun shownOriginal(activity: Activity): ActivityDraft {
    val stored = activity.toDraft()
    val shown = initialFields.draftAt(activity.location, zone, activity)
    val start = stored.startTime
    val end = stored.endTime ?: return shown
    return if (start == null || end < start) shown.copy(endTime = end) else shown
  }

  // Only a creation retry can return values stored by an earlier attempt: an update always stores
  // the fields it changed.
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
          .validate(startRequired = true, keptLocation = editedActivity?.location)
          .toFormErrors(placeChosen = place != null)

  // Read from the draft, so the shown end is the one that would be stored, across DST changes too.
  private fun ActivityFormFields.end(): LocalDateTime? =
      draftAt(place ?: NO_PLACE, zone, editedActivity).endTime?.atZone(zone)?.toLocalDateTime()

  companion object {
    /** Builds the form's ViewModel; the place picker gets its own repository from the Route. */
    fun factory(
        repository: ActivityRepository,
        tripRepository: TripRepository,
        mode: ActivityFormMode,
        trip: ActivityFormTrip,
        zone: ZoneId = ZoneId.systemDefault(),
    ) = viewModelFactory {
      initializer {
        ActivityFormViewModel(
            repository,
            tripRepository,
            mode,
            trip,
            createSavedStateHandle(),
            zone,
        )
      }
    }
  }
}

private const val KEY_ACTIVITY_ID = "activity_form_id"
private const val KEY_SAVE_ATTEMPTED = "activity_form_save_attempted"
private const val KEY_NAME_AUTOFILLED = "activity_form_name_autofilled"
// The duration is specific to activities, so it is stored next to the draft shared with
// suggestions.
private const val KEY_DURATION = "activity_form_duration"

private fun SavedStateHandle.storeFields(fields: ActivityFormFields) {
  storeDraft(
      FormDraftFields(fields.name, fields.place, fields.date, fields.time, fields.description)
  )
  this[KEY_DURATION] = fields.duration?.toString()
}

private fun SavedStateHandle.restoreFields(): ActivityFormFields? {
  val draft = restoreDraft() ?: return null
  val date = draft.date ?: return null
  return ActivityFormFields(
      name = draft.name,
      date = date,
      time = draft.time,
      duration = get<String>(KEY_DURATION)?.let(Duration::parse),
      place = draft.place,
      description = draft.description,
  )
}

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
        proposedStart(date, time, zone)
      }
  // Adding the duration to the instant keeps the real length when the day changes its offset.
  val length = duration
  val end = start?.let { began -> length?.let { began + it } }
  return formDraft(name, description, location, start, end)
}

/**
 * How long this activity lasts, or `null` without both a start and an end. An end that does not
 * come after the start, which only older or other clients can store, is shown as no duration, since
 * the chips and the dialog only offer positive lengths.
 */
private fun Activity.length(): Duration? {
  val start = startTime ?: return null
  val end = endTime ?: return null
  return Duration.between(start.toDomainInstant(), end.toDomainInstant()).takeIf {
    !it.isNegative && !it.isZero
  }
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
