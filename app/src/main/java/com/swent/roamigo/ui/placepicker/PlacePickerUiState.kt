// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.placepicker

import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.place.PlacePhoto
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
) {
  val canConfirm: Boolean
    get() =
        !finished &&
            if (isMapMode) manualDraft.location != null
            else
                selectedLocation != null &&
                    searchStatus != PlaceSearchStatus.LOADING &&
                    resolvingCandidateId == null
}

enum class PlaceSearchStatus {
  INITIAL,
  LOADING,
  EMPTY,
  RESULTS,
  ERROR,
}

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
