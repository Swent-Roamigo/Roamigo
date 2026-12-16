// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.trip

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.RoamigoApplication
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.location.LocationRepository
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.ui.map.LocationViewModel

/**
 * The location sharing of one trip, as the trip screen uses it.
 *
 * @property factory creates the map's location session; null until the map may share.
 * @property pause stops the map's session, which keeps sharing while the user is on another
 *   section; it does nothing before the map has started one.
 * @property onRetryStop tries again to stop sharing with the ended trip; null unless the last
 *   attempt failed.
 */
internal class TripLocationSharing(
    val factory: ViewModelProvider.Factory?,
    val pause: () -> Unit,
    val isSharing: Boolean,
    val onRetryStop: (() -> Unit)?,
)

/**
 * Starts the location session the first time the map of a writable [trip] is open, keeps it while
 * the user moves to another section, and stops sharing once the trip is [readOnly].
 */
@Composable
internal fun rememberTripLocationSharing(
    tripId: String,
    currentUserId: String,
    owner: TripScopeOwner,
    trip: Trip?,
    readOnly: Boolean,
    mapSelected: Boolean,
    locationRepository: LocationRepository?,
    connectivity: ConnectivityRepository,
): TripLocationSharing {
  val context = LocalContext.current
  var hasOpenedMap by key(owner.saveKey) { rememberSaveable { mutableStateOf(false) } }
  if (mapSelected && !readOnly) SideEffect { hasOpenedMap = true }
  val factory =
      if ((mapSelected || hasOpenedMap) && (!readOnly || hasOpenedMap)) {
        val location = resolveLocationRepository(locationRepository, context)
        remember(tripId, currentUserId, location, connectivity) {
          LocationViewModel.factory(tripId, currentUserId, location, connectivity)
        }
      } else null
  val model: LocationViewModel? = factory?.let {
    viewModel(owner, key = "trip_map_location_$tripId", factory = it)
  }
  val endedSharing =
      viewModel(
          EndedTripSharingViewModel::class,
          owner,
          factory =
              EndedTripSharingViewModel.factory(tripId) {
                resolveLocationRepository(locationRepository, context)
              },
      )
  val stopFailed by endedSharing.stopFailed.collectAsStateWithLifecycle()
  LaunchedEffect(owner, trip?.endDate, readOnly) {
    stopEndedTripSharing(trip, readOnly, model, endedSharing)
  }
  val isSharing = model?.uiState?.collectAsStateWithLifecycle()?.value?.isSharing == true
  return TripLocationSharing(
      factory = factory,
      pause = model?.let { it::stopSharing } ?: {},
      isSharing = isSharing,
      onRetryStop = if (stopFailed) endedSharing::stopSharing else null,
  )
}

private fun stopEndedTripSharing(
    trip: Trip?,
    readOnly: Boolean,
    locationModel: LocationViewModel?,
    endedSharing: EndedTripSharingViewModel,
) {
  if (trip == null || !readOnly) return
  // The map's ViewModel also clears the member locations it shows, so it stops its own sharing.
  if (locationModel != null) locationModel.onLeaveTrip() else endedSharing.stopSharing()
}

/** Returns the injected repository, or the application's one when none was injected. */
internal fun resolveLocationRepository(
    injected: LocationRepository?,
    context: Context,
): LocationRepository =
    injected ?: (context.applicationContext as RoamigoApplication).locationRepository
