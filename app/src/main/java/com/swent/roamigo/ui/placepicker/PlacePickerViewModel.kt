// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.placepicker

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.MAX_LATITUDE
import com.swent.roamigo.model.MAX_LONGITUDE
import com.swent.roamigo.model.MIN_LATITUDE
import com.swent.roamigo.model.MIN_LONGITUDE
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.place.MAX_PLACE_QUERY_LENGTH
import com.swent.roamigo.model.place.MIN_PLACE_QUERY_LENGTH
import com.swent.roamigo.model.place.MapboxPlaceRepository
import com.swent.roamigo.model.place.Place
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.place.PlaceProximity
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.place.PlaceSearchException
import com.swent.roamigo.model.place.PopularPlaceRepository
import com.swent.roamigo.model.trip.MAX_LOCATION_NAME_LENGTH
import com.swent.roamigo.model.validCountryCodeOrNull
import com.swent.roamigo.ui.map.MapCoordinate
import java.util.WeakHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** A little above the repository's own limit, which this only backs up. */
internal const val PLACE_REQUEST_TIMEOUT_MILLIS =
    MapboxPlaceRepository.REQUEST_TIMEOUT_SECONDS * 1_000L + 3_000L

/**
 * Owns one picker draft. No candidate or in-flight operation is restored across provider sessions.
 */
class PlacePickerViewModel(
    private val repository: PlaceRepository,
    private val savedStateHandle: SavedStateHandle,
    initialLocation: TripLocation? = null,
    proximity: PlaceProximity? = null,
    private val countryCodes: Set<String> = emptySet(),
    initialQuery: String = "",
    private val photoRepository: PlacePhotoRepository? = null,
    private val popularRepository: PopularPlaceRepository? = null,
    private val city: String? = null,
    private val countryCode: String? = null,
) : ViewModel() {
  private val session = synchronized(sessions) { sessions.getOrPut(repository) { PickerSession() } }
  private val proximity = proximity?.takeIf { validCoordinates(it.latitude, it.longitude) }
  private val mapProximity = this.proximity?.let { MapCoordinate(it.latitude, it.longitude) }
  private val restoredDraft = restoreManualDraft()
  private val restored = savedStateHandle.get<Boolean>("initialized") == true
  private val selection = if (restored) restoreSelection() else initialLocation?.validated()
  // A place already chosen is shown as it is; only a fresh search starts from the given text.
  private val startingQuery =
      if (restored || selection != null) "" else initialQuery.trim().take(MAX_PLACE_QUERY_LENGTH)
  private val _uiState =
      MutableStateFlow(
          PlacePickerUiState(
              query = savedStateHandle["query"] ?: startingQuery,
              queryIsPrefilled = savedStateHandle["prefilled"] ?: startingQuery.isNotBlank(),
              popularCity = city,
              selectedLocation = selection,
              attribution = savedStateHandle["attribution"],
              finished = savedStateHandle["finished"] ?: false,
              isMapMode = savedStateHandle["mapMode"] ?: false,
              manualDraft = restoredDraft,
              limitedToCountries =
                  countryCodes.isNotEmpty() && savedStateHandle.get<Boolean>("everywhere") != true,
              mapInitialCenter =
                  restoredDraft.point
                      ?: selection?.let { MapCoordinate(it.latitude, it.longitude) }
                      ?: mapProximity,
          )
      )
  val uiState = _uiState.asStateFlow()
  private var operation: Job? = null
  private var generation = 0L
  private var candidateRevision = -1L
  private var photoJob: Job? = null
  private var pendingResult: TripLocation? =
      if (savedStateHandle.get<Boolean>("resultPending") == true) selection else null

  init {
    saveSelection(selection)
    if (uiState.value.isMapMode) saveManualDraft(restoredDraft)
    resumeActiveSearch()
    loadPopularPlaces()
    // The text is only offered, not searched: it is free text the user wrote for another purpose,
    // and searching it would send it to the provider without the user asking.
    if (startingQuery.isNotEmpty()) savedStateHandle["query"] = startingQuery
  }

  // Suggested while nothing is typed, so the first thing the user sees is not an empty page.
  // Only asked for when they can be shown: the lookup costs up to 14 requests that share
  // Wikipedia's rate limit with the photos, so a picker that opens on a chosen place, on the map
  // or in the middle of a search does not make it.
  private fun loadPopularPlaces() {
    val repository = popularRepository ?: return
    val cityName = city ?: return
    val state = uiState.value
    if (state.selectedLocation != null || state.isMapMode || state.finished) return
    if (savedStateHandle.get<Boolean>("searchActive") == true) return
    // Before the launch, so that the first frame already shows the placeholder.
    _uiState.update { it.copy(popularPlacesLoading = true) }
    viewModelScope.launch {
      try {
        val found = repository.popularPlaces(cityName, countryCode, proximity)
        _uiState.update { it.copy(popularPlaces = found) }
      } finally {
        // The repository only throws on cancellation, but clear the flag on every exit so the
        // placeholder can never outlive the lookup.
        _uiState.update { it.copy(popularPlacesLoading = false) }
      }
    }
  }

  private fun resumeActiveSearch() {
    // Candidate IDs belong to the provider session and must be fetched again.
    val state = uiState.value
    if (
        !state.finished && !state.isMapMode && savedStateHandle.get<Boolean>("searchActive") == true
    )
        search(debounce = false)
  }

  /** Searches for [input], shortened to the maximum length. */
  fun updateQuery(input: String) {
    val query = input.take(MAX_PLACE_QUERY_LENGTH)
    if (uiState.value.finished || uiState.value.isMapMode) return
    val normalized = query.trim()
    val previous = uiState.value.query.trim()
    savedStateHandle["query"] = query
    savedStateHandle["prefilled"] = false
    _uiState.update { it.copy(query = query, queryIsPrefilled = false) }
    if (normalized == previous) return
    search(debounce = true)
  }

  /** A resolution retry searches again: even an invalid retrieve may have ended the session. */
  fun retry() {
    if (
        !uiState.value.finished &&
            !uiState.value.isMapMode &&
            uiState.value.resolvingCandidateId == null
    )
        search(debounce = false)
  }

  private fun search(debounce: Boolean) {
    val query = uiState.value.query.trim()
    val request = supersede()
    savedStateHandle["searchActive"] = query.length >= MIN_PLACE_QUERY_LENGTH
    photoJob?.cancel()
    _uiState.update {
      it.copy(
          candidates = emptyList(),
          photos = emptyMap(),
          resolvingCandidateId = null,
          searchError = null,
          resolutionError = null,
          searchStatus =
              if (query.length < MIN_PLACE_QUERY_LENGTH) PlaceSearchStatus.INITIAL
              else PlaceSearchStatus.LOADING,
      )
    }
    if (query.length < MIN_PLACE_QUERY_LENGTH) return
    operation = viewModelScope.launch {
      if (debounce) delay(300)
      session.mutex.withLock {
        ensureActive()
        executeSearch(query, request)
      }
    }
  }

  private suspend fun executeSearch(query: String, request: Long) {
    try {
      session.revision++
      val results = withinTimeout { repository.searchPlaces(query, proximity, searchedCountries()) }
      if (request == generation) showSearchResults(results, query)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      if (request == generation) {
        savedStateHandle["searchActive"] = false
        _uiState.update {
          it.copy(searchStatus = PlaceSearchStatus.ERROR, searchError = error.toPickerError())
        }
      }
    }
  }

  /**
   * Ends a request that never answers with the usual "could not reach place search" error. The
   * repository has its own timeout, but a name lookup that blocks (no DNS, a captive network) can
   * outlast it, and the spinner would stay while every later search waited behind this one.
   */
  private suspend fun <T : Any> withinTimeout(request: suspend () -> T): T =
      withTimeoutOrNull(PLACE_REQUEST_TIMEOUT_MILLIS) { request() }
          ?: throw PlaceSearchException.Unavailable("The place search did not answer in time")

  /** The trip's countries, until the user asked to look everywhere. */
  private fun searchedCountries(): Set<String> =
      if (uiState.value.limitedToCountries) countryCodes else emptySet()

  /**
   * Searches again without the country limit, for a place the trip's countries do not have (a stop
   * just across a border, or a country the destination list does not mention).
   */
  fun searchEverywhere() {
    val state = uiState.value
    if (state.finished || state.isMapMode || state.resolvingCandidateId != null) return
    if (!state.limitedToCountries) return
    savedStateHandle["everywhere"] = true
    _uiState.update { it.copy(limitedToCountries = false) }
    search(debounce = false)
  }

  private fun showSearchResults(results: List<PlaceCandidate>, query: String) {
    candidateRevision = session.revision
    val candidates =
        results.filter { it.id.isNotBlank() && it.name.isNotBlank() }.distinctBy { it.id }
    val attribution = results.firstNotNullOfOrNull { it.attribution } ?: uiState.value.attribution
    savedStateHandle["attribution"] = attribution
    savedStateHandle["searchActive"] = candidates.isNotEmpty()
    _uiState.update {
      it.copy(
          candidates = candidates,
          candidatesQuery = query,
          searchStatus =
              if (candidates.isEmpty()) PlaceSearchStatus.EMPTY else PlaceSearchStatus.RESULTS,
          attribution = attribution,
      )
    }
    loadPhotos(candidates, query)
  }

  // The results are shown first and their photos added after, so a slow lookup never delays them.
  private fun loadPhotos(candidates: List<PlaceCandidate>, query: String) {
    val photos = photoRepository ?: return
    val near = proximity ?: return
    if (candidates.isEmpty()) return
    photoJob?.cancel()
    photoJob = viewModelScope.launch {
      val found =
          photos.findPhotos(query, near.latitude, near.longitude, candidates.map { it.name })
      _uiState.update { state ->
        if (state.candidates != candidates) state
        else
            state.copy(
                photos =
                    candidates
                        .zip(found)
                        .mapNotNull { (candidate, photo) -> photo?.let { candidate.id to it } }
                        .toMap()
            )
      }
    }
  }

  /** Chooses a search result and resolves it into a place. */
  fun selectCandidate(candidate: PlaceCandidate) {
    val state = uiState.value
    if (
        state.finished ||
            state.isMapMode ||
            state.resolvingCandidateId != null ||
            candidate !in state.candidates
    )
        return
    if (candidateRevision != session.revision) {
      search(debounce = false)
      return
    }
    val request = supersede()
    photoJob?.cancel()
    _uiState.update {
      it.copy(
          candidates = emptyList(),
          photos = emptyMap(),
          searchStatus = PlaceSearchStatus.INITIAL,
          resolvingCandidateId = candidate.id,
          resolutionError = null,
      )
    }
    operation = viewModelScope.launch {
      session.mutex.withLock {
        ensureActive()
        resolveCandidate(candidate, request)
      }
    }
  }

  /** Selects a popular place, which already has its coordinates, without asking the provider. */
  fun selectPopularPlace(place: Place) {
    val state = uiState.value
    if (state.finished || state.isMapMode || state.resolvingCandidateId != null) return
    val location = place.validatedLocation() ?: return
    supersede()
    showResolvedPlace(place, null, location)
  }

  private suspend fun resolveCandidate(candidate: PlaceCandidate, request: Long) {
    // Another picker may have completed a retrieve while this one waited for the lock.
    if (candidateRevision != session.revision) {
      if (request == generation) search(debounce = false)
      return
    }
    session.revision++
    try {
      val place = withinTimeout { repository.resolvePlace(candidate) }
      val location = place.validatedLocation() ?: throw PlaceSearchException.InvalidPlace()
      if (request == generation) showResolvedPlace(place, candidate, location)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      if (request == generation) {
        savedStateHandle["searchActive"] = false
        _uiState.update {
          it.copy(resolvingCandidateId = null, resolutionError = error.toPickerError())
        }
      }
    }
  }

  private fun showResolvedPlace(place: Place, candidate: PlaceCandidate?, location: TripLocation) {
    saveSelection(location)
    savedStateHandle["searchActive"] = false
    val attribution = place.attribution ?: candidate?.attribution ?: uiState.value.attribution
    savedStateHandle["attribution"] = attribution
    _uiState.update {
      it.copy(
          selectedLocation = location,
          resolvingCandidateId = null,
          attribution = attribution,
      )
    }
  }

  /** Switches to the map, where the user can pick any point. */
  fun enterMap() {
    val state = uiState.value
    if (state.finished || state.isMapMode) return
    stop()
    // Unconfirmed map edits are discarded when starting a new draft from the search selection.
    val draft =
        state.selectedLocation?.let {
          PlacePickerManualDraft(
              MapCoordinate(it.latitude, it.longitude),
              it.name.take(MAX_LOCATION_NAME_LENGTH),
              it.countryCode,
          )
        } ?: PlacePickerManualDraft()
    savedStateHandle["mapMode"] = true
    saveManualDraft(draft)
    _uiState.update {
      it.copy(
          isMapMode = true,
          manualDraft = draft,
          mapError = false,
          mapLoadAttempt = 0,
          mapInitialCenter = draft.point ?: mapProximity,
      )
    }
  }

  /** Goes back from the map to the search. */
  fun backToSearch() {
    val state = uiState.value
    if (state.finished || !state.isMapMode) return
    savedStateHandle["mapMode"] = false
    _uiState.update { it.copy(isMapMode = false) }
    resumeActiveSearch()
  }

  /** Puts the map pin at the given point. */
  fun selectMapPoint(latitude: Double, longitude: Double) {
    val state = uiState.value
    if (!state.isMapMode || state.finished || !validCoordinates(latitude, longitude)) return
    val point = MapCoordinate(latitude, longitude)
    if (point == state.manualDraft.point) return
    // A new point needs its own name; provider metadata only describes the original coordinates.
    val draft = PlacePickerManualDraft(point)
    saveManualDraft(draft)
    _uiState.update { it.copy(manualDraft = draft) }
  }

  /** Names the place chosen on the map. */
  fun updateMapName(name: String) {
    val state = uiState.value
    if (!state.isMapMode || state.finished || state.manualDraft.point == null) return
    val draft = state.manualDraft.copy(name = name.take(MAX_LOCATION_NAME_LENGTH))
    saveManualDraft(draft)
    _uiState.update { it.copy(manualDraft = draft) }
  }

  /** The map could not be loaded. */
  fun mapLoadingFailed() {
    if (!uiState.value.isMapMode || uiState.value.finished) return
    _uiState.update { it.copy(mapError = true) }
  }

  /** The map has been loaded. */
  fun mapLoaded() {
    if (!uiState.value.isMapMode || uiState.value.finished) return
    _uiState.update { it.copy(mapError = false) }
  }

  /** Tries to load the map again. */
  fun retryMap() {
    if (!uiState.value.isMapMode || uiState.value.finished) return
    _uiState.update { it.copy(mapError = false, mapLoadAttempt = it.mapLoadAttempt + 1) }
  }

  private fun saveManualDraft(draft: PlacePickerManualDraft) {
    savedStateHandle["mapLatitude"] = draft.point?.latitude
    savedStateHandle["mapLongitude"] = draft.point?.longitude
    savedStateHandle["mapName"] = draft.name
    savedStateHandle["mapCountry"] = draft.countryCode
  }

  private fun restoreManualDraft(): PlacePickerManualDraft {
    val latitude = savedStateHandle.get<Double>("mapLatitude")
    val longitude = savedStateHandle.get<Double>("mapLongitude")
    val point =
        if (latitude != null && longitude != null && validCoordinates(latitude, longitude))
            MapCoordinate(latitude, longitude)
        else null
    return PlacePickerManualDraft(
        point,
        savedStateHandle.get<String>("mapName").orEmpty().take(MAX_LOCATION_NAME_LENGTH),
        savedStateHandle.get<String>("mapCountry").validCountryCodeOrNull(),
    )
  }

  /**
   * Confirms the selected place and finishes; the result is delivered once with [consumeResult].
   */
  fun confirm() {
    val state = uiState.value
    if (!state.canConfirm) return
    val location =
        (if (state.isMapMode) state.manualDraft.location else state.selectedLocation)?.validated()
            ?: return
    saveSelection(location)
    _uiState.update { it.copy(selectedLocation = location) }
    pendingResult = location
    savedStateHandle["resultPending"] = true
    finish()
  }

  /** Consumed by the Route before calling the parent, so recomposition cannot redeliver it. */
  fun consumeResult(): TripLocation? = pendingResult.also {
    pendingResult = null
    savedStateHandle["resultPending"] = false
  }

  /** Cancels the picker. Returns `false` if it has already finished. */
  fun cancel(): Boolean {
    if (uiState.value.finished) return false
    finish()
    return true
  }

  // AndroidX retains this scope across configuration changes and clears it on actual removal.
  // Invalidate even non-cooperative provider calls when that scope is finally destroyed.
  override fun onCleared() {
    stop()
  }

  /** Cancels work and discards provider candidates when this picker is shut down. */
  fun stop() {
    supersede()
    _uiState.update {
      it.copy(
          candidates = emptyList(),
          resolvingCandidateId = null,
          searchStatus =
              if (
                  it.searchStatus == PlaceSearchStatus.LOADING ||
                      it.searchStatus == PlaceSearchStatus.RESULTS
              )
                  PlaceSearchStatus.INITIAL
              else it.searchStatus,
      )
    }
  }

  private fun finish() {
    supersede()
    savedStateHandle["searchActive"] = false
    savedStateHandle["finished"] = true
    _uiState.update { it.copy(finished = true, resolvingCandidateId = null) }
  }

  private fun supersede(): Long {
    operation?.cancel()
    return ++generation
  }

  private fun saveSelection(location: TripLocation?) {
    savedStateHandle["initialized"] = true
    savedStateHandle["name"] = location?.name
    savedStateHandle["latitude"] = location?.latitude
    savedStateHandle["longitude"] = location?.longitude
    savedStateHandle["country"] = location?.countryCode
  }

  private fun restoreSelection(): TripLocation? {
    val name = savedStateHandle.get<String>("name") ?: return null
    val latitude = savedStateHandle.get<Double>("latitude") ?: return null
    val longitude = savedStateHandle.get<Double>("longitude") ?: return null
    val country = savedStateHandle.get<String>("country")
    return Place(name, null, latitude, longitude, country).validatedLocation()
  }

  companion object {
    // Serialize picker operations sharing the app-wide provider, including cancelled calls still
    // unwinding. Revision invalidates candidate lists held by another picker after a retrieve.
    private val sessions = WeakHashMap<PlaceRepository, PickerSession>()

    fun factory(
        repository: PlaceRepository,
        initialLocation: TripLocation?,
        proximity: PlaceProximity?,
        countryCodes: Set<String> = emptySet(),
        initialQuery: String = "",
        photoRepository: PlacePhotoRepository? = null,
        popular: PopularPlacesSource = PopularPlacesSource(),
    ) = viewModelFactory {
      initializer {
        PlacePickerViewModel(
            repository,
            createSavedStateHandle(),
            initialLocation,
            proximity,
            countryCodes,
            initialQuery,
            photoRepository,
            popular.repository,
            popular.city,
            popular.countryCode,
        )
      }
    }
  }
}

private class PickerSession {
  val mutex = Mutex()
  var revision = 0L
}

/** Whether the point lies on Earth: both values finite and within the valid range. */
internal fun validCoordinates(latitude: Double, longitude: Double) =
    latitude.isFinite() &&
        longitude.isFinite() &&
        latitude in MIN_LATITUDE..MAX_LATITUDE &&
        longitude in MIN_LONGITUDE..MAX_LONGITUDE

private fun Place.validatedLocation(): TripLocation? =
    if (
        name.isBlank() ||
            !validCoordinates(latitude, longitude) ||
            (countryCode != null && countryCode.validCountryCodeOrNull() == null)
    )
        null
    // A longer name would be rejected when the trip or activity is saved, so it is shortened, as
    // a name typed on the map is.
    else copy(name = name.trim().take(MAX_LOCATION_NAME_LENGTH).trim()).toTripLocation()

private fun TripLocation.validated(): TripLocation? =
    Place(name, null, latitude, longitude, countryCode).validatedLocation()

private fun Exception.toPickerError() =
    when (this) {
      is PlaceSearchException.Configuration -> PlacePickerError.CONFIGURATION
      is PlaceSearchException.InvalidToken -> PlacePickerError.INVALID_TOKEN
      is PlaceSearchException.QuotaExceeded -> PlacePickerError.QUOTA
      is PlaceSearchException.InvalidPlace -> PlacePickerError.INVALID_PLACE
      else -> PlacePickerError.UNAVAILABLE
    }

/**
 * Where the picker suggests popular places from: the [repository] asked about the [city] in
 * [countryCode]. Without a repository or a city, no suggestion is looked up.
 */
data class PopularPlacesSource(
    val repository: PopularPlaceRepository? = null,
    val city: String? = null,
    val countryCode: String? = null,
)
