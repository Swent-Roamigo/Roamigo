// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.friends.FriendRepository
import com.swent.roamigo.model.friends.otherUserId
import com.swent.roamigo.model.trip.MAX_GROUP_TRAVELER_COUNT
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.InvitationException
import com.swent.roamigo.model.trip.inviting.OutgoingTripInvitation
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.model.trip.isOrganizer
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Member status takes precedence over a pending invitation. */
internal data class InviteFriendRow(
    val userId: String,
    val name: String?,
    val photoUrl: String?,
    val isMember: Boolean,
    val pendingKey: DirectInvitationKey?,
)

/** Presentation state for the organizer's direct invitation tab. */
internal data class InviteFriendsUiState(
    val loadState: InvitationLoadState = InvitationLoadState.LOADING,
    val friends: List<InviteFriendRow> = emptyList(),
    val isFull: Boolean = false,
    val processingUserId: String? = null,
    @StringRes val actionError: Int? = null,
) {
  val canAct: Boolean
    get() = loadState == InvitationLoadState.READY && processingUserId == null
}

/** Presents one trip's direct invitations for the account that opened the sheet. */
internal class InviteFriendsViewModel(
    private val tripId: String,
    private val currentUserId: String,
    private val service: TripInvitationService,
    private val friendRepository: FriendRepository,
    private val tripRepository: TripRepository,
    private val userRepository: UserRepository,
    authRepository: AuthRepository,
) : ViewModel() {
  private val mutableState = MutableStateFlow(InviteFriendsUiState())
  val uiState = mutableState.asStateFlow()

  private val session =
      DirectInvitationSession(authRepository, currentUserId, viewModelScope) {
        mutableState.value = InviteFriendsUiState(loadState = InvitationLoadState.SESSION_ENDED)
      }

  init {
    session.observe()
  }

  /** Checks whether invitation actions still belong to the original account. */
  fun isSessionActive(): Boolean = session.isCurrent()

  /** Loads the friends and invitations again and clears the last error. */
  fun refresh() = refresh(clearActionError = true)

  /** Loads them again when the screen returns, keeping the last error shown. */
  fun refreshOnResume() = refresh(clearActionError = false)

  private fun refresh(clearActionError: Boolean) = session.runExclusive {
    if (clearActionError) {
      mutableState.update { it.copy(actionError = null) }
    }
    reload()
  }

  /** Invites the friend [userId] to the trip. */
  fun send(userId: String) {
    val state = uiState.value
    if (!state.canAct || state.isFull) return

    val row = state.friends.firstOrNull { it.userId == userId } ?: return

    if (row.isMember || row.pendingKey != null || userId == currentUserId) return

    change(row) {
      val sent = service.sendDirectInvitation(tripId, userId)
      sent.key
    }
  }

  /** Withdraws the invitation [key] sent to [userId]. */
  fun revoke(userId: String, key: DirectInvitationKey) {
    val state = uiState.value
    if (!state.canAct) return

    val row = state.friends.firstOrNull { it.userId == userId } ?: return

    if (row.isMember || row.pendingKey != key) return

    change(row) {
      service.revokeDirectInvitation(key)
      null
    }
  }

  private fun change(
      row: InviteFriendRow,
      action: suspend () -> DirectInvitationKey?,
  ) = session.runExclusive {
    mutableState.update { it.copy(processingUserId = row.userId, actionError = null) }

    try {
      val pending = action()
      if (!session.isCurrent()) return@runExclusive

      // Keep the acknowledged change even if the following read fails.
      mutableState.update { it.withPendingKey(row.userId, pending) }
    } catch (error: Exception) {
      rethrowIfCancelled(error)

      if (session.isCurrent()) {
        mutableState.update { it.copy(actionError = invitationActionError(error)) }
      }
    }

    // Reconcile both known writes and ambiguous failures with current server eligibility.
    if (session.isCurrent()) reload()
  }

  private fun InviteFriendsUiState.withPendingKey(userId: String, pending: DirectInvitationKey?) =
      copy(friends = friends.map { if (it.userId == userId) it.copy(pendingKey = pending) else it })

  /** A cancelled scope must stop; any other failure is handled by the caller. */
  private suspend fun rethrowIfCancelled(error: Exception) {
    if (error is CancellationException) currentCoroutineContext().ensureActive()
  }

  private suspend fun reload() {
    mutableState.update { it.copy(loadState = InvitationLoadState.LOADING) }

    try {
      val trip = tripRepository.getTrip(tripId)
      if (!session.isCurrent()) return

      if (trip == null || !trip.isOrganizer(currentUserId)) {
        throw InvitationException.NotAllowed()
      }

      val (friends, sent) = loadFriendsAndInvitations()
      if (!session.isCurrent()) return

      val ids = friends.mapNotNull { it.otherUserId(currentUserId) }.toSet()
      val profiles = loadProfiles(ids)
      if (!session.isCurrent()) return

      val members = trip.memberIds.toSet()
      val rows = inviteRows(ids, members, sent.associateBy { it.inviteeUserId }, profiles)

      mutableState.update {
        it.copy(
            loadState = InvitationLoadState.READY,
            friends = rows,
            isFull = members.size >= MAX_GROUP_TRAVELER_COUNT,
            processingUserId = null,
        )
      }
    } catch (error: Exception) {
      rethrowIfCancelled(error)
      if (!session.isCurrent()) return

      mutableState.update { it.afterFailedReload(error) }
    }
  }

  private suspend fun loadFriendsAndInvitations() = coroutineScope {
    val relationships = async { friendRepository.getFriends() }
    val invitations = async { service.listSentInvitations(tripId) }
    relationships.await() to invitations.await()
  }

  private suspend fun loadProfiles(ids: Set<String>): Map<String, User> =
      try {
        if (ids.isEmpty()) emptyMap() else userRepository.getUsers(ids).associateBy { it.uid }
      } catch (cancelled: CancellationException) {
        currentCoroutineContext().ensureActive()
        emptyMap()
      } catch (_: Exception) {
        // Missing profiles must not hide established friendships.
        emptyMap()
      }

  private fun inviteRows(
      ids: Set<String>,
      members: Set<String>,
      pending: Map<String, OutgoingTripInvitation>,
      profiles: Map<String, User>,
  ): List<InviteFriendRow> =
      ids.map { id ->
            InviteFriendRow(
                userId = id,
                name = profiles[id]?.displayName?.takeIf { it.isNotBlank() },
                photoUrl = profiles[id]?.profilePictureUrl?.takeIf { it.isNotBlank() },
                isMember = id in members,
                pendingKey = pending[id]?.key?.takeUnless { id in members },
            )
          }
          .sortedWith(
              compareBy({ it.name == null }, { it.name.orEmpty().lowercase() }, { it.userId })
          )

  private fun InviteFriendsUiState.afterFailedReload(error: Exception) =
      if (error is InvitationException.NotAllowed) {
        InviteFriendsUiState(loadState = InvitationLoadState.NOT_ALLOWED, actionError = actionError)
      } else {
        // A failed refresh must never make stale rows actionable.
        copy(loadState = InvitationLoadState.FAILED, processingUserId = null)
      }

  companion object {
    /** Creates a ViewModel scoped to the trip and its current account. */
    fun factory(
        tripId: String,
        currentUserId: String,
        service: TripInvitationService,
        friendRepository: FriendRepository,
        tripRepository: TripRepository,
        userRepository: UserRepository,
        authRepository: AuthRepository,
    ): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        InviteFriendsViewModel(
            tripId,
            currentUserId,
            service,
            friendRepository,
            tripRepository,
            userRepository,
            authRepository,
        )
      }
    }
  }
}
