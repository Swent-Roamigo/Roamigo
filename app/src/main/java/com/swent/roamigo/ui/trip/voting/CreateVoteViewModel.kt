// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import androidx.lifecycle.SavedStateHandle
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
import java.time.Instant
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
    val options: List<String> = List(MIN_VOTE_OPTIONS) { "" },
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
    private val savedStateHandle: SavedStateHandle?,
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
          } ?: savedStateHandle?.let(::restoreDraft) ?: CreateVoteUiState()
      )
  val uiState: StateFlow<CreateVoteUiState> = _uiState.asStateFlow()

  // Retain the request after failure: the server may have committed it before the response was
  // lost.
  private var pendingVote: Vote? = savedStateHandle?.let { restoreSubmission(it, _uiState.value) }

  init {
    if (pendingVote != null) {
      _uiState.update { it.copy(error = CreateVoteError.SUBMISSION_FAILED) }
    }
  }

  private fun restoreDraft(savedStateHandle: SavedStateHandle): CreateVoteUiState {
    val createdVoteId = savedStateHandle.get<String>(CREATED_VOTE_ID)
    return CreateVoteUiState(
        question = savedStateHandle.get<String>(QUESTION).orEmpty(),
        options =
            savedStateHandle.get<ArrayList<String>>(OPTIONS)?.toList()
                ?: List(MIN_VOTE_OPTIONS) { "" },
        createdVoteId = createdVoteId,
        pendingVoteCreatedId = createdVoteId,
    )
  }

  private fun restoreSubmission(
      savedStateHandle: SavedStateHandle,
      draft: CreateVoteUiState,
  ): Vote? {
    if (!draft.canSubmit) return null
    val id = savedStateHandle.get<String>(SUBMISSION_ID) ?: return null
    val options = savedStateHandle.get<ArrayList<String>>(SUBMISSION_OPTIONS) ?: return null
    val time = savedStateHandle.get<String>(SUBMISSION_TIME) ?: return null
    if (options.size != draft.options.size) return null
    val submittedAt = runCatching { Instant.parse(time) }.getOrNull() ?: return null
    return buildVote(draft, id, submittedAt, options)
  }

  private fun retainSubmission(vote: Vote) {
    pendingVote = vote
    val savedStateHandle = savedStateHandle ?: return
    savedStateHandle[SUBMISSION_TIME] =
        Instant.ofEpochSecond(vote.creationTime.seconds, vote.creationTime.nanoseconds.toLong())
            .toString()
    savedStateHandle[SUBMISSION_OPTIONS] = ArrayList(vote.options.map { it.uid })
    savedStateHandle[SUBMISSION_ID] = vote.uid
  }

  private fun clearSubmission() {
    pendingVote = null
    savedStateHandle?.remove<String>(SUBMISSION_ID)
    savedStateHandle?.remove<String>(SUBMISSION_TIME)
    savedStateHandle?.remove<ArrayList<String>>(SUBMISSION_OPTIONS)
  }

  private fun clearDraft() {
    clearSubmission()
    savedStateHandle?.remove<String>(QUESTION)
    savedStateHandle?.remove<ArrayList<String>>(OPTIONS)
  }

  /** Discards the saved draft when the user confirms leaving the form. */
  fun discardDraft() {
    val state = _uiState.value
    if (!state.hasUnsavedDraft || state.isSubmitting) return
    clearDraft()
    _uiState.value = CreateVoteUiState()
  }

  /** Claims the success event once while keeping createdVoteId as durable completion state. */
  fun consumeVoteCreated(): String? =
      _uiState.getAndUpdate { it.copy(pendingVoteCreatedId = null) }.pendingVoteCreatedId

  private fun edit(transform: (CreateVoteUiState) -> CreateVoteUiState) {
    val state = _uiState.value
    if (state.isRevote || state.isSubmitting || state.createdVoteId != null) return
    val updated = transform(state)
    if (updated.question != state.question || updated.options != state.options) {
      clearSubmission()
      savedStateHandle?.set(QUESTION, updated.question)
      savedStateHandle?.set(OPTIONS, ArrayList(updated.options))
      _uiState.value = updated.copy(error = null)
    }
  }

  /** Sets the question of the vote. */
  fun updateQuestion(question: String) = edit {
    it.copy(question = question.truncateUtf16(MAX_NEW_VOTE_QUESTION_LENGTH))
  }

  /** Adds an empty option, up to the maximum. */
  fun addOption() {
    if (!uiState.value.canAddOption) return
    edit { it.copy(options = it.options + "") }
  }

  /** Sets the text of the option at [index]. */
  fun updateOption(index: Int, text: String) = edit { state ->
    val limited = text.truncateUtf16(MAX_NEW_VOTE_OPTION_LENGTH)
    state.copy(
        options = state.options.mapIndexed { i, option -> if (i == index) limited else option }
    )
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
        val vote = pendingVote ?: buildVote(draft).also(::retainSubmission)
        if (revoteSource == null) voteRepository.createVote(vote)
        else voteRepository.createRevote(vote)
        if (savedStateHandle != null) {
          savedStateHandle[CREATED_VOTE_ID] = vote.uid
          clearDraft()
        }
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

  private fun buildVote(
      draft: CreateVoteUiState,
      id: String = UUID.randomUUID().toString(),
      now: Instant = clock.instant(),
      optionIds: List<String> = draft.options.map { UUID.randomUUID().toString() },
  ): Vote =
      Vote(
          uid = id,
          tripId = tripId,
          question = revoteSource?.question ?: draft.question.trim(),
          options =
              revoteSource?.options
                  ?: draft.options.zip(optionIds) { option, optionId ->
                    VoteOption(optionId, option.trim())
                  },
          createdByUserId = createdByUserId,
          status = VoteStatus.OPEN,
          creationTime = Timestamp(now.epochSecond, now.nano),
          closingTime = null,
          winningOptionId = null,
          parentVoteId = revoteSource?.uid,
          round = (revoteSource?.round ?: 0) + 1,
      )

  internal companion object {
    // Bound the text placed in the activity's saved-instance-state Bundle.
    const val MAX_NEW_VOTE_QUESTION_LENGTH = 500
    const val MAX_NEW_VOTE_OPTION_LENGTH = 256

    private const val QUESTION = "vote.question"
    private const val OPTIONS = "vote.options"
    private const val SUBMISSION_ID = "vote.submission.id"
    private const val SUBMISSION_TIME = "vote.submission.time"
    private const val SUBMISSION_OPTIONS = "vote.submission.options"
    private const val CREATED_VOTE_ID = "vote.createdId"

    fun newVoteKey(tripId: String, userId: String) = "new-vote:$tripId:$userId"
  }
}

private fun String.truncateUtf16(maxLength: Int): String {
  if (length <= maxLength) return this
  // A high surrogate at the cutoff would leave half a Unicode code point in the draft.
  val end = if (this[maxLength - 1].isHighSurrogate()) maxLength - 1 else maxLength
  return substring(0, end)
}
