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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.TripDeletionService
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.DestructiveConfirmationDialog
import com.swent.roamigo.ui.theme.Paper
import com.swent.roamigo.ui.theme.Spacing

/**
 * Creates the Members screen state for [tripId] and shows it.
 *
 * @param deletionService lets the organiser delete the trip.
 * @param onTripDeleted leaves the screen once the trip is deleted.
 */
@Composable
fun TripMembersRoute(
    tripId: String,
    currentUserId: String,
    tripRepository: TripRepository,
    userRepository: UserRepository,
    onBack: () -> Unit,
    onInviteClick: () -> Unit,
    currentUserName: String? = null,
    deletionService: TripDeletionService,
    onTripDeleted: () -> Unit,
) {
  val viewModel: TripMembersViewModel =
      viewModel(
          key = "trip_members_${tripId}_$currentUserId",
          factory =
              TripMembersViewModel.factory(
                  tripId,
                  tripRepository,
                  userRepository,
                  currentUserId,
                  currentUserName,
                  deletionService,
              ),
      )
  val state by key(viewModel) { viewModel.uiState.collectAsStateWithLifecycle() }
  val deletion by key(viewModel) { viewModel.deletion.collectAsStateWithLifecycle() }
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshOnResume() }
  LaunchedEffect(deletion) { if (deletion == TripDeletionUiState.Deleted) onTripDeleted() }
  TripMembersScreen(
      state,
      currentUserId,
      onBack,
      viewModel::retry,
      onInviteClick,
      deletion = deletion,
      onDeleteClick = viewModel::requestDeletion,
      onConfirmDelete = viewModel::confirmDeletion,
      onDismissDelete = viewModel::dismissDeletion,
  )
}

/**
 * Lists the people on a trip, with the organiser marked and the current user labelled.
 *
 * @param onInviteClick opens the invitation sheet for this trip.
 * @param deletion where the organiser's deletion of the trip stands.
 * @param onDeleteClick asks to confirm the deletion of the trip.
 * @param onConfirmDelete deletes the trip, or tries again after a failure other than a refusal.
 * @param onDismissDelete closes the confirmation.
 */
@Composable
fun TripMembersScreen(
    state: TripMembersUiState,
    currentUserId: String,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onInviteClick: () -> Unit,
    deletion: TripDeletionUiState = TripDeletionUiState.Idle,
    onDeleteClick: () -> Unit = {},
    onConfirmDelete: () -> Unit = {},
    onDismissDelete: () -> Unit = {},
) {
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
          item(key = "refresh") {
            TextButton(onClick = onRetry, modifier = Modifier.testTag(C.Tag.trip_members_refresh)) {
              Text(stringResource(R.string.trip_members_refresh))
            }
          }
          items(state.members, key = { it.userId }) {
            MemberRow(it, isYou = it.userId == currentUserId)
          }
          // In the list, so it stays reachable on small screens and in landscape.
          if (state.canDelete) {
            item(key = "delete") {
              TextButton(
                  onClick = onDeleteClick,
                  modifier = Modifier.testTag(C.Tag.trip_members_delete),
              ) {
                Text(
                    stringResource(R.string.trip_delete_action),
                    color = MaterialTheme.colorScheme.error,
                )
              }
            }
          }
        }
      }
    }
  }
  if (deletion != TripDeletionUiState.Idle && deletion != TripDeletionUiState.Deleted) {
    TripDeletionDialog(deletion, onConfirmDelete, onDismissDelete)
  }
}

@Composable
private fun TripDeletionDialog(
    deletion: TripDeletionUiState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
  val deleting = deletion == TripDeletionUiState.Deleting
  // The server refused this user, so trying again would only be refused again.
  val refused = (deletion as? TripDeletionUiState.Failed)?.notAllowed == true
  val failure =
      (deletion as? TripDeletionUiState.Failed)?.let {
        stringResource(
            if (it.notAllowed) R.string.trip_delete_not_allowed else R.string.trip_delete_failed
        )
      }
  DestructiveConfirmationDialog(
      title = stringResource(R.string.trip_delete_title),
      message =
          listOfNotNull(stringResource(R.string.trip_delete_message), failure).joinToString("\n\n"),
      confirmLabel =
          stringResource(
              if (deleting) R.string.trip_delete_in_progress else R.string.trip_delete_confirm
          ),
      dismissLabel = stringResource(R.string.trip_delete_cancel),
      onConfirm = onConfirm.takeUnless { refused },
      onDismiss = onDismiss,
      confirmTestTag = C.Tag.trip_delete_confirm,
      confirmEnabled = !deleting,
      // A deletion already sent cannot be called back, so the dialog stays until it answers.
      dismissEnabled = !deleting,
  )
}

@Composable
private fun MemberRow(member: TripMemberUiModel, isYou: Boolean) {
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
    Column {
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
  }
}
