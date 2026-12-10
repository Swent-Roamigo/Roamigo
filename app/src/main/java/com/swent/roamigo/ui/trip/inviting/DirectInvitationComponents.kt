// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.swent.roamigo.R
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.TripActionButtonMinHeight
import com.swent.roamigo.ui.theme.Spacing

/** Displays accessible loading feedback for an invitation list. */
@Composable
internal fun InvitationProgress(modifier: Modifier = Modifier) {
  val label = stringResource(R.string.direct_invite_loading)

  Box(
      modifier.fillMaxWidth().padding(Spacing.medium),
      contentAlignment = Alignment.Center,
  ) {
    CircularProgressIndicator(
        Modifier.testTag(C.Tag.direct_invite_loading).semantics { contentDescription = label }
    )
  }
}

/** Displays a localized invitation error with its corresponding test tag. */
@Composable
internal fun InvitationError(
    @StringRes error: Int,
    modifier: Modifier = Modifier,
    tag: String = C.Tag.direct_invite_error,
) {
  Text(
      stringResource(error),
      color = MaterialTheme.colorScheme.error,
      style = MaterialTheme.typography.bodyMedium,
      modifier = modifier.testTag(tag),
  )
}

/** A full-width invitation action with consistent styling and real disabled feedback. */
@Composable
internal fun InvitationButton(
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    outlined: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
  val buttonModifier = modifier.fillMaxWidth().heightIn(min = TripActionButtonMinHeight)

  if (outlined) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = buttonModifier,
        shape = MaterialTheme.shapes.small,
        content = content,
    )
  } else {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = buttonModifier,
        shape = MaterialTheme.shapes.small,
        content = content,
    )
  }
}

/** Refreshes the invitation list without representing a response action. */
@Composable
internal fun InvitationRefresh(
    enabled: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
  InvitationButton(
      onClick = onRefresh,
      enabled = enabled,
      outlined = true,
      modifier = modifier.testTag(C.Tag.direct_invite_refresh),
  ) {
    Text(stringResource(R.string.direct_invite_refresh))
  }
}

/**
 * Adds the shared loading, error or empty-state items. The caller must hide the entire list when
 * its account session ends.
 */
internal fun LazyListScope.invitationStateItems(
    loadState: InvitationLoadState,
    isEmpty: Boolean,
    @StringRes emptyText: Int,
) {
  when (loadState) {
    InvitationLoadState.LOADING -> item(key = "loading") { InvitationProgress() }

    InvitationLoadState.FAILED ->
        item(key = "load-error") { InvitationError(R.string.direct_invite_load_failed) }

    InvitationLoadState.NOT_ALLOWED ->
        item(key = "not-allowed") { InvitationError(R.string.direct_invite_not_allowed) }

    InvitationLoadState.READY ->
        if (isEmpty) {
          item(key = "empty") { Text(stringResource(emptyText)) }
        }

    InvitationLoadState.SESSION_ENDED -> Unit
  }
}

/** Adds action-specific feedback independently of the list's loading state. */
internal fun LazyListScope.invitationActionErrorItem(
    @StringRes actionError: Int?,
) {
  actionError?.let { error ->
    item(key = "action-error") { InvitationError(error, tag = C.Tag.direct_invite_action_error) }
  }
}

/** Refresh remains unavailable while loading or processing an invitation. */
internal fun LazyListScope.invitationRefreshItem(
    loadState: InvitationLoadState,
    isProcessing: Boolean,
    onRefresh: () -> Unit,
) {
  item(key = "refresh") {
    InvitationRefresh(
        enabled = loadState != InvitationLoadState.LOADING && !isProcessing,
        onRefresh = onRefresh,
    )
  }
}
