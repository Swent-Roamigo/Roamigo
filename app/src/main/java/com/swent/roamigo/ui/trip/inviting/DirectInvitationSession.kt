// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.trip.inviting.InvitationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/** Describes the availability of account-specific invitation data. */
internal enum class InvitationLoadState {
  /** Invitation data is being retrieved. */
  LOADING,
  /** Data is ready for interaction. */
  READY,
  /** Loading failed and may be retried. */
  FAILED,
  /** The account is not authorized to manage these invitations. */
  NOT_ALLOWED,
  /** The original authentication session has ended. */
  SESSION_ENDED,
}

/**
 * Owns one account's operations, serializing loads and writes so older reads cannot undo writes.
 */
internal class DirectInvitationSession(
    private val auth: AuthRepository,
    private val userId: String,
    parent: CoroutineScope,
    private val onEnded: () -> Unit,
) {
  private val job = SupervisorJob(parent.coroutineContext[Job])
  private val scope = CoroutineScope(parent.coroutineContext + job)
  private var operation: Job? = null

  /** Ends the session when the signed-in account changes or signs out. */
  fun observe() {
    scope.launch {
      try {
        auth.observeCurrentUser().firstOrNull { it?.uid != userId }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Like the notifications inbox, an ended or failed auth stream clears private state.
      }
      end()
    }
  }

  /**
   * Whether the session is still valid. If the account has changed, it ends the session and returns
   * `false`.
   */
  fun isCurrent(): Boolean {
    if (!job.isActive) return false
    if (auth.getCurrentUser()?.uid == userId) return true
    end()
    return false
  }

  /** Called on Main; reserve the operation before starting it, even on an immediate dispatcher. */
  fun runExclusive(block: suspend () -> Unit) {
    if (!isCurrent() || operation?.isActive == true) return
    operation = scope.launch(start = CoroutineStart.LAZY) { if (isCurrent()) block() }
    operation?.start()
  }

  private fun end() {
    if (!job.isActive) return
    onEnded()
    job.cancel()
  }
}

/** Do not infer whether a refused operation is an expired session from the backend message. */
@StringRes
internal fun invitationActionError(error: Exception): Int =
    when (error) {
      is InvitationException.Full -> R.string.direct_invite_full
      is InvitationException.Invalid -> R.string.direct_invite_invalid
      is InvitationException.Conflict -> R.string.direct_invite_conflict
      is InvitationException.NotAllowed -> R.string.direct_invite_not_allowed
      else -> R.string.direct_invite_action_failed
    }

/**
 * Retains the account that opened an invitation destination or sheet. A different scope, such as
 * another trip, starts a new account binding.
 */
@Composable
internal fun rememberInvitationAccount(
    authRepository: AuthRepository,
    currentUserId: String,
    onEnded: () -> Unit,
    scopeKey: String? = null,
): String? {
  val originUserId = rememberSaveable(scopeKey) { currentUserId }
  val leave by rememberUpdatedState(onEnded)

  if (originUserId.isBlank() || authRepository.getCurrentUser()?.uid != originUserId) {
    LaunchedEffect(originUserId) { leave() }
    return null
  }

  return originUserId
}

/** Closes invitation UI when its ViewModel reports that the account session has ended. */
@Composable
internal fun <T> InvitationSessionEndEffect(
    state: Flow<T>,
    onEnded: () -> Unit,
    loadState: (T) -> InvitationLoadState,
) {
  val leave by rememberUpdatedState(onEnded)

  LaunchedEffect(state) {
    state.first { loadState(it) == InvitationLoadState.SESSION_ENDED }
    leave()
  }
}
