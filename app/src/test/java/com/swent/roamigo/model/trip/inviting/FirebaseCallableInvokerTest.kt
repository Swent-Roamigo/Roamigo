// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.inviting

import com.google.android.gms.tasks.Tasks
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.google.firebase.functions.HttpsCallableReference
import com.google.firebase.functions.HttpsCallableResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class FirebaseCallableInvokerTest {
  private val arguments = mapOf("tripId" to "trip-1")
  private val callable = mock(HttpsCallableReference::class.java)
  private val functions =
      mock(FirebaseFunctions::class.java).also {
        `when`(it.getHttpsCallable("createTripInvitation")).thenReturn(callable)
      }
  private val invoker = FirebaseCallableInvoker { functions }

  @Test
  fun callsTheNamedFunctionAndReturnsItsData() = runTest {
    val data = mapOf("token" to "tok-0123456789abcdef")
    val result = mock(HttpsCallableResult::class.java)
    `when`(result.getData()).thenReturn(data)
    `when`(callable.call(arguments)).thenReturn(Tasks.forResult(result))

    assertEquals(data, invoker.call("createTripInvitation", arguments))
  }

  @Test
  fun aFunctionErrorBecomesAnInvitationErrorKeepingItsCause() = runTest {
    val error = mock(FirebaseFunctionsException::class.java)
    `when`(error.code).thenReturn(FirebaseFunctionsException.Code.NOT_FOUND)
    `when`(callable.call(arguments)).thenReturn(Tasks.forException(error))

    try {
      invoker.call("createTripInvitation", arguments)
      fail("Expected an invitation error")
    } catch (exception: InvitationException) {
      assertTrue(exception is InvitationException.Invalid)
      assertSame(error, exception.cause)
    }
  }

  @Test
  fun backendErrorsAreMappedToTheAppropriateInvitationFailures() = runTest {
    val cases =
        mapOf(
            FirebaseFunctionsException.Code.INVALID_ARGUMENT to
                InvitationException.Invalid::class.java,
            FirebaseFunctionsException.Code.FAILED_PRECONDITION to
                InvitationException.Conflict::class.java,
            FirebaseFunctionsException.Code.PERMISSION_DENIED to
                InvitationException.NotAllowed::class.java,
            FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED to
                InvitationException.Full::class.java,
            FirebaseFunctionsException.Code.UNAVAILABLE to
                InvitationException.Unavailable::class.java,
            FirebaseFunctionsException.Code.ABORTED to InvitationException.Unavailable::class.java,
            FirebaseFunctionsException.Code.UNAUTHENTICATED to
                InvitationException.NotAllowed::class.java,
        )

    for ((code, expected) in cases) {
      val error = mock(FirebaseFunctionsException::class.java)

      `when`(error.code).thenReturn(code)
      `when`(callable.call(arguments)).thenReturn(Tasks.forException(error))

      try {
        invoker.call("createTripInvitation", arguments)
        fail("Expected an invitation error for $code")
      } catch (exception: InvitationException) {
        assertTrue(expected.isInstance(exception))
        assertSame(error, exception.cause)
      }
    }
  }

  @Test
  fun aCancelledFirebaseTaskPropagatesCancellation() = runTest {
    `when`(callable.call(arguments)).thenReturn(Tasks.forCanceled<HttpsCallableResult>())

    try {
      invoker.call("createTripInvitation", arguments)
      fail("Expected cancellation")
    } catch (_: CancellationException) {
      // Cancellation must not become a regular invitation failure.
    }
  }
}
