// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.voting

/**
 * Derived from complete ballot snapshots; never persisted alongside the vote. [currentUserOptionId]
 * is the requested member's persisted ballot choice, when available.
 *
 * @property optionByVoter Choices keyed by voter ID, or null when the ballots cannot be verified.
 *   Only [calculateVoteResult] can supply these identities.
 * @property hasInvalidBallots Whether the snapshot contains an unknown option, blank voter ID, or
 *   repeated voter, or only aggregate counts are available. Suggestion approval requires valid
 *   ballots. This flag leaves the ordinary counts and winners intact.
 */
@ConsistentCopyVisibility
data class VoteResult
private constructor(
    val counts: Map<String, Int>,
    val winningOptionIds: Set<String>,
    val currentUserOptionId: String? = null,
    val optionByVoter: Map<String, String>?,
) {
  /**
   * Aggregate-only results for previews and tests cannot establish ballot validity or voter
   * attribution. Production derives both from actual ballots via [calculateVoteResult].
   */
  internal constructor(
      counts: Map<String, Int>,
      winningOptionIds: Set<String>,
      currentUserOptionId: String? = null,
  ) : this(counts, winningOptionIds, currentUserOptionId, null)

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

  internal companion object {
    /** Derives attribution and the ordinary tally together so they cannot be copied separately. */
    fun fromBallots(
        options: List<VoteOption>,
        ballots: List<VoteBallot>,
        currentUserId: String?,
    ): VoteResult {
      val ballotCounts = ballots.groupingBy { it.optionId }.eachCount()
      val counts = buildMap {
        for (option in options) put(option.uid, ballotCounts[option.uid] ?: 0)
      }
      val highest = counts.values.maxOrNull() ?: 0
      val winners = if (highest == 0) emptySet() else counts.filterValues { it == highest }.keys
      val choices = buildMap { for (ballot in ballots) put(ballot.userId, ballot.optionId) }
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
  }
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
): VoteResult = VoteResult.fromBallots(options, ballots, currentUserId)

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
