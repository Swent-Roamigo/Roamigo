// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.itinerary

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.swent.roamigo.R
import com.swent.roamigo.model.place.PlacePhoto
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.ActivitySyncFailure
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.rememberTimeFormatter
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.trip.TripActivityObservation
import com.swent.roamigo.ui.trip.details.ForecastUiState
import com.swent.roamigo.ui.trip.details.TripForecastCard
import com.swent.roamigo.ui.trip.details.TripForecastUi
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.flow.flowOf

/**
 * Shows the live plan of [tripId].
 *
 * @param tripStartDate first day of the trip, or `null` while the trip is loading.
 * @param tripEndDate last day of the trip, or `null` while the trip is loading.
 * @param onAddActivity opens the activity form on the given day (the trip's first day when `null`),
 *   or is `null` when the trip is read-only.
 * @param onOpenVotes opens the trip's votes, where waiting suggestions are decided.
 * @param onOpenActivity opens the activity with the given ID to edit it, or is `null` when the plan
 *   cannot be changed.
 * @param activityRemovals the app's removals with Undo: the plan hides the activities they hold and
 *   offers to undo the latest one, or `null` when nothing can be removed.
 * @param tripError why the trip itself could not be loaded, or `null`; the plan then shows it.
 * @param onRetryTrip reloads the trip itself, whose dates and header failed to load too.
 * @param activityObservation the trip’s shared activity source.
 * @param forecast the weather of the trip's days, shown above the plan, or `null` when there is
 *   none to show.
 * @param isOffline whether the device is offline; the plan then says its edits are kept on the
 *   device.
 * @param activityRepository tells which changes saved offline the server refused, shown in the plan
 *   until dismissed, or `null` when the plan does not show them.
 */
@Composable
fun ItineraryRoute(
    tripId: String,
    activityObservation: TripActivityObservation,
    voteRepository: VoteRepository,
    tripStartDate: LocalDate?,
    tripEndDate: LocalDate?,
    onAddActivity: ((LocalDate?) -> Unit)?,
    onOpenVotes: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenActivity: ((String) -> Unit)? = null,
    activityRemovals: ActivityRemovalViewModel? = null,
    tripError: TripLoadError? = null,
    onRetryTrip: () -> Unit = {},
    forecast: TripForecastUi? = null,
    placePhotos: PlacePhotoRepository? = null,
    isOffline: Boolean = false,
    activityRepository: ActivityRepository? = null,
    onSelectedDayChange: (LocalDate?) -> Unit = {},
) {
  val model: ItineraryViewModel =
      viewModel(
          key = "itinerary_$tripId",
          // The ViewModel follows the removals itself, so a removal made from the edit form is
          // applied with the plan's state rather than by an effect after the first frame.
          factory =
              ItineraryViewModel.factory(
                  tripId,
                  activityObservation,
                  voteRepository,
                  activityRemovals?.hiddenActivityIds(tripId) ?: flowOf(emptySet()),
                  placePhotos,
                  activityRepository,
              ),
      )
  LaunchedEffect(model, tripStartDate, tripEndDate) {
    if (tripStartDate != null && tripEndDate != null) {
      model.setTripDates(tripStartDate, tripEndDate)
    }
  }
  val state by model.uiState.collectAsStateWithLifecycle()
  // The "+" menu is outside the plan and must open the form on the day shown here.
  val selectedDay = (state as? ItineraryUiState.Ready)?.selectedDay
  LaunchedEffect(selectedDay) { onSelectedDayChange(selectedDay) }
  val removals = activityRemovals?.uiState?.collectAsStateWithLifecycle()?.value
  val removalMessage = removals?.messageFor(tripId)
  ItineraryScreen(
      when (tripError) {
        TripLoadError.NOT_FOUND -> ItineraryUiState.TripNotFound
        TripLoadError.UNAVAILABLE_OFFLINE -> ItineraryUiState.TripUnavailableOffline
        TripLoadError.FAILED -> ItineraryUiState.Error
        null -> state
      },
      onSelectDay = model::selectDay,
      onRetry = {
        model.retry()
        // Reloading the trip also restarts the map's listeners, so only do it when the trip failed.
        if (tripError == TripLoadError.FAILED || tripError == TripLoadError.UNAVAILABLE_OFFLINE)
            onRetryTrip()
      },
      onAddActivity = onAddActivity,
      onOpenVotes = onOpenVotes,
      modifier = modifier,
      onOpenActivity = onOpenActivity,
      forecast = forecast,
      removalMessage = removalMessage,
      onUndoRemoval = activityRemovals?.let { it::undo } ?: {},
      onRemovalMessageShown = activityRemovals?.let { it::consumeFailure } ?: {},
      isOffline = isOffline,
      onDismissSyncFailure = model::dismissSyncFailure,
      onDismissUnplacedFailures = model::dismissUnplacedSyncFailures,
      onDismissFailureShown = model::onDismissFailureShown,
  )
}

/** Why the trip around the plan could not be loaded. */
enum class TripLoadError {
  /** The trip doesn't exist or isn't visible to the user, so retrying cannot help. */
  NOT_FOUND,

  /** Loading failed, for example while offline, so retrying can help. */
  FAILED,

  /** The trip has no locally available copy while offline. */
  UNAVAILABLE_OFFLINE,
}

/**
 * Renders the day chips and the selected day's activities, as in Figma UX-02, below the trip's
 * [forecast] when there is one.
 *
 * @param removalMessage what to tell about a removed activity, as a snackbar, or `null`.
 * @param onUndoRemoval restores the removal the user undid from the snackbar.
 * @param onRemovalMessageShown called with a failed removal once it was told, so it is not told
 *   again.
 * @param isOffline whether the device is offline, which the plan says in one banner.
 * @param onDismissSyncFailure forgets the refused change shown under the activity with this ID.
 * @param onDismissUnplacedFailures forgets the refused changes of activities not in the plan.
 * @param onDismissFailureShown called once the user was told that a dismissal failed, so it is not
 *   told again.
 */
@Composable
fun ItineraryScreen(
    state: ItineraryUiState,
    onSelectDay: (LocalDate) -> Unit,
    onRetry: () -> Unit,
    onAddActivity: ((LocalDate?) -> Unit)?,
    onOpenVotes: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenActivity: ((String) -> Unit)? = null,
    forecast: TripForecastUi? = null,
    removalMessage: RemovalMessage? = null,
    onUndoRemoval: (PendingActivityRemoval) -> Unit = {},
    onRemovalMessageShown: (PendingActivityRemoval) -> Unit = {},
    isOffline: Boolean = false,
    onDismissSyncFailure: (String) -> Unit = {},
    onDismissUnplacedFailures: () -> Unit = {},
    onDismissFailureShown: () -> Unit = {},
) {
  val snackbars = remember { SnackbarHostState() }
  val removalText = removalMessage?.let { message ->
    val text =
        if (message is RemovalMessage.Undoable) R.string.itinerary_activity_removed
        else if ((message as RemovalMessage.Failed).undo) R.string.itinerary_undo_failed
        else R.string.itinerary_removal_failed
    stringResource(text, message.removal.name)
  }
  val undoLabel = stringResource(R.string.itinerary_undo)
  val currentOnUndo by rememberUpdatedState(onUndoRemoval)
  val currentOnShown by rememberUpdatedState(onRemovalMessageShown)
  // The Undo snackbar stays until the removal is stored or undone: the message then changes and
  // this effect is cancelled, which dismisses it.
  LaunchedEffect(removalMessage) {
    val text = removalText ?: return@LaunchedEffect
    if (removalMessage is RemovalMessage.Undoable) {
      val result =
          snackbars.showSnackbar(
              text,
              actionLabel = undoLabel,
              duration = SnackbarDuration.Indefinite,
          )
      if (result == SnackbarResult.ActionPerformed) currentOnUndo(removalMessage.removal)
    } else {
      snackbars.showSnackbar(text, withDismissAction = true)
      currentOnShown(removalMessage.removal)
    }
  }
  // Undo only lasts a few seconds, so a removal message replaces this one instead of queueing
  // behind it. An interrupted message is not consumed: it is shown again afterwards.
  val tellDismissFailed =
      state is ItineraryUiState.Ready && state.dismissFailed && removalMessage == null
  val dismissFailedText = stringResource(R.string.itinerary_sync_failure_dismiss_failed)
  val currentOnDismissFailureShown by rememberUpdatedState(onDismissFailureShown)
  LaunchedEffect(tellDismissFailed) {
    if (!tellDismissFailed) return@LaunchedEffect
    snackbars.showSnackbar(dismissFailedText, withDismissAction = true)
    currentOnDismissFailureShown()
  }
  Box(modifier.fillMaxSize().testTag(C.Tag.itinerary_screen)) {
    when (state) {
      ItineraryUiState.Loading ->
          Column(
              Modifier.align(Alignment.Center),
              horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            CircularProgressIndicator()
            Text(stringResource(R.string.itinerary_loading))
          }
      ItineraryUiState.Unavailable ->
          PlanUnavailable(
              stringResource(R.string.itinerary_unavailable_offline),
              onRetry,
              Modifier.align(Alignment.Center),
          )
      ItineraryUiState.Error ->
          PlanUnavailable(
              stringResource(R.string.itinerary_load_failed),
              onRetry,
              Modifier.align(Alignment.Center),
          )
      ItineraryUiState.TripNotFound ->
          PlanUnavailable(
              stringResource(R.string.itinerary_trip_not_found),
              onRetry = null,
              Modifier.align(Alignment.Center),
          )
      ItineraryUiState.TripUnavailableOffline ->
          PlanUnavailable(
              stringResource(R.string.trip_unavailable_offline),
              onRetry,
              Modifier.align(Alignment.Center),
          )
      is ItineraryUiState.Ready ->
          ItineraryContent(
              state,
              onSelectDay,
              onRetry,
              onAddActivity,
              onOpenVotes,
              onOpenActivity,
              forecast,
              isOffline,
              onDismissSyncFailure,
              onDismissUnplacedFailures,
          )
    }
    SnackbarHost(
        snackbars,
        Modifier.align(Alignment.BottomCenter).testTag(C.Tag.itinerary_removal_snackbar),
    )
  }
}

@Composable
private fun ItineraryContent(
    state: ItineraryUiState.Ready,
    onSelectDay: (LocalDate) -> Unit,
    onRetry: () -> Unit,
    onAddActivity: ((LocalDate?) -> Unit)?,
    onOpenVotes: () -> Unit,
    onOpenActivity: ((String) -> Unit)?,
    forecast: TripForecastUi?,
    isOffline: Boolean,
    onDismissSyncFailure: (String) -> Unit,
    onDismissUnplacedFailures: () -> Unit,
) {
  val timeFormatter = rememberTimeFormatter()
  val startTimes =
      remember(state.activities, timeFormatter) {
        state.activities.map { timeFormatter.format(it.startTime) }
      }
  val timeColumnWidth = widestTextWidth(startTimes, MaterialTheme.typography.labelLarge)
  // Chips and rows share one scrolling list so rows stay reachable in landscape.
  LazyColumn(
      Modifier.fillMaxSize().testTag(C.Tag.itinerary_list),
      contentPadding = PaddingValues(vertical = Spacing.medium),
      verticalArrangement = Arrangement.spacedBy(Spacing.medium),
  ) {
    // A hidden card draws nothing, but an empty item would still add a gap above the chips.
    if (forecast != null && forecast.state != ForecastUiState.Hidden) {
      item {
        TripForecastCard(
            forecast.state,
            forecast.city,
            forecast.onRetry,
            Modifier.padding(horizontal = Spacing.screenPadding),
        )
      }
    }
    // Offline, the plan cannot refresh anyway, so one banner says why and that edits are kept.
    if (isOffline) {
      item { OfflinePlanBanner() }
    } else if (state.refreshFailed) {
      item { RefreshFailedBanner(onRetry) }
    }
    if (state.unplacedFailures.isNotEmpty()) {
      item {
        val count = state.unplacedFailures.size
        SyncFailureNotice(
            pluralStringResource(R.plurals.itinerary_sync_failures_unplaced, count, count),
            stringResource(R.string.itinerary_sync_failure_dismiss_unplaced),
            onDismissUnplacedFailures,
            Modifier.testTag(C.Tag.itinerary_unplaced_failures),
        )
      }
    }
    if (state.days.isNotEmpty()) {
      item { DayChips(state.days, state.selectedDay, onSelectDay) }
    }
    // Adding from an empty day starts on the day the user is looking at.
    val addOnSelectedDay = onAddActivity?.let { add -> { add(state.selectedDay) } }
    when {
      !state.hasActivities ->
          item { EmptyPlan(stringResource(R.string.itinerary_empty_trip), addOnSelectedDay) }
      state.activities.isEmpty() ->
          item { EmptyPlan(stringResource(R.string.itinerary_empty_day), addOnSelectedDay) }
      else ->
          itemsIndexed(state.activities, key = { _, activity -> activity.id }) { index, activity ->
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
              ActivityRow(
                  activity,
                  startTimes[index],
                  timeColumnWidth,
                  onClick = onOpenActivity?.let { open -> { open(activity.id) } },
              )
              activity.syncFailure?.let { failure ->
                SyncFailureNotice(
                    stringResource(failure.message()),
                    stringResource(R.string.itinerary_sync_failure_dismiss, activity.name),
                    { onDismissSyncFailure(activity.id) },
                    Modifier.testTag(C.Tag.itinerarySyncFailure(activity.id)),
                )
              }
            }
          }
    }
    if (state.waitingSuggestions > 0) {
      item { WaitingSuggestionsRow(state.waitingSuggestions, onOpenVotes) }
    }
  }
}

/** Explains why the plan can't be shown, with Retry when [onRetry] can help. */
@Composable
private fun PlanUnavailable(
    message: String,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
  Column(
      modifier.padding(Spacing.screenPadding),
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(message, textAlign = TextAlign.Center)
    if (onRetry != null) {
      Button(onClick = onRetry, modifier = Modifier.testTag(C.Tag.itinerary_retry)) {
        Text(stringResource(R.string.itinerary_retry))
      }
    }
  }
}

@Composable
private fun WaitingSuggestionsRow(count: Int, onOpenVotes: () -> Unit) {
  Surface(
      modifier =
          Modifier.fillMaxWidth()
              .padding(horizontal = Spacing.screenPadding)
              .testTag(C.Tag.itinerary_waiting_suggestions),
      shape = MaterialTheme.shapes.medium,
      color = MaterialTheme.colorScheme.surfaceVariant,
  ) {
    Row(
        Modifier.clickable(role = Role.Button, onClick = onOpenVotes).padding(Spacing.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
          pluralStringResource(R.plurals.itinerary_waiting_suggestions, count, count),
          Modifier.weight(1f),
          style = MaterialTheme.typography.bodyMedium,
      )
      Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
  }
}

@Composable
private fun OfflinePlanBanner() {
  Surface(
      Modifier.fillMaxWidth()
          .padding(horizontal = Spacing.screenPadding)
          .testTag(C.Tag.itinerary_offline_banner),
      shape = MaterialTheme.shapes.medium,
      color = MaterialTheme.colorScheme.surfaceVariant,
  ) {
    Text(
        stringResource(R.string.itinerary_offline_banner),
        Modifier.padding(Spacing.medium),
        style = MaterialTheme.typography.bodyMedium,
    )
  }
}

/** Tells that the server refused a change saved offline, until the user dismisses it. */
@Composable
private fun SyncFailureNotice(
    message: String,
    dismissDescription: String,
    onDismiss: () -> Unit,
    modifier: Modifier,
) {
  Row(
      modifier.fillMaxWidth().padding(horizontal = Spacing.screenPadding),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
        message,
        Modifier.weight(1f),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
    TextButton(
        onClick = onDismiss,
        Modifier.semantics { contentDescription = dismissDescription },
    ) {
      Text(stringResource(R.string.itinerary_sync_failure_dismiss_label))
    }
  }
}

private fun ActivitySyncFailure.message(): Int =
    when (this) {
      ActivitySyncFailure.PermissionDenied -> R.string.itinerary_sync_failure_permission
      ActivitySyncFailure.InvalidDetails -> R.string.itinerary_sync_failure_invalid
      ActivitySyncFailure.NotFound -> R.string.itinerary_sync_failure_not_found
      ActivitySyncFailure.Conflict -> R.string.itinerary_sync_failure_conflict
      ActivitySyncFailure.Unknown -> R.string.itinerary_sync_failure_unknown
    }

@Composable
private fun RefreshFailedBanner(onRetry: () -> Unit) {
  Row(
      Modifier.fillMaxWidth().padding(horizontal = Spacing.screenPadding),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
        stringResource(R.string.itinerary_refresh_failed),
        Modifier.weight(1f),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
    TextButton(onClick = onRetry, modifier = Modifier.testTag(C.Tag.itinerary_retry)) {
      Text(stringResource(R.string.itinerary_retry))
    }
  }
}

@Composable
private fun DayChips(
    days: List<LocalDate>,
    selected: LocalDate?,
    onSelectDay: (LocalDate) -> Unit,
) {
  val locale = LocalConfiguration.current.locales[0]
  val shortFormatter = remember(locale) { DateTimeFormatter.ofPattern("EEE d", locale) }
  val fullFormatter =
      remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
  val listState = rememberLazyListState()
  val selectedIndex = days.indexOf(selected)
  LaunchedEffect(selectedIndex) {
    // Keep the previous day in view so the row shows where the selection sits in the trip.
    if (selectedIndex >= 0) listState.animateScrollToItem((selectedIndex - 1).coerceAtLeast(0))
  }
  LazyRow(
      state = listState,
      contentPadding = PaddingValues(horizontal = Spacing.screenPadding),
      horizontalArrangement = Arrangement.spacedBy(Spacing.small),
  ) {
    items(days, key = { it.toEpochDay() }) { day ->
      val fullDate = fullFormatter.format(day)
      FilterChip(
          selected = day == selected,
          onClick = { onSelectDay(day) },
          label = { Text(shortFormatter.format(day)) },
          modifier =
              Modifier.testTag(C.Tag.itineraryDay(day)).semantics { contentDescription = fullDate },
      )
    }
  }
}

@Composable
private fun ActivityRow(
    activity: ItineraryActivity,
    startTime: String,
    timeWidth: Dp,
    onClick: (() -> Unit)?,
) {
  val editLabel = stringResource(R.string.activity_edit)
  Surface(
      modifier =
          Modifier.fillMaxWidth()
              .padding(horizontal = Spacing.screenPadding)
              .testTag(C.Tag.itineraryActivity(activity.id))
              .semantics(mergeDescendants = true) {},
      shape = MaterialTheme.shapes.medium,
      color = MaterialTheme.colorScheme.surfaceVariant,
  ) {
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (onClick == null) Modifier
                else
                    Modifier.clickable(
                        onClickLabel = editLabel,
                        role = Role.Button,
                        onClick = onClick,
                    )
            )
            .padding(Spacing.medium),
        horizontalArrangement = Arrangement.spacedBy(Spacing.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(startTime, Modifier.width(timeWidth), style = MaterialTheme.typography.labelLarge)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
        Text(activity.name, style = MaterialTheme.typography.titleSmall)
        Text(
            activity.locationName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      PlaceThumbnail(activity.photo, activity.locationName)
    }
  }
}

/**
 * The photo of the activity's place, which opens the page with its author and license, or a place
 * icon while it loads and when there is none.
 */
@Composable
private fun PlaceThumbnail(photo: PlacePhoto?, placeName: String) {
  val uriHandler = LocalUriHandler.current
  Box(
      Modifier.size(PLACE_THUMBNAIL_SIZE).clip(MaterialTheme.shapes.small),
      contentAlignment = Alignment.Center,
  ) {
    // Always drawn: the photo covers it once loaded, and it stays when the photo is still loading
    // or cannot be loaded, so the box is never blank.
    Icon(
        Icons.Filled.Place,
        contentDescription = null,
        modifier = Modifier.testTag(C.Tag.itinerary_place_icon),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    photo?.let { found ->
      AsyncImage(
          model = found.imageUrl,
          contentDescription = stringResource(R.string.itinerary_photo_credit, placeName),
          contentScale = ContentScale.Crop,
          modifier =
              Modifier.fillMaxSize().clickable(role = Role.Button) {
                uriHandler.openUri(found.sourceUrl)
              },
      )
    }
  }
}

/** Width of the widest of [texts] in [style], so a column of them lines up what follows. */
@Composable
private fun widestTextWidth(texts: List<String>, style: TextStyle): Dp {
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  return remember(texts, style, density) {
    with(density) { (texts.maxOfOrNull { measurer.measure(it, style).size.width } ?: 0).toDp() }
  }
}

@Composable
private fun EmptyPlan(message: String, onAddActivity: (() -> Unit)?) {
  Column(
      Modifier.fillMaxWidth().padding(Spacing.screenPadding),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(Spacing.medium),
  ) {
    Text(message, textAlign = TextAlign.Center)
    if (onAddActivity != null) {
      Button(onClick = onAddActivity, modifier = Modifier.testTag(C.Tag.itinerary_add_activity)) {
        Text(stringResource(R.string.trip_add_activity))
      }
    }
  }
}

private val PLACE_THUMBNAIL_SIZE = 56.dp
