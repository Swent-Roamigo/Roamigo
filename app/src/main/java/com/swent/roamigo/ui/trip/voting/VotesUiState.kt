// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource

/**
 * Trip discovery and live card summaries owned by [VotesViewModel]; drafts belong to
 * [VoteViewModel].
 */
sealed interface VotesUiState {
  data object Loading : VotesUiState

  data object Empty : VotesUiState

  data object Error : VotesUiState

  /**
   * The last complete trip snapshot, grouped using the existing vote status. A ready snapshot may
   * contain suggestion state while both vote lists are empty. [hasVotes] indicates whether either
   * vote list contains documents.
   *
   * @property liveVotes OPEN votes, newest first with vote ID tie breaking.
   * @property closedVotes CLOSED votes in the same order.
   * @property liveSummaries Ballot-derived counts and current-user ballot presence, keyed by OPEN
   *   vote ID.
   * @property finalSummaries Currently confirmed results keyed by CLOSED vote ID. A missing entry
   *   means the result is unavailable.
   * @property finalBallotSources Provenance for presenting unavailable final results, including in
   *   the future Suggestions section. Entries belong to the current listener and are cleared when
   *   it ends or its vote changes. An absent entry is unknown. Consumers can use [finalSummaries]
   *   alone when they only need currently confirmed results.
   * @property syncState Whether the snapshot is current, reconnecting, or retained after failure.
   * @property suggestionVoting Derived suggestion lifecycle and approval state for this snapshot.
   */
  data class Ready(
      val liveVotes: List<Vote>,
      val closedVotes: List<Vote>,
      val syncState: VotesSyncState = VotesSyncState.SYNCED,
      val liveSummaries: Map<String, LiveVoteSummary> = emptyMap(),
      val finalSummaries: Map<String, VoteResult> = emptyMap(),
      val finalBallotSources: Map<String, VoteSnapshotSource> = emptyMap(),
      val suggestionVoting: SuggestionVotingState = SuggestionVotingState(),
  ) : VotesUiState {
    val hasVotes: Boolean
      get() = liveVotes.isNotEmpty() || closedVotes.isNotEmpty()

    /** Final ballot winners and explicit owner outcomes belong under Decided. */
    val decidedVotes: List<Vote>
      get() = closedVotes.filter {
        it.nextRoundVoteId == null &&
            (it.resolvedOptionId != null || finalSummaries[it.uid]?.hasUniqueWinner == true)
      }

    /** Delegated rounds stay stored but are represented by their successor in the normal list. */
    val unresolvedClosedVotes: List<Vote>
      get() = closedVotes.filter {
        it.nextRoundVoteId == null &&
            it.resolvedOptionId == null &&
            finalSummaries[it.uid]?.hasUniqueWinner != true
      }
  }
}

internal fun VotesUiState.confirmedTie(voteId: String): VoteUiState.Closed? {
  val ready = this as? VotesUiState.Ready ?: return null
  val vote = ready.closedVotes.firstOrNull { it.uid == voteId } ?: return null
  val result = ready.finalSummaries[voteId] ?: return null
  return VoteUiState.Closed(vote, result).takeIf { it.isUnresolvedTie }
}

/** Observation status after a non-empty trip vote snapshot has been displayed. */
enum class VotesSyncState {
  SYNCED,
  RETRYING,
  FAILED,
}

/** Ballot-derived card snapshot owned by [VotesViewModel], including options with no ballots. */
data class LiveVoteSummary(
    val counts: Map<String, Int>,
    val hasPersistedBallot: Boolean,
    val isCreator: Boolean = false,
)
