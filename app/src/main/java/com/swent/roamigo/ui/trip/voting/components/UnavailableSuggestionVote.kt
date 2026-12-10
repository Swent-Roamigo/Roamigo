// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.voting.components

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.Spacing

/** Stands for a suggestion's vote that cannot be shown, and opens it as an ordinary vote. */
@Composable
internal fun UnavailableSuggestionVote(
    vote: Vote,
    onOpenVote: (String) -> Unit,
    @StringRes message: Int,
) {
  val description = stringResource(R.string.vote_from_notification)
  Surface(
      onClick = { onOpenVote(vote.uid) },
      modifier =
          Modifier.fillMaxWidth().testTag(C.Tag.unavailableSuggestionVote(vote.uid)).semantics {
            stateDescription = description
          },
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
      shape = MaterialTheme.shapes.medium,
  ) {
    Column(Modifier.padding(Spacing.medium)) {
      Text(vote.question, style = MaterialTheme.typography.titleMedium)
      Text(stringResource(message))
    }
  }
}
