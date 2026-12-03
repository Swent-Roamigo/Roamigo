// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.authentication

import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class FirestoreSessionTest {
  private val original = mock(FirebaseFirestore::class.java)
  private val replacement = mock(FirebaseFirestore::class.java)
  private val clients = listOf(original, replacement).iterator()
  private val session = FirestoreSession(clients::next)

  @Test
  fun keepsTheAccountActiveUntilFirestoreAndMetadataAreCleared() = runTest {
    val clearing = TaskCompletionSource<Void>()
    `when`(original.terminate()).thenReturn(Tasks.forResult(null))
    `when`(original.clearPersistence()).thenReturn(clearing.task)
    var metadataCleared = false
    var signedOut = false
    val reset = async {
      session.reset(
          beforeReset = { assertTrue(session.isResetting) },
          clearMetadata = { metadataCleared = true },
          signOut = {
            assertTrue(metadataCleared)
            signedOut = true
          },
      )
    }
    yield()

    assertTrue(session.isResetting)
    assertSame(original, session.binding.value.database)
    assertThrows(IllegalStateException::class.java) { session.requireDatabase() }
    assertFalse(metadataCleared)
    assertFalse(signedOut)
    clearing.setResult(null)

    reset.await().getOrThrow()
    assertTrue(signedOut)
    assertFalse(session.isResetting)
    assertSame(replacement, session.requireDatabase())
  }

  @Test
  fun failedClearKeepsTheAccountActiveAndReplacesTheTerminatedClient() = runTest {
    val failure = IllegalStateException("Cannot clear persistence")
    `when`(original.terminate()).thenReturn(Tasks.forResult(null))
    `when`(original.clearPersistence()).thenReturn(Tasks.forException(failure))
    var signedOut = false

    val result =
        session.reset(
            beforeReset = {},
            clearMetadata = { error("Metadata clear should follow Firestore clear") },
            signOut = { signedOut = true },
        )

    assertSame(failure, result.exceptionOrNull())
    assertSame(failure, session.binding.value.resetError)
    assertSame(replacement, session.requireDatabase())
    assertFalse(signedOut)
  }
}
