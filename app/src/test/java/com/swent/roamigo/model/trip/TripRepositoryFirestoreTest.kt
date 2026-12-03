// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip

import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import com.swent.roamigo.model.TripLocation
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyMap
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** Controlled SDK clients; no Firebase app, network connection, or emulator is used. */
class TripRepositoryFirestoreTest {
  private val db = mock(FirebaseFirestore::class.java)
  private val trips = mock(CollectionReference::class.java)
  private val tripDocument = mock(DocumentReference::class.java)
  private val members = mock(CollectionReference::class.java)
  private val memberDocument = mock(DocumentReference::class.java)
  private val transaction = mock(Transaction::class.java)
  private val writes = mutableMapOf<DocumentReference, Map<String, Any?>>()
  private val serverTime = Timestamp(1_800_000_000, 123_000)

  private val draft =
      TripDraft(
          name = "Lisbon weekend",
          destinations = listOf(TripLocation(38.7223, -9.1393, "Lisbon")),
          startDate = Instant.ofEpochSecond(1_900_000_000),
          endDate = Instant.ofEpochSecond(1_900_086_400),
          flexibleDates = false,
          travelMode = TravelMode.SOLO,
          travelerCount = 1,
      )

  private val repository = TripRepositoryFirestore(db) { "alice" }

  @Before
  fun setUp() {
    `when`(db.collection("trips")).thenReturn(trips)
    `when`(trips.document("trip-1")).thenReturn(tripDocument)
    `when`(tripDocument.collection("members")).thenReturn(members)
    `when`(members.document("alice")).thenReturn(memberDocument)
    val missing = snapshot(null)
    `when`(transaction.get(tripDocument)).thenReturn(missing)
    doAnswer {
          writes[it.getArgument(0)] = it.getArgument(1)
          transaction
        }
        .`when`(transaction)
        .set(any(DocumentReference::class.java), anyMap<String, Any?>())
    doAnswer {
          // The transaction function runs here, as Firestore would run it, and always commits.
          Tasks.forResult(it.getArgument<Transaction.Function<Any?>>(0).apply(transaction))
        }
        .`when`(db)
        .runTransaction(any<Transaction.Function<Any?>>())
  }

  @Test
  fun createTrip_returnsTheTripWithTheTimeTheServerStored() = runTest {
    `when`(tripDocument.get(Source.SERVER)).thenAnswer {
      val stored = writes.getValue(tripDocument) + ("createdAt" to serverTime)
      Tasks.forResult(snapshot(stored))
    }

    val created = repository.createTrip("trip-1", draft)

    assertEquals(FieldValue.serverTimestamp(), writes.getValue(tripDocument)["createdAt"])
    assertEquals(FieldValue.serverTimestamp(), writes.getValue(memberDocument)["joinTime"])
    assertEquals(serverTime, created.createdAt)
  }

  @Test
  fun createTrip_succeedsWithTheWrittenTripWhenItCannotBeReadBack() = runTest {
    `when`(tripDocument.get(Source.SERVER))
        .thenReturn(Tasks.forException(FirebaseFirestoreException("offline", Code.UNAVAILABLE)))

    val created = repository.createTrip("trip-1", draft)

    // The trip and its owner are stored, so the creation is not reported as failed.
    assertEquals("trip-1", created.uid)
    assertEquals(listOf("alice"), created.memberIds)
    assertEquals(draft.destinations, created.destinations)
    assertEquals(setOf(tripDocument, memberDocument), writes.keys)
  }

  private fun snapshot(data: Map<String, Any?>?): DocumentSnapshot =
      mock(DocumentSnapshot::class.java).also {
        `when`(it.exists()).thenReturn(data != null)
        `when`(it.id).thenReturn("trip-1")
        `when`(it.data).thenReturn(data)
      }
}
