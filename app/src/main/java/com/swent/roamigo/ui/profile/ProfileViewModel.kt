// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.profile

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.observeForAccount
import com.swent.roamigo.model.location.LocationRepository
import com.swent.roamigo.model.location.LocationSharingException
import com.swent.roamigo.model.notification.NotificationRepository
import com.swent.roamigo.model.users.User
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Everything the profile screen shows; [email] and [friendCount] are not part of [User]. [email] is
 * null when the account has none. [signingOut] is true while sign-out is in progress, including
 * clearing downloaded data, which can take several seconds while offline.
 */
data class ProfileUiState(
    val user: User,
    val email: String?,
    val friendCount: Int,
    val signedOut: Boolean = false,
    val signingOut: Boolean = false,
    @StringRes val errorMessageRes: Int? = null,
)

/**
 * Exposes the profile and unread notifications for the account that opened it, and handles
 * sign-out. The friend count is a placeholder until friends have a source.
 *
 * @param locationRepository The app-wide instance, so that sign-out stops the sharings it runs.
 *   Sharing is stopped before signing out because only a signed-in user can remove their published
 *   positions; otherwise they stay visible to trip members until the server purges them as stale.
 */
class ProfileViewModel(
    private val authRepository: AuthRepository,
    notificationRepository: NotificationRepository,
    private val locationRepository: LocationRepository,
    private val endSession: suspend () -> Result<Unit> = { authRepository.signOut() },
) : ViewModel() {
  private val _uiState = MutableStateFlow(authRepository.getCurrentUser().toProfileState())
  val uiState: StateFlow<ProfileUiState> = _uiState.asStateFlow()

  /** Unread count for this profile, or zero on account change or observation failure. */
  val unreadCount: StateFlow<Int> =
      observeUnreadCount(notificationRepository)
          .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), 0)

  private fun observeUnreadCount(repository: NotificationRepository): Flow<Int> {
    val profileOwner = _uiState.value.user.uid
    if (profileOwner.isEmpty()) return flowOf(0)
    return authRepository.observeForAccount(defaultValue = 0, requiredUserId = profileOwner) {
      repository.observeUnreadCount()
    }
  }

  /** Ends the current session; navigation reacts only after successful sign-out. */
  fun signOut() {
    if (_uiState.value.signedOut || _uiState.value.signingOut) return
    _uiState.value = _uiState.value.copy(signingOut = true, errorMessageRes = null)
    viewModelScope.launch {
      try {
        locationRepository.stopAllSharing()
      } catch (error: LocationSharingException) {
        Log.w("ProfileViewModel", "Could not stop location sharing before sign-out", error)
      }
      val result = endSession()
      result.exceptionOrNull()?.let { Log.w("ProfileViewModel", "Sign-out failed", it) }
      _uiState.value =
          _uiState.value.copy(
              signingOut = false,
              signedOut = result.isSuccess,
              errorMessageRes = R.string.profile_sign_out_failed.takeIf { result.isFailure },
          )
    }
  }

  companion object {
    const val FALLBACK_NAME = "Traveler"
    const val PLACEHOLDER_FRIEND_COUNT = 4

    fun factory(
        authRepository: AuthRepository,
        notificationRepository: NotificationRepository,
        locationRepository: LocationRepository,
        endSession: suspend () -> Result<Unit> = { authRepository.signOut() },
    ): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        ProfileViewModel(authRepository, notificationRepository, locationRepository, endSession)
      }
    }
  }

  private fun AuthenticatedUser?.toProfileState() =
      ProfileUiState(
          user =
              User(
                  uid = this?.uid.orEmpty(),
                  displayName = this?.displayName?.takeIf { it.isNotBlank() } ?: FALLBACK_NAME,
                  profilePictureUrl = this?.photoUrl,
              ),
          email = this?.email,
          friendCount = PLACEHOLDER_FRIEND_COUNT,
      )
}
