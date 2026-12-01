// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CardTravel
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.People
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.resources.C

/** Supplied by `RoamigoApp` so destination bottom bars share the same Friends indicator. */
internal val LocalHasPendingFriendRequests = compositionLocalOf { false }

/**
 * Displays the primary Trips, Map, Photos and Friends navigation destinations.
 *
 * Navigation changes are delegated to the caller. The bar is shared with other screens that show
 * it.
 *
 * @param onTripsClick invoked when the Trips destination is selected.
 * @param onMapClick invoked when the Map destination is selected.
 * @param tripsSelected whether the Trips destination is highlighted; false on screens that are not
 *   the trips home.
 * @param onFriendsClick invoked when the Friends destination is selected.
 * @param friendsSelected whether the Friends destination is highlighted.
 * @param mapSelected whether the Map destination is highlighted.
 */
@Composable
internal fun AppBottomBar(
    onTripsClick: () -> Unit,
    onMapClick: () -> Unit,
    tripsSelected: Boolean = true,
    onFriendsClick: () -> Unit = rememberNotImplementedAction(),
    friendsSelected: Boolean = false,
    mapSelected: Boolean = false,
) {
  val hasPendingRequests = LocalHasPendingFriendRequests.current
  val pendingDescription = stringResource(R.string.friends_pending_requests_indicator)
  Column {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    NavigationBar(
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
    ) {
      NavigationBarItem(
          selected = tripsSelected,
          onClick = onTripsClick,
          modifier =
              Modifier.markNotImplemented(onTripsClick).semantics {
                testTag = C.Tag.trips_navigation_trips
              },
          icon = {
            Icon(
                imageVector = Icons.Outlined.CardTravel,
                contentDescription = stringResource(R.string.trips_nav_trips),
            )
          },
          label = { Text(stringResource(R.string.trips_nav_trips)) },
          colors = navigationColors(),
      )

      NavigationBarItem(
          selected = mapSelected,
          onClick = onMapClick,
          modifier =
              Modifier.markNotImplemented(onMapClick).semantics {
                testTag = C.Tag.trips_navigation_map
              },
          icon = {
            Icon(
                imageVector = Icons.Outlined.Map,
                contentDescription = stringResource(R.string.trips_nav_map),
            )
          },
          label = { Text(stringResource(R.string.trips_nav_map)) },
          colors = navigationColors(),
      )

      NavigationBarItem(
          selected = friendsSelected,
          onClick = onFriendsClick,
          modifier =
              Modifier.markNotImplemented(onFriendsClick).semantics {
                testTag = C.Tag.trips_navigation_friends
                if (hasPendingRequests) stateDescription = pendingDescription
              },
          icon = {
            BadgedBox(
                badge = {
                  if (hasPendingRequests) Badge(containerColor = MaterialTheme.colorScheme.error)
                }
            ) {
              Icon(
                  imageVector = Icons.Outlined.People,
                  contentDescription = stringResource(R.string.trips_nav_friends),
              )
            }
          },
          label = { Text(stringResource(R.string.trips_nav_friends)) },
          colors = navigationColors(),
      )
    }
  }
}

@Composable
private fun navigationColors() =
    NavigationBarItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.primary,
        selectedTextColor = MaterialTheme.colorScheme.primary,
        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
        indicatorColor = MaterialTheme.colorScheme.surface,
    )
