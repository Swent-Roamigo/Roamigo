// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.trip

import android.content.Context
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import com.swent.roamigo.R
import com.swent.roamigo.RoamigoApplication
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.connectivity.DefaultConnectivityRepository
import com.swent.roamigo.model.location.LocationRepository
import com.swent.roamigo.model.photo.PhotoRepository
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.isCompletedOn
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.model.weather.WeatherRepository
import com.swent.roamigo.ui.map.LocationViewModel
import com.swent.roamigo.ui.map.TripMapRoute
import com.swent.roamigo.ui.map.TripMapUiState
import com.swent.roamigo.ui.map.TripMapViewModel
import com.swent.roamigo.ui.photos.PhotosRoute
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.components.AddToTripSheet
import com.swent.roamigo.ui.trip.details.rememberTripForecast
import com.swent.roamigo.ui.trip.itinerary.ActivityRemovalViewModel
import com.swent.roamigo.ui.trip.itinerary.ItineraryRoute
import com.swent.roamigo.ui.trip.itinerary.TripLoadError
import com.swent.roamigo.ui.trip.voting.PreferencesVotesHintStore
import com.swent.roamigo.ui.trip.voting.VoteCloseDialog
import com.swent.roamigo.ui.trip.voting.VoteDialog
import com.swent.roamigo.ui.trip.voting.VoteViewModel
import com.swent.roamigo.ui.trip.voting.VotesRoute
import com.swent.roamigo.ui.trip.voting.components.VoteErrorContent
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Hosts the tabs and shared UI state for a single trip. */
@Composable
internal fun TripRoute(
    tripId: String,
    fromHistory: Boolean,
    openMap: Boolean,
    authRepository: AuthRepository,
    tripRepository: TripRepository,
    activityRepository: ActivityRepository,
    userRepository: UserRepository,
    voteRepository: VoteRepository,
    photoRepository: PhotoRepository,
    connectivityRepository: ConnectivityRepository?,
    locationRepository: LocationRepository?,
    weatherRepository: WeatherRepository? = null,
    placePhotoRepository: PlacePhotoRepository? = null,
    onBack: () -> Unit,
    onAuthenticationRequired: () -> Unit,
    onOpenVote: (String, Boolean) -> Unit,
    onCreateVote: () -> Unit,
    onCreateActivity: (ActivityFormTrip, LocalDate?) -> Unit,
    consumeSuggestionResult: (() -> Boolean)? = null,
    onCreateSuggestion: ((ActivityFormTrip, String) -> Unit)? = null,
    onEditActivity: ((ActivityFormTrip, String) -> Unit)? = null,
    activityRemovals: ActivityRemovalViewModel? = null,
    onMembersClick: () -> Unit,
    onTripsClick: () -> Unit,
    onMapClick: () -> Unit,
    onFriendsClick: () -> Unit,
    highlightedVoteId: String? = null,
    onHighlightedVoteVisible: (() -> Unit)? = null,
    onVotesTabSelected: () -> Unit = {},
) {
  val context = LocalContext.current
  var tab by rememberSaveable {
    mutableStateOf(
        when {
          highlightedVoteId != null -> TripSection.Votes
          openMap -> TripSection.Map
          else -> TripSection.Detail
        }
    )
  }
  val account by
      remember(authRepository) { authRepository.observeCurrentUser() }
          .collectAsStateWithLifecycle(initialValue = authRepository.getCurrentUser())
  val userId = account?.uid
  if (userId == null) {
    LaunchedEffect(Unit) { onAuthenticationRequired() }
    return
  }
  val tripMapFactory =
      remember(tripId, tripRepository, activityRepository, userRepository, photoRepository) {
        TripMapViewModel.factory(
            tripId = tripId,
            tripRepository = tripRepository,
            activityRepository = activityRepository,
            userRepository = userRepository,
            photoRepository = photoRepository,
        )
      }
  // One owner for the trip data and its consumers, regardless of which tab is visible.
  val tripDataOwner = key(tripId, userId) { rememberViewModelStoreOwner() }
  val tripModel: TripMapViewModel =
      viewModel(tripDataOwner, key = "trip_map_$tripId", factory = tripMapFactory)
  val tripState by tripModel.uiState.collectAsStateWithLifecycle()
  val loaded = tripState as? TripMapUiState.Loaded
  val zone = ZoneId.systemDefault()
  val today by rememberLocalDate(zone)
  // Keep trip actions read-only until the trip has loaded and its end date is known.
  val readOnly = fromHistory || loaded?.trip?.isCompletedOn(today, zone) != false
  var hasOpenedMap by rememberSaveable { mutableStateOf(false) }
  if (tab == TripSection.Map && !readOnly) SideEffect { hasOpenedMap = true }
  val locationFactory =
      if ((tab == TripSection.Map || hasOpenedMap) && (!readOnly || hasOpenedMap)) {
        val location = resolveLocationRepository(locationRepository, context)
        val connectivity =
            connectivityRepository ?: remember(context) { DefaultConnectivityRepository(context) }
        remember(tripId, userId, location, connectivity) {
          LocationViewModel.factory(tripId, userId, location, connectivity)
        }
      } else null
  val locationModel: LocationViewModel? = locationFactory?.let {
    viewModel(key = "trip_map_location_$tripId", factory = it)
  }
  LaunchedEffect(tripId, loaded?.trip?.endDate, readOnly) {
    if (loaded?.trip != null && readOnly) {
      if (locationModel != null) {
        locationModel.onLeaveTrip()
      } else {
        val location = resolveLocationRepository(locationRepository, context)
        runCatching { location.stopSharing(tripId) }
            .onFailure { Log.w("TripRoute", "Could not stop sharing for completed trip", it) }
      }
    }
  }
  val locationState = locationModel?.uiState?.collectAsStateWithLifecycle()?.value
  val photosCount by
      remember(tripId, tab) {
            if (tab == TripSection.Photos) {
              photoRepository.tripPhotos(tripId).map { it.size as Int? }.catch { emit(null) }
            } else kotlinx.coroutines.flow.flowOf(null)
          }
          .collectAsStateWithLifecycle(initialValue = null)
  val header =
      loaded?.trip?.let { trip ->
        TripHeaderUiState(
            name = trip.name,
            startDate = trip.startDate.toDate().toInstant().atZone(zone).toLocalDate(),
            endDate = trip.endDate.toDate().toInstant().atZone(zone).toLocalDate(),
            memberCount = trip.memberIds.distinct().size,
            members = trip.memberIds.distinct().mapNotNull { loaded.members[it] },
        )
      }
  val tabState = rememberSaveableStateHolder()
  BackHandler(onBack = onBack)
  // The form shows the trip's name and dates; Add is only offered once the trip has loaded.
  val formTrip = header?.let { ActivityFormTrip(it.name, it.startDate, it.endDate) }
  val openActivityForm: (LocalDate?) -> Unit = { day ->
    formTrip?.let { onCreateActivity(it, day) }
  }
  val editActivity: ((String) -> Unit)? =
      if (readOnly || onEditActivity == null) null
      else ({ activityId -> formTrip?.let { onEditActivity(it, activityId) } })
  val writableTrip = formTrip.takeUnless { readOnly }
  var showAdd by rememberSaveable { mutableStateOf(false) }
  val openAdd =
      writableTrip
          ?.takeIf { tab == TripSection.Detail || tab == TripSection.Votes }
          ?.let { { showAdd = true } }
  val openTab = { section: TripSection ->
    if (authRepository.getCurrentUser() == null) onAuthenticationRequired() else tab = section
  }
  ShowSuggestionResult(consumeSuggestionResult) { openTab(TripSection.Votes) }
  val showMapTab = { openTab(TripSection.Map) }
  TripScreen(
      trip = header,
      selectedTab = tab,
      isSharing = locationState?.isSharing == true,
      onBack = onBack,
      onTabSelected = {
        if (it == TripSection.Votes) onVotesTabSelected()
        openTab(it)
      },
      onPauseSharing = { locationModel?.stopSharing() },
      onMembersClick = onMembersClick,
      onAddClick = openAdd,
      showEndedBanner = readOnly && loaded?.trip != null,
      onTripsClick = onTripsClick,
      onMapClick = onMapClick,
      onFriendsClick = onFriendsClick,
  ) {
    tabState.SaveableStateProvider(tab.name) {
      if (highlightedVoteId != null && loaded == null) {
        TripLandingPlaceholder(tripState as? TripMapUiState.Error, tripModel::retryTrip)
        return@SaveableStateProvider
      }
      when (tab) {
        TripSection.Detail ->
            CompositionLocalProvider(LocalViewModelStoreOwner provides tripDataOwner) {
              ItineraryRoute(
                  tripId = tripId,
                  activityRepository = activityRepository,
                  activityObservation = tripModel,
                  voteRepository = voteRepository,
                  tripStartDate = header?.startDate,
                  tripEndDate = header?.endDate,
                  onAddActivity = if (readOnly) null else openActivityForm,
                  onOpenActivity = editActivity,
                  activityRemovals = activityRemovals,
                  onOpenVotes = { openTab(TripSection.Votes) },
                  placePhotos = placePhotoRepository,
                  tripError =
                      (tripState as? TripMapUiState.Error)?.let {
                        if (it.notFound) TripLoadError.NOT_FOUND else TripLoadError.FAILED
                      },
                  onRetryTrip = tripModel::retryTrip,
                  forecast =
                      rememberTripForecast(
                          loaded?.trip?.destinations?.firstOrNull(),
                          header?.startDate,
                          header?.endDate,
                          weatherRepository,
                      ),
              )
            }
        // Keep the map and its camera state when trip loading changes action availability.
        TripSection.Map ->
            TripMapRoute(
                tripId = tripId,
                tripMapViewModelFactory = tripMapFactory,
                locationViewModelFactory = locationFactory,
                readOnly = readOnly,
                currentUserId = userId,
                sharedTripModel = tripModel,
            )
        TripSection.Votes ->
            TripVotes(
                tripId,
                loaded?.trip?.name.orEmpty(),
                authRepository,
                readOnly,
                voteRepository,
                tripRepository,
                onAuthenticationRequired,
                onOpenVote,
                onCreateVote,
                highlightedVoteId,
                onHighlightedVoteVisible,
            )
        TripSection.Photos -> {
          val connectivity =
              connectivityRepository ?: remember(context) { DefaultConnectivityRepository(context) }
          val location = resolveLocationRepository(locationRepository, context)
          PhotosRoute(
              photoRepository = photoRepository,
              connectivityRepository = connectivity,
              locationRepository = location,
              tripId = tripId,
              currentUserId = userId,
              onOpenMap = showMapTab,
              tripName = loaded?.trip?.name.orEmpty(),
              summary =
                  photosCount?.let { count ->
                    val memberCount = loaded?.trip?.memberIds?.distinct()?.size ?: 0
                    stringResource(
                        R.string.trip_photo_summary,
                        pluralStringResource(R.plurals.trip_photo_count, count, count),
                        pluralStringResource(R.plurals.trip_person_count, memberCount, memberCount),
                    )
                  },
              readOnly = readOnly,
          )
        }
      }
    }
  }
  val dismissAdd = { showAdd = false }
  TripAddSheet(showAdd, writableTrip, dismissAdd) { trip ->
    val suggest = onCreateSuggestion?.takeIf { userId in loaded?.trip?.memberIds.orEmpty() }
    AddToTripSheet(
        onDismiss = dismissAdd,
        onActivity = { openActivityForm(null) },
        onSuggestion =
            suggest?.let { create ->
              {
                create
                    .takeIf { authRepository.getCurrentUser()?.uid == userId }
                    ?.invoke(trip, userId)
              }
            },
        onVote = onCreateVote,
    )
  }
}

@Composable
private fun TripAddSheet(
    visible: Boolean,
    writableTrip: ActivityFormTrip?,
    onDismiss: () -> Unit,
    content: @Composable (ActivityFormTrip) -> Unit,
) {
  if (!visible) return
  if (writableTrip == null) SideEffect(onDismiss) else content(writableTrip)
}

@Composable
private fun ShowSuggestionResult(
    consume: (() -> Boolean)?,
    openVotes: () -> Unit,
) {
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val latestConsume by rememberUpdatedState(consume)
  val latestOpenVotes by rememberUpdatedState(openVotes)
  if (consume != null) {
    LaunchedEffect(lifecycle) {
      lifecycle.withResumed { if (latestConsume?.invoke() == true) latestOpenVotes() }
    }
  }
}

@Composable
private fun TripLandingPlaceholder(error: TripMapUiState.Error?, onRetry: () -> Unit) {
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    when {
      error == null -> Text(stringResource(R.string.trip_map_trip_loading))
      error.notFound -> VoteErrorContent(R.string.itinerary_trip_not_found, onRetry)
      else -> VoteErrorContent(R.string.trip_map_trip_load_error, onRetry)
    }
  }
}

/** Returns the injected repository, or the application's one when none was injected. */
private fun resolveLocationRepository(
    injected: LocationRepository?,
    context: Context,
): LocationRepository =
    injected ?: (context.applicationContext as RoamigoApplication).locationRepository

@Composable
internal fun rememberLocalDate(zone: ZoneId) =
    produceState(initialValue = LocalDate.now(zone), key1 = zone) {
      while (true) {
        val nextDate = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant()
        val remainingMillis = Duration.between(Instant.now(), nextDate).toMillis().coerceAtLeast(1)
        delay(remainingMillis)
        value = LocalDate.now(zone)
      }
    }

@Composable
private fun TripVotes(
    tripId: String,
    tripName: String,
    auth: AuthRepository,
    readOnly: Boolean,
    repository: VoteRepository,
    tripRepository: TripRepository,
    onAuthenticationRequired: () -> Unit,
    onOpenVote: (String, Boolean) -> Unit,
    onCreateVote: () -> Unit,
    highlightedVoteId: String?,
    onHighlightedVoteVisible: (() -> Unit)?,
) {
  var selectedVoteId by rememberSaveable { mutableStateOf<String?>(null) }
  var confirmClose by rememberSaveable { mutableStateOf(false) }
  val userId = auth.getCurrentUser()?.uid
  val context = LocalContext.current
  val hintStore = remember(context) { PreferencesVotesHintStore(context) }
  val snackbarHostState = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val voteSavedMessage = stringResource(R.string.vote_saved)
  VotesRoute(
      voteRepository = repository,
      tripRepository = tripRepository,
      tripId = tripId,
      currentUserId = userId.orEmpty(),
      tripName = tripName,
      onOpenVote = { voteId ->
        if (auth.getCurrentUser() == null) onAuthenticationRequired()
        else onOpenVote(voteId, readOnly)
      },
      onOpenLiveVote = { voteId ->
        if (auth.getCurrentUser() == null) onAuthenticationRequired()
        else {
          confirmClose = false
          selectedVoteId = voteId
        }
      },
      onCloseVote =
          if (readOnly) null
          else
              { voteId ->
                if (auth.getCurrentUser() == null) onAuthenticationRequired()
                else {
                  confirmClose = true
                  selectedVoteId = voteId
                }
              },
      onCreateVote = { if (!readOnly) onCreateVote() },
      readOnly = readOnly,
      hintStore = hintStore,
      snackbarHostState = snackbarHostState,
      highlightedVoteId = highlightedVoteId,
      onHighlightedVoteVisible = onHighlightedVoteVisible,
  )
  val voteId = selectedVoteId
  if (voteId != null && userId != null) {
    if (confirmClose) {
      VoteCloseDialog(
          voteId,
          { VoteViewModel(repository, tripId, it, userId) },
          onDismiss = { selectedVoteId = null },
      )
    } else {
      VoteDialog(
          voteId,
          { VoteViewModel(repository, tripId, it, userId) },
          onDismiss = { selectedVoteId = null },
          onVoteSaved = {
            selectedVoteId = null
            scope.launch {
              snackbarHostState.currentSnackbarData?.dismiss()
              snackbarHostState.showSnackbar(voteSavedMessage, withDismissAction = true)
            }
          },
      )
    }
  }
}
