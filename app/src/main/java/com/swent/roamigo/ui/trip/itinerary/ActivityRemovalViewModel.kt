// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.itinerary

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.HeldActivityRemoval
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * An activity the user removed, still restorable with Undo.
 *
 * @property tripId the trip the activity belongs to.
 * @property activityId the removed activity.
 * @property name the activity name, shown in the confirmation.
 */
data class PendingActivityRemoval(val tripId: String, val activityId: String, val name: String)

/**
 * The removals the plan hides, and what it tells about them.
 *
 * @property pending the removals that can still be undone, oldest first. The plan hides them.
 * @property storing the removals whose Undo window ended and that are being stored. They can no
 *   longer be undone, since the delete may already be committed, and the plan keeps hiding them.
 * @property removed the removals already stored. The plan keeps hiding them, so an activity does
 *   not reappear before its live update arrives.
 * @property failedRemoval a removal that could not be stored, so its activity is shown again; kept
 *   until [ActivityRemovalViewModel.consumeFailure].
 */
data class ActivityRemovalUiState(
    val pending: List<PendingActivityRemoval> = emptyList(),
    val storing: List<PendingActivityRemoval> = emptyList(),
    val removed: List<PendingActivityRemoval> = emptyList(),
    val failedRemoval: PendingActivityRemoval? = null,
) {
  /** The activities of [tripId] the plan must not show. */
  fun hiddenActivityIds(tripId: String): Set<String> =
      (pending + storing + removed)
          .filter { it.tripId == tripId }
          .mapTo(mutableSetOf()) { it.activityId }

  /**
   * What the plan of [tripId] tells: the latest removal that can still be undone first, since its
   * Undo only lasts a few seconds, then a failure, or `null` when there is nothing to tell.
   */
  fun messageFor(tripId: String): RemovalMessage? =
      pending.lastOrNull { it.tripId == tripId }?.let { RemovalMessage.Undoable(it) }
          ?: failedRemoval
              ?.takeIf { it.tripId == tripId }
              // A failed Undo keeps its activity removed, while a failed removal shows it again.
              ?.let { RemovalMessage.Failed(it, undo = it in removed) }
}

/** What the plan tells about a removed activity. */
sealed interface RemovalMessage {
  /** The removal the message is about. */
  val removal: PendingActivityRemoval

  /** The removal of [removal] can still be undone. */
  data class Undoable(override val removal: PendingActivityRemoval) : RemovalMessage

  /** [removal] could not be stored and is shown again, or, when [undo], could not be undone. */
  data class Failed(override val removal: PendingActivityRemoval, val undo: Boolean = false) :
      RemovalMessage
}

/**
 * Holds removed activities for a short time before removing them for good, so the user can Undo.
 *
 * It outlives the activity form and the trip screen, so it is created once for the whole app:
 * leaving the trip during the Undo window still removes the activity. The repository saves each
 * removal with its deadline, so a removal held when the app closes can still be undone after a
 * restart, and is completed by the background sync once its deadline has passed.
 */
class ActivityRemovalViewModel(
    private val repository: ActivityRepository,
    private val auth: AuthRepository? = null,
    private val clock: Clock = Clock.systemUTC(),
) : ViewModel() {
  private val _uiState = MutableStateFlow(ActivityRemovalUiState())
  /** The removals the plan hides and offers to undo. */
  val uiState: StateFlow<ActivityRemovalUiState> = _uiState.asStateFlow()

  private val timers = mutableMapOf<String, Job>()
  private val _accountId = MutableStateFlow(auth?.getCurrentUser()?.uid)
  val accountId = _accountId.asStateFlow()

  init {
    if (auth != null) {
      viewModelScope.launch {
        auth.observeCurrentUser().collect { account ->
          if (_accountId.value != account?.uid) {
            timers.values.forEach { it.cancel() }
            timers.clear()
            _uiState.value = ActivityRemovalUiState()
            _accountId.value = account?.uid
          }
        }
      }
    }
  }

  /** Whether [account] is still signed in and its removals are the ones held. */
  private fun isCurrentAccount(account: String? = _accountId.value): Boolean {
    if (auth == null) return true
    val userId = auth.getCurrentUser()?.uid ?: return false
    return userId == _accountId.value && userId == account
  }

  init {
    viewModelScope.launch {
      // Removals whose deadline has passed can no longer be undone: the sync completes them.
      heldRemovals()
          .filter { clock.instant() < it.deadline }
          .forEach { start(PendingActivityRemoval(it.tripId, it.activityId, it.name), it.deadline) }
    }
  }

  /**
   * The activities of [tripId] the plan must not show, updated as soon as a removal starts, even
   * while the plan is not on screen.
   */
  fun hiddenActivityIds(tripId: String): Flow<Set<String>> =
      uiState.map { it.hiddenActivityIds(tripId) }.distinctUntilChanged()

  /**
   * Hides the activity [removal] at once and removes it for good after [undoWindowMillis], unless
   * [undo] is called first. Removing an activity already pending does nothing.
   */
  fun remove(removal: PendingActivityRemoval, undoWindowMillis: Long = UNDO_WINDOW_MILLIS) {
    val deadline = clock.instant().plusMillis(undoWindowMillis)
    start(removal, deadline) {
      repository.holdRemoval(removal.tripId, removal.activityId, removal.name, deadline)
    }
  }

  private fun start(
      removal: PendingActivityRemoval,
      deadline: Instant,
      hold: suspend () -> Unit = {},
  ) {
    val key = removal.key()
    if (!isCurrentAccount() || key in timers) return
    _uiState.update { it.copy(pending = it.pending + removal) }
    timers[key] = viewModelScope.launch {
      try {
        // Undo waits for the saved removal, so it cannot be saved after being undone.
        withContext(NonCancellable) { hold() }
        // The window ends at the saved deadline however long saving took, so Undo is not offered
        // once the repository refuses it.
        delay(Duration.between(clock.instant(), deadline).toMillis())
        if (!isCurrentAccount()) return@launch
        _uiState.update { it.copy(pending = it.pending - removal, storing = it.storing + removal) }
        repository.deleteActivity(removal.tripId, removal.activityId)
        // A removal still waiting to be sent is hidden by the repository, which shows the
        // activity again if the server rejects it.
        val waiting = isStillHeld(removal)
        if (currentCoroutineContext().isActive && isCurrentAccount())
            finish(removal, failed = false, hide = !waiting)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        if (currentCoroutineContext().isActive && isCurrentAccount()) finish(removal, failed = true)
      }
    }
  }

  /**
   * Restores the pending removal of [removal]'s activity, which is then never removed. Does nothing
   * once the window ended: cancelling then would not stop a delete Firestore may already commit.
   */
  fun undo(removal: PendingActivityRemoval) {
    if (!isCurrentAccount() || removal !in _uiState.value.pending) return
    // The result belongs to this account only, even once the next account is observed.
    val account = _accountId.value
    val timer = timers.remove(removal.key())
    timer?.cancel()
    _uiState.update { it.copy(pending = it.pending - removal) }
    viewModelScope.launch {
      // Leaving the app right after Undo must not leave the removal saved.
      val restored =
          withContext(NonCancellable) {
            timer?.join()
            runCatching { repository.undoRemoval(removal.tripId, removal.activityId) }
          }
      // Undo reached the saved removal after its deadline, or failed and may have left it saved:
      // either way the sync still removes it, so the activity stays hidden.
      if (restored.getOrDefault(false) || !isCurrentAccount(account)) return@launch
      val failed = removal.takeIf { restored.isFailure }
      _uiState.update {
        it.copy(removed = it.removed + removal, failedRemoval = failed ?: it.failedRemoval)
      }
    }
  }

  /**
   * Forgets the failure of [removal] once it was told, so it is not told again. A later failure,
   * possibly of another trip, is kept.
   */
  fun consumeFailure(removal: PendingActivityRemoval) {
    _uiState.update { if (it.failedRemoval == removal) it.copy(failedRemoval = null) else it }
  }

  /** The removals saved by the repository, or none when they cannot be read. */
  private suspend fun heldRemovals(): List<HeldActivityRemoval> =
      repository.observeHeldRemovals().catch { emit(emptyList()) }.first()

  /** Whether the repository still holds [removal], for example until it can be sent. */
  private suspend fun isStillHeld(removal: PendingActivityRemoval): Boolean =
      heldRemovals().any { it.tripId == removal.tripId && it.activityId == removal.activityId }

  private fun finish(removal: PendingActivityRemoval, failed: Boolean, hide: Boolean = !failed) {
    timers.remove(removal.key())
    _uiState.update {
      it.copy(
          pending = it.pending - removal,
          storing = it.storing - removal,
          removed = if (hide) it.removed + removal else it.removed,
          failedRemoval = if (failed) removal else it.failedRemoval,
      )
    }
  }

  private fun PendingActivityRemoval.key() = "$tripId/$activityId"

  companion object {
    /** How long a removed activity can be restored, before accessibility adjustments. */
    const val UNDO_WINDOW_MILLIS = 5_000L

    /** Creates the app's removal holder, backed by [repository]. */
    fun factory(
        repository: ActivityRepository,
        auth: AuthRepository,
    ): ViewModelProvider.Factory = viewModelFactory {
      initializer { ActivityRemovalViewModel(repository, auth) }
    }
  }
}
