// AI assistance was used for implementation support.
package com.swent.roamigo.model.notification

import java.time.Instant

/**
 * An entry of a user's notification inbox: [event] happened and [recipientUserId] is told about it.
 */
data class Notification(
    val uid: String,
    val recipientUserId: String,
    val event: NotificationEvent,
    val createdAt: Instant,
    val isRead: Boolean,
)

/**
 * What a [Notification] tells about. Each event keeps the names it was sent with, since the trip or
 * the person may change later.
 */
sealed interface NotificationEvent {
  /** [tripName] and [inviterName] are captured at send time and may be null. */
  data class TripInvitationReceived(
      val invitationId: String,
      val requestId: String,
      val inviterUserId: String,
      val tripName: String?,
      val inviterName: String?,
  ) : NotificationEvent

  /** A vote was created in the trip [tripId]. */
  data class TripVoteCreated(
      val tripId: String,
      val voteId: String,
  ) : NotificationEvent
}
