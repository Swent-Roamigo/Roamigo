// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * [TripSyncRepository] for tests: every trip has the state set through [state], and the
 * confirmations emitted through [sent].
 */
class FakeTripSyncRepository(initial: TripSyncState = TripSyncState.Synced) : TripSyncRepository {
  val state = MutableStateFlow(initial)
  val sent = MutableSharedFlow<TripSentWork>(extraBufferCapacity = 1)

  override fun observe(tripId: String): Flow<TripSyncState> = state

  override fun confirmations(
      tripId: String,
      states: Flow<TripSyncState>,
  ): Flow<TripSentWork> = sent
}
