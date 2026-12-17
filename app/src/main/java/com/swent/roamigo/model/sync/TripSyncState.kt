// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import com.swent.roamigo.model.connectivity.ConnectivityRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map

/**
 * How far this device is in sending one trip's offline work, its queued itinerary changes and
 * photos, to the server.
 */
sealed interface TripSyncState {
  /** The device is offline. [waitingCount] changes and photos wait to be sent; it may be zero. */
  data class Offline(val waitingCount: Int) : TripSyncState

  /** The device is online and the trip's waiting work is being sent or about to be. */
  data object Syncing : TripSyncState

  /**
   * The device is online but the background jobs gave up on [waitingCount] changes and photos of
   * the trip, for example a photo whose upload kept failing. They stay on the device and are tried
   * again by the next sync.
   */
  data class NotSent(val waitingCount: Int) : TripSyncState

  /** The device is online and nothing of the trip waits to be sent. */
  data object Synced : TripSyncState
}

/** Tells the UI how far the offline work of a trip has reached the server. */
fun interface TripSyncRepository {
  /** Emits the sync state of [tripId] for the signed-in user, then again on every change. */
  fun observe(tripId: String): Flow<TripSyncState>

  /**
   * Emits what a sync sent of [tripId] each time the trip becomes [TripSyncState.Synced] after
   * being [TripSyncState.Offline] while collected, when the server confirmed some of its work. Each
   * confirmation is emitted once, to one collector, and never when nothing was sent.
   *
   * @param states the states from [observe] for the same trip, passed in so that a caller that also
   *   shows them observes the trip only once.
   */
  fun confirmations(tripId: String, states: Flow<TripSyncState>): Flow<TripSentWork> = emptyFlow()

  /** Acknowledges the activity operations in a completed confirmation for this trip. */
  suspend fun acknowledgeConfirmation(tripId: String, shown: TripSentWork) = Unit
}

/**
 * [TripSyncRepository] that only knows whether the device is online, for callers without the
 * offline queues, such as tests that are not about them. It never reports waiting work.
 */
class ConnectivityTripSyncRepository(private val connectivity: ConnectivityRepository) :
    TripSyncRepository {
  override fun observe(tripId: String): Flow<TripSyncState> =
      connectivity.isOnline.map { online ->
        tripSyncState(online, waitingCount = 0, hasFailedUpload = false, workActive = false)
      }
}

/**
 * Online, the trip is [TripSyncState.Synced] only once nothing waits, so the header never says
 * synced while work is still on the device. Waiting work is [TripSyncState.Syncing] while a job
 * that sends it is scheduled or running, and also in the moment between saving a change and
 * scheduling its job. It is [TripSyncState.NotSent] only when no such job is left and an upload has
 * failed, so the header does not say syncing forever.
 *
 * @param workActive whether a job that sends this trip's waiting work is scheduled or running; a
 *   job busy with another trip's work does not count.
 */
internal fun tripSyncState(
    online: Boolean,
    waitingCount: Int,
    hasFailedUpload: Boolean,
    workActive: Boolean,
): TripSyncState =
    when {
      !online -> TripSyncState.Offline(waitingCount)
      waitingCount == 0 -> TripSyncState.Synced
      workActive || !hasFailedUpload -> TripSyncState.Syncing
      else -> TripSyncState.NotSent(waitingCount)
    }
