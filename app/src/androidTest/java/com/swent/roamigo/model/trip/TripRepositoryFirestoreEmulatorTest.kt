// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.LocalCacheSettings
import com.google.firebase.firestore.PersistentCacheSettings
import com.google.firebase.firestore.Source
import com.swent.roamigo.FirebaseEmulators
import com.swent.roamigo.FirebaseEmulators.FIRESTORE_PORT
import com.swent.roamigo.FirebaseEmulators.HOST
import com.swent.roamigo.FirebaseEmulators.PROJECT_ID
import com.swent.roamigo.FirebaseEmulators.updateAsAdmin
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.FirestoreSession
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityRepositoryFirestore
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.serverVotes
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs [TripRepositoryFirestore] against the Auth and Firestore emulators, so that the rules of
 * `firestore.rules` are enforced on every read and write.
 *
 * Requires `firebase emulators:exec --only auth,firestore --project demo-roamigo`.
 */
@RunWith(AndroidJUnit4::class)
class TripRepositoryFirestoreEmulatorTest {

  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
  private val apps = mutableListOf<FirebaseApp>()
  private val tripId = "trip-${UUID.randomUUID()}"

  private val draft =
      TripDraft(
          name = "Iberian tour",
          destinations =
              listOf(
                  TripLocation(38.7223, -9.1393, "Lisbon"),
                  TripLocation(41.1579, -8.6291, "Porto"),
              ),
          startDate = Instant.ofEpochSecond(1_900_000_000),
          endDate = Instant.ofEpochSecond(1_900_300_000),
          flexibleDates = false,
          travelMode = TravelMode.GROUP,
          travelerCount = 3,
      )

  private lateinit var alice: User
  private lateinit var bob: User

  @Before
  fun setUp() = runBlocking {
    alice = signInUser()
    bob = signInUser()
  }

  @After
  fun tearDown() {
    apps.forEach { it.delete() }
    clearFirestore()
  }

  @Test
  fun createTrip_isReadBackWithItsSingleOwner() = runBlocking {
    val created = alice.repository.createTrip(tripId, draft)

    // Equal to the stored trip, so the returned creation time is the one the server set.
    assertEquals(listOf(created), alice.repository.getTrips().filter { it.uid == tripId })
    assertEquals(draft.destinations, created.destinations)
    val members = alice.repository.getMembersForTrip(tripId)
    assertEquals(1, members.size)
    assertEquals(alice.userId, members.single().userId)
    assertEquals(TripMemberRole.OWNER, members.single().role)
    assertEquals(created.createdAt, members.single().joinTime)
  }

  @Test
  fun emptyItineraryRequiresServerConfirmationBeforeItCanBeReadOffline() = runBlocking {
    val traveler = signInUser(PersistentCacheSettings.newBuilder().build())
    val db = traveler.db
    val cache = TripQueryCache(context)
    val trips = TripRepositoryFirestore(db, cache) { traveler.auth.currentUser?.uid }
    val activities = ActivityRepositoryFirestore(db, cache) { traveler.auth.currentUser?.uid }
    try {
      val trip = traveler.repository.createTrip(tripId, draft)
      assertEquals(TripReadResult.ServerConfirmed(trip), trips.readTrip(tripId))

      db.disableNetwork().await()
      assertEquals(TripReadResult.Cached(trip), trips.readTrip(tripId))
      assertEquals(TripReadResult.UnavailableOffline, trips.readActivitiesForTrip(tripId))

      db.enableNetwork().await()
      val confirmed =
          withTimeout(10_000) {
            activities.observeActivityReads(tripId).first { it is TripReadResult.ServerConfirmed }
          }
      assertEquals(TripReadResult.ServerConfirmed(emptyList<Activity>()), confirmed)

      db.disableNetwork().await()
      assertEquals(
          TripReadResult.Cached(emptyList<Activity>()),
          trips.readActivitiesForTrip(tripId),
      )
      assertEquals(TripReadResult.UnavailableOffline, trips.readTrip("$tripId-uncached"))
    } finally {
      db.terminate().await()
      db.clearPersistence().await()
    }
  }

  @Test
  fun signOutClearsDownloadedTripAndMetadataBeforeTheNextAccount() = runBlocking {
    val app = FirebaseEmulators.newApp(context, "trip-switch-${UUID.randomUUID()}")
    apps += app
    val auth = FirebaseEmulators.auth(app)
    val session = FirestoreSession {
      FirebaseEmulators.firestore(app, PersistentCacheSettings.newBuilder().build())
    }
    val cache =
        TripQueryCache(context) { uid -> !session.isResetting && auth.currentUser?.uid == uid }
    val firstDb = session.requireDatabase()
    val firstUid = auth.signInAnonymously().await().user!!.uid
    val firstTrips = TripRepositoryFirestore(firstDb, cache) { auth.currentUser?.uid }
    val firstActivities = ActivityRepositoryFirestore(firstDb, cache) { auth.currentUser?.uid }

    try {
      val trip = firstTrips.createTrip(tripId, draft)
      val activityDraft =
          ActivityDraft("City walk", null, draft.destinations.first(), draft.startDate, null)
      firstActivities.createActivity(tripId, "walk", activityDraft)
      firstActivities.createSuggestionWithVote(
          tripId,
          "coffee",
          ActivityDraft("Coffee stop", null, draft.destinations.first(), null, null),
          firstUid,
      )
      val members = firstTrips.readMembersForTrip(tripId)
      val activities = firstTrips.readActivitiesForTrip(tripId)
      assertTrue(members is TripReadResult.ServerConfirmed)
      val confirmedActivities = (activities as TripReadResult.ServerConfirmed).value
      assertEquals(2, confirmedActivities.size)
      assertEquals(
          setOf(ActivityType.ACCEPTED, ActivityType.SUGGESTION),
          confirmedActivities.map { it.activityType }.toSet(),
      )
      assertNotNull(firstTrips.readTripPlan(tripId).lastConfirmedAt)
      firstDb.disableNetwork().await()
      assertEquals(TripReadResult.Cached(trip), firstTrips.readTrip(tripId))
      assertTrue(firstTrips.readMembersForTrip(tripId) is TripReadResult.Cached)
      assertEquals(
          TripReadResult.Cached(confirmedActivities),
          firstTrips.readActivitiesForTrip(tripId),
      )

      session
          .reset(beforeReset = {}, clearMetadata = cache::clear, signOut = auth::signOut)
          .getOrThrow()
      assertNull(auth.currentUser)

      val secondDb = session.requireDatabase()
      assertNotSame(firstDb, secondDb)
      val secondUid = auth.signInAnonymously().await().user!!.uid
      assertNotEquals(firstUid, secondUid)
      val secondTrips = TripRepositoryFirestore(secondDb, cache) { auth.currentUser?.uid }

      secondDb.disableNetwork().await()
      assertEquals(TripReadResult.UnavailableOffline, secondTrips.readTrip(tripId))
      assertEquals(TripReadResult.UnavailableOffline, secondTrips.readMembersForTrip(tripId))
      assertEquals(TripReadResult.UnavailableOffline, secondTrips.readActivitiesForTrip(tripId))
      assertNull(cache.lastConfirmedPlanRefresh(firstUid, tripId))
      val secondPlan = secondTrips.readTripPlan(tripId)
      assertEquals(TripReadResult.UnavailableOffline, secondPlan.trip)
      assertNull(secondPlan.activities)
      assertNull(secondPlan.lastConfirmedAt)

      secondDb.enableNetwork().await()
      val secondTrip = secondTrips.createTrip("$tripId-next", draft)
      assertEquals(TripReadResult.ServerConfirmed(secondTrip), secondTrips.readTrip(secondTrip.uid))
    } finally {
      val db = session.requireDatabase()
      db.terminate().await()
      db.clearPersistence().await()
      cache.clear()
    }
  }

  @Test
  fun offlineReadsReturnCachedTripAndMembers() = runBlocking {
    val traveler = signInUser(PersistentCacheSettings.newBuilder().build())
    val db = traveler.db
    val repository = traveler.repository
    try {
      val trip = repository.createTrip(tripId, draft)
      assertEquals(TripReadResult.ServerConfirmed(trip), repository.readTrip(tripId))
      val members = repository.getMembersForTrip(tripId)
      assertEquals(1, members.size)

      db.disableNetwork().await()

      assertEquals(TripReadResult.Cached(trip), repository.readTrip(tripId))
      assertEquals(TripReadResult.Cached(members), repository.readMembersForTrip(tripId))
    } finally {
      db.terminate().await()
      db.clearPersistence().await()
    }
  }

  @Test
  fun offlineDefaultReadOfAnUncachedTripReturnsUnavailable() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    bob.db.disableNetwork().await()

    val reference = bob.db.collection("trips").document(tripId)
    val error = runCatching { reference.get(Source.DEFAULT).await() }.exceptionOrNull()
    assertEquals(
        FirebaseFirestoreException.Code.UNAVAILABLE,
        (error as? FirebaseFirestoreException)?.code,
    )
    assertEquals(TripReadResult.UnavailableOffline, bob.repository.readTrip(tripId))
  }

  @Test
  fun emptyItineraryIsServerConfirmedOnlineAndUnavailableOffline() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    assertEquals(
        TripReadResult.ServerConfirmed(emptyList<Activity>()),
        alice.repository.readActivitiesForTrip(tripId),
    )

    alice.db.disableNetwork().await()

    assertEquals(TripReadResult.UnavailableOffline, alice.repository.readActivitiesForTrip(tripId))
  }

  @Test
  fun deletingTheLastActivityOfflineLeavesNoPendingWritesFlagOnTheEmptyQuery() = runBlocking {
    val trip = alice.repository.createTrip(tripId, draft)
    val activity =
        Activity(
            uid = "walk",
            tripId = tripId,
            activityType = ActivityType.ACCEPTED,
            name = "City walk",
            description = null,
            location = trip.destinations.first(),
            startTime = trip.startDate,
            endTime = null,
            createdByUserId = alice.userId,
            creationTime = Timestamp.now(),
        )
    val activities = alice.db.collection("trips").document(tripId).collection("activities")
    val reference = activities.document(activity.uid)
    reference
        .set(activity.toFirestoreData() + ("creationTime" to FieldValue.serverTimestamp()))
        .await()
    assertEquals(1, activities.get(Source.SERVER).await().size())
    alice.db.disableNetwork().await()

    val deletion = reference.delete()
    val snapshot = activities.get(Source.DEFAULT).await()

    assertFalse(deletion.isComplete)
    assertTrue(snapshot.isEmpty)
    assertTrue(snapshot.metadata.isFromCache)
    assertFalse(snapshot.metadata.hasPendingWrites())
    assertEquals(TripReadResult.UnavailableOffline, alice.repository.readActivitiesForTrip(tripId))

    alice.db.enableNetwork().await()
    deletion.await()
    assertTrue(activities.get(Source.SERVER).await().isEmpty)
  }

  @Test
  fun createTrip_withMaximumDestinationsStaysWithinRuleLimits() = runBlocking {
    val destinations =
        List(10) { index -> TripLocation(-90.0 + index * 20, 180.0 - index * 40, "Stop $index") }

    val created = alice.repository.createTrip(tripId, draft.copy(destinations = destinations))

    assertEquals(destinations, created.destinations)
    assertEquals(listOf(created), alice.repository.getTrips().filter { it.uid == tripId })
  }

  @Test
  fun createTrip_withSameIdTwiceKeepsOneTripAndOneMember() = runBlocking {
    val first = alice.repository.createTrip(tripId, draft)
    val second = alice.repository.createTrip(tripId, draft)

    assertEquals(first, second)
    assertEquals(1, alice.repository.getTrips().count { it.uid == tripId })
    assertEquals(1, alice.repository.getMembersForTrip(tripId).size)
  }

  @Test
  fun nonMemberCannotReadTrip() = runBlocking {
    alice.repository.createTrip(tripId, draft)

    assertPermissionDenied { bob.db.collection("trips").document(tripId).get().await() }
    assertFalse(bob.repository.getTrips().any { it.uid == tripId })
  }

  @Test
  fun nonMemberCannotJoinTrip() = runBlocking {
    alice.repository.createTrip(tripId, draft)

    assertPermissionDenied { memberDocument(bob, tripId).set(ownerMemberData(bob.userId)).await() }
    assertEquals(listOf(alice.userId), alice.repository.getMembersForTrip(tripId).map { it.userId })
  }

  @Test
  fun nonMemberCannotJoinByEditingTheMemberListOrAddingAnEditor() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    val trip = bob.db.collection("trips").document(tripId)

    assertPermissionDenied { trip.update("memberIds", FieldValue.arrayUnion(bob.userId)).await() }
    assertPermissionDenied {
      memberDocument(bob, tripId)
          .set(mapOf("userId" to bob.userId, "role" to "EDITOR", "joinTime" to Timestamp.now()))
          .await()
    }
    assertEquals(listOf(alice.userId), alice.repository.getMembersForTrip(tripId).map { it.userId })
  }

  @Test
  fun clientsCannotReadOrWriteInvitationTokens() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    val invitation = alice.db.collection("tripInvitations").document("a-token-1234567890")

    // Joining goes through the trusted functions, and a client that could read a token could join.
    assertPermissionDenied {
      invitation
          .set(mapOf("tripId" to tripId, "inviterUserId" to alice.userId, "status" to "PENDING"))
          .await()
    }
    assertPermissionDenied { invitation.get().await() }
    assertPermissionDenied {
      alice.db.collection("tripInvitations").whereEqualTo("tripId", tripId).get().await()
    }
  }

  @Test
  fun tripOwnedByAnotherUserCannotBeWritten() = runBlocking {
    assertPermissionDenied { writeTripDirectly(bob, tripOwnedBy(alice)) }
  }

  @Test
  fun directWriteWithinTravelerBoundsAndDateOrderIsAllowed() = runBlocking {
    val validTrips =
        listOf(
            tripOwnedBy(alice).copy(travelMode = TravelMode.SOLO, travelerCount = 1),
            tripOwnedBy(alice).copy(travelMode = TravelMode.GROUP, travelerCount = 2),
            tripOwnedBy(alice).copy(travelMode = TravelMode.GROUP, travelerCount = 10),
            tripOwnedBy(alice)
                .copy(endDate = Timestamp(draft.startDate.epochSecond, draft.startDate.nano)),
        )

    validTrips.forEachIndexed { index, trip -> writeTripDirectly(alice, trip, "$tripId-$index") }
  }

  @Test
  fun directWriteWithTravelerCountOutsideItsModeIsDenied() = runBlocking {
    val invalidCounts =
        listOf(
            TravelMode.SOLO to 0,
            TravelMode.SOLO to 2,
            TravelMode.GROUP to 1,
            TravelMode.GROUP to 11,
        )

    invalidCounts.forEach { (travelMode, travelerCount) ->
      val trip = tripOwnedBy(alice).copy(travelMode = travelMode, travelerCount = travelerCount)
      assertPermissionDenied { writeTripDirectly(alice, trip) }
    }
  }

  @Test
  fun directWriteEndingBeforeItStartsIsDenied() = runBlocking {
    val endBeforeStart = Timestamp(draft.startDate.epochSecond - 1, 0)

    listOf(false, true).forEach { flexibleDates ->
      val trip = tripOwnedBy(alice).copy(endDate = endBeforeStart, flexibleDates = flexibleDates)
      assertPermissionDenied { writeTripDirectly(alice, trip) }
    }
  }

  @Test
  fun directWriteWithValidDestinationsIsAllowed() = runBlocking {
    val destinations =
        listOf(
            TripLocation(latitude = -90.0, longitude = -180.0, name = "South-west"),
            TripLocation(latitude = 90.0, longitude = 180.0, name = "North-east"),
            TripLocation(latitude = 38.7223, longitude = -9.1393, name = "Lisbon"),
        )
    val validTrips =
        listOf(
            tripOwnedBy(alice).copy(destinations = destinations),
            tripOwnedBy(alice).copy(destinations = List(10) { draft.destinations.first() }),
        )

    validTrips.forEachIndexed { index, trip -> writeTripDirectly(alice, trip, "$tripId-$index") }
  }

  @Test
  fun directWriteWithMalformedDestinationIsDenied() = runBlocking {
    val lisbon = mapOf("name" to "Lisbon", "latitude" to 38.7223, "longitude" to -9.1393)
    val malformedEntries =
        listOf(
            // isValidDestination relies on keys() and trim() failing for a non-map and a non-string
            // name, so these entries guard that.
            "Lisbon",
            lisbon - "latitude",
            lisbon + ("country" to "Portugal"),
            lisbon + ("name" to 42),
            lisbon + ("name" to " "),
            lisbon + ("latitude" to "38.7"),
            lisbon + ("longitude" to true),
        )

    malformedEntries.forEach { entry ->
      // The malformed entry comes after a valid one, so indexes beyond the first are checked too.
      assertPermissionDenied { writeTripDirectly(alice, destinations = listOf(lisbon, entry)) }
    }
  }

  @Test
  fun directWriteWithOutOfRangeCoordinatesIsDenied() = runBlocking {
    val lisbon = draft.destinations.first()
    val outOfRange =
        listOf(
            lisbon.copy(latitude = -90.1),
            lisbon.copy(latitude = 90.1),
            lisbon.copy(longitude = -180.1),
            lisbon.copy(longitude = 180.1),
        )

    outOfRange.forEach { destination ->
      val trip = tripOwnedBy(alice).copy(destinations = listOf(destination))
      assertPermissionDenied { writeTripDirectly(alice, trip) }
    }
  }

  @Test
  fun directWriteWithoutDestinationsOrWithTooManyIsDenied() = runBlocking {
    listOf(0, 11).forEach { count ->
      val trip = tripOwnedBy(alice).copy(destinations = List(count) { draft.destinations.first() })
      assertPermissionDenied { writeTripDirectly(alice, trip) }
    }
  }

  @Test
  fun directWriteWithDestinationNameUpToTheLimitIsAllowed() = runBlocking {
    val lisbon = draft.destinations.first()
    val atLimit = lisbon.copy(name = "a".repeat(MAX_LOCATION_NAME_LENGTH))
    // Every index is checked, so the longest names on the most destinations stay within limits.
    writeTripDirectly(alice, tripOwnedBy(alice).copy(destinations = List(10) { atLimit }))

    val tooLong = lisbon.copy(name = atLimit.name + "a")
    assertPermissionDenied {
      writeTripDirectly(
          alice,
          tripOwnedBy(alice).copy(destinations = listOf(lisbon, tooLong)),
          "$tripId-long",
      )
    }
  }

  @Test
  fun directWriteWithAClientCreationTimeIsDenied() = runBlocking {
    val data = tripOwnedBy(alice).toNewFirestoreData()

    listOf(Timestamp.now(), Timestamp(1, 0)).forEach { clientTime ->
      assertPermissionDenied {
        alice.db
            .collection("trips")
            .document(tripId)
            .set(data + ("createdAt" to clientTime))
            .await()
      }
    }
  }

  @Test
  fun directWriteWithAnUnknownOrMissingFieldIsDenied() = runBlocking {
    val data = tripOwnedBy(alice).toNewFirestoreData()

    listOf(data + ("extra" to true), data - "description").forEach { fields ->
      assertPermissionDenied { alice.db.collection("trips").document(tripId).set(fields).await() }
    }
  }

  @Test
  fun ownerMemberWithAnUnknownOrMissingFieldIsDenied() = runBlocking {
    val member = ownerMemberData(alice.userId)

    listOf(
            member + ("extra" to true),
            member - "joinTime",
            member + ("joinTime" to Timestamp.now()),
        )
        .forEach { fields ->
          assertPermissionDenied {
            alice.db
                .batch()
                .set(
                    alice.db.collection("trips").document(tripId),
                    tripOwnedBy(alice).toNewFirestoreData(),
                )
                .set(memberDocument(alice, tripId), fields)
                .commit()
                .await()
          }
        }
    assertTrue(alice.repository.getTrips().none { it.uid == tripId })
  }

  @Test
  fun memberCannotBeWrittenWithoutItsTrip() = runBlocking {
    assertPermissionDenied {
      memberDocument(alice, tripId).set(ownerMemberData(alice.userId)).await()
    }
    assertTrue(alice.repository.getTrips().none { it.uid == tripId })
  }

  @Test
  fun tripMembersCanCreateReadListAndObserveVotes() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    addBobToTrip()
    val vote = voteCreatedBy(bob)
    bob.voteRepository.createVote(vote)
    // Retrying creation reads the existing vote without needing update permission.
    bob.voteRepository.createVote(vote)

    assertEquals(vote, alice.voteRepository.getVote(tripId, vote.uid))
    assertEquals(listOf(vote), bob.voteRepository.serverVotes(tripId))
    assertEquals(
        listOf(vote),
        withTimeout(10_000) {
          alice.voteRepository.observeVotes(tripId).first { it == listOf(vote) }
        },
    )
  }

  @Test
  fun nonMemberCannotReadListObserveOrCreateVotes() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    val vote = voteCreatedBy(alice)
    alice.voteRepository.createVote(vote)

    assertPermissionDenied { bob.voteRepository.getVote(tripId, vote.uid) }
    assertPermissionDenied { withTimeout(10_000) { bob.voteRepository.serverVotes(tripId) } }
    assertPermissionDenied {
      withTimeout(10_000) { bob.voteRepository.observeVotes(tripId).first() }
    }
    assertPermissionDenied { bob.voteRepository.createVote(voteCreatedBy(bob).copy(uid = "other")) }
  }

  @Test
  fun voteCreationRejectsMismatchedIdentityAndMalformedData() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    val vote = voteCreatedBy(alice)
    val data = voteData(vote)
    val invalid =
        listOf(
            data + ("uid" to "wrong"),
            data + ("tripId" to "another-trip"),
            data + ("createdByUserId" to bob.userId),
            data + ("question" to " "),
            data + ("options" to emptyList<Any>()),
            data + ("creationTime" to "invalid"),
            data + ("status" to "CLOSED"),
            data + ("closingTime" to Timestamp.now()),
            data + ("winningOptionId" to "a"),
            data + ("extra" to true),
            data - "question",
        )
    invalid.forEach { fields -> assertPermissionDenied { voteDocument(alice).set(fields).await() } }
  }

  @Test
  fun voteCreationValidatesEveryOptionObject() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    val data = voteData(voteCreatedBy(alice))
    val malformed =
        listOf(
            1,
            null,
            "option",
            mapOf("name" to "Museum"),
            mapOf("uid" to "a"),
            mapOf("uid" to 1, "name" to "Museum"),
            mapOf("uid" to "a", "name" to 1),
            mapOf("uid" to "", "name" to "Museum"),
            mapOf("uid" to "a", "name" to ""),
            mapOf("uid" to " ", "name" to "Museum"),
            mapOf("uid" to "a", "name" to " "),
            mapOf("uid" to "a", "name" to "Museum", "extra" to true),
        )
    // Exercise every guarded index, including the last permitted option.
    for (index in 0..9) {
      for (invalidOption in malformed) {
        val options =
            List<Any?>(10) { mapOf("uid" to "option-$it", "name" to "Option $it") }.toMutableList()
        options[index] = invalidOption
        assertPermissionDenied { voteDocument(alice).set(data + ("options" to options)).await() }
      }
    }
  }

  @Test
  fun voteCreationRejectsInvalidOptionCountsAndNonListOptions() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    val data = voteData(voteCreatedBy(alice))
    for (count in listOf(0, 1, 11)) {
      val options = List(count) { mapOf("uid" to "option-$it", "name" to "Option $it") }
      assertPermissionDenied { voteDocument(alice).set(data + ("options" to options)).await() }
    }
    assertPermissionDenied {
      voteDocument(alice).set(data + ("options" to mapOf("uid" to "a"))).await()
    }
    assertPermissionDenied { voteDocument(alice).set(data - "options").await() }
  }

  @Test
  fun voteCreationAcceptsTwoMultipleAndTenOptions() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    for (count in listOf(2, 5, 10)) {
      val vote =
          voteCreatedBy(alice)
              .copy(
                  uid = "vote-$count",
                  options = List(count) { VoteOption("option-$it", "Option $it") },
              )
      alice.voteRepository.createVote(vote)
      assertEquals(vote, alice.voteRepository.getVote(tripId, vote.uid))
    }
  }

  @Test
  fun onlyCreatorCanCloseAndObserversReceivePersistedClosedVote() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    addBobToTrip()
    val vote = voteCreatedBy(alice)
    alice.voteRepository.createVote(vote)
    assertPermissionDenied { bob.voteRepository.closeVote(tripId, vote.uid) }
    val observed = async {
      withTimeout(10_000) {
        bob.voteRepository.observeVotes(tripId).first {
          it.singleOrNull()?.status == VoteStatus.CLOSED
        }
      }
    }
    alice.voteRepository.closeVote(tripId, vote.uid)
    assertEquals(
        vote.copy(status = VoteStatus.CLOSED),
        alice.voteRepository.getVote(tripId, vote.uid),
    )
    assertEquals(listOf(vote.copy(status = VoteStatus.CLOSED)), observed.await())
    assertFailedPrecondition { alice.voteRepository.closeVote(tripId, vote.uid) }
    assertPermissionDenied { voteDocument(alice).update("status", "OPEN").await() }
  }

  @Test
  fun clientsCannotModifyImmutableVoteFieldsOrDeleteVotes() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    alice.voteRepository.createVote(voteCreatedBy(alice))

    assertPermissionDenied { voteDocument(alice).update("question", "Changed?").await() }
    val immutableChanges =
        mapOf(
            "uid" to "other",
            "tripId" to "other",
            "question" to "Changed?",
            "options" to emptyList<Any>(),
            "createdByUserId" to bob.userId,
            "creationTime" to Timestamp(1, 0),
            "closingTime" to Timestamp(2, 0),
            "winningOptionId" to "a",
            "unexpected" to true,
        )
    immutableChanges.forEach { (field, value) ->
      assertPermissionDenied {
        voteDocument(alice).update(mapOf("status" to "CLOSED", field to value)).await()
      }
    }
    assertPermissionDenied { voteDocument(alice).update("winningOptionId", "a").await() }
    assertPermissionDenied { voteDocument(alice).delete().await() }
  }

  @Test
  fun membersCanReadBallotsAndUpdateTheirOwnChoice() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    addBobToTrip()
    alice.voteRepository.createVote(voteCreatedBy(alice))
    val ballot = VoteBallot(bob.userId, "a", Timestamp.now())
    bob.voteRepository.submitBallot(tripId, "vote", ballot)
    assertEquals(
        listOf(ballot),
        withTimeout(10_000) {
          alice.voteRepository.observeBallots(tripId, "vote").first { it == listOf(ballot) }
        },
    )

    val updated = ballot.copy(optionId = "b", updatedAt = Timestamp.now())
    bob.voteRepository.submitBallot(tripId, "vote", updated)
    assertEquals(
        listOf(updated),
        withTimeout(10_000) {
          alice.voteRepository.observeBallots(tripId, "vote").first { it == listOf(updated) }
        },
    )
  }

  @Test
  fun membersCannotCreateOrUpdateAnotherUsersBallot() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    addBobToTrip()
    alice.voteRepository.createVote(voteCreatedBy(alice))
    val ballot = VoteBallot(alice.userId, "a", Timestamp.now())

    assertPermissionDenied { bob.voteRepository.submitBallot(tripId, "vote", ballot) }
    alice.voteRepository.submitBallot(tripId, "vote", ballot)
    assertPermissionDenied {
      bob.voteRepository.submitBallot(tripId, "vote", ballot.copy(optionId = "b"))
    }
    assertPermissionDenied {
      voteDocument(bob)
          .collection("ballots")
          .document(alice.userId)
          .set(ballotData(ballot.copy(userId = bob.userId)))
          .await()
    }
    assertPermissionDenied {
      voteDocument(alice).collection("ballots").document(alice.userId).delete().await()
    }
  }

  @Test
  fun nonMembersAndSignedOutUsersCannotAccessVotingData() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    alice.voteRepository.createVote(voteCreatedBy(alice))
    val ballot = VoteBallot(bob.userId, "a", Timestamp.now())
    assertPermissionDenied { voteDocument(bob).collection("ballots").get().await() }
    assertPermissionDenied { bob.voteRepository.submitBallot(tripId, "vote", ballot) }

    alice.auth.signOut()
    assertPermissionDenied { withTimeout(10_000) { alice.voteRepository.serverVotes(tripId) } }
    assertPermissionDenied {
      alice.voteRepository.createVote(voteCreatedBy(alice).copy(uid = "new"))
    }
    assertPermissionDenied { voteDocument(alice).collection("ballots").get().await() }
    assertPermissionDenied {
      alice.voteRepository.submitBallot(tripId, "vote", ballot.copy(userId = alice.userId))
    }
  }

  @Test
  fun ballotsRequireAnExistingVoteAndValidFields() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    val ballot = VoteBallot(alice.userId, "a", Timestamp.now())
    assertPermissionDenied { alice.voteRepository.submitBallot(tripId, "missing", ballot) }
    alice.voteRepository.createVote(voteCreatedBy(alice))
    val data = ballotData(ballot)
    val invalid =
        listOf(
            data + ("userId" to bob.userId),
            data + ("optionId" to " "),
            data + ("optionId" to "not-an-option"),
            data + ("updatedAt" to "invalid"),
            data + ("extra" to true),
            data - "optionId",
        )
    invalid.forEach { fields ->
      assertPermissionDenied {
        voteDocument(alice).collection("ballots").document(alice.userId).set(fields).await()
      }
    }
    alice.voteRepository.submitBallot(tripId, "vote", ballot)
    assertPermissionDenied {
      voteDocument(alice)
          .collection("ballots")
          .document(alice.userId)
          .set(data + ("optionId" to "not-an-option"))
          .await()
    }
  }

  @Test
  fun lastOptionOfMaximumSizeVoteAcceptsBallot() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    alice.voteRepository.createVote(
        voteCreatedBy(alice)
            .copy(
                options = List(10) { VoteOption("option-$it", "Option $it") },
            )
    )
    val ballot = VoteBallot(alice.userId, "option-9", Timestamp.now())
    alice.voteRepository.submitBallot(tripId, "vote", ballot)
    assertEquals(
        listOf(ballot),
        withTimeout(10_000) {
          alice.voteRepository.observeBallots(tripId, "vote").first { it == listOf(ballot) }
        },
    )
  }

  @Test
  fun closedVotesRejectBallotCreationAndUpdates() = runBlocking {
    alice.repository.createTrip(tripId, draft)
    alice.voteRepository.createVote(voteCreatedBy(alice))
    val ballot = VoteBallot(alice.userId, "a", Timestamp.now())
    alice.voteRepository.submitBallot(tripId, "vote", ballot)
    alice.voteRepository.closeVote(tripId, "vote")
    assertPermissionDenied {
      voteDocument(alice)
          .collection("ballots")
          .document(alice.userId)
          .set(ballotData(ballot.copy(optionId = "b")))
          .await()
    }
    // A second member has no ballot yet, so this checks creation as well as update.
    addBobToTrip()
    assertPermissionDenied {
      voteDocument(bob)
          .collection("ballots")
          .document(bob.userId)
          .set(ballotData(ballot.copy(userId = bob.userId)))
          .await()
    }
  }

  @Test
  fun createTrip_withCountryCodesPersistsThem() = runBlocking {
    val withCountryCodes =
        draft.copy(
            destinations =
                listOf(
                    TripLocation(38.7223, -9.1393, "Lisbon", "PT"),
                    TripLocation(41.3874, 2.1686, "Barcelona", "ES"),
                ),
        )

    alice.repository.createTrip(tripId, withCountryCodes)

    assertEquals(
        withCountryCodes.destinations,
        alice.repository.getTrip(tripId)?.destinations,
    )
  }

  @Test
  fun directWriteWithInvalidCountryCodeIsDenied() = runBlocking {
    val lisbon =
        mapOf(
            "name" to "Lisbon",
            "latitude" to 38.7223,
            "longitude" to -9.1393,
        )

    val invalidCodes = listOf("", "pt", "PRT", "P1", 42, null)

    invalidCodes.forEach { code ->
      assertPermissionDenied {
        writeTripDirectly(
            alice,
            destinations = listOf(lisbon + ("countryCode" to code)),
        )
      }
    }
  }

  private class User(
      val userId: String,
      val db: FirebaseFirestore,
      val repository: TripRepositoryFirestore,
      val auth: FirebaseAuth,
  ) {
    val voteRepository = VoteRepositoryFirestore(db)
  }

  private suspend fun signInUser(cache: LocalCacheSettings? = null): User {
    val appName = "trip-test-${UUID.randomUUID()}"
    val app = FirebaseEmulators.newApp(context, appName)
    apps += app
    val auth = FirebaseEmulators.auth(app)
    val db =
        if (cache == null) FirebaseEmulators.firestore(app)
        else FirebaseEmulators.firestore(app, cache)
    val userId = auth.signInAnonymously().await().user!!.uid
    return User(userId, db, TripRepositoryFirestore(db) { auth.currentUser?.uid }, auth)
  }

  private fun voteCreatedBy(user: User) =
      Vote(
          uid = "vote",
          tripId = tripId,
          question = "Where next?",
          options = listOf(VoteOption("a", "Museum"), VoteOption("b", "Park")),
          createdByUserId = user.userId,
          status = VoteStatus.OPEN,
          creationTime = Timestamp.now(),
          closingTime = null,
          winningOptionId = null,
      )

  private fun voteDocument(user: User) =
      user.db.collection("trips").document(tripId).collection("votes").document("vote")

  private fun voteData(vote: Vote): Map<String, Any?> =
      mapOf(
          "uid" to vote.uid,
          "tripId" to vote.tripId,
          "question" to vote.question,
          "options" to vote.options.map { mapOf("uid" to it.uid, "name" to it.name) },
          "createdByUserId" to vote.createdByUserId,
          "status" to vote.status.name,
          "creationTime" to vote.creationTime,
          "closingTime" to vote.closingTime,
          "winningOptionId" to vote.winningOptionId,
      )

  private fun ballotData(ballot: VoteBallot): Map<String, Any?> =
      mapOf(
          "userId" to ballot.userId,
          "optionId" to ballot.optionId,
          "updatedAt" to ballot.updatedAt,
      )

  private fun addBobToTrip() {
    val members =
        JSONArray(listOf(alice.userId, bob.userId).map { JSONObject().put("stringValue", it) })
    updateAsAdmin(
        "trips/$tripId",
        JSONObject()
            .put("memberIds", JSONObject().put("arrayValue", JSONObject().put("values", members))),
    )
  }

  /** Emulator-only fixtures; client rules still forbid membership changes. */
  private fun tripOwnedBy(owner: User) =
      Trip(
          uid = tripId,
          name = draft.name,
          description = null,
          destinations = draft.destinations,
          startDate = Timestamp(draft.startDate.epochSecond, draft.startDate.nano),
          endDate = Timestamp(draft.endDate.epochSecond, draft.endDate.nano),
          flexibleDates = draft.flexibleDates,
          travelMode = draft.travelMode,
          travelerCount = draft.travelerCount,
          ownerId = owner.userId,
          memberIds = listOf(owner.userId),
          status = TripStatus.PLANNED,
          createdAt = Timestamp.now(),
      )

  // Bypasses the repository and its Kotlin validation, so only the rules decide.
  private suspend fun writeTripDirectly(user: User, trip: Trip, id: String = tripId) {
    user.db.collection("trips").document(id).set(trip.toNewFirestoreData()).await()
  }

  // Writes raw destination entries that a TripLocation cannot represent.
  private suspend fun writeTripDirectly(user: User, destinations: List<Any?>) {
    val data = tripOwnedBy(user).toNewFirestoreData() + ("destinations" to destinations)
    user.db.collection("trips").document(tripId).set(data).await()
  }

  private fun memberDocument(user: User, tripId: String) =
      user.db.collection("trips").document(tripId).collection("members").document(user.userId)

  private fun ownerMemberData(userId: String) =
      TripMember(userId, TripMemberRole.OWNER, Timestamp.now()).toFirestoreData() +
          ("joinTime" to FieldValue.serverTimestamp())

  private suspend fun assertFailedPrecondition(block: suspend () -> Unit) {
    val error = runCatching { block() }.exceptionOrNull()
    assertTrue(
        error.toString(),
        error is FirebaseFirestoreException &&
            error.code == FirebaseFirestoreException.Code.FAILED_PRECONDITION,
    )
  }

  private suspend fun assertPermissionDenied(block: suspend () -> Unit) {
    val error = runCatching { block() }.exceptionOrNull()
    assertTrue(
        error.toString(),
        error is FirebaseFirestoreException &&
            error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED,
    )
  }

  private fun clearFirestore() {
    val url =
        URL(
            "http://$HOST:$FIRESTORE_PORT/emulator/v1/projects/$PROJECT_ID" +
                "/databases/(default)/documents"
        )
    val connection = url.openConnection() as HttpURLConnection
    try {
      connection.requestMethod = "DELETE"
      check(connection.responseCode == HttpURLConnection.HTTP_OK) {
        "Clearing Firestore failed with HTTP ${connection.responseCode}"
      }
    } finally {
      connection.disconnect()
    }
  }
}
