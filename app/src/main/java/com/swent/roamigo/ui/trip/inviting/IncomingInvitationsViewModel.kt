// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.IncomingTripInvitation
import com.swent.roamigo.model.trip.inviting.InvitationException
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A confirmed response, retained until the UI acknowledges it or the session ends. */
internal sealed interface IncomingInvitationResponse {
  val key: DirectInvitationKey

  data class Accepted(override val key: DirectInvitationKey, val tripId: String) :
      IncomingInvitationResponse

  data class Declined(override val key: DirectInvitationKey) : IncomingInvitationResponse
}

/** Presentation state for the signed-in recipient's incoming invitations. */
internal data class IncomingInvitationsUiState(
    val loadState: InvitationLoadState = InvitationLoadState.LOADING,
    val invitations: List<IncomingTripInvitation> = emptyList(),
    val processingKey: DirectInvitationKey? = null,
    @StringRes val actionError: Int? = null,
    val response: IncomingInvitationResponse? = null,
) {
  val canAct: Boolean
    get() = loadState == InvitationLoadState.READY && processingKey == null && response == null
}

/** Manages incoming invitations for the account that opened the screen. */
internal class IncomingInvitationsViewModel(
    currentUserId: String,
    private val service: TripInvitationService,
    authRepository: AuthRepository,
) : ViewModel() {
  private val mutableState = MutableStateFlow(IncomingInvitationsUiState())
  val uiState = mutableState.asStateFlow()

  private val session =
      DirectInvitationSession(authRepository, currentUserId, viewModelScope) {
        mutableState.value =
            IncomingInvitationsUiState(loadState = InvitationLoadState.SESSION_ENDED)
      }

  init {
    if (session.isCurrent()) session.observe()
  }

  /** Checks that pending UI effects still belong to the original account. */
  fun isSessionActive(): Boolean = session.isCurrent()

  /** Retries or manually refreshes the list, clearing the previous action error. */
  fun refresh() = refresh(clearActionError = true)

  /** Loads on first screen entry and on resume without dismissing action feedback. */
  fun refreshOnResume() = refresh(clearActionError = false)

  private fun refresh(clearActionError: Boolean) = session.runExclusive {
    if (clearActionError) mutableState.update { it.copy(actionError = null) }
    reload()
  }

  /** Accepts the displayed invitation generation and records the returned trip ID. */
  fun accept(key: DirectInvitationKey) =
      respond(key) { IncomingInvitationResponse.Accepted(key, service.acceptDirectInvitation(key)) }

  /** Declines the displayed invitation generation without joining its trip. */
  fun decline(key: DirectInvitationKey) =
      respond(key) {
        service.declineDirectInvitation(key)
        IncomingInvitationResponse.Declined(key)
      }

  /** A stale UI acknowledgement must not consume a different response. */
  fun acknowledgeResponse(response: IncomingInvitationResponse) {
    if (!session.isCurrent()) return
    mutableState.update { state ->
      if (state.response == response) state.copy(response = null) else state
    }
  }

  private fun respond(
      key: DirectInvitationKey,
      action: suspend () -> IncomingInvitationResponse,
  ) {
    if (!session.isCurrent()) return
    val state = uiState.value
    if (!state.canAct || state.invitations.none { it.key == key }) return

    session.runExclusive {
      mutableState.update { it.copy(processingKey = key, actionError = null) }
      val response =
          try {
            action()
          } catch (error: Exception) {
            if (!canPublish()) return@runExclusive
            mutableState.update { it.copy(actionError = invitationActionError(error)) }
            null
          }

      if (!canPublish()) return@runExclusive
      if (response != null) recordResponse(response)

      // Reconcile both confirmed responses and failures whose server outcome may be unknown.
      reload()
    }
  }

  private fun recordResponse(response: IncomingInvitationResponse) {
    mutableState.update { state ->
      state.copy(
          invitations = state.invitations.filterNot { it.key == response.key },
          response = response,
      )
    }
  }

  private suspend fun reload() {
    mutableState.update { it.copy(loadState = InvitationLoadState.LOADING) }
    try {
      val invitations = service.listIncomingInvitations()
      if (!canPublish()) return
      mutableState.update {
        it.copy(
            loadState = InvitationLoadState.READY,
            invitations = invitations,
            processingKey = null,
        )
      }
    } catch (error: Exception) {
      if (!canPublish()) return
      recordLoadFailure(error)
    }
  }

  private fun recordLoadFailure(error: Exception) {
    mutableState.update { state ->
      if (error is InvitationException.NotAllowed) {
        state.copy(
            loadState = InvitationLoadState.NOT_ALLOWED,
            invitations = emptyList(),
            processingKey = null,
        )
      } else {
        // Keep the last snapshot, but do not allow actions on potentially stale rows.
        state.copy(loadState = InvitationLoadState.FAILED, processingKey = null)
      }
    }
  }

  /** Propagates real coroutine cancellation and rejects results from a previous account. */
  private suspend fun canPublish(): Boolean {
    currentCoroutineContext().ensureActive()
    return session.isCurrent()
  }

  companion object {
    /** Creates a ViewModel scoped to the recipient's current account. */
    fun factory(
        currentUserId: String,
        service: TripInvitationService,
        authRepository: AuthRepository,
    ): ViewModelProvider.Factory = viewModelFactory {
      initializer { IncomingInvitationsViewModel(currentUserId, service, authRepository) }
    }
  }
}
