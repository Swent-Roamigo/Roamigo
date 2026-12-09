// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.google.firebase.functions.HttpsCallableReference
import com.google.firebase.functions.HttpsCallableResult
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class TripDeletionServiceTest {
  private val arguments = mapOf("tripId" to "trip-1")
  private val callable = mock(HttpsCallableReference::class.java)
  private val functions =
      mock(FirebaseFunctions::class.java).also {
        `when`(it.getHttpsCallable("deleteTrip")).thenReturn(callable)
      }
  private val service = TripDeletionServiceFunctions { functions }

  private suspend fun failureOf(answer: Task<HttpsCallableResult>) = runCatching {
    `when`(callable.call(arguments)).thenReturn(answer)
    service.deleteTrip("trip-1")
  }
      .exceptionOrNull()

  @Test
  fun `deleting a trip calls the function with its ID`() = runTest {
    `when`(callable.call(arguments))
        .thenReturn(Tasks.forResult(mock(HttpsCallableResult::class.java)))

    service.deleteTrip("trip-1")

    verify(callable).call(arguments)
  }

  @Test
  fun `an invalid trip ID is reported as Unavailable before any call`() = runTest {
    val error = runCatching { service.deleteTrip("a/b") }.exceptionOrNull()

    assertTrue(error is TripDeletionException.Unavailable)
    assertTrue(error?.cause is IllegalArgumentException)
    verify(functions, never()).getHttpsCallable("deleteTrip")
  }

  @Test
  fun `a refusal from the function becomes NotAllowed, keeping its cause`() = runTest {
    val refusal = mock(FirebaseFunctionsException::class.java)
    `when`(refusal.code).thenReturn(FirebaseFunctionsException.Code.PERMISSION_DENIED)

    val error = failureOf(Tasks.forException(refusal))

    assertTrue(error is TripDeletionException.NotAllowed)
    assertSame(refusal, error?.cause)
  }

  @Test
  fun `an unexpected failure becomes Unavailable, keeping its cause`() = runTest {
    val cause = IOException("offline")

    val error = failureOf(Tasks.forException(cause))

    assertTrue(error is TripDeletionException.Unavailable)
    assertSame(cause, error?.cause)
  }

  @Test
  fun `a cancelled call propagates the cancellation`() = runTest {
    try {
      `when`(callable.call(arguments)).thenReturn(Tasks.forCanceled())
      service.deleteTrip("trip-1")
      fail("Expected cancellation")
    } catch (_: CancellationException) {
      // Cancellation must not become a regular deletion failure.
    }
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
