// AI assistance was used for implementation support.
package com.swent.roamigo

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.swent.roamigo.model.friends.FriendRequest
import com.swent.roamigo.model.friends.FriendRequestStatus
import com.swent.roamigo.model.friends.friendRequestFromFirestore
import kotlinx.coroutines.tasks.await

/**
 * Returns the pending requests [userId] received, read from the server. The repository's observed
 * lists can come from the local cache, which would let an emptiness check pass without the server.
 */
suspend fun FirebaseFirestore.serverIncomingRequests(userId: String): List<FriendRequest> =
    serverPendingRequests(userId, direction = "recipientUserId")

/**
 * Returns the pending requests [userId] sent, read from the server; see [serverIncomingRequests].
 */
suspend fun FirebaseFirestore.serverOutgoingRequests(userId: String): List<FriendRequest> =
    serverPendingRequests(userId, direction = "senderUserId")

private suspend fun FirebaseFirestore.serverPendingRequests(
    userId: String,
    direction: String,
): List<FriendRequest> =
    collection("friendships")
        .whereArrayContains("participantIds", userId)
        .whereEqualTo("status", FriendRequestStatus.PENDING.name)
        .whereEqualTo(direction, userId)
        .get(Source.SERVER)
        .await()
        .documents
        .map { friendRequestFromFirestore(it.id, it.data) }
