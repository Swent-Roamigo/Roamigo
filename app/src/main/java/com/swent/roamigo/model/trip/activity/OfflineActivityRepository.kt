// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.validDocumentId
import java.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform

internal class OfflineActivityRepository(
    private val remote: ActivityRepository,
    private val trips: TripRepository,
    private val queue: ActivityCreationQueue,
    private val connectivity: ConnectivityRepository,
    private val currentUserId: () -> String?,
    private val scheduleSync: suspend (String) -> Unit,
    private val clock: Clock = Clock.systemUTC(),
) : ActivityRepository by remote {

  override suspend fun createActivity(
      tripId: String,
      activityId: String,
      draft: ActivityDraft,
  ): Activity {
    val userId = currentUserId() ?: throw ActivityCreationException.NotAuthenticated()
    val key = QueuedActivityKey(userId, validDocumentId(tripId), validDocumentId(activityId))
    val existing = queue.observe(userId).first().find { it.key == key }
    if (existing == null && connectivity.isOnline.first()) {
      requireOwner(userId)
      try {
        val created = remote.createActivity(tripId, activityId, draft)
        requireOwner(userId)
        return created
      } catch (_: ActivityCreationException.Network) {
        // The server may have committed just before losing the response. Replay keeps the same ID.
      }
    }
    val trip =
        when (val result = trips.readTrip(tripId)) {
          is TripReadResult.Cached -> result.value
          is TripReadResult.ServerConfirmed -> result.value
          TripReadResult.UnavailableOffline -> throw ActivityCreationException.Network()
          TripReadResult.PermissionDenied -> throw ActivityCreationException.PermissionDenied()
          TripReadResult.SignedOut -> throw ActivityCreationException.NotAuthenticated()
        }
    requireOwner(userId)
    if (trip == null || userId !in trip.memberIds)
        throw ActivityCreationException.PermissionDenied()

    val saved =
        existing
            ?: run {
              val errors = draft.validate(startRequired = true)
              if (errors.isNotEmpty()) throw ActivityCreationException.Validation(errors)
              queue.enqueue(QueuedActivityCreation(key, draft, clock.instant()))
            }
    requireOwner(userId)
    when (saved.status) {
      ActivityCreationStatus.Waiting -> scheduleSync(userId)
      ActivityCreationStatus.Confirmed -> Unit
      ActivityCreationStatus.AccessRejected -> throw ActivityCreationException.PermissionDenied()
      ActivityCreationStatus.DraftRejected -> throw ActivityCreationException.Unknown(null)
      ActivityCreationStatus.Conflict -> throw ActivityCreationException.Unknown(null)
    }
    return saved.toActivity()
  }

  /** Used by the itinerary and map while the server acknowledgement is pending. */
  override fun observeActivities(tripId: String): Flow<List<Activity>> =
      observeActivityReads(tripId).transform { result ->
        when (result) {
          is TripReadResult.ServerConfirmed -> emit(result.value)
          is TripReadResult.Cached -> emit(result.value)
          TripReadResult.UnavailableOffline -> Unit
          TripReadResult.PermissionDenied -> throw ActivityCreationException.PermissionDenied()
          TripReadResult.SignedOut -> throw ActivityCreationException.NotAuthenticated()
        }
      }

  override fun observeActivityReads(tripId: String): Flow<TripReadResult<List<Activity>>> =
      observeActivitySnapshots(tripId).map { result ->
        when (result) {
          is TripReadResult.ServerConfirmed ->
              TripReadResult.ServerConfirmed(result.value.activities)
          is TripReadResult.Cached -> TripReadResult.Cached(result.value.activities)
          TripReadResult.UnavailableOffline -> TripReadResult.UnavailableOffline
          TripReadResult.PermissionDenied -> TripReadResult.PermissionDenied
          TripReadResult.SignedOut -> TripReadResult.SignedOut
        }
      }

  override fun observeActivitySnapshots(tripId: String): Flow<TripReadResult<ActivitySnapshot>> =
      flow {
        val userId = currentUserId()
        if (userId == null) {
          emit(TripReadResult.SignedOut)
          return@flow
        }
        emitAll(
            remote.observeActivitySnapshots(tripId).combine(queue.observe(userId)) { read, creations
              ->
              if (currentUserId() != userId) {
                TripReadResult.SignedOut
              } else {
                val waiting =
                    creations
                        .filter {
                          it.key.tripId == tripId && it.status == ActivityCreationStatus.Waiting
                        }
                        .map { it.toActivity() }
                when (read) {
                  is TripReadResult.ServerConfirmed -> read.withWaiting(read.value, waiting)
                  is TripReadResult.Cached -> read.withWaiting(read.value, waiting)
                  TripReadResult.UnavailableOffline ->
                      read.withWaiting(
                          ActivitySnapshot(emptyList(), ActivitySnapshotSource.CACHED),
                          waiting,
                      )
                  TripReadResult.PermissionDenied,
                  TripReadResult.SignedOut -> read
                }
              }
            }
        )
      }

  private fun TripReadResult<ActivitySnapshot>.withWaiting(
      snapshot: ActivitySnapshot,
      waiting: List<Activity>,
  ): TripReadResult<ActivitySnapshot> {
    val storedIds = snapshot.activities.mapTo(mutableSetOf()) { it.uid }
    val additions = waiting.filter { it.uid !in storedIds }
    return if (additions.isEmpty()) this
    else
        TripReadResult.Cached(
            ActivitySnapshot(snapshot.activities + additions, ActivitySnapshotSource.PENDING_WRITES)
        )
  }

  private fun requireOwner(userId: String) {
    if (currentUserId() != userId) throw ActivityCreationException.NotAuthenticated()
  }
}
