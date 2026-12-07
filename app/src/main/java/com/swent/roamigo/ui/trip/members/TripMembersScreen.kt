// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.members

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.Paper
import com.swent.roamigo.ui.theme.Spacing

/** Creates the Members screen state for [tripId] and shows it. */
@Composable
fun TripMembersRoute(
    tripId: String,
    currentUserId: String,
    tripRepository: TripRepository,
    userRepository: UserRepository,
    invitationService: TripInvitationService,
    onBack: () -> Unit,
    onInviteClick: () -> Unit,
    currentUserName: String? = null,
) {
  val viewModel: TripMembersViewModel =
      viewModel(
          key = "trip_members_${tripId}_$currentUserId",
          factory =
              TripMembersViewModel.factory(
                  tripId,
                  tripRepository,
                  userRepository,
                  invitationService,
                  currentUserId,
                  currentUserName,
              ),
      )
  val state by key(viewModel) { viewModel.uiState.collectAsStateWithLifecycle() }
  TripMembersScreen(
      state,
      currentUserId,
      onBack,
      viewModel::retry,
      onInviteClick,
      onRemoveMember = viewModel::removeMember,
      onRemovalFailureShown = viewModel::dismissRemovalFailure,
  )
}

/**
 * Lists the people on a trip, with the organiser marked and the current user labelled.
 *
 * @param onInviteClick opens the invitation sheet for this trip.
 */
@Composable
fun TripMembersScreen(
    state: TripMembersUiState,
    currentUserId: String,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onInviteClick: () -> Unit,
    onRemoveMember: (String) -> Unit,
    onRemovalFailureShown: () -> Unit,
) {
  // The member being asked about, kept across rotation so the question is not lost.
  var memberToRemove by rememberSaveable { mutableStateOf<String?>(null) }
  val loaded = state as? TripMembersUiState.Loaded
  val pending = loaded?.members?.firstOrNull { it.userId == memberToRemove }
  // A member who left the list meanwhile must not bring the question back later.
  LaunchedEffect(pending == null) { if (pending == null) memberToRemove = null }
  if (pending != null) {
    RemoveMemberDialog(
        name = pending.name.ifBlank { stringResource(R.string.trip_members_unknown) },
        onConfirm = {
          memberToRemove = null
          onRemoveMember(pending.userId)
        },
        onDismiss = { memberToRemove = null },
    )
  }
  Column(Modifier.fillMaxSize().safeDrawingPadding().testTag(C.Tag.trip_members_screen)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = onBack, modifier = Modifier.testTag(C.Tag.trip_members_back)) {
        Icon(
            Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(R.string.trip_details_back),
        )
      }
      Column(Modifier.weight(1f)) {
        Text(
            text = stringResource(R.string.trip_members_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        if (state is TripMembersUiState.Loaded) {
          Text(
              text =
                  pluralStringResource(
                      R.plurals.trip_details_member_count,
                      state.members.size,
                      state.members.size,
                  ),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
      if (state is TripMembersUiState.Loaded && state.canInvite) {
        TextButton(
            onClick = onInviteClick,
            modifier = Modifier.padding(end = Spacing.small).testTag(C.Tag.trip_members_invite),
        ) {
          Text(stringResource(R.string.trip_members_invite))
        }
      }
    }
    LazyColumn(
        modifier = Modifier.fillMaxWidth().testTag(C.Tag.trip_members_list),
        contentPadding = PaddingValues(Spacing.screenPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium),
    ) {
      when (state) {
        TripMembersUiState.Loading -> item(key = "loading") { CircularProgressIndicator() }
        TripMembersUiState.Error -> {
          item(key = "error") {
            Text(
                stringResource(R.string.trip_members_load_error),
                color = MaterialTheme.colorScheme.error,
            )
          }
          item(key = "retry") {
            TextButton(onClick = onRetry) { Text(stringResource(R.string.trip_map_retry)) }
          }
        }
        is TripMembersUiState.Loaded -> {
          if (state.removalFailed) {
            item(key = "removal_failed") { RemovalFailedNotice(onRemovalFailureShown) }
          }
          items(state.members, key = { it.userId }) {
            MemberRow(
                it,
                isYou = it.userId == currentUserId,
                // The organiser stays on the trip, so there is nothing to remove for them.
                onRemove =
                    if (state.canRemove && !it.isOrganiser) {
                      { memberToRemove = it.userId }
                    } else null,
                removing = state.removingUserId == it.userId,
                enabled = state.removingUserId == null,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun MemberRow(
    member: TripMemberUiModel,
    isYou: Boolean,
    onRemove: (() -> Unit)? = null,
    removing: Boolean = false,
    enabled: Boolean = true,
) {
  val name = member.name.ifBlank { stringResource(R.string.trip_members_unknown) }
  Row(
      modifier = Modifier.fillMaxWidth().testTag(C.Tag.trip_members_row_prefix + member.userId),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
        modifier = Modifier.size(40.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
      Text(
          // A code point, not a UTF-16 char: an emoji at the start of a name must not be split.
          text = name.substring(0, name.offsetByCodePoints(0, 1)).uppercase(),
          style = MaterialTheme.typography.titleMedium,
          color = Paper,
      )
    }
    Spacer(Modifier.width(Spacing.medium))
    Column(Modifier.weight(1f)) {
      Text(
          text = if (isYou) stringResource(R.string.trip_members_you, name) else name,
          style = MaterialTheme.typography.titleMedium,
      )
      Text(
          text =
              stringResource(
                  if (member.isOrganiser) R.string.trip_members_organiser
                  else R.string.trip_members_member
              ),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    if (removing) {
      val removingLabel = stringResource(R.string.trip_members_removing, name)
      CircularProgressIndicator(
          Modifier.size(24.dp).testTag(C.Tag.trip_members_removing).semantics {
            contentDescription = removingLabel
          }
      )
    } else if (onRemove != null) {
      val removeLabel = stringResource(R.string.trip_members_remove_named, name)
      TextButton(
          onClick = onRemove,
          enabled = enabled,
          modifier =
              Modifier.testTag(C.Tag.trip_members_remove_prefix + member.userId).semantics {
                contentDescription = removeLabel
              },
      ) {
        Text(stringResource(R.string.trip_members_remove))
      }
    }
  }
}

@Composable
private fun RemoveMemberDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
      onDismissRequest = onDismiss,
      title = { Text(stringResource(R.string.trip_members_remove_title, name)) },
      text = { Text(stringResource(R.string.trip_members_remove_message)) },
      confirmButton = {
        TextButton(
            onClick = onConfirm,
            modifier = Modifier.testTag(C.Tag.trip_members_remove_confirm),
        ) {
          Text(stringResource(R.string.trip_members_remove))
        }
      },
      dismissButton = {
        TextButton(onClick = onDismiss) {
          Text(stringResource(R.string.trip_members_remove_cancel))
        }
      },
  )
}

@Composable
private fun RemovalFailedNotice(onShown: () -> Unit) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    Text(
        stringResource(R.string.trip_members_remove_error),
        modifier = Modifier.weight(1f),
        color = MaterialTheme.colorScheme.error,
    )
    TextButton(onClick = onShown) { Text(stringResource(R.string.trip_members_remove_dismiss)) }
  }
}
