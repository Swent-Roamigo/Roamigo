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

  /** The invitation was accepted and the user can open the trip [tripId]. */
  data class Accepted(override val key: DirectInvitationKey, val tripId: String) :
      IncomingInvitationResponse

  /** The invitation was declined. */
  data class Declined(override val key: DirectInvitationKey) : IncomingInvitationResponse
}

/** The original response action, needed when its server outcome is unknown. */
internal enum class IncomingInvitationAction {
  ACCEPT,
  DECLINE,
}

/** An exact invitation generation whose response could not be confirmed. */
internal data class UnconfirmedInvitationResponse(
    val key: DirectInvitationKey,
    val action: IncomingInvitationAction,
)

/** Presentation state for the signed-in recipient's incoming invitations. */
internal data class IncomingInvitationsUiState(
    val loadState: InvitationLoadState = InvitationLoadState.LOADING,
    val invitations: List<IncomingTripInvitation> = emptyList(),
    val processingKey: DirectInvitationKey? = null,
    @StringRes val actionError: Int? = null,
    val response: IncomingInvitationResponse? = null,
    val unconfirmedResponse: UnconfirmedInvitationResponse? = null,
    val responseOrigin: String? = null,
) {
  val canAct: Boolean
    get() =
        loadState == InvitationLoadState.READY &&
            processingKey == null &&
            response == null &&
            unconfirmedResponse == null

  val canRetryResponse: Boolean
    get() =
        (loadState == InvitationLoadState.READY || loadState == InvitationLoadState.FAILED) &&
            processingKey == null &&
            unconfirmedResponse != null
}

/** Manages incoming invitations for the account that opened the screen. */
internal class IncomingInvitationsViewModel(
    currentUserId: String,
    private val service: TripInvitationService,
    authRepository: AuthRepository,
    private val onMembershipMayHaveChanged: () -> Unit = {},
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

  /** Refreshes the list without discarding an unresolved response. */
  fun refresh() = refresh(clearActionError = true)

  /**
   * Requests a best-effort refresh on screen entry or resume. If an operation is already running,
   * this request is ignored; the user can refresh manually.
   */
  fun refreshOnResume() = refresh(clearActionError = false)

  private fun refresh(clearActionError: Boolean) = session.runExclusive {
    if (clearActionError) {
      mutableState.update {
        if (it.unconfirmedResponse == null) it.copy(actionError = null) else it
      }
    }
    reload()
  }

  /** Accepts the displayed invitation generation and records the returned trip ID. */
  fun accept(key: DirectInvitationKey, origin: String? = null) =
      respond(UnconfirmedInvitationResponse(key, IncomingInvitationAction.ACCEPT), origin)

  /** Declines the displayed invitation generation without joining its trip. */
  fun decline(key: DirectInvitationKey, origin: String? = null) =
      respond(UnconfirmedInvitationResponse(key, IncomingInvitationAction.DECLINE), origin)

  /** Retries only the unresolved action, even if its invitation is no longer listed. */
  fun retryResponse(request: UnconfirmedInvitationResponse, origin: String? = null) {
    if (!session.isCurrent()) return
    val state = uiState.value
    if (!state.canRetryResponse || state.unconfirmedResponse != request) return

    executeResponse(request, origin)
  }

  /** Stops recovery without claiming that the original operation failed. */
  fun dismissUnconfirmedResponse(request: UnconfirmedInvitationResponse) = session.runExclusive {
    val state = uiState.value
    if (state.canRetryResponse && state.unconfirmedResponse == request) {
      mutableState.update { it.copy(unconfirmedResponse = null, actionError = null) }
      // The original acceptance may have committed after the earlier refresh.
      if (request.action == IncomingInvitationAction.ACCEPT) onMembershipMayHaveChanged()
    }
  }

  /** A stale UI acknowledgement must not consume a different response. */
  fun acknowledgeResponse(response: IncomingInvitationResponse) {
    if (!session.isCurrent()) return
    mutableState.update { state ->
      if (state.response == response) state.copy(response = null, responseOrigin = null) else state
    }
  }

  private fun respond(request: UnconfirmedInvitationResponse, origin: String?) {
    if (!session.isCurrent()) return
    val state = uiState.value
    if (!state.canAct || state.invitations.none { it.key == request.key }) return

    executeResponse(request, origin)
  }

  private fun executeResponse(request: UnconfirmedInvitationResponse, origin: String?) =
      session.runExclusive {
        mutableState.update { it.copy(processingKey = request.key, actionError = null) }

        val response =
            try {
              performResponse(request)
            } catch (error: Exception) {
              if (!canPublish()) return@runExclusive
              recordActionFailure(request, error)
              null
            }

        if (!canPublish()) return@runExclusive
        if (response != null) recordResponse(response, origin)
        // Even a failed retry can follow a committed acceptance. Invalidate Trips after the
        // attempt settles, independently of the invitation destination and list reload.
        if (request.action == IncomingInvitationAction.ACCEPT) onMembershipMayHaveChanged()

        // Reconcile confirmed writes and responses whose server outcome is unknown.
        reload()
      }

  private suspend fun performResponse(
      request: UnconfirmedInvitationResponse,
  ): IncomingInvitationResponse =
      when (request.action) {
        IncomingInvitationAction.ACCEPT ->
            IncomingInvitationResponse.Accepted(
                request.key,
                service.acceptDirectInvitation(request.key),
            )

        IncomingInvitationAction.DECLINE -> {
          service.declineDirectInvitation(request.key)
          IncomingInvitationResponse.Declined(request.key)
        }
      }

  private fun recordActionFailure(
      request: UnconfirmedInvitationResponse,
      error: Exception,
  ) {
    // Transport failures may happen after the server has committed the response.
    val ambiguous = error !is InvitationException || error is InvitationException.Unavailable

    mutableState.update {
      it.copy(
          actionError = invitationActionError(error),
          unconfirmedResponse = request.takeIf { ambiguous },
      )
    }
  }

  private fun recordResponse(response: IncomingInvitationResponse, origin: String?) {
    mutableState.update { state ->
      state.copy(
          invitations = state.invitations.filterNot { it.key == response.key },
          response = response,
          responseOrigin = origin,
          unconfirmedResponse = null,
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
        onMembershipMayHaveChanged: () -> Unit = {},
    ): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        IncomingInvitationsViewModel(
            currentUserId,
            service,
            authRepository,
            onMembershipMayHaveChanged,
        )
      }
    }
  }
}
