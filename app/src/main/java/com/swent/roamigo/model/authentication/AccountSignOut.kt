// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.authentication

import kotlinx.coroutines.CancellationException

/** Ends an account's data session before signing out its authentication and credentials. */
fun interface AccountSignOut {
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
