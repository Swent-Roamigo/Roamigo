// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import com.swent.roamigo.model.connectivity.ConnectivityRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * How far this device is in sending one trip's offline work, its queued itinerary changes and
 * photos, to the server.
 */
sealed interface TripSyncState {
  /** Whether a queued itinerary change or photo of the trip ended in a failure. */
  val hasFailure: Boolean

  /** The device is offline. [waitingCount] changes and photos wait to be sent; it may be zero. */
  data class Offline(val waitingCount: Int, override val hasFailure: Boolean = false) :
      TripSyncState

  /** The device is online and the trip's waiting work is being sent or about to be retried. */
  data class Syncing(override val hasFailure: Boolean = false) : TripSyncState

  /** The device is online and nothing of the trip is being sent anymore. */
  data class Synced(override val hasFailure: Boolean = false) : TripSyncState
}

/** Tells the UI how far the offline work of a trip has reached the server. */
fun interface TripSyncRepository {
  /** Emits the sync state of [tripId] for the signed-in user, then again on every change. */
  fun observe(tripId: String): Flow<TripSyncState>
}

/**
 * [TripSyncRepository] that only knows whether the device is online, for callers without the
 * offline queues, such as tests that are not about them. It never reports waiting work.
 */
class ConnectivityTripSyncRepository(private val connectivity: ConnectivityRepository) :
    TripSyncRepository {
  override fun observe(tripId: String): Flow<TripSyncState> =
      connectivity.isOnline.map { online ->
        tripSyncState(online, waitingCount = 0, hasFailure = false, workActive = false)
      }
}

/**
 * Online, the trip is [TripSyncState.Syncing] only while it has waiting work **and** a background
 * job is scheduled or running. Once the jobs have given up, for example on photos that keep
 * failing, it is [TripSyncState.Synced] with [TripSyncState.hasFailure], instead of syncing
 * forever.
 */
internal fun tripSyncState(
    online: Boolean,
    waitingCount: Int,
    hasFailure: Boolean,
    workActive: Boolean,
): TripSyncState =
    when {
      !online -> TripSyncState.Offline(waitingCount, hasFailure)
      waitingCount > 0 && workActive -> TripSyncState.Syncing(hasFailure)
      else -> TripSyncState.Synced(hasFailure)
    }
