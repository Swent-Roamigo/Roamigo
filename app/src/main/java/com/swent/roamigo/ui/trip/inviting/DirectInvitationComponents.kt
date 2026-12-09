// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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

@Composable
internal fun InvitationError(
    @StringRes error: Int,
    tag: String = C.Tag.direct_invite_error,
    modifier: Modifier = Modifier,
) {
  Text(
      stringResource(error),
      color = MaterialTheme.colorScheme.error,
      style = MaterialTheme.typography.bodyMedium,
      modifier = modifier.testTag(tag),
  )
}

@Composable
internal fun InvitationRefresh(
    enabled: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
  OutlinedButton(
      onClick = onRefresh,
      enabled = enabled,
      shape = MaterialTheme.shapes.small,
      modifier =
          modifier
              .fillMaxWidth()
              .heightIn(min = TripActionButtonMinHeight)
              .testTag(C.Tag.direct_invite_refresh),
  ) {
    Text(stringResource(R.string.direct_invite_refresh))
  }
}
