// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.IconTile
import com.swent.roamigo.ui.theme.Spacing

/**
 * The single entry point for adding something to a trip. Each choice closes the sheet first, so
 * Back and tapping outside return to the tab the sheet opened from. The title names [tripName] when
 * it is known, so the sheet says where the new item will go.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToTripSheet(
    onDismiss: () -> Unit,
    onActivity: () -> Unit,
    onSuggestion: (() -> Unit)?,
    onVote: () -> Unit,
    tripName: String? = null,
    onInvite: (() -> Unit)? = null,
) {
  ModalBottomSheet(
      onDismissRequest = onDismiss,
      modifier = Modifier.testTag(C.Tag.trip_add_sheet),
  ) {
    // Four options don't fit a small phone in landscape.
    Column(
        Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(bottom = Spacing.large)
    ) {
      Text(
          text =
              tripName
                  ?.takeIf { it.isNotBlank() }
                  ?.let { stringResource(R.string.trip_add_menu_named, it) }
                  ?: stringResource(R.string.trip_add_menu),
          style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.Bold,
          modifier = Modifier.padding(horizontal = Spacing.screenPadding),
      )
      if (onInvite != null) {
        AddOption(
            Icons.Outlined.PersonAdd,
            R.string.trip_add_invite,
            R.string.trip_add_invite_hint,
        ) {
          onDismiss()
          onInvite()
        }
      }
      AddOption(
          Icons.Outlined.CalendarToday,
          R.string.trip_add_activity,
          R.string.trip_add_activity_hint,
      ) {
        onDismiss()
        onActivity()
      }
      if (onSuggestion != null) {
        AddOption(
            Icons.Outlined.LocationOn,
            R.string.trip_add_suggestion,
            R.string.trip_add_suggestion_hint,
        ) {
          onDismiss()
          onSuggestion()
        }
      }
      AddOption(
          Icons.Outlined.CheckBox,
          R.string.trip_add_vote,
          R.string.trip_add_vote_hint,
      ) {
        onDismiss()
        onVote()
      }
    }
  }
}

@Composable
private fun AddOption(icon: ImageVector, title: Int, hint: Int, onClick: () -> Unit) {
  Row(
      Modifier.fillMaxWidth()
          .heightIn(min = 56.dp)
          .clickable(role = Role.Button, onClick = onClick)
          .padding(horizontal = Spacing.screenPadding, vertical = Spacing.small),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(Spacing.large),
  ) {
    IconTile(icon)
    Column {
      Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
      Text(
          stringResource(hint),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}
