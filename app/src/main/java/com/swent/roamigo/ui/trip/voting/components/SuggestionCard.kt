// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.voting.components

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.trip.TripActivityState
import com.swent.roamigo.ui.trip.voting.SuggestionOutcome
import com.swent.roamigo.ui.trip.voting.SuggestionVoting
import com.swent.roamigo.ui.trip.voting.VoteUiState
import com.swent.roamigo.ui.trip.voting.VotesUiState
import com.swent.roamigo.ui.trip.voting.allowsVoteAction
import com.swent.roamigo.ui.trip.voting.confirmedTie
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A suggestion with its vote and the actions the user may take on it. */
@Composable
internal fun SuggestionCard(
    suggestion: SuggestionVoting,
    state: VotesUiState.Ready,
    authorName: String?,
    zone: ZoneId,
    readOnly: Boolean,
    onOpenVote: (String) -> Unit,
    onCloseVote: ((String) -> Unit)?,
    onRevote: ((VoteUiState.Closed) -> Unit)?,
    onOwnerDecides: ((VoteUiState.Closed) -> Unit)?,
    highlighted: Boolean,
) {
  val vote = suggestion.currentRound
  val outcome = suggestion.outcome
  val details: @Composable () -> Unit = {
    SuggestionDetails(suggestion, authorName, zone, state.finalBallotSources[vote?.uid])
  }
  val result =
      state.finalSummaries[vote?.uid].takeIf {
        suggestion.hasVerifiedOutcome ||
            outcome == SuggestionOutcome.UNRESOLVED_TIE ||
            outcome == SuggestionOutcome.NO_BALLOTS
      }
  val openDetails =
      vote
          ?.takeUnless { state.activityState is TripActivityState.Invalidated }
          ?.let { displayed -> { onOpenVote(displayed.uid) } }
  if (vote == null || (outcome != SuggestionOutcome.OPEN && result == null)) {
    val description = stringResource(R.string.vote_from_notification)
    val modifier =
        if (highlighted) Modifier.semantics { stateDescription = description } else Modifier
    val border = if (highlighted) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null
    Surface(modifier, shape = MaterialTheme.shapes.medium, border = border) {
      Column(
          (if (openDetails == null) Modifier else Modifier.clickable(onClick = openDetails))
              .padding(Spacing.medium)
      ) {
        details()
      }
    }
    return
  }
  val canVote = !readOnly && state.allowsVoteAction(vote.uid, SuggestionOutcome.OPEN)
  val tie = state.confirmedTie(vote.uid).takeUnless { readOnly }
  VoteCard(
      vote,
      onClick = openDetails,
      summary = state.liveSummaries[vote.uid],
      onCloseVote = onCloseVote?.takeIf { canVote }?.let { close -> { close(vote.uid) } },
      finalResult = result,
      onRevote = tie?.let { onRevote?.let { action -> { action(tie) } } },
      onOwnerDecides = tie?.let { onOwnerDecides?.let { action -> { action(tie) } } },
      highlighted = highlighted,
      details = details,
      canVote = canVote,
  )
}

@Composable
private fun SuggestionDetails(
    suggestion: SuggestionVoting,
    authorName: String?,
    zone: ZoneId,
    source: VoteSnapshotSource?,
) {
  val activity = suggestion.activity
  Column(verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
    Text(activity.name, style = MaterialTheme.typography.titleMedium)
    Text(activity.location.name, style = MaterialTheme.typography.bodyMedium)
    Text(
        authorName
            ?.takeIf { it.isNotBlank() }
            ?.let { stringResource(R.string.suggestions_author, it) }
            ?: stringResource(R.string.suggestions_author_unknown),
        style = MaterialTheme.typography.bodySmall,
    )
    activity.description?.takeIf { it.isNotBlank() }?.let { Text(it) }
    activity.startTime?.let { start ->
      val format =
          DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
              .withLocale(LocalConfiguration.current.locales[0])
      val from = format.format(start.toDate().toInstant().atZone(zone))
      val end = activity.endTime?.let { format.format(it.toDate().toInstant().atZone(zone)) }
      Text(
          if (end == null) stringResource(R.string.suggestions_proposed, from)
          else stringResource(R.string.suggestions_proposed_range, from, end)
      )
    }
    outcomeLabel(suggestion.outcome, source)?.let { label ->
      Text(
          stringResource(label),
          style = MaterialTheme.typography.labelLarge,
      )
    }
  }
}

@StringRes
private fun outcomeLabel(outcome: SuggestionOutcome, source: VoteSnapshotSource?): Int? =
    when (outcome) {
      SuggestionOutcome.OPEN -> null
      SuggestionOutcome.AWAITING_DATA ->
          when (source) {
            VoteSnapshotSource.CACHED -> R.string.vote_final_results_cached
            VoteSnapshotSource.PENDING_WRITES -> R.string.vote_final_results_unconfirmed
            else -> R.string.suggestions_unavailable
          }
      SuggestionOutcome.UNRESOLVED_TIE -> R.string.vote_tie_unresolved
      SuggestionOutcome.APPROVED -> R.string.suggestions_approved
      SuggestionOutcome.REJECTED -> R.string.suggestions_rejected
      SuggestionOutcome.NO_BALLOTS -> R.string.vote_closed_no_votes
      SuggestionOutcome.INVALID_LINEAGE -> R.string.suggestions_link_invalid
      SuggestionOutcome.INVALID_RESULT -> R.string.suggestions_result_invalid
      SuggestionOutcome.CONVERTED -> R.string.suggestions_converted
    }
