// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.map

import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.ui.photos.PhotographerNamesState

/** State of the trip shown by the trip map. */
sealed interface TripMapUiState {
  /**
   * How far the members' display names have been read: still loading while the trip is, and
   * unavailable when the trip could not be read.
   */
  val photographerNamesState: PhotographerNamesState

  /** The trip is being loaded. */
  data object Loading : TripMapUiState {
    override val photographerNamesState = PhotographerNamesState.LOADING
  }

  /**
   * The trip could not be loaded.
   *
   * @property message describes why loading failed.
   * @property notFound whether the trip doesn't exist or isn't visible to the user, so retrying
   *   cannot help.
   * @property unavailableOffline whether the trip has no locally available copy while offline.
   */
  data class Error(
      val message: String,
      val notFound: Boolean = false,
      val unavailableOffline: Boolean = false,
  ) : TripMapUiState {
    override val photographerNamesState: PhotographerNamesState
      get() = PhotographerNamesState.UNAVAILABLE
  }

  /**
   * The trip was loaded.
   *
   * @property trip the trip shown on the map.
   * @property viewport latest bounds covering destinations, activities and suggestions. The UI
   *   decides whether to apply them to the camera, preserving the user's gestures.
   * @property members display information of every trip member, keyed by user ID. Until the
   *   members' profiles are loaded, or if they cannot be, each entry holds fallback information.
   * @property activityMarkers markers for activities and suggestions belonging to the trip.
   * @property activitiesLoadState loading status of the activities and suggestions. Existing
   *   markers remain available while refreshing or after a failed refresh.
   * @property photoMarkers grouped gallery photos with usable coordinates. The last successful
   *   markers remain available while refreshing or after a failed refresh.
   * @property photosLoadState loading status of the gallery, independent of trip and activities.
   * @property resolvedMemberNames (null until the first successful lookup) display names from the
   *   members' loaded profiles, keyed by user ID. Unlike [members], it holds no fallback, so
   *   viewers can show their own when a name is missing.
   * @property photographerNamesState how far [resolvedMemberNames] has been read, so that a missing
   *   name is only taken for a member without a public profile once the profiles were read.
   * @property selectedPhotoCoordinate coordinate of the photo group open in the viewer, or null
   *   when the map is shown. Only the coordinate is kept, so the group follows gallery updates.
   * @property selectedActivityId marker ID of the activity or suggestion whose popup is open, or
   *   null when none is. Only the ID is kept, so the popup follows activity updates.
   */
  data class Loaded(
      val trip: Trip,
      val viewport: TripMapViewport,
      val members: Map<String, MemberDisplayInfo>,
      val activityMarkers: List<TripMarkerUiState> = emptyList(),
      val activitiesLoadState: ActivitiesLoadState = ActivitiesLoadState.LOADING,
      val photoMarkers: List<PhotoMarkerUiState> = emptyList(),
      val photosLoadState: PhotosLoadState = PhotosLoadState.LOADING,
      val resolvedMemberNames: Map<String, String>? = null,
      override val photographerNamesState: PhotographerNamesState = PhotographerNamesState.LOADED,
      val selectedPhotoCoordinate: MapCoordinate? = null,
      val selectedActivityId: String? = null,
  ) : TripMapUiState {
    val photographerNames: Map<String, String>
      get() = resolvedMemberNames.orEmpty()

    val memberProfiles: TripMemberProfiles
      get() = TripMemberProfiles(members, resolvedMemberNames?.keys)

    /** The photo group open in the viewer, resolved from the latest markers, or null. */
    val selectedPhotoGroup: PhotoMarkerUiState?
      get() = selectedPhotoCoordinate?.let { coordinate ->
        photoMarkers.firstOrNull { it.coordinate == coordinate }
      }

    /**
     * The activity or suggestion whose popup is open, resolved from the latest markers, or null.
     */
    val selectedActivity: TripMarkerUiState?
      get() = selectedActivityId?.let { id -> activityMarkers.firstOrNull { it.id == id } }
  }
}

/** Loading status of a trip's activities and suggestions, independent of the trip itself. */
enum class ActivitiesLoadState {
  LOADING,
  LOADED,
  UNAVAILABLE,
  INVALIDATED,
  ERROR,
}

/** Loading status of a trip's photo gallery, independent of trip and activity loading. */
enum class PhotosLoadState {
  LOADING,
  LOADED,
  ERROR,
}

/**
 * How a trip member is shown on the map.
 *
 * @property displayName name of the member, or the first character of their user ID, uppercased,
 *   when their profile is missing or has no name.
 * @property initial uppercased first character of [displayName].
 * @property avatarUrl URL of the member's profile picture, or null when they have none, in which
 *   case the UI shows the default avatar.
 */
data class MemberDisplayInfo(
    val displayName: String,
    val initial: String,
    val avatarUrl: String?,
)

/** Includes fallback labels for authors. Null resolvedIds means no lookup has succeeded yet. */
data class TripMemberProfiles(
    val members: Map<String, MemberDisplayInfo>,
    val resolvedIds: Set<String>? = members.keys,
) {
  val resolved = resolvedIds?.let { ids -> members.filterKeys { it in ids } }
}
