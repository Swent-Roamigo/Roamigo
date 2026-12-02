// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import com.swent.roamigo.ui.components.TripActionButton
import com.swent.roamigo.ui.theme.Spacing

@Composable
internal fun InvitationProgress() {
  val label = stringResource(R.string.direct_invite_loading)

  Box(
      Modifier.fillMaxWidth().padding(Spacing.medium),
      contentAlignment = Alignment.Center,
  ) {
    CircularProgressIndicator(
        Modifier.testTag(C.Tag.direct_invite_loading).semantics { contentDescription = label }
    )
  }
}

@Composable
internal fun InvitationError(
    @StringRes error: Int,
    tag: String = C.Tag.direct_invite_error,
) {
  Text(
      stringResource(error),
      color = MaterialTheme.colorScheme.error,
      style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.testTag(tag),
  )
}

@Composable
internal fun InvitationRefresh(
    enabled: Boolean,
    onRefresh: () -> Unit,
) {
  TripActionButton(
      onClick = onRefresh,
      outlined = true,
      loading = !enabled,
      modifier = Modifier.testTag(C.Tag.direct_invite_refresh),
  ) {
    Text(stringResource(R.string.direct_invite_refresh))
  }
}
