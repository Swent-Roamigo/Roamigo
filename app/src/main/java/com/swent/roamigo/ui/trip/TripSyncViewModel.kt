// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.sync.TripSentWork
import com.swent.roamigo.model.sync.TripSyncRepository
import com.swent.roamigo.model.sync.TripSyncState
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Follows how far one trip's offline work has reached the server, for the trip header, the Plan
 * banner and the confirmation shown after a reconnect.
 *
 * It belongs to one trip, account and session, like the other models of [TripScopeOwner]. It keeps
 * following the trip across a rotation and in the background, so a sync that ends meanwhile is
 * still confirmed.
 */
internal class TripSyncViewModel(
    private val tripId: String,
    private val repository: TripSyncRepository,
) : ViewModel() {
  // Shared, so the header and the confirmation follow the same states and the queues are read once.
  // Not a StateFlow: it could skip a short offline period, and the confirmation that follows it.
  private val states =
      repository.observe(tripId).shareIn(viewModelScope, SharingStarted.Lazily, replay = 1)

  private val _confirmation = MutableStateFlow<TripSentWork?>(null)

  /** What was sent since the user was last told, or `null` when there is nothing to tell. */
  val confirmation: StateFlow<TripSentWork?> = _confirmation.asStateFlow()

  // Started before syncState, which would otherwise start the sharing first: the confirmation needs
  // every state, the header only the latest.
  init {
    viewModelScope.launch {
      repository.confirmations(tripId, states).collect { sent ->
        // Added to one not shown yet, so a second pass during the snackbar is not lost.
        _confirmation.update { it?.plus(sent) ?: sent }
      }
    }
  }

  /** The trip's sync state, or `null` until it is first known. */
  val syncState: StateFlow<TripSyncState?> =
      states.stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = null)

  /**
   * Forgets the confirmation [shown] once the user was told, so it is not told again. One that has
   * grown since is kept, so the work added to it is still told.
   */
  fun onConfirmationShown(shown: TripSentWork) {
    _confirmation.compareAndSet(shown, null)
    viewModelScope.launch {
      try {
        repository.acknowledgeConfirmation(tripId, shown)
      } catch (error: IOException) {
        Log.w("TripSyncViewModel", "Could not acknowledge activity sync confirmation", error)
      }
    }
  }

  companion object {
    fun factory(tripId: String, repository: TripSyncRepository) = viewModelFactory {
      initializer { TripSyncViewModel(tripId, repository) }
    }
  }
}
