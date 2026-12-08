// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip

import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import kotlinx.coroutines.flow.StateFlow

/** Shared activity data for one trip and signed-in account, independent of tab presentation. */
interface TripActivityObservation {
  val activityState: StateFlow<TripActivityState>

  /** Restarts the shared listener, keeping the previous payload available for browsing. */
  fun retryActivities()
}

/**
 * Retrying and failed states can retain a snapshot for display. Its source describes the earlier
 * emission. Check [Current] and its source before relying on server confirmation.
 */
sealed interface TripActivityState {
  val snapshot: ActivitySnapshot?

  data object Loading : TripActivityState {
    override val snapshot: ActivitySnapshot? = null
  }

  data class Current(override val snapshot: ActivitySnapshot) : TripActivityState

  data class Retrying(override val snapshot: ActivitySnapshot?) : TripActivityState

  data class Failed(override val snapshot: ActivitySnapshot?) : TripActivityState
}
