// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip

import android.content.res.Configuration
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.swent.roamigo.R
import com.swent.roamigo.model.sync.TripSentWork
import com.swent.roamigo.model.sync.TripSyncState
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.AppBottomBar
import com.swent.roamigo.ui.map.MemberDisplayInfo
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.trip.components.EndedTripBanner
import com.swent.roamigo.ui.trip.components.TripMemberAvatars
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date

/** What the header of a trip shows. */
internal data class TripHeaderUiState(
    val name: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val memberCount: Int,
    val members: List<MemberDisplayInfo> = emptyList(),
)

/** The sections of the trip screen, with the string resource of each tab label. */
internal enum class TripSection(val label: Int) {
  Detail(R.string.trip_details_tab),
  Map(R.string.trips_nav_map),
  Votes(R.string.trip_details_votes),
  Photos(R.string.trips_nav_photos),
}

/**
 * Renders the shared trip header and navigation around the selected tab's [content].
 *
 * @param onRetryStopSharing tries again to stop sharing the location with an ended trip. When not
 *   null, the last attempt failed and the screen says so.
 * @param sentConfirmation what a sync just sent of the trip, shown once as a snackbar, after which
 *   [onConfirmationShown] is called; `null` when there is nothing to confirm.
 */
@Composable
internal fun TripScreen(
    trip: TripHeaderUiState?,
    selectedTab: TripSection,
    isSharing: Boolean,
    syncState: TripSyncState?,
    lastConfirmedAt: Instant?,
    today: LocalDate,
    zone: ZoneId,
    onBack: () -> Unit,
    onTabSelected: (TripSection) -> Unit,
    onPauseSharing: () -> Unit,
    onMembersClick: () -> Unit,
    onTripsClick: () -> Unit,
    onMapClick: () -> Unit,
    onFriendsClick: () -> Unit,
    modifier: Modifier = Modifier,
    onAddClick: (() -> Unit)? = null,
    showEndedBanner: Boolean = false,
    onRetryStopSharing: (() -> Unit)? = null,
    sentConfirmation: TripSentWork?,
    onConfirmationShown: () -> Unit,
    content: @Composable () -> Unit,
) {
  val snackbars = remember { SnackbarHostState() }
  val confirmation = sentConfirmation?.let { sentWorkMessage(it) }
  val currentOnShown by rememberUpdatedState(onConfirmationShown)
  LaunchedEffect(confirmation) {
    if (confirmation == null) return@LaunchedEffect
    snackbars.showSnackbar(confirmation, withDismissAction = true)
    currentOnShown()
  }
  val configuration = LocalConfiguration.current
  val inlineSyncStatus =
      configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && trip != null
  Column(modifier.fillMaxSize().safeDrawingPadding()) {
    TripHeaderRow(
        trip = trip,
        showPauseSharing = selectedTab != TripSection.Map && isSharing,
        onBack = onBack,
        onMembersClick = onMembersClick,
        onAddClick = onAddClick,
        onPauseSharing = onPauseSharing,
        inlineSyncStatus =
            if (inlineSyncStatus) {
              { syncModifier ->
                TripSyncStatus(syncState, lastConfirmedAt, today, zone, syncModifier)
              }
            } else null,
    )
    if (showEndedBanner) {
      EndedTripBanner(
          Modifier.padding(horizontal = Spacing.screenPadding, vertical = Spacing.small)
      )
    }
    if (onRetryStopSharing != null) SharingStopError(onRetryStopSharing)
    if (!inlineSyncStatus) {
      TripSyncStatus(
          syncState,
          lastConfirmedAt,
          today,
          zone,
          Modifier.fillMaxWidth()
              .padding(horizontal = Spacing.screenPadding, vertical = Spacing.small),
      )
    }
    TripTabRow(selectedTab, onTabSelected)
    Box(Modifier.weight(1f)) {
      content()
      SnackbarHost(
          snackbars,
          Modifier.align(Alignment.BottomCenter).testTag(C.Tag.trip_sync_confirmation),
      )
    }
    // Global destinations leave the current trip. A trip belongs to the Trips destination, so that
    // tab stays highlighted inside it.
    AppBottomBar(
        onTripsClick = onTripsClick,
        onMapClick = onMapClick,
        onFriendsClick = onFriendsClick,
        tripsSelected = true,
    )
  }
}

/**
 * The trip's name, dates and members with its actions, identical on every section.
 *
 * @param inlineSyncStatus shows the sync status beside the dates, where there is room for it.
 */
@Composable
private fun TripHeaderRow(
    trip: TripHeaderUiState?,
    showPauseSharing: Boolean,
    onBack: () -> Unit,
    onMembersClick: () -> Unit,
    onAddClick: (() -> Unit)?,
    onPauseSharing: () -> Unit,
    inlineSyncStatus: (@Composable (Modifier) -> Unit)?,
) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    IconButton(onClick = onBack) {
      Icon(
          Icons.AutoMirrored.Filled.ArrowBack,
          contentDescription = stringResource(R.string.trip_details_back),
      )
    }
    Column(Modifier.weight(1f)) {
      if (trip != null) {
        Text(trip.name, style = MaterialTheme.typography.headlineMedium)
        val locale = LocalConfiguration.current.locales[0]
        val formatter = DateTimeFormatter.ofPattern("EEE d MMM", locale)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
          Text(
              "${formatter.format(trip.startDate)} – ${formatter.format(trip.endDate)}",
              modifier = Modifier.align(Alignment.CenterVertically),
              style = MaterialTheme.typography.bodyMedium,
          )
          inlineSyncStatus?.invoke(Modifier.align(Alignment.CenterVertically))
        }
      }
    }
    if (trip != null) {
      TripMemberAvatars(
          members = trip.members,
          memberCount = trip.memberCount,
          onClick = onMembersClick,
      )
    }
    if (onAddClick != null) {
      IconButton(onClick = onAddClick, modifier = Modifier.testTag(C.Tag.trip_add_button)) {
        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.trip_add_menu))
      }
    }
    if (showPauseSharing) {
      TextButton(onClick = onPauseSharing) { Text(stringResource(R.string.trip_map_pause_sharing)) }
    }
  }
}

/** One tab per [TripSection], on the same background as the header above it. */
@Composable
private fun TripTabRow(selectedTab: TripSection, onTabSelected: (TripSection) -> Unit) {
  SecondaryTabRow(
      selectedTabIndex = selectedTab.ordinal,
      containerColor = MaterialTheme.colorScheme.background,
  ) {
    TripSection.entries.forEach { section ->
      Tab(
          selected = section == selectedTab,
          onClick = { onTabSelected(section) },
          text = { Text(stringResource(section.label)) },
      )
    }
  }
}

/** Says what a sync sent of the trip, for example "Sent 2 plan changes and 1 photo". */
@Composable
private fun sentWorkMessage(sent: TripSentWork): String? {
  val changes = sent.activityChanges
  val photos = sent.photos
  val changesText = pluralStringResource(R.plurals.trip_sync_sent_changes, changes, changes)
  val photosText = pluralStringResource(R.plurals.trip_sync_sent_photos, photos, photos)
  return when {
    changes > 0 && photos > 0 ->
        stringResource(R.string.trip_sync_sent_both, changesText, photosText)
    changes > 0 -> stringResource(R.string.trip_sync_sent, changesText)
    photos > 0 -> stringResource(R.string.trip_sync_sent, photosText)
    else -> null
  }
}

/** Says that stopping the location sharing with the ended trip was not confirmed, with a retry. */
@Composable
private fun SharingStopError(onRetry: () -> Unit) {
  Row(
      Modifier.fillMaxWidth().padding(horizontal = Spacing.screenPadding),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
        stringResource(R.string.trip_sharing_stop_failed),
        modifier = Modifier.weight(1f).testTag(C.Tag.trip_sharing_stop_error),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
    )
    TextButton(onClick = onRetry, modifier = Modifier.testTag(C.Tag.trip_sharing_stop_retry)) {
      Text(stringResource(R.string.trip_sharing_stop_retry))
    }
  }
}

@Composable
private fun TripSyncStatus(
    syncState: TripSyncState?,
    lastConfirmedAt: Instant?,
    today: LocalDate,
    zone: ZoneId,
    modifier: Modifier,
) {
  val context = LocalContext.current
  val time = lastConfirmedAt?.let { confirmed ->
    val date = Date.from(confirmed)
    val localTime = DateFormat.getTimeFormat(context).format(date)
    if (confirmed.atZone(zone).toLocalDate() == today) {
      localTime
    } else {
      stringResource(
          R.string.trip_sync_date_and_time,
          DateFormat.getMediumDateFormat(context).format(date),
          localTime,
      )
    }
  }
  FlowRow(
      modifier = modifier,
      horizontalArrangement = Arrangement.spacedBy(Spacing.small),
      verticalArrangement = Arrangement.spacedBy(Spacing.small),
  ) {
    if (syncState != null) SyncChip(syncState, Modifier.align(Alignment.CenterVertically))
    if (time != null) {
      val lastSyncDescription = stringResource(R.string.trip_sync_last_accessibility, time)
      Surface(
          shape = CircleShape,
          color = MaterialTheme.colorScheme.secondaryContainer,
          contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.align(Alignment.CenterVertically),
      ) {
        Text(
            text = stringResource(R.string.trip_sync_last, time),
            modifier =
                Modifier.semantics { contentDescription = lastSyncDescription }
                    .testTag(C.Tag.trip_sync_last)
                    .padding(horizontal = Spacing.small, vertical = Spacing.extraSmall),
            style = MaterialTheme.typography.labelMedium,
        )
      }
    }
  }
}

/** The trip's sync state, announced by screen readers whenever it changes. */
@Composable
private fun SyncChip(state: TripSyncState, modifier: Modifier) {
  val colors = MaterialTheme.colorScheme
  val (container, content) =
      when (state) {
        is TripSyncState.Offline,
        is TripSyncState.NotSent -> colors.errorContainer to colors.onErrorContainer
        TripSyncState.Syncing -> colors.tertiaryContainer to colors.onTertiaryContainer
        TripSyncState.Synced -> colors.primaryContainer to colors.onPrimaryContainer
      }
  val (label, description) =
      when (state) {
        is TripSyncState.Offline ->
            if (state.waitingCount == 0) {
              stringResource(R.string.trip_sync_offline).let { it to it }
            } else {
              pluralStringResource(
                  R.plurals.trip_sync_offline_waiting,
                  state.waitingCount,
                  state.waitingCount,
              ) to
                  pluralStringResource(
                      R.plurals.trip_sync_offline_waiting_accessibility,
                      state.waitingCount,
                      state.waitingCount,
                  )
            }
        is TripSyncState.NotSent ->
            pluralStringResource(
                R.plurals.trip_sync_not_sent,
                state.waitingCount,
                state.waitingCount,
            ) to
                pluralStringResource(
                    R.plurals.trip_sync_not_sent_accessibility,
                    state.waitingCount,
                    state.waitingCount,
                )
        TripSyncState.Syncing -> stringResource(R.string.trip_sync_syncing).let { it to it }
        TripSyncState.Synced -> stringResource(R.string.trip_sync_synced).let { it to it }
      }
  Surface(shape = CircleShape, color = container, contentColor = content, modifier = modifier) {
    Text(
        text = label,
        modifier =
            Modifier.semantics {
                  liveRegion = LiveRegionMode.Polite
                  contentDescription = description
                }
                .testTag(C.Tag.trip_sync_status)
                .padding(horizontal = Spacing.small, vertical = Spacing.extraSmall),
        style = MaterialTheme.typography.labelMedium,
    )
  }
}
