// AI assistance was used for test development and code review.
package com.swent.roamigo.model.trip

import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.SnapshotMetadata
import com.google.firebase.firestore.Source
import com.swent.roamigo.model.TripLocation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class TripRepositoryFirestoreReadTest {
  private val db = mock(FirebaseFirestore::class.java)
  private val trips = mock(CollectionReference::class.java)
  private val tripReference = mock(DocumentReference::class.java)
  private val tripsForAlice = mock(Query::class.java)
  private val activities = mock(CollectionReference::class.java)
  private val members = mock(CollectionReference::class.java)
  private var userId: String? = "alice"
  private val repository: TripRepository = TripRepositoryFirestore(db) { userId }

  private val createdAt = Timestamp(1_800_000_000, 0)
  private val location = TripLocation(38.72, -9.14, "Lisbon")
  private val trip =
      Trip(
          uid = "lisbon",
          name = "Lisbon",
          description = null,
          destinations = listOf(location),
          startDate = createdAt,
          endDate = Timestamp(1_800_086_400, 0),
          flexibleDates = false,
          travelMode = TravelMode.SOLO,
          travelerCount = 1,
          ownerId = "alice",
          memberIds = listOf("alice"),
          status = TripStatus.PLANNED,
          createdAt = createdAt,
      )

  @Before
  fun setUp() {
    `when`(db.collection("trips")).thenReturn(trips)
    `when`(trips.document(trip.uid)).thenReturn(tripReference)
    `when`(trips.whereArrayContains("memberIds", "alice")).thenReturn(tripsForAlice)
    `when`(tripReference.collection("activities")).thenReturn(activities)
    `when`(tripReference.collection("members")).thenReturn(members)
  }

  @Test
  fun defensivelyTreatsAMissingCachedTripSnapshotAsUnavailable() = runBlocking {
    val missing = document(trip.uid, null, fromCache = true)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(missing))
    assertEquals(TripReadResult.UnavailableOffline, repository.readTrip(trip.uid))
  }

  @Test
  fun cachedTripForAnotherMemberIsDenied() = runBlocking {
    val privateTrip = trip.copy(ownerId = "bob", memberIds = listOf("bob"))
    val privateSnapshot = document(trip.uid, privateTrip.toFirestoreData(), fromCache = true)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(privateSnapshot))
    assertEquals(TripReadResult.PermissionDenied, repository.readTrip(trip.uid))
  }

  @Test
  fun queryWithPendingWritesIsCachedEvenWhenSourcedFromTheServer() = runBlocking {
    val pending = querySnapshot(false, document(trip.uid, trip.toFirestoreData()))
    `when`(pending.metadata.hasPendingWrites()).thenReturn(true)
    tripsForAlice.returns(pending)

    assertEquals(TripReadResult.Cached(listOf(trip)), repository.readTrips())
  }

  @Test
  fun cachedSubcollectionWithAnExplicitlyMissingParentIsUnavailable() = runBlocking {
    members.returns(querySnapshot(fromCache = true))
    val missing = document(trip.uid, null, fromCache = true)
    `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forResult(missing))

    assertEquals(TripReadResult.UnavailableOffline, repository.readMembersForTrip(trip.uid))
  }

  @Test
  fun unexpectedFirestoreFailuresReachTheCaller() = runBlocking {
    val failure = FirebaseFirestoreException("Unexpected failure", Code.INTERNAL)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forException(failure))
    try {
      repository.readTrip(trip.uid)
      error("The repository must propagate the Firestore failure")
    } catch (error: FirebaseFirestoreException) {
      assertSame(failure, error)
    }
  }

  @Test
  fun readTripDistinguishesServerConfirmationCacheAndPendingData() = runBlocking {
    val server = document(trip.uid, trip.toFirestoreData())
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(server))
    assertEquals(TripReadResult.ServerConfirmed(trip), repository.readTrip(trip.uid))

    val cached = document(trip.uid, trip.toFirestoreData(), fromCache = true)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(cached))
    assertEquals(TripReadResult.Cached(trip), repository.readTrip(trip.uid))

    val pending = document(trip.uid, trip.toFirestoreData())
    `when`(pending.metadata.hasPendingWrites()).thenReturn(true)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(pending))
    assertEquals(TripReadResult.Cached(trip), repository.readTrip(trip.uid))
  }

  @Test
  fun missingTripDiffersFromAnUncachedTripAndGetterKeepsItsException() = runBlocking {
    val missing = document(trip.uid, null)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(missing))
    assertEquals(TripReadResult.ServerConfirmed(null), repository.readTrip(trip.uid))

    val error = FirebaseFirestoreException("No cached document", Code.UNAVAILABLE)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forException(error))
    assertEquals(TripReadResult.UnavailableOffline, repository.readTrip(trip.uid))
    assertSame(
        error,
        assertThrows(FirebaseFirestoreException::class.java) {
          runBlocking { repository.getTrip(trip.uid) }
        },
    )
  }

  @Test
  fun emptyServerQueryDiffersFromAnEmptyLocalCache() = runBlocking {
    tripsForAlice.returns(querySnapshot(fromCache = false))
    assertEquals(TripReadResult.ServerConfirmed(emptyList<Trip>()), repository.readTrips())

    tripsForAlice.returns(querySnapshot(fromCache = true))
    assertEquals(TripReadResult.UnavailableOffline, repository.readTrips())
    assertEquals(emptyList<Trip>(), repository.getTrips())

    val cached = document(trip.uid, trip.toFirestoreData())
    tripsForAlice.returns(querySnapshot(true, cached))
    assertEquals(TripReadResult.Cached(listOf(trip)), repository.readTrips())
  }

  @Test
  fun serverConfirmsEmptySubcollectionsWithoutCheckingTheCachedParent(): Unit = runBlocking {
    activities.returns(querySnapshot(fromCache = false))
    members.returns(querySnapshot(fromCache = false))

    assertEquals(
        TripReadResult.ServerConfirmed(emptyList<Activity>()),
        repository.readActivitiesForTrip(trip.uid),
    )
    assertEquals(
        TripReadResult.ServerConfirmed(emptyList<TripMember>()),
        repository.readMembersForTrip(trip.uid),
    )
    verify(tripReference, never()).get(Source.CACHE)
  }

  @Test
  fun emptyCachedSubcollectionsAreUnavailableEvenForAMember() = runBlocking {
    val parent = document(trip.uid, trip.toFirestoreData(), fromCache = true)
    `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forResult(parent))
    activities.returns(querySnapshot(fromCache = true))
    members.returns(querySnapshot(fromCache = true))

    assertEquals(TripReadResult.UnavailableOffline, repository.readActivitiesForTrip(trip.uid))
    assertEquals(TripReadResult.UnavailableOffline, repository.readMembersForTrip(trip.uid))
  }

  @Test
  fun readsCachedActivitiesSuggestionsAndMembersWhenParentShowsMembership() = runBlocking {
    val activity =
        Activity(
            uid = "viewpoint",
            tripId = trip.uid,
            activityType = ActivityType.ACCEPTED,
            name = "Visit the viewpoint",
            description = null,
            location = location,
            startTime = createdAt,
            endTime = null,
            createdByUserId = "alice",
            creationTime = createdAt,
        )
    val suggestion =
        activity.copy(uid = "tram", activityType = ActivityType.SUGGESTION, startTime = null)
    val member = TripMember("alice", TripMemberRole.OWNER, createdAt)
    val tripDocument = document(trip.uid, trip.toFirestoreData(), fromCache = true)
    val activitySnapshot = document(activity.uid, activity.toFirestoreData())
    val suggestionSnapshot = document(suggestion.uid, suggestion.toFirestoreData())
    val memberSnapshot = document(member.userId, member.toFirestoreData())
    `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forResult(tripDocument))
    activities.returns(querySnapshot(true, activitySnapshot, suggestionSnapshot))
    members.returns(querySnapshot(true, memberSnapshot))

    assertEquals(
        TripReadResult.Cached(listOf(activity, suggestion)),
        repository.readActivitiesForTrip(trip.uid),
    )
    assertEquals(TripReadResult.Cached(listOf(member)), repository.readMembersForTrip(trip.uid))
  }

  @Test
  fun cachedSubcollectionRequiresCachedMembership() = runBlocking {
    val member = TripMember("alice", TripMemberRole.OWNER, createdAt)
    members.returns(querySnapshot(true, document(member.userId, member.toFirestoreData())))

    val noParent = FirebaseFirestoreException("No cached parent", Code.UNAVAILABLE)
    `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forException(noParent))
    assertEquals(TripReadResult.UnavailableOffline, repository.readMembersForTrip(trip.uid))

    val privateTrip = trip.copy(ownerId = "bob", memberIds = listOf("bob"))
    val cachedParent = document(trip.uid, privateTrip.toFirestoreData(), fromCache = true)
    `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forResult(cachedParent))
    assertEquals(TripReadResult.PermissionDenied, repository.readMembersForTrip(trip.uid))
  }

  @Test
  fun permissionDenialDiffersFromOfflineMiss() = runBlocking {
    val denied = FirebaseFirestoreException("Trip is private", Code.PERMISSION_DENIED)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forException(denied))
    `when`(activities.get()).thenReturn(Tasks.forException(denied))
    assertEquals(TripReadResult.PermissionDenied, repository.readTrip(trip.uid))
    assertEquals(TripReadResult.PermissionDenied, repository.readActivitiesForTrip(trip.uid))
  }

  @Test
  fun signedOutReadsReturnWithoutQueryingFirestore() = runBlocking {
    userId = null
    assertEquals(TripReadResult.SignedOut, repository.readTrips())
    assertEquals(TripReadResult.SignedOut, repository.readTrip(trip.uid))
    assertEquals(TripReadResult.SignedOut, repository.readMembersForTrip(trip.uid))
    assertEquals(TripReadResult.SignedOut, repository.readActivitiesForTrip(trip.uid))
    verifyNoInteractions(db)
  }

  @Test
  fun resultFromAnAccountThatChangedDuringTheReadIsDiscarded() = runBlocking {
    val snapshot = querySnapshot(false, document(trip.uid, trip.toFirestoreData()))
    `when`(tripsForAlice.get()).thenAnswer {
      userId = "bob"
      Tasks.forResult(snapshot)
    }
    assertEquals(TripReadResult.SignedOut, repository.readTrips())
  }

  private fun document(
      id: String,
      data: Map<String, Any?>?,
      fromCache: Boolean = false,
  ): DocumentSnapshot {
    val document = mock(DocumentSnapshot::class.java)
    `when`(document.id).thenReturn(id)
    `when`(document.exists()).thenReturn(data != null)
    `when`(document.data).thenReturn(data)
    `when`(document.get("memberIds")).thenReturn(data?.get("memberIds"))
    val metadata = mock(SnapshotMetadata::class.java)
    `when`(metadata.isFromCache).thenReturn(fromCache)
    `when`(document.metadata).thenReturn(metadata)
    return document
  }

  private fun querySnapshot(fromCache: Boolean, vararg documents: DocumentSnapshot): QuerySnapshot {
    val snapshot = mock(QuerySnapshot::class.java)
    `when`(snapshot.documents).thenReturn(documents.toList())
    `when`(snapshot.isEmpty).thenReturn(documents.isEmpty())
    val metadata = mock(SnapshotMetadata::class.java)
    `when`(metadata.isFromCache).thenReturn(fromCache)
    `when`(snapshot.metadata).thenReturn(metadata)
    return snapshot
  }

  private fun Query.returns(snapshot: QuerySnapshot) {
    `when`(get()).thenReturn(Tasks.forResult(snapshot))
  }
}
