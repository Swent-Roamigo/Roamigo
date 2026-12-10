// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.model.trip.voting

import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.activity.SUGGESTION_VOTE_PREFIX
import com.swent.roamigo.model.trip.activity.suggestionOptions

/**
 * Suggestion membership and valid current rounds derived from one trip's observed collections.
 *
 * Membership includes damaged lineages. It conveys neither validity nor freshness. The original
 * vote collection remains available to callers for exact-ID historical access.
 */
internal class SuggestionVoteLineage(
    val suggestionVoteIds: Set<String>,
    val currentRoundsByActivityId: Map<String, Vote>,
    val votesWithoutLinkedActivity: Set<String>,
    val historicalVoteIds: Set<String>,
)

/**
 * Resolves structural linkage only. The caller supplies activity and vote snapshots and decides
 * whether their provenance is sufficient for the intended use. Closed results require independent
 * ballot evidence. Converted activities may retain a valid historical lineage.
 */
internal fun resolveSuggestionVoteLineages(
    tripId: String,
    activities: List<Activity>,
    votes: List<Vote>,
): SuggestionVoteLineage {
  val byId = votes.groupBy { it.uid }
  val children = votes.groupBy { it.parentVoteId }
  val predecessors = votes.groupBy { it.nextRoundVoteId }
  val rootsByActivity = votes.groupBy { it.suggestionId }
  val activitiesById = activities.groupBy { it.uid }
  val activitiesByRoot = activities.groupBy { it.linkedVoteId }

  val currentRounds = buildMap {
    for (activity in activities) {
      val rootId = activity.linkedVoteId ?: continue
      val root = byId[rootId]?.singleOrNull() ?: continue
      if (
          activity.tripId != tripId ||
              activitiesById[activity.uid]?.size != 1 ||
              activitiesByRoot[rootId]?.size != 1 ||
              rootsByActivity[activity.uid].orEmpty().size > 1 ||
              root.uid != SUGGESTION_VOTE_PREFIX + activity.uid ||
              root.suggestionId != activity.uid ||
              root.createdByUserId != activity.createdByUserId ||
              root.parentVoteId != null ||
              root.round != 1
      )
          continue
      val current = currentRound(root, tripId, byId, children, predecessors, activitiesByRoot)
      if (current != null) put(activity.uid, current)
    }
  }
  val activityRoots = activities.mapNotNull { it.linkedVoteId }
  val claimedRoots =
      votes
          .filter {
            it.suggestionId != null ||
                it.uid.startsWith(SUGGESTION_VOTE_PREFIX) ||
                it.parentVoteId?.startsWith(SUGGESTION_VOTE_PREFIX) == true
          }
          .map { it.uid }
  val classified = reachableVoteIds(activityRoots + claimedRoots, byId, children)
  return SuggestionVoteLineage(
      classified,
      currentRounds,
      classified - reachableVoteIds(activityRoots, byId, children),
      currentRounds.values
          .flatMap { current ->
            generateSequence(current.parentVoteId) { id -> byId[id]?.singleOrNull()?.parentVoteId }
                .toList()
          }
          .toSet(),
  )
}

private fun reachableVoteIds(
    roots: List<String>,
    byId: Map<String, List<Vote>>,
    children: Map<String?, List<Vote>>,
): Set<String> {
  val pending = ArrayDeque(roots)
  val classified = mutableSetOf<String>()
  while (pending.isNotEmpty()) {
    val id = pending.removeFirst()
    if (!classified.add(id)) continue
    byId[id].orEmpty().mapNotNullTo(pending) { it.nextRoundVoteId }
    children[id].orEmpty().mapTo(pending) { it.uid }
  }
  return classified.intersect(byId.keys)
}

private fun currentRound(
    root: Vote,
    tripId: String,
    byId: Map<String, List<Vote>>,
    children: Map<String?, List<Vote>>,
    predecessors: Map<String?, List<Vote>>,
    activitiesByRoot: Map<String?, List<Activity>>,
): Vote? {
  var round = root
  var previous: Vote? = null
  while (true) {
    if (
        round.tripId != tripId ||
            round.options != suggestionOptions ||
            predecessors[round.uid].orEmpty() != listOfNotNull(previous) ||
            !round.hasValidOwnerResolution()
    )
        return null

    val nextId = round.nextRoundVoteId
    val claimants = children[round.uid].orEmpty()
    if (nextId == null) return round.takeIf { claimants.isEmpty() }

    val next = byId[nextId]?.singleOrNull() ?: return null
    // A trusted revote replaces a closed tie with an undecided successor. Consecutive round
    // numbers also rule out cycles. Compare as Long so malformed Int values cannot wrap.
    if (
        round.status != VoteStatus.CLOSED ||
            round.resolvedOptionId != null ||
            claimants.singleOrNull() != next ||
            next.round.toLong() != round.round.toLong() + 1 ||
            next.question != round.question ||
            next.suggestionId != null ||
            next.uid.startsWith(SUGGESTION_VOTE_PREFIX) ||
            activitiesByRoot[next.uid].orEmpty().isNotEmpty()
    )
        return null
    previous = round
    round = next
  }
}

private fun Vote.hasValidOwnerResolution(): Boolean {
  val choice = resolvedOptionId ?: return resolvedByUserId == null
  return status == VoteStatus.CLOSED &&
      !resolvedByUserId.isNullOrBlank() &&
      options.any { it.uid == choice }
}
