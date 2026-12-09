// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.IncomingTripInvitation
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.TripActionButtonMinHeight
import com.swent.roamigo.ui.theme.Spacing
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

/** Binds the screen to the account that originally opened the destination. */
@Composable
internal fun IncomingInvitationsRoute(
    service: TripInvitationService,
    authRepository: AuthRepository,
    currentUserId: String,
    onBack: () -> Unit,
    onSessionEnded: () -> Unit,
    onAccepted: (String) -> Unit,
) {
  val originUserId =
      rememberInvitationAccount(
          authRepository = authRepository,
          currentUserId = currentUserId,
          onEnded = onSessionEnded,
      ) ?: return

  val accepted by rememberUpdatedState(onAccepted)

  val model: IncomingInvitationsViewModel =
      viewModel(
          key = "incoming_invitations_$originUserId",
          factory =
              IncomingInvitationsViewModel.factory(
                  originUserId,
                  service,
                  authRepository,
              ),
      )

  val state by model.uiState.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val declinedMessage = stringResource(R.string.incoming_invites_declined)

  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refreshOnResume() }

  InvitationSessionEndEffect(
      state = model.uiState,
      onEnded = onSessionEnded,
  ) {
    it.loadState
  }

  LaunchedEffect(state.response) {
    val response = state.response ?: return@LaunchedEffect
    if (!model.isSessionActive()) return@LaunchedEffect

    when (response) {
      is IncomingInvitationResponse.Accepted -> {
        model.acknowledgeResponse(response)
        accepted(response.tripId)
      }
      is IncomingInvitationResponse.Declined -> {
        model.acknowledgeResponse(response)
        scope.launch { snackbar.showSnackbar(declinedMessage) }
      }
    }
  }

  IncomingInvitationsScreen(
      state = state,
      onBack = onBack,
      onRefresh = model::refresh,
      onAccept = model::accept,
      onDecline = model::decline,
      onRetryResponse = model::retryResponse,
      onDismissResponse = model::dismissUnconfirmedResponse,
      snackbar = snackbar,
  )
}

/** Renders invitation state without accessing repositories or changing membership directly. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun IncomingInvitationsScreen(
    state: IncomingInvitationsUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onAccept: (DirectInvitationKey) -> Unit,
    onDecline: (DirectInvitationKey) -> Unit,
    onRetryResponse: (UnconfirmedInvitationResponse) -> Unit,
    onDismissResponse: (UnconfirmedInvitationResponse) -> Unit,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    zoneId: ZoneId = ZoneId.systemDefault(),
) {
  val locale = LocalConfiguration.current.locales[0]
  val formatter =
      remember(locale, zoneId) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale)
            .withZone(zoneId)
      }

  Scaffold(
      modifier = modifier.fillMaxSize().testTag(C.Tag.incoming_invites_screen),
      topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.incoming_invites_title)) },
            navigationIcon = {
              IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.notifications_back),
                )
              }
            },
        )
      },
      snackbarHost = { SnackbarHost(snackbar) },
  ) { padding ->
    LazyColumn(
        modifier =
            Modifier.fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .testTag(C.Tag.incoming_invites_list),
        contentPadding = PaddingValues(Spacing.screenPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium),
    ) {
      if (state.loadState != InvitationLoadState.SESSION_ENDED) {
        item { Text(stringResource(R.string.incoming_invites_description)) }
      }

      when (state.loadState) {
        InvitationLoadState.LOADING -> item { InvitationProgress() }
        InvitationLoadState.FAILED -> item { InvitationError(R.string.direct_invite_load_failed) }
        InvitationLoadState.NOT_ALLOWED ->
            item { InvitationError(R.string.direct_invite_not_allowed) }
        InvitationLoadState.READY ->
            if (state.invitations.isEmpty()) {
              item { Text(stringResource(R.string.incoming_invites_empty)) }
            }
        InvitationLoadState.SESSION_ENDED -> return@LazyColumn
      }

      state.actionError?.let { error ->
        item { InvitationError(error, C.Tag.direct_invite_action_error) }
      }

      state.unconfirmedResponse?.let { request ->
        item {
          IncomingResponseRecovery(
              enabled = state.canRetryResponse,
              onRetry = { onRetryResponse(request) },
              onDismiss = { onDismissResponse(request) },
          )
        }
      }

      item {
        InvitationRefresh(
            state.loadState != InvitationLoadState.LOADING && state.processingKey == null,
            onRefresh,
        )
      }

      items(state.invitations, key = { it.key.invitationId }) { invitation ->
        IncomingInvitationCard(
            invitation = invitation,
            expiresAt = formatter.format(invitation.expiresAt),
            enabled = state.canAct,
            processing = state.processingKey == invitation.key,
            onAccept = { onAccept(invitation.key) },
            onDecline = { onDecline(invitation.key) },
        )
      }
    }
  }
}

@Composable
private fun IncomingInvitationCard(
    invitation: IncomingTripInvitation,
    expiresAt: String,
    enabled: Boolean,
    processing: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
  val tripName = invitation.tripName
  val id = invitation.key.invitationId
  val inviter = invitation.inviterName?.takeIf { it.isNotBlank() }
  val acceptLabel = stringResource(R.string.incoming_invites_accept_for, tripName)
  val declineLabel = stringResource(R.string.incoming_invites_decline_for, tripName)

  Card(Modifier.fillMaxWidth().testTag(C.Tag.incoming_invites_row_prefix + id)) {
    Column(
        Modifier.padding(Spacing.cardPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.small),
    ) {
      Text(tripName, style = MaterialTheme.typography.titleMedium)
      Text(
          if (inviter == null) stringResource(R.string.notifications_trip_inviter_unknown)
          else stringResource(R.string.notifications_trip_invited_by, inviter)
      )
      Text(
          stringResource(R.string.incoming_invites_expires, expiresAt),
          style = MaterialTheme.typography.bodySmall,
      )
      if (processing) Text(stringResource(R.string.direct_invite_working))

      Button(
          onClick = onAccept,
          enabled = enabled,
          shape = MaterialTheme.shapes.small,
          modifier =
              Modifier.fillMaxWidth()
                  .heightIn(min = TripActionButtonMinHeight)
                  .testTag(C.Tag.incoming_invites_accept_prefix + id)
                  .semantics { contentDescription = acceptLabel },
      ) {
        Text(stringResource(R.string.incoming_invites_accept))
      }

      OutlinedButton(
          onClick = onDecline,
          enabled = enabled,
          shape = MaterialTheme.shapes.small,
          modifier =
              Modifier.fillMaxWidth()
                  .heightIn(min = TripActionButtonMinHeight)
                  .testTag(C.Tag.incoming_invites_decline_prefix + id)
                  .semantics { contentDescription = declineLabel },
      ) {
        Text(stringResource(R.string.incoming_invites_decline))
      }
    }
  }
}

@Composable
private fun IncomingResponseRecovery(
    enabled: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
  Card(Modifier.fillMaxWidth().testTag(C.Tag.incoming_invites_recovery)) {
    Column(
        Modifier.padding(Spacing.cardPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.small),
    ) {
      Text(stringResource(R.string.incoming_invites_unconfirmed))
      Button(
          onClick = onRetry,
          enabled = enabled,
          shape = MaterialTheme.shapes.small,
          modifier =
              Modifier.fillMaxWidth()
                  .heightIn(min = TripActionButtonMinHeight)
                  .testTag(C.Tag.incoming_invites_retry),
      ) {
        Text(stringResource(R.string.incoming_invites_retry_response))
      }

      Text(stringResource(R.string.incoming_invites_dismiss_explanation))

      OutlinedButton(
          onClick = onDismiss,
          enabled = enabled,
          shape = MaterialTheme.shapes.small,
          modifier =
              Modifier.fillMaxWidth()
                  .heightIn(min = TripActionButtonMinHeight)
                  .testTag(C.Tag.incoming_invites_dismiss),
      ) {
        Text(stringResource(R.string.incoming_invites_dismiss_response))
      }
    }
  }
}
