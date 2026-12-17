// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import com.swent.roamigo.model.trip.activity.ActivityOperationId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * The activity operations counted by a confirmation, scoped to the account and trip that sent them.
 */
data class TripActivityConfirmation(
    val userId: String,
    val tripId: String,
    val operations: Set<ActivityOperationId>,
)

/** What the background syncs sent of one trip since it was last confirmed to the user. */
data class TripSentWork(
    val photos: Int = 0,
    internal val activityConfirmation: TripActivityConfirmation? = null,
) {
  val activityChanges: Int
    get() = activityConfirmation?.operations?.size ?: 0

  /** Combines a new confirmation with one that has yet to finish showing. */
  operator fun plus(other: TripSentWork): TripSentWork {
    val previous = activityConfirmation
    val next = other.activityConfirmation
    if (previous != null && next != null) {
      if (previous.userId != next.userId || previous.tripId != next.tripId) return other
      val merged = previous.copy(operations = previous.operations + next.operations)
      return TripSentWork(photos + other.photos, merged)
    }
    return TripSentWork(photos + other.photos, previous ?: next)
  }
}

/**
 * Keeps, per account and trip, the queued activity changes and photos the server confirmed, until
 * the trip screen [take]s them to tell the user.
 *
 * It lives in memory: the syncs run in the app's process, and a confirmation lost with the process
 * only hides a message, never work. Only confirmed items are recorded, never refused or failed
 * ones. Items are kept by ID, so one sent again after an interrupted pass is counted once.
 */
class SentWorkLog {
  private val sent = MutableStateFlow<Map<Pair<String, String>, SentIds>>(emptyMap())

  /**
   * Records that the server confirmed the activity creation, edit or removal [operationId] of
   * [tripId].
   */
  fun recordActivityChange(
      userId: String,
      tripId: String,
      operationId: String,
      isCreation: Boolean = false,
  ) =
      record(userId, tripId) {
        it.copy(activityChanges = it.activityChanges + ActivityOperationId(operationId, isCreation))
      }

  /** Records that the server confirmed the photo [photoId] of [tripId]. */
  fun recordPhoto(userId: String, tripId: String, photoId: String) =
      record(userId, tripId) { it.copy(photos = it.photos + photoId) }

  /**
   * Returns what was sent of [tripId] for [userId] and forgets it, so it is confirmed only once, or
   * `null` when nothing was sent.
   */
  fun take(userId: String, tripId: String): TripSentWork? =
      sent
          .getAndUpdate { it - (userId to tripId) }[userId to tripId]
          ?.let {
            val confirmation =
                it.activityChanges
                    .takeIf { ids -> ids.isNotEmpty() }
                    ?.let { ids -> TripActivityConfirmation(userId, tripId, ids) }
            TripSentWork(it.photos.size, confirmation)
          }

  private fun record(userId: String, tripId: String, add: (SentIds) -> SentIds) {
    sent.update { it + ((userId to tripId) to add(it[userId to tripId] ?: SentIds())) }
  }

  private data class SentIds(
      val activityChanges: Set<ActivityOperationId> = emptySet(),
      val photos: Set<String> = emptySet(),
  )
}
