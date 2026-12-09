// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.voting.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.ui.theme.Spacing

@Composable
internal fun UnavailableSuggestionVote(
    vote: Vote,
    onOpenVote: (String) -> Unit,
    highlighted: Boolean = false,
    linkInvalid: Boolean = false,
) {
  Surface(
      onClick = { onOpenVote(vote.uid) },
      modifier = Modifier.suggestionHighlight(highlighted),
      border = if (highlighted) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
      shape = MaterialTheme.shapes.medium,
  ) {
    Column(Modifier.padding(Spacing.medium)) {
      Text(vote.question, style = MaterialTheme.typography.titleMedium)
      Text(
          stringResource(
              if (linkInvalid) R.string.suggestions_link_invalid
              else R.string.suggestions_link_unavailable
          )
      )
    }
  }
}

@Composable
internal fun Modifier.suggestionHighlight(highlighted: Boolean): Modifier {
  val fullWidth = fillMaxWidth()
  if (!highlighted) return fullWidth
  val description = stringResource(R.string.vote_from_notification)
  return fullWidth.semantics { stateDescription = description }
}
