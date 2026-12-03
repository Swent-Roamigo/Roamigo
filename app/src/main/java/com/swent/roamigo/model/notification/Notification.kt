// AI assistance was used for implementation support.
package com.swent.roamigo.model.notification

import java.time.Instant

data class Notification(
    val uid: String,
    val recipientUserId: String,
    val event: NotificationEvent,
    val createdAt: Instant,
    val isRead: Boolean,
)

sealed interface NotificationEvent {
  /** [tripName] and [inviterName] are captured at send time and may be null. */
  data class TripInvitationReceived(
      val invitationId: String,
      val requestId: String,
      val inviterUserId: String,
      val tripName: String?,
      val inviterName: String?,
  ) : NotificationEvent

  data class TripVoteCreated(
      val tripId: String,
      val voteId: String,
  ) : NotificationEvent
}
