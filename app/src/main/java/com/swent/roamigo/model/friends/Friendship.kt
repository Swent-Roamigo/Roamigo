// AI assistance was used for implementation support.
package com.swent.roamigo.model.friends

import java.time.Instant

/**
 * A mutual friendship established by accepting a request.
 *
 * [uid] is the accepted request's identifier, preserved for the lifetime of this friendship.
 * Neither participant has a privileged role; their ordering has no meaning. A new friendship after
 * removal must use a new identifier.
 */
data class Friendship(
    val uid: String,
    val firstUserId: String,
    val secondUserId: String,
    val acceptedAt: Instant,
) {
  init {
    requireFriendIdentifier(uid)
    requireFriendIdentifier(firstUserId)
    requireFriendIdentifier(secondUserId)
    require(firstUserId != secondUserId) { "A friendship requires two distinct users" }
  }
}

/** Returns the other participant, or null if the user is not part of this friendship. */
fun Friendship.otherUserId(userId: String): String? =
    when (userId) {
      firstUserId -> secondUserId
      secondUserId -> firstUserId
      else -> null
    }
