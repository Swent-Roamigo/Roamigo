// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip

import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.swent.roamigo.ui.navigationTestTrip
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class TripRepositoryFirestoreTest {
  private val firestore = mock(FirebaseFirestore::class.java)
  private val trips = mock(CollectionReference::class.java)
  private val document = mock(DocumentReference::class.java)
  private val trip = navigationTestTrip("trip", "Lisbon")
  private var userId: String? = "member"
  private val repository = TripRepositoryFirestore(firestore) { userId }

  init {
    `when`(firestore.collection("trips")).thenReturn(trips)
    `when`(trips.document(trip.uid)).thenReturn(document)
  }

  @Test
  fun currentTripUsesTheServerAndChecksMembership() = runTest {
    val snapshot = snapshot()
    `when`(document.get(Source.SERVER)).thenReturn(Tasks.forResult(snapshot))
    assertEquals(trip, repository.getCurrentTrip(trip.uid))
    userId = "nonmember"
    assertNull(repository.getCurrentTrip(trip.uid))
    verify(document, never()).get(Source.DEFAULT)
  }

  @Test
  fun currentTripReportsMissingAndSignedOutAsUnavailable() = runTest {
    userId = null
    assertNull(repository.getCurrentTrip(trip.uid))
    verify(document, never()).get(Source.SERVER)

    userId = "member"
    val missing = mock(DocumentSnapshot::class.java)
    `when`(document.get(Source.SERVER)).thenReturn(Tasks.forResult(missing))
    assertNull(repository.getCurrentTrip(trip.uid))
  }

  @Test
  fun failedServerTripReadDoesNotFallBackToCachedData() = runTest {
    val failure = IOException("Server unreachable")
    `when`(document.get(Source.SERVER)).thenReturn(Tasks.forException(failure))
    val cached = snapshot()
    `when`(document.get(Source.DEFAULT)).thenReturn(Tasks.forResult(cached))

    val result = runCatching { repository.getCurrentTrip(trip.uid) }

    assertSame(failure, result.exceptionOrNull())
    verify(document, never()).get(Source.DEFAULT)
    assertEquals(trip, repository.getTrip(trip.uid))
    verify(document).get(Source.DEFAULT)
  }

  private fun snapshot(): DocumentSnapshot =
      mock(DocumentSnapshot::class.java).also {
        `when`(it.exists()).thenReturn(true)
        `when`(it.id).thenReturn(trip.uid)
        `when`(it.data).thenReturn(trip.toFirestoreData())
      }
}
