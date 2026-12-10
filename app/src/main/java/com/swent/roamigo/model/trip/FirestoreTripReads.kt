// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip

import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.SnapshotMetadata
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

/** The Firestore document of the trip [tripId]; the ID is validated first. */
internal fun FirebaseFirestore.tripDocument(tripId: String): DocumentReference =
    collection("trips").document(validDocumentId(tripId))

/**
 * Reads the document from [source], or returns `null` when Firestore cannot reach the server and
 * has nothing cached.
 */
internal suspend fun DocumentReference.getOrUnavailable(
    source: Source = Source.DEFAULT
): DocumentSnapshot? =
    try {
      get(source).await()
    } catch (error: FirebaseFirestoreException) {
      // Firestore's document get reports an unavailable server and cache as UNAVAILABLE.
      if (error.code != FirebaseFirestoreException.Code.UNAVAILABLE) throw error
      null
    }

internal suspend fun <T> QuerySnapshot.toTripReadResult(
    db: FirebaseFirestore,
    userId: String,
    query: TripReadQuery,
    cache: TripQueryCache?,
    isCurrentAccount: () -> Boolean,
    recordConfirmation: Boolean = true,
    decode: suspend QuerySnapshot.() -> T,
): TripReadResult<T> {
  val tripId = query.tripId
  if (metadata.isFromCache && tripId != null) {
    // Cached subcollections can be served locally without reevaluating the server's rules.
    val trip = db.tripDocument(tripId).getOrUnavailable(Source.CACHE)
    if (trip == null || !trip.exists()) return TripReadResult.UnavailableOffline
    val memberIds = trip.get("memberIds") as? List<*>
    if (memberIds?.contains(userId) != true) return TripReadResult.PermissionDenied
  }
  if (metadata.isFromCache || metadata.hasPendingWrites()) {
    // Local writes can change what is visible, but cannot establish that an empty list is known.
    if (isEmpty && cache?.wasConfirmedEmpty(userId, query) != true) {
      return TripReadResult.UnavailableOffline
    }
    return TripReadResult.Cached(decode())
  }
  val value = decode()
  if (recordConfirmation) {
    cache?.recordServerResult(userId, query, empty = isEmpty, isCurrentAccount = isCurrentAccount)
  }
  return TripReadResult.ServerConfirmed(value)
}

internal fun <T> SnapshotMetadata.withValue(value: T): TripReadResult<T> =
    if (isFromCache || hasPendingWrites()) TripReadResult.Cached(value)
    else TripReadResult.ServerConfirmed(value)
