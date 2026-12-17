// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.photo.PhotoQueue
import com.swent.roamigo.model.photo.PhotoUploadStatus
import com.swent.roamigo.model.trip.activity.ActivityCreationQueue
import com.swent.roamigo.model.trip.activity.ActivityCreationStatus
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext

/**
 * Combines the trip's queued activity creations and changes, its photos not uploaded yet, the
 * connectivity and the background sync jobs into one [TripSyncState].
 *
 * Only the work of the signed-in user counts: the queues keep another account's work until it signs
 * in again, and the sync jobs do not send it meanwhile.
 *
 * A sync job only counts as working for the trip when it sends what the trip is waiting for: the
 * activity job when an itinerary change of the trip waits, the photo job when a photo of the trip
 * waits. An activity job busy with another trip's change does not send this trip's failed photo. A
 * photo job does, whichever photo it was scheduled for, since each round tries every photo of the
 * user.
 *
 * @param currentUserId the signed-in user, read when [observe] is called.
 * @param sent what the syncs sent, which [confirmations] takes once the trip is synced.
 * @param dispatcher decodes the queues off the main thread, since the header collects on it.
 */
internal class DefaultTripSyncRepository(
    private val activities: ActivityCreationQueue,
    private val photos: PhotoQueue,
    private val connectivity: ConnectivityRepository,
    private val work: SyncWorkMonitor,
    private val currentUserId: () -> String?,
    private val sent: SentWorkLog,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : TripSyncRepository {

  override fun observe(tripId: String): Flow<TripSyncState> {
    val userId =
        currentUserId() ?: return ConnectivityTripSyncRepository(connectivity).observe(tripId)
    val waitingActivities =
        activities.observeEntries(userId).map { (creations, changes) ->
          creations.count {
            it.key.tripId == tripId && it.status == ActivityCreationStatus.Waiting
          } +
              changes.count {
                it.key.tripId == tripId && it.status == ActivityCreationStatus.Waiting
              }
        }
    val tripPhotos = photos.observe(tripId).map { list -> list.filter { it.userId == userId } }
    return combine(connectivity.isOnline, waitingActivities, tripPhotos, work.state(userId)) {
            online,
            waitingActivityCount,
            waitingPhotos,
            jobs ->
          // A failed photo stays on the device and is tried again, so it still counts as waiting.
          val waiting = waitingActivityCount + waitingPhotos.size
          val failedUpload = waitingPhotos.any { it.status == PhotoUploadStatus.FAILED }
          val relevantWorkActive =
              (waitingActivityCount > 0 && jobs.activityActive) ||
                  (waitingPhotos.isNotEmpty() && jobs.photoActive)
          tripSyncState(online, waiting, failedUpload, relevantWorkActive)
        }
        .distinctUntilChanged()
        .onStart {
          try {
            activities.pruneExpired(userId, tripId) { currentUserId() == userId }
          } catch (_: IOException) {
            // Retention can run again on the next trip observation.
          }
        }
        .flowOn(dispatcher)
  }

  override suspend fun acknowledgeConfirmation(tripId: String, shown: TripSentWork) {
    val confirmation = shown.activityConfirmation ?: return
    if (confirmation.tripId != tripId || currentUserId() != confirmation.userId) return
    withContext(dispatcher) {
      activities.acknowledgeConfirmed(confirmation.userId, tripId, confirmation.operations) {
        currentUserId() == confirmation.userId
      }
    }
  }

  // The syncs record an item before they mark it sent, so its count exists once the trip is synced.
  // Every Synced takes the counts, but only a pass that followed Offline is told: a photo uploaded
  // while online also goes through the queue, and "Back online" would be wrong for it.
  override fun confirmations(
      tripId: String,
      states: Flow<TripSyncState>,
  ): Flow<TripSentWork> {
    val userId = currentUserId() ?: return emptyFlow()
    return flow {
      var wasOffline = false
      states.collect { state ->
        if (state is TripSyncState.Offline) wasOffline = true
        if (state == TripSyncState.Synced) {
          val work = sent.take(userId, tripId)
          if (wasOffline && work != null) emit(work)
          wasOffline = false
        }
      }
    }
  }
}
