// AI assistance was used for implementation support.
package com.swent.roamigo.ui.friends

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.observeForAccount
import com.swent.roamigo.model.friends.FriendRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Exposes whether the signed-in account has pending incoming friend requests. */
internal class PendingFriendRequestsViewModel(
    authRepository: AuthRepository,
    friendRepository: FriendRepository,
) : ViewModel() {
  val hasPending: StateFlow<Boolean> =
      authRepository
          .observeForAccount(defaultValue = false) { userId ->
            friendRepository.observeIncomingRequests().map { requests ->
              requests.any { it.recipientUserId == userId }
            }
          }
          .stateIn(
              viewModelScope,
              SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
              false,
          )

  companion object {
    fun factory(
        authRepository: AuthRepository,
        friendRepository: FriendRepository,
    ): ViewModelProvider.Factory = viewModelFactory {
      initializer { PendingFriendRequestsViewModel(authRepository, friendRepository) }
    }
  }
}
