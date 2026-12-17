// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import com.swent.roamigo.FirebaseEmulators
import com.swent.roamigo.FirebaseEmulators.FIRESTORE_PORT
import com.swent.roamigo.FirebaseEmulators.HOST
import com.swent.roamigo.FirebaseEmulators.PROJECT_ID
import com.swent.roamigo.FirebaseEmulators.updateAsAdmin
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.toDomainInstant
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.MAX_LOCATION_NAME_LENGTH
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.TripRepositoryFirestore
import com.swent.roamigo.model.trip.toFirestoreData
import com.swent.roamigo.model.trip.toNewFirestoreData
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.trip.voting.toFirestoreData as toVoteFirestoreData
import com.swent.roamigo.model.trip.voting.toNewFirestoreData as toNewVoteFirestoreData
import com.swent.roamigo.serverVotes
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs [ActivityRepositoryFirestore] against the Auth and Firestore emulators, so that the rules of
 * `firestore.rules` are enforced on every read and write.
 *
 * Requires `firebase emulators:exec --only auth,firestore --project demo-roamigo`.
 */
@RunWith(AndroidJUnit4::class)
class ActivityRepositoryFirestoreEmulatorTest {

  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
  private val apps = mutableListOf<FirebaseApp>()
  private val tripId = "trip-${UUID.randomUUID()}"

  private val draft =
      ActivityDraft(
          name = "Visit EPFL",
          description = "Rolex Learning Center",
          location = TripLocation(46.5197, 6.5668, "EPFL", "CH"),
          startTime = Instant.ofEpochSecond(1_900_000_000),
          endTime = Instant.ofEpochSecond(1_900_003_600),
      )

  private lateinit var alice: User
  private lateinit var bob: User

  @Before
  fun setUp() =
      runBlocking<Unit> {
        alice = signInUser()
        bob = signInUser()
        // Alice owns the trip. Bob is not a member until a test adds him.
        alice.tripRepository.createTrip(tripId, tripDraft())
      }

  @After
  fun tearDown() {
    apps.forEach { it.delete() }
    clearFirestore()
  }

  @Test
  fun memberCreatesActivityAndReadsItBack() = runBlocking {
    val created = alice.repository.createActivity(tripId, "activity-1", draft)

    assertEquals(ActivityType.ACCEPTED, created.activityType)
    assertEquals(alice.userId, created.createdByUserId)
    assertEquals(listOf(created), alice.tripRepository.getActivitiesForTrip(tripId))
    assertEquals(
        listOf(created),
        withTimeout(10_000) {
          alice.repository.observeActivities(tripId).first { it.isNotEmpty() }
        },
    )
  }

  @Test
  fun membersCanCreateSuggestionsAndObserveThemAlongsideItineraryActivities() = runBlocking {
    addBobToTrip()
    val itinerary = alice.repository.createActivity(tripId, "itinerary", draft)
    val observed = async {
      withTimeout(10_000) { bob.repository.observeActivities(tripId).first { it.size == 3 } }
    }

    val (unscheduled, unscheduledVote) =
        alice.repository.createSuggestionWithVote(
            tripId,
            "unscheduled",
            draft.copy(description = null, startTime = null, endTime = null),
            alice.userId,
        )
    val (scheduled, scheduledVote) =
        bob.repository.createSuggestionWithVote(tripId, "scheduled", draft, bob.userId)

    assertEquals(ActivityType.SUGGESTION, unscheduled.activityType)
    assertEquals(alice.userId, unscheduled.createdByUserId)
    assertNull(unscheduled.startTime)
    assertNull(unscheduled.endTime)
    assertEquals(ActivityType.SUGGESTION, scheduled.activityType)
    assertEquals(bob.userId, scheduled.createdByUserId)
    assertEquals(draft.startTime?.epochSecond, scheduled.startTime?.seconds)
    assertEquals(draft.endTime?.epochSecond, scheduled.endTime?.seconds)
    assertEquals(unscheduled.creationTime, unscheduledVote.creationTime)
    assertEquals(scheduled.creationTime, scheduledVote.creationTime)
    val expected = setOf(itinerary, unscheduled, scheduled)
    val voting = VoteRepositoryFirestore(alice.db)
    assertEquals(unscheduledVote, voting.getVote(tripId, unscheduled.linkedVoteId!!))
    assertEquals(
        scheduledVote,
        withTimeout(10_000) {
          voting.observeVote(tripId, scheduled.linkedVoteId!!).first { it != null }
        },
    )
    assertEquals(expected, observed.await().toSet())
    assertEquals(expected, alice.tripRepository.getActivitiesForTrip(tripId).toSet())
  }

  @Test
  fun concurrentSuggestionAttemptsAndChangedDraftRetriesReturnOneStoredPair() = runBlocking {
    val results =
        withTimeout(30_000) {
          val start = CompletableDeferred<Unit>()
          val contenders =
              List(4) { index ->
                async(Dispatchers.Default) {
                  start.await()
                  alice.repository.createSuggestionWithVote(
                      tripId,
                      "suggestion",
                      draft.copy(name = "Place $index"),
                      alice.userId,
                  )
                }
              }
          start.complete(Unit)
          contenders.awaitAll()
        }
    val first = results.first()

    assertEquals(List(4) { first }, results)
    assertEquals(first.activity.linkedVoteId, first.vote.uid)
    assertEquals(first.activity.uid, first.vote.suggestionId)
    assertEquals(
        first,
        alice.repository.createSuggestionWithVote(
            tripId,
            "suggestion",
            draft.copy(name = "Changed"),
            alice.userId,
        ),
    )
    val trip = alice.db.collection("trips").document(tripId)
    assertEquals(
        listOf(first.activity.uid),
        trip.collection("activities").get(Source.SERVER).await().documents.map { it.id },
    )
    assertEquals(
        listOf(first.vote.uid),
        trip.collection("votes").get(Source.SERVER).await().documents.map { it.id },
    )
    assertEquals(listOf(first.activity), alice.tripRepository.getActivitiesForTrip(tripId))
    assertEquals(listOf(first.vote), VoteRepositoryFirestore(alice.db).serverVotes(tripId))
  }

  @Test
  fun anotherMemberCannotReuseAnExistingSuggestionId() = runBlocking {
    val (original) =
        alice.repository.createSuggestionWithVote(tripId, "suggestion", draft, alice.userId)
    addBobToTrip()

    val error = runCatching {
      bob.repository.createSuggestionWithVote(
          tripId,
          original.uid,
          draft.copy(name = "Other"),
          bob.userId,
      )
    }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    val stored = bob.tripRepository.getActivitiesForTrip(tripId).single()
    assertEquals(alice.userId, stored.createdByUserId)
    assertEquals(original, stored)
  }

  @Test
  fun createActivityCannotReuseASuggestionId() = runBlocking {
    val (original) =
        alice.repository.createSuggestionWithVote(tripId, "suggestion", draft, alice.userId)

    val error = runCatching { alice.repository.createActivity(tripId, original.uid, draft) }

    val conflict = error.exceptionOrNull() as ActivityCreationException.TypeConflict
    assertEquals(ActivityType.ACCEPTED, conflict.requested)
    assertEquals(ActivityType.SUGGESTION, conflict.existing)
    assertEquals(listOf(original), alice.tripRepository.getActivitiesForTrip(tripId))
  }

  @Test
  fun createSuggestionCannotReuseAnAcceptedActivityId() = runBlocking {
    val original = alice.repository.createActivity(tripId, "activity", draft)

    val error = runCatching {
      alice.repository.createSuggestionWithVote(tripId, original.uid, draft, alice.userId)
    }

    val conflict = error.exceptionOrNull() as ActivityCreationException.TypeConflict
    assertEquals(ActivityType.SUGGESTION, conflict.requested)
    assertEquals(ActivityType.ACCEPTED, conflict.existing)
    assertEquals(listOf(original), alice.tripRepository.getActivitiesForTrip(tripId))
  }

  @Test
  fun rawSuggestionWritesAndReadsRequireAuthenticationAndMembership() = runBlocking {
    val proposal = activityData(alice, ActivityType.SUGGESTION)
    val stored = activityDocument(alice, "suggestion")
    assertPermissionDenied { stored.set(proposal).await() }
    alice.repository.createSuggestionWithVote(tripId, stored.id, draft, alice.userId)

    // Use a separate, signed-out client whose cache and auth have never seen the trip.
    val signedOutDb = FirebaseEmulators.firestore(newApp())
    val collection = signedOutDb.collection("trips").document(tripId).collection("activities")
    assertPermissionDenied { collection.document("new").set(proposal).await() }
    assertPermissionDenied { collection.document(stored.id).get(Source.SERVER).await() }
    assertPermissionDenied {
      activityDocument(bob, "new").set(activityData(bob, ActivityType.SUGGESTION)).await()
    }
    assertPermissionDenied { activityDocument(bob, stored.id).get(Source.SERVER).await() }
    assertPermissionDenied {
      withTimeout(10_000) { bob.repository.observeActivities(tripId).first() }
    }
  }

  @Test
  fun outsiderCannotReadAnotherMembersLiveOrClosedBallots() = runBlocking {
    val (_, vote) =
        alice.repository.createSuggestionWithVote(tripId, "proposal", draft, alice.userId)
    val owner = VoteRepositoryFirestore(alice.db)
    owner.submitBallot(tripId, vote.uid, VoteBallot(alice.userId, "YES", Timestamp.now()))
    val outsider = VoteRepositoryFirestore(bob.db)
    assertPermissionDenied {
      withTimeout(10_000) {
        outsider.observeBallotSnapshots(tripId, vote.uid).first {
          it.source == VoteSnapshotSource.SERVER_CONFIRMED
        }
      }
    }
    owner.closeVote(tripId, vote.uid)
    assertPermissionDenied {
      withTimeout(10_000) {
        outsider.observeFinalBallotSnapshots(tripId, vote.uid).first {
          it.source == VoteSnapshotSource.SERVER_CONFIRMED
        }
      }
    }
  }

  @Test
  fun linkedVoteSupportsBallotsClosingAndAnInvalidDraftRetry() = runBlocking {
    addBobToTrip()
    val (suggestion, vote) =
        alice.repository.createSuggestionWithVote(tripId, "proposal", draft, alice.userId)
    val voting = VoteRepositoryFirestore(alice.db)
    val ballot = VoteBallot(bob.userId, "YES", Timestamp(1_900_000_000, 0))
    VoteRepositoryFirestore(bob.db).submitBallot(tripId, vote.uid, ballot)
    withTimeout(10_000) {
      assertEquals(
          setOf(alice.userId, bob.userId),
          voting.observeConfirmedMemberIds(tripId).first { it != null },
      )
      val live =
          voting.observeBallotSnapshots(tripId, vote.uid).first {
            it.source == VoteSnapshotSource.SERVER_CONFIRMED
          }
      assertEquals(listOf(ballot), live.ballots)
    }
    voting.closeVote(tripId, vote.uid)
    assertEquals(
        listOf(ballot),
        withTimeout(10_000) {
          voting
              .observeFinalBallotSnapshots(tripId, vote.uid)
              .first { it.source == VoteSnapshotSource.SERVER_CONFIRMED }
              .ballots
        },
    )
    assertEquals(
        SuggestionWithVote(suggestion, vote.copy(status = VoteStatus.CLOSED)),
        alice.repository.createSuggestionWithVote(
            tripId,
            suggestion.uid,
            draft.copy(name = " "),
            alice.userId,
        ),
    )
  }

  @Test
  fun mismatchedExpectedAuthorCannotStoreEitherDocument() = runBlocking {
    addBobToTrip()
    val failure = runCatching {
      bob.repository.createSuggestionWithVote(tripId, "proposal", draft, alice.userId)
    }
        .exceptionOrNull()

    assertTrue(failure is ActivityCreationException.PermissionDenied)
    assertTrue(alice.tripRepository.getActivitiesForTrip(tripId).isEmpty())
    assertTrue(VoteRepositoryFirestore(alice.db).serverVotes(tripId).isEmpty())
  }

  @Test
  fun nonMemberCannotCreatePairAndNeitherDocumentIsStored() = runBlocking {
    val error = runCatching {
      bob.repository.createSuggestionWithVote(tripId, "proposal", draft, bob.userId)
    }
    assertTrue(error.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    assertTrue(alice.tripRepository.getActivitiesForTrip(tripId).isEmpty())
    assertTrue(VoteRepositoryFirestore(alice.db).serverVotes(tripId).isEmpty())
  }

  @Test
  fun suggestionsCannotBeUpdatedOrDeleted() = runBlocking {
    val document = activityDocument(alice)
    val (suggestion) =
        alice.repository.createSuggestionWithVote(tripId, document.id, draft, alice.userId)
    val fields = suggestion.toFirestoreData()

    assertPermissionDenied { document.update("name", "Changed").await() }
    assertPermissionDenied { document.delete().await() }
    assertPermissionDenied { document.set(fields).await() }
    assertEquals(fields, document.get(Source.SERVER).await().data)
  }

  @Test
  fun activityWithoutOptionalFieldsAndCountryCodeIsStored() = runBlocking {
    val minimal =
        draft.copy(
            description = null,
            endTime = null,
            location = draft.location.copy(countryCode = null),
        )

    val created = alice.repository.createActivity(tripId, "activity-1", minimal)

    assertEquals(listOf(created), alice.tripRepository.getActivitiesForTrip(tripId))
  }

  @Test
  fun retryingWithTheSameIdKeepsTheFirstActivity() = runBlocking {
    val first = alice.repository.createActivity(tripId, "activity-1", draft)
    val second = alice.repository.createActivity(tripId, "activity-1", draft.copy(name = "Other"))

    assertEquals(first, second)
    assertEquals(1, alice.tripRepository.getActivitiesForTrip(tripId).size)
  }

  @Test
  fun anotherMemberCannotTakeOverAnExistingId() = runBlocking {
    addBobToTrip()
    alice.repository.createActivity(tripId, "activity-1", draft)

    val error = runCatching { bob.repository.createActivity(tripId, "activity-1", draft) }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    assertEquals(
        alice.userId,
        alice.tripRepository.getActivitiesForTrip(tripId).single().createdByUserId,
    )
  }

  @Test
  fun otherMemberCanCreateAndSeeEachOthersActivities() = runBlocking {
    addBobToTrip()
    alice.repository.createActivity(tripId, "by-alice", draft)
    bob.repository.createActivity(tripId, "by-bob", draft)

    assertEquals(
        setOf("by-alice", "by-bob"),
        alice.tripRepository.getActivitiesForTrip(tripId).map { it.uid }.toSet(),
    )
  }

  @Test
  fun nonMemberCannotCreateReadOrObserveActivities() = runBlocking {
    alice.repository.createActivity(tripId, "activity-1", draft)

    val error = runCatching { bob.repository.createActivity(tripId, "activity-2", draft) }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    assertPermissionDenied { bob.tripRepository.getActivitiesForTrip(tripId) }
    assertPermissionDenied {
      withTimeout(10_000) { bob.repository.observeActivities(tripId).first() }
    }
  }

  @Test
  fun signedOutRepositoryCannotCreate() = runBlocking {
    val signedOut = ActivityRepositoryFirestore(alice.db) { null }

    val error = runCatching { signedOut.createActivity(tripId, "activity-1", draft) }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.NotAuthenticated)
  }

  @Test
  fun rulesRejectUnknownTypesAuthorImpersonationAndInvalidFieldSets() = runBlocking {
    val data = activityData(alice, ActivityType.SUGGESTION)
    val invalid =
        listOf(
            data + ("activityType" to 42),
            data + ("activityType" to "OTHER"),
            data + ("createdByUserId" to bob.userId),
            data + ("extra" to true),
            data - "creationTime",
            data - "startTime",
            data - "endTime",
        )

    invalid.forEach { fields ->
      assertPermissionDenied { activityDocument(alice).set(fields).await() }
    }
  }

  @Test
  fun rulesRejectMalformedFields() = runBlocking {
    val data = activityData(alice)
    val invalid =
        listOf(
            data + ("name" to " "),
            data + ("name" to 42),
            data + ("name" to "a".repeat(MAX_ACTIVITY_NAME_LENGTH + 1)),
            data + ("description" to "a".repeat(MAX_ACTIVITY_DESCRIPTION_LENGTH + 1)),
            data + ("description" to 42),
            data + ("startTime" to "tomorrow"),
            data +
                ("endTime" to
                    Timestamp(data.getValue("startTime").let { (it as Timestamp).seconds - 1 }, 0)),
            data + ("endTime" to "later"),
            data + ("creationTime" to 1),
            // Only the server may set the creation time, whatever the device clock says.
            data + ("creationTime" to Timestamp.now()),
            data + ("creationTime" to Timestamp(1, 0)),
            // isValidDestination relies on keys() and trim() failing for these two.
            data + ("location" to "EPFL"),
            data + ("location" to locationData(" ") + ("name" to 42)),
            data + ("location" to mapOf("name" to "EPFL", "latitude" to 91.0, "longitude" to 0.0)),
            data + ("location" to locationData(" ")),
            data + ("location" to mapOf("name" to "EPFL", "latitude" to 0.0)),
            data + ("location" to locationData("a".repeat(MAX_LOCATION_NAME_LENGTH + 1))),
        )

    ActivityType.entries.forEach { type ->
      invalid.forEach { fields ->
        assertPermissionDenied {
          activityDocument(alice).set(fields + ("activityType" to type.name)).await()
        }
      }
    }
  }

  @Test
  fun rulesRejectSuggestionsWithEndButNoStart() = runBlocking {
    val invalid = activityData(alice, ActivityType.SUGGESTION) + ("startTime" to null)

    assertPermissionDenied { activityDocument(alice).set(invalid).await() }
  }

  @Test
  fun rulesRejectAcceptedActivitiesWithoutStartTime() = runBlocking {
    val data = activityData(alice)
    val invalid =
        listOf(
            data + mapOf("startTime" to null, "endTime" to null),
            data + ("startTime" to null),
            data - "startTime",
        )

    invalid.forEach { fields ->
      assertPermissionDenied { activityDocument(alice).set(fields).await() }
    }
  }

  @Test
  fun rulesAcceptEqualStartAndEndAndNullOptionalFields() =
      runBlocking<Unit> {
        val start = Timestamp(1_900_000_000, 0)

        activityDocument(alice, "same-time")
            .set(activityData(alice) + ("startTime" to start) + ("endTime" to start))
            .await()
        activityDocument(alice, "no-end")
            .set(activityData(alice) + ("endTime" to null) + ("description" to null))
            .await()
      }

  @Test
  fun rulesAcceptNameAndDescriptionAtTheirMaximumLength() =
      runBlocking<Unit> {
        activityDocument(alice, "longest")
            .set(
                activityData(alice) +
                    ("name" to "a".repeat(MAX_ACTIVITY_NAME_LENGTH)) +
                    ("description" to "a".repeat(MAX_ACTIVITY_DESCRIPTION_LENGTH)) +
                    ("location" to locationData("a".repeat(MAX_LOCATION_NAME_LENGTH)))
            )
            .await()
      }

  @Test
  fun suggestionPairWithAClientCreationTimeIsDenied() = runBlocking {
    val pair = draft.newSuggestionPair(tripId, "suggestion", "suggestion-suggestion", alice.userId)
    val activity = activityDocument(alice, "suggestion")
    val vote =
        alice.db.collection("trips").document(tripId).collection("votes").document(pair.vote.uid)
    // The linked vote must share the activity's time, and both must be the server's.
    val clientTimes =
        listOf(
            pair.activity.toFirestoreData() to pair.vote.toVoteFirestoreData(),
            pair.activity.toNewFirestoreData() to pair.vote.toVoteFirestoreData(),
            pair.activity.toFirestoreData() to pair.vote.toNewVoteFirestoreData(),
        )

    clientTimes.forEach { (activityData, voteData) ->
      assertPermissionDenied {
        alice.db.batch().set(activity, activityData).set(vote, voteData).commit().await()
      }
    }
    alice.db
        .batch()
        .set(activity, pair.activity.toNewFirestoreData())
        .set(vote, pair.vote.toNewVoteFirestoreData())
        .commit()
        .await()
    val stored =
        alice.repository.createSuggestionWithVote(tripId, "suggestion", draft, alice.userId)
    assertEquals(stored.activity.creationTime, stored.vote.creationTime)
  }

  @Test
  fun anActivityWhoseLocationNamePredatesTheLimitStaysEditable() = runBlocking {
    val original = alice.repository.createActivity(tripId, "legacy", draft)
    val longName = "a".repeat(MAX_LOCATION_NAME_LENGTH + 1)
    // Earlier rules accepted any length, so the stored name is written as the backend.
    val name = JSONObject().put("name", JSONObject().put("stringValue", longName))
    updateAsAdmin(
        "trips/$tripId/activities/${original.uid}",
        JSONObject()
            .put("location", JSONObject().put("mapValue", JSONObject().put("fields", name))),
        listOf("location.name"),
    )
    val legacy = requireNotNull(alice.repository.getAcceptedActivity(tripId, original.uid))
    assertEquals(longName, legacy.location.name)

    val renamed = draft.copy(name = "Renamed", location = legacy.location)
    assertEquals(
        legacy.copy(name = "Renamed"),
        alice.repository.updateActivity(tripId, original.uid, renamed),
    )
    assertPermissionDenied {
      activityDocument(alice, original.uid).update("location.name", longName + "b").await()
    }
  }

  @Test
  fun anotherMemberEditsAnActivityAndObserversSeeTheChange() = runBlocking {
    addBobToTrip()
    val original = alice.repository.createActivity(tripId, "activity-1", draft)
    val observed = async {
      withTimeout(10_000) {
        alice.repository.observeActivities(tripId).first { it.singleOrNull()?.name == "Lunch" }
      }
    }

    val updated =
        bob.repository.updateActivity(
            tripId,
            original.uid,
            draft.copy(name = "Lunch", description = null, endTime = null),
        )

    assertEquals(original.copy(name = "Lunch", description = null, endTime = null), updated)
    assertEquals(listOf(updated), observed.await())
    assertEquals(listOf(updated), alice.tripRepository.getActivitiesForTrip(tripId))
  }

  @Test
  fun concurrentEditsKeepTheDetailsOfOneWholeEdit() = runBlocking {
    addBobToTrip()
    val original = alice.repository.createActivity(tripId, "activity-1", draft)
    // Each editor changes every detail to its own value, so a partly saved edit cannot match.
    val editors = listOf(alice, bob)
    val edits = editors.mapIndexed { index, user ->
      val shift = (index + 1) * EDIT_SHIFT_SECONDS
      val start = draft.startTime!!.plusSeconds(shift)
      draft.copy(
          name = "Edit by ${user.userId}",
          description = "Moved by $shift s",
          location =
              draft.location.copy(
                  name = "Place $index",
                  latitude = draft.location.latitude + (index + 1) * EDIT_SHIFT_DEGREES,
              ),
          startTime = start,
          endTime = start.plusSeconds(shift),
      )
    }
    // Written out field by field, so the expectation does not reuse the code under test.
    val expected = edits.map { edit ->
      original.copy(
          name = edit.name,
          description = edit.description,
          location = edit.location,
          startTime = Timestamp(edit.startTime!!.epochSecond, 0),
          endTime = Timestamp(edit.endTime!!.epochSecond, 0),
      )
    }

    raceMembers { user ->
      user.repository.updateActivity(tripId, original.uid, edits[editors.indexOf(user)])
    }

    val stored = alice.tripRepository.getActivitiesForTrip(tripId).single()
    assertTrue(stored.toString(), stored in expected)
  }

  @Test
  fun concurrentPatchesOfDifferentFieldsAreKeptAndAReplayedOperationIsAppliedOnce() = runBlocking {
    addBobToTrip()
    val original = alice.repository.createActivity(tripId, "activity-1", draft)
    val renamed = draft.copy(name = "Renamed")

    raceMembers { user ->
      if (user == alice) {
        user.repository.updateActivity(tripId, original.uid, renamed, draft, "alice-edit")
      } else {
        user.repository.updateActivity(
            tripId,
            original.uid,
            draft.copy(description = "Moved"),
            draft,
        )
      }
    }
    val merged = alice.tripRepository.getActivitiesForTrip(tripId).single()
    assertEquals("Renamed", merged.name)
    assertEquals("Moved", merged.description)
    val marker =
        alice.db
            .collection("trips")
            .document(tripId)
            .collection("activityChanges")
            .document("alice-edit")
            .get(Source.SERVER)
            .await()
    val createdAt = marker.getTimestamp("createdAt")!!.toDomainInstant()
    val expiresAt = marker.getTimestamp("expiresAt")!!.toDomainInstant()
    // The emulator and the device share a clock, so the expiry is the retention after creation.
    val clockGap = Duration.between(createdAt, expiresAt).minus(ACTIVITY_CHANGE_RETENTION).abs()
    assertTrue(clockGap.toString(), clockGap < Duration.ofMinutes(1))

    // The same field: the last committed edit wins, and a replay of the first edit changes nothing.
    bob.repository.updateActivity(tripId, original.uid, draft.copy(name = "Bob's"), renamed)
    alice.repository.updateActivity(tripId, original.uid, renamed, draft, "alice-edit")
    assertEquals("Bob's", alice.tripRepository.getActivitiesForTrip(tripId).single().name)
  }

  @Test
  fun anEditWhoseMergeWithAnotherMembersEditEndsBeforeItStartsWritesNothing() = runBlocking {
    addBobToTrip()
    val original = alice.repository.createActivity(tripId, "activity-1", draft)
    // Bob moves the activity two hours later while Alice is editing the version she opened.
    val moved =
        bob.repository.updateActivity(
            tripId,
            original.uid,
            draft.copy(
                startTime = Instant.ofEpochSecond(1_900_007_200),
                endTime = Instant.ofEpochSecond(1_900_010_800),
            ),
            draft,
        )

    val failed = runCatching {
      alice.repository.updateActivity(
          tripId,
          original.uid,
          draft.copy(endTime = Instant.ofEpochSecond(1_900_005_400)),
          draft,
          "alice-edit",
      )
    }

    val error = failed.exceptionOrNull()
    assertTrue(error.toString(), error is ActivityChangeException.Validation)
    assertEquals(moved, alice.tripRepository.getActivitiesForTrip(tripId).single())
    val marker =
        alice.db
            .collection("trips")
            .document(tripId)
            .collection("activityChanges")
            .document("alice-edit")
            .get(Source.SERVER)
            .await()
    assertTrue(!marker.exists())
  }

  @Test
  fun anotherMemberRemovesAnActivityAndTheSuggestionsStay() = runBlocking {
    addBobToTrip()
    alice.repository.createActivity(tripId, "activity-1", draft)
    val (suggestion) =
        alice.repository.createSuggestionWithVote(tripId, "suggestion", draft, alice.userId)

    bob.repository.deleteActivity(tripId, "activity-1")
    bob.repository.deleteActivity(tripId, "activity-1")
    val error = runCatching { bob.repository.deleteActivity(tripId, suggestion.uid) }

    assertTrue(error.exceptionOrNull() is ActivityChangeException.NotAccepted)
    assertEquals(listOf(suggestion), alice.tripRepository.getActivitiesForTrip(tripId))
  }

  @Test
  fun membersReadOneAcceptedActivityAndNonMembersAreDenied() = runBlocking {
    addBobToTrip()
    val accepted = alice.repository.createActivity(tripId, "activity-1", draft)
    val (suggestion) =
        alice.repository.createSuggestionWithVote(tripId, "suggestion", draft, alice.userId)

    assertEquals(accepted, bob.repository.getAcceptedActivity(tripId, accepted.uid))
    assertNull(bob.repository.getAcceptedActivity(tripId, suggestion.uid))
    assertNull(bob.repository.getAcceptedActivity(tripId, "missing"))

    val outsider = signInUser()
    val denied = runCatching { outsider.repository.getAcceptedActivity(tripId, accepted.uid) }
    assertTrue(
        denied.toString(),
        denied.exceptionOrNull() is ActivityChangeException.PermissionDenied,
    )
  }

  @Test
  fun editingARemovedActivityDoesNotRecreateIt() = runBlocking {
    alice.repository.createActivity(tripId, "activity-1", draft)
    alice.repository.deleteActivity(tripId, "activity-1")

    val error = runCatching { alice.repository.updateActivity(tripId, "activity-1", draft) }
    val patch = runCatching {
      alice.repository.updateActivity(
          tripId,
          "activity-1",
          draft.copy(name = "Late"),
          draft,
          "late-edit",
      )
    }

    assertTrue(error.exceptionOrNull() is ActivityChangeException.NotFound)
    assertTrue(patch.exceptionOrNull() is ActivityChangeException.NotFound)
    assertTrue(alice.tripRepository.getActivitiesForTrip(tripId).isEmpty())
  }

  @Test
  fun concurrentRemovalsBothSucceed() = runBlocking {
    addBobToTrip()
    val original = alice.repository.createActivity(tripId, "activity-1", draft)

    raceMembers { user -> user.repository.deleteActivity(tripId, original.uid) }

    assertTrue(alice.tripRepository.getActivitiesForTrip(tripId).isEmpty())
  }

  @Test
  fun anEditRacingARemovalEitherSavesFirstOrReportsTheRemoval() = runBlocking {
    // The race does not interleave the same way on every run. The stale commit itself is covered
    // deterministically by aStaleEditCommittedAfterARemovalIsDeniedWithoutRetry, and the recovery
    // read by the update_…AfterADenial tests of ActivityRepositoryFirestoreTest.
    addBobToTrip()
    val original = alice.repository.createActivity(tripId, "activity-1", draft)

    val outcomes = raceMembers { user ->
      runCatching {
        if (user == alice) alice.repository.deleteActivity(tripId, original.uid)
        else bob.repository.updateActivity(tripId, original.uid, draft.copy(name = "Late"))
      }
    }

    assertTrue(outcomes.first().isSuccess)
    val edit = outcomes.last().exceptionOrNull()
    assertTrue(edit.toString(), edit == null || edit is ActivityChangeException.NotFound)
    assertTrue(alice.tripRepository.getActivitiesForTrip(tripId).isEmpty())
  }

  @Test
  fun aStaleRemovalCommittedAfterAnotherRemovalSucceeds() = runBlocking {
    addBobToTrip()
    val original = alice.repository.createActivity(tripId, "activity-1", draft)
    val document = activityDocument(alice, original.uid)

    // Bob removes the activity between Alice's read and her commit, so her commit is stale.
    commitAfterConcurrentRemoval(alice, bob, original.uid) { transaction, exists ->
      if (exists) transaction.delete(document)
    }

    assertTrue(alice.tripRepository.getActivitiesForTrip(tripId).isEmpty())
  }

  @Test
  fun aStaleEditCommittedAfterARemovalIsDeniedWithoutRetry() = runBlocking {
    addBobToTrip()
    val original = alice.repository.createActivity(tripId, "activity-1", draft)
    val document = activityDocument(bob, original.uid)
    val edited = original.copy(name = "Late").toFirestoreData()

    // The rules see the stale write as a creation by Bob, so the SDK gets a denial instead of a
    // retryable conflict. updateActivity reads the server again to report NotFound instead.
    val attempts = mutableListOf<Boolean>()
    val error = runCatching {
      commitAfterConcurrentRemoval(bob, alice, original.uid) { transaction, exists ->
        attempts += exists
        if (exists) transaction.set(document, edited)
      }
    }
        .exceptionOrNull()

    assertTrue(
        error.toString(),
        error is FirebaseFirestoreException &&
            error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED,
    )
    assertEquals(listOf(true), attempts)
    assertTrue(alice.tripRepository.getActivitiesForTrip(tripId).isEmpty())
  }

  @Test
  fun nonMemberCannotEditOrRemoveActivities() = runBlocking {
    val original = alice.repository.createActivity(tripId, "activity-1", draft)

    val edit = runCatching {
      bob.repository.updateActivity(tripId, original.uid, draft.copy(name = "Other"))
    }
    val removal = runCatching { bob.repository.deleteActivity(tripId, original.uid) }

    assertTrue(edit.exceptionOrNull() is ActivityChangeException.PermissionDenied)
    assertTrue(removal.exceptionOrNull() is ActivityChangeException.PermissionDenied)
    // Direct writes reach the update and delete rules even though the read rule denies first.
    assertPermissionDenied {
      activityDocument(bob, original.uid).update("name", "Unauthorized edit").await()
    }
    assertPermissionDenied { activityDocument(bob, original.uid).delete().await() }
    assertEquals(listOf(original), alice.tripRepository.getActivitiesForTrip(tripId))
  }

  @Test
  fun rulesRejectEditsOfMetadataTypeFieldSetOrSchedule() = runBlocking {
    addBobToTrip()
    val original = alice.repository.createActivity(tripId, "activity", draft)
    val document = activityDocument(bob, original.uid)
    val data = original.toFirestoreData()
    val start = original.startTime!!
    val invalid =
        listOf(
            data + ("activityType" to ActivityType.SUGGESTION.name) + ("linkedVoteId" to "vote"),
            data + ("activityType" to ActivityType.SUGGESTION.name),
            data + ("createdByUserId" to bob.userId),
            data + ("creationTime" to Timestamp(1, 0)),
            data + ("extra" to true),
            data - "description",
            data + mapOf("startTime" to null, "endTime" to null),
            data + ("endTime" to Timestamp(start.seconds - 1, 0)),
            data + ("name" to " "),
            data + ("location" to mapOf("name" to "EPFL", "latitude" to 91.0, "longitude" to 0.0)),
        )

    invalid.forEach { fields -> assertPermissionDenied { document.set(fields).await() } }
    assertPermissionDenied { document.update("startTime", null).await() }
    assertEquals(data, document.get(Source.SERVER).await().data)
  }

  /** Runs [action] for Alice and Bob at the same time and returns their results in that order. */
  private suspend fun <T> raceMembers(action: suspend (User) -> T): List<T> =
      withTimeout(30_000) {
        val start = CompletableDeferred<Unit>()
        val racers =
            listOf(alice, bob).map { user ->
              async(Dispatchers.Default) {
                start.await()
                action(user)
              }
            }
        start.complete(Unit)
        racers.awaitAll()
      }

  /**
   * Runs [write] in a transaction of [writer] after reading the activity [activityId], while
   * [remover] deletes that activity between the read and the commit of the first attempt. [write]
   * receives whether the activity existed when this attempt read it.
   */
  private suspend fun commitAfterConcurrentRemoval(
      writer: User,
      remover: User,
      activityId: String,
      write: (Transaction, Boolean) -> Unit,
  ) {
    val document = activityDocument(writer, activityId)
    val removal = activityDocument(remover, activityId)
    var removed = false
    writer.db
        .runTransaction { transaction ->
          val exists = transaction.get(document).exists()
          // The transaction function runs on a background thread, so it can wait for the removal.
          if (!removed) {
            Tasks.await(removal.delete(), REMOVAL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            removed = true
          }
          write(transaction, exists)
        }
        .await()
  }

  private class User(
      val userId: String,
      val db: FirebaseFirestore,
      val tripRepository: TripRepositoryFirestore,
      val repository: ActivityRepositoryFirestore,
  )

  private fun newApp(): FirebaseApp =
      FirebaseEmulators.newApp(context, "activity-test-${UUID.randomUUID()}").also { apps += it }

  private suspend fun signInUser(): User {
    val app = newApp()
    val auth = FirebaseEmulators.auth(app)
    val db = FirebaseEmulators.firestore(app)
    val userId = auth.signInAnonymously().await().user!!.uid
    val currentUserId = { auth.currentUser?.uid }
    return User(
        userId,
        db,
        TripRepositoryFirestore(db, currentUserId = currentUserId),
        ActivityRepositoryFirestore(db, currentUserId = currentUserId),
    )
  }

  private fun tripDraft() =
      TripDraft(
          name = "Swiss trip",
          destinations = listOf(TripLocation(46.5197, 6.6323, "Lausanne")),
          startDate = Instant.ofEpochSecond(1_900_000_000),
          endDate = Instant.ofEpochSecond(1_900_300_000),
          flexibleDates = false,
          travelMode = TravelMode.GROUP,
          travelerCount = 2,
      )

  private fun activityDocument(user: User, id: String = "activity"): DocumentReference =
      user.db.collection("trips").document(tripId).collection("activities").document(id)

  // Bypasses the repository and its Kotlin validation, so only the rules decide.
  private fun activityData(
      author: User,
      type: ActivityType = ActivityType.ACCEPTED,
  ): Map<String, Any?> =
      draft
          .toActivity("activity", tripId, author.userId, Timestamp.now(), type)
          .toNewFirestoreData()

  /** A raw location map, for names that a valid draft cannot hold. */
  private fun locationData(name: String): Map<String, Any?> =
      mapOf("name" to name, "latitude" to 0.0, "longitude" to 0.0)

  private fun addBobToTrip() {
    val members =
        JSONArray(listOf(alice.userId, bob.userId).map { JSONObject().put("stringValue", it) })
    val fields =
        JSONObject()
            .put("memberIds", JSONObject().put("arrayValue", JSONObject().put("values", members)))
    // Emulator-only fixture; client rules still forbid membership changes.
    updateAsAdmin("trips/$tripId", fields, listOf("memberIds"))
  }

  private suspend fun assertPermissionDenied(block: suspend () -> Unit) {
    val error = runCatching { block() }.exceptionOrNull()
    assertTrue(
        error.toString(),
        error is FirebaseFirestoreException &&
            error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED,
    )
  }

  // Right after a transaction whose commit the rules denied, the emulator can briefly answer a
  // clear with HTTP 500, so clearing is retried for a few seconds.
  private fun clearFirestore() {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(CLEAR_TIMEOUT_SECONDS)
    while (true) {
      val status = deleteAllDocuments()
      if (status == HttpURLConnection.HTTP_OK) return
      check(status == HttpURLConnection.HTTP_INTERNAL_ERROR && System.nanoTime() < deadline) {
        "Clearing Firestore failed with HTTP $status"
      }
      Thread.sleep(CLEAR_RETRY_DELAY_MILLIS)
    }
  }

  private fun deleteAllDocuments(): Int {
    val url =
        URL(
            "http://$HOST:$FIRESTORE_PORT/emulator/v1/projects/$PROJECT_ID" +
                "/databases/(default)/documents"
        )
    val connection = url.openConnection() as HttpURLConnection
    return try {
      connection.connectTimeout = HTTP_TIMEOUT_MILLIS
      connection.readTimeout = HTTP_TIMEOUT_MILLIS
      connection.requestMethod = "DELETE"
      connection.responseCode
    } finally {
      connection.disconnect()
    }
  }

  private companion object {
    /** How far apart in time the concurrent edits move the activity. */
    const val EDIT_SHIFT_SECONDS = 1_800L

    /** How far apart in latitude the concurrent edits move the activity. */
    const val EDIT_SHIFT_DEGREES = 0.01

    /** How long a transaction waits for the competing removal. */
    const val REMOVAL_TIMEOUT_SECONDS = 10L

    /** How long clearing the emulator is retried after an HTTP 500. */
    const val CLEAR_TIMEOUT_SECONDS = 5L

    /** How long to wait before clearing the emulator again. */
    const val CLEAR_RETRY_DELAY_MILLIS = 200L

    /** How long a request to the emulator may take to connect, and then to answer. */
    const val HTTP_TIMEOUT_MILLIS = 5_000
  }
}
