// AI assistance was used for test development and code review.
package com.swent.roamigo.model.trip

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.EventListener
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.SnapshotMetadata
import com.google.firebase.firestore.Source
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.ActivityRepositoryFirestore
import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import com.swent.roamigo.model.trip.activity.ActivitySnapshotSource
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class TripRepositoryFirestoreReadTest {
  @get:Rule val folder = TemporaryFolder()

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
  private val viewpoint =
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
  // Stored before the rules refused it: without a name, it cannot be read.
  private val malformedActivity = document("broken", viewpoint.toFirestoreData() - "name")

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
  fun confirmedEmptySurvivesReopeningAndClearsAfterAServerResultWithTrips() = runBlocking {
    val file = folder.root.resolve("tripQueries.preferences_pb")
    val writeJob = SupervisorJob()
    val cache =
        TripQueryCache(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + writeJob)) {
              file
            }
        )
    try {
      val firstRepository = TripRepositoryFirestore(db, cache) { userId }
      tripsForAlice.returns(querySnapshot(fromCache = false))
      assertEquals(TripReadResult.ServerConfirmed(emptyList<Trip>()), firstRepository.readTrips())
    } finally {
      writeJob.cancelAndJoin()
    }

    val reopenJob = SupervisorJob()
    val reopened =
        TripQueryCache(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + reopenJob)) {
              file
            }
        )
    try {
      val reopenedRepository = TripRepositoryFirestore(db, reopened) { userId }
      tripsForAlice.returns(querySnapshot(fromCache = true))
      assertEquals(TripReadResult.Cached(emptyList<Trip>()), reopenedRepository.readTrips())

      val tripsForBob = mock(Query::class.java)
      `when`(trips.whereArrayContains("memberIds", "bob")).thenReturn(tripsForBob)
      tripsForBob.returns(querySnapshot(fromCache = true))
      userId = "bob"
      assertEquals(TripReadResult.UnavailableOffline, reopenedRepository.readTrips())

      userId = "alice"
      tripsForAlice.returns(querySnapshot(false, document(trip.uid, trip.toFirestoreData())))
      assertEquals(TripReadResult.ServerConfirmed(listOf(trip)), reopenedRepository.readTrips())
      tripsForAlice.returns(querySnapshot(fromCache = true))
      assertEquals(TripReadResult.UnavailableOffline, reopenedRepository.readTrips())
    } finally {
      reopenJob.cancelAndJoin()
    }
  }

  @Test
  fun liveActivityReadReportsMetadataOnlyChangesAndSharesTheEmptyResultWithOneShotReads() =
      runBlocking {
        val storeJob = SupervisorJob()
        val cache =
            TripQueryCache(
                PreferenceDataStoreFactory.create(
                    scope = CoroutineScope(Dispatchers.IO + storeJob)
                ) {
                  folder.root.resolve("tripQueries.preferences_pb")
                }
            )
        val registered = CompletableDeferred<EventListener<QuerySnapshot>>()
        val registration = mock(ListenerRegistration::class.java)
        val cachedTrip = document(trip.uid, trip.toFirestoreData(), fromCache = true)
        `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forResult(cachedTrip))
        doAnswer {
              registered.complete(it.getArgument(1))
              registration
            }
            .`when`(activities)
            .addSnapshotListener(eq(MetadataChanges.INCLUDE), any<EventListener<QuerySnapshot>>())
        val activityRepository = ActivityRepositoryFirestore(db, cache) { userId }
        val reads = async { activityRepository.observeActivityReads(trip.uid).take(3).toList() }
        try {
          val listener = withTimeout(5_000) { registered.await() }
          val cachedEmpty = querySnapshot(fromCache = true)
          listener.onEvent(cachedEmpty, null)
          listener.onEvent(querySnapshot(fromCache = false), null)
          listener.onEvent(cachedEmpty, null)
          assertEquals(
              listOf(
                  TripReadResult.UnavailableOffline,
                  TripReadResult.ServerConfirmed(emptyList<Activity>()),
                  TripReadResult.Cached(emptyList<Activity>()),
              ),
              withTimeout(5_000) { reads.await() },
          )
          verify(registration).remove()

          val tripRepository = TripRepositoryFirestore(db, cache) { userId }
          activities.returns(cachedEmpty)
          members.returns(cachedEmpty)
          assertEquals(
              TripReadResult.Cached(emptyList<Activity>()),
              tripRepository.readActivitiesForTrip(trip.uid),
          )
          assertEquals(
              TripReadResult.UnavailableOffline,
              tripRepository.readMembersForTrip(trip.uid),
          )
        } finally {
          reads.cancelAndJoin()
          storeJob.cancelAndJoin()
        }
      }

  @Test
  fun legacyActivityObservationClearsOldEmptyConfirmationBeforePublishingAList() = runBlocking {
    val cache = TripQueryCache(InMemoryPreferencesStore())
    val activity =
        Activity(
            uid = "walk",
            tripId = trip.uid,
            activityType = ActivityType.ACCEPTED,
            name = "Walk",
            description = null,
            location = location,
            startTime = createdAt,
            endTime = null,
            createdByUserId = "alice",
            creationTime = createdAt,
        )
    val registered = CompletableDeferred<EventListener<QuerySnapshot>>()
    val registration = mock(ListenerRegistration::class.java)
    doAnswer {
          registered.complete(it.getArgument(1))
          registration
        }
        .`when`(activities)
        .addSnapshotListener(eq(MetadataChanges.INCLUDE), any<EventListener<QuerySnapshot>>())
    val cachedTrip = document(trip.uid, trip.toFirestoreData(), fromCache = true)
    `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forResult(cachedTrip))
    val activityRepository = ActivityRepositoryFirestore(db, cache) { userId }
    val tripRepository = TripRepositoryFirestore(db, cache) { userId }
    val read = async { activityRepository.observeActivities(trip.uid).first() }
    try {
      val listener = withTimeout(5_000) { registered.await() }
      val empty = querySnapshot(fromCache = false)
      activities.returns(empty)
      assertEquals(
          TripReadResult.ServerConfirmed(emptyList<Activity>()),
          tripRepository.readActivitiesForTrip(trip.uid),
      )

      listener.onEvent(
          querySnapshot(false, document(activity.uid, activity.toFirestoreData())),
          null,
      )
      assertEquals(listOf(activity), withTimeout(5_000) { read.await() })

      activities.returns(querySnapshot(fromCache = true))
      assertEquals(
          TripReadResult.UnavailableOffline,
          tripRepository.readActivitiesForTrip(trip.uid),
      )
      verify(registration).remove()
    } finally {
      read.cancelAndJoin()
    }
  }

  @Test
  fun pendingEmptyQueryNeedsPriorConfirmationAndDoesNotChangeIt() = runBlocking {
    val cache = TripQueryCache(InMemoryPreferencesStore())
    val repository = TripRepositoryFirestore(db, cache) { userId }
    val pendingEmpty = querySnapshot(fromCache = true)
    `when`(pendingEmpty.metadata.hasPendingWrites()).thenReturn(true)
    tripsForAlice.returns(pendingEmpty)
    assertEquals(TripReadResult.UnavailableOffline, repository.readTrips())
    assertFalse(cache.wasConfirmedEmpty("alice", TripReadQuery.Trips))

    cache.recordServerResult("alice", TripReadQuery.Trips, empty = true)
    assertEquals(TripReadResult.Cached(emptyList<Trip>()), repository.readTrips())

    val pendingNonempty = querySnapshot(false, document(trip.uid, trip.toFirestoreData()))
    `when`(pendingNonempty.metadata.hasPendingWrites()).thenReturn(true)
    tripsForAlice.returns(pendingNonempty)
    assertEquals(TripReadResult.Cached(listOf(trip)), repository.readTrips())

    tripsForAlice.returns(querySnapshot(fromCache = true))
    assertEquals(TripReadResult.Cached(emptyList<Trip>()), repository.readTrips())
  }

  @Test
  fun metadataReadFailureDoesNotConfirmAnEmptyQuery() = runBlocking {
    val store = InMemoryPreferencesStore().apply { failReads = true }
    val cache = TripQueryCache(store)

    assertFalse(cache.wasConfirmedEmpty("alice", TripReadQuery.Trips))
  }

  @Test
  fun obsoleteServerReadCannotRestoreClearedMetadata() = runBlocking {
    val store = InMemoryPreferencesStore()
    val cache = TripQueryCache(store)
    val repository = TripRepositoryFirestore(db, cache) { userId }
    val requestStarted = CompletableDeferred<Unit>()
    val pending = TaskCompletionSource<QuerySnapshot>()
    `when`(tripsForAlice.get()).thenAnswer {
      requestStarted.complete(Unit)
      pending.task
    }
    cache.recordServerResult("alice", TripReadQuery.Trips, empty = true)
    val read = async { repository.readTrips() }
    withTimeout(5_000) { requestStarted.await() }

    userId = "bob"
    store.edit { it.clear() }
    pending.setResult(querySnapshot(fromCache = false))

    assertEquals(TripReadResult.SignedOut, withTimeout(5_000) { read.await() })
    assertFalse(cache.wasConfirmedEmpty("alice", TripReadQuery.Trips))
  }

  @Test
  fun signedOutActivityObserverDoesNotRegisterAListener() = runBlocking {
    userId = null
    val repository = ActivityRepositoryFirestore(db) { userId }

    assertEquals(
        listOf(TripReadResult.SignedOut),
        repository.observeActivityReads(trip.uid).toList(),
    )
    assertEquals(
        listOf(TripReadResult.SignedOut),
        repository.observeActivitySnapshots(trip.uid).toList(),
    )
    verifyNoInteractions(activities)
  }

  @Test
  fun payloadOnlyActivityObserverDoesNotInventServerConfirmation() = runBlocking {
    val repository: ActivityRepository = FakeActivityRepository()

    assertEquals(
        TripReadResult.Cached(emptyList<Activity>()),
        repository.observeActivityReads(trip.uid).first(),
    )
    assertEquals(
        TripReadResult.Cached(ActivitySnapshot(emptyList(), ActivitySnapshotSource.UNKNOWN)),
        repository.observeActivitySnapshots(trip.uid).first(),
    )
  }

  @Test
  fun liveActivityReadStopsWhenAnOldAccountReceivesASnapshot() = runBlocking {
    assertEquals(
        TripReadResult.SignedOut,
        activityReadAfter { listener ->
          userId = "bob"
          listener.onEvent(querySnapshot(fromCache = false), null)
        }
            .getOrThrow(),
    )
  }

  @Test
  fun liveActivityReadDiscardsDataWhenAccountChangesDuringCacheLookup() = runBlocking {
    `when`(tripReference.get(Source.CACHE)).thenAnswer {
      userId = "bob"
      Tasks.forResult(document(trip.uid, trip.toFirestoreData(), fromCache = true))
    }

    assertEquals(
        TripReadResult.SignedOut,
        activityReadAfter { listener ->
          listener.onEvent(querySnapshot(fromCache = true), null)
        }
            .getOrThrow(),
    )
  }

  @Test
  fun liveActivityReadClassifiesPermissionDenialForTheCurrentAccount() = runBlocking {
    val denied = FirebaseFirestoreException("Trip access removed", Code.PERMISSION_DENIED)

    assertEquals(
        TripReadResult.PermissionDenied,
        activityReadAfter { listener ->
          listener.onEvent(null, denied)
        }
            .getOrThrow(),
    )
  }

  @Test
  fun liveActivityReadDiscardsErrorsFromAnOldAccount() = runBlocking {
    val denied = FirebaseFirestoreException("Trip access removed", Code.PERMISSION_DENIED)

    assertEquals(
        TripReadResult.SignedOut,
        activityReadAfter { listener ->
          userId = "bob"
          listener.onEvent(null, denied)
        }
            .getOrThrow(),
    )
  }

  @Test
  fun liveActivityReadPropagatesUnexpectedFailures() = runBlocking {
    val unavailable = FirebaseFirestoreException("Listener unavailable", Code.UNAVAILABLE)
    assertSame(unavailable, activityReadAfter { it.onEvent(null, unavailable) }.exceptionOrNull())
  }

  private suspend fun activityReadAfter(
      deliver: (EventListener<QuerySnapshot>) -> Unit
  ): Result<TripReadResult<List<Activity>>> = coroutineScope {
    val registered = CompletableDeferred<EventListener<QuerySnapshot>>()
    val registration = mock(ListenerRegistration::class.java)
    doAnswer {
          registered.complete(it.getArgument(1))
          registration
        }
        .`when`(activities)
        .addSnapshotListener(eq(MetadataChanges.INCLUDE), any<EventListener<QuerySnapshot>>())
    val repository = ActivityRepositoryFirestore(db) { userId }
    val read = async { runCatching { repository.observeActivityReads(trip.uid).single() } }
    try {
      deliver(withTimeout(5_000) { registered.await() })
      withTimeout(5_000) { read.await() }.also { verify(registration).remove() }
    } finally {
      read.cancelAndJoin()
    }
  }

  @Test
  fun readsCachedActivitiesSuggestionsAndMembersWhenParentShowsMembership() = runBlocking {
    val activity = viewpoint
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

    val missing = document(trip.uid, null, fromCache = true)
    `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forResult(missing))
    assertEquals(TripReadResult.UnavailableOffline, repository.readMembersForTrip(trip.uid))

    val invalid =
        document(trip.uid, trip.toFirestoreData() + ("memberIds" to "alice"), fromCache = true)
    `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forResult(invalid))
    assertEquals(TripReadResult.PermissionDenied, repository.readMembersForTrip(trip.uid))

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
    assertEquals(TripPlanRead(TripReadResult.SignedOut), repository.readTripPlan(trip.uid))
    verifyNoInteractions(db)
  }

  @Test
  fun planDoesNotReadItineraryForMissingOrInaccessibleTrip() = runBlocking {
    val missing = document(trip.uid, null)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(missing))
    assertEquals(
        TripPlanRead(TripReadResult.ServerConfirmed(null)),
        repository.readTripPlan(trip.uid),
    )

    val uncached = document(trip.uid, null, fromCache = true)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(uncached))
    assertEquals(TripPlanRead(TripReadResult.UnavailableOffline), repository.readTripPlan(trip.uid))

    val privateTrip = trip.copy(ownerId = "bob", memberIds = listOf("bob"))
    val privateSnapshot = document(trip.uid, privateTrip.toFirestoreData())
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(privateSnapshot))
    assertEquals(TripPlanRead(TripReadResult.PermissionDenied), repository.readTripPlan(trip.uid))
    verifyNoInteractions(activities)
  }

  @Test
  fun signedOutPlanDoesNotTouchFirestore() = runBlocking {
    userId = null
    assertEquals(TripPlanRead(TripReadResult.SignedOut), repository.readTripPlan(trip.uid))
    verifyNoInteractions(db)
  }

  @Test
  fun cachedTripWithoutDetailsDoesNotQualifyForAnItineraryRead() {
    val cached: TripReadResult<Trip?> = TripReadResult.Cached(null)
    assertEquals(false, cached.hasTrip())
  }

  @Test
  fun planWorksWithoutMetadataStorage() = runBlocking {
    val server = document(trip.uid, trip.toFirestoreData())
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(server))
    activities.returns(querySnapshot(fromCache = false))
    assertEquals(
        TripPlanRead(
            TripReadResult.ServerConfirmed(trip),
            TripReadResult.ServerConfirmed(emptyList<Activity>()),
        ),
        repository.readTripPlan(trip.uid),
    )

    val cached = document(trip.uid, trip.toFirestoreData(), fromCache = true)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(cached))
    `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forResult(cached))
    activities.returns(querySnapshot(fromCache = true))
    assertEquals(
        TripPlanRead(TripReadResult.Cached(trip), TripReadResult.UnavailableOffline),
        repository.readTripPlan(trip.uid),
    )
  }

  @Test
  fun unexpectedQueryErrorIsNotReportedAsAnOfflineMiss() = runBlocking {
    val failure = FirebaseFirestoreException("Invalid query", Code.FAILED_PRECONDITION)
    `when`(activities.get()).thenReturn(Tasks.forException(failure))

    assertSame(
        failure,
        runCatching { repository.readActivitiesForTrip(trip.uid) }.exceptionOrNull(),
    )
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

  @Test
  fun completePlanRefreshUpdatesTimeEvenWhenThePlanIsUnchanged() = runBlocking {
    val cache = memoryPlanCache()
    val firstTime = Instant.parse("2026-12-03T09:00:00Z")
    val nextTime = firstTime.plusSeconds(60)
    val first = planRepository(cache, firstTime)
    val next = planRepository(cache, nextTime)
    val serverTrip = document(trip.uid, trip.toFirestoreData())
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(serverTrip))
    activities.returns(querySnapshot(fromCache = false))

    first.readTrip(trip.uid)
    first.readActivitiesForTrip(trip.uid)
    assertNull(cache.lastConfirmedPlanRefresh("alice", trip.uid))

    assertEquals(
        TripPlanRead(
            TripReadResult.ServerConfirmed(trip),
            TripReadResult.ServerConfirmed(emptyList<Activity>()),
            firstTime,
        ),
        first.readTripPlan(trip.uid),
    )
    assertEquals(nextTime, next.readTripPlan(trip.uid).lastConfirmedAt)
  }

  @Test
  fun planAndActivityReadsSkipMalformedActivitiesAndKeepTheOthers() = runBlocking {
    val time = Instant.parse("2026-12-03T09:00:00Z")
    val reader = planRepository(memoryPlanCache(), time)
    val serverTrip = document(trip.uid, trip.toFirestoreData())
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(serverTrip))
    activities.returns(
        querySnapshot(
            false,
            document(viewpoint.uid, viewpoint.toFirestoreData()),
            malformedActivity,
        )
    )

    assertEquals(
        TripPlanRead(
            TripReadResult.ServerConfirmed(trip),
            TripReadResult.ServerConfirmed(listOf(viewpoint)),
            time,
        ),
        reader.readTripPlan(trip.uid),
    )
    assertEquals(listOf(viewpoint), reader.getActivitiesForTrip(trip.uid))
  }

  @Test
  fun planWithOnlyMalformedActivitiesIsNotRecordedAsAConfirmedEmptyItinerary() = runBlocking {
    val cache = memoryPlanCache()
    val time = Instant.parse("2026-12-03T09:00:00Z")
    val serverTrip = document(trip.uid, trip.toFirestoreData())
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(serverTrip))
    activities.returns(querySnapshot(false, malformedActivity))

    assertEquals(
        TripPlanRead(
            TripReadResult.ServerConfirmed(trip),
            TripReadResult.ServerConfirmed(emptyList<Activity>()),
            time,
        ),
        planRepository(cache, time).readTripPlan(trip.uid),
    )
    assertFalse(cache.wasConfirmedEmpty("alice", TripReadQuery.Activities(trip.uid)))
  }

  @Test
  fun cachedPendingAndFailedPlanReadsKeepThePreviousConfirmation() = runBlocking {
    val cache = memoryPlanCache()
    val firstTime = Instant.parse("2026-12-03T09:00:00Z")
    val next = planRepository(cache, firstTime.plusSeconds(60))
    val serverTrip = document(trip.uid, trip.toFirestoreData())
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(serverTrip))
    activities.returns(querySnapshot(fromCache = false))
    planRepository(cache, firstTime).readTripPlan(trip.uid)

    val cachedTrip = document(trip.uid, trip.toFirestoreData(), fromCache = true)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(cachedTrip))
    assertEquals(firstTime, next.readTripPlan(trip.uid).lastConfirmedAt)

    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(serverTrip))
    val pending = querySnapshot(fromCache = false)
    `when`(pending.metadata.hasPendingWrites()).thenReturn(true)
    activities.returns(pending)
    assertEquals(firstTime, next.readTripPlan(trip.uid).lastConfirmedAt)

    val denied =
        FirebaseFirestoreException(
            "Itinerary unavailable to this account",
            Code.PERMISSION_DENIED,
        )
    `when`(activities.get()).thenReturn(Tasks.forException(denied))
    assertEquals(
        TripPlanRead(
            TripReadResult.ServerConfirmed(trip),
            TripReadResult.PermissionDenied,
            firstTime,
        ),
        next.readTripPlan(trip.uid),
    )
    assertEquals(firstTime, cache.lastConfirmedPlanRefresh("alice", trip.uid))
  }

  @Test
  fun planTimeSurvivesReopeningOfflineAndIsScopedToTheAccountAndTrip() = runBlocking {
    val firstJob = SupervisorJob()
    val confirmedAt = Instant.parse("2026-12-03T09:00:00Z")
    val sharedTrip = trip.copy(memberIds = listOf("alice", "bob"))
    try {
      val serverTrip = document(trip.uid, sharedTrip.toFirestoreData())
      `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(serverTrip))
      activities.returns(querySnapshot(fromCache = false))
      planRepository(persistentPlanCache(firstJob), confirmedAt).readTripPlan(trip.uid)
    } finally {
      firstJob.cancelAndJoin()
    }

    val reopenJob = SupervisorJob()
    try {
      val reopened = persistentPlanCache(reopenJob)
      val reader = planRepository(reopened, confirmedAt.plusSeconds(60))
      val cachedTrip = document(trip.uid, sharedTrip.toFirestoreData(), fromCache = true)
      `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(cachedTrip))
      `when`(tripReference.get(Source.CACHE)).thenReturn(Tasks.forResult(cachedTrip))
      activities.returns(querySnapshot(fromCache = true))
      assertEquals(
          TripPlanRead(
              TripReadResult.Cached(sharedTrip),
              TripReadResult.Cached(emptyList<Activity>()),
              confirmedAt,
          ),
          reader.readTripPlan(trip.uid),
      )
      assertNull(reopened.lastConfirmedPlanRefresh("alice", "another-trip"))

      userId = "bob"
      assertNull(reader.readTripPlan(trip.uid).lastConfirmedAt)
    } finally {
      reopenJob.cancelAndJoin()
    }
  }

  @Test
  fun planResultIsDiscardedWhenAccountChangesDuringMetadataWrite() = runBlocking {
    val time = Instant.parse("2026-12-03T09:00:00Z")
    val cache = memoryPlanCache {
      userId = "bob"
      false
    }
    val reader = planRepository(cache, time)
    val server = document(trip.uid, trip.toFirestoreData())
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(server))
    activities.returns(querySnapshot(fromCache = false))

    assertEquals(TripPlanRead(TripReadResult.SignedOut), reader.readTripPlan(trip.uid))
    assertNull(cache.lastConfirmedPlanRefresh("alice", trip.uid))
  }

  @Test
  fun accountChangeDuringPlanRefreshCannotRecordAConfirmation() = runBlocking {
    val cache = memoryPlanCache()
    val reader = planRepository(cache, Instant.parse("2026-12-03T09:00:00Z"))
    val serverTrip = document(trip.uid, trip.toFirestoreData())
    val serverItinerary = querySnapshot(fromCache = false)
    `when`(tripReference.get(Source.DEFAULT)).thenReturn(Tasks.forResult(serverTrip))
    `when`(activities.get()).thenAnswer {
      userId = "bob"
      Tasks.forResult(serverItinerary)
    }

    assertEquals(TripPlanRead(TripReadResult.SignedOut), reader.readTripPlan(trip.uid))
    assertNull(cache.lastConfirmedPlanRefresh("alice", trip.uid))
    assertNull(cache.lastConfirmedPlanRefresh("bob", trip.uid))
  }

  private fun memoryPlanCache(canRecord: (String) -> Boolean = { true }): TripQueryCache =
      TripQueryCache(InMemoryPreferencesStore(), canRecord)

  private fun persistentPlanCache(job: Job): TripQueryCache =
      TripQueryCache(
          PreferenceDataStoreFactory.createWithPath(scope = CoroutineScope(Dispatchers.IO + job)) {
            folder.root.resolve("planQueries.preferences_pb").toOkioPath()
          }
      )

  private fun planRepository(cache: TripQueryCache, time: Instant): TripRepository =
      TripRepositoryFirestore(db, cache, Clock.fixed(time, ZoneOffset.UTC)) { userId }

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
