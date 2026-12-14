// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.photo.PhotoQueue
import com.swent.roamigo.model.photo.PhotoUploadStatus
import com.swent.roamigo.model.trip.activity.ActivityCreationQueue
import com.swent.roamigo.model.trip.activity.ActivityCreationStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * Combines the trip's queued activity creations and changes, its photos not uploaded yet, the
 * connectivity and the background sync jobs into one [TripSyncState].
 *
 * Only the work of the signed-in user counts: the queues keep another account's work until it signs
 * in again, and the sync jobs do not send it meanwhile.
 *
 * @param currentUserId the signed-in user, read when [observe] is called.
 * @param dispatcher decodes the queues off the main thread, since the header collects on it.
 */
internal class DefaultTripSyncRepository(
    private val activities: ActivityCreationQueue,
    private val photos: PhotoQueue,
    private val connectivity: ConnectivityRepository,
    private val work: SyncWorkMonitor,
    private val currentUserId: () -> String?,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : TripSyncRepository {

  override fun observe(tripId: String): Flow<TripSyncState> {
    val userId =
        currentUserId() ?: return ConnectivityTripSyncRepository(connectivity).observe(tripId)
    val activityStatuses =
        combine(activities.observe(userId), activities.observeChanges(userId)) { creations, changes
          ->
          creations.filter { it.key.tripId == tripId }.map { it.status } +
              changes.filter { it.key.tripId == tripId }.map { it.status }
        }
    val tripPhotos = photos.observe(tripId).map { list -> list.filter { it.userId == userId } }
    return combine(connectivity.isOnline, activityStatuses, tripPhotos, work.isActive(userId)) {
            online,
            statuses,
            waitingPhotos,
            workActive ->
          // A failed photo stays on the device and is tried again, so it still counts as waiting.
          val waiting = statuses.count { it == ActivityCreationStatus.Waiting } + waitingPhotos.size
          val failedUpload = waitingPhotos.any { it.status == PhotoUploadStatus.FAILED }
          tripSyncState(online, waiting, failedUpload, workActive)
        }
        .distinctUntilChanged()
        .flowOn(dispatcher)
  }
}
