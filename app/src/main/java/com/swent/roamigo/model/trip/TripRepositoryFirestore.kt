// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip

import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.toFirebaseTimestamp
import com.swent.roamigo.model.validCountryCodeOrNull
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

private const val TAG = "TripRepository"

/**
 * Firestore implementation of [TripRepository], following `model/database_structure.txt`.
 *
 * @param db the Firestore instance holding the trips.
 * @param queryCache remembers server-confirmed empty results and the last plan refresh.
 * @param clock reports when the device completes a server-confirmed plan refresh.
 * @param decodingDispatcher keeps snapshot parsing off the UI thread.
 * @param currentUserId returns the ID of the signed-in user, or `null` when signed out.
 */
class TripRepositoryFirestore(
    private val db: FirebaseFirestore,
    private val queryCache: TripQueryCache? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val decodingDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val currentUserId: () -> String?,
) : TripRepository {

  // A signed-out user belongs to no trip.
  override suspend fun getTrip(tripId: String): Trip? = getTrip(tripId, Source.DEFAULT)

  override suspend fun getCurrentTrip(tripId: String): Trip? = getTrip(tripId, Source.SERVER)

  private suspend fun getTrip(tripId: String, source: Source): Trip? {
    val userId = currentUserId() ?: return null
    val snapshot =
        try {
          db.tripDocument(tripId).get(source).await()
        } catch (error: FirebaseFirestoreException) {
          if (
              source == Source.SERVER &&
                  error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
          ) {
            return null
          }
          throw error
        }
    // Even SERVER snapshots may include uncommitted local changes.
    check(source != Source.SERVER || !snapshot.metadata.hasPendingWrites()) {
      "Pending trip changes prevent server verification"
    }
    if (!snapshot.exists()) return null
    return snapshot.toTrip().takeIf { userId in it.memberIds }
  }

  override suspend fun getTrips(): List<Trip> {
    val userId = currentUserId() ?: return emptyList()
    return tripsForMember(userId).get().await().documents.map { it.toTrip() }
  }

  override suspend fun getActivitiesForTrip(tripId: String): List<Activity> =
      activities(tripId).get().await().documents.mapNotNull { it.toActivityOrNull(tripId) }

  override suspend fun getMembersForTrip(tripId: String): List<TripMember> =
      members(tripId).get().await().documents.map { it.toMember() }

  override suspend fun readTrips(): TripReadResult<List<Trip>> = readForCurrentUser { userId ->
    readQuery(tripsForMember(userId), userId, TripReadQuery.Trips) { documents.map { it.toTrip() } }
  }

  override suspend fun readTrip(tripId: String): TripReadResult<Trip?> =
      readTrip(tripId, currentUserId())

  private suspend fun readTrip(tripId: String, userId: String?): TripReadResult<Trip?> =
      readForCurrentUser(userId) { accountId ->
        val snapshot =
            db.tripDocument(tripId).getOrUnavailable()
                ?: return@readForCurrentUser TripReadResult.UnavailableOffline
        if (!snapshot.exists()) {
          return@readForCurrentUser if (snapshot.metadata.isFromCache) {
            TripReadResult.UnavailableOffline
          } else {
            TripReadResult.ServerConfirmed(null)
          }
        }
        val trip = withContext(decodingDispatcher) { snapshot.toTrip() }
        if (accountId in trip.memberIds) {
          snapshot.metadata.withValue(trip)
        } else {
          TripReadResult.PermissionDenied
        }
      }

  override suspend fun readActivitiesForTrip(tripId: String): TripReadResult<List<Activity>> =
      readItinerary(tripId, currentUserId()).map { it.activities }

  private suspend fun readItinerary(
      tripId: String,
      userId: String?,
      recordConfirmation: Boolean = true,
  ): TripReadResult<ItineraryRead> =
      readForCurrentUser(userId) { accountId ->
        readQuery(
            activities(tripId),
            accountId,
            TripReadQuery.Activities(tripId),
            recordConfirmation,
        ) {
          ItineraryRead(documents.mapNotNull { it.toActivityOrNull(tripId) }, queryEmpty = isEmpty)
        }
      }

  override suspend fun readMembersForTrip(tripId: String): TripReadResult<List<TripMember>> =
      readForCurrentUser { userId ->
        readQuery(members(tripId), userId, TripReadQuery.Members(tripId)) {
          documents.map { it.toMember() }
        }
      }

  override suspend fun readTripPlan(tripId: String): TripPlanRead {
    val userId = currentUserId() ?: return TripPlanRead(TripReadResult.SignedOut)
    val details = readTrip(tripId, userId)
    if (!details.hasTrip()) return TripPlanRead(details)

    val detailsConfirmed = details is TripReadResult.ServerConfirmed
    // Defer itinerary metadata so the empty status and refresh time share one DataStore edit.
    val itinerary = readItinerary(tripId, userId, recordConfirmation = !detailsConfirmed)
    if (currentUserId() != userId || itinerary == TripReadResult.SignedOut) {
      return TripPlanRead(TripReadResult.SignedOut)
    }
    val lastConfirmedAt =
        if (detailsConfirmed && itinerary is TripReadResult.ServerConfirmed) {
          queryCache?.recordPlanRefresh(
              userId,
              tripId,
              clock.instant(),
              itinerary.value.queryEmpty,
          ) {
            currentUserId() == userId
          }
        } else {
          queryCache?.lastConfirmedPlanRefresh(userId, tripId)
        }
    return if (currentUserId() == userId) {
      TripPlanRead(details, itinerary.map { it.activities }, lastConfirmedAt)
    } else {
      TripPlanRead(TripReadResult.SignedOut)
    }
  }

  private suspend fun <T> readForCurrentUser(
      userId: String? = currentUserId(),
      read: suspend (String) -> TripReadResult<T>,
  ): TripReadResult<T> {
    if (userId == null || currentUserId() != userId) return TripReadResult.SignedOut
    val result =
        try {
          read(userId)
        } catch (error: FirebaseFirestoreException) {
          if (error.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw error
          TripReadResult.PermissionDenied
        }
    return if (currentUserId() == userId) result else TripReadResult.SignedOut
  }

  private suspend fun <T> readQuery(
      query: Query,
      userId: String,
      readQuery: TripReadQuery,
      recordConfirmation: Boolean = true,
      decode: QuerySnapshot.() -> T,
  ): TripReadResult<T> =
      query.get().await().toTripReadResult(
          db,
          userId,
          readQuery,
          queryCache,
          isCurrentAccount = { currentUserId() == userId },
          recordConfirmation = recordConfirmation,
      ) {
        withContext(decodingDispatcher) { decode() }
      }

  override suspend fun createTrip(tripId: String, draft: TripDraft): Trip {
    val ownerId = currentUserId() ?: throw TripCreationException.NotAuthenticated()
    val errors = draft.validate()
    if (errors.isNotEmpty()) throw TripCreationException.Validation(errors)

    val trip =
        try {
          val tripDocument = db.tripDocument(tripId)
          val memberDocument = members(tripId).document(validDocumentId(ownerId))
          val created = draft.toTrip(tripId, ownerId, Timestamp.now())
          val existing =
              db.runTransaction { transaction ->
                    val existing = transaction.get(tripDocument)
                    if (existing.exists()) return@runTransaction existing.toTrip()
                    transaction.set(tripDocument, created.toNewFirestoreData())
                    // The owner joins in the same commit, so both times are the server's.
                    transaction.set(
                        memberDocument,
                        TripMember(ownerId, TripMemberRole.OWNER, created.createdAt)
                            .toFirestoreData() + ("joinTime" to FieldValue.serverTimestamp()),
                    )
                    null
                  }
                  .await()
          // The creation time is only known once the server has stored the trip.
          existing ?: readBackOr(created) { tripDocument.get(Source.SERVER).await().toTrip() }
        } catch (error: CancellationException) {
          throw error
        } catch (error: FirebaseFirestoreException) {
          throw error.toTripCreationException()
        } catch (error: Exception) {
          throw TripCreationException.Unknown(error)
        }

    // Deciding outside the transaction keeps the exception types independent of how Firestore
    // reports failures thrown from inside a transaction function.
    if (trip.ownerId != ownerId) throw TripCreationException.PermissionDenied()
    return trip
  }

  private fun trips(): CollectionReference = db.collection("trips")

  private fun tripsForMember(userId: String): Query =
      trips().whereArrayContains("memberIds", userId)

  private fun activities(tripId: String): CollectionReference =
      db.tripDocument(tripId).collection("activities")

  private fun members(tripId: String): CollectionReference =
      db.tripDocument(tripId).collection("members")
}

/**
 * The activities of an itinerary read, without the malformed ones, and whether the query itself was
 * empty. Only an empty query may be recorded as a confirmed empty itinerary, as the observer does,
 * since a skipped document still exists on the server.
 */
private class ItineraryRead(val activities: List<Activity>, val queryEmpty: Boolean)

/**
 * Reads the activity stored in this document of the trip [tripId], or returns `null` and logs the
 * document ID when it is malformed.
 *
 * The rules refuse malformed activities, but older or externally written documents may still be
 * stored. Skipping one keeps the rest of the trip's activities readable; to this client it is
 * absent, as for an activity it cannot see.
 */
internal fun DocumentSnapshot.toActivityOrNull(tripId: String): Activity? =
    try {
      activityFromFirestore(id, tripId, requireData())
    } catch (error: IllegalArgumentException) {
      Log.w(TAG, "Skipping malformed activity $id", error)
      null
    }

private fun DocumentSnapshot.toMember(): TripMember = tripMemberFromFirestore(requireData())

private fun FirebaseFirestoreException.toTripCreationException(): TripCreationException =
    when (code) {
      FirebaseFirestoreException.Code.PERMISSION_DENIED ->
          TripCreationException.PermissionDenied(this)
      FirebaseFirestoreException.Code.UNAVAILABLE,
      FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> TripCreationException.Network(this)
      else -> TripCreationException.Unknown(this)
    }

/**
 * Returns [id] if it can name a Firestore document, and throws otherwise. An ID with a slash would
 * address another collection.
 */
internal fun validDocumentId(id: String): String {
  require(id.isNotBlank() && '/' !in id && id != "." && id != "..") {
    "Expected a non-blank Firestore document ID without path separators"
  }
  return id
}

/** The document's data, or an error naming the document when it has none. */
internal fun DocumentSnapshot.requireData(): Map<String, Any?> =
    requireNotNull(data) { "Missing data at $reference" }

private fun DocumentSnapshot.toTrip(): Trip = tripFromFirestore(id, requireData())

/**
 * Reads back a document that was just created, for the creation time the server set.
 *
 * The write has already committed, so a failed read returns [estimate], whose creation time is the
 * device's, instead of reporting the creation as failed: a user who then created it again under a
 * new ID would get a duplicate. Later reads and observers receive the stored time.
 */
internal suspend fun <T> readBackOr(estimate: T, read: suspend () -> T): T =
    try {
      read()
    } catch (_: FirebaseFirestoreException) {
      estimate
    }

// The creation time passed here is replaced by the server's in toNewFirestoreData.
private fun TripDraft.toTrip(tripId: String, ownerId: String, createdAt: Timestamp): Trip =
    Trip(
        uid = tripId,
        name = name,
        description = null,
        destinations = destinations,
        startDate = startDate.toFirebaseTimestamp(),
        endDate = endDate.toFirebaseTimestamp(),
        flexibleDates = flexibleDates,
        travelMode = travelMode,
        travelerCount = travelerCount,
        ownerId = ownerId,
        memberIds = listOf(ownerId),
        status = TripStatus.PLANNED,
        createdAt = createdAt,
    )

// Explicit mapping preserves the immutable models, which have no Firestore no-argument constructor.
// IDs come from the document path, so they are not stored as fields.

/** The Firestore fields of the trip. */
internal fun Trip.toFirestoreData(): Map<String, Any?> = buildMap {
  put("name", name)
  put("description", description)
  put("destinations", destinations.map { it.toFirestoreData() })
  // The ids of the destinations' cities, one per destination, kept apart from them because the
  // rules check each destination against a limit that a longer destination no longer fits.
  if (destinations.any { it.destinationId != null }) {
    put("destinationIds", destinations.map { it.destinationId.orEmpty() })
  }
  put("startDate", startDate)
  put("endDate", endDate)
  put("flexibleDates", flexibleDates)
  put("travelMode", travelMode.name)
  put("travelerCount", travelerCount)
  put("ownerId", ownerId)
  put("memberIds", memberIds)
  put("status", status.name)
  put("createdAt", createdAt)
}

/**
 * The data of a trip being created. The server sets `createdAt` when the write commits, which
 * `firestore.rules` requires, so the device clock cannot change it.
 */
internal fun Trip.toNewFirestoreData(): Map<String, Any?> =
    toFirestoreData() + ("createdAt" to FieldValue.serverTimestamp())

/**
 * Builds a trip from the Firestore fields [data] of the document [id]; a missing or invalid field
 * is an error.
 */
internal fun tripFromFirestore(id: String, data: Map<String, Any?>): Trip =
    Trip(
        uid = id,
        name = data.requiredString("name"),
        description = data.optionalString("description"),
        destinations = destinationsFromFirestore(data),
        startDate = data.requiredTimestamp("startDate"),
        endDate = data.requiredTimestamp("endDate"),
        flexibleDates = data.requiredBoolean("flexibleDates"),
        travelMode = data.requiredEnum<TravelMode>("travelMode"),
        travelerCount = data.requiredInt("travelerCount"),
        ownerId = data.requiredString("ownerId"),
        memberIds =
            data.requiredList("memberIds").map {
              requireNotNull(it as? String) { "Invalid memberIds entry" }
            },
        status = data.requiredEnum<TripStatus>("status"),
        createdAt = data.requiredTimestamp("createdAt"),
    )

/** The destinations, each with the id of its city when the trip has one stored for it. */
private fun destinationsFromFirestore(data: Map<String, Any?>): List<TripLocation> {
  val ids = data["destinationIds"] as? List<*>
  return data.requiredList("destinations").mapIndexed { index, value ->
    // A missing, empty or oversized id is ignored, so it can never stop a trip from loading.
    val id =
        (ids?.getOrNull(index) as? String)?.takeIf { it.length in 1..MAX_DESTINATION_ID_LENGTH }
    tripLocationFromFirestore(value).copy(destinationId = id)
  }
}

/** The Firestore fields of the member. */
internal fun TripMember.toFirestoreData(): Map<String, Any?> =
    mapOf("userId" to userId, "role" to role.name, "joinTime" to joinTime)

/** Builds a member from the Firestore fields [data]; a missing or invalid field is an error. */
internal fun tripMemberFromFirestore(data: Map<String, Any?>): TripMember =
    TripMember(
        userId = data.requiredString("userId"),
        role = data.requiredEnum<TripMemberRole>("role"),
        joinTime = data.requiredTimestamp("joinTime"),
    )

/**
 * The data of an activity being created. The server sets `creationTime` when the write commits,
 * which `firestore.rules` requires, so the device clock cannot change it.
 */
internal fun Activity.toNewFirestoreData(): Map<String, Any?> =
    toFirestoreData() + ("creationTime" to FieldValue.serverTimestamp())

/**
 * Builds an activity from the Firestore fields [data] of the document [id] of the trip [tripId].
 */
internal fun activityFromFirestore(id: String, tripId: String, data: Map<String, Any?>): Activity {
  val activityType = data.requiredEnum<ActivityType>("activityType")
  val startTime = data.optionalTimestamp("startTime")
  val endTime = data.optionalTimestamp("endTime")
  // Only a suggestion may be unscheduled, and an end is meaningless without a start.
  require(startTime != null || activityType == ActivityType.SUGGESTION) { "Missing startTime" }
  require(startTime != null || endTime == null) { "endTime without startTime" }
  return Activity(
      uid = id,
      tripId = tripId,
      activityType = activityType,
      name = data.requiredString("name"),
      description = data.optionalString("description"),
      location = tripLocationFromFirestore(data["location"]),
      startTime = startTime,
      endTime = endTime,
      createdByUserId = data.requiredString("createdByUserId"),
      creationTime = data.requiredTimestamp("creationTime"),
      linkedVoteId = data.optionalString("linkedVoteId"),
  )
}

// The ID and trip come from the document path, so they are not stored as fields.
/** The Firestore fields of the activity. */
internal fun Activity.toFirestoreData(): Map<String, Any?> =
    mapOf(
        "activityType" to activityType.name,
        "name" to name,
        "description" to description,
        "location" to location.toFirestoreData(),
        "startTime" to startTime,
        "endTime" to endTime,
        "createdByUserId" to createdByUserId,
        "creationTime" to creationTime,
    ) + (linkedVoteId?.let { mapOf("linkedVoteId" to it) } ?: emptyMap())

private fun TripLocation.toFirestoreData(): Map<String, Any?> = buildMap {
  put("name", name)
  put("latitude", latitude)
  put("longitude", longitude)
  countryCode?.let { put("countryCode", it) }
}

private fun tripLocationFromFirestore(value: Any?): TripLocation {
  val location = requireNotNull(value as? Map<*, *>) { "Invalid location" }
  return TripLocation(
      latitude = location.requiredDouble("latitude"),
      longitude = location.requiredDouble("longitude"),
      name = location.requiredString("name"),
      // A malformed optional code must not prevent an existing trip from loading.
      countryCode = (location["countryCode"] as? String).validCountryCodeOrNull(),
  )
}

private fun Map<*, *>.requiredString(field: String): String =
    requireNotNull(this[field] as? String) { "Missing or invalid $field" }

private fun Map<*, *>.optionalString(field: String): String? {
  val value = this[field]
  require(value == null || value is String) { "Invalid $field" }
  return value
}

private fun Map<*, *>.requiredBoolean(field: String): Boolean =
    requireNotNull(this[field] as? Boolean) { "Missing or invalid $field" }

// Firestore returns whole numbers as Long, while unsaved maps hold Int.
private fun Map<*, *>.requiredInt(field: String): Int =
    when (val value = this[field]) {
      is Int -> value
      is Long -> {
        require(value in Int.MIN_VALUE..Int.MAX_VALUE) { "Out of range $field" }
        value.toInt()
      }
      else -> throw IllegalArgumentException("Missing or invalid $field")
    }

// Firestore returns a coordinate stored as a whole number as Long.
private fun Map<*, *>.requiredDouble(field: String): Double =
    when (val value = this[field]) {
      is Double -> value
      is Long -> value.toDouble()
      else -> throw IllegalArgumentException("Missing or invalid $field")
    }

private fun Map<*, *>.requiredTimestamp(field: String): Timestamp =
    requireNotNull(this[field] as? Timestamp) { "Missing or invalid $field" }

private fun Map<*, *>.optionalTimestamp(field: String): Timestamp? {
  val value = this[field]
  require(value == null || value is Timestamp) { "Invalid $field" }
  return value
}

private fun Map<*, *>.requiredList(field: String): List<*> =
    requireNotNull(this[field] as? List<*>) { "Missing or invalid $field" }

private inline fun <reified T : Enum<T>> Map<*, *>.requiredEnum(field: String): T {
  val name = requiredString(field)
  return requireNotNull(enumValues<T>().find { it.name == name }) { "Invalid $field: $name" }
}
