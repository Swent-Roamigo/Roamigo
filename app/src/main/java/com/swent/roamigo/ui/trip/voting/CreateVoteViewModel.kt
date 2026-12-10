// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.voting.MAX_VOTE_OPTIONS
import com.swent.roamigo.model.trip.voting.MIN_VOTE_OPTIONS
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteStatus
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the form for a new vote or a revote shows. */
data class CreateVoteUiState(
    val isRevote: Boolean = false,
    val question: String = "",
    val options: List<String> = listOf("", ""),
    val isSubmitting: Boolean = false,
    val error: CreateVoteError? = null,
    val createdVoteId: String? = null,
    val pendingVoteCreatedId: String? = null,
) {
  val isValid: Boolean
    get() =
        question.isNotBlank() &&
            options.size in MIN_VOTE_OPTIONS..MAX_VOTE_OPTIONS &&
            options.all { it.isNotBlank() }

  val canAddOption: Boolean
    get() = !isRevote && options.size < MAX_VOTE_OPTIONS && !isSubmitting && createdVoteId == null

  val canSubmit: Boolean
    get() = isValid && !isSubmitting && createdVoteId == null

  /**
   * True when closing would lose text the member typed into a new vote. A revote starts from the
   * old vote's options, so there is nothing of the member's own to lose until a vote is created.
   */
  val hasUnsavedDraft: Boolean
    get() =
        !isRevote &&
            createdVoteId == null &&
            (question.isNotBlank() || options.any { it.isNotBlank() })
}

/** Why a vote could not be created. */
enum class CreateVoteError {
  INVALID_INPUT,
  SUBMISSION_FAILED,
  REVOTE_RESULT_UNCONFIRMED,
  REVOTE_RESULT_CHANGED,
}

/**
 * Holds one vote draft. The caller supplies the current trip and authenticated member, and handles
 * navigation using [consumeVoteCreated]. Membership authorization belongs to the backend.
 */
class CreateVoteViewModel(
    private val voteRepository: VoteRepository,
    private val tripId: String,
    private val createdByUserId: String,
    private val clock: Clock = Clock.systemUTC(),
    private val revoteSource: Vote? = null,
    private val beforeSubmit: suspend (String?) -> RevoteCheck = { RevoteCheck.ALLOWED },
) : ViewModel() {
  private val _uiState =
      MutableStateFlow(
          revoteSource?.let {
            CreateVoteUiState(
                isRevote = true,
                question = it.question,
                options = it.options.map { option -> option.name },
            )
          } ?: CreateVoteUiState()
      )
  val uiState: StateFlow<CreateVoteUiState> = _uiState.asStateFlow()

  // Retain the request after failure: the server may have committed it before the response was
  // lost.
  private var pendingVote: Vote? = null

  /** Claims the success event once while keeping createdVoteId as durable completion state. */
  fun consumeVoteCreated(): String? =
      _uiState.getAndUpdate { it.copy(pendingVoteCreatedId = null) }.pendingVoteCreatedId

  private fun edit(transform: (CreateVoteUiState) -> CreateVoteUiState) {
    val state = _uiState.value
    if (state.isRevote || state.isSubmitting || state.createdVoteId != null) return
    val updated = transform(state).copy(error = null)
    if (updated.question != state.question || updated.options != state.options) pendingVote = null
    _uiState.value = updated
  }

  /** Sets the question of the vote. */
  fun updateQuestion(question: String) = edit { it.copy(question = question) }

  /** Adds an empty option, up to the maximum. */
  fun addOption() {
    if (!uiState.value.canAddOption) return
    edit { it.copy(options = it.options + "") }
  }

  /** Sets the text of the option at [index]. */
  fun updateOption(index: Int, text: String) = edit { state ->
    state.copy(options = state.options.mapIndexed { i, option -> if (i == index) text else option })
  }

  /** Removes the option at [index]. */
  fun removeOption(index: Int) = edit { state ->
    state.copy(options = state.options.filterIndexed { i, _ -> i != index })
  }

  /** Creates the vote, or the revote, from the form. */
  fun submitVote() {
    val draft = _uiState.value
    if (draft.isSubmitting || draft.createdVoteId != null) return
    if (!draft.isValid) {
      _uiState.update { it.copy(error = CreateVoteError.INVALID_INPUT) }
      return
    }
    // Set this before launching so consecutive taps cannot start concurrent writes.
    _uiState.update { it.copy(isSubmitting = true, error = null) }
    viewModelScope.launch {
      try {
        val validation = beforeSubmit(pendingVote?.uid)
        if (validation != RevoteCheck.ALLOWED) {
          val error =
              when (validation) {
                RevoteCheck.RESULT_UNCONFIRMED -> CreateVoteError.REVOTE_RESULT_UNCONFIRMED
                RevoteCheck.RESULT_CHANGED -> CreateVoteError.REVOTE_RESULT_CHANGED
                else -> null // The eligibility component displays the permission failure.
              }
          _uiState.update { it.copy(isSubmitting = false, error = error) }
          return@launch
        }
        currentCoroutineContext().ensureActive()
        val vote = pendingVote ?: buildVote(draft).also { pendingVote = it }
        if (revoteSource == null) voteRepository.createVote(vote)
        else voteRepository.createRevote(vote)
        _uiState.update {
          it.copy(isSubmitting = false, createdVoteId = vote.uid, pendingVoteCreatedId = vote.uid)
        }
      } catch (cancelled: CancellationException) {
        _uiState.update { it.copy(isSubmitting = false) }
        throw cancelled
      } catch (_: Exception) {
        _uiState.update { it.copy(isSubmitting = false, error = CreateVoteError.SUBMISSION_FAILED) }
      }
    }
  }

  private fun buildVote(draft: CreateVoteUiState): Vote {
    val now = clock.instant()
    return Vote(
        uid = UUID.randomUUID().toString(),
        tripId = tripId,
        question = revoteSource?.question ?: draft.question.trim(),
        options =
            revoteSource?.options
                ?: draft.options.map { VoteOption(UUID.randomUUID().toString(), it.trim()) },
        createdByUserId = createdByUserId,
        status = VoteStatus.OPEN,
        creationTime = Timestamp(now.epochSecond, now.nano),
        closingTime = null,
        winningOptionId = null,
        parentVoteId = revoteSource?.uid,
        round = (revoteSource?.round ?: 0) + 1,
    )
  }
}
