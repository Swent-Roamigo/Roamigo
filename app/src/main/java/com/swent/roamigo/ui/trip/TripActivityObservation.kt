// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip

import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import kotlinx.coroutines.flow.StateFlow

/** Shared activity data for one trip and signed-in account, independent of tab presentation. */
interface TripActivityObservation {
  /**
   * Latest availability and provenance after the trip loads. The observation stays active across
   * tabs and temporary navigation, and ends when this trip/account scope is cleared.
   */
  val activityState: StateFlow<TripActivityState>

  /** Restarts the shared listener, keeping the previous payload available for browsing. */
  fun retryActivities()
}

/**
 * Only a [Current] snapshot can confirm server data. An unavailable, retrying or failed state may
 * retain a payload for browsing, with any previous server confirmation revoked. Authorization and
 * session invalidation always discard the payload.
 */
sealed interface TripActivityState {
  val snapshot: ActivitySnapshot?

  data object Loading : TripActivityState {
    override val snapshot: ActivitySnapshot? = null
  }

  data class Current(override val snapshot: ActivitySnapshot) : TripActivityState

  data class Unavailable(override val snapshot: ActivitySnapshot?) : TripActivityState

  data class Retrying(override val snapshot: ActivitySnapshot?) : TripActivityState

  data class Failed(override val snapshot: ActivitySnapshot?) : TripActivityState

  enum class Invalidated : TripActivityState {
    SIGNED_OUT,
    PERMISSION_DENIED;

    override val snapshot: ActivitySnapshot? = null
  }
}
