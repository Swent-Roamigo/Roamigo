// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.placepicker

import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.place.PlacePhoto
import com.swent.roamigo.model.place.PopularPlace
import com.swent.roamigo.ui.map.MapCoordinate

/** Search and resolution have independent feedback; failures never discard a valid selection. */
data class PlacePickerUiState(
    val query: String = "",
    val searchStatus: PlaceSearchStatus = PlaceSearchStatus.INITIAL,
    val candidates: List<PlaceCandidate> = emptyList(),
    /** The query that [candidates] answer, which is not the text of the field while it changes. */
    val candidatesQuery: String = "",
    /** The photo of each candidate that has one, by candidate ID; it arrives after the results. */
    val photos: Map<String, PlacePhoto> = emptyMap(),
    val resolvingCandidateId: String? = null,
    val searchError: PlacePickerError? = null,
    val resolutionError: PlacePickerError? = null,
    val selectedLocation: TripLocation? = null,
    val attribution: String? = null,
    val finished: Boolean = false,
    val isMapMode: Boolean = false,
    val manualDraft: PlacePickerManualDraft = PlacePickerManualDraft(),
    val mapInitialCenter: MapCoordinate? = null,
    val mapError: Boolean = false,
    val mapLoadAttempt: Int = 0,
    /** True while the search only returns places in the trip's countries. */
    val limitedToCountries: Boolean = false,
    /** True while [query] is the text the picker was opened with and the user has not edited it. */
    val queryIsPrefilled: Boolean = false,
    /** The city whose best-known places are suggested, or `null` when it is not known. */
    val popularCity: String? = null,
    /** The best-known places of [popularCity], once they are found. */
    val popularPlaces: List<PopularPlace> = emptyList(),
    /**
     * True while the places of [popularCity] are being looked up, which can take several seconds.
     */
    val popularPlacesLoading: Boolean = false,
) {
  /** Nothing was searched or chosen yet, so suggestions are what the picker shows. */
  private val suggestsPlaces: Boolean
    get() = !finished && selectedLocation == null && searchStatus == PlaceSearchStatus.INITIAL

  /** Whether the popular places are suggested: nothing was searched or chosen yet. */
  val showPopularPlaces: Boolean
    get() = popularPlaces.isNotEmpty() && suggestsPlaces

  /** Whether a placeholder stands in for the popular places that are still being looked up. */
  val showPopularPlacesLoading: Boolean
    get() = popularPlacesLoading && suggestsPlaces

  val canConfirm: Boolean
    get() =
        !finished &&
            if (isMapMode) manualDraft.location != null
            else
                selectedLocation != null &&
                    searchStatus != PlaceSearchStatus.LOADING &&
                    resolvingCandidateId == null
}

/** What the search of the place picker is doing. */
enum class PlaceSearchStatus {
  INITIAL,
  LOADING,
  EMPTY,
  RESULTS,
  ERROR,
}

/**
 * Why the place picker could not search or pick: the service is not configured, its token or quota
 * is refused, the place is invalid, or it is unavailable.
 */
enum class PlacePickerError {
  CONFIGURATION,
  INVALID_TOKEN,
  QUOTA,
  INVALID_PLACE,
  UNAVAILABLE,
}

/** An unconfirmed map draft, kept separate from the search selection. */
data class PlacePickerManualDraft(
    val point: MapCoordinate? = null,
    val name: String = "",
    val countryCode: String? = null,
) {
  val location: TripLocation?
    get() =
        point
            ?.takeIf { validCoordinates(it.latitude, it.longitude) && name.isNotBlank() }
            ?.let { TripLocation(it.latitude, it.longitude, name.trim(), countryCode) }
}
