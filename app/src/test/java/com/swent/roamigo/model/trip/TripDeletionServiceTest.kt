// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip

import com.google.firebase.functions.FirebaseFunctionsException
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TripDeletionServiceTest {

  @Test
  fun `deleting a trip calls the function with its ID`() = runTest {
    val calls = mutableListOf<String>()
    TripDeletionServiceFunctions { calls += it }.deleteTrip("trip-1")

    assertEquals(listOf("trip-1"), calls)
  }

  @Test
  fun `an invalid trip ID is refused before any call`() = runTest {
    val calls = mutableListOf<String>()
    val service = TripDeletionServiceFunctions { calls += it }

    val error = runCatching { service.deleteTrip("a/b") }.exceptionOrNull()

    assertTrue(error is IllegalArgumentException)
    assertTrue(calls.isEmpty())
  }

  @Test
  fun `an unexpected failure becomes Unavailable`() = runTest {
    val cause = IOException("offline")
    val service = TripDeletionServiceFunctions { throw cause }

    val error = runCatching { service.deleteTrip("trip-1") }.exceptionOrNull()

    assertTrue(error is TripDeletionException.Unavailable)
    assertSame(cause, error?.cause)
  }

  @Test
  fun `a mapped failure is kept as it is`() = runTest {
    val refused = TripDeletionException.NotAllowed()
    val service = TripDeletionServiceFunctions { throw refused }

    assertSame(refused, runCatching { service.deleteTrip("trip-1") }.exceptionOrNull())
  }

  @Test
  fun `a refused caller is told they are not allowed, anything else is unavailable`() {
    listOf(
            FirebaseFunctionsException.Code.PERMISSION_DENIED,
            FirebaseFunctionsException.Code.UNAUTHENTICATED,
        )
        .forEach { assertTrue(tripDeletionExceptionFor(it) is TripDeletionException.NotAllowed) }
    listOf(
            FirebaseFunctionsException.Code.UNAVAILABLE,
            FirebaseFunctionsException.Code.DEADLINE_EXCEEDED,
            FirebaseFunctionsException.Code.INTERNAL,
        )
        .forEach { assertTrue(tripDeletionExceptionFor(it) is TripDeletionException.Unavailable) }
  }
}
