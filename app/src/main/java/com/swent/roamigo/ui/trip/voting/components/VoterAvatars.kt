// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.voting.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.friends.InitialAvatar
import com.swent.roamigo.ui.map.MemberDisplayInfo
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.trip.voting.LocalVoterProfiles

/** Keep the avatar button outside the radio target. Let the label use the full width when tight. */
@Composable
internal fun OptionWithVoters(
    vote: Vote,
    option: VoteOption,
    choices: Map<String, String>?,
    content: @Composable () -> Unit,
) {
  val profiles = LocalVoterProfiles.current
  val ids = choices?.filterValues { it == option.uid }?.keys?.sorted().orEmpty()
  if (profiles == null || ids.isEmpty()) {
    content()
    return
  }
  BoxWithConstraints {
    if (maxWidth >= 340.dp * LocalDensity.current.fontScale) {
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(Spacing.small),
      ) {
        Box(Modifier.weight(1f)) { content() }
        VoterAvatars(vote, option, ids, profiles)
      }
    } else {
      Column {
        content()
        VoterAvatars(vote, option, ids, profiles)
      }
    }
  }
}

/** Keep the list live. Only visibility is remembered, never a snapshot of voter identities. */
@Composable
private fun VoterAvatars(
    vote: Vote,
    option: VoteOption,
    ids: List<String>,
    profiles: Map<String, MemberDisplayInfo>,
) {
  val shown = if (ids.size > 3) 2 else ids.size
  val description =
      pluralStringResource(R.plurals.vote_show_voters, ids.size, ids.size, option.name)
  var expanded by remember(vote.tripId, vote.uid, option.uid) { mutableStateOf(false) }
  Row(
      Modifier.testTag(C.Tag.voters(vote.uid, option.uid))
          .clickable(role = Role.Button) { expanded = true }
          .minimumInteractiveComponentSize()
          .clearAndSetSemantics { contentDescription = description },
      horizontalArrangement = Arrangement.spacedBy((-8).dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    ids.take(shown).forEach { id -> key(id) { VoterAvatar(id, profiles) } }
    if (ids.size > shown) {
      Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(
            stringResource(R.string.vote_voter_overflow, ids.size - shown),
            Modifier.padding(Spacing.small),
            style = MaterialTheme.typography.labelLarge,
        )
      }
    }
  }
  if (expanded) {
    VoterListDialog(option, ids, profiles) { expanded = false }
  }
}

@Composable
private fun VoterAvatar(id: String, profiles: Map<String, MemberDisplayInfo>) {
  val profile = profiles[id]
  InitialAvatar(profile?.displayName.orEmpty(), id, profile?.avatarUrl, compact = true)
}

@Composable
private fun VoterListDialog(
    option: VoteOption,
    ids: List<String>,
    profiles: Map<String, MemberDisplayInfo>,
    onDismiss: () -> Unit,
) {
  AlertDialog(
      onDismissRequest = onDismiss,
      text = {
        LazyColumn(
            Modifier.testTag(C.Tag.voter_list),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium),
        ) {
          item {
            Text(
                stringResource(R.string.vote_voters_title, option.name),
                style = MaterialTheme.typography.titleLarge,
            )
          }
          items(ids, key = { it }) { id ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.medium),
            ) {
              VoterAvatar(id, profiles)
              Text(profiles[id]?.displayName ?: stringResource(R.string.friends_unknown_traveler))
            }
          }
        }
      },
      confirmButton = {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.vote_form_close)) }
      },
  )
}
