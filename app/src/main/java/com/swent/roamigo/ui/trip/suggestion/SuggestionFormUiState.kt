// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.annotation.StringRes
import com.swent.roamigo.R
import com.swent.roamigo.ui.trip.activity.ActivityFormError
import com.swent.roamigo.ui.trip.activity.ActivityFormField
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.FormDraftFields

internal typealias SuggestionFields = FormDraftFields

internal enum class SuggestionSubmission(
    @get:StringRes val message: Int? = null,
    val retryable: Boolean = false,
) {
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
    val pendingResult: String? = null,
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
