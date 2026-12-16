// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/** What the background syncs sent of one trip since it was last confirmed to the user. */
data class TripSentWork(val activityChanges: Int = 0, val photos: Int = 0) {
  /** Both counts added, for a confirmation that arrives before the previous one was shown. */
  operator fun plus(other: TripSentWork) =
      TripSentWork(activityChanges + other.activityChanges, photos + other.photos)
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
  fun recordActivityChange(userId: String, tripId: String, operationId: String) =
      record(userId, tripId) { it.copy(activityChanges = it.activityChanges + operationId) }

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
          ?.let { TripSentWork(it.activityChanges.size, it.photos.size) }

  private fun record(userId: String, tripId: String, add: (SentIds) -> SentIds) {
    sent.update { it + ((userId to tripId) to add(it[userId to tripId] ?: SentIds())) }
  }

  private data class SentIds(
      val activityChanges: Set<String> = emptySet(),
      val photos: Set<String> = emptySet(),
  )
}
