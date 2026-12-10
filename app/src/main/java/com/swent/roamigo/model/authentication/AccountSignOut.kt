// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.authentication

import kotlinx.coroutines.CancellationException

/** Ends an account's data session before signing out its authentication and credentials. */
fun interface AccountSignOut {
  /**
   * Runs [signOut] once the data session is closed. Failures come back in the [Result];
   * cancellation is rethrown.
   */
  suspend fun end(signOut: suspend () -> Unit): Result<Unit>

  companion object {
    internal val Direct = AccountSignOut { signOut ->
      try {
        signOut()
        Result.success(Unit)
      } catch (error: CancellationException) {
        throw error
      } catch (error: Exception) {
        Result.failure(error)
      }
    }
  }
}
