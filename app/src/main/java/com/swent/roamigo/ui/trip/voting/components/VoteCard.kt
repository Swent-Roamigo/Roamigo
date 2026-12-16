// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.Ink
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.trip.voting.LiveVoteSummary

/** Renders the trip summary; ballot observation and interaction stay outside the card. */
@Composable
fun VoteCard(
    vote: Vote,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    summary: LiveVoteSummary? = null,
    onCloseVote: (() -> Unit)? = null,
    finalResult: VoteResult? = null,
    onRevote: (() -> Unit)? = null,
    onOwnerDecides: (() -> Unit)? = null,
    highlighted: Boolean = false,
    details: (@Composable () -> Unit)? = null,
    canVote: Boolean = true,
) {
  val cardModifier =
      if (highlighted) {
        val description = stringResource(R.string.vote_from_notification)
        modifier.semantics { stateDescription = description }
      } else modifier
  when (vote.status) {
    VoteStatus.OPEN ->
        LiveVoteCard(
            vote,
            onClick,
            summary,
            cardModifier,
            onCloseVote,
            highlighted,
            details,
            canVote,
        )
    VoteStatus.CLOSED -> {
      val outlined =
          if (highlighted) {
            cardModifier
                .border(1.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
                .padding(Spacing.small)
          } else cardModifier
      if (
          details == null &&
              finalResult != null &&
              (finalResult.hasUniqueWinner || vote.resolvedOptionId != null)
      )
          ClosedVoteRow(vote, finalResult, onClick, outlined)
      else ClosedVoteCard(vote, finalResult, onClick, outlined, onRevote, onOwnerDecides, details)
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveVoteCard(
    vote: Vote,
    onClick: (() -> Unit)?,
    summary: LiveVoteSummary?,
    modifier: Modifier,
    onCloseVote: (() -> Unit)?,
    highlighted: Boolean,
    details: (@Composable () -> Unit)?,
    canVote: Boolean,
) {
  val colors = MaterialTheme.colorScheme
  val foreground = if (highlighted) colors.onSurface else colors.onPrimary
  val heading =
      if (highlighted) {
        MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
      } else MaterialTheme.typography.headlineLarge.copy(fontSize = 30.sp, lineHeight = 36.sp)
  val status =
      if (vote.parentVoteId != null) stringResource(R.string.vote_revote_round, vote.round)
      else stringResource(R.string.votes_live_vote)
  Surface(
      modifier = modifier.fillMaxWidth(),
      shape = if (highlighted) MaterialTheme.shapes.medium else RoundedCornerShape(22.dp),
      color = if (highlighted) colors.primaryContainer else colors.primary,
      contentColor = foreground,
      border = if (highlighted) BorderStroke(1.dp, colors.primary) else null,
  ) {
    Column(
        Modifier.padding(
            horizontal = if (highlighted) Spacing.cardPadding else Spacing.screenPadding,
            vertical = if (highlighted) Spacing.medium else 18.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      if (highlighted) {
        Surface(shape = CircleShape, color = colors.primary, contentColor = colors.onPrimary) {
          Text(
              status,
              modifier = Modifier.padding(horizontal = Spacing.small, vertical = 3.dp),
              style = MaterialTheme.typography.labelSmall,
          )
        }
      } else {
        Text(
            status,
            style = MaterialTheme.typography.bodySmall,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
        )
      }
      if (details == null) Text(vote.question, style = heading) else details()
      vote.options.forEach { option ->
        OptionWithVoters(vote, option, summary?.optionByVoter) {
          VoteCountRow(
              option.name,
              summary?.counts?.get(option.uid) ?: 0,
              C.Tag.voteCount(vote.uid, option.uid),
          )
        }
      }
      FlowRow(
          horizontalArrangement = Arrangement.spacedBy(Spacing.small),
          verticalArrangement = Arrangement.spacedBy(Spacing.small),
      ) {
        if (onClick != null)
            VoteCardPrimaryButton(
                onClick = onClick,
                modifier = Modifier.testTag(C.Tag.voteAction(vote.uid)),
            ) {
              Text(
                  stringResource(
                      when {
                        !canVote -> R.string.vote_view
                        summary?.hasPersistedBallot == true -> R.string.votes_change_vote
                        else -> R.string.votes_cast_vote
                      }
                  ),
              )
            }
        if (summary?.isCreator == true && onCloseVote != null) {
          OutlinedButton(
              onClick = onCloseVote,
              modifier = Modifier.heightIn(min = 48.dp).testTag(C.Tag.closeVote(vote.uid)),
              shape = CircleShape,
              border = BorderStroke(1.dp, foreground),
              colors = ButtonDefaults.outlinedButtonColors(contentColor = foreground),
          ) {
            Text(stringResource(R.string.vote_close))
          }
        }
      }
    }
  }
}

/** Shared primary action styling for live votes and unresolved tie cards. */
@Composable
internal fun VoteCardPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
  Button(
      onClick = onClick,
      modifier = modifier.heightIn(min = 48.dp),
      shape = CircleShape,
      colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Ink),
      content = content,
  )
}

@Composable
private fun VoteCountRow(name: String, count: Int, tag: String) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(
        name,
        modifier = Modifier.weight(1f).padding(end = Spacing.small),
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        pluralStringResource(R.plurals.vote_count, count, count),
        modifier = Modifier.testTag(tag),
        style = MaterialTheme.typography.bodyMedium,
    )
  }
}

/** Compact S30 decided row; full option counts remain available by opening the vote. */
@Composable
private fun ClosedVoteRow(
    vote: Vote,
    result: VoteResult,
    onClick: (() -> Unit)?,
    modifier: Modifier,
) {
  val winnerId = vote.resolvedOptionId ?: result.winningOptionIds.singleOrNull()
  val winner = vote.options.firstOrNull { it.uid == winnerId }
  val winnerName = winner?.let {
    if (result.currentUserOptionId == winnerId) stringResource(R.string.vote_option_yours, it.name)
    else it.name
  }
  Surface(
      modifier =
          modifier
              .fillMaxWidth()
              .testTag(C.Tag.decidedVote(vote.uid))
              .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)),
      color = MaterialTheme.colorScheme.surface,
  ) {
    Row(
        Modifier.heightIn(min = 48.dp).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(Spacing.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Surface(
          modifier = Modifier.size(40.dp),
          shape = CircleShape,
          color = MaterialTheme.colorScheme.primaryContainer,
      ) {
        Box(contentAlignment = Alignment.Center) {
          Image(
              painter = painterResource(R.drawable.vote_closed_check),
              contentDescription = null,
              modifier = Modifier.size(20.dp).testTag(C.Tag.decidedCheck(vote.uid)),
          )
        }
      }
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
        Text(vote.question, style = MaterialTheme.typography.titleSmall)
        winnerName?.let {
          Text(
              stringResource(R.string.vote_decided_summary, it),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
      val count = winner?.let { result.counts[it.uid] }
      Text(
          voteDecisionLabel(vote, result)
              ?: if (count == null) stringResource(R.string.vote_result_pending_count)
              else pluralStringResource(R.plurals.vote_count, count, count),
          modifier = Modifier.testTag(C.Tag.decidedVoteCount(vote.uid)),
          style = MaterialTheme.typography.bodySmall,
          fontWeight = FontWeight.SemiBold,
      )
    }
  }
}
