// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.trip.TripActivityState
import com.swent.roamigo.ui.trip.voting.SuggestionOutcome
import com.swent.roamigo.ui.trip.voting.SuggestionVoting
import com.swent.roamigo.ui.trip.voting.VoteUiState
import com.swent.roamigo.ui.trip.voting.VotesSyncState
import com.swent.roamigo.ui.trip.voting.VotesUiState
import com.swent.roamigo.ui.trip.voting.allowsVoteAction
import com.swent.roamigo.ui.trip.voting.confirmedTie
import java.time.ZoneId

/** The list of the votes and suggestions of a trip. */
@Composable
fun VotesList(
    state: VotesUiState.Ready,
    onOpenVote: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onCloseVote: ((String) -> Unit)? = null,
    onRevote: ((VoteUiState.Closed) -> Unit)? = null,
    onOwnerDecides: ((VoteUiState.Closed) -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    highlightedVoteId: String? = null,
    extraBottomPadding: Dp = 0.dp,
    authorNames: Map<String, String> = emptyMap(),
    zone: ZoneId = ZoneId.systemDefault(),
    onRetryActivities: () -> Unit = {},
    readOnly: Boolean = false,
) {
  val highlighted = highlightedVoteId?.let { id ->
    state.liveVotes.firstOrNull { it.uid == id } ?: state.closedVotes.firstOrNull { it.uid == id }
  }
  val suggestions = state.suggestionVoting
  val highlightedSuggestion =
      suggestions.suggestions.firstOrNull {
        highlightedVoteId != null && it.currentRound?.uid == highlightedVoteId
      }
  /** The votes that are not highlighted and not the vote of a suggestion. */
  fun remaining(votes: List<Vote>): List<Vote> = votes.filterNot {
    it.uid == highlighted?.uid || it.uid in suggestions.suggestionVoteIds
  }
  val renderSuggestion: @Composable (SuggestionVoting) -> Unit = {
    SuggestionCard(
        suggestion = it,
        state = state,
        authorName = authorNames[it.activity.createdByUserId],
        zone = zone,
        readOnly = readOnly,
        onOpenVote = onOpenVote,
        onCloseVote = onCloseVote,
        onRevote = onRevote,
        onOwnerDecides = onOwnerDecides,
        highlighted = it == highlightedSuggestion,
    )
  }
  val liveVotes = remaining(state.liveVotes)
  val unresolvedVotes = remaining(state.unresolvedClosedVotes)
  val decidedVotes = remaining(state.decidedVotes)
  val renderVote: @Composable (Vote) -> Unit = { vote ->
    val finalResult = state.finalSummaries[vote.uid]
    val tied = state.confirmedTie(vote.uid)
    val canVote = !readOnly && state.allowsVoteAction(vote.uid, SuggestionOutcome.OPEN)
    VoteCard(
        vote,
        onClick =
            if (state.activityState is TripActivityState.Invalidated) null
            else ({ onOpenVote(vote.uid) }),
        summary = state.liveSummaries[vote.uid],
        onCloseVote = onCloseVote.takeIf { canVote }?.let { close -> { close(vote.uid) } },
        finalResult = finalResult,
        onRevote = tied?.let { closed -> onRevote?.let { action -> { action(closed) } } },
        onOwnerDecides =
            tied?.let { closed -> onOwnerDecides?.let { action -> { action(closed) } } },
        highlighted = vote.uid == highlightedVoteId,
        canVote = canVote,
    )
  }
  LazyColumn(
      modifier.fillMaxSize(),
      state = listState,
      contentPadding = PaddingValues(bottom = Spacing.small + extraBottomPadding),
      verticalArrangement = Arrangement.spacedBy(Spacing.large),
  ) {
    when (state.syncState) {
      VotesSyncState.SYNCED -> Unit
      VotesSyncState.RETRYING -> item { Text(stringResource(R.string.vote_syncing)) }
      VotesSyncState.FAILED -> item { VoteErrorContent(R.string.votes_sync_error, onRetry) }
    }
    when {
      highlightedSuggestion != null -> {
        item(key = highlightedVoteId) { renderSuggestion(highlightedSuggestion) }
      }
      highlighted != null -> {
        item(key = highlighted.uid) {
          when {
            state.activityState is TripActivityState.Invalidated ->
                VoteErrorContent(R.string.suggestions_link_unavailable)
            highlighted.uid !in suggestions.suggestionVoteIds -> renderVote(highlighted)
            else ->
                UnavailableSuggestionVote(
                    highlighted,
                    onOpenVote,
                    when {
                      highlighted.uid in suggestions.historicalVoteIds ->
                          R.string.vote_earlier_round
                      suggestions.linksConfirmed &&
                          highlighted.uid in suggestions.votesWithoutLinkedActivity ->
                          R.string.suggestions_link_invalid
                      else -> R.string.suggestions_link_unavailable
                    },
                )
          }
        }
      }
      highlightedVoteId != null && state.syncState == VotesSyncState.SYNCED -> {
        item {
          when {
            state.voteSource == VoteSnapshotSource.SERVER_CONFIRMED ->
                VoteErrorContent(R.string.vote_not_found)
            else -> VoteErrorContent(R.string.vote_notification_unconfirmed, onRetry)
          }
        }
      }
    }
    items(liveVotes, key = { it.uid }) { renderVote(it) }
    suggestionSection(
        state,
        highlightedSuggestion,
        highlightedVoteId,
        onRetryActivities,
        onOpenVote,
        renderSuggestion,
    )
    if (unresolvedVotes.isNotEmpty()) {
      item {
        Text(
            stringResource(R.string.votes_unresolved),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag(C.Tag.votes_unresolved_heading).semantics { heading() },
        )
      }
    }
    items(unresolvedVotes, key = { it.uid }) { renderVote(it) }
    if (decidedVotes.isNotEmpty()) {
      item {
        Text(
            stringResource(R.string.votes_decided),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag(C.Tag.votes_decided_heading).semantics { heading() },
        )
      }
      items(decidedVotes, key = { it.uid }) { renderVote(it) }
    }
  }
}

private fun LazyListScope.suggestionSection(
    state: VotesUiState.Ready,
    highlightedSuggestion: SuggestionVoting?,
    highlightedVoteId: String?,
    onRetryActivities: () -> Unit,
    onOpenVote: (String) -> Unit,
    renderSuggestion: @Composable (SuggestionVoting) -> Unit,
) {
  val suggestions = state.suggestionVoting
  if (
      suggestions.suggestions.isEmpty() &&
          suggestions.votesWithoutLinkedActivity.isEmpty() &&
          (state.activityState == null || suggestions.linksConfirmed)
  )
      return
  item {
    Text(
        stringResource(R.string.votes_suggestions),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag(C.Tag.votes_suggestions_heading).semantics { heading() },
    )
  }
  when (state.activityState) {
    is TripActivityState.Failed,
    is TripActivityState.Unavailable ->
        item { VoteErrorContent(R.string.suggestions_unavailable, onRetryActivities) }
    TripActivityState.Loading,
    is TripActivityState.Retrying -> item { Text(stringResource(R.string.suggestions_loading)) }
    else ->
        if (!suggestions.linksConfirmed && suggestions.suggestions.isEmpty()) {
          item { Text(stringResource(R.string.suggestions_unavailable)) }
        }
  }
  items(
      suggestions.suggestions
          .sortedWith(
              compareByDescending<SuggestionVoting> { it.activity.creationTime }
                  .thenBy { it.activity.uid }
          )
          .filterNot { it == highlightedSuggestion },
      key = { it.currentRound?.uid ?: "activity:${it.activity.uid}" },
  ) {
    renderSuggestion(it)
  }
  items(
      (state.liveVotes + state.closedVotes).filter {
        it.uid in suggestions.votesWithoutLinkedActivity && it.uid != highlightedVoteId
      },
      key = { it.uid },
  ) {
    if (state.activityState is TripActivityState.Invalidated) {
      VoteErrorContent(R.string.suggestions_link_unavailable)
    } else {
      UnavailableSuggestionVote(
          it,
          onOpenVote,
          if (suggestions.linksConfirmed) R.string.suggestions_link_invalid
          else R.string.suggestions_link_unavailable,
      )
    }
  }
}
