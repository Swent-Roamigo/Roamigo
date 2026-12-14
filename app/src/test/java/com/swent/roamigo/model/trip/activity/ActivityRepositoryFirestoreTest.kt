// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import com.google.android.gms.tasks.Task
import com.google.firebase.Timestamp
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.EventListener
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.SnapshotMetadata
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.activityFromFirestore
import com.swent.roamigo.model.trip.toFirestoreData
import com.swent.roamigo.model.trip.toNewFirestoreData
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.trip.voting.toFirestoreData as toVoteFirestoreData
import com.swent.roamigo.model.trip.voting.toNewFirestoreData as toNewVoteFirestoreData
import com.swent.roamigo.model.trip.voting.toVote
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyMap
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

/** Controlled SDK clients; no Firebase app, network connection, or emulator is used. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityRepositoryFirestoreTest {
  private val db = mock(FirebaseFirestore::class.java)
  private val trips = mock(CollectionReference::class.java)
  private val tripDocument = mock(DocumentReference::class.java)
  private val activities = mock(CollectionReference::class.java)
  private val document = mock(DocumentReference::class.java)
  private val votes = mock(CollectionReference::class.java)
  private val voteDocument = mock(DocumentReference::class.java)
  private val transaction = mock(Transaction::class.java)
  private val changes = mock(CollectionReference::class.java)
  private val marker = mock(DocumentReference::class.java)
  private var markerStored = false
  private var storedMarker: Map<String, Any?>? = null
  private val deviceTime = Instant.ofEpochSecond(1_800_000_000)
  private val markerData =
      mapOf(
          "activityId" to "activity-1",
          "userId" to "alice",
          "createdAt" to FieldValue.serverTimestamp(),
          "expiresAt" to Timestamp(1_800_000_000 + 30L * 24 * 60 * 60, 0),
      )
  private val registration = mock(ListenerRegistration::class.java)
  private var userId: String? = "alice"
  private var stored: Activity? = null
  private var storedVote: Vote? = null
  private var transactionFailure: Exception? = null
  private var afterRecoveryRead: (() -> Unit)? = null
  private var commitFailure: (() -> Exception)? = null
  // Fails the transactions that write nothing, such as the read-back of a new suggestion pair.
  private var readOnlyFailure: Exception? = null
  private var listener: EventListener<QuerySnapshot>? = null
  // Recorded set calls are staged mutations, even when the mock commit fails.
  private val stagedWrites = mutableListOf<Map<String, Any?>>()
  // The writes of the running transaction, stored once it commits.
  private val pendingWrites = mutableListOf<Pair<DocumentReference, Map<String, Any?>>>()
  private val serverTime = Timestamp(1_800_000_000, 123_000)
  private val observationDispatcher = UnconfinedTestDispatcher()

  private val draft =
      ActivityDraft(
          name = "Visit EPFL",
          description = "Rolex Learning Center",
          location = TripLocation(46.5197, 6.5668, "EPFL", "CH"),
          startTime = Instant.ofEpochSecond(1_900_000_000),
          endTime = Instant.ofEpochSecond(1_900_003_600),
      )

  private val repository =
      ActivityRepositoryFirestore(
          db,
          observationDispatcher = observationDispatcher,
          clock = { deviceTime },
      ) {
        userId
      }

  @Before
  fun setUp() {
    `when`(db.collection("trips")).thenReturn(trips)
    `when`(trips.document("trip-1")).thenReturn(tripDocument)
    `when`(tripDocument.collection("activities")).thenReturn(activities)
    `when`(activities.document("activity-1")).thenReturn(document)
    `when`(tripDocument.collection("votes")).thenReturn(votes)
    `when`(votes.document("suggestion-activity-1")).thenReturn(voteDocument)
    `when`(transaction.get(voteDocument)).thenAnswer {
      val vote = storedVote
      voteSnapshot(vote?.uid.orEmpty(), vote?.toVoteFirestoreData())
    }
    `when`(transaction.get(document)).thenAnswer { snapshot(stored) }
    `when`(tripDocument.collection("activityChanges")).thenReturn(changes)
    `when`(changes.document("operation-1")).thenReturn(marker)
    `when`(transaction.get(marker)).thenAnswer {
      mock(DocumentSnapshot::class.java).also { `when`(it.exists()).thenReturn(markerStored) }
    }
    doAnswer {
          val patch = it.getArgument<Map<String, Any?>>(1)
          stagedWrites += patch
          pendingWrites += document to stored!!.toFirestoreData() + patch
          transaction
        }
        .`when`(transaction)
        .update(any(DocumentReference::class.java), anyMap<String, Any?>())
    `when`(document.get(Source.SERVER)).thenAnswer { successfulTask(snapshot(stored)) }
    doAnswer {
          stagedWrites += it.getArgument<Map<String, Any?>>(1)
          pendingWrites += it.getArgument<DocumentReference>(0) to it.getArgument(1)
          transaction
        }
        .`when`(transaction)
        .set(any(DocumentReference::class.java), anyMap<String, Any?>())
    doAnswer {
          listener = it.getArgument(1)
          registration
        }
        .`when`(activities)
        .addSnapshotListener(eq(MetadataChanges.INCLUDE), any<EventListener<QuerySnapshot>>())
    doAnswer {
          // The transaction function runs here, as Firestore would run it.
          val function = it.getArgument<Transaction.Function<Any?>>(0)
          transactionFailure?.let { error ->
            return@doAnswer failedTask<Any?>(error)
          }
          pendingWrites.clear()
          val result = function.apply(transaction)
          commitFailure?.let { failCommit ->
            commitFailure = null
            return@doAnswer failedTask<Any?>(failCommit())
          }
          if (pendingWrites.isEmpty()) {
            readOnlyFailure?.let { error ->
              return@doAnswer failedTask<Any?>(error)
            }
          }
          commitPendingWrites()
          afterRecoveryRead?.invoke()
          successfulTask(result)
        }
        .`when`(db)
        .runTransaction(any<Transaction.Function<Any?>>())
  }

  @Test
  fun create_storesAnAcceptedActivityAuthoredByTheCurrentUser() = runTest {
    val created = repository.createActivity("trip-1", "activity-1", draft)

    assertEquals("activity-1", created.uid)
    assertEquals("trip-1", created.tripId)
    assertEquals(ActivityType.ACCEPTED, created.activityType)
    assertEquals("alice", created.createdByUserId)
    assertEquals(1, stagedWrites.size)
    assertEquals("ACCEPTED", stagedWrites.single()["activityType"])
    assertEquals("alice", stagedWrites.single()["createdByUserId"])
    assertEquals("Visit EPFL", stagedWrites.single()["name"])
    // The device clock is never written: the creation time is the server's, read back.
    assertEquals(FieldValue.serverTimestamp(), stagedWrites.single()["creationTime"])
    assertEquals(serverTime, created.creationTime)
  }

  @Test
  fun create_returnsTheWrittenActivityWhenItCannotBeReadBack() = runTest {
    val offline =
        failedTask<DocumentSnapshot>(FirebaseFirestoreException("offline", Code.UNAVAILABLE))
    `when`(document.get(Source.SERVER)).thenReturn(offline)

    val created = repository.createActivity("trip-1", "activity-1", draft)

    // The activity is stored, so the creation is not reported as failed.
    assertEquals(stored, created.copy(creationTime = serverTime))
  }

  @Test
  fun createSuggestion_returnsTheWrittenPairWhenItCannotBeReadBack() = runTest {
    readOnlyFailure = FirebaseFirestoreException("offline", Code.UNAVAILABLE)

    val (activity, vote) =
        repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")

    assertEquals(stored, activity.copy(creationTime = serverTime))
    assertEquals(storedVote, vote.copy(creationTime = serverTime))
    assertEquals(activity.creationTime, vote.creationTime)
  }

  @Test
  fun newSuggestionPair_keepsItsCreationTimeToMicroseconds() {
    val pair =
        draft.newSuggestionPair(
            "trip-1",
            "activity-1",
            "suggestion-activity-1",
            "alice",
            now = Timestamp(1_800_000_000, 123_456_789),
        )

    // The time is one Firestore could store, so an estimate compares like a stored time.
    assertEquals(Timestamp(1_800_000_000, 123_456_000), pair.activity.creationTime)
    assertEquals(pair.activity.creationTime, pair.vote.creationTime)
  }

  @Test
  fun createSuggestion_writesAnUnscheduledSuggestionWithRepositoryMetadata() = runTest {
    val created =
        repository.createSuggestionWithVote(
            "trip-1",
            "activity-1",
            draft.copy(description = null, startTime = null, endTime = null),
            "alice",
        )

    val (activity, vote) = created
    assertEquals("activity-1", activity.uid)
    assertEquals("trip-1", activity.tripId)
    assertEquals(ActivityType.SUGGESTION, activity.activityType)
    assertEquals("alice", activity.createdByUserId)
    assertEquals(serverTime, activity.creationTime)
    assertNull(activity.startTime)
    assertNull(activity.endTime)
    assertNull(activity.description)
    assertEquals("suggestion-activity-1", vote.uid)
    assertEquals(vote.uid, activity.linkedVoteId)
    assertEquals(activity.uid, vote.suggestionId)
    assertEquals(activity.tripId, vote.tripId)
    assertEquals(activity.createdByUserId, vote.createdByUserId)
    assertEquals(activity.creationTime, vote.creationTime)
    assertEquals(activity.name, vote.question)
    assertEquals(listOf("YES", "NO"), vote.options.map { it.uid })
    assertEquals(VoteStatus.OPEN, vote.status)
    assertEquals(1, vote.round)
    assertNull(vote.parentVoteId)
    assertNull(vote.closingTime)
    assertNull(vote.winningOptionId)
    assertNull(vote.resolvedOptionId)
    assertNull(vote.resolvedByUserId)
    val writes = listOf(activity.toNewFirestoreData(), vote.toNewVoteFirestoreData())
    assertEquals(writes, stagedWrites)
    val order = org.mockito.Mockito.inOrder(transaction)
    order.verify(transaction).get(document)
    order.verify(transaction).get(voteDocument)
    order.verify(transaction).set(document, writes[0])
    order.verify(transaction).set(voteDocument, writes[1])
  }

  @Test
  fun boundSuggestionRejectsReplacementAndSignedOutAuthorsBeforeStagingWrites() = runTest {
    userId = "bob"
    val replaced = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }
    assertTrue(replaced.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    userId = null
    val signedOut = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }
    assertTrue(signedOut.exceptionOrNull() is ActivityCreationException.NotAuthenticated)
    assertTrue(stagedWrites.isEmpty())
    verifyNoInteractions(db, transaction)

    userId = "alice"
    val pair = repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    assertEquals("alice", pair.activity.createdByUserId)
    assertEquals("alice", pair.vote.createdByUserId)
    assertEquals(serverTime, pair.activity.creationTime)
    assertEquals(serverTime, pair.vote.creationTime)
    val retry =
        repository.createSuggestionWithVote(
            "trip-1",
            "activity-1",
            draft.copy(name = "New"),
            "alice",
        )
    assertEquals(pair, retry)
    assertEquals(2, stagedWrites.size)
  }

  @Test
  fun boundSuggestionRechecksTheAuthorWhenTheSdkRunsTheTransaction() = runTest {
    doAnswer {
          userId = "bob"
          successfulTask(it.getArgument<Transaction.Function<Any?>>(0).apply(transaction))
        }
        .`when`(db)
        .runTransaction(any<Transaction.Function<Any?>>())

    val result = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }

    assertTrue(result.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    assertTrue(stagedWrites.isEmpty())
    verifyNoInteractions(transaction)
  }

  @Test
  fun boundSuggestionDoesNotReturnACommittedPairAfterTheAccountChanges() = runTest {
    afterRecoveryRead = { userId = "bob" }

    val result = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }

    assertTrue(result.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    assertEquals("alice", stored?.createdByUserId)
    assertEquals("alice", storedVote?.createdByUserId)
    assertEquals(2, stagedWrites.size)
  }

  @Test
  fun createSuggestion_retriesReturnTheOriginalAndRejectAnotherAuthor() = runTest {
    val first = repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    stored = first.activity
    storedVote = first.vote

    assertEquals(first, repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice"))
    assertEquals(
        first,
        repository.createSuggestionWithVote(
            "trip-1",
            "activity-1",
            draft.copy(name = "Changed"),
            "alice",
        ),
    )

    val invalid = draft.copy(name = " ")
    assertEquals(
        first,
        repository.createSuggestionWithVote("trip-1", "activity-1", invalid, "alice"),
    )

    userId = "bob"
    val error = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", invalid, "bob")
    }
    assertTrue(error.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    assertEquals(
        listOf(first.activity.toNewFirestoreData(), first.vote.toNewVoteFirestoreData()),
        stagedWrites,
    )
  }

  @Test
  fun createSuggestion_returnsTheStoredClosedVoteEvenAfterARevote() = runTest {
    val timedDraft =
        draft.copy(
            startTime = draft.startTime!!.plusNanos(123_456_789),
            endTime = draft.endTime!!.plusNanos(987_654_321),
        )
    val pair = repository.createSuggestionWithVote("trip-1", "activity-1", timedDraft, "alice")
    val closed = pair.vote.copy(status = VoteStatus.CLOSED, nextRoundVoteId = "round-2")
    stored = pair.activity
    storedVote = closed

    assertEquals(
        Timestamp(timedDraft.startTime!!.epochSecond, 123_456_000),
        stagedWrites[0]["startTime"],
    )
    assertEquals(
        Timestamp(timedDraft.endTime!!.epochSecond, 987_654_000),
        stagedWrites[0]["endTime"],
    )
    assertEquals(
        pair.copy(vote = closed),
        repository.createSuggestionWithVote("trip-1", "activity-1", draft.copy(name = ""), "alice"),
    )
    assertEquals(2, stagedWrites.size)
  }

  @Test
  fun createSuggestion_rejectsPartialPairsAndIncompatibleLinkageWithoutWriting() = runTest {
    val pair = repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    stagedWrites.clear()
    val invalidPairs =
        listOf(
            pair.activity to null,
            null to pair.vote,
            pair.activity.copy(linkedVoteId = "other") to pair.vote,
            pair.activity to pair.vote.copy(uid = "other"),
            pair.activity to pair.vote.copy(tripId = "other"),
            pair.activity to pair.vote.copy(suggestionId = null),
            pair.activity to pair.vote.copy(suggestionId = "other"),
            pair.activity to pair.vote.copy(question = "other"),
            pair.activity to pair.vote.copy(options = pair.vote.options.reversed()),
            pair.activity to pair.vote.copy(parentVoteId = "other", round = 2),
        )
    for ((activity, vote) in invalidPairs) {
      stored = activity
      storedVote = vote
      val error = runCatching {
        repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
      }
      assertTrue(
          error.toString(),
          error.exceptionOrNull() is ActivityCreationException.PairConflict,
      )
    }
    stored = pair.activity
    storedVote = pair.vote.copy(createdByUserId = "bob")
    val ownership = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }
    assertTrue(ownership.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun createSuggestion_recoversAConcurrentSameAuthorCommitWithoutWritingAgain() = runTest {
    val winner =
        draft
            .copy(name = "Winning draft")
            .newSuggestionPair("trip-1", "activity-1", "suggestion-activity-1", "alice")
    val closedVote = winner.vote.copy(status = VoteStatus.CLOSED, nextRoundVoteId = "round-2")
    commitFailure = {
      stored = winner.activity
      storedVote = closedVote
      FirebaseFirestoreException("stale commit", Code.PERMISSION_DENIED)
    }

    assertEquals(
        winner.copy(vote = closedVote),
        repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice"),
    )
    verify(db, times(2)).runTransaction(any<Transaction.Function<Any?>>())
    assertEquals(2, stagedWrites.size)
  }

  @Test
  fun createSuggestion_keepsTheOriginalDenialWhenRecoveryCannotVerifyThePair() = runTest {
    val winner = draft.newSuggestionPair("trip-1", "activity-1", "suggestion-activity-1", "alice")
    val invalidPairs =
        listOf(
            null to null,
            winner.activity to null,
            null to winner.vote,
            winner.activity.copy(createdByUserId = "bob") to
                winner.vote.copy(createdByUserId = "bob"),
            winner.activity.copy(linkedVoteId = "other") to winner.vote,
            winner.activity to winner.vote.copy(winningOptionId = "YES"),
            winner.activity to winner.vote.copy(closingTime = winner.vote.creationTime),
            winner.activity to winner.vote.copy(nextRoundVoteId = "round-2"),
            winner.activity to winner.vote.copy(resolvedOptionId = "YES"),
            winner.activity to winner.vote.copy(resolvedByUserId = "owner"),
            winner.activity to winner.vote.copy(creationTime = Timestamp(100, 0)),
            winner.activity.copy(name = " ") to winner.vote.copy(question = " "),
        )
    val denial = FirebaseFirestoreException("commit denied", Code.PERMISSION_DENIED)
    for ((activity, vote) in invalidPairs) {
      stored = null
      storedVote = null
      stagedWrites.clear()
      commitFailure = {
        stored = activity
        storedVote = vote
        denial
      }
      val error = runCatching {
        repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
      }
          .exceptionOrNull()
      assertTrue(error is ActivityCreationException.PermissionDenied)
      assertSame(denial, error?.cause)
      assertEquals(2, stagedWrites.size)
    }
  }

  @Test
  fun createSuggestion_doesNotRecoverIfTheInitialReadsAreDenied() = runTest {
    transactionFailure = FirebaseFirestoreException("read denied", Code.PERMISSION_DENIED)
    val error = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    verify(db).runTransaction(any<Transaction.Function<Any?>>())
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun createSuggestion_doesNotRecoverWhenASdkRetryIsDeniedBeforeStagingWrites() = runTest {
    val denial = FirebaseFirestoreException("read denied after SDK retry", Code.PERMISSION_DENIED)
    val retry = mock(Transaction::class.java)
    doAnswer { throw denial }.`when`(retry).get(document)
    doAnswer {
          val callback = it.getArgument<Transaction.Function<Any?>>(0)
          callback.apply(transaction) // First attempt stages both writes, then conflicts at commit.
          val retryFailure = runCatching { callback.apply(retry) }.exceptionOrNull()
          failedTask<Any?>(requireNotNull(retryFailure as? Exception))
        }
        .`when`(db)
        .runTransaction(any<Transaction.Function<Any?>>())

    val failure = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }
        .exceptionOrNull()

    assertTrue(failure is ActivityCreationException.PermissionDenied)
    assertSame(denial, failure?.cause)
    verify(db).runTransaction(any<Transaction.Function<Any?>>())
    verify(retry).get(document)
    assertEquals(2, stagedWrites.size)
  }

  @Test
  fun createSuggestion_preservesCommitDenialWhenTheServerCannotCompleteRecovery() = runTest {
    val denial = FirebaseFirestoreException("stale commit", Code.PERMISSION_DENIED)
    commitFailure = {
      transactionFailure = FirebaseFirestoreException("offline during recovery", Code.UNAVAILABLE)
      denial
    }

    val failure = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }
        .exceptionOrNull()

    assertTrue(failure is ActivityCreationException.PermissionDenied)
    assertSame(denial, failure?.cause)
    verify(db, times(2)).runTransaction(any<Transaction.Function<Any?>>())
    assertEquals(2, stagedWrites.size)
  }

  @Test
  fun createSuggestion_doesNotStartRecoveryAfterTheAuthorSignsOut() = runTest {
    val denial = FirebaseFirestoreException("stale commit", Code.PERMISSION_DENIED)
    commitFailure = {
      userId = null
      denial
    }

    val failure = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }
        .exceptionOrNull()

    assertTrue(failure is ActivityCreationException.PermissionDenied)
    assertSame(denial, failure?.cause)
    verify(db).runTransaction(any<Transaction.Function<Any?>>())
  }

  @Test
  fun createSuggestion_doesNotReturnAValidPairAfterAnAccountSwitchDuringRecovery() = runTest {
    val winner = draft.newSuggestionPair("trip-1", "activity-1", "suggestion-activity-1", "alice")
    val denial = FirebaseFirestoreException("stale commit", Code.PERMISSION_DENIED)
    commitFailure = {
      stored = winner.activity
      storedVote = winner.vote
      // Change accounts after the recovery callback reads valid snapshots.
      afterRecoveryRead = { userId = "bob" }
      denial
    }

    val failure = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }
        .exceptionOrNull()

    assertTrue(failure is ActivityCreationException.PermissionDenied)
    assertSame(denial, failure?.cause)
    verify(db, times(2)).runTransaction(any<Transaction.Function<Any?>>())
    assertEquals(2, stagedWrites.size)
  }

  @Test
  fun createSuggestion_reportsAnUnreadableStoredActivityAsAPairConflict() = runTest {
    val pair = draft.newSuggestionPair("trip-1", "activity-1", "suggestion-activity-1", "alice")
    storedVote = pair.vote
    val unreadable = snapshot(pair.activity, pair.activity.toFirestoreData() - "location")
    `when`(transaction.get(document)).thenReturn(unreadable)

    val failure = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }
        .exceptionOrNull()

    assertTrue(failure is ActivityCreationException.PairConflict)
    assertTrue(failure?.cause is IllegalArgumentException)
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun createSuggestion_propagatesCancellationWhileRecovering() = runTest {
    val cancellation = CancellationException("cancelled during recovery")
    commitFailure = {
      transactionFailure = cancellation
      FirebaseFirestoreException("stale commit", Code.PERMISSION_DENIED)
    }

    val error = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }

    assertSame(cancellation, error.exceptionOrNull())
  }

  @Test
  fun createSuggestion_validatesIdsBeforeAccessingFirestore() = runTest {
    for ((tripId, suggestionId) in listOf("a/b" to "activity-1", "trip-1" to "a/b")) {
      val invalid = runCatching {
        repository.createSuggestionWithVote(tripId, suggestionId, draft, "alice")
      }
      assertTrue(invalid.exceptionOrNull() is IllegalArgumentException)
      verifyNoInteractions(db)
    }
  }

  @Test
  fun createSuggestion_checksAuthenticationBeforeValidatingIds() = runTest {
    userId = null
    for (id in listOf("activity-1", "a/b")) {
      val signedOut = runCatching {
        repository.createSuggestionWithVote("trip-1", id, draft, "alice")
      }
      assertTrue(signedOut.exceptionOrNull() is ActivityCreationException.NotAuthenticated)
      verifyNoInteractions(db)
    }
  }

  @Test
  fun createActivity_rejectsAnExistingSuggestionByTheSameAuthor() = runTest {
    stored =
        draft
            .copy(startTime = null, endTime = null)
            .toActivity("activity-1", "trip-1", "alice", Timestamp(900, 0), ActivityType.SUGGESTION)

    val error = runCatching {
      repository.createActivity("trip-1", "activity-1", draft.copy(name = " "))
    }

    val conflict = error.exceptionOrNull() as ActivityCreationException.TypeConflict
    assertEquals(ActivityType.ACCEPTED, conflict.requested)
    assertEquals(ActivityType.SUGGESTION, conflict.existing)
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun createSuggestion_rejectsAnExistingAcceptedActivityByTheSameAuthor() = runTest {
    stored = draft.toActivity("activity-1", "trip-1", "alice", Timestamp(900, 0))

    val error = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft.copy(name = " "), "alice")
    }

    val conflict = error.exceptionOrNull() as ActivityCreationException.TypeConflict
    assertEquals(ActivityType.SUGGESTION, conflict.requested)
    assertEquals(ActivityType.ACCEPTED, conflict.existing)
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun createSuggestion_validatesMissingDocumentsWithoutWriting() = runTest {
    val invalid =
        listOf(
            draft.copy(startTime = null) to ActivityDraftError.EndWithoutStart,
            draft.copy(endTime = draft.startTime!!.minusSeconds(1)) to
                ActivityDraftError.EndBeforeStart,
            draft.copy(name = " ") to ActivityDraftError.BlankName,
            draft.copy(location = draft.location.copy(latitude = 91.0)) to
                ActivityDraftError.InvalidLocationCoordinates,
        )

    invalid.forEach { (invalidDraft, expected) ->
      val result = runCatching {
        repository.createSuggestionWithVote("trip-1", "activity-1", invalidDraft, "alice")
      }
      assertEquals(
          listOf(expected),
          (result.exceptionOrNull() as ActivityCreationException.Validation).errors,
      )
    }
    verify(transaction, times(invalid.size)).get(document)
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun createSuggestion_propagatesCancellation() = runTest {
    val cancellation = CancellationException("cancelled")
    transactionFailure = cancellation

    val error = runCatching {
      repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
    }

    assertSame(cancellation, error.exceptionOrNull())
  }

  @Test
  fun create_withTheSameIdByTheSameAuthorReturnsTheStoredActivityWithoutWriting() = runTest {
    val existing = draft.toActivity("activity-1", "trip-1", "alice", Timestamp(900, 0))
    stored = existing

    val result = repository.createActivity("trip-1", "activity-1", draft.copy(name = "Other"))

    assertEquals(existing, result)
    assertEquals(
        existing,
        repository.createActivity("trip-1", "activity-1", draft.copy(startTime = null)),
    )
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun create_withTheSameIdByAnotherAuthorIsDenied() = runTest {
    stored = draft.toActivity("activity-1", "trip-1", "bob", Timestamp(900, 0))

    val error = runCatching { repository.createActivity("trip-1", "activity-1", draft) }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun create_whenSignedOutFailsBeforeAnyRequest() = runTest {
    userId = null

    val error = runCatching { repository.createActivity("trip-1", "activity-1", draft) }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.NotAuthenticated)
    verify(db, never()).runTransaction(any<Transaction.Function<Any?>>())
  }

  @Test
  fun create_withAnInvalidDraftAndNewIdFailsWithoutWriting() = runTest {
    val error = runCatching {
      repository.createActivity("trip-1", "activity-1", draft.copy(name = " "))
    }

    val validation = error.exceptionOrNull() as ActivityCreationException.Validation
    assertEquals(listOf(ActivityDraftError.BlankName), validation.errors)
    verify(transaction).get(document)
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun create_withANewIdButNoStartTimeFailsWithoutWriting() = runTest {
    val error = runCatching {
      repository.createActivity(
          "trip-1",
          "activity-1",
          draft.copy(startTime = null, endTime = null),
      )
    }

    val validation = error.exceptionOrNull() as ActivityCreationException.Validation
    assertEquals(listOf(ActivityDraftError.MissingStartTime), validation.errors)
    verify(transaction).get(document)
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun create_mapsFirestoreFailuresToCreationExceptions() = runTest {
    val expected =
        mapOf(
            Code.UNAUTHENTICATED to ActivityCreationException.NotAuthenticated::class.java,
            Code.PERMISSION_DENIED to ActivityCreationException.PermissionDenied::class.java,
            Code.UNAVAILABLE to ActivityCreationException.Network::class.java,
            Code.DEADLINE_EXCEEDED to ActivityCreationException.Network::class.java,
            Code.ABORTED to ActivityCreationException.Unknown::class.java,
        )

    // The activity still exists on the server, so a denied edit is a real denial.
    stored = draft.toActivity("activity-1", "trip-1", "bob", Timestamp.now())
    expected.forEach { (code, type) ->
      transactionFailure = FirebaseFirestoreException("failure", code)

      val error = runCatching { repository.createActivity("trip-1", "activity-1", draft) }

      assertEquals(code.name, type, error.exceptionOrNull()?.javaClass)
      val pairError = runCatching {
        repository.createSuggestionWithVote("trip-1", "activity-1", draft, "alice")
      }
      assertEquals(code.name, type, pairError.exceptionOrNull()?.javaClass)
    }
  }

  @Test
  fun create_wrapsUnexpectedFailuresAndKeepsTheCause() = runTest {
    val cause = IOException("disk")
    transactionFailure = cause

    val error = runCatching { repository.createActivity("trip-1", "activity-1", draft) }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.Unknown)
    assertEquals(cause, error.exceptionOrNull()?.cause)
  }

  @Test
  fun create_withAnInvalidIdIsACallerErrorAndSendsNoRequest() = runTest {
    listOf("trip-1" to "a/b", "trip-1" to " ", "trip-1" to "..", " " to "activity-1").forEach {
        (tripId, activityId) ->
      val error = runCatching { repository.createActivity(tripId, activityId, draft) }

      assertTrue(error.toString(), error.exceptionOrNull() is IllegalArgumentException)
    }
    verify(db, never()).runTransaction(any<Transaction.Function<Any?>>())
  }

  @Test
  fun create_doesNotWrapCancellation() = runTest {
    transactionFailure = CancellationException("cancelled")

    val error = runCatching { repository.createActivity("trip-1", "activity-1", draft) }

    assertTrue(error.exceptionOrNull() is CancellationException)
  }

  @Test
  fun observe_emitsEveryListSnapshotMappedFromItsDocuments() =
      runTest(observationDispatcher) {
        val activity = draft.toActivity("activity-1", "trip-1", "alice", Timestamp(900, 0))
        val suggestion =
            draft
                .copy(startTime = null, endTime = null)
                .toActivity(
                    "suggestion-1",
                    "trip-1",
                    "alice",
                    Timestamp(900, 0),
                    ActivityType.SUGGESTION,
                )
                .copy(linkedVoteId = "suggestion-suggestion-1")
        val emitted = mutableListOf<List<Activity>>()
        val job =
            launch(observationDispatcher) { repository.observeActivities("trip-1").toList(emitted) }

        listener!!.onEvent(querySnapshotOf(listOf(activity)), null)
        listener!!.onEvent(querySnapshotOf(listOf(activity, suggestion)), null)
        listener!!.onEvent(querySnapshotOf(emptyList()), null)

        assertEquals(listOf(listOf(activity), listOf(activity, suggestion), emptyList()), emitted)
        job.cancel()
        verify(registration).remove()
      }

  @Test
  fun observeSnapshotsReportsLossOfConfirmationAndRecoversOnTheSameListener() =
      runTest(observationDispatcher) {
        val activity = draft.toActivity("activity-1", "trip-1", "alice", Timestamp(900, 0))
        val cachedTrip = mock(DocumentSnapshot::class.java)
        `when`(cachedTrip.exists()).thenReturn(true)
        `when`(cachedTrip.get("memberIds")).thenReturn(listOf("alice"))
        val cachedTripTask = successfulTask(cachedTrip)
        `when`(tripDocument.get(Source.CACHE)).thenReturn(cachedTripTask)
        val unconfirmedEmpty = querySnapshotOf(emptyList())
        `when`(unconfirmedEmpty.metadata.isFromCache).thenReturn(true)
        val pending = querySnapshotOf(listOf(activity))
        `when`(pending.metadata.hasPendingWrites()).thenReturn(true)
        val confirmed = querySnapshotOf(listOf(activity))
        val delegated = object : ActivityRepository by repository {}
        val emitted = mutableListOf<TripReadResult<ActivitySnapshot>>()
        launch(observationDispatcher) {
          delegated.observeActivitySnapshots("trip-1").toList(emitted)
        }

        listener!!.onEvent(unconfirmedEmpty, null)
        assertEquals(listOf(TripReadResult.UnavailableOffline), emitted)
        listener!!.onEvent(pending, null)
        listener!!.onEvent(confirmed, null)
        listener!!.onEvent(unconfirmedEmpty, null)
        listener!!.onEvent(confirmed, null)
        userId = null
        listener!!.onEvent(confirmed, null)

        assertEquals(
            listOf(
                TripReadResult.UnavailableOffline,
                TripReadResult.Cached(
                    ActivitySnapshot(listOf(activity), ActivitySnapshotSource.PENDING_WRITES)
                ),
                TripReadResult.ServerConfirmed(
                    ActivitySnapshot(listOf(activity), ActivitySnapshotSource.SERVER_CONFIRMED)
                ),
                TripReadResult.UnavailableOffline,
                TripReadResult.ServerConfirmed(
                    ActivitySnapshot(listOf(activity), ActivitySnapshotSource.SERVER_CONFIRMED)
                ),
                TripReadResult.SignedOut,
            ),
            emitted,
        )
        verify(activities)
            .addSnapshotListener(eq(MetadataChanges.INCLUDE), any<EventListener<QuerySnapshot>>())
        verify(registration).remove()
      }

  @Test
  fun observeSnapshotsReportsPermissionDenialBeforeClosing() =
      runTest(observationDispatcher) {
        val emitted = mutableListOf<TripReadResult<ActivitySnapshot>>()
        launch(observationDispatcher) {
          repository.observeActivitySnapshots("trip-1").toList(emitted)
        }

        listener!!.onEvent(null, FirebaseFirestoreException("denied", Code.PERMISSION_DENIED))

        assertEquals(listOf(TripReadResult.PermissionDenied), emitted)
        verify(registration).remove()
      }

  @Test
  fun observeSnapshotsPropagatesNonPermissionFirestoreErrors() =
      runTest(observationDispatcher) {
        val failure = FirebaseFirestoreException("unavailable", Code.UNAVAILABLE)
        var observedFailure: Throwable? = null
        val emitted = mutableListOf<TripReadResult<ActivitySnapshot>>()
        launch(observationDispatcher) {
          try {
            repository.observeActivitySnapshots("trip-1").toList(emitted)
          } catch (error: Throwable) {
            observedFailure = error
          }
        }

        listener!!.onEvent(null, failure)

        assertSame(failure, observedFailure)
        assertTrue(emitted.isEmpty())
        verify(registration).remove()
      }

  @Test
  fun downstreamPermissionFailureIsPropagatedEvenAfterAnAccountChange() =
      runTest(observationDispatcher) {
        val failure = FirebaseFirestoreException("collector denied", Code.PERMISSION_DENIED)
        var observedFailure: Throwable? = null
        var emissions = 0
        launch(observationDispatcher) {
          observedFailure =
              runCatching {
                repository.observeActivitySnapshots("trip-1").collect { result ->
                  assertTrue(result is TripReadResult.ServerConfirmed)
                  emissions++
                  userId = null
                  throw failure
                }
              }
                  .exceptionOrNull()
        }

        listener!!.onEvent(querySnapshotOf(emptyList()), null)

        assertSame(failure, observedFailure)
        assertEquals(1, emissions)
        verify(registration).remove()
      }

  @Test
  fun observeActivityReadsProjectsSnapshotAvailabilityAndProvenance() =
      runTest(observationDispatcher) {
        val activity = draft.toActivity("activity-1", "trip-1", "alice", Timestamp(900, 0))
        val cachedTrip = mock(DocumentSnapshot::class.java)
        `when`(cachedTrip.exists()).thenReturn(true)
        `when`(cachedTrip.get("memberIds")).thenReturn(listOf("alice"))
        val cachedTripTask = successfulTask(cachedTrip)
        `when`(tripDocument.get(Source.CACHE)).thenReturn(cachedTripTask)
        val cached =
            querySnapshotOf(listOf(activity)).also {
              `when`(it.metadata.isFromCache).thenReturn(true)
            }
        val confirmed = querySnapshotOf(listOf(activity))
        val emitted = mutableListOf<TripReadResult<List<Activity>>>()
        launch(observationDispatcher) { repository.observeActivityReads("trip-1").toList(emitted) }

        listener!!.onEvent(
            querySnapshotOf(emptyList()).also { `when`(it.metadata.isFromCache).thenReturn(true) },
            null,
        )
        listener!!.onEvent(cached, null)
        listener!!.onEvent(confirmed, null)
        userId = null
        listener!!.onEvent(confirmed, null)

        assertEquals(
            listOf(
                TripReadResult.UnavailableOffline,
                TripReadResult.Cached(listOf(activity)),
                TripReadResult.ServerConfirmed(listOf(activity)),
                TripReadResult.SignedOut,
            ),
            emitted,
        )
        verify(registration).remove()
      }

  @Test
  fun observeActivityReadsMapsPermissionDenial() =
      runTest(observationDispatcher) {
        val emitted = mutableListOf<TripReadResult<List<Activity>>>()
        launch(observationDispatcher) { repository.observeActivityReads("trip-1").toList(emitted) }

        listener!!.onEvent(null, FirebaseFirestoreException("denied", Code.PERMISSION_DENIED))

        assertEquals(listOf(TripReadResult.PermissionDenied), emitted)
        verify(registration).remove()
      }

  @Test
  fun observe_failsWhenFirestoreReportsAnError() =
      runTest(observationDispatcher) {
        val failure = FirebaseFirestoreException("denied", Code.PERMISSION_DENIED)
        val result = launchObserver()

        listener!!.onEvent(null, failure)

        assertEquals(failure, result())
        verify(registration).remove()
      }

  @Test
  fun observe_skipsMalformedStoredActivitiesAndKeepsTheOthers() =
      runTest(observationDispatcher) {
        val first = draft.toActivity("activity-1", "trip-1", "alice", Timestamp(900, 0))
        val second = draft.toActivity("activity-2", "trip-1", "bob", Timestamp(950, 0))
        val broken = draft.toActivity("broken", "trip-1", "alice", Timestamp(900, 0))
        val data = broken.toFirestoreData()
        val withoutLatitude =
            data + ("location" to (data["location"] as Map<*, *>).filterKeys { it != "latitude" })
        val emitted = mutableListOf<List<Activity>>()
        val job =
            launch(observationDispatcher) { repository.observeActivities("trip-1").toList(emitted) }

        listener!!.onEvent(
            querySnapshot(
                listOf(
                    snapshot(first),
                    snapshot(broken, data = withoutLatitude),
                    snapshot(broken, data = data - "name"),
                    snapshot(broken, data = data + ("activityType" to "UNKNOWN")),
                    snapshot(broken, data = null),
                    snapshot(second),
                )
            ),
            null,
        )
        listener!!.onEvent(querySnapshot(listOf(snapshot(broken, data = data - "name"))), null)

        assertEquals(listOf(listOf(first, second), emptyList()), emitted)
        job.cancel()
        verify(registration).remove()
      }

  @Test
  fun observe_failsWhenTheSnapshotIsMissing() =
      runTest(observationDispatcher) {
        val result = launchObserver()

        listener!!.onEvent(null, null)

        assertTrue(result() is IllegalArgumentException)
      }

  @Test
  fun observe_withAnInvalidTripIdFailsOnCollection() =
      runTest(observationDispatcher) {
        val error = runCatching { repository.observeActivities(" ").first() }

        assertTrue(error.exceptionOrNull() is IllegalArgumentException)
      }

  /** Starts collecting and returns a function giving the error that ended the collection. */
  private fun kotlinx.coroutines.test.TestScope.launchObserver(): () -> Throwable? {
    var failure: Throwable? = null
    launch(observationDispatcher) {
      try {
        repository.observeActivities("trip-1").collect {}
      } catch (error: Throwable) {
        failure = error
      }
    }
    return { failure }
  }

  @Test
  fun update_replacesTheDetailsAndKeepsTypeAuthorAndCreation() = runTest {
    val created = Timestamp(1_800_000_000, 0)
    stored = draft.toActivity("activity-1", "trip-1", "bob", created)
    val changes = draft.copy(name = "Lunch", description = null, endTime = null)

    val updated = repository.updateActivity("trip-1", "activity-1", changes)

    val expected = stored!!.copy(name = "Lunch", description = null, endTime = null)
    assertEquals(expected, updated)
    assertEquals(
        listOf(mapOf("name" to "Lunch", "description" to null, "endTime" to null)),
        stagedWrites,
    )
  }

  @Test
  fun update_sendsOnlyTheChangedFieldsSoConcurrentEditsOfOtherFieldsStay() = runTest {
    val concurrent = draft.toActivity("activity-1", "trip-1", "bob", serverTime)
    stored = concurrent.copy(description = "Changed by Bob", name = "Bob's name")

    val updated =
        repository.updateActivity(
            "trip-1",
            "activity-1",
            draft.copy(name = "Lunch"),
            original = draft,
        )

    // The name was changed by both: the last committed edit wins. Bob's description stays.
    assertEquals(stored!!.copy(name = "Lunch"), updated)
    assertEquals("Changed by Bob", stored!!.description)
    assertEquals(listOf(mapOf<String, Any?>("name" to "Lunch")), stagedWrites)
  }

  @Test
  fun update_whoseMergeWithAConcurrentEditEndsBeforeItStartsFailsWithoutWriting() = runTest {
    // Bob moved the activity two hours later, after Alice opened it.
    stored =
        draft
            .toActivity("activity-1", "trip-1", "bob", serverTime)
            .copy(
                startTime = Timestamp(1_900_007_200, 0),
                endTime = Timestamp(1_900_010_800, 0),
            )
    val bobs = stored
    // Alice only extends the end, which is valid against the start she saw.
    val edit = draft.copy(endTime = Instant.ofEpochSecond(1_900_005_400))

    val failed = runCatching {
      repository.updateActivity("trip-1", "activity-1", edit, draft, "operation-1")
    }

    val error = failed.exceptionOrNull()
    assertTrue(error.toString(), error is ActivityChangeException.Validation)
    assertEquals(
        listOf(ActivityDraftError.EndBeforeStart),
        (error as ActivityChangeException.Validation).errors,
    )
    assertEquals(bobs, stored)
    assertTrue(stagedWrites.isEmpty())
    assertTrue(!markerStored)
  }

  @Test
  fun update_withAnAppliedOperationIdIsNotAppliedAgain() = runTest {
    stored = draft.toActivity("activity-1", "trip-1", "bob", serverTime)
    val edit = draft.copy(name = "Lunch")

    repository.updateActivity("trip-1", "activity-1", edit, draft, "operation-1")
    assertTrue(markerStored)
    assertEquals(markerData, stagedWrites.last())
    assertEquals(serverTime, storedMarker!!["createdAt"])
    // Another member renames it after the first answer was lost.
    stored = stored!!.copy(name = "Dinner")
    stagedWrites.clear()

    val retried = repository.updateActivity("trip-1", "activity-1", edit, draft, "operation-1")

    assertEquals("Dinner", retried.name)
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun update_appliesAnOperationWhoseCommitFailedWhenItIsRetried() = runTest {
    stored = draft.toActivity("activity-1", "trip-1", "bob", serverTime)
    val edit = draft.copy(name = "Lunch")
    commitFailure = { FirebaseFirestoreException("offline", Code.UNAVAILABLE) }

    val failed = runCatching {
      repository.updateActivity("trip-1", "activity-1", edit, draft, "operation-1")
    }

    // The edit and its marker were staged in one transaction, so neither was stored.
    assertTrue(failed.exceptionOrNull() is ActivityChangeException.Network)
    assertEquals(draft.name, stored!!.name)
    assertTrue(!markerStored)
    verify(transaction).set(marker, markerData)

    val retried = repository.updateActivity("trip-1", "activity-1", edit, draft, "operation-1")

    assertEquals("Lunch", retried.name)
    assertEquals("Lunch", stored!!.name)
    assertTrue(markerStored)
  }

  @Test
  fun update_withoutAnOperationIdWritesNoMarker() = runTest {
    stored = draft.toActivity("activity-1", "trip-1", "bob", serverTime)

    repository.updateActivity("trip-1", "activity-1", draft.copy(name = "Lunch"), draft)
    repository.updateActivity("trip-1", "activity-1", draft.copy(name = "Lunch"), draft)

    assertEquals("Lunch", stored!!.name)
    verify(tripDocument, never()).collection("activityChanges")
    verify(transaction, never()).set(any(DocumentReference::class.java), anyMap<String, Any?>())
  }

  @Test
  fun update_thatChangesNothingOnlyRecordsItsOperation() = runTest {
    stored = draft.toActivity("activity-1", "trip-1", "bob", serverTime).copy(name = "Lunch")

    // Another member already made the same change.
    val updated =
        repository.updateActivity(
            "trip-1",
            "activity-1",
            draft.copy(name = "Lunch"),
            draft,
            "operation-1",
        )

    assertEquals(stored, updated)
    verify(transaction, never()).update(any(DocumentReference::class.java), anyMap<String, Any?>())
    assertEquals(listOf(markerData), stagedWrites)
    assertTrue(markerStored)
  }

  @Test
  fun update_withAnOperationIdOfARemovedActivityOrSuggestionFailsWithoutAMarker() = runTest {
    val edit = draft.copy(name = "Lunch")
    val missing = runCatching {
      repository.updateActivity("trip-1", "activity-1", edit, draft, "operation-1")
    }
    assertTrue(missing.exceptionOrNull() is ActivityChangeException.NotFound)
    assertNull(stored)

    stored =
        draft
            .toActivity("activity-1", "trip-1", "bob", serverTime)
            .copy(activityType = ActivityType.SUGGESTION, linkedVoteId = "vote")
    val suggestion = runCatching {
      repository.updateActivity("trip-1", "activity-1", edit, draft, "operation-1")
    }
    assertTrue(suggestion.exceptionOrNull() is ActivityChangeException.NotAccepted)

    assertEquals(draft.name, stored!!.name)
    assertTrue(stagedWrites.isEmpty())
    assertTrue(!markerStored)
  }

  @Test
  fun update_withAnInvalidOperationIdSendsNoRequest() = runTest {
    val invalid = runCatching {
      repository.updateActivity("trip-1", "activity-1", draft, draft, "a/b")
    }

    assertTrue(invalid.exceptionOrNull() is IllegalArgumentException)
    verify(db, never()).runTransaction(any<Transaction.Function<Any?>>())
  }

  @Test
  fun update_rejectsMissingActivitiesSuggestionsAndInvalidDraftsWithoutWriting() = runTest {
    val missing = runCatching { repository.updateActivity("trip-1", "activity-1", draft) }
    assertTrue(missing.exceptionOrNull() is ActivityChangeException.NotFound)

    stored = draft.toActivity("activity-1", "trip-1", "bob", Timestamp.now())
    val invalid = runCatching {
      repository.updateActivity(
          "trip-1",
          "activity-1",
          draft.copy(startTime = null, endTime = null),
      )
    }
    assertEquals(
        listOf(ActivityDraftError.MissingStartTime),
        (invalid.exceptionOrNull() as ActivityChangeException.Validation).errors,
    )

    stored = stored!!.copy(activityType = ActivityType.SUGGESTION, linkedVoteId = "vote")
    val suggestion = runCatching { repository.updateActivity("trip-1", "activity-1", draft) }
    assertEquals(
        ActivityType.SUGGESTION,
        (suggestion.exceptionOrNull() as ActivityChangeException.NotAccepted).existing,
    )
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun delete_removesAnAcceptedActivity() = runTest {
    stored = draft.toActivity("activity-1", "trip-1", "bob", Timestamp.now())

    repository.deleteActivity("trip-1", "activity-1")

    verify(transaction).delete(document)
  }

  @Test
  fun delete_ofAMissingActivitySucceedsWithoutWriting() = runTest {
    repository.deleteActivity("trip-1", "activity-1")

    verify(transaction).get(document)
    verify(transaction, never()).delete(any(DocumentReference::class.java))
  }

  @Test
  fun delete_keepsSuggestions() = runTest {
    stored =
        draft
            .toActivity("activity-1", "trip-1", "bob", Timestamp.now(), ActivityType.SUGGESTION)
            .copy(linkedVoteId = "vote")

    val error = runCatching { repository.deleteActivity("trip-1", "activity-1") }

    assertTrue(error.exceptionOrNull() is ActivityChangeException.NotAccepted)
    verify(transaction, never()).delete(any(DocumentReference::class.java))
  }

  @Test
  fun changes_mapFirestoreFailuresAndKeepUnexpectedCauses() = runTest {
    val expected =
        mapOf(
            Code.UNAUTHENTICATED to ActivityChangeException.NotAuthenticated::class.java,
            Code.PERMISSION_DENIED to ActivityChangeException.PermissionDenied::class.java,
            Code.UNAVAILABLE to ActivityChangeException.Network::class.java,
            Code.DEADLINE_EXCEEDED to ActivityChangeException.Network::class.java,
            Code.ABORTED to ActivityChangeException.Unknown::class.java,
        )
    // The activity still exists on the server, so a denied edit is a real denial.
    stored = draft.toActivity("activity-1", "trip-1", "bob", Timestamp.now())
    expected.forEach { (code, type) ->
      transactionFailure = FirebaseFirestoreException("failure", code)

      val update = runCatching { repository.updateActivity("trip-1", "activity-1", draft) }
      val delete = runCatching { repository.deleteActivity("trip-1", "activity-1") }

      assertEquals(code.name, type, update.exceptionOrNull()?.javaClass)
      assertEquals(code.name, type, delete.exceptionOrNull()?.javaClass)
    }

    val cause = IOException("disk")
    transactionFailure = cause
    val unknown = runCatching { repository.deleteActivity("trip-1", "activity-1") }
    assertTrue(unknown.exceptionOrNull() is ActivityChangeException.Unknown)
    assertSame(cause, unknown.exceptionOrNull()?.cause)
  }

  @Test
  fun changes_reportAMalformedStoredActivityAsUnknown() = runTest {
    `when`(transaction.get(document)).thenAnswer { snapshot(stored, mapOf("name" to 42)) }
    stored = draft.toActivity("activity-1", "trip-1", "bob", Timestamp.now())

    val error = runCatching { repository.updateActivity("trip-1", "activity-1", draft) }

    assertTrue(error.exceptionOrNull() is ActivityChangeException.Unknown)
    assertTrue(stagedWrites.isEmpty())
  }

  @Test
  fun changes_doNotWrapCancellation() = runTest {
    transactionFailure = CancellationException("cancelled")

    val update = runCatching { repository.updateActivity("trip-1", "activity-1", draft) }
    val delete = runCatching { repository.deleteActivity("trip-1", "activity-1") }

    assertTrue(update.exceptionOrNull() is CancellationException)
    assertTrue(delete.exceptionOrNull() is CancellationException)
  }

  @Test
  fun changes_whenSignedOutOrWithInvalidIdsSendNoRequest() = runTest {
    userId = null
    val signedOut = runCatching { repository.deleteActivity("trip-1", "activity-1") }
    assertTrue(signedOut.exceptionOrNull() is ActivityChangeException.NotAuthenticated)
    userId = "alice"
    val invalid = runCatching { repository.updateActivity("trip-1", "a/b", draft) }
    assertTrue(invalid.exceptionOrNull() is IllegalArgumentException)

    verify(db, never()).runTransaction(any<Transaction.Function<Any?>>())
  }

  @Test
  fun getAccepted_readsOneDocumentAndIgnoresMissingActivitiesAndSuggestions() = runTest {
    val accepted = draft.toActivity("activity-1", "trip-1", "bob", Timestamp(1_800_000_000, 0))

    assertNull(repository.getAcceptedActivity("trip-1", "activity-1"))
    stored = accepted
    assertEquals(accepted, repository.getAcceptedActivity("trip-1", "activity-1"))
    stored = accepted.copy(activityType = ActivityType.SUGGESTION, linkedVoteId = "vote")
    assertNull(repository.getAcceptedActivity("trip-1", "activity-1"))

    verify(activities, never())
        .addSnapshotListener(eq(MetadataChanges.INCLUDE), any<EventListener<QuerySnapshot>>())
  }

  @Test
  fun getAccepted_reportsReadFailuresAsChangeFailuresAndInvalidIds() = runTest {
    val denied = FirebaseFirestoreException("denied", Code.PERMISSION_DENIED)
    val deniedRead = failedTask<DocumentSnapshot>(denied)
    `when`(document.get(Source.SERVER)).thenReturn(deniedRead)
    val failure = runCatching { repository.getAcceptedActivity("trip-1", "activity-1") }
    val offlineRead =
        failedTask<DocumentSnapshot>(FirebaseFirestoreException("offline", Code.UNAVAILABLE))
    `when`(document.get(Source.SERVER)).thenReturn(offlineRead)
    val offline = runCatching { repository.getAcceptedActivity("trip-1", "activity-1") }
    val invalid = runCatching { repository.getAcceptedActivity("trip-1", "a/b") }

    assertTrue(failure.exceptionOrNull() is ActivityChangeException.PermissionDenied)
    assertSame(denied, failure.exceptionOrNull()?.cause)
    assertTrue(offline.exceptionOrNull() is ActivityChangeException.Network)
    assertTrue(invalid.exceptionOrNull() is IllegalArgumentException)
  }

  @Test
  fun getAccepted_reportsMalformedDataAsAReadFailureNotACallerBug() = runTest {
    stored = draft.toActivity("activity-1", "trip-1", "bob", Timestamp.now())
    `when`(document.get(Source.SERVER)).thenAnswer {
      successfulTask(snapshot(stored, mapOf("name" to 42)))
    }

    val error = runCatching { repository.getAcceptedActivity("trip-1", "activity-1") }

    assertTrue(error.toString(), error.exceptionOrNull() is IllegalStateException)
    assertTrue(error.exceptionOrNull()?.cause is IllegalArgumentException)
  }

  @Test
  fun update_reportsNotFoundWhenTheServerConfirmsARemovalAfterADenial() = runTest {
    transactionFailure = FirebaseFirestoreException("stale", Code.PERMISSION_DENIED)

    val error = runCatching { repository.updateActivity("trip-1", "activity-1", draft) }

    assertTrue(error.toString(), error.exceptionOrNull() is ActivityChangeException.NotFound)
    verify(document).get(Source.SERVER)
  }

  @Test
  fun update_keepsTheDenialWhenTheActivityStillExistsOrCannotBeRead() = runTest {
    val denied = FirebaseFirestoreException("denied", Code.PERMISSION_DENIED)
    transactionFailure = denied
    stored = draft.toActivity("activity-1", "trip-1", "bob", Timestamp.now())

    val existing = runCatching { repository.updateActivity("trip-1", "activity-1", draft) }
    val failedRead = failedTask<DocumentSnapshot>(denied)
    `when`(document.get(Source.SERVER)).thenReturn(failedRead)
    val unreadable = runCatching { repository.updateActivity("trip-1", "activity-1", draft) }

    listOf(existing, unreadable).forEach {
      assertTrue(it.toString(), it.exceptionOrNull() is ActivityChangeException.PermissionDenied)
      assertSame(denied, it.exceptionOrNull()?.cause)
    }
  }

  /** Stores the committed writes, with the server time in place of each server timestamp. */
  private fun commitPendingWrites() {
    for ((reference, data) in pendingWrites) {
      val committed = data.mapValues { (_, value) ->
        if (value is FieldValue) serverTime else value
      }
      when (reference) {
        document -> stored = activityFromFirestore("activity-1", "trip-1", committed)
        marker -> {
          markerStored = true
          storedMarker = committed
        }
        voteDocument -> {
          storedVote = voteSnapshot("suggestion-activity-1", committed).toVote("trip-1")
        }
      }
    }
  }

  private fun voteSnapshot(id: String, data: Map<String, Any?>?): DocumentSnapshot =
      mock(DocumentSnapshot::class.java).also {
        `when`(it.exists()).thenReturn(data != null)
        `when`(it.id).thenReturn(id)
        `when`(it.data).thenReturn(data)
      }

  private fun snapshot(
      activity: Activity?,
      data: Map<String, Any?>? = activity?.toFirestoreData(),
  ): DocumentSnapshot =
      mock(DocumentSnapshot::class.java).also {
        `when`(it.exists()).thenReturn(activity != null)
        `when`(it.id).thenReturn(activity?.uid.orEmpty())
        `when`(it.data).thenReturn(data)
        `when`(it.reference).thenReturn(document)
      }

  private fun querySnapshot(documents: List<DocumentSnapshot>): QuerySnapshot =
      mock(QuerySnapshot::class.java).also {
        val metadata = mock(SnapshotMetadata::class.java)
        `when`(it.documents).thenReturn(documents)
        `when`(it.isEmpty).thenReturn(documents.isEmpty())
        `when`(it.metadata).thenReturn(metadata)
      }

  private fun querySnapshotOf(activities: List<Activity>): QuerySnapshot =
      querySnapshot(activities.map { snapshot(it) })

  @Suppress("UNCHECKED_CAST")
  private fun <T> successfulTask(value: T): Task<T> =
      (mock(Task::class.java) as Task<T>).also {
        `when`(it.isComplete).thenReturn(true)
        `when`(it.result).thenReturn(value)
      }

  @Suppress("UNCHECKED_CAST")
  private fun <T> failedTask(error: Exception): Task<T> =
      (mock(Task::class.java) as Task<T>).also {
        `when`(it.isComplete).thenReturn(true)
        `when`(it.exception).thenReturn(error)
      }
}
