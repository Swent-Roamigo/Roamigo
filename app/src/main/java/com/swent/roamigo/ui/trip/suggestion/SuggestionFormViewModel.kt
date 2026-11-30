// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.toDomainInstant
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.activity.ActivityCreationException
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.model.trip.activity.SuggestionWithVote
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.ui.trip.activity.ActivityFormError
import com.swent.roamigo.ui.trip.activity.ActivityFormField
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.NO_PLACE
import com.swent.roamigo.ui.trip.activity.toFormErrors
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class SuggestionFields(
    val name: String = "",
    val place: TripLocation? = null,
    val date: LocalDate? = null,
    val time: LocalTime? = null,
    val description: String = "",
) {
  fun draft(zone: ZoneId) =
      ActivityDraft(
          name = name.trim(),
          description = description.trim().ifEmpty { null },
          location = place ?: NO_PLACE,
          startTime = date?.let { day -> time?.let { day.atTime(it).atZone(zone).toInstant() } },
          endTime = null,
      )
}

internal enum class SuggestionSubmission(val message: Int? = null, val retryable: Boolean = false) {
  EDITING,
  SAVING,
  SAVED,
  FINISHED,
  SIGN_IN(R.string.suggestion_sign_in),
  PERMISSION(R.string.suggestion_permission),
  CONFLICT(R.string.suggestion_conflict),
  ALREADY_SAVED(R.string.suggestion_already_saved),
  NETWORK(R.string.suggestion_network, true),
  UNKNOWN(R.string.suggestion_unknown, true),
}

internal data class SuggestionFormUiState(
    val trip: ActivityFormTrip,
    val fields: SuggestionFields = SuggestionFields(),
    val submission: SuggestionSubmission = SuggestionSubmission.EDITING,
    val errors: List<ActivityFormError> = emptyList(),
) {
  val saving
    get() = submission == SuggestionSubmission.SAVING

  val canSubmit
    get() = submission == SuggestionSubmission.EDITING || submission.retryable

  val canClose
    get() = !saving && submission != SuggestionSubmission.SAVED

  val needsDiscard
    get() = submission != SuggestionSubmission.FINISHED && fields != SuggestionFields()

  val outsideTrip
    get() = fields.date?.let { it !in trip.startDate..trip.endDate } == true

  fun errorFor(field: ActivityFormField): Int? =
      when (val error = errors.firstOrNull { it.field == field }) {
        ActivityFormError.BLANK_NAME -> R.string.suggestion_missing_name
        ActivityFormError.MISSING_PLACE -> R.string.suggestion_missing_place
        ActivityFormError.MISSING_TIME -> R.string.suggestion_missing_time
        else -> error?.message
      }
}

/**
 * Owns one draft and one saved-state ID, including after an ambiguous write or process recreation.
 */
internal class SuggestionFormViewModel(
    private val repository: SuggestionVoteRepository,
    private val tripId: String,
    trip: ActivityFormTrip,
    private val savedState: SavedStateHandle,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {
  private val id =
      savedState.get<String>("id") ?: UUID.randomUUID().toString().also { savedState["id"] = it }
  private val state = MutableStateFlow(restore(trip))
  val uiState = state.asStateFlow()

  fun edit(change: (SuggestionFields) -> SuggestionFields) {
    val current = state.value
    if (!current.canSubmit) return
    val fields = change(current.fields)
    saveFields(fields)
    state.value =
        current.copy(
            fields = fields,
            submission = SuggestionSubmission.EDITING,
            errors = visibleErrors(fields),
        )
  }

  /** Claims the confirmed save once. A restored completed form can simply be closed. */
  fun consumeSaved(): Boolean {
    if (state.value.submission != SuggestionSubmission.SAVED) return false
    state.value = state.value.copy(submission = SuggestionSubmission.FINISHED)
    return true
  }

  fun submit() {
    val current = state.value
    if (!current.canSubmit) return
    savedState["attempted"] = true
    val draft = current.fields.draft(zone)
    val errors = validate(current.fields, draft)
    if (errors.isNotEmpty()) {
      state.value = current.copy(errors = errors, submission = SuggestionSubmission.EDITING)
      return
    }
    state.value = current.copy(errors = emptyList(), submission = SuggestionSubmission.SAVING)
    viewModelScope.launch {
      try {
        val pair = repository.createSuggestionWithVote(tripId, id, draft)
        when {
          !pair.hasExpectedLinks() -> fail(SuggestionSubmission.CONFLICT)
          !pair.matches(draft) -> fail(SuggestionSubmission.ALREADY_SAVED)
          else -> {
            savedState["completion"] = SuggestionSubmission.FINISHED.name
            state.value = state.value.copy(submission = SuggestionSubmission.SAVED)
          }
        }
      } catch (cancelled: CancellationException) {
        state.value = current.copy(submission = SuggestionSubmission.EDITING)
        throw cancelled
      } catch (invalid: ActivityCreationException.Validation) {
        state.value =
            current.copy(
                submission = SuggestionSubmission.EDITING,
                errors = invalid.errors.toFormErrors(placeChosen = true),
            )
      } catch (failure: Exception) {
        fail(
            when (failure) {
              is ActivityCreationException.NotAuthenticated -> SuggestionSubmission.SIGN_IN
              is ActivityCreationException.PermissionDenied -> SuggestionSubmission.PERMISSION
              is ActivityCreationException.PairConflict,
              is ActivityCreationException.TypeConflict,
              is IllegalArgumentException -> SuggestionSubmission.CONFLICT
              is ActivityCreationException.Network -> SuggestionSubmission.NETWORK
              else -> SuggestionSubmission.UNKNOWN
            }
        )
      }
    }
  }

  // As in the activity form, reveal field errors after the first submission attempt.
  private fun visibleErrors(fields: SuggestionFields): List<ActivityFormError> =
      if (savedState.get<Boolean>("attempted") == true) validate(fields, fields.draft(zone))
      else emptyList()

  private fun validate(fields: SuggestionFields, draft: ActivityDraft): List<ActivityFormError> =
      draft.validate(startRequired = false).toFormErrors(fields.place != null) +
          when {
            fields.date != null && fields.time == null -> listOf(ActivityFormError.MISSING_TIME)
            fields.date == null && fields.time != null -> listOf(ActivityFormError.MISSING_DATE)
            else -> emptyList()
          }

  private fun fail(reason: SuggestionSubmission) {
    if (!reason.retryable) savedState["completion"] = reason.name
    state.value = state.value.copy(submission = reason)
  }

  private fun SuggestionWithVote.hasExpectedLinks(): Boolean {
    val voteId = initialSuggestionVoteId(id)
    return activity.uid == id &&
        activity.tripId == tripId &&
        activity.activityType == ActivityType.SUGGESTION &&
        activity.linkedVoteId == voteId &&
        vote.uid == voteId &&
        vote.tripId == tripId &&
        vote.suggestionId == id
  }

  // An idempotent retry can return the original draft. Compare only submitted values, using
  // Firestore's timestamp precision and ignoring metadata and the current vote outcome.
  private fun SuggestionWithVote.matches(draft: ActivityDraft): Boolean =
      activity.name == draft.name &&
          activity.description == draft.description &&
          activity.location == draft.location &&
          activity.endTime == null &&
          activity.startTime?.toDomainInstant() == draft.startTime?.truncatedTo(ChronoUnit.MICROS)

  private fun saveFields(fields: SuggestionFields) {
    savedState["name"] = fields.name
    savedState["date"] = fields.date?.toString()
    savedState["time"] = fields.time?.toString()
    savedState["description"] = fields.description
    savedState["placeName"] = fields.place?.name
    savedState["latitude"] = fields.place?.latitude
    savedState["longitude"] = fields.place?.longitude
    savedState["country"] = fields.place?.countryCode
  }

  private fun restore(trip: ActivityFormTrip): SuggestionFormUiState {
    val place =
        savedState.get<String>("placeName")?.let {
          TripLocation(
              checkNotNull(savedState["latitude"]),
              checkNotNull(savedState["longitude"]),
              it,
              savedState["country"],
          )
        }
    val fields =
        SuggestionFields(
            name = savedState.get<String>("name").orEmpty(),
            place = place,
            date = savedState.get<String>("date")?.let(LocalDate::parse),
            time = savedState.get<String>("time")?.let(LocalTime::parse),
            description = savedState.get<String>("description").orEmpty(),
        )
    val submission =
        savedState.get<String>("completion")?.let(SuggestionSubmission::valueOf)
            ?: SuggestionSubmission.EDITING
    return SuggestionFormUiState(trip, fields, submission, visibleErrors(fields))
  }

  companion object {
    /** Supplies a navigation-scoped saved-state handle and the atomic creation repository. */
    fun factory(repository: SuggestionVoteRepository, tripId: String, trip: ActivityFormTrip) =
        viewModelFactory {
          initializer {
            SuggestionFormViewModel(repository, tripId, trip, createSavedStateHandle())
          }
        }
  }
}
