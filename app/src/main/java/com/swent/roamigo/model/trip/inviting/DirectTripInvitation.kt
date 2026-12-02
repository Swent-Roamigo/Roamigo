// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip.inviting

import java.time.Instant

/** Identifies a specific generation of a direct invitation. */
data class DirectInvitationKey(
    val invitationId: String,
    val requestId: String,
)

/** A pending invitation addressed to the authenticated user. */
data class IncomingTripInvitation(
    val key: DirectInvitationKey,
    val tripId: String,
    val tripName: String,
    val inviterUserId: String,
    val inviterName: String?,
    val expiresAt: Instant,
)

/** A pending invitation sent by the trip organizer. */
data class OutgoingTripInvitation(
    val key: DirectInvitationKey,
    val tripId: String,
    val inviteeUserId: String,
    val expiresAt: Instant,
)
