// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** [TripSyncRepository] for tests: every trip has the state set through [state]. */
class FakeTripSyncRepository(initial: TripSyncState = TripSyncState.Synced()) : TripSyncRepository {
  val state = MutableStateFlow(initial)

  override fun observe(tripId: String): Flow<TripSyncState> = state
}
