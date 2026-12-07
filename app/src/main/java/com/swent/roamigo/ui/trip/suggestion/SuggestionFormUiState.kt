// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.annotation.StringRes
import com.swent.roamigo.R
import com.swent.roamigo.ui.trip.activity.ActivityFormError
import com.swent.roamigo.ui.trip.activity.ActivityFormField
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.FormDraftFields
import com.swent.roamigo.ui.trip.activity.contains

/**
 * The suggestion draft as entered. The proposed date and time can each be absent while editing.
 * Submission requires both scheduling fields or neither.
 */
internal typealias SuggestionFields = FormDraftFields

/**
 * Where the suggestion form stands in submission.
 *
 * @property message the failure message resource, or `null` in states without a failure.
 * @property retryable whether a failure permits editing and resubmission with the same suggestion
 *   ID. After a non-retryable failure, this form instance keeps the draft and blocks editing and
 *   submission. The user can leave according to the discard policy. Retryable failures do not
 *   persist as completion states.
 */
internal enum class SuggestionSubmission(
    @get:StringRes val message: Int? = null,
    val retryable: Boolean = false,
) {
  /** The user can edit and submit the draft. */
  EDITING,

  /** Trip validation or the atomic suggestion and vote write is in progress. */
  SAVING,

  /** Persistence is confirmed and [SuggestionFormUiState.pendingResult] awaits acknowledgement. */
  SAVED,

  /** The result was acknowledged. The route may still need to close the form after restoration. */
  FINISHED,

  /** The originating account changed. The draft and pending result are no longer accessible. */
  ACCOUNT_INVALIDATED,

  /** The repository requires a signed-in user. The draft and ID remain available for retry. */
  SIGN_IN(R.string.suggestion_sign_in, retryable = true),

  /** The user lacks permission to submit to this trip. */
  PERMISSION(R.string.suggestion_permission),

  /** The ID conflicts with an existing record or suggestion and vote pair. */
  CONFLICT(R.string.suggestion_conflict),

  /** An invalid request identifier prevents submission from this form. */
  INVALID_REQUEST(R.string.suggestion_invalid_request),

  /** An earlier submission was stored, but the details changed since then were not persisted. */
  ALREADY_SAVED(R.string.suggestion_already_saved),

  /** The trip is currently unavailable for suggestion creation. */
  TRIP_UNWRITABLE(R.string.suggestion_trip_unwritable, true),

  /** The current trip could not be verified. */
  TRIP_CHECK_FAILED(R.string.suggestion_trip_check_failed, true),

  /** A network failure left the submission unconfirmed. */
  NETWORK(R.string.suggestion_network, true),

  /** An unexpected failure left the submission unconfirmed. */
  UNKNOWN(R.string.suggestion_unknown, true),
}

/** A confirmed submission result for the route to consume. */
internal sealed interface SuggestionFormResult {
  /** The suggestion identified by [suggestionId] was stored with its linked vote. */
  data class Saved(val suggestionId: String) : SuggestionFormResult
}

/**
 * The state rendered by the suggestion form.
 *
 * @property trip the trip the suggestion belongs to.
 * @property fields the draft values entered so far.
 * @property submission the current submission stage or failure.
 * @property errors the field problems shown after a submission attempt.
 * @property pendingResult the confirmed result awaiting route acknowledgement, or `null`. Only
 *   SAVED carries a pending result. Acknowledgement clears it and moves to FINISHED before the
 *   route navigates.
 */
internal data class SuggestionFormUiState(
    val trip: ActivityFormTrip,
    val fields: SuggestionFields = SuggestionFields(),
    val submission: SuggestionSubmission = SuggestionSubmission.EDITING,
    val errors: List<ActivityFormError> = emptyList(),
    val pendingResult: SuggestionFormResult? = null,
) {
  /** Whether this form is permanently invalidated for this session. */
  val accountInvalidated
    get() = submission == SuggestionSubmission.ACCOUNT_INVALIDATED

  /** Whether trip validation or the atomic write is in progress. */
  val saving
    get() = submission == SuggestionSubmission.SAVING

  /** Whether the user can edit and submit the draft. */
  val canSubmit
    get() = submission == SuggestionSubmission.EDITING || submission.retryable

  /** Whether the user can leave, subject to [needsDiscard]. */
  val canClose
    get() = !accountInvalidated && !saving && submission != SuggestionSubmission.SAVED

  /** Whether to confirm discarding a nonempty draft before the result has been consumed. */
  val needsDiscard
    get() = submission != SuggestionSubmission.FINISHED && fields != SuggestionFields()

  /** Whether the chosen date warrants a trip-range warning. An absent date produces no warning. */
  val outsideTrip
    get() = fields.date?.let { it !in trip } == true

  /**
   * Returns the first error's message resource for [field], or `null`, using suggestion wording
   * where applicable.
   */
  fun errorFor(field: ActivityFormField): Int? =
      when (val error = errors.firstOrNull { it.field == field }) {
        ActivityFormError.BLANK_NAME -> R.string.suggestion_missing_name
        ActivityFormError.MISSING_PLACE -> R.string.suggestion_missing_place
        ActivityFormError.MISSING_TIME -> R.string.suggestion_missing_time
        else -> error?.message
      }
}
