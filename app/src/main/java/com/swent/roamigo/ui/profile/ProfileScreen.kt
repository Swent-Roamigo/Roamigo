// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.profile

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.location.LocationRepository
import com.swent.roamigo.model.notification.NotificationRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.AppBottomBar
import com.swent.roamigo.ui.components.rememberNotImplementedAction
import com.swent.roamigo.ui.theme.Ink
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.theme.Sun

/**
 * Connects [authRepository] to [ProfileScreen] and forwards successful sign-out.
 *
 * @param notificationRepository Supplies the Profile account's unread notification count.
 * @param locationRepository The app-wide instance, whose sharings are stopped before signing out
 *   because a signed-out user can no longer remove their published positions.
 * @param onEditNameClick Opens the display name setting; the card is not tappable while it is null.
 * @param onChangePictureClick Opens the profile picture setting; the card is not tappable while it
 *   is null.
 * @param onStillSignedIn Called when Profile is shown with no sign-out in progress or completed: on
 *   first composition, and again when a sign-out fails. A failure can come after the account was
 *   already signed out, so callers must check the current user before acting on it. It is not
 *   called while signing out, nor after a successful sign-out, which calls [onSignedOut] instead.
 * @param endSession Ends the account's session when the user signs out.
 *
 * Navigation away from Profile is blocked while signing out (see [ProfileScreen]), because leaving
 * clears the ViewModel and would cancel the sign-out after sharing had already been stopped.
 */
@Composable
fun ProfileRoute(
    authRepository: AuthRepository,
    notificationRepository: NotificationRepository,
    locationRepository: LocationRepository,
    onSignedOut: () -> Unit,
    modifier: Modifier = Modifier,
    onTripsClick: () -> Unit = rememberNotImplementedAction(),
    onFriendsClick: () -> Unit = rememberNotImplementedAction(),
    onMapClick: () -> Unit = {},
    onEditNameClick: (() -> Unit)? = null,
    onChangePictureClick: (() -> Unit)? = null,
    onNotificationsClick: (() -> Unit)? = null,
    onIncomingInvitationsClick: (() -> Unit)? = null,
    endSession: suspend () -> Result<Unit> = { authRepository.signOut() },
    onStillSignedIn: () -> Unit = {},
) {
  val viewModel =
      viewModel(
          ProfileViewModel::class,
          key = PROFILE_VIEW_MODEL_KEY,
          factory =
              profileViewModelFactory(
                  authRepository,
                  notificationRepository,
                  locationRepository,
                  endSession,
              ),
      )
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val unreadCount by viewModel.unreadCount.collectAsStateWithLifecycle()
  LaunchedEffect(state.signedOut) { if (state.signedOut) onSignedOut() }
  LaunchedEffect(state.signingOut, state.signedOut) {
    if (!state.signingOut && !state.signedOut) onStillSignedIn()
  }
  ProfileScreen(
      state = state,
      modifier = modifier,
      onTripsClick = onTripsClick,
      onFriendsClick = onFriendsClick,
      onSignOutClick = viewModel::signOut,
      onMapClick = onMapClick,
      onEditNameClick = onEditNameClick,
      onChangePictureClick = onChangePictureClick,
      unreadCount = unreadCount,
      onNotificationsClick = onNotificationsClick,
      onIncomingInvitationsClick = onIncomingInvitationsClick,
  )
}

/**
 * Key under which [ProfileRoute] stores its ViewModel, so [isProfileSigningOut] finds the same one.
 */
private const val PROFILE_VIEW_MODEL_KEY = "com.swent.roamigo.ui.profile.ProfileViewModel"

private fun profileViewModelFactory(
    authRepository: AuthRepository,
    notificationRepository: NotificationRepository,
    locationRepository: LocationRepository,
    endSession: suspend () -> Result<Unit>,
) = ProfileViewModel.factory(authRepository, notificationRepository, locationRepository, endSession)

/**
 * Whether the Profile shown by [owner] has a sign-out in progress or just completed.
 *
 * Reads the state held by Profile's own ViewModel, so the sign-out state has a single source of
 * truth. It shares [ProfileRoute]'s key and factory: a lookup that drifted from them would create a
 * second ViewModel that is never signing out. [owner] must be the store Profile's ViewModel lives
 * in, such as its back stack entry. The repositories and [endSession] must be the ones given to
 * [ProfileRoute]; they are only used if no ViewModel exists yet.
 */
internal fun isProfileSigningOut(
    owner: ViewModelStoreOwner,
    authRepository: AuthRepository,
    notificationRepository: NotificationRepository,
    locationRepository: LocationRepository,
    endSession: suspend () -> Result<Unit>,
): Boolean {
  val factory =
      profileViewModelFactory(
          authRepository,
          notificationRepository,
          locationRepository,
          endSession,
      )
  val state =
      ViewModelProvider.create(owner, factory)[PROFILE_VIEW_MODEL_KEY, ProfileViewModel::class]
          .uiState
          .value
  return state.signingOut || state.signedOut
}

/**
 * Shows the signed-in account. A null [onEditNameClick] or [onChangePictureClick] hides its button,
 * so the screen never offers an action that does nothing.
 *
 * While [ProfileUiState.signingOut] is true, which can last several seconds offline while the
 * downloaded data is cleared, the bottom bar, Back and the rows that open other screens do nothing
 * or are hidden. Leaving Profile would either cancel the sign-out, leaving the user signed in with
 * location sharing silently stopped, or let it finish unseen in the background.
 */
@Composable
fun ProfileScreen(
    state: ProfileUiState,
    modifier: Modifier = Modifier,
    onTripsClick: () -> Unit = rememberNotImplementedAction(),
    onFriendsClick: () -> Unit = rememberNotImplementedAction(),
    onSignOutClick: () -> Unit = {},
    onMapClick: () -> Unit = {},
    onEditNameClick: (() -> Unit)? = null,
    onChangePictureClick: (() -> Unit)? = null,
    unreadCount: Int = 0,
    onNotificationsClick: (() -> Unit)? = null,
    onIncomingInvitationsClick: (() -> Unit)? = null,
) {
  var confirmingLogOut by rememberSaveable { mutableStateOf(false) }
  val canLeave = !state.signingOut
  BackHandler(enabled = state.signingOut) {}
  Scaffold(
      modifier = modifier,
      bottomBar = {
        AppBottomBar(
            onTripsClick = if (canLeave) onTripsClick else ({}),
            onMapClick = if (canLeave) onMapClick else ({}),
            tripsSelected = false,
            onFriendsClick = if (canLeave) onFriendsClick else ({}),
        )
      },
  ) { padding ->
    // Scaffold reports the footer height so the content is not drawn underneath it.
    Column(
        modifier = Modifier.fillMaxSize().padding(padding).padding(Spacing.screenPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium),
    ) {
      // Only the content scrolls, so the button stays reachable with large fonts or small screens.
      Column(
          modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(Spacing.medium),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(
              onClick = onTripsClick,
              enabled = canLeave,
              modifier = Modifier.testTag(C.Tag.profile_back),
          ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.trip_details_back),
            )
          }
          Column {
            Text(
                stringResource(R.string.profile_title),
                modifier = Modifier.testTag(C.Tag.profile_title),
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                stringResource(R.string.profile_description),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Box(
              modifier = Modifier.size(88.dp).background(Sun, CircleShape),
              contentAlignment = Alignment.Center,
          ) {
            Text(
                state.user.displayName.take(1),
                modifier = Modifier.testTag(C.Tag.profile_avatar),
                style = MaterialTheme.typography.displaySmall,
                color = Ink,
            )
            // Drawn over the initial, which stays visible while loading or if the photo fails.
            state.user.profilePictureUrl?.let { url ->
              AsyncImage(
                  model = url,
                  contentDescription = null,
                  contentScale = ContentScale.Crop,
                  modifier = Modifier.fillMaxSize().clip(CircleShape).testTag(C.Tag.profile_photo),
              )
            }
          }
          Text(
              state.user.displayName,
              modifier = Modifier.testTag(C.Tag.profile_name),
              style = MaterialTheme.typography.titleLarge,
          )
          state.email?.let { email ->
            Text(
                stringResource(R.string.profile_email, email),
                modifier = Modifier.testTag(C.Tag.profile_email),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
          }
        }
        ProfileCardRow(
            R.drawable.ic_user,
            stringResource(R.string.profile_display_name),
            state.user.displayName,
            onClick = onEditNameClick?.takeIf { canLeave },
        )
        ProfileCardRow(
            R.drawable.ic_camera,
            stringResource(R.string.profile_picture),
            stringResource(R.string.profile_picture_description),
            onClick = onChangePictureClick?.takeIf { canLeave },
        )
        ProfileCardRow(
            R.drawable.ic_map_marker,
            stringResource(R.string.profile_location_sharing),
            stringResource(R.string.profile_location_sharing_description),
            Modifier.testTag(C.Tag.profile_location_sharing_row),
        )
        if (onNotificationsClick != null && !state.signedOut && canLeave) {
          ProfileNotificationsRow(unreadCount, onNotificationsClick)
        }
        if (onIncomingInvitationsClick != null && !state.signedOut && canLeave) {
          ProfileCardRow(
              R.drawable.ic_users,
              stringResource(R.string.incoming_invites_title),
              stringResource(R.string.incoming_invites_profile_description),
              Modifier.testTag(C.Tag.incoming_invites_profile),
              onClick = onIncomingInvitationsClick,
          )
        }
      }
      state.errorMessageRes?.let {
        Text(stringResource(it), color = MaterialTheme.colorScheme.error)
      }
      OutlinedButton(
          onClick = { confirmingLogOut = true },
          enabled = !state.signedOut && !state.signingOut,
          modifier = Modifier.fillMaxWidth().testTag(C.Tag.profile_log_out),
      ) {
        if (state.signingOut) {
          CircularProgressIndicator(
              modifier = Modifier.size(18.dp).testTag(C.Tag.profile_signing_out_progress),
              strokeWidth = 2.dp,
          )
          Spacer(Modifier.width(Spacing.small))
          Text(stringResource(R.string.profile_signing_out))
        } else {
          Text(stringResource(R.string.profile_log_out))
        }
      }
    }
  }

  if (confirmingLogOut) {
    AlertDialog(
        onDismissRequest = { confirmingLogOut = false },
        title = { Text(stringResource(R.string.profile_log_out_title)) },
        text = { Text(stringResource(R.string.profile_log_out_message)) },
        confirmButton = {
          TextButton(
              onClick = {
                confirmingLogOut = false
                onSignOutClick()
              },
              modifier = Modifier.testTag(C.Tag.profile_log_out_confirm),
          ) {
            Text(
                stringResource(R.string.profile_log_out),
                color = MaterialTheme.colorScheme.error,
            )
          }
        },
        dismissButton = {
          TextButton(onClick = { confirmingLogOut = false }) {
            Text(stringResource(R.string.profile_log_out_cancel))
          }
        },
    )
  }
}

@Composable
private fun ProfileNotificationsRow(unreadCount: Int, onClick: () -> Unit) {
  val unreadDescription =
      pluralStringResource(R.plurals.notifications_unread_count, unreadCount, unreadCount)
  ProfileCardRow(
      R.drawable.ic_bell,
      stringResource(R.string.notifications_title),
      stringResource(R.string.notifications_profile_description),
      Modifier.testTag(C.Tag.profile_notifications_row).semantics {
        if (unreadCount > 0) stateDescription = unreadDescription
      },
      onClick = onClick,
      chevronTag = C.Tag.profile_notifications_chevron,
  ) {
    if (unreadCount > 0) {
      Badge(Modifier.clearAndSetSemantics {}) {
        Text(stringResource(R.string.notifications_badge_number, unreadCount))
      }
    }
  }
}

/**
 * One account setting on an outlined card. With an [onClick] the whole card opens its setting and
 * ends in a chevron; without one it only shows the value, so the screen never offers a tap that
 * does nothing.
 */
@Composable
private fun ProfileCardRow(
    @DrawableRes icon: Int,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    chevronTag: String? = null,
    trailing: @Composable () -> Unit = {},
) {
  val content: @Composable () -> Unit = {
    Row(
        modifier =
            Modifier.heightIn(min = 64.dp)
                .padding(horizontal = Spacing.cardPadding + 1.dp, vertical = Spacing.medium),
        horizontalArrangement = Arrangement.spacedBy(Spacing.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
          painterResource(icon),
          contentDescription = null,
          modifier = Modifier.size(20.dp),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      trailing()
      if (onClick != null) {
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier =
                Modifier.size(18.dp).let { if (chevronTag != null) it.testTag(chevronTag) else it },
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
  val shape = MaterialTheme.shapes.medium
  val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
  if (onClick != null) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        border = border,
        content = content,
    )
  } else {
    Surface(modifier = modifier.fillMaxWidth(), shape = shape, border = border, content = content)
  }
}
