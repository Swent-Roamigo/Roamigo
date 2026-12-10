// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip

import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.authentication.AuthRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Owns the trip models for the life of its navigation entry, including while another page is open.
 */
internal class TripScopeStore(auth: AuthRepository) : ViewModel() {
  // Identity distinguishes a new session even if the same user signs out and back in.
  /** The account the store belongs to. Each sign-in is a new session, even for the same user. */
  class Session(val userId: String?)

  private val _session = MutableStateFlow(Session(auth.getCurrentUser()?.uid))
  val session = _session.asStateFlow()
  private var owner: TripScopeOwner? = null
  private var generation = 0

  init {
    viewModelScope.launch {
      auth.observeCurrentUser().collect { account ->
        if (account?.uid != _session.value.userId) {
          clearScope()
          _session.value = Session(account?.uid)
        }
      }
    }
  }

  /**
   * The owner of the models of trip [tripId], created on first use. Opening another trip clears the
   * previous one.
   */
  fun ownerFor(tripId: String, entry: ViewModelStoreOwner): TripScopeOwner {
    val account = checkNotNull(_session.value.userId)
    owner
        ?.takeIf { it.tripId == tripId }
        ?.let {
          return it
        }
    clearScope()
    val extras = (entry as? HasDefaultViewModelProviderFactory)?.defaultViewModelCreationExtras
    return TripScopeOwner(tripId, "$tripId:$account:$generation", extras ?: CreationExtras.Empty)
        .also { owner = it }
  }

  private fun clearScope() {
    owner?.viewModelStore?.clear()
    owner = null
    generation++
  }

  override fun onCleared() = clearScope()

  companion object {
    fun factory(authRepository: AuthRepository) = viewModelFactory {
      initializer { TripScopeStore(authRepository) }
    }
  }
}

/** Owns what is scoped to one trip screen and clears it when the screen's entry is removed. */
internal class TripScopeOwner(
    val tripId: String,
    val saveKey: String,
    // Photo capture still uses the navigation entry's saved-state registry across process death.
    override val defaultViewModelCreationExtras: CreationExtras,
) : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
  override val viewModelStore = ViewModelStore()
}
