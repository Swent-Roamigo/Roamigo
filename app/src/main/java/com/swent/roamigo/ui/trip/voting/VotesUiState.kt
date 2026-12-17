// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.ui.trip.TripActivityState

/**
 * Trip discovery and live card summaries owned by [VotesViewModel]; drafts belong to
 * [VoteViewModel].
 */
sealed interface VotesUiState {
  /** The votes are being loaded. */
  data object Loading : VotesUiState

  /** The trip has no votes. */
  data object Empty : VotesUiState

  /** The votes could not be loaded. */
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
   *   the Suggestions section. Entries belong to the current listener and are cleared when it ends
   *   or its vote changes. An absent entry is unknown. Consumers can use [finalSummaries] alone
   *   when they only need currently confirmed results.
   * @property syncState Whether the snapshot is current, reconnecting, or retained after failure.
   * @property suggestionVoting Derived suggestion lifecycle and approval state for this snapshot.
   * @property activityState Availability of the entry-owned activity observation, when wired.
   * @property voteSource Provenance of the vote collection, including confirmed absence.
   */
  data class Ready(
      val liveVotes: List<Vote>,
      val closedVotes: List<Vote>,
      val syncState: VotesSyncState = VotesSyncState.SYNCED,
      val liveSummaries: Map<String, LiveVoteSummary> = emptyMap(),
      val finalSummaries: Map<String, VoteResult> = emptyMap(),
      val finalBallotSources: Map<String, VoteSnapshotSource> = emptyMap(),
      val suggestionVoting: SuggestionVotingState = SuggestionVotingState(),
      val activityState: TripActivityState? = null,
      val voteSource: VoteSnapshotSource = VoteSnapshotSource.UNKNOWN,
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

/**
 * Returns whether the displayed vote can perform [outcome]. Authorization invalidation blocks
 * ordinary and suggestion actions. Ordinary votes otherwise remain eligible by status. Suggestions
 * require a synced observation with a matching current round. Retrying or failed observation can
 * still support read-only browsing while access remains valid.
 */
internal fun VotesUiState.Ready.allowsVoteAction(
    id: String,
    outcome: SuggestionOutcome,
): Boolean {
  val candidates = if (outcome == SuggestionOutcome.OPEN) liveVotes else closedVotes
  if (activityState is TripActivityState.Invalidated || candidates.none { it.uid == id })
      return false
  return id !in suggestionVoting.suggestionVoteIds ||
      (syncState == VotesSyncState.SYNCED &&
          (activityState == null || activityState is TripActivityState.Current) &&
          suggestionVoting.suggestions.any { it.currentRound?.uid == id && it.outcome == outcome })
}

/** True only when observed data positively establishes that a ballot draft is obsolete. */
internal fun VotesUiState.Ready.invalidatesBallotDraft(id: String): Boolean {
  if (activityState is TripActivityState.Invalidated) return true
  if (voteSource == VoteSnapshotSource.SERVER_CONFIRMED && liveVotes.none { it.uid == id })
      return true
  if (id !in suggestionVoting.suggestionVoteIds || !suggestionVoting.linksConfirmed) return false
  return suggestionVoting.suggestions.none {
    it.currentRound?.uid == id && it.outcome == SuggestionOutcome.OPEN
  }
}

/** Whether a draft resolution of the vote [id] may be shown, which needs a confirmed state. */
internal fun VotesUiState.Ready.allowsResolutionDraft(id: String): Boolean =
    activityState !is TripActivityState.Invalidated &&
        (voteSource != VoteSnapshotSource.SERVER_CONFIRMED || closedVotes.any { it.uid == id }) &&
        (id !in suggestionVoting.suggestionVoteIds ||
            !suggestionVoting.linksConfirmed ||
            suggestionVoting.suggestions.any { suggestion ->
              val round = suggestion.currentRound
              round != null &&
                  suggestion.outcome != SuggestionOutcome.CONVERTED &&
                  (round.uid == id || round.parentVoteId == id)
            })

/**
 * The closed vote [voteId] if the server confirmed that it ended in a tie, and `null` otherwise.
 */
internal fun VotesUiState.confirmedTie(voteId: String): VoteUiState.Closed? {
  val ready = this as? VotesUiState.Ready ?: return null
  if (!ready.allowsVoteAction(voteId, SuggestionOutcome.UNRESOLVED_TIE)) return null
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
    val optionByVoter: Map<String, String>? = null,
)
