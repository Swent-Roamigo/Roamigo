// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.trip

import android.content.Context
import android.net.Uri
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
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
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
import com.swent.roamigo.model.sync.ConnectivityTripSyncRepository
import com.swent.roamigo.model.sync.TripSyncRepository
import com.swent.roamigo.model.sync.TripSyncState
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.isCompletedOn
import com.swent.roamigo.model.trip.isOrganizer
import com.swent.roamigo.model.trip.isWritableBy
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.model.weather.WeatherRepository
import com.swent.roamigo.ui.map.LocationViewModel
import com.swent.roamigo.ui.map.TripMapRoute
import com.swent.roamigo.ui.map.TripMapUiState
import com.swent.roamigo.ui.map.TripMapViewModel
import com.swent.roamigo.ui.photos.PhotosRoute
import com.swent.roamigo.ui.photos.rememberPhotoUri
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
import com.swent.roamigo.ui.trip.voting.VotesUiState
import com.swent.roamigo.ui.trip.voting.components.VoteErrorContent
import com.swent.roamigo.ui.trip.voting.invalidatesBallotDraft
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * Hosts the tabs and shared UI state for a single trip.
 *
 * @param tripSyncRepository tells the header whether the trip's offline work is waiting, being sent
 *   or sent; without it the header only follows the connection.
 * @param clock tells today's date, which decides when the trip has ended and becomes read-only.
 */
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
    tripSyncRepository: TripSyncRepository? = null,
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
    onInviteClick: (() -> Unit)? = null,
    onTripsClick: () -> Unit,
    onMapClick: () -> Unit,
    onFriendsClick: () -> Unit,
    highlightedVoteId: String? = null,
    onHighlightedVoteVisible: (() -> Unit)? = null,
    clock: Clock = Clock.systemDefaultZone(),
    onVotesTabSelected: () -> Unit = {},
    entryOwner: ViewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current),
    photoUri: (File) -> Uri = rememberPhotoUri(),
) {
  val scopeStore =
      viewModel(TripScopeStore::class, entryOwner, factory = TripScopeStore.factory(authRepository))
  val session by scopeStore.session.collectAsStateWithLifecycle()
  val currentUserId = authRepository.getCurrentUser()?.uid
  if (currentUserId == null) {
    LaunchedEffect(Unit) { onAuthenticationRequired() }
    return
  }
  if (session.userId != currentUserId) return
  val tripDataOwner = scopeStore.ownerFor(tripId, entryOwner)
  val removalOwner = activityRemovals?.accountId?.collectAsStateWithLifecycle()?.value
  val scopedRemovals = activityRemovals.takeIf { removalOwner == currentUserId }
  val context = LocalContext.current
  var tab by
      key(tripDataOwner.saveKey) {
        rememberSaveable {
          mutableStateOf(
              when {
                highlightedVoteId != null -> TripSection.Votes
                openMap -> TripSection.Map
                else -> TripSection.Detail
              }
          )
        }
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
  val tripModel: TripMapViewModel =
      viewModel(tripDataOwner, key = "trip_map_$tripId", factory = tripMapFactory)
  val tripState by tripModel.uiState.collectAsStateWithLifecycle()
  val lastConfirmedAt by tripModel.lastConfirmedAt.collectAsStateWithLifecycle()
  val connectivity =
      remember(context, connectivityRepository) {
        connectivityRepository ?: DefaultConnectivityRepository(context)
      }
  val syncModel: TripSyncViewModel =
      viewModel(
          tripDataOwner,
          key = "trip_sync_$tripId",
          factory =
              TripSyncViewModel.factory(
                  tripId,
                  tripSyncRepository ?: ConnectivityTripSyncRepository(connectivity),
              ),
      )
  // A collected state keeps its last value until the new flow emits. The key drops it with its
  // trip, account and session, so the previous one's state and confirmation are never shown.
  val syncState =
      key(tripDataOwner.saveKey) { syncModel.syncState.collectAsStateWithLifecycle().value }
  val sentConfirmation =
      key(tripDataOwner.saveKey) { syncModel.confirmation.collectAsStateWithLifecycle().value }
  // The confirmation is drawn over the Plan's own messages, and Undo only lasts a few seconds. It
  // waits until the Plan has told its removal message.
  val removalMessage =
      scopedRemovals?.uiState?.collectAsStateWithLifecycle()?.value?.messageFor(tripId)
  val planTellsRemoval = tab == TripSection.Detail && removalMessage != null
  LaunchedEffect(connectivity, tripModel) {
    connectivity.isOnline.drop(1).filter { it }.collect { tripModel.refreshTrip() }
  }
  val loaded = tripState as? TripMapUiState.Loaded
  val zone = clock.zone
  val today by rememberLocalDate(clock)
  // Keep trip actions read-only until the trip has loaded and its end date is known.
  val readOnly = fromHistory || loaded?.trip?.isCompletedOn(today, zone) != false
  var hasOpenedMap by key(tripDataOwner.saveKey) { rememberSaveable { mutableStateOf(false) } }
  if (tab == TripSection.Map && !readOnly) SideEffect { hasOpenedMap = true }
  val locationFactory =
      if ((tab == TripSection.Map || hasOpenedMap) && (!readOnly || hasOpenedMap)) {
        val location = resolveLocationRepository(locationRepository, context)
        remember(tripId, currentUserId, location, connectivity) {
          LocationViewModel.factory(tripId, currentUserId, location, connectivity)
        }
      } else null
  val locationModel: LocationViewModel? = locationFactory?.let {
    viewModel(tripDataOwner, key = "trip_map_location_$tripId", factory = it)
  }
  val endedSharing =
      viewModel(
          EndedTripSharingViewModel::class,
          tripDataOwner,
          factory =
              EndedTripSharingViewModel.factory(tripId) {
                resolveLocationRepository(locationRepository, context)
              },
      )
  val sharingStopFailed by endedSharing.stopFailed.collectAsStateWithLifecycle()
  LaunchedEffect(tripDataOwner, loaded?.trip?.endDate, readOnly) {
    stopEndedTripSharing(loaded?.trip, readOnly, locationModel, endedSharing)
  }
  val locationState = locationModel?.uiState?.collectAsStateWithLifecycle()?.value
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
  val tabState = key(tripDataOwner.saveKey) { rememberSaveableStateHolder() }
  BackHandler(onBack = onBack)
  fun canUseTrip(): Boolean {
    val current = authRepository.getCurrentUser()?.uid
    if (current == null) onAuthenticationRequired()
    return current == currentUserId
  }

  val writableTrip =
      header?.takeUnless { readOnly }?.let { ActivityFormTrip(it.name, it.startDate, it.endDate) }
  val openActivityForm = onCreateActivity.forWritableTrip(writableTrip, ::canUseTrip)
  val (planDay, onPlanDayChange) = key(tripDataOwner.saveKey) { rememberPlanDay() }
  val createVote = onCreateVote.forTripAccount(::canUseTrip)
  val editActivity = onEditActivity?.forWritableTrip(writableTrip, ::canUseTrip)
  var showAdd by key(tripDataOwner.saveKey) { rememberSaveable { mutableStateOf(false) } }
  val openAdd =
      writableTrip
          ?.takeIf { tab == TripSection.Detail || tab == TripSection.Votes }
          ?.let { { showAdd = true } }
  val votesReadOnly = fromHistory || loaded?.trip?.isWritableBy(currentUserId, today, zone) == false
  val openTab = { section: TripSection -> if (canUseTrip()) tab = section }
  ShowSuggestionResult(consumeSuggestionResult) { openTab(TripSection.Votes) }
  val showMapTab = { openTab(TripSection.Map) }
  val renderTabs: @Composable () -> Unit = {
    tabState.SaveableStateProvider(tab.name) {
      if (highlightedVoteId != null && loaded == null) {
        TripLandingPlaceholder(tripState as? TripMapUiState.Error, tripModel::retryTrip)
        return@SaveableStateProvider
      }
      when (tab) {
        TripSection.Detail ->
            ItineraryRoute(
                tripId = tripId,
                activityObservation = tripModel,
                voteRepository = voteRepository,
                tripStartDate = header?.startDate,
                tripEndDate = header?.endDate,
                onAddActivity = openActivityForm,
                onSelectedDayChange = onPlanDayChange,
                onOpenActivity = editActivity,
                activityRemovals = scopedRemovals,
                onOpenVotes = { openTab(TripSection.Votes) },
                placePhotos = placePhotoRepository,
                tripError =
                    (tripState as? TripMapUiState.Error)?.let {
                      when {
                        it.unavailableOffline -> TripLoadError.UNAVAILABLE_OFFLINE
                        it.notFound -> TripLoadError.NOT_FOUND
                        else -> TripLoadError.FAILED
                      }
                    },
                onRetryTrip = tripModel::retryTrip,
                forecast =
                    rememberTripForecast(
                        loaded?.trip?.destinations?.firstOrNull(),
                        header?.startDate,
                        header?.endDate,
                        weatherRepository,
                    ),
                isOffline = syncState is TripSyncState.Offline,
                activityRepository = activityRepository,
            )
        // Keep the map and its camera state when trip loading changes action availability.
        TripSection.Map ->
            TripMapRoute(
                tripId = tripId,
                locationViewModelFactory = locationFactory,
                readOnly = readOnly,
                currentUserId = currentUserId,
                sharedTripModel = tripModel,
            )
        TripSection.Votes ->
            TripVotes(
                tripId,
                currentUserId,
                votesReadOnly,
                voteRepository,
                tripRepository,
                tripModel,
                loaded?.members.orEmpty().mapValues { it.value.displayName },
                ::canUseTrip,
                {
                  hasVoteWriteAccess(
                      tripModel.uiState.value,
                      authRepository,
                      currentUserId,
                      fromHistory,
                      clock,
                  )
                },
                onOpenVote,
                onCreateVote,
                highlightedVoteId,
                onHighlightedVoteVisible,
                clock,
            )
        TripSection.Photos -> {
          val location = resolveLocationRepository(locationRepository, context)
          PhotosRoute(
              photoRepository = photoRepository,
              connectivityRepository = connectivity,
              locationRepository = location,
              tripId = tripId,
              currentUserId = currentUserId,
              onOpenMap = showMapTab,
              memberCount = header?.memberCount,
              readOnly = readOnly,
              photoUri = photoUri,
          )
        }
      }
    }
  }
  TripScreen(
      trip = header,
      selectedTab = tab,
      isSharing = locationState?.isSharing == true,
      syncState = syncState,
      lastConfirmedAt = lastConfirmedAt,
      today = today,
      zone = zone,
      onBack = onBack,
      onTabSelected = { section ->
        if (canUseTrip()) {
          if (section == TripSection.Votes) onVotesTabSelected()
          tab = section
        }
      },
      onPauseSharing = locationModel?.let { it::stopSharing } ?: {},
      onMembersClick = onMembersClick.forTripAccount(::canUseTrip),
      onAddClick = openAdd,
      showEndedBanner = readOnly && loaded?.trip != null,
      onRetryStopSharing = if (sharingStopFailed) endedSharing::stopSharing else null,
      sentConfirmation = sentConfirmation.takeUnless { planTellsRemoval },
      onConfirmationShown = { sentConfirmation?.let(syncModel::onConfirmationShown) },
      onTripsClick = onTripsClick,
      onMapClick = onMapClick,
      onFriendsClick = onFriendsClick,
  ) {
    CompositionLocalProvider(LocalViewModelStoreOwner provides tripDataOwner, content = renderTabs)
  }
  val canSuggest = loaded != null && currentUserId in loaded.trip.memberIds
  val canInvite = loaded != null && loaded.trip.isOrganizer(currentUserId)
  val dismissAdd = { showAdd = false }
  TripAddSheet(showAdd, writableTrip, dismissAdd) { trip ->
    val suggest = onCreateSuggestion?.takeIf { canSuggest }
    AddToTripSheet(
        onDismiss = dismissAdd,
        onActivity = { openActivityForm?.invoke(planDay) },
        onSuggestion =
            suggest?.let { create ->
              {
                if (authRepository.getCurrentUser()?.uid == currentUserId)
                    create(trip, currentUserId)
              }
            },
        onVote = createVote,
        tripName = trip.name,
        onInvite = onInviteClick?.takeIf { canInvite },
    )
  }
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

private fun (() -> Unit).forTripAccount(canUseTrip: () -> Boolean): () -> Unit = {
  if (canUseTrip()) this()
}

private fun <T> ((ActivityFormTrip, T) -> Unit).forWritableTrip(
    trip: ActivityFormTrip?,
    canUseTrip: () -> Boolean,
): ((T) -> Unit)? {
  if (trip == null) return null
  return { input -> if (canUseTrip()) this(trip, input) }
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
      error.unavailableOffline -> VoteErrorContent(R.string.trip_unavailable_offline, onRetry)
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

/** Today's date in [clock]'s time zone, updated when the day changes. */
@Composable
internal fun rememberLocalDate(clock: Clock) =
    produceState(initialValue = LocalDate.now(clock), key1 = clock) {
      while (true) {
        val nextDate = LocalDate.now(clock).plusDays(1).atStartOfDay(clock.zone).toInstant()
        val remainingMillis =
            Duration.between(Instant.now(clock), nextDate).toMillis().coerceAtLeast(1)
        delay(remainingMillis)
        value = LocalDate.now(clock)
      }
    }

private fun hasVoteWriteAccess(
    state: TripMapUiState,
    auth: AuthRepository,
    userId: String,
    fromHistory: Boolean,
    clock: Clock,
): Boolean =
    !fromHistory &&
        auth.getCurrentUser()?.uid == userId &&
        (state as? TripMapUiState.Loaded)
            ?.trip
            ?.isWritableBy(
                userId,
                LocalDate.now(clock),
                clock.zone,
            ) == true

@Composable
private fun TripVotes(
    tripId: String,
    userId: String,
    readOnly: Boolean,
    repository: VoteRepository,
    tripRepository: TripRepository,
    activityObservation: TripActivityObservation,
    authorNames: Map<String, String>,
    isCurrentAccount: () -> Boolean,
    canWrite: () -> Boolean,
    onOpenVote: (String, Boolean) -> Unit,
    onCreateVote: () -> Unit,
    highlightedVoteId: String?,
    onHighlightedVoteVisible: (() -> Unit)?,
    clock: Clock,
) {
  var selectedVoteId by rememberSaveable { mutableStateOf<String?>(null) }
  var confirmClose by rememberSaveable { mutableStateOf(false) }
  val context = LocalContext.current
  val hintStore = remember(context) { PreferencesVotesHintStore(context) }
  val snackbarHostState = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val voteSavedMessage = stringResource(R.string.vote_saved)
  VotesRoute(
      voteRepository = repository,
      tripRepository = tripRepository,
      activityObservation = activityObservation,
      tripId = tripId,
      currentUserId = userId,
      // VotesRoute delegates exact-ID detail navigation with mutations disabled.
      onOpenVote = { voteId -> if (isCurrentAccount()) onOpenVote(voteId, true) },
      onOpenLiveVote = { voteId ->
        confirmClose = false
        selectedVoteId = voteId
      },
      onCloseVote = { voteId ->
        // VotesRoute checks current eligibility before forwarding the close action.
        confirmClose = true
        selectedVoteId = voteId
      },
      onCreateVote = onCreateVote,
      readOnly = readOnly,
      hintStore = hintStore,
      snackbarHostState = snackbarHostState,
      highlightedVoteId = highlightedVoteId,
      onHighlightedVoteVisible = onHighlightedVoteVisible,
      clock = clock,
      authorNames = authorNames,
      canWrite = canWrite,
      checkAccount = isCurrentAccount,
      interactionHost = { state, canAct ->
        val id = selectedVoteId
        val ready = state as? VotesUiState.Ready
        val invalidated =
            id != null &&
                (readOnly ||
                    ready?.invalidatesBallotDraft(id) == true ||
                    state == VotesUiState.Empty)
        LaunchedEffect(id, invalidated) {
          if (invalidated && selectedVoteId == id) selectedVoteId = null
        }
        if (id != null && !invalidated) {
          val model: (String) -> VoteViewModel = {
            VoteViewModel(
                repository,
                tripId,
                it,
                userId,
                observeParticipation = confirmClose,
                canWrite = {
                  val accountMatches = isCurrentAccount()
                  if (!accountMatches && selectedVoteId == id) selectedVoteId = null
                  accountMatches && selectedVoteId == id && canAct(id)
                },
            )
          }
          if (confirmClose) {
            VoteCloseDialog(id, model, onDismiss = { selectedVoteId = null })
          } else {
            VoteDialog(
                id,
                model,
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
      },
  )
}

/**
 * The day the plan shows, and how to change it. A plan that shows no day yet keeps the last chosen
 * one. It is saved as text, since a day is not a type the saved state can hold.
 */
@Composable
private fun rememberPlanDay(): Pair<LocalDate?, (LocalDate?) -> Unit> {
  var text by rememberSaveable { mutableStateOf<String?>(null) }
  return text?.let(LocalDate::parse) to { day -> day?.let { text = it.toString() } }
}
