// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.voting

/**
 * Derived from complete ballot snapshots; never persisted alongside the vote. [currentUserOptionId]
 * is the requested member's persisted ballot choice, when available.
 *
 * @property optionByVoter Choices keyed by voter ID, or null for an unreliable ballot set.
 * @property hasInvalidBallots Whether the snapshot contains an unknown option, blank voter ID, or
 *   repeated voter. Suggestion approval requires valid ballots. This flag leaves the ordinary
 *   counts and winners intact.
 */
data class VoteResult(
    val counts: Map<String, Int>,
    val winningOptionIds: Set<String>,
    val currentUserOptionId: String? = null,
    val optionByVoter: Map<String, String>? = emptyMap(),
) {
  val hasInvalidBallots: Boolean
    get() = optionByVoter == null

  val castBallots: Int
    get() = counts.values.sum()

  val winnerBallots: Int
    get() = winningOptionIds.singleOrNull()?.let { counts[it] } ?: 0

  val summary: VoteSummary?
    get() =
        when {
          !hasUniqueWinner || castBallots == 0 -> null
          winnerBallots == castBallots -> VoteSummary.UNANIMOUS
          winnerBallots * 2 > castBallots -> VoteSummary.MAJORITY
          else -> VoteSummary.PLURALITY
        }

  val hasUniqueWinner: Boolean
    get() = winningOptionIds.size == 1

  val isTie: Boolean
    get() = winningOptionIds.size > 1

  val hasNoVotes: Boolean
    get() = winningOptionIds.isEmpty()
}

/**
 * Counts each ballot for a known option and excludes ballots for unknown options from the tally.
 * Unknown options, blank voter IDs and repeated voters set [VoteResult.hasInvalidBallots]. Ballots
 * for known options still contribute to counts and winners even when voter IDs are blank or
 * repeated.
 */
fun calculateVoteResult(
    options: List<VoteOption>,
    ballots: List<VoteBallot>,
    currentUserId: String? = null,
): VoteResult {
  val ballotCounts = ballots.groupingBy { it.optionId }.eachCount()
  val counts = options.associate { it.uid to (ballotCounts[it.uid] ?: 0) }
  val highest = counts.values.maxOrNull() ?: 0
  val winners = if (highest == 0) emptySet() else counts.filterValues { it == highest }.keys
  val choices = ballots.associate { it.userId to it.optionId }
  return VoteResult(
      counts,
      winners,
      ballots.firstOrNull { it.userId == currentUserId }?.optionId,
      choices.takeIf {
        counts.values.sum() == ballots.size &&
            it.size == ballots.size &&
            it.keys.none(String::isBlank)
      },
  )
}

/** Derives a final result only while the ballot snapshot is server-confirmed. */
internal fun BallotSnapshot.confirmedResult(
    options: List<VoteOption>,
    userId: String,
): VoteResult? =
    if (source == VoteSnapshotSource.SERVER_CONFIRMED) calculateVoteResult(options, ballots, userId)
    else null

/** How strongly the group agrees on the winning option. */
enum class VoteSummary {
  UNANIMOUS,
  MAJORITY,
  PLURALITY,
}
