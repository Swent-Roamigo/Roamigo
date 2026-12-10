// Initial model and data backend structure designed with assistance from ChatGPT.
package com.swent.roamigo.model.trip

import com.google.firebase.Timestamp

// Each member is a separate Firestore document in a subcollection:
// trips/{tripId}
// trips/{tripId}/members/{userId}
/** A person taking part in a trip and when they joined. */
data class TripMember(
    val userId: String,
    val role: TripMemberRole,
    val joinTime: Timestamp,
)

/** What a member may do in a trip. The trip's `ownerId` is authoritative over the OWNER tag. */
enum class TripMemberRole {
  OWNER, // Trip ownerId is authoritative over this tag
  EDITOR,
  VIEWER,
}
