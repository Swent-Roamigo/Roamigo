// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.annotation.MainThread
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.toDomainInstant
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityCreationException
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.model.trip.activity.SuggestionWithVote
import com.swent.roamigo.model.trip.isCompletedOn
import com.swent.roamigo.ui.trip.activity.ActivityFormError
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.NO_PLACE
import com.swent.roamigo.ui.trip.activity.formDraft
import com.swent.roamigo.ui.trip.activity.proposedStart
import com.swent.roamigo.ui.trip.activity.restoreDraft
import com.swent.roamigo.ui.trip.activity.storeDraft
import com.swent.roamigo.ui.trip.activity.toFormErrors
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Binds a form instance to its opening account and any explicit read-only restriction.
 *
 * A restored navigation entry may lack [userId]. The form invalidates immediately so the current
 * account cannot inherit a draft whose origin is unknown.
 */
internal class SuggestionFormSession(
    val auth: AuthRepository,
    val trips: TripRepository,
    val userId: String?,
    val readOnly: Boolean = false,
)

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
    private val session: SuggestionFormSession,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val today: () -> LocalDate = { LocalDate.now(zone) },
) : ViewModel() {
  private val id =
      savedState.get<String>("id") ?: UUID.randomUUID().toString().also { savedState["id"] = it }
  private val state = MutableStateFlow(restore(trip))
  val uiState = state.asStateFlow()
  private var submissionJob: Job? = null

  init {
    if (ensureOriginatingAccount()) {
      viewModelScope.launch {
        session.auth.observeCurrentUser().first { it?.uid != session.userId }
        invalidateAccount()
      }
    }
  }

  /** Verifies the opening account and invalidates the form if it has changed or is missing. */
  @MainThread
  fun ensureOriginatingAccount(): Boolean {
    if (state.value.accountInvalidated) return false
    if (isOriginatingAccountCurrent()) return true
    invalidateAccount()
    return false
  }

  /** Checks the opening account without changing form state. */
  fun isOriginatingAccountCurrent(): Boolean =
      session.userId != null && session.auth.getCurrentUser()?.uid == session.userId

  private fun invalidateAccount() {
    // Latch invalidation so returning to the original account cannot restore this draft or result.
    savedState["completion"] = SuggestionSubmission.ACCOUNT_INVALIDATED.name
    state.value =
        SuggestionFormUiState(
            state.value.trip,
            submission = SuggestionSubmission.ACCOUNT_INVALIDATED,
        )
    submissionJob?.cancel()
  }

  private suspend fun tripWriteBlocker(): SuggestionSubmission? {
    if (session.readOnly) return SuggestionSubmission.TRIP_UNWRITABLE
    val trip =
        try {
          session.trips.getCurrentTrip(tripId)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          return SuggestionSubmission.TRIP_CHECK_FAILED
        }
    return if (trip == null || trip.isCompletedOn(today(), zone)) {
      SuggestionSubmission.TRIP_UNWRITABLE
    } else {
      null
    }
  }

  /** Changes the fields of the form. */
  @MainThread
  fun edit(change: (SuggestionFields) -> SuggestionFields) {
    val current = state.value
    if (!ensureOriginatingAccount() || !current.canSubmit) return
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
    if (!ensureOriginatingAccount()) return null
    val current = state.value
    val result = current.pendingResult as? SuggestionFormResult.Saved ?: return null
    savedState["completion"] = SuggestionSubmission.FINISHED.name
    state.value = current.copy(submission = SuggestionSubmission.FINISHED, pendingResult = null)
    return result.suggestionId
  }

  /** Submits the suggestion if the form is valid. */
  @MainThread
  fun submit() {
    val current = state.value
    if (!ensureOriginatingAccount() || !current.canSubmit) return
    savedState["attempted"] = true
    val draft = current.fields.draft(zone)
    val errors = validate(current.fields, draft)
    if (errors.isNotEmpty()) {
      state.value = current.copy(errors = errors, submission = SuggestionSubmission.EDITING)
      return
    }
    val saving = current.copy(errors = emptyList(), submission = SuggestionSubmission.SAVING)
    state.value = saving
    submissionJob = viewModelScope.launch { runSubmission(current, saving, draft) }
  }

  /** Saves [draft] and publishes the outcome, unless the account changed while it was running. */
  private suspend fun runSubmission(
      current: SuggestionFormUiState,
      saving: SuggestionFormUiState,
      draft: ActivityDraft,
  ) {
    if (!ensureOriginatingAccount()) return
    val outcome =
        try {
          saveUnlessBlocked(saving, draft) ?: return
        } catch (cancelled: CancellationException) {
          cancellationOutcome(current, saving, cancelled)
        } catch (invalid: ActivityCreationException.Validation) {
          saving.copy(
              submission = SuggestionSubmission.EDITING,
              errors = invalid.errors.toFormErrors(placeChosen = true),
          )
        } catch (failure: Exception) {
          saving.copy(submission = failure.toSubmission())
        }
    if (!ensureOriginatingAccount()) return
    if (!outcome.canSubmit) savedState["completion"] = outcome.submission.name
    state.value = outcome
  }

  /** The state after the write, or null when the account changed and nothing may be published. */
  private suspend fun saveUnlessBlocked(
      saving: SuggestionFormUiState,
      draft: ActivityDraft,
  ): SuggestionFormUiState? {
    val blocker = tripWriteBlocker()
    currentCoroutineContext().ensureActive()
    if (blocker != null) return saving.copy(submission = blocker)
    // The auth observer may lag behind a suspended lookup or write.
    if (!ensureOriginatingAccount()) return null
    val pair = repository.createSuggestionWithVote(tripId, id, draft, checkNotNull(session.userId))
    currentCoroutineContext().ensureActive()
    return if (pair.matches(draft)) {
      saving.copy(
          submission = SuggestionSubmission.SAVED,
          pendingResult = SuggestionFormResult.Saved(id),
      )
    } else {
      saving.copy(submission = SuggestionSubmission.ALREADY_SAVED)
    }
  }

  /**
   * A cancelled scope goes back to editing and rethrows; a timeout or other cancellation inside a
   * live scope is a failed attempt.
   */
  private suspend fun cancellationOutcome(
      current: SuggestionFormUiState,
      saving: SuggestionFormUiState,
      cancelled: CancellationException,
  ): SuggestionFormUiState {
    if (!currentCoroutineContext().isActive) {
      if (ensureOriginatingAccount()) {
        state.value = current.copy(submission = SuggestionSubmission.EDITING)
      }
      throw cancelled
    }
    return saving.copy(
        submission =
            if (cancelled is TimeoutCancellationException) SuggestionSubmission.NETWORK
            else SuggestionSubmission.UNKNOWN
    )
  }

  private fun Exception.toSubmission(): SuggestionSubmission =
      when (this) {
        is ActivityCreationException.NotAuthenticated -> SuggestionSubmission.SIGN_IN
        is ActivityCreationException.PermissionDenied -> SuggestionSubmission.PERMISSION
        is ActivityCreationException.PairConflict,
        is ActivityCreationException.TypeConflict -> SuggestionSubmission.CONFLICT
        is ActivityCreationException.Network -> SuggestionSubmission.NETWORK
        is IllegalArgumentException -> SuggestionSubmission.INVALID_REQUEST
        else -> SuggestionSubmission.UNKNOWN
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
    // Early builds stored sign-in failures as terminal. Keep their draft and ID retryable.
    val completion = savedState.get<String>("completion")
    if (completion == SuggestionSubmission.SIGN_IN.name) savedState.remove<String>("completion")
    val submission =
        savedState.get<String>("completion")?.let(SuggestionSubmission::valueOf)
            ?: SuggestionSubmission.EDITING
    if (submission == SuggestionSubmission.ACCOUNT_INVALIDATED) {
      return SuggestionFormUiState(trip, submission = submission)
    }
    val fields = savedState.restoreDraft() ?: SuggestionFields()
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
    fun factory(
        repository: SuggestionVoteRepository,
        tripId: String,
        trip: ActivityFormTrip,
        session: SuggestionFormSession,
    ) = viewModelFactory {
      initializer {
        SuggestionFormViewModel(
            repository,
            tripId,
            trip,
            createSavedStateHandle(),
            session = session,
        )
      }
    }
  }
}
