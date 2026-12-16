// Author : Constantin Dunoyer de Segonzac
// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.trip

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.sync.TripSyncState
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.isWritableBy
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.weather.WeatherRepository
import com.swent.roamigo.ui.map.MemberDisplayInfo
import com.swent.roamigo.ui.map.TripMapUiState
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
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.launch

/**
 * Hosts the [selected] section of the trip whose models live in [owner], and keeps each section's
 * saved state while another one is shown.
 *
 * @param waitingForTrip shows the trip's loading state or error instead of the section, for an
 *   entry that cannot show anything useful before the trip has loaded.
 * @param modifier applies to that loading state or error; each section takes its own.
 */
@Composable
internal fun TripSectionHost(
    owner: TripScopeOwner,
    selected: TripSection,
    waitingForTrip: Boolean,
    tripError: TripMapUiState.Error?,
    onRetryTrip: () -> Unit,
    modifier: Modifier = Modifier,
    section: @Composable (TripSection) -> Unit,
) {
  key(owner.saveKey) {
    val sectionStates = rememberSaveableStateHolder()
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
      sectionStates.SaveableStateProvider(selected.name) {
        if (waitingForTrip) TripLandingPlaceholder(tripError, onRetryTrip, modifier)
        else section(selected)
      }
    }
  }
}

/** The trip's plan, sharing the trip's activity listener with the map. */
@Composable
internal fun TripDetailSection(
    tripId: String,
    shared: TripSharedState,
    voteRepository: VoteRepository,
    weatherRepository: WeatherRepository?,
    placePhotoRepository: PlacePhotoRepository?,
    onAddActivity: ((LocalDate?) -> Unit)?,
    onSelectedDayChange: (LocalDate?) -> Unit,
    onOpenActivity: ((String) -> Unit)?,
    activityRemovals: ActivityRemovalViewModel?,
    onOpenVotes: () -> Unit,
    activityRepository: ActivityRepository,
    modifier: Modifier = Modifier,
) {
  val header = shared.header
  ItineraryRoute(
      tripId = tripId,
      activityObservation = shared.model,
      voteRepository = voteRepository,
      tripStartDate = header?.startDate,
      tripEndDate = header?.endDate,
      onAddActivity = onAddActivity,
      onSelectedDayChange = onSelectedDayChange,
      onOpenActivity = onOpenActivity,
      activityRemovals = activityRemovals,
      onOpenVotes = onOpenVotes,
      modifier = modifier,
      placePhotos = placePhotoRepository,
      tripError = shared.error?.toTripLoadError(),
      onRetryTrip = shared.model::retryTrip,
      forecast =
          rememberTripForecast(
              shared.loaded?.trip?.destinations?.firstOrNull(),
              header?.startDate,
              header?.endDate,
              weatherRepository,
          ),
      isOffline = shared.syncState is TripSyncState.Offline,
      activityRepository = activityRepository,
  )
}

/** Why the trip could not load, as the plan words it. */
internal fun TripMapUiState.Error.toTripLoadError(): TripLoadError =
    when {
      unavailableOffline -> TripLoadError.UNAVAILABLE_OFFLINE
      notFound -> TripLoadError.NOT_FOUND
      else -> TripLoadError.FAILED
    }

@Composable
private fun TripLandingPlaceholder(
    error: TripMapUiState.Error?,
    onRetry: () -> Unit,
    modifier: Modifier,
) {
  Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    when {
      error == null -> Text(stringResource(R.string.trip_map_trip_loading))
      error.notFound -> VoteErrorContent(R.string.itinerary_trip_not_found, onRetry)
      error.unavailableOffline -> VoteErrorContent(R.string.trip_unavailable_offline, onRetry)
      else -> VoteErrorContent(R.string.trip_map_trip_load_error, onRetry)
    }
  }
}

/**
 * Whether [userId] may change the trip's votes right now. It reads the current account and date
 * when asked rather than at the last composition, so an ended trip or a new account blocks a ballot
 * before the next frame.
 */
internal fun hasVoteWriteAccess(
    state: TripMapUiState,
    auth: AuthRepository,
    userId: String,
    fromHistory: Boolean,
    clock: Clock,
): Boolean {
  val trip = (state as? TripMapUiState.Loaded)?.trip ?: return false
  return !fromHistory &&
      auth.getCurrentUser()?.uid == userId &&
      trip.isWritableBy(userId, LocalDate.now(clock), clock.zone)
}

/** The trip's votes, with the ballot and close dialogs they open. */
@Composable
internal fun TripVotes(
    tripId: String,
    userId: String,
    readOnly: Boolean,
    repository: VoteRepository,
    tripRepository: TripRepository,
    activityObservation: TripActivityObservation,
    authorNames: Map<String, String>,
    members: Map<String, MemberDisplayInfo>,
    isCurrentAccount: () -> Boolean,
    canWrite: () -> Boolean,
    onOpenVote: (String, Boolean) -> Unit,
    onCreateVote: () -> Unit,
    highlightedVoteId: String?,
    onHighlightedVoteVisible: (() -> Unit)?,
    clock: Clock,
    modifier: Modifier = Modifier,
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
      modifier = modifier,
      readOnly = readOnly,
      hintStore = hintStore,
      snackbarHostState = snackbarHostState,
      highlightedVoteId = highlightedVoteId,
      onHighlightedVoteVisible = onHighlightedVoteVisible,
      clock = clock,
      authorNames = authorNames,
      members = members,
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
