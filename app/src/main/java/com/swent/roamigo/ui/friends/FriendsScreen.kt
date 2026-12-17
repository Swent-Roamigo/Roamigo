// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.friends

import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.swent.roamigo.R
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.AppBottomBar
import com.swent.roamigo.ui.components.markNotImplemented
import com.swent.roamigo.ui.components.rememberNotImplementedAction
import com.swent.roamigo.ui.theme.FriendAvatarBlue
import com.swent.roamigo.ui.theme.FriendAvatarGreen
import com.swent.roamigo.ui.theme.FriendAvatarRose
import com.swent.roamigo.ui.theme.Paper
import com.swent.roamigo.ui.theme.Spacing

private val addFriendMinimumHeight = 50.dp
private val addFriendVerticalPadding = 15.dp
private val friendRowMinimumHeight = 66.dp
private val compactIconSize = 18.dp
private val relationshipBorderWidth = 1.dp
private val friendCountFontSize = 13.sp
private val friendCountLineHeight = 18.sp
private val avatarInitialFontSize = 16.8.sp
private val defaultAvatarSize = 48.dp
private val compactAvatarSize = 40.dp
private val avatarBorderWidth = 2.dp
private val searchCornerRadius = 12.dp
private val removeIconSize = 20.dp
private val removeProgressStrokeWidth = 2.dp

/** Colors used for friend avatars to provide visual variety. */
private val friendAvatarColors = listOf(FriendAvatarBlue, FriendAvatarRose, FriendAvatarGreen)

/**
 * Renders the Friends list from presentation-ready state and forwards user actions to the caller.
 *
 * Friendship data, navigation, and persistence are intentionally handled outside this screen.
 *
 * @param uiState the state displayed by the screen.
 * @param modifier the modifier applied to the screen.
 * @param onAddFriendClick invoked when the user selects the add-friend action.
 * @param onViewMapClick invoked with a friend's user ID when the user selects their map action.
 * @param onTripsClick invoked when the Trips destination is selected.
 * @param onMapClick invoked when the Map destination is selected.
 * @param onRetry invoked when a relationship or profile load should be retried.
 * @param onAcceptRequest invoked with the incoming request ID to accept.
 * @param onDeclineRequest invoked with the incoming request ID to decline.
 * @param onRemoveFriend invoked with the friendship ID to remove.
 * @param onShowMoreFriends invoked to load more friends, offered while [FriendsUiState] has more.
 * @param onDismissActionFailure reports the displayed failure when dismissed or the screen leaves.
 */
@Composable
fun FriendsScreen(
    uiState: FriendsUiState,
    modifier: Modifier = Modifier,
    onAddFriendClick: () -> Unit = rememberNotImplementedAction(),
    onViewMapClick: ((String) -> Unit)? = null,
    onTripsClick: () -> Unit = rememberNotImplementedAction(),
    onMapClick: () -> Unit = rememberNotImplementedAction(),
    onRetry: () -> Unit = rememberNotImplementedAction(),
    onAcceptRequest: ((String) -> Unit)? = null,
    onDeclineRequest: ((String) -> Unit)? = null,
    onRemoveFriend: ((String) -> Unit)? = null,
    onShowMoreFriends: () -> Unit = {},
    onDismissActionFailure: (FriendsActionFailure) -> Unit = {},
    onCancelRequest: ((String) -> Unit)? = null,
) {
  var query by rememberSaveable { mutableStateOf("") }
  var pendingRemoval by remember { mutableStateOf<FriendUiModel?>(null) }

  val confirmableFriend = pendingRemoval?.let { selected ->
    uiState.friends.find {
      it.friendshipId == selected.friendshipId &&
          it.userId == selected.userId &&
          it.friendshipId != null &&
          !it.isProcessing
    }
  }
  LaunchedEffect(pendingRemoval, confirmableFriend) {
    if (pendingRemoval != null && confirmableFriend == null) {
      pendingRemoval = null
    }
  }
  val activity = LocalActivity.current
  val snackbarHostState = remember { SnackbarHostState() }
  val actionFailure = uiState.actionFailure
  val currentOnDismissActionFailure by rememberUpdatedState(onDismissActionFailure)
  if (actionFailure != null) {
    val actionMessage =
        stringResource(
            when (actionFailure.action) {
              FriendsAction.ACCEPT -> R.string.friends_accept_failed
              FriendsAction.DECLINE -> R.string.friends_decline_failed
              FriendsAction.CANCEL ->
                  when (actionFailure.reason) {
                    FriendsActionFailureReason.NETWORK -> R.string.friends_cancel_request_network
                    FriendsActionFailureReason.CONFLICT -> R.string.friends_cancel_request_conflict
                    FriendsActionFailureReason.PERMISSION ->
                        R.string.friends_cancel_request_permission
                    FriendsActionFailureReason.OTHER -> R.string.friends_cancel_request_failed
                  }
              FriendsAction.REMOVE -> R.string.friends_remove_failed
            }
        )
    LaunchedEffect(actionFailure) {
      try {
        snackbarHostState.showSnackbar(
            message = actionMessage,
            withDismissAction = true,
            duration = SnackbarDuration.Indefinite,
        )
      } finally {
        // Recreation retains the ViewModel, so the next screen must still show this failure.
        if (activity?.isChangingConfigurations != true) {
          currentOnDismissActionFailure(actionFailure)
        }
      }
    }
  }
  if (confirmableFriend != null) {
    AlertDialog(
        onDismissRequest = { pendingRemoval = null },
        modifier = Modifier.testTag(C.Tag.friends_remove_confirm_dialog),
        title = { Text(stringResource(R.string.friends_remove_confirm_title)) },
        text = {
          val unknown = stringResource(R.string.friends_unknown_traveler)

          Text(
              text =
                  if (confirmableFriend.displayName == unknown) {
                    stringResource(R.string.friends_remove_unknown_message)
                  } else {
                    stringResource(
                        R.string.friends_remove_confirm_message,
                        confirmableFriend.displayName,
                    )
                  }
          )
        },
        confirmButton = {
          Button(
              onClick = {
                val target = confirmableFriend.friendshipId
                pendingRemoval = null

                if (target != null) {
                  onRemoveFriend?.invoke(target)
                }
              },
              modifier = Modifier.testTag(C.Tag.friends_remove_confirm_action),
          ) {
            Text(stringResource(R.string.friends_remove))
          }
        },
        dismissButton = {
          TextButton(
              onClick = { pendingRemoval = null },
              modifier = Modifier.testTag(C.Tag.friends_remove_dismiss_action),
          ) {
            Text(stringResource(R.string.friends_remove_confirm_cancel))
          }
        },
    )
  }

  Scaffold(
      modifier = modifier.fillMaxSize().testTag(C.Tag.friends_screen),
      snackbarHost = {
        SnackbarHost(snackbarHostState, Modifier.testTag(C.Tag.friends_action_error))
      },
      bottomBar = {
        AppBottomBar(
            onTripsClick = onTripsClick,
            onMapClick = onMapClick,
            tripsSelected = false,
            onFriendsClick = {},
            friendsSelected = true,
        )
      },
      containerColor = MaterialTheme.colorScheme.background,
  ) { innerPadding ->
    Column(
        modifier =
            Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = Spacing.screenPadding)
    ) {
      BoxWithConstraints(
          modifier = Modifier.fillMaxWidth().weight(1f),
      ) {
        // Center the empty state when enough vertical space is available.
        // On shorter screens, keep it inside the scrollable list.
        val centerEmptyState =
            !uiState.hasRelationships &&
                !uiState.isLoading &&
                uiState.loadError == null &&
                query.isBlank() &&
                maxHeight >= 300.dp

        FriendsList(
            uiState = uiState,
            query = query,
            onQueryChange = { query = it },
            onRetry = onRetry,
            onViewMapClick = onViewMapClick,
            onAcceptRequest = onAcceptRequest,
            onDeclineRequest = onDeclineRequest,
            onCancelRequest = onCancelRequest,
            onRemoveFriend =
                onRemoveFriend?.let {
                  { id ->
                    uiState.friends
                        .find { it.friendshipId == id }
                        ?.let { friend -> pendingRemoval = friend }
                    Unit
                  }
                },
            onShowMoreFriends = onShowMoreFriends,
            modifier = Modifier.fillMaxSize(),
            showEmptyInline = !centerEmptyState,
        )

        if (centerEmptyState) {
          EmptyFriendsState(
              modifier = Modifier.align(Alignment.Center),
          )
        }
      }

      Button(
          onClick = onAddFriendClick,
          modifier =
              Modifier.fillMaxWidth()
                  .padding(bottom = Spacing.large)
                  .heightIn(min = addFriendMinimumHeight)
                  .testTag(C.Tag.friends_add_friend)
                  .markNotImplemented(onAddFriendClick),
          shape = MaterialTheme.shapes.small,
          contentPadding =
              PaddingValues(
                  horizontal = Spacing.screenPadding,
                  vertical = addFriendVerticalPadding,
              ),
      ) {
        Text(stringResource(R.string.friends_add_friend))
      }
    }
  }
}

private fun FriendsUiState.matching(query: String): FriendsUiState {
  val needle = query.trim()
  if (needle.isEmpty()) return this
  return copy(
      friends = friends.filter { it.displayName.contains(needle, ignoreCase = true) },
      incomingRequests =
          incomingRequests.filter { it.displayName.contains(needle, ignoreCase = true) },
      outgoingRequests =
          outgoingRequests.filter { it.displayName.contains(needle, ignoreCase = true) },
  )
}

@Composable
private fun FriendsHeader(friendCount: Int?, totalUnavailable: Boolean) {
  Column(
      verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall),
  ) {
    Text(
        text = stringResource(R.string.friends_title),
        style = MaterialTheme.typography.headlineLarge,
        fontWeight = FontWeight.Bold,
    )

    if (friendCount != null && friendCount > 0 || totalUnavailable) {
      Text(
          text =
              if (friendCount != null) {
                pluralStringResource(R.plurals.friends_count, friendCount, friendCount)
              } else {
                stringResource(R.string.friends_total_unavailable)
              },
          style =
              MaterialTheme.typography.bodySmall.copy(
                  fontSize = friendCountFontSize,
                  lineHeight = friendCountLineHeight,
              ),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun FriendsList(
    uiState: FriendsUiState,
    query: String,
    onQueryChange: (String) -> Unit,
    onRetry: () -> Unit,
    onViewMapClick: ((String) -> Unit)?,
    onAcceptRequest: ((String) -> Unit)?,
    onDeclineRequest: ((String) -> Unit)?,
    onCancelRequest: ((String) -> Unit)?,
    onRemoveFriend: ((String) -> Unit)?,
    onShowMoreFriends: () -> Unit,
    modifier: Modifier = Modifier,
    showEmptyInline: Boolean = true,
) {
  val filtered = uiState.matching(query)
  LazyColumn(
      modifier = modifier.testTag(C.Tag.friends_list),
      contentPadding =
          PaddingValues(
              top = Spacing.medium,
              bottom = Spacing.large,
          ),
      verticalArrangement = Arrangement.spacedBy(Spacing.large),
  ) {
    item(key = "header") { FriendsHeader(uiState.totalFriends, uiState.totalUnavailable) }
    statusItems(uiState, onRetry, showEmptyInline)
    if (uiState.hasRelationships || query.isNotEmpty()) {
      searchItem(query, onQueryChange)
    }
    // The search only sees the friends that are loaded, so say so instead of implying a full
    // search.
    if (uiState.hasMoreFriends && query.isNotBlank()) {
      item(key = "search_scope") {
        Text(
            pluralStringResource(
                R.plurals.friends_search_loaded_only,
                uiState.friends.size,
                uiState.friends.size,
            ),
            modifier = Modifier.testTag(C.Tag.friends_search_scope),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    incomingSection(filtered.incomingRequests, onAcceptRequest, onDeclineRequest)
    friendsSection(
        filtered.friends,
        onViewMapClick,
        onRemoveFriend,
        showTitle = uiState.incomingRequests.isNotEmpty() || uiState.outgoingRequests.isNotEmpty(),
    )
    if (uiState.hasMoreFriends) {
      item(key = "show_more_friends") {
        OutlinedButton(
            onClick = onShowMoreFriends,
            enabled = !uiState.isLoadingMoreFriends,
            modifier = Modifier.fillMaxWidth().testTag(C.Tag.friends_show_more),
        ) {
          Text(
              stringResource(
                  if (uiState.isLoadingMoreFriends) R.string.friends_show_more_loading
                  else R.string.friends_show_more
              )
          )
        }
      }
    }
    outgoingSection(filtered.outgoingRequests, onCancelRequest)
    if (uiState.hasRelationships && query.isNotBlank() && !filtered.hasRelationships) {
      item(key = "no_matches") {
        Text(
            stringResource(
                if (uiState.hasMoreFriends) R.string.friends_no_matches_loaded
                else R.string.friends_no_matches
            )
        )
      }
    }
  }
}

private fun LazyListScope.statusItems(
    uiState: FriendsUiState,
    onRetry: () -> Unit,
    showEmptyInline: Boolean,
) {
  if (uiState.isLoading) {
    item(key = "loading") {
      val loadingDescription = stringResource(R.string.friends_loading)
      LinearProgressIndicator(
          modifier =
              Modifier.fillMaxWidth().testTag(C.Tag.friends_loading).semantics {
                contentDescription = loadingDescription
              },
      )
    }
  }
  uiState.loadError?.let { error ->
    item(key = "error") {
      Text(
          stringResource(
              when (error) {
                FriendsLoadError.RELATIONSHIPS -> R.string.friends_load_failed
                FriendsLoadError.PROFILES -> R.string.friends_profiles_failed
                FriendsLoadError.SESSION -> R.string.friends_session_ended
              }
          ),
          modifier = Modifier.testTag(C.Tag.friends_load_error),
      )
      if (error != FriendsLoadError.SESSION) {
        TextButton(onClick = onRetry, modifier = Modifier.testTag(C.Tag.friends_retry)) {
          Text(stringResource(R.string.friends_retry))
        }
      }
    }
  }
  if (
      showEmptyInline &&
          !uiState.hasRelationships &&
          !uiState.isLoading &&
          uiState.loadError == null
  ) {
    item(key = "empty") { EmptyFriendsState() }
  }
}

private fun LazyListScope.searchItem(query: String, onQueryChange: (String) -> Unit) {
  item(key = "search") { FriendsSearch(query, onQueryChange) }
}

private fun LazyListScope.incomingSection(
    requests: List<IncomingFriendRequestUiModel>,
    onAcceptRequest: ((String) -> Unit)?,
    onDeclineRequest: ((String) -> Unit)?,
) {
  if (requests.isNotEmpty()) {
    item(key = "incoming_title") { RelationshipSectionTitle(R.string.friends_incoming_title) }
  }
  items(items = requests, key = { "incoming:${it.requestId}" }) { request ->
    IncomingRequestRow(
        request,
        onAccept =
            onAcceptRequest?.let { { it(request.requestId) } } ?: rememberNotImplementedAction(),
        onDecline =
            onDeclineRequest?.let { { it(request.requestId) } } ?: rememberNotImplementedAction(),
    )
  }
}

private fun LazyListScope.friendsSection(
    friends: List<FriendUiModel>,
    onViewMapClick: ((String) -> Unit)?,
    onRemoveFriend: ((String) -> Unit)?,
    showTitle: Boolean,
) {
  if (friends.isNotEmpty() && showTitle) {
    item(key = "friends_title") { RelationshipSectionTitle(R.string.friends_established_title) }
  }
  items(items = friends, key = { friend -> "friend:${friend.userId}" }) { friend ->
    FriendRow(
        friend = friend,
        onViewMapClick =
            onViewMapClick?.let { callback -> { callback(friend.userId) } }
                ?: rememberNotImplementedAction(),
        onRemove =
            onRemoveFriend?.let { callback -> { friend.friendshipId?.let(callback) } }
                ?: rememberNotImplementedAction(),
    )
  }
}

private fun LazyListScope.outgoingSection(
    requests: List<OutgoingFriendRequestUiModel>,
    onCancelRequest: ((String) -> Unit)?,
) {
  if (requests.isNotEmpty()) {
    item(key = "outgoing_title") { RelationshipSectionTitle(R.string.friends_outgoing_title) }
  }

  items(
      items = requests,
      key = { request -> "request:${request.userId}" },
  ) { request ->
    OutgoingRequestRow(
        request = request,
        onCancel =
            onCancelRequest?.let { callback ->
              {
                request.requestId?.let(callback)
                Unit
              }
            },
    )
  }
}

@Composable
private fun FriendsSearch(query: String, onQueryChange: (String) -> Unit) {
  val label = stringResource(R.string.friends_search)
  TextField(
      value = query,
      onValueChange = onQueryChange,
      modifier = Modifier.fillMaxWidth().testTag(C.Tag.friends_search),
      singleLine = true,
      textStyle = MaterialTheme.typography.bodyLarge,
      label = { Text(label) },
      leadingIcon = {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(compactIconSize),
        )
      },
      shape = RoundedCornerShape(searchCornerRadius),
      colors =
          TextFieldDefaults.colors(
              focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
              unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
              unfocusedIndicatorColor = Color.Transparent,
          ),
  )
}

@Composable
private fun RelationshipSectionTitle(@StringRes title: Int) {
  Text(
      stringResource(title),
      style = MaterialTheme.typography.titleSmall,
      modifier = Modifier.semantics { heading() },
  )
}

@Composable
private fun IncomingRequestRow(
    request: IncomingFriendRequestUiModel,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
  Surface(
      modifier =
          Modifier.fillMaxWidth()
              .testTag(C.Tag.friends_incoming_request_prefix + request.requestId),
      shape = MaterialTheme.shapes.medium,
      color = MaterialTheme.colorScheme.surface,
      border = BorderStroke(relationshipBorderWidth, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Column(Modifier.padding(Spacing.cardPadding)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        InitialAvatar(
            request.displayName,
            request.userId,
            request.profilePictureUrl,
            compact = true,
        )
        Spacer(Modifier.width(Spacing.medium))
        Text(
            request.displayName,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
        )
      }
      if (request.isProcessing) {
        Text(
            stringResource(R.string.friends_updating),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
      }
      val acceptDescription =
          stringResource(R.string.friends_accept_accessibility, request.displayName)
      val declineDescription =
          stringResource(R.string.friends_decline_accessibility, request.displayName)
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
        Button(
            onClick = onAccept,
            enabled = !request.isProcessing,
            modifier =
                Modifier.weight(1f)
                    .testTag(C.Tag.friends_accept_prefix + request.requestId)
                    .markNotImplemented(onAccept)
                    .semantics { contentDescription = acceptDescription },
            shape = MaterialTheme.shapes.small,
        ) {
          Text(stringResource(R.string.friends_accept))
        }
        OutlinedButton(
            onClick = onDecline,
            enabled = !request.isProcessing,
            modifier =
                Modifier.weight(1f)
                    .testTag(C.Tag.friends_decline_prefix + request.requestId)
                    .markNotImplemented(onDecline)
                    .semantics { contentDescription = declineDescription },
            shape = MaterialTheme.shapes.small,
        ) {
          Text(stringResource(R.string.friends_decline))
        }
      }
    }
  }
}

@Composable
private fun FriendRow(
    friend: FriendUiModel,
    onViewMapClick: () -> Unit,
    onRemove: () -> Unit,
) {
  val viewMapDescription =
      stringResource(R.string.friends_view_map_accessibility, friend.displayName)
  val updatingDescription = stringResource(R.string.friends_updating)
  Surface(
      modifier = Modifier.fillMaxWidth().testTag(C.Tag.friends_friend_row),
      shape = MaterialTheme.shapes.medium,
      color = MaterialTheme.colorScheme.surface,
      border = BorderStroke(relationshipBorderWidth, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .heightIn(min = friendRowMinimumHeight)
                .testTag(C.Tag.friends_view_map_prefix + friend.userId)
                .clickable(
                    enabled = !friend.isProcessing,
                    role = Role.Button,
                    onClickLabel = viewMapDescription,
                    onClick = onViewMapClick,
                )
                .markNotImplemented(onViewMapClick)
                .semantics { if (friend.isProcessing) stateDescription = updatingDescription }
                .padding(horizontal = Spacing.cardPadding, vertical = Spacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      InitialAvatar(friend.displayName, friend.userId, friend.profilePictureUrl, compact = true)
      Spacer(Modifier.width(Spacing.medium))
      Column(Modifier.weight(1f)) {
        Text(friend.displayName, style = MaterialTheme.typography.titleSmall)
        friendMetadata(friend.countriesVisited, friend.tripsTogether)?.let { metadata ->
          Text(
              metadata,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        friend.sharedTrip?.let { trip ->
          Text(
              stringResource(
                  when (trip.timing) {
                    SharedTripTiming.NOW -> R.string.friends_shared_trip_now
                    SharedTripTiming.LAST -> R.string.friends_shared_trip_last
                    SharedTripTiming.NEXT -> R.string.friends_shared_trip_next
                  },
                  trip.name,
              ),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag(C.Tag.friends_shared_trip_prefix + friend.userId),
          )
        }
      }
      if (friend.friendshipId != null) {
        val removeDescription =
            stringResource(R.string.friends_remove_accessibility, friend.displayName)
        IconButton(
            onClick = onRemove,
            enabled = !friend.isProcessing,
            modifier =
                Modifier.testTag(C.Tag.friends_remove_prefix + friend.friendshipId)
                    .markNotImplemented(onRemove)
                    .semantics {
                      contentDescription = removeDescription
                      if (friend.isProcessing) stateDescription = updatingDescription
                    },
        ) {
          if (friend.isProcessing) {
            CircularProgressIndicator(
                Modifier.size(compactIconSize),
                strokeWidth = removeProgressStrokeWidth,
            )
          } else {
            Icon(
                Icons.Outlined.PersonRemove,
                contentDescription = null,
                modifier = Modifier.size(removeIconSize),
            )
          }
        }
      }
      Icon(
          painter = painterResource(R.drawable.ic_c2_chevron_right),
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(compactIconSize),
      )
    }
  }
}

@Composable
private fun OutgoingRequestRow(
    request: OutgoingFriendRequestUiModel,
    onCancel: (() -> Unit)?,
) {
  Surface(
      modifier = Modifier.fillMaxWidth().testTag(C.Tag.friends_pending_request_row),
      shape = MaterialTheme.shapes.medium,
      color = MaterialTheme.colorScheme.surface,
      border = BorderStroke(relationshipBorderWidth, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Column(modifier = Modifier.padding(Spacing.cardPadding)) {
      Row(
          verticalAlignment = Alignment.CenterVertically,
      ) {
        InitialAvatar(
            displayName = request.displayName,
            userId = request.userId,
            profilePictureUrl = request.profilePictureUrl,
            compact = true,
        )

        Spacer(modifier = Modifier.width(Spacing.medium))

        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = request.displayName,
              style = MaterialTheme.typography.titleSmall,
          )

          Text(
              text = outgoingRequestMetadata(request.countriesVisited),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
          Text(
              text = stringResource(R.string.friends_pending),
              modifier =
                  Modifier.padding(
                      horizontal = Spacing.medium,
                      vertical = Spacing.small,
                  ),
              style = MaterialTheme.typography.bodySmall,
          )
        }
      }

      if (request.requestId != null && onCancel != null) {
        val cancelDescription =
            stringResource(
                R.string.friends_cancel_request_accessibility,
                request.displayName,
            )
        val updatingDescription = stringResource(R.string.friends_updating)

        TextButton(
            onClick = onCancel,
            enabled = !request.isProcessing,
            modifier =
                Modifier.align(Alignment.End)
                    .testTag(C.Tag.friends_cancel_request_prefix + request.requestId)
                    .clearAndSetSemantics {
                      contentDescription =
                          if (request.isProcessing) updatingDescription else cancelDescription
                      role = Role.Button

                      if (request.isProcessing) {
                        disabled()
                      } else {
                        onClick {
                          onCancel()
                          true
                        }
                      }
                    },
        ) {
          Text(
              stringResource(
                  if (request.isProcessing) R.string.friends_updating
                  else R.string.friends_cancel_request
              )
          )
        }
      }
    }
  }
}

/**
 * [compact] opts into Friends-list styling; other callers retain the original avatar appearance.
 */
@Composable
internal fun InitialAvatar(
    displayName: String,
    userId: String,
    profilePictureUrl: String? = null,
    compact: Boolean = false,
) {
  val initial = displayName.trim().firstOrNull()?.uppercase() ?: "?"

  val avatarColor = friendAvatarColors[(userId.hashCode() ushr 2) % friendAvatarColors.size]
  val border =
      if (compact)
          Modifier.border(avatarBorderWidth, MaterialTheme.colorScheme.surface, CircleShape)
      else Modifier

  Box(
      modifier =
          Modifier.size(if (compact) compactAvatarSize else defaultAvatarSize)
              .background(
                  color = avatarColor,
                  shape = CircleShape,
              )
              .then(border)
              .testTag(C.Tag.friends_avatar_prefix + userId),
      contentAlignment = Alignment.Center,
  ) {
    Text(
        text = initial,
        style =
            if (compact)
                MaterialTheme.typography.titleMedium.copy(
                    fontSize = avatarInitialFontSize,
                    fontWeight = FontWeight.Bold,
                )
            else MaterialTheme.typography.titleMedium,
        color = Paper,
    )
    if (profilePictureUrl != null) {
      AsyncImage(
          model = profilePictureUrl,
          contentDescription = null,
          modifier =
              Modifier.matchParentSize()
                  .clip(CircleShape)
                  .testTag(C.Tag.friends_photo_prefix + userId),
          contentScale = ContentScale.Crop,
      )
    }
  }
}

@Composable
private fun EmptyFriendsState(modifier: Modifier = Modifier) {
  Column(
      modifier = modifier.fillMaxWidth().testTag(C.Tag.friends_empty_state),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
  ) {
    Text(
        text = stringResource(R.string.friends_empty_title),
        style = MaterialTheme.typography.titleLarge,
    )

    Text(
        text = stringResource(R.string.friends_empty_description),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

@Composable
private fun friendMetadata(
    countriesVisited: Int?,
    tripsTogether: Int?,
): String? {
  if (countriesVisited == null && tripsTogether == null) return null
  val countries = countriesVisited?.let {
    pluralStringResource(
        R.plurals.friends_country_count,
        countriesVisited,
        countriesVisited,
    )
  }

  val trips = tripsTogether?.let {
    pluralStringResource(
        R.plurals.friends_trip_together_count,
        tripsTogether,
        tripsTogether,
    )
  }

  if (countries == null) return trips
  if (trips == null) return countries

  return stringResource(
      R.string.friends_metadata,
      countries,
      trips,
  )
}

@Composable
private fun outgoingRequestMetadata(countriesVisited: Int?): String {
  if (countriesVisited == null) return stringResource(R.string.friends_request_sent)
  val countries =
      pluralStringResource(
          R.plurals.friends_country_count,
          countriesVisited,
          countriesVisited,
      )

  return stringResource(
      R.string.friends_request_metadata,
      countries,
      stringResource(R.string.friends_request_sent),
  )
}
