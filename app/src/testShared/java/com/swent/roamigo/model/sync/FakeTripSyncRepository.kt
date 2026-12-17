// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import com.swent.roamigo.model.trip.activity.ActivityOperationId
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
  val acknowledged = mutableListOf<Pair<String, TripSentWork>>()

  override fun observe(tripId: String): Flow<TripSyncState> = state

  override fun confirmations(
      tripId: String,
      states: Flow<TripSyncState>,
  ): Flow<TripSentWork> = sent

  override suspend fun acknowledgeConfirmation(tripId: String, shown: TripSentWork) {
    acknowledged += tripId to shown
  }
}

fun sentEdits(
    vararg operationIds: String,
    userId: String = "owner",
    tripId: String = "trip",
    photos: Int = 0,
): TripSentWork =
    TripSentWork(
        photos = photos,
        activityConfirmation =
            TripActivityConfirmation(
                userId,
                tripId,
                operationIds.mapTo(mutableSetOf()) { ActivityOperationId(it, isCreation = false) },
            ),
    )
