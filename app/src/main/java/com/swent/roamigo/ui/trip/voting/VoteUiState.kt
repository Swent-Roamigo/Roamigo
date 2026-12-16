// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus

/** Single-vote draft, persisted ballot, and submission state owned by [VoteViewModel]. */
sealed interface VoteUiState {
  /** The vote is being loaded. */
  data object Loading : VoteUiState

  /** Closed-vote presentation scoped to the current ballot observation. */
  sealed interface Final : VoteUiState {
    val source: VoteSnapshotSource
  }

  /** The latest ballot read is unconfirmed, so there is no final result to display. */
  data class AwaitingFinal(override val source: VoteSnapshotSource) : Final

  /** A closed vote with a currently server-confirmed ballot result. */
  data class Closed(val vote: Vote, val result: VoteResult) : Final {
    override val source: VoteSnapshotSource
      get() = VoteSnapshotSource.SERVER_CONFIRMED

    val isUnresolvedTie: Boolean
      get() =
          result.isTie &&
              vote.status == VoteStatus.CLOSED &&
              vote.nextRoundVoteId == null &&
              vote.resolvedOptionId == null
  }

  /** The vote could not be loaded; [canRetry] says whether trying again can help. */
  data class LoadError(val reason: VoteLoadError) : VoteUiState {
    val canRetry: Boolean
      get() = reason != VoteLoadError.NOT_FOUND
  }

  /**
   * A loaded vote with the current ballot selection, submission, and live results.
   *
   * @property vote The vote currently displayed and interacted with.
   * @property persistedOptionId The latest choice from the repository stream, or null if no ballot
   *   has been persisted.
   * @property selectedOptionId The local choice displayed by the screen, or null if none is
   *   selected. May differ from [persistedOptionId] while editing or awaiting a write's echo.
   * @property submissionState The current ballot submission state.
   * @property syncState The state of realtime ballot synchronization after initial readiness.
   * @property isCreator Whether the authenticated member created this vote.
   * @property closingState The close operation's progress or failure, independent of ballots.
   * @property missingVoters Number of current members who have yet to vote in this round, or null
   *   when the count is zero or either source is unconfirmed.
   * @property optionByVoter Valid server-confirmed choices for this round, independent of the
   *   draft.
   * @property voteCounts Map from option ID to the current count derived from ballots. Options
   *   normally have an entry initialized to 0.
   */
  data class Ready(
      val vote: Vote,
      val persistedOptionId: String? = null,
      val selectedOptionId: String? = persistedOptionId,
      val submissionState: VoteSubmissionState = VoteSubmissionState.Idle,
      val syncState: VoteSyncState = VoteSyncState.Synced,
      val isCreator: Boolean = false,
      val closingState: VoteSubmissionState = VoteSubmissionState.Idle,
      val missingVoters: Int? = null,
      val optionByVoter: Map<String, String>? = null,
      val voteCounts: Map<String, Int> = vote.options.associate { it.uid to 0 },
  ) : VoteUiState {
    val hasUnsavedSelection: Boolean
      get() = selectedOptionId != persistedOptionId

    val isSubmitting: Boolean
      get() = submissionState == VoteSubmissionState.Submitting

    val isClosing: Boolean
      get() = closingState == VoteSubmissionState.Submitting

    val canClose: Boolean
      get() = isCreator && vote.status == VoteStatus.OPEN && canSelect

    val canSelect: Boolean
      get() =
          vote.status == VoteStatus.OPEN &&
              syncState == VoteSyncState.Synced &&
              !isSubmitting &&
              !isClosing

    val canSubmit: Boolean
      get() =
          vote.status == VoteStatus.OPEN &&
              canSelect &&
              hasUnsavedSelection &&
              vote.options.any { it.uid == selectedOptionId }

    val hasPersistedBallot: Boolean
      get() = persistedOptionId != null
  }
}

/** Why a vote could not be loaded or answered. */
enum class VoteLoadError {
  NOT_FOUND,
  VOTE_FAILED,
  BALLOTS_FAILED,
}

/** A write's outcome is independent of the continuous ballot observation. */
sealed interface VoteSubmissionState {
  /** Nothing is being submitted. */
  data object Idle : VoteSubmissionState

  /** The ballot is being sent. */
  data object Submitting : VoteSubmissionState

  /** The repository accepted the ballot. Otherwise behaves like [Idle]; used for ballots only. */
  data object Saved : VoteSubmissionState

  /** The ballot could not be sent. */
  data object Failed : VoteSubmissionState
}

/** A failed listener keeps the last ready state; retry waits for a fresh repository snapshot. */
sealed interface VoteSyncState {
  /** The ballot is confirmed by the server. */
  data object Synced : VoteSyncState

  /** The ballot is being sent again. */
  data object Retrying : VoteSyncState

  /** The ballot could not be confirmed. */
  data object Failed : VoteSyncState
}
