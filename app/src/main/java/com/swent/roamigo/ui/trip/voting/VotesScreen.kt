// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.IconTile
import com.swent.roamigo.ui.components.TripActionButton
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.trip.rememberLocalDate
import com.swent.roamigo.ui.trip.voting.components.VoteErrorContent
import com.swent.roamigo.ui.trip.voting.components.VotesHintCard
import com.swent.roamigo.ui.trip.voting.components.VotesList
import java.time.Clock
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * Connects [voteRepository] state and actions to [VotesScreen].
 *
 * @param clock tells today's date, which decides whether the trip has ended and ties can still be
 *   resolved.
 */
@Composable
fun VotesRoute(
    voteRepository: VoteRepository,
    tripId: String,
    currentUserId: String,
    tripName: String,
    onOpenVote: (String) -> Unit,
    onOpenLiveVote: (String) -> Unit,
    onCreateVote: () -> Unit,
    modifier: Modifier = Modifier,
    onCloseVote: ((String) -> Unit)? = null,
    readOnly: Boolean = false,
    hintStore: VotesHintStore = NoVotesHint,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    tripRepository: TripRepository,
    clock: Clock = Clock.systemDefaultZone(),
    votesViewModelFactory: ViewModelProvider.Factory =
        VotesViewModel.factory(voteRepository, tripId, currentUserId, hintStore),
    resolutionViewModelFactory: ViewModelProvider.Factory =
        TieResolutionViewModel.factory(
            voteRepository,
            tripRepository,
            tripId,
            currentUserId,
            readOnly,
            clock,
        ),
    highlightedVoteId: String? = null,
    onHighlightedVoteVisible: (() -> Unit)? = null,
) {
  val scopeKey = "$tripId-$currentUserId-$readOnly"
  val viewModel: VotesViewModel =
      viewModel(
          key = "votes-$scopeKey",
          factory = votesViewModelFactory,
      )
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val hintVisible by viewModel.hintVisible.collectAsStateWithLifecycle()
  val resolution: TieResolutionViewModel =
      viewModel(
          key = "resolution-$scopeKey",
          factory = resolutionViewModelFactory,
      )
  val resolutionState by resolution.state.collectAsStateWithLifecycle()
  val listState = rememberLazyListState()
  if (highlightedVoteId != null && onHighlightedVoteVisible != null) {
    ReportHighlightedVoteVisibility(listState, highlightedVoteId, onHighlightedVoteVisible)
  }
  val today by rememberLocalDate(clock)
  LaunchedEffect(today) { resolution.refreshEligibility() }
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    resolution.refreshEligibility()
    viewModel.refreshHint()
  }
  val source = resolutionState.revoteSource
  if (source != null) {
    key(source.uid) {
      // A cancelled form releases its draft ViewModel; configuration changes retain it.
      CompositionLocalProvider(LocalViewModelStoreOwner provides rememberViewModelStoreOwner()) {
        CreateVoteRoute(
            voteRepository,
            tripId,
            currentUserId,
            onBack = { resolution.dismiss() },
            onVoteCreated = { id ->
              resolution.dismiss()
              onOpenLiveVote(id)
            },
            revoteSource = source,
            eligibility = resolutionState.eligibility,
            onRetryEligibility = resolution::refreshEligibility,
            beforeSubmit = { resolution.validateRevoteSubmission().await() },
        )
      }
    }
    return
  }
  OwnerDecisionHost(
      state,
      resolutionState,
      resolution::selectOwnerOption,
      resolution::confirmOwnerDecision,
      resolution::dismiss,
      resolution::refreshEligibility,
  )
  VotesScreen(
      state = state,
      tripName = tripName,
      onOpenVote = { id ->
        viewModel.selectVote(id)?.let { voteId ->
          val ready = viewModel.uiState.value as? VotesUiState.Ready
          if (!readOnly && ready?.liveVotes?.any { it.uid == voteId } == true)
              onOpenLiveVote(voteId)
          else onOpenVote(voteId)
        }
      },
      onCreateVote = onCreateVote,
      onRetry = viewModel::retry,
      onRevote =
          if (resolutionState.canResolve && !resolutionState.submitting) resolution::startRevote
          else null,
      onOwnerDecides =
          if (resolutionState.canResolve && resolutionState.isOwner && !resolutionState.submitting)
              resolution::startOwnerDecision
          else null,
      onCloseVote = onCloseVote,
      readOnly = readOnly,
      showHint = hintVisible && highlightedVoteId == null,
      onDismissHint = viewModel::dismissHint,
      onShowHint = viewModel::showHint,
      modifier = modifier,
      listState = listState,
      highlightedVoteId = highlightedVoteId,
      eligibility = resolutionState.eligibility,
      onRetryEligibility = resolution::refreshEligibility,
      snackbarHostState = snackbarHostState,
  )
}

@Composable
private fun ReportHighlightedVoteVisibility(
    listState: LazyListState,
    voteId: String,
    onVisible: () -> Unit,
) {
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val reportVisible by rememberUpdatedState(onVisible)
  LaunchedEffect(listState, voteId, lifecycle) {
    snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == voteId } }
        .combine(lifecycle.currentStateFlow) { visible, lifecycleState ->
          visible && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
        }
        .first { it }
    reportVisible()
  }
}

/** Stateless content of the Votes tab. */
@Composable
fun VotesScreen(
    state: VotesUiState,
    tripName: String,
    onOpenVote: (String) -> Unit,
    onCreateVote: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onCloseVote: ((String) -> Unit)? = null,
    readOnly: Boolean = false,
    showHint: Boolean = false,
    onDismissHint: () -> Unit = {},
    onShowHint: () -> Unit = {},
    onRevote: ((VoteUiState.Closed) -> Unit)? = null,
    onOwnerDecides: ((VoteUiState.Closed) -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    eligibility: ResolutionEligibility? = null,
    onRetryEligibility: () -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    highlightedVoteId: String? = null,
) {
  var snackbarHeight by remember { mutableIntStateOf(0) }
  val density = LocalDensity.current
  Scaffold(
      modifier = modifier,
      containerColor = MaterialTheme.colorScheme.background,
  ) { padding ->
    Column(
        Modifier.fillMaxSize()
            .padding(padding)
            .padding(horizontal = Spacing.screenPadding, vertical = Spacing.medium),
        verticalArrangement = Arrangement.spacedBy(Spacing.large),
    ) {
      if (
          state is VotesUiState.Ready &&
              state.closedVotes.any { vote ->
                state.finalSummaries[vote.uid]?.let {
                  VoteUiState.Closed(vote, it).isUnresolvedTie
                } == true
              }
      ) {
        eligibility?.let { ResolutionEligibilityContent(it, onRetryEligibility) }
      }
      if (showHint && !readOnly && state is VotesUiState.Ready) {
        VotesHintCard(onDismiss = onDismissHint)
      } else if (!readOnly && state is VotesUiState.Ready && highlightedVoteId == null) {
        // Anyone who dismissed the hint can read it again. Not offered while a vote from a
        // notification is highlighted, where the hint is deliberately kept away.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
          IconButton(onClick = onShowHint, modifier = Modifier.testTag(C.Tag.votes_hint_show)) {
            Icon(
                Icons.AutoMirrored.Outlined.HelpOutline,
                contentDescription = stringResource(R.string.votes_hint_show),
            )
          }
        }
      }
      Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        when (state) {
          VotesUiState.Loading ->
              Column(
                  horizontalAlignment = Alignment.CenterHorizontally,
                  verticalArrangement = Arrangement.spacedBy(Spacing.medium),
              ) {
                CircularProgressIndicator()
                Text(stringResource(R.string.votes_loading))
              }
          VotesUiState.Empty ->
              if (highlightedVoteId != null) {
                VoteErrorContent(R.string.vote_not_found)
              } else {
                // Scrolls so the button stays reachable on a small display or in landscape.
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.small),
                ) {
                  IconTile(Icons.Outlined.CheckBox, tileSize = 64.dp)
                  Text(
                      stringResource(R.string.votes_empty_title),
                      style = MaterialTheme.typography.titleLarge,
                  )
                  Text(
                      stringResource(R.string.votes_empty_description),
                      style = MaterialTheme.typography.bodyMedium,
                      textAlign = TextAlign.Center,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  if (!readOnly) {
                    // Right under the explanation, so nobody has to look for it.
                    Spacer(Modifier.height(Spacing.small))
                    TripActionButton(onClick = onCreateVote) {
                      Text(stringResource(R.string.votes_empty_start))
                    }
                  }
                }
              }
          VotesUiState.Error -> VoteErrorContent(R.string.votes_load_error, onRetry)
          is VotesUiState.Ready ->
              VotesList(
                  state,
                  onOpenVote,
                  onRetry,
                  onCloseVote = onCloseVote.takeUnless { readOnly },
                  onRevote = onRevote.takeUnless { readOnly },
                  onOwnerDecides = onOwnerDecides.takeUnless { readOnly },
                  listState = listState,
                  extraBottomPadding = with(density) { snackbarHeight.toDp() },
                  highlightedVoteId = highlightedVoteId,
              )
        }
        // Floats over the bottom of the list rather than the Scaffold's slot, so that a snackbar
        // never covers New vote below it. Its measured height (0 when nothing is shown) lets the
        // list scroll its last card above it.
        SnackbarHost(
            snackbarHostState,
            Modifier.align(Alignment.BottomCenter)
                .onSizeChanged { snackbarHeight = it.height }
                .testTag(C.Tag.votes_snackbar),
        )
      }
      if (!readOnly && state is VotesUiState.Ready) {
        TripActionButton(onClick = onCreateVote) {
          Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(20.dp))
          Spacer(Modifier.width(Spacing.small))
          Text(stringResource(R.string.vote_new))
        }
      }
    }
  }
}
