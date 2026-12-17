// AI assistance was used for implementation support.
package com.swent.roamigo

import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

/** How long a test waits for the emulator to confirm a vote list before failing. */
private const val SERVER_CONFIRMATION_TIMEOUT_MS = 10_000L

/**
 * Returns the trip's votes as the server holds them. The first observed list can come from the
 * local cache, which would let an emptiness check pass before the server has answered. Fails with a
 * timeout instead of hanging when the server never confirms.
 */
suspend fun VoteRepository.serverVotes(tripId: String): List<Vote> =
    withTimeout(SERVER_CONFIRMATION_TIMEOUT_MS) {
      observeVoteSnapshots(tripId).first { it.source == VoteSnapshotSource.SERVER_CONFIRMED }.votes
    }
