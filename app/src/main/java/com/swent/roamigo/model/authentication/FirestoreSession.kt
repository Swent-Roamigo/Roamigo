// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.authentication

import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Owns the shared Firestore instance and replaces it after clearing an account's disk cache.
 * Offline writes are discarded by [FirebaseFirestore.clearPersistence]; queued offline edits are
 * not covered by this session reset and must be handled before sign-out (see issue #480).
 */
internal class FirestoreSession(
    private val open: () -> FirebaseFirestore = { FirebaseFirestore.getInstance() },
) {
  /** The open [database] and the error of the last reset, if it failed. */
  data class Binding(val database: FirebaseFirestore, val resetError: Throwable? = null)

  private val current = MutableStateFlow(Binding(open()))
  val binding = current.asStateFlow()
  private val resetMutex = Mutex()

  @Volatile
  var isResetting = false
    private set

  /**
   * The open database. It throws while a reset is running, so no repository starts work on a
   * session that is closing.
   */
  fun requireDatabase(): FirebaseFirestore {
    val database = binding.value.database
    check(!isResetting) { "The Firestore session is closing" }
    return database
  }

  /**
   * Ends the signed-in account's data session: runs [beforeReset] to stop background work,
   * terminates Firestore and clears its local cache, then runs [clearMetadata] and [signOut], and
   * opens a new database for the next account. Once cleanup begins, cancelling the calling
   * coroutine does not interrupt it. A failing step is returned in the [Result], and the steps
   * after it are not run.
   */
  suspend fun reset(
      beforeReset: suspend () -> Unit,
      clearMetadata: suspend () -> Unit,
      signOut: suspend () -> Unit,
  ): Result<Unit> = resetMutex.withLock {
    // Once cache cleanup starts it must finish even if the originating screen leaves composition.
    withContext(NonCancellable) {
      isResetting = true
      var replaceDatabase = false
      var resetError: Throwable? = null
      try {
        val result =
            AccountSignOut.Direct.end {
              beforeReset()
              val database = current.value.database
              replaceDatabase = true
              database.terminate().await()
              // Pending offline writes are discarded here; issue #480 owns preserving queued edits.
              database.clearPersistence().await()
              clearMetadata()
              signOut()
            }
        resetError = result.exceptionOrNull()
        result
      } finally {
        try {
          if (replaceDatabase) current.value = Binding(open(), resetError)
        } finally {
          isResetting = false
        }
      }
    }
  }
}
