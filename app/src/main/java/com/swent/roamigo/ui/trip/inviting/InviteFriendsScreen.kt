// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.friends.FriendRepository
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.friends.InitialAvatar
import com.swent.roamigo.ui.theme.Spacing
import kotlinx.coroutines.flow.first

/** One sheet owns both tab ViewModels and observes a single account session. */
@Composable
internal fun DirectInvitationSheetRoute(
    tripId: String,
    service: TripInvitationService,
    friendRepository: FriendRepository,
    tripRepository: TripRepository,
    userRepository: UserRepository,
    authRepository: AuthRepository,
    onDismiss: () -> Unit,
) {
  val userId = rememberSaveable(tripId) { authRepository.getCurrentUser()?.uid.orEmpty() }
  val dismiss by rememberUpdatedState(onDismiss)

  if (userId.isBlank() || authRepository.getCurrentUser()?.uid != userId) {
    LaunchedEffect(userId) { dismiss() }
    return
  }

  CompositionLocalProvider(LocalViewModelStoreOwner provides rememberViewModelStoreOwner()) {
    val model: InviteFriendsViewModel =
        viewModel(
            key = "invite_friends_${tripId}_$userId",
            factory =
                InviteFriendsViewModel.factory(
                    tripId,
                    userId,
                    service,
                    friendRepository,
                    tripRepository,
                    userRepository,
                    authRepository,
                ),
        )

    LaunchedEffect(model) {
      model.uiState.first { it.loadState == InvitationLoadState.SESSION_ENDED }
      dismiss()
    }

    InviteRoute(
        tripId = tripId,
        service = service,
        sessionActive = model::isSessionActive,
        friendsContent = {
          val state by model.uiState.collectAsStateWithLifecycle()

          LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refreshOnResume() }

          InviteFriendsScreen(
              state,
              model::refresh,
              model::send,
              model::revoke,
          )
        },
        onDismiss = onDismiss,
    )
  }
}

/** Renders only presentation state; rows pass the exact invitation generation back to the model. */
@Composable
internal fun InviteFriendsScreen(
    state: InviteFriendsUiState,
    onRefresh: () -> Unit,
    onSend: (String) -> Unit,
    onRevoke: (String, DirectInvitationKey) -> Unit,
    modifier: Modifier = Modifier,
) {
  LazyColumn(
      modifier = modifier.fillMaxWidth().testTag(C.Tag.invite_friends_list),
      contentPadding =
          PaddingValues(
              horizontal = Spacing.screenPadding,
              vertical = Spacing.large,
          ),
      verticalArrangement = Arrangement.spacedBy(Spacing.medium),
  ) {
    if (state.loadState == InvitationLoadState.SESSION_ENDED) {
      return@LazyColumn
    }

    item {
      Text(
          stringResource(R.string.direct_invite_friends_description),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }

    state.actionError?.let { error ->
      item(key = "action-error") { InvitationError(error, C.Tag.direct_invite_action_error) }
    }

    when (state.loadState) {
      InvitationLoadState.LOADING -> item(key = "loading") { InvitationProgress() }

      InvitationLoadState.FAILED ->
          item(key = "load-error") { InvitationError(R.string.direct_invite_load_failed) }

      InvitationLoadState.NOT_ALLOWED ->
          item(key = "not-allowed") { InvitationError(R.string.direct_invite_not_allowed) }

      InvitationLoadState.READY ->
          if (state.friends.isEmpty()) {
            item(key = "empty") { Text(stringResource(R.string.direct_invite_no_friends)) }
          }

      InvitationLoadState.SESSION_ENDED -> Unit
    }

    if (state.isFull) {
      item(key = "full") { Text(stringResource(R.string.direct_invite_full)) }
    }

    item(key = "refresh") {
      InvitationRefresh(
          state.loadState != InvitationLoadState.LOADING && state.processingUserId == null,
          onRefresh,
      )
    }

    items(state.friends, key = { "friend/${it.userId}" }) { friend ->
      InviteFriendItem(
          friend,
          state.canAct,
          state.isFull,
          processing = friend.userId == state.processingUserId,
          onSend = { onSend(friend.userId) },
          onRevoke = { friend.pendingKey?.let { onRevoke(friend.userId, it) } },
      )
    }
  }
}

@Composable
private fun InviteFriendItem(
    friend: InviteFriendRow,
    enabled: Boolean,
    full: Boolean,
    processing: Boolean,
    onSend: () -> Unit,
    onRevoke: () -> Unit,
) {
  val name = friend.name ?: stringResource(R.string.friends_unknown_traveler)

  Row(
      Modifier.fillMaxWidth().testTag(C.Tag.invite_friend_row_prefix + friend.userId),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(Spacing.small),
  ) {
    InitialAvatar(
        friend.name.orEmpty(),
        friend.userId,
        friend.photoUrl,
        compact = true,
    )

    Column(Modifier.weight(1f)) {
      Text(name, style = MaterialTheme.typography.titleMedium)

      val status =
          when {
            processing -> R.string.direct_invite_working
            friend.isMember -> R.string.direct_invite_member
            friend.pendingKey != null -> R.string.direct_invite_pending
            else -> null
          }

      status?.let {
        Text(
            stringResource(it),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    if (!friend.isMember) {
      if (friend.pendingKey != null) {
        val label = stringResource(R.string.direct_invite_revoke_for, name)

        OutlinedButton(
            onClick = onRevoke,
            enabled = enabled,
            modifier =
                Modifier.testTag(C.Tag.invite_friend_revoke_prefix + friend.userId).semantics {
                  contentDescription = label
                },
        ) {
          Text(stringResource(R.string.direct_invite_revoke))
        }
      } else {
        val label = stringResource(R.string.direct_invite_send_to, name)

        Button(
            onClick = onSend,
            enabled = enabled && !full,
            modifier =
                Modifier.testTag(C.Tag.invite_friend_send_prefix + friend.userId).semantics {
                  contentDescription = label
                },
        ) {
          Text(stringResource(R.string.trips_invite))
        }
      }
    }
  }
}
