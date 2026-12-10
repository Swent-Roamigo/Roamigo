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

  /** The first read is still running. */
  data object Loading : TripActivityState {
    override val snapshot: ActivitySnapshot? = null
  }

  /**
   * The latest available snapshot, which may be cached or contain writes the server has not
   * confirmed. Check its source before treating the data as server confirmed.
   */
  data class Current(override val snapshot: ActivitySnapshot) : TripActivityState

  /** The activities cannot be read now; the last [snapshot], if any, stays for browsing. */
  data class Unavailable(override val snapshot: ActivitySnapshot?) : TripActivityState

  /** A read failed and is being retried; the last [snapshot], if any, stays for browsing. */
  data class Retrying(override val snapshot: ActivitySnapshot?) : TripActivityState

  /** A read failed; the last [snapshot], if any, stays for browsing, but nothing is confirmed. */
  data class Failed(override val snapshot: ActivitySnapshot?) : TripActivityState

  /** The account may no longer see the activities, so there is no payload. */
  enum class Invalidated : TripActivityState {
    SIGNED_OUT,
    PERMISSION_DENIED;

    override val snapshot: ActivitySnapshot? = null
  }
}
