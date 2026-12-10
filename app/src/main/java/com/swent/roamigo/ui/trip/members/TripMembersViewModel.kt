// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.members

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.swent.roamigo.model.trip.TripDeletionException
import com.swent.roamigo.model.trip.TripDeletionService
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.inviting.InvitationException
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.model.trip.isOrganizer
import com.swent.roamigo.model.users.UserRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One person on the trip. A blank [name] means the profile could not be resolved. */
data class TripMemberUiModel(val userId: String, val name: String, val isOrganiser: Boolean)

/** Presentation state of the Members screen. */
sealed interface TripMembersUiState {
  /** The members are being loaded. */
  data object Loading : TripMembersUiState

  /** The members could not be loaded. */
  data object Error : TripMembersUiState

  /** The loaded members and what the user may do with them. */
  data class Loaded(
      val members: List<TripMemberUiModel>,
      val canInvite: Boolean = false,
      /** Whether the signed-in user is the organiser, who alone can remove other members. */
      val canRemove: Boolean = false,
      /** The member whose removal is in progress, so their row and the others stay disabled. */
      val removingUserId: String? = null,
      /** The last removal failed and its message has not been dismissed yet. */
      val removalFailed: Boolean = false,
      val canDelete: Boolean = false,
  ) : TripMembersUiState
}

/** Where the owner's deletion of the trip stands. */
sealed interface TripDeletionUiState {
  /** Nothing is asked or running. */
  data object Idle : TripDeletionUiState

  /** The owner is asked to confirm. */
  data object Confirming : TripDeletionUiState

  /** The deletion was sent and has not answered yet. */
  data object Deleting : TripDeletionUiState

  /** The deletion failed; [notAllowed] tells the user is no longer the owner. */
  data class Failed(val notAllowed: Boolean) : TripDeletionUiState

  /** The trip no longer exists; the screen leaves. */
  data object Deleted : TripDeletionUiState
}

/**
 * Loads who belongs to a trip and their role.
 *
 * Location-sharing status is deliberately not exposed here, since it is not shared with other
 * members through this screen.
 */
class TripMembersViewModel(
    private val tripId: String,
    private val tripRepository: TripRepository,
    private val userRepository: UserRepository,
    private val invitationService: TripInvitationService,
    private val currentUserId: String? = null,
    private val currentUserName: String? = null,
    private val deletionService: TripDeletionService? = null,
) : ViewModel() {
  private val _uiState = MutableStateFlow<TripMembersUiState>(TripMembersUiState.Loading)
  val uiState: StateFlow<TripMembersUiState> = _uiState.asStateFlow()
  private val _deletion = MutableStateFlow<TripDeletionUiState>(TripDeletionUiState.Idle)
  val deletion: StateFlow<TripDeletionUiState> = _deletion.asStateFlow()
  private var loadJob: Job? = null
  private var hasResumed = false

  init {
    load()
  }

  /** Refreshes members unless a removal is in progress. */
  fun retry() {
    val current = _uiState.value as? TripMembersUiState.Loaded
    if (current?.removingUserId != null) return
    load()
  }

  /** Initial entry already loads members; subsequent resumes reconcile membership changes. */
  fun refreshOnResume() {
    if (hasResumed) retry()
    hasResumed = true
  }

  private fun load() {
    loadJob?.cancel()
    loadJob = viewModelScope.launch {
      _uiState.value = TripMembersUiState.Loading
      _uiState.value =
          try {
            // The trip and its members do not depend on each other, so they load together.
            val (trip, members) =
                coroutineScope {
                  val trip = async { tripRepository.getTrip(tripId) }
                  val members = async { tripRepository.getMembersForTrip(tripId) }
                  trip.await() to members.await()
                }
            // A missing trip (deleted, or the user is not a member) is a failure, not an empty
            // list.
            checkNotNull(trip) { "Trip $tripId was not found" }
            val ids = members.map { it.userId }.distinct()
            val names = userRepository.getUsers(ids.toSet()).associate { it.uid to it.displayName }
            currentCoroutineContext().ensureActive()
            TripMembersUiState.Loaded(
                members = ids.map { TripMemberUiModel(it, nameOf(it, names), it == trip.ownerId) },
                canInvite = trip.isOrganizer(currentUserId),
                canRemove = trip.isOrganizer(currentUserId),
                canDelete = deletionService != null && trip.isOrganizer(currentUserId),
            )
          } catch (exception: CancellationException) {
            throw exception
          } catch (exception: Exception) {
            currentCoroutineContext().ensureActive()
            TripMembersUiState.Error
          }
    }
  }

  /** Asks the owner to confirm the deletion of the trip. */
  fun requestDeletion() {
    if (_deletion.value == TripDeletionUiState.Idle)
        _deletion.value = TripDeletionUiState.Confirming
  }

  /** Closes the confirmation; a deletion already sent goes on. */
  fun dismissDeletion() {
    if (
        _deletion.value == TripDeletionUiState.Confirming ||
            _deletion.value is TripDeletionUiState.Failed
    ) {
      _deletion.value = TripDeletionUiState.Idle
    }
  }

  /** Deletes the trip once confirmed, or tries again after a failure the server did not refuse. */
  fun confirmDeletion() {
    val service = deletionService ?: return
    val current = _deletion.value
    val retryable = current is TripDeletionUiState.Failed && !current.notAllowed
    if (current != TripDeletionUiState.Confirming && !retryable) return
    _deletion.value = TripDeletionUiState.Deleting
    viewModelScope.launch {
      _deletion.value =
          try {
            service.deleteTrip(tripId)
            TripDeletionUiState.Deleted
          } catch (exception: TripDeletionException) {
            TripDeletionUiState.Failed(exception is TripDeletionException.NotAllowed)
          }
    }
  }

  /**
   * Takes [userId] off the trip and drops them from the list. One removal runs at a time, and a
   * failure keeps the member on the list with [removalFailed] set. When the backend says the user
   * may not remove people any more, the screen is reloaded instead, so it stops offering Remove.
   */
  fun removeMember(userId: String) {
    val current = _uiState.value as? TripMembersUiState.Loaded ?: return
    if (!current.canRemove || current.removingUserId != null) return
    _uiState.value = current.copy(removingUserId = userId, removalFailed = false)
    viewModelScope.launch {
      try {
        invitationService.removeMember(tripId, userId)
      } catch (exception: CancellationException) {
        updateLoaded { it.copy(removingUserId = null) }
        throw exception
      } catch (exception: Exception) {
        if (exception is InvitationException.NotAllowed) {
          load()
        } else {
          updateLoaded { it.copy(removingUserId = null, removalFailed = true) }
        }
        return@launch
      }
      // The list is not reloaded: a failing read must not turn a removal that worked into an error.
      updateLoaded {
        it.copy(
            members = it.members.filterNot { member -> member.userId == userId },
            removingUserId = null,
        )
      }
    }
  }

  /** Applies [transform] unless the screen has moved on to loading or failed in the meantime. */
  private fun updateLoaded(transform: (TripMembersUiState.Loaded) -> TripMembersUiState.Loaded) =
      _uiState.update {
        (it as? TripMembersUiState.Loaded)?.let(transform) ?: it
      }

  /** Hides the failure message once the user has seen it. */
  fun dismissRemovalFailure() {
    (_uiState.value as? TripMembersUiState.Loaded)?.let {
      _uiState.value = it.copy(removalFailed = false)
    }
  }

  /**
   * The profile name, or for the signed-in user the account's own name when the profile source does
   * not know them yet, so that they never appear as an unknown traveller.
   */
  private fun nameOf(userId: String, profileNames: Map<String, String>): String {
    val profile = profileNames[userId]
    if (!profile.isNullOrBlank()) return profile
    return if (userId == currentUserId) currentUserName.orEmpty() else ""
  }

  companion object {
    fun factory(
        tripId: String,
        tripRepository: TripRepository,
        userRepository: UserRepository,
        invitationService: TripInvitationService,
        currentUserId: String? = null,
        currentUserName: String? = null,
        deletionService: TripDeletionService? = null,
    ): ViewModelProvider.Factory =
        object : ViewModelProvider.Factory {
          @Suppress("UNCHECKED_CAST")
          override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(TripMembersViewModel::class.java))
            return TripMembersViewModel(
                tripId,
                tripRepository,
                userRepository,
                invitationService,
                currentUserId,
                currentUserName,
                deletionService,
            )
                as T
          }
        }
  }
}
