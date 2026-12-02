// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.placepicker

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.place.PlacePhoto
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.place.PlaceProximity
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.place.PopularPlace
import com.swent.roamigo.model.place.PopularPlaceRepository

/**
 * Full-screen search and manual map picker. Supply RoamigoApplication.placeRepository through the
 * owning Route; keep the caller's draft in its own ViewModel and update only its location in
 * [onPlacePicked]. Cancel leaves that draft untouched. No navigation controller or persistence is
 * required.
 *
 * [placePhotos] adds a photo to the results that have one, once they are shown; it needs
 * [proximity] to know where to look.
 *
 * A composition-scoped owner isolates each opening and clears its ViewModels on removal. AndroidX
 * retains the owner across configuration changes and restores its saved state.
 */
@Composable
fun PlacePickerRoute(
    placeRepository: PlaceRepository,
    onPlacePicked: (TripLocation) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    initialLocation: TripLocation? = null,
    proximity: PlaceProximity? = null,
    countryCodes: Set<String> = emptySet(),
    initialQuery: String = "",
    placePhotos: PlacePhotoRepository? = null,
    popularPlaces: PopularPlaceRepository? = null,
    city: String? = null,
    countryCode: String? = null,
    viewModelFactory: ViewModelProvider.Factory? = null,
) {
  val owner = rememberViewModelStoreOwner()
  val factory =
      remember(placeRepository, initialLocation, proximity, countryCodes, initialQuery) {
        PlacePickerViewModel.factory(
            placeRepository,
            initialLocation,
            proximity,
            countryCodes,
            initialQuery,
        )
      }
  val picker: PlacePickerViewModel =
      viewModel(viewModelStoreOwner = owner, factory = viewModelFactory ?: factory)
  val state by picker.uiState.collectAsStateWithLifecycle()
  // The results come first and their photos after, so a slow photo lookup never delays them.
  val candidates = state.candidates
  val query = state.candidatesQuery
  val photoProximity = proximity?.takeIf { validCoordinates(it.latitude, it.longitude) }
  val photos by
      produceState(emptyMap<String, PlacePhoto>(), candidates, query, placePhotos, photoProximity) {
        value =
            if (placePhotos == null || photoProximity == null || candidates.isEmpty()) emptyMap()
            else {
              val found =
                  placePhotos.findPhotos(
                      query,
                      photoProximity.latitude,
                      photoProximity.longitude,
                      candidates.map { it.name },
                  )
              candidates.zip(found).mapNotNull { (c, p) -> p?.let { c.id to it } }.toMap()
            }
      }
  // Suggested while nothing is typed, so the first thing the user sees is not an empty page.
  // Asked for once the suggestions can be shown, which is until a search starts: the lookup costs
  // up to eight requests, so it is not made for a picker that opens on a place or on the map.
  var popularWanted by remember { mutableStateOf(false) }
  if (state.query.isBlank() || state.searchStatus == PlaceSearchStatus.INITIAL) {
    popularWanted = true
  }
  val popular by
      produceState(
          emptyList<PopularPlace>(),
          popularPlaces,
          city,
          countryCode,
          proximity,
          popularWanted,
      ) {
        // A new city must not keep showing the places of the previous one while it loads.
        value = emptyList()
        if (popularWanted && popularPlaces != null && city != null) {
          value = popularPlaces.popularPlaces(city, countryCode, proximity)
        }
      }
  val currentOnPlacePicked by rememberUpdatedState(onPlacePicked)
  LaunchedEffect(state.finished) { picker.consumeResult()?.let { currentOnPlacePicked(it) } }
  val cancel = { if (state.isMapMode) picker.backToSearch() else if (picker.cancel()) onCancel() }
  BackHandler(onBack = cancel)
  if (state.isMapMode) {
    PlacePickerMapScreen(
        state,
        picker::updateMapName,
        cancel,
        picker::confirm,
        picker::retryMap,
        modifier,
    ) { mapModifier ->
      PlacePickerMap(
          state,
          picker::selectMapPoint,
          picker::mapLoadingFailed,
          picker::mapLoaded,
          mapModifier,
      )
    }
  } else
      PlacePickerScreen(
          state,
          picker::updateQuery,
          picker::selectCandidate,
          picker::retry,
          picker::confirm,
          cancel,
          modifier,
          onChooseOnMap = picker::enterMap,
          onSearchEverywhere = picker::searchEverywhere,
          photos = photos,
          popularCity = city,
          popularPlaces = popular,
          onPopularPlaceClick = { picker.selectPopularPlace(it.place) },
      )
}
