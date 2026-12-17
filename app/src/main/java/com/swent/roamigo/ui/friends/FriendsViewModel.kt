// AI assistance was used for implementation support.
package com.swent.roamigo.ui.friends

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.friends.FriendRepository
import com.swent.roamigo.model.friends.FriendRepositoryException
import com.swent.roamigo.model.friends.FriendRequest
import com.swent.roamigo.model.friends.Friendship
import com.swent.roamigo.model.friends.otherUserId
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What could not be loaded on the Friends screen: the relationships, the profiles behind them, or
 * the session itself.
 */
enum class FriendsLoadError {
  RELATIONSHIPS,
  PROFILES,
  SESSION,
}

/** What the user can do with a friend or a request. */
enum class FriendsAction {
  ACCEPT,
  DECLINE,
  CANCEL,
  REMOVE,
}

/** Why a friends action failed. */
enum class FriendsActionFailureReason {
  CONFLICT,
  NETWORK,
  PERMISSION,
  OTHER,
}

/**
 * Describes a failed friendship action for the UI.
 *
 * [reason] is currently classified only for [FriendsAction.CANCEL]. Other actions use
 * [FriendsActionFailureReason.OTHER].
 */
data class FriendsActionFailure(
    val relationshipId: String,
    val action: FriendsAction,
    val reason: FriendsActionFailureReason = FriendsActionFailureReason.OTHER,
)

/**
 * Live relationship data, separate from the existing screen's travel-statistic presentation models.
 * Missing entries in [profiles] mean the profile is unavailable; the relationship is still present.
 * Errors are categories for the UI to translate with resources, never backend diagnostic strings.
 */
data class FriendsState(
    val friends: List<Friendship> = emptyList(),
    val incomingRequests: List<FriendRequest> = emptyList(),
    val outgoingRequests: List<FriendRequest> = emptyList(),
    val profiles: Map<String, User> = emptyMap(),
    val sharedTrips: Map<String, SharedTrip> = emptyMap(),
    val friendCount: Int? = null,
    val friendCountUnavailable: Boolean = false,
    val hasMoreFriends: Boolean = false,
    val isLoadingMoreFriends: Boolean = false,
    val isLoading: Boolean = true,
    val loadError: FriendsLoadError? = null,
    val processingIds: Set<String> = emptySet(),
    val actionFailure: FriendsActionFailure? = null,
)

/**
 * Manages friends for one account. Recreate this ViewModel when [currentUserId] changes. Repository
 * observations own the relationship state; successful actions do not optimistically remove requests
 * or add friendships before those observations confirm the change.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FriendsViewModel(
    private val friendRepository: FriendRepository,
    private val userRepository: UserRepository,
    private val authRepository: AuthRepository,
    private val currentUserId: String,
    private val tripRepository: TripRepository,
    private val clock: Clock = Clock.systemDefaultZone(),
) : ViewModel() {
  private val _uiState = MutableStateFlow(FriendsState())
  val uiState: StateFlow<FriendsState> = _uiState.asStateFlow()
  private val friendLimit = MutableStateFlow(FRIEND_PAGE_SIZE)
  private var observationJob: Job? = null
  private var countJob: Job? = null
  private var sharedTripsJob: Job? = null
  private var userTrips: List<Trip>? = null
  private var sharedFriendIds: Set<String> = emptySet()
  private var sessionJob: Job? = null
  private val actionJobs = mutableMapOf<String, Job>()

  init {
    observeSession()
    observe()
  }

  /** Restarts failed observation/profile loading. An ended session needs a new ViewModel. */
  fun retry() {
    if (
        _uiState.value.loadError in setOf(FriendsLoadError.RELATIONSHIPS, FriendsLoadError.PROFILES)
    ) {
      observe()
    }
  }

  /**
   * Shows more friends: twice as many as now, so a long list is reached in a few steps. Ignored
   * while a larger page is still loading, so repeated taps do not keep doubling the limit.
   */
  fun showMoreFriends() {
    val state = _uiState.value
    if (!state.hasMoreFriends || state.isLoadingMoreFriends) return
    _uiState.update { it.copy(isLoadingMoreFriends = true) }
    friendLimit.update { it * 2 }
  }

  /**
   * Reads the friend total again. A friend removed outside the loaded page, for example by the
   * other person, sends no snapshot, so the screen asks again whenever it comes back.
   */
  fun refreshFriendCount() {
    val state = _uiState.value
    if (state.isLoading || state.loadError == FriendsLoadError.SESSION) return
    requestFriendCount()
  }

  /** Accepts the incoming friend request [requestId]. */
  fun acceptRequest(requestId: String) = respond(requestId, FriendsAction.ACCEPT)

  /** Declines the incoming friend request [requestId]. */
  fun declineRequest(requestId: String) = respond(requestId, FriendsAction.DECLINE)

  private fun respond(requestId: String, action: FriendsAction) {
    val request =
        _uiState.value.incomingRequests.find {
          it.uid == requestId && it.recipientUserId == currentUserId
        } ?: return
    performAction(requestId, action) {
      if (action == FriendsAction.ACCEPT) {
        friendRepository.acceptFriendRequest(request.senderUserId, request.uid)
      } else {
        friendRepository.declineFriendRequest(request.senderUserId, request.uid)
      }
    }
  }

  /** Ends the friendship [friendshipId]. */
  fun removeFriend(friendshipId: String) {
    val friendship = _uiState.value.friends.find { it.uid == friendshipId } ?: return
    val otherUserId = friendship.otherUserId(currentUserId) ?: return
    performAction(friendshipId, FriendsAction.REMOVE) {
      friendRepository.removeFriend(otherUserId, friendship.uid)
    }
  }

  /** Acknowledges [failure] only while it is still the current action failure. */
  fun dismissActionFailure(failure: FriendsActionFailure) {
    _uiState.update { if (it.actionFailure == failure) it.copy(actionFailure = null) else it }
  }

  private fun observeSession() {
    val job =
        viewModelScope.launch(start = CoroutineStart.LAZY) {
          try {
            authRepository.observeCurrentUser().requireSession().collect { user ->
              if (user?.uid != currentUserId) endSession()
            }
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            endSession()
          }
        }
    // Register before collection can immediately report a signed-out account.
    sessionJob = job
    job.start()
  }

  private fun observe() {
    if (_uiState.value.loadError == FriendsLoadError.SESSION) return
    val previous = observationJob
    previous?.cancel()
    _uiState.update { it.copy(isLoading = true, loadError = null) }
    observationJob = viewModelScope.launch {
      previous?.join()
      try {

        userRepository.ensureCurrentUser(currentUserId)

        friendLimit
            .flatMapLatest { limit ->
              friendRepository.observeRelationshipSnapshots(limit).map { limit to it }
            }
            .collectLatest { (_, snapshot) ->
              val ids =
                  publishRelationships(
                      snapshot.friends,
                      snapshot.incoming,
                      snapshot.outgoing,
                  )
              loadProfiles(ids)
              requestSharedTrips(ids)
              requestFriendCount()
            }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        if (error.isSessionFailure()) endSession()
        else
            _uiState.update {
              it.copy(
                  isLoading = false,
                  isLoadingMoreFriends = false,
                  loadError = FriendsLoadError.RELATIONSHIPS,
              )
            }
      }
    }
  }

  private fun publishRelationships(
      friends: List<Friendship>,
      incoming: List<FriendRequest>,
      outgoing: List<FriendRequest>,
  ): Set<String> {
    val ids =
        (friends.mapNotNull { it.otherUserId(currentUserId) } +
                incoming.map { it.senderUserId } +
                outgoing.map { it.recipientUserId })
            .toSet() - currentUserId
    _uiState.update {
      it.copy(
          friends = friends,
          incomingRequests = incoming,
          outgoingRequests = outgoing,
          profiles = it.profiles.filterKeys { id -> id in ids },
          isLoading = false,
          // Only the newest limit is observed, so any snapshot is the page that was asked for.
          isLoadingMoreFriends = false,
          loadError = null,
      )
    }
    return ids
  }

  // The total is always counted: a page that is not full can still be a stale cached one, so its
  // size says nothing about how many friends there are. A failed count leaves the total unknown
  // (the screen says so) and offers more whenever the page is full.
  //
  // Snapshots and refreshes share this one job: a newer request cancels the older one, so an older
  // page's result can never overwrite a newer state.
  private fun requestFriendCount() {
    countJob?.cancel()
    countJob = viewModelScope.launch {
      val total =
          try {
            friendRepository.countFriends()
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            null
          }
      // Compare with the page as it is when the answer arrives, not as it was when asked.
      _uiState.update {
        it.copy(
            friendCount = total,
            friendCountUnavailable = total == null,
            hasMoreFriends =
                if (total != null) total > it.friends.size
                else it.friends.size >= friendLimit.value,
        )
      }
    }
  }

  private suspend fun loadProfiles(ids: Set<String>) {
    try {
      val profiles =
          if (ids.isEmpty()) emptyMap()
          else userRepository.getUsers(ids).filter { it.uid in ids }.associateBy { it.uid }
      _uiState.update { it.copy(profiles = profiles) }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      if (error.isSessionFailure()) throw error
      _uiState.update { it.copy(loadError = FriendsLoadError.PROFILES) }
    }
  }

  // The user's trips are read once per session: paging through more friends only re-derives the
  // names from them, and the lookup runs in its own job so it never holds back the friend count.
  // A failed lookup only leaves the rows without a trip line and is retried on the next snapshot.
  private fun requestSharedTrips(friendIds: Set<String>) {
    sharedFriendIds = friendIds
    userTrips?.let {
      return publishSharedTripNames(it)
    }
    if (sharedTripsJob?.isActive == true) return
    sharedTripsJob = viewModelScope.launch {
      val trips =
          try {
            tripRepository.getTrips()
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            return@launch
          }
      userTrips = trips
      publishSharedTripNames(trips)
    }
  }

  private fun publishSharedTripNames(trips: List<Trip>) {
    val shared = sharedTrips(trips, sharedFriendIds, LocalDate.now(clock), clock.zone)
    _uiState.update { it.copy(sharedTrips = shared) }
  }

  private fun performAction(id: String, action: FriendsAction, operation: suspend () -> Unit) {
    val state = _uiState.value
    if (state.loadError == FriendsLoadError.SESSION || id in state.processingIds) return
    _uiState.update { it.copy(processingIds = it.processingIds + id, actionFailure = null) }
    // Register before starting: a repository may finish synchronously on Main.immediate.
    val job =
        viewModelScope.launch(start = CoroutineStart.LAZY) {
          try {
            userRepository.ensureCurrentUser(currentUserId)
            operation()
            awaitActionConfirmation(id, action)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (error: Exception) {
            if (error.isSessionFailure()) {
              endSession()
            } else {
              val reason =
                  if (action == FriendsAction.CANCEL) error.toCancellationFailureReason()
                  else FriendsActionFailureReason.OTHER

              _uiState.update { it.copy(actionFailure = FriendsActionFailure(id, action, reason)) }
            }
          } finally {
            actionJobs.remove(id)
            _uiState.update { it.copy(processingIds = it.processingIds - id) }
          }
        }
    actionJobs[id] = job
    job.start()
  }

  private suspend fun awaitActionConfirmation(id: String, action: FriendsAction) {
    // Keep stale controls disabled until observation catches up, including after load retry.
    _uiState.first { state ->
      when (action) {
        FriendsAction.ACCEPT,
        FriendsAction.DECLINE -> state.incomingRequests.none { it.uid == id }
        FriendsAction.CANCEL -> state.outgoingRequests.none { it.uid == id }

        FriendsAction.REMOVE -> state.friends.none { it.uid == id }
      }
    }
  }

  /** Withdraws the friend request [requestId] that the user sent. */
  fun cancelRequest(requestId: String) {
    val request =
        _uiState.value.outgoingRequests.find {
          it.uid == requestId && it.senderUserId == currentUserId
        } ?: return

    performAction(requestId, FriendsAction.CANCEL) {
      friendRepository.cancelFriendRequest(
          request.recipientUserId,
          request.uid,
      )
    }
  }

  private fun Exception.toCancellationFailureReason(): FriendsActionFailureReason =
      when (this) {
        is FriendRepositoryException.Conflict -> FriendsActionFailureReason.CONFLICT

        is FriendRepositoryException.Network -> FriendsActionFailureReason.NETWORK

        is FriendRepositoryException.PermissionDenied -> FriendsActionFailureReason.PERMISSION

        else -> FriendsActionFailureReason.OTHER
      }

  private fun endSession() {
    sessionJob?.cancel()
    observationJob?.cancel()
    countJob?.cancel()
    sharedTripsJob?.cancel()
    userTrips = null
    actionJobs.values.toList().forEach { it.cancel() }
    _uiState.value = FriendsState(isLoading = false, loadError = FriendsLoadError.SESSION)
  }

  companion object {
    fun factory(
        friendRepository: FriendRepository,
        userRepository: UserRepository,
        authRepository: AuthRepository,
        currentUserId: String,
        tripRepository: TripRepository,
    ): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        FriendsViewModel(
            friendRepository,
            userRepository,
            authRepository,
            currentUserId,
            tripRepository,
        )
      }
    }
  }
}

/** How many friends the first screen loads. */
internal const val FRIEND_PAGE_SIZE = 30
