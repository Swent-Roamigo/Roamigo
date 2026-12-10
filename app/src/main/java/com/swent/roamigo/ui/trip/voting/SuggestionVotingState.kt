// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.voting

import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.activity.ActivitySnapshotSource
import com.swent.roamigo.model.trip.activity.SUGGESTION_NO_OPTION_ID
import com.swent.roamigo.model.trip.activity.SUGGESTION_YES_OPTION_ID
import com.swent.roamigo.model.trip.voting.SuggestionVoteLineage
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.ui.trip.TripActivityState

/**
 * Suggestion rows use the current round ID to read the existing live and final summaries. Vote IDs
 * include historical rounds. Missing links may reflect unavailable data or deletion.
 */
data class SuggestionVotingState(
    val suggestions: List<SuggestionVoting> = emptyList(),
    val suggestionVoteIds: Set<String> = emptySet(),
    val votesWithoutLinkedActivity: Set<String> = emptySet(),
    val linksConfirmed: Boolean = false,
    val historicalVoteIds: Set<String> = emptySet(),
)

/** A suggestion with the vote on it and what that vote decided. */
data class SuggestionVoting(
    val activity: Activity,
    val currentRound: Vote?,
    val outcome: SuggestionOutcome,
) {
  /** Whether a final Yes or No decision is currently verified. */
  val hasVerifiedOutcome: Boolean
    get() = outcome == SuggestionOutcome.APPROVED || outcome == SuggestionOutcome.REJECTED

  /**
   * Data-level approval for conversion. Independent Firestore queries do not form an atomic
   * snapshot. Membership, trip writability and trusted validation are required at conversion.
   */
  val meetsConversionApproval: Boolean
    get() = outcome == SuggestionOutcome.APPROVED
}

/** What the vote on a suggestion has decided so far. */
enum class SuggestionOutcome {
  OPEN,
  AWAITING_DATA,
  UNRESOLVED_TIE,
  APPROVED,
  REJECTED,
  NO_BALLOTS,
  INVALID_LINEAGE,
  INVALID_RESULT,
  CONVERTED,
}

/**
 * Derives the voting state of a suggestion from its activity and its votes. Only data the server
 * confirmed can approve or reject it.
 */
internal fun deriveSuggestionVoting(
    activityState: TripActivityState,
    voteSource: VoteSnapshotSource,
    lineage: SuggestionVoteLineage,
    confirmedResults: Map<String, VoteResult>,
): SuggestionVotingState {
  if (activityState is TripActivityState.Invalidated) {
    return SuggestionVotingState(suggestionVoteIds = lineage.suggestionVoteIds)
  }
  val linksConfirmed =
      activityState is TripActivityState.Current &&
          activityState.snapshot.source == ActivitySnapshotSource.SERVER_CONFIRMED &&
          voteSource == VoteSnapshotSource.SERVER_CONFIRMED
  val suggestions =
      activityState.snapshot
          ?.activities
          .orEmpty()
          .filter { it.activityType == ActivityType.SUGGESTION || it.linkedVoteId != null }
          .distinctBy { it.uid }
          .map { activity ->
            val vote = lineage.currentRoundsByActivityId[activity.uid]
            val outcome =
                when {
                  activity.activityType == ActivityType.ACCEPTED -> SuggestionOutcome.CONVERTED
                  vote == null ->
                      if (linksConfirmed) SuggestionOutcome.INVALID_LINEAGE
                      else SuggestionOutcome.AWAITING_DATA
                  vote.status == VoteStatus.OPEN -> SuggestionOutcome.OPEN
                  !linksConfirmed -> SuggestionOutcome.AWAITING_DATA
                  else -> finalOutcome(vote, confirmedResults[vote.uid])
                }
            SuggestionVoting(activity, vote, outcome)
          }
  return SuggestionVotingState(
      suggestions,
      lineage.suggestionVoteIds,
      lineage.votesWithoutLinkedActivity,
      linksConfirmed,
      lineage.historicalVoteIds,
  )
}

private fun finalOutcome(vote: Vote, result: VoteResult?): SuggestionOutcome {
  if (result == null) return SuggestionOutcome.AWAITING_DATA
  if (!result.isConsistentWith(vote)) return SuggestionOutcome.INVALID_RESULT
  val ownerChoice = vote.resolvedOptionId
  if (result.hasNoVotes) return SuggestionOutcome.NO_BALLOTS
  return when (ownerChoice ?: result.winningOptionIds.singleOrNull()) {
    SUGGESTION_YES_OPTION_ID -> SuggestionOutcome.APPROVED
    SUGGESTION_NO_OPTION_ID -> SuggestionOutcome.REJECTED
    else -> SuggestionOutcome.UNRESOLVED_TIE
  }
}

/**
 * Whether this result agrees with the stored [vote]: no invalid ballots, and an owner's decision
 * only where the result is a tie.
 */
internal fun VoteResult.isConsistentWith(vote: Vote): Boolean =
    !hasInvalidBallots &&
        (vote.resolvedOptionId == null || (isTie && vote.resolvedOptionId in winningOptionIds))
