// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.trip

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.location.LocationRepository
import com.swent.roamigo.model.photo.PhotoRepository
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.sync.TripSyncRepository
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.isOrganizer
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.model.weather.WeatherRepository
import com.swent.roamigo.ui.map.TripMapRoute
import com.swent.roamigo.ui.photos.PhotosRoute
import com.swent.roamigo.ui.photos.rememberPhotoUri
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.components.AddToTripSheet
import com.swent.roamigo.ui.trip.itinerary.ActivityRemovalViewModel
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.delay

/**
 * Coordinates a single trip: the selected section, the state its sections share, and the actions
 * that leave the trip. [rememberTripSharedState] loads the trip, [rememberTripLocationSharing] runs
 * the location sharing, and [TripSectionHost] shows the selected section.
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

  // Shared state: the trip every section shows, and whether its actions are open.
  val shared =
      rememberTripSharedState(
          tripId = tripId,
          currentUserId = currentUserId,
          fromHistory = fromHistory,
          owner = tripDataOwner,
          tripRepository = tripRepository,
          activityRepository = activityRepository,
          userRepository = userRepository,
          photoRepository = photoRepository,
          connectivityRepository = connectivityRepository,
          tripSyncRepository = tripSyncRepository,
          clock = clock,
      )
  val loaded = shared.loaded
  val header = shared.header
  val readOnly = shared.readOnly
  val sharing =
      rememberTripLocationSharing(
          tripId = tripId,
          currentUserId = currentUserId,
          owner = tripDataOwner,
          trip = loaded?.trip,
          readOnly = readOnly,
          mapSelected = tab == TripSection.Map,
          locationRepository = locationRepository,
          connectivity = shared.connectivity,
      )

  // Actions: each one checks again that the account that opened the trip is still signed in.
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
  val openTab = { section: TripSection -> if (canUseTrip()) tab = section }
  ShowSuggestionResult(consumeSuggestionResult) { openTab(TripSection.Votes) }

  // The confirmation is drawn over the Plan's own messages, and Undo only lasts a few seconds. It
  // waits until the Plan has told its removal message.
  val removalMessage =
      scopedRemovals?.uiState?.collectAsStateWithLifecycle()?.value?.messageFor(tripId)
  val planTellsRemoval = tab == TripSection.Detail && removalMessage != null

  // Header, tabs and the selected section.
  TripScreen(
      trip = header,
      selectedTab = tab,
      isSharing = sharing.isSharing,
      syncState = shared.syncState,
      lastConfirmedAt = shared.lastConfirmedAt,
      today = shared.today,
      zone = shared.zone,
      onBack = onBack,
      onTabSelected = { section ->
        if (canUseTrip()) {
          if (section == TripSection.Votes) onVotesTabSelected()
          tab = section
        }
      },
      onPauseSharing = sharing.pause,
      onMembersClick = onMembersClick.forTripAccount(::canUseTrip),
      onAddClick = openAdd,
      showEndedBanner = readOnly && loaded?.trip != null,
      onRetryStopSharing = sharing.onRetryStop,
      sentConfirmation = shared.sentConfirmation.takeUnless { planTellsRemoval },
      onConfirmationShown = shared.sync::onConfirmationShown,
      onTripsClick = onTripsClick,
      onMapClick = onMapClick,
      onFriendsClick = onFriendsClick,
  ) {
    TripSectionHost(
        owner = tripDataOwner,
        selected = tab,
        waitingForTrip = highlightedVoteId != null && loaded == null,
        tripError = shared.error,
        onRetryTrip = shared.model::retryTrip,
    ) { section ->
      when (section) {
        TripSection.Detail ->
            TripDetailSection(
                tripId = tripId,
                shared = shared,
                voteRepository = voteRepository,
                weatherRepository = weatherRepository,
                placePhotoRepository = placePhotoRepository,
                onAddActivity = openActivityForm,
                onSelectedDayChange = onPlanDayChange,
                onOpenActivity = editActivity,
                activityRemovals = scopedRemovals,
                onOpenVotes = { openTab(TripSection.Votes) },
                activityRepository = activityRepository,
            )
        // Keep the map and its camera state when trip loading changes action availability.
        TripSection.Map ->
            TripMapRoute(
                tripId = tripId,
                locationViewModelFactory = sharing.factory,
                readOnly = readOnly,
                currentUserId = currentUserId,
                sharedTripModel = shared.model,
            )
        TripSection.Votes ->
            TripVotes(
                tripId,
                currentUserId,
                shared.votesReadOnly,
                voteRepository,
                tripRepository,
                shared.model,
                loaded?.members.orEmpty().mapValues { it.value.displayName },
                // Only photographerNames excludes the map's fallback labels derived from user IDs.
                loaded?.members?.filterKeys { it in loaded.photographerNames }.orEmpty(),
                ::canUseTrip,
                {
                  hasVoteWriteAccess(
                      shared.model.uiState.value,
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
        TripSection.Photos ->
            PhotosRoute(
                photoRepository = photoRepository,
                connectivityRepository = shared.connectivity,
                locationRepository =
                    resolveLocationRepository(locationRepository, LocalContext.current),
                tripId = tripId,
                currentUserId = currentUserId,
                onOpenMap = { openTab(TripSection.Map) },
                memberCount = header?.memberCount,
                readOnly = readOnly,
                photoUri = photoUri,
            )
      }
    }
  }

  // The add sheet, open only while the trip can change.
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

/**
 * The day the plan shows, and how to change it. A plan that shows no day yet keeps the last chosen
 * one. It is saved as text, since a day is not a type the saved state can hold.
 */
@Composable
private fun rememberPlanDay(): Pair<LocalDate?, (LocalDate?) -> Unit> {
  var text by rememberSaveable { mutableStateOf<String?>(null) }
  return text?.let(LocalDate::parse) to { day -> day?.let { text = it.toString() } }
}
