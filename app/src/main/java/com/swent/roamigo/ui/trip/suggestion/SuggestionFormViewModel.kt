// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.annotation.MainThread
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.toDomainInstant
import com.swent.roamigo.model.trip.activity.ActivityCreationException
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.model.trip.activity.SuggestionWithVote
import com.swent.roamigo.ui.trip.activity.ActivityFormError
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.NO_PLACE
import com.swent.roamigo.ui.trip.activity.formDraft
import com.swent.roamigo.ui.trip.activity.proposedStart
import com.swent.roamigo.ui.trip.activity.restoreDraft
import com.swent.roamigo.ui.trip.activity.storeDraft
import com.swent.roamigo.ui.trip.activity.toFormErrors
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private fun SuggestionFields.draft(zone: ZoneId): ActivityDraft =
    formDraft(name, description, place ?: NO_PLACE, proposedStart(date, time, zone))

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

  @MainThread
  fun edit(change: (SuggestionFields) -> SuggestionFields) {
    val current = state.value
    if (!current.canSubmit) return
    val fields = change(current.fields)
    savedState.storeDraft(fields)
    state.value =
        current.copy(
            fields = fields,
            submission = SuggestionSubmission.EDITING,
            errors = visibleErrors(fields),
        )
  }

  /**
   * Claims the saved suggestion ID before the route acts on it. A process death between this
   * acknowledgement and navigation can interrupt navigation. Restoration also depends on when
   * Android last saved the handle.
   */
  @MainThread
  fun consumeSaved(): String? {
    val current = state.value
    val result = current.pendingResult as? SuggestionFormResult.Saved ?: return null
    savedState["completion"] = SuggestionSubmission.FINISHED.name
    state.value = current.copy(submission = SuggestionSubmission.FINISHED, pendingResult = null)
    return result.suggestionId
  }

  @MainThread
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
        currentCoroutineContext().ensureActive()
        if (pair.matches(draft)) {
          savedState["completion"] = SuggestionSubmission.SAVED.name
          state.value =
              state.value.copy(
                  submission = SuggestionSubmission.SAVED,
                  pendingResult = SuggestionFormResult.Saved(id),
              )
        } else {
          fail(SuggestionSubmission.ALREADY_SAVED)
        }
      } catch (cancelled: CancellationException) {
        if (!currentCoroutineContext().isActive) {
          state.value = current.copy(submission = SuggestionSubmission.EDITING)
          throw cancelled
        }
        fail(
            if (cancelled is TimeoutCancellationException) SuggestionSubmission.NETWORK
            else SuggestionSubmission.UNKNOWN
        )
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
              is ActivityCreationException.TypeConflict -> SuggestionSubmission.CONFLICT
              is ActivityCreationException.Network -> SuggestionSubmission.NETWORK
              is IllegalArgumentException -> SuggestionSubmission.INVALID_REQUEST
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

  // An idempotent retry can return the original draft. Compare only submitted values, using
  // Firestore's timestamp precision and ignoring metadata and the current vote outcome.
  private fun SuggestionWithVote.matches(draft: ActivityDraft): Boolean =
      activity.name == draft.name &&
          activity.description == draft.description &&
          activity.location == draft.location &&
          activity.endTime == null &&
          activity.startTime?.toDomainInstant()?.truncatedTo(ChronoUnit.MICROS) ==
              draft.startTime?.truncatedTo(ChronoUnit.MICROS)

  private fun restore(trip: ActivityFormTrip): SuggestionFormUiState {
    val fields = savedState.restoreDraft() ?: SuggestionFields()
    // Early builds stored sign-in failures as terminal. Keep their draft and ID retryable.
    val completion = savedState.get<String>("completion")
    if (completion == SuggestionSubmission.SIGN_IN.name) savedState.remove<String>("completion")
    val submission =
        savedState.get<String>("completion")?.let(SuggestionSubmission::valueOf)
            ?: SuggestionSubmission.EDITING
    return SuggestionFormUiState(
        trip,
        fields,
        submission,
        visibleErrors(fields),
        pendingResult =
            if (submission == SuggestionSubmission.SAVED) SuggestionFormResult.Saved(id) else null,
    )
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
