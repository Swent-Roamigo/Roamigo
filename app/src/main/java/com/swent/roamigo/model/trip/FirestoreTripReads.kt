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

internal fun FirebaseFirestore.tripDocument(tripId: String): DocumentReference =
    collection("trips").document(validDocumentId(tripId))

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
    recordConfirmation: Boolean = true,
    decode: (DocumentSnapshot) -> T,
): TripReadResult<List<T>> {
  val tripId = query.tripId
  if (metadata.isFromCache && tripId != null) {
    // Cached subcollections can be served locally without reevaluating the server's rules.
    val trip = db.tripDocument(tripId).getOrUnavailable(Source.CACHE)
    if (trip == null || !trip.exists()) return TripReadResult.UnavailableOffline
    val memberIds = trip.get("memberIds") as? List<*>
    if (memberIds?.contains(userId) != true) return TripReadResult.PermissionDenied
  }
  if (metadata.hasPendingWrites()) return TripReadResult.Cached(documents.map(decode))
  if (metadata.isFromCache) {
    if (isEmpty && cache?.wasConfirmedEmpty(userId, query) != true) {
      return TripReadResult.UnavailableOffline
    }
    return TripReadResult.Cached(documents.map(decode))
  }
  if (recordConfirmation) cache?.recordServerResult(userId, query, empty = isEmpty)
  return TripReadResult.ServerConfirmed(documents.map(decode))
}

internal fun <T> SnapshotMetadata.withValue(value: T): TripReadResult<T> =
    if (isFromCache || hasPendingWrites()) TripReadResult.Cached(value)
    else TripReadResult.ServerConfirmed(value)
