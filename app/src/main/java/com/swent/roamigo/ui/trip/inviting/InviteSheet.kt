// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.inviting

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.TripActionButton
import com.swent.roamigo.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

/** Shows the public invitation link and, when provided, the direct invitation tab. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InviteRoute(
    tripId: String,
    service: TripInvitationService,
    sessionActive: () -> Boolean = { true },
    friendsContent: (@Composable () -> Unit)? = null,
    onDismiss: () -> Unit,
) {
  // Standalone callers use a fresh key for each opening. The production sheet
  // provides its own ViewModelStoreOwner so both tab models are released on close.
  val openingId = rememberSaveable { UUID.randomUUID().toString() }

  val viewModel: InviteViewModel =
      viewModel(key = "invite_${tripId}_$openingId") { InviteViewModel(tripId, service) }

  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  var showFriends by rememberSaveable { mutableStateOf(false) }

  ModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
      containerColor = MaterialTheme.colorScheme.background,
  ) {
    Column(Modifier.fillMaxWidth()) {
      if (friendsContent != null) {
        Text(
            stringResource(R.string.direct_invite_title),
            modifier = Modifier.padding(horizontal = Spacing.screenPadding),
            style = MaterialTheme.typography.titleLarge,
        )

        SingleChoiceSegmentedButtonRow(
            Modifier.fillMaxWidth()
                .padding(
                    horizontal = Spacing.screenPadding,
                    vertical = Spacing.small,
                )
        ) {
          SegmentedButton(
              selected = !showFriends,
              onClick = { showFriends = false },
              shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
              modifier = Modifier.testTag(C.Tag.invite_link_tab),
          ) {
            Text(stringResource(R.string.invite_share))
          }

          SegmentedButton(
              selected = showFriends,
              onClick = { showFriends = true },
              shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
              modifier = Modifier.testTag(C.Tag.invite_friends_tab),
          ) {
            Text(stringResource(R.string.invite_friends_tab))
          }
        }
      }

      if (showFriends && friendsContent != null) {
        friendsContent()
      } else {
        InviteSheetContent(
            state = state,
            onShare = { ready -> if (sessionActive()) shareInvitation(context, ready) },
            onCopyCode = { ready -> if (sessionActive()) copyCode(context, ready.token) },
            onStopSharing = { if (sessionActive()) viewModel.stopSharing() },
            onCreateLink = { if (sessionActive()) viewModel.load() },
            showTitle = friendsContent == null,
        )
      }
    }
  }
}

/** The sheet's content, separate from the bottom sheet so it can be tested and previewed. */
@Composable
fun InviteSheetContent(
    state: InviteUiState,
    onShare: (InviteUiState.Ready) -> Unit,
    onCopyCode: (InviteUiState.Ready) -> Unit,
    onStopSharing: () -> Unit,
    onCreateLink: () -> Unit,
    modifier: Modifier = Modifier,
    showTitle: Boolean = true,
) {
  var confirmingStop by rememberSaveable { mutableStateOf(false) }
  Column(
      modifier
          .fillMaxWidth()
          .testTag(C.Tag.invite_sheet)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = Spacing.screenPadding)
          .padding(bottom = Spacing.extraLarge),
      verticalArrangement = Arrangement.spacedBy(Spacing.medium),
  ) {
    if (showTitle) {
      Text(
          stringResource(R.string.invite_title),
          style = MaterialTheme.typography.titleLarge,
      )
    }
    when (state) {
      InviteUiState.Loading ->
          Box(Modifier.fillMaxWidth().padding(Spacing.large), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
          }
      is InviteUiState.Ready -> {
        if (state.stopFailed) {
          Text(
              stringResource(R.string.invite_stop_failed),
              modifier = Modifier.testTag(C.Tag.invite_stop_failed),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.error,
          )
        }
        Text(
            expiryText(state.expiresAt),
            modifier = Modifier.testTag(C.Tag.invite_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
              Modifier.padding(Spacing.large),
              verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall),
          ) {
            Text(
                stringResource(R.string.invite_code_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                state.token,
                modifier = Modifier.testTag(C.Tag.invite_code),
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
            )
          }
        }
        ActionButton(R.string.invite_share, C.Tag.invite_share) { onShare(state) }
        ActionButton(R.string.invite_copy_code, C.Tag.invite_copy, outlined = true) {
          onCopyCode(state)
        }
        DestructiveTextButton(
            R.string.invite_stop,
            Modifier.fillMaxWidth().testTag(C.Tag.invite_stop),
        ) {
          confirmingStop = true
        }
      }
      InviteUiState.Stopped -> {
        MutedText(R.string.invite_stopped)
        ActionButton(R.string.invite_new_link, C.Tag.invite_new_link, onClick = onCreateLink)
      }
      is InviteUiState.Failed -> {
        MutedText(if (state.notAllowed) R.string.invite_not_allowed else R.string.invite_failed)
        if (!state.notAllowed) {
          ActionButton(R.string.invite_retry, C.Tag.invite_retry, onClick = onCreateLink)
        }
      }
    }
  }
  if (confirmingStop) {
    // Cancel is always available, and the destructive action says what it does.
    AlertDialog(
        onDismissRequest = { confirmingStop = false },
        title = { Text(stringResource(R.string.invite_stop_title)) },
        text = { Text(stringResource(R.string.invite_stop_message)) },
        confirmButton = {
          DestructiveTextButton(
              R.string.invite_stop_confirm,
              Modifier.testTag(C.Tag.invite_stop_confirm),
          ) {
            confirmingStop = false
            onStopSharing()
          }
        },
        dismissButton = {
          TextButton(onClick = { confirmingStop = false }) {
            Text(stringResource(R.string.invite_cancel))
          }
        },
    )
  }
}

/** The description of a link, with the day it stops working when the backend said. */
@Composable
private fun expiryText(expiresAt: Instant?, zone: ZoneId = ZoneId.systemDefault()): String {
  if (expiresAt == null) return stringResource(R.string.invite_description)
  val locale = LocalLocale.current.platformLocale
  val formatter =
      remember(locale, zone) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(zone)
      }
  return stringResource(R.string.invite_description_until, formatter.format(expiresAt))
}

@Composable
private fun MutedText(@StringRes text: Int) =
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

@Composable
private fun ActionButton(
    @StringRes label: Int,
    tag: String,
    outlined: Boolean = false,
    onClick: () -> Unit,
) =
    TripActionButton(onClick = onClick, modifier = Modifier.testTag(tag), outlined = outlined) {
      Text(stringResource(label))
    }

@Composable
private fun DestructiveTextButton(@StringRes label: Int, modifier: Modifier, onClick: () -> Unit) =
    TextButton(onClick = onClick, modifier = modifier) {
      Text(stringResource(label), color = MaterialTheme.colorScheme.error)
    }

private fun shareInvitation(context: Context, ready: InviteUiState.Ready) {
  val message = context.getString(R.string.invite_share_message, ready.link, ready.token)
  val send =
      Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, message)
      }
  // The chooser always resolves, even with no app to share to; the system then says so itself and
  // the code stays on screen to copy.
  context.startActivity(Intent.createChooser(send, context.getString(R.string.invite_share)))
}

private fun copyCode(context: Context, token: String) {
  val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
  val clip = ClipData.newPlainText(context.getString(R.string.invite_code_label), token)
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    // The code lets anyone join the trip, so the clipboard preview and keyboards should not show
    // it.
    clip.description.extras =
        PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
  }
  clipboard.setPrimaryClip(clip)
  // Android 13 and later confirms a copy itself.
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
    Toast.makeText(context, R.string.invite_copied, Toast.LENGTH_SHORT).show()
  }
}
