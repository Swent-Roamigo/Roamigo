// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.EventListener
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import com.swent.roamigo.model.toFirebaseTimestamp
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.TripQueryCache
import com.swent.roamigo.model.trip.TripReadQuery
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.activityFromFirestore
import com.swent.roamigo.model.trip.readBackOr
import com.swent.roamigo.model.trip.requireData
import com.swent.roamigo.model.trip.toFirestoreData
import com.swent.roamigo.model.trip.toNewFirestoreData
import com.swent.roamigo.model.trip.toTripReadResult
import com.swent.roamigo.model.trip.validDocumentId
import com.swent.roamigo.model.trip.voting.toNewFirestoreData as toNewVoteFirestoreData
import com.swent.roamigo.model.trip.voting.toVote
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * How long the marker of an applied edit is kept, so that any realistic replay of the edit, even
 * after weeks offline, still finds it. The rules accept one day of device clock error around it.
 */
internal val ACTIVITY_CHANGE_RETENTION: Duration = Duration.ofDays(30)

private const val TAG = "ActivityRepository"

/**
 * Firestore activity, snapshot, and suggestion repository, following
 * `model/database_structure.txt`.
 *
 * @param db the Firestore instance holding the trips.
 * @param queryCache remembers server-confirmed empty activity queries for offline reads.
 * @param observationDispatcher decodes activity snapshots off the UI thread.
 * @param clock returns the device time, from which the expiry of edit markers is set.
 * @param currentUserId returns the ID of the signed-in user, or `null` when signed out.
 */
class ActivityRepositoryFirestore(
    private val db: FirebaseFirestore,
    private val queryCache: TripQueryCache? = null,
    private val observationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Instant = Instant::now,
    private val currentUserId: () -> String?,
) : ActivityRepository, SuggestionVoteRepository {

  override suspend fun createActivity(
      tripId: String,
      activityId: String,
      draft: ActivityDraft,
  ): Activity {
    val type = ActivityType.ACCEPTED
    val authorId = currentUserId() ?: throw ActivityCreationException.NotAuthenticated()
    // A malformed ID is a caller bug, so it is thrown as is instead of as an unknown failure.
    val document = activities(tripId).document(validDocumentId(activityId))

    // toNewFirestoreData replaces this device time with the server's.
    val created = draft.toActivity(activityId, tripId, authorId, Timestamp.now(), type)
    val outcome = mapCreationFailures {
      // A transaction makes the existence check and the write atomic, so a retry after an
      // ambiguous failure cannot overwrite the first attempt.
      // A null outcome means the activity was written.
      db.runTransaction<CreationOutcome?> { transaction ->
            val existing = transaction.get(document)
            if (existing.exists()) {
              return@runTransaction CreationOutcome.Stored(
                  activityFromFirestore(existing.id, tripId, existing.requireData())
              )
            }
            val errors = draft.validate(startRequired = true)
            if (errors.isNotEmpty()) return@runTransaction CreationOutcome.InvalidDraft(errors)

            transaction.set(document, created.toNewFirestoreData())
            null
          }
          .await()
          // The creation time is only known once the server has stored the activity.
          ?: CreationOutcome.Stored(readBackOr(created) { readStoredActivity(document, tripId) })
    }

    // Deciding outside the transaction keeps the exception types independent of how Firestore
    // reports failures thrown from inside a transaction function.
    return when (outcome) {
      is CreationOutcome.Stored -> outcome.activity.requireCreationMatch(authorId, type)
      is CreationOutcome.InvalidDraft -> throw ActivityCreationException.Validation(outcome.errors)
    }
  }

  private suspend fun readStoredActivity(
      document: DocumentReference,
      tripId: String,
  ): Activity {
    val snapshot = document.get(Source.SERVER).await()
    return activityFromFirestore(snapshot.id, tripId, snapshot.requireData())
  }

  override suspend fun updateActivity(
      tripId: String,
      activityId: String,
      draft: ActivityDraft,
      original: ActivityDraft?,
      operationId: String?,
  ): Activity {
    val userId = currentUserId() ?: throw ActivityChangeException.NotAuthenticated()
    val document = activities(tripId).document(validDocumentId(activityId))
    val marker = operationId?.let { changes(tripId).document(validDocumentId(it)) }
    // Reading and writing in one transaction applies the patch to the latest committed version,
    // and never recreates an activity another member removed meanwhile.
    return try {
      changeInTransaction { transaction ->
        val existing = transaction.get(document)
        val applied = marker != null && transaction.get(marker).exists()
        if (!existing.exists()) throw ActivityChangeException.NotFound()
        val current = activityFromFirestore(existing.id, tripId, existing.requireData())
        // The marker commits with the edit, so a retry after a lost answer changes nothing.
        if (applied) return@changeInTransaction current
        val updated = current.withDetailsOf(patch(current.toDraft(), draft, original))
        val before = current.toFirestoreData()
        val changed = updated.toFirestoreData().filter { (field, value) -> before[field] != value }
        if (changed.isNotEmpty()) transaction.update(document, changed)
        marker?.let { transaction.set(it, changeMarker(activityId, userId)) }
        updated
      }
    } catch (denied: ActivityChangeException.PermissionDenied) {
      // An edit committed after another member removed the activity is checked as a creation,
      // which the rules deny without a retry. A server read tells it apart from a real denial.
      throw if (isMissingOnServer(document)) ActivityChangeException.NotFound() else denied
    }
  }

  /**
   * The marker of an applied edit. A TTL policy on `expiresAt` deletes it some time after
   * [ACTIVITY_CHANGE_RETENTION], long after any replay of a lost answer.
   */
  private fun changeMarker(activityId: String, userId: String): Map<String, Any> =
      mapOf(
          "activityId" to activityId,
          "userId" to userId,
          "createdAt" to FieldValue.serverTimestamp(),
          // Clients cannot add a duration to the server time, so the device time is used.
          "expiresAt" to (clock() + ACTIVITY_CHANGE_RETENTION).toFirebaseTimestamp(),
      )

  /** Whether the server confirms that [document] does not exist; `false` if it cannot be read. */
  private suspend fun isMissingOnServer(document: DocumentReference): Boolean =
      try {
        !document.get(Source.SERVER).await().exists()
      } catch (_: FirebaseFirestoreException) {
        false
      }

  override suspend fun deleteActivity(tripId: String, activityId: String) {
    currentUserId() ?: throw ActivityChangeException.NotAuthenticated()
    val document = activities(tripId).document(validDocumentId(activityId))
    changeInTransaction { transaction ->
      val existing = transaction.get(document)
      if (!existing.exists()) return@changeInTransaction
      val type = activityFromFirestore(existing.id, tripId, existing.requireData()).activityType
      if (type != ActivityType.ACCEPTED) throw ActivityChangeException.NotAccepted(type)
      transaction.delete(document)
    }
  }

  override suspend fun getAcceptedActivity(tripId: String, activityId: String): Activity? {
    val document = activities(tripId).document(validDocumentId(activityId))
    // A server read, so a cached copy is never shown for editing as if it were current.
    val snapshot =
        try {
          document.get(Source.SERVER).await()
        } catch (error: FirebaseFirestoreException) {
          throw error.toActivityChangeException()
        }
    if (!snapshot.exists()) return null
    // IllegalArgumentException means a bad ID from the caller, so malformed data is reported as a
    // read failure instead.
    val activity =
        try {
          activityFromFirestore(snapshot.id, tripId, snapshot.requireData())
        } catch (malformed: IllegalArgumentException) {
          throw IllegalStateException("Malformed activity ${snapshot.id}", malformed)
        }
    return activity.takeIf { it.activityType == ActivityType.ACCEPTED }
  }

  /**
   * Runs [change] in a transaction and reports every failure as an [ActivityChangeException].
   *
   * A rejection thrown by [change] is returned as the transaction result and rethrown afterwards,
   * so its type does not depend on how Firestore reports failures thrown from inside a transaction
   * function.
   */
  private suspend fun <T> changeInTransaction(change: (Transaction) -> T): T {
    val outcome =
        try {
          db.runTransaction { transaction ->
                try {
                  ChangeOutcome(Result.success(change(transaction)))
                } catch (rejection: ActivityChangeException) {
                  ChangeOutcome(Result.failure(rejection))
                }
              }
              .await()
        } catch (error: CancellationException) {
          throw error
        } catch (error: FirebaseFirestoreException) {
          throw error.toActivityChangeException()
        } catch (error: Exception) {
          throw ActivityChangeException.Unknown(error)
        }
    return outcome.result.getOrThrow()
  }

  override suspend fun createSuggestionWithVote(
      tripId: String,
      suggestionId: String,
      draft: ActivityDraft,
      expectedAuthorId: String,
  ): SuggestionWithVote {
    val authorId = currentUserId() ?: throw ActivityCreationException.NotAuthenticated()
    if (!expectedAuthorId.matchesSuggestionAuthor(authorId)) {
      throw ActivityCreationException.PermissionDenied()
    }
    validateFirestoreDocumentId(tripId)
    val voteId = initialSuggestionVoteId(suggestionId)
    val trip = db.collection("trips").document(tripId)
    val activityRef = trip.collection("activities").document(suggestionId)
    val voteRef = trip.collection("votes").document(voteId)

    fun readPair(activity: DocumentSnapshot, vote: DocumentSnapshot) =
        readStoredPair(activity, vote, tripId, suggestionId, voteId, authorId)
    val readStoredPair = Transaction.Function { readPair(it.get(activityRef), it.get(voteRef)) }

    // The pair staged by the latest attempt of the transaction, if it wrote one.
    val stagedPair = AtomicReference<SuggestionWithVote?>()
    val outcome = mapCreationFailures {
      // A null outcome means the pair was written.
      val written =
          try {
            db.runTransaction<PairCreationOutcome?> { transaction ->
                  stagedPair.set(null)
                  // The SDK may rerun the transaction after the caller's session changes.
                  if (!expectedAuthorId.matchesSuggestionAuthor(currentUserId())) {
                    return@runTransaction PairCreationOutcome(
                        Result.failure(ActivityCreationException.PermissionDenied())
                    )
                  }
                  val activity = transaction.get(activityRef)
                  val vote = transaction.get(voteRef)
                  if (activity.exists() || vote.exists()) {
                    return@runTransaction readPair(activity, vote)
                  }
                  val pair =
                      try {
                        draft.newSuggestionPair(tripId, suggestionId, voteId, authorId)
                      } catch (error: ActivityCreationException.Validation) {
                        return@runTransaction PairCreationOutcome(Result.failure(error))
                      }
                  // Both creation times come from the same commit, so they stay equal.
                  transaction.set(activityRef, pair.activity.toNewFirestoreData())
                  transaction.set(voteRef, pair.vote.toNewVoteFirestoreData())
                  stagedPair.set(pair)
                  null
                }
                .await()
          } catch (error: FirebaseFirestoreException) {
            recoverPairAfterDenial(error, stagedPair.get() != null, authorId, readStoredPair)
          }
      // The creation times are only known once the server has stored the pair. A read-only
      // transaction reads both documents from the server.
      written
          ?: readBackOr(PairCreationOutcome(Result.success(checkNotNull(stagedPair.get())))) {
            db.runTransaction(readStoredPair).await()
          }
    }
    if (!expectedAuthorId.matchesSuggestionAuthor(currentUserId())) {
      throw ActivityCreationException.PermissionDenied()
    }
    return outcome.result.getOrThrow()
  }

  private suspend fun recoverPairAfterDenial(
      error: FirebaseFirestoreException,
      stagedPair: Boolean,
      authorId: String,
      readPair: Transaction.Function<PairCreationOutcome>,
  ): PairCreationOutcome {
    if (
        error.code != FirebaseFirestoreException.Code.PERMISSION_DENIED ||
            !stagedPair ||
            !authorId.matchesSuggestionAuthor(currentUserId())
    ) {
      throw error
    }

    // A stale optimistic commit can fail rules after another request creates the pair.
    // A read-only transaction verifies both server versions without using pending local writes.
    val recovered =
        try {
          db.runTransaction(readPair).await().result
        } catch (_: FirebaseFirestoreException) {
          throw error
        }
    if (!authorId.matchesSuggestionAuthor(currentUserId())) throw error
    return PairCreationOutcome(Result.success(recovered.getOrElse { throw error }))
  }

  private fun readStoredPair(
      activity: DocumentSnapshot,
      vote: DocumentSnapshot,
      tripId: String,
      suggestionId: String,
      voteId: String,
      authorId: String,
  ): PairCreationOutcome =
      try {
        val storedActivity =
            if (activity.exists())
                activityFromFirestore(activity.id, tripId, activity.requireData())
            else null
        val storedVote =
            if (vote.exists()) {
              // toVote uses the snapshot ID and caller's trip ID, so check the stored fields.
              val data = vote.requireData()
              if (data["uid"] != voteId || data["tripId"] != tripId) {
                throw ActivityCreationException.PairConflict()
              }
              vote.toVote(tripId)
            } else null
        PairCreationOutcome(
            Result.success(
                storedSuggestionPair(
                    storedActivity,
                    storedVote,
                    tripId,
                    suggestionId,
                    voteId,
                    authorId,
                )
            )
        )
      } catch (error: ActivityCreationException) {
        PairCreationOutcome(Result.failure(error))
      } catch (error: IllegalArgumentException) {
        PairCreationOutcome(Result.failure(ActivityCreationException.PairConflict(error)))
      }

  override fun observeActivities(tripId: String): Flow<List<Activity>> =
      observeClassifiedActivities(tripId)
          .transform { result ->
            when (result) {
              is TripReadResult.ServerConfirmed -> emit(result.value.activities)
              is TripReadResult.Cached -> emit(result.value.activities)
              // Keep listening for a usable result instead of publishing an uncertain empty list.
              TripReadResult.UnavailableOffline,
              TripReadResult.SignedOut -> Unit
              TripReadResult.PermissionDenied ->
                  throw FirebaseFirestoreException(
                      "Trip membership is required to read cached activities",
                      FirebaseFirestoreException.Code.PERMISSION_DENIED,
                  )
            }
          }
          .distinctUntilChanged()

  override fun observeActivitySnapshots(tripId: String): Flow<TripReadResult<ActivitySnapshot>> =
      // kotlin:S1874 false positive: Flow.catch is not deprecated, the rule mistakes it for a
      // deprecated catch. The NOSONAR below only applies to the line Sonar reports.
      observeClassifiedActivities(tripId).catch { error -> // NOSONAR
        if (
            error is FirebaseFirestoreException &&
                error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        ) {
          emit(TripReadResult.PermissionDenied)
        } else {
          throw error
        }
      }

  override fun observeActivityReads(tripId: String): Flow<TripReadResult<List<Activity>>> =
      observeActivitySnapshots(tripId).map { result ->
        when (result) {
          is TripReadResult.ServerConfirmed ->
              TripReadResult.ServerConfirmed(result.value.activities)
          is TripReadResult.Cached -> TripReadResult.Cached(result.value.activities)
          TripReadResult.UnavailableOffline -> TripReadResult.UnavailableOffline
          TripReadResult.PermissionDenied -> TripReadResult.PermissionDenied
          TripReadResult.SignedOut -> TripReadResult.SignedOut
        }
      }

  private fun observeClassifiedActivities(tripId: String): Flow<TripReadResult<ActivitySnapshot>> =
      flow {
        val userId = currentUserId()
        if (userId == null) {
          emit(TripReadResult.SignedOut)
          return@flow
        }
        val query = TripReadQuery.Activities(tripId)
        val isCurrentAccount = { currentUserId() == userId }
        emitAll(
            activitySnapshots(tripId)
                .transformWhile { snapshot ->
                  if (!isCurrentAccount()) {
                    emit(TripReadResult.SignedOut)
                    return@transformWhile false
                  }
                  val result =
                      withContext(observationDispatcher) {
                        snapshot.toTripReadResult(db, userId, query, queryCache, isCurrentAccount) {
                          ActivitySnapshot(
                              documents.mapNotNull { it.toActivityOrNull(tripId) },
                              snapshotSource(),
                          )
                        }
                      }
                  val sessionMatches = isCurrentAccount()
                  emit(if (sessionMatches) result else TripReadResult.SignedOut)
                  sessionMatches
                }
                .catch { error ->
                  if (isCurrentAccount()) throw error else emit(TripReadResult.SignedOut)
                }
        )
      }

  private fun QuerySnapshot.snapshotSource(): ActivitySnapshotSource =
      when {
        metadata.hasPendingWrites() -> ActivitySnapshotSource.PENDING_WRITES
        metadata.isFromCache -> ActivitySnapshotSource.CACHED
        else -> ActivitySnapshotSource.SERVER_CONFIRMED
      }

  private fun activitySnapshots(tripId: String): Flow<QuerySnapshot> = callbackFlow {
    val listener =
        EventListener<QuerySnapshot> { snapshot, error ->
          when {
            error != null -> close(error)
            snapshot != null -> trySend(snapshot)
            else -> close(IllegalArgumentException("Missing activities snapshot"))
          }
        }
    val registration = activities(tripId).addSnapshotListener(MetadataChanges.INCLUDE, listener)
    awaitClose { registration.remove() }
  }

  // The rules refuse malformed activities, but older or externally written documents may still be
  // stored. Skipping one keeps the rest of the trip's activities readable; to this client it is
  // absent, as for an activity it cannot see.
  private fun DocumentSnapshot.toActivityOrNull(tripId: String): Activity? =
      try {
        activityFromFirestore(id, tripId, requireData())
      } catch (error: IllegalArgumentException) {
        Log.w(TAG, "Skipping malformed activity $id", error)
        null
      }

  private fun activities(tripId: String): CollectionReference =
      db.collection("trips").document(validDocumentId(tripId)).collection("activities")

  /** Markers of the edits already applied, keyed by their operation ID. */
  private fun changes(tripId: String): CollectionReference =
      db.collection("trips").document(validDocumentId(tripId)).collection("activityChanges")
}

private data class PairCreationOutcome(val result: Result<SuggestionWithVote>)

private data class ChangeOutcome<T>(val result: Result<T>)

private inline fun <T> mapCreationFailures(block: () -> T): T =
    try {
      block()
    } catch (error: CancellationException) {
      throw error
    } catch (error: FirebaseFirestoreException) {
      throw error.toActivityCreationException()
    } catch (error: Exception) {
      throw ActivityCreationException.Unknown(error)
    }

private sealed interface CreationOutcome {
  data class Stored(val activity: Activity) : CreationOutcome

  data class InvalidDraft(val errors: List<ActivityDraftError>) : CreationOutcome
}

private fun FirebaseFirestoreException.toActivityCreationException(): ActivityCreationException =
    when (code) {
      FirebaseFirestoreException.Code.UNAUTHENTICATED ->
          ActivityCreationException.NotAuthenticated(this)
      FirebaseFirestoreException.Code.PERMISSION_DENIED ->
          ActivityCreationException.PermissionDenied(this)
      FirebaseFirestoreException.Code.UNAVAILABLE,
      FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> ActivityCreationException.Network(this)
      else -> ActivityCreationException.Unknown(this)
    }

private fun FirebaseFirestoreException.toActivityChangeException(): ActivityChangeException =
    when (code) {
      FirebaseFirestoreException.Code.UNAUTHENTICATED ->
          ActivityChangeException.NotAuthenticated(this)
      FirebaseFirestoreException.Code.PERMISSION_DENIED ->
          ActivityChangeException.PermissionDenied(this)
      FirebaseFirestoreException.Code.UNAVAILABLE,
      FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> ActivityChangeException.Network(this)
      else -> ActivityChangeException.Unknown(this)
    }

/** The activity this draft describes, created by [authorId] at [createdAt]. */
internal fun ActivityDraft.toActivity(
    activityId: String,
    tripId: String,
    authorId: String,
    createdAt: Timestamp,
    type: ActivityType = ActivityType.ACCEPTED,
): Activity =
    Activity(
        uid = activityId,
        tripId = tripId,
        activityType = type,
        name = name,
        description = description,
        location = location,
        startTime = startTime?.toFirebaseTimestamp(),
        endTime = endTime?.toFirebaseTimestamp(),
        createdByUserId = authorId,
        creationTime = createdAt,
    )
