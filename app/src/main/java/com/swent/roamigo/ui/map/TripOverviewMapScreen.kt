// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.mapbox.geojson.Point
import com.mapbox.maps.ViewAnnotationAnchor
import com.mapbox.maps.extension.compose.MapboxMap
import com.mapbox.maps.extension.compose.annotation.ViewAnnotation
import com.mapbox.maps.viewannotation.annotationAnchor
import com.mapbox.maps.viewannotation.geometry
import com.mapbox.maps.viewannotation.viewAnnotationOptions
import com.swent.roamigo.R
import com.swent.roamigo.model.destination.DestinationPhoto
import com.swent.roamigo.model.destination.DestinationRepository
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.AppBottomBar
import com.swent.roamigo.ui.components.PhotoCreditsDialog
import com.swent.roamigo.ui.components.markNotImplemented
import com.swent.roamigo.ui.components.rememberNotImplementedAction
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.trip.rememberLocalDate
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Connects [tripRepository] to [TripOverviewMapScreen] through its ViewModel. */
@Composable
fun TripOverviewMapRoute(
    tripRepository: TripRepository,
    modifier: Modifier = Modifier,
    onMarkerClick: (String) -> Unit = rememberNotImplementedAction(),
    onTripsClick: () -> Unit = {},
    onMapClick: () -> Unit = {},
    onFriendsClick: () -> Unit = rememberNotImplementedAction(),
    destinationRepository: DestinationRepository? = null,
) {
  val viewModel = viewModel { TripOverviewMapViewModel(tripRepository, destinationRepository) }
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  TripOverviewMapScreen(
      uiState = uiState,
      modifier = modifier,
      onMarkerClick = onMarkerClick,
      onRetry = viewModel::loadTrips,
      onTripsClick = onTripsClick,
      onMapClick = onMapClick,
      onFriendsClick = onFriendsClick,
  )
}

/** Renders [uiState] and forwards marker clicks and retry actions to the caller. */
@Composable
fun TripOverviewMapScreen(
    uiState: TripOverviewMapUiState,
    modifier: Modifier = Modifier,
    onMarkerClick: (String) -> Unit = rememberNotImplementedAction(),
    onRetry: () -> Unit = {},
    onTripsClick: () -> Unit = {},
    onMapClick: () -> Unit = {},
    onFriendsClick: () -> Unit = rememberNotImplementedAction(),
    clock: Clock = Clock.systemDefaultZone(),
) {
  // One date for the pins and the rows, refreshed at midnight, so they never disagree.
  val today by rememberLocalDate(clock)
  Scaffold(
      modifier = modifier,
      bottomBar = {
        AppBottomBar(
            onTripsClick = onTripsClick,
            onMapClick = onMapClick,
            onFriendsClick = onFriendsClick,
            tripsSelected = false,
            mapSelected = true,
        )
      },
  ) { padding ->
    BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
      val isLandscape = maxWidth > maxHeight
      Column(
          modifier = Modifier.fillMaxSize(),
          verticalArrangement = Arrangement.spacedBy(Spacing.large),
      ) {
        Column(
            modifier =
                Modifier.padding(
                    start = Spacing.screenPadding,
                    end = Spacing.screenPadding,
                    top = Spacing.large,
                ),
            verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall),
        ) {
          Text(
              stringResource(R.string.trip_overview_map_title),
              style = MaterialTheme.typography.headlineMedium,
          )
          Text(
              stringResource(R.string.trip_overview_map_subtitle),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        // In landscape the list goes beside the map: stacked below it, the list would take the
        // whole height and the map would disappear.
        if (isLandscape) {
          Row(
              modifier = Modifier.weight(1f).fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(Spacing.large),
          ) {
            OverviewMapCard(
                uiState,
                onMarkerClick,
                onRetry,
                today,
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .padding(start = Spacing.screenPadding, bottom = Spacing.medium),
            )
            TripRows(
                uiState.markers,
                onMarkerClick,
                photos = uiState.photos,
                today = today,
                modifier =
                    Modifier.width(LANDSCAPE_ROWS_WIDTH)
                        .fillMaxHeight()
                        .padding(bottom = Spacing.medium),
            )
          }
        } else {
          OverviewMapCard(
              uiState,
              onMarkerClick,
              onRetry,
              today,
              Modifier.weight(1f).fillMaxWidth().padding(horizontal = Spacing.screenPadding),
          )
          TripRows(
              uiState.markers,
              onMarkerClick,
              photos = uiState.photos,
              today = today,
              modifier = Modifier.heightIn(max = TRIP_ROWS_MAX_HEIGHT),
          )
        }
      }
    }
  }
}

/** The map card with one pin per trip, and the loading, error and empty states over it. */
@Composable
private fun OverviewMapCard(
    uiState: TripOverviewMapUiState,
    onMarkerClick: (String) -> Unit,
    onRetry: () -> Unit,
    today: LocalDate,
    modifier: Modifier = Modifier,
) {
  Box(modifier = modifier.clip(RoundedCornerShape(MAP_CARD_RADIUS))) {
    MapboxMap(
        modifier = Modifier.fillMaxSize(),
        mapViewportState = rememberTripDestinationsMapViewport(uiState.markers),
        // Top end: nothing else is drawn there, and the logo and attribution stay at the bottom.
        scaleBar = {
          ScaleBar(contentPadding = PaddingValues(Spacing.small), alignment = Alignment.TopEnd)
        },
        attribution = {},
    ) {
      uiState.markers.forEach { marker ->
        ViewAnnotation(
            options =
                viewAnnotationOptions {
                  geometry(Point.fromLngLat(marker.longitude, marker.latitude))
                  annotationAnchor { anchor(ViewAnnotationAnchor.BOTTOM) }
                  // The name pills make pins wider, and Mapbox hides a pin that overlaps
                  // another one. A hidden pin would hide a trip.
                  allowOverlap(true)
                },
            modifier =
                Modifier.testTag(TripMarkerTestTags.markerFor(marker.id))
                    .markNotImplemented(onMarkerClick)
                    .clickable { onMarkerClick(marker.tripId) },
        ) {
          TripMarkerIcon(
              label = marker.title,
              kind = marker.kind,
              status = pinStatus(marker, today),
          )
        }
      }
    }

    if (uiState.isLoading || uiState.errorMessage != null || uiState.markers.isEmpty()) {
      Surface(
          modifier = Modifier.align(Alignment.Center).padding(Spacing.screenPadding),
          shape = MaterialTheme.shapes.medium,
          shadowElevation = Spacing.extraSmall,
      ) {
        Column(
            modifier = Modifier.padding(Spacing.large),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.medium),
        ) {
          when {
            uiState.isLoading -> {
              CircularProgressIndicator()
              Text(stringResource(R.string.trip_map_loading), textAlign = TextAlign.Center)
            }

            uiState.errorMessage != null -> {
              Text(
                  text = stringResource(R.string.trip_map_load_error),
                  color = MaterialTheme.colorScheme.error,
                  textAlign = TextAlign.Center,
              )
              Button(onClick = onRetry) { Text(stringResource(R.string.trip_map_retry)) }
            }

            else -> Text(stringResource(R.string.trip_map_empty), textAlign = TextAlign.Center)
          }
        }
      }
    }
  }
}

/**
 * One row per trip on the map, a second way to open a trip for people who find a list easier than a
 * pin. Capped in height so the map keeps most of the screen, and scrollable past that.
 */
@Composable
internal fun TripRows(
    markers: List<TripMarkerUiState>,
    onTripClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    photos: Map<String, DestinationPhoto> = emptyMap(),
    today: LocalDate = LocalDate.now(),
) {
  var creditsFor by remember { mutableStateOf<String?>(null) }
  val trips = markers.groupBy { it.tripId }
  if (trips.isEmpty()) return
  // Lazy, so a thumbnail far outside the visible area does not start an image request.
  LazyColumn(
      modifier = modifier.padding(horizontal = Spacing.screenPadding),
      verticalArrangement = Arrangement.spacedBy(Spacing.small),
  ) {
    items(trips.entries.toList(), key = { it.key }) { (tripId, tripMarkers) ->
      Surface(
          onClick = { onTripClick(tripId) },
          modifier = Modifier.fillMaxWidth().testTag(C.Tag.trip_overview_row_prefix + tripId),
          shape = MaterialTheme.shapes.medium,
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      ) {
        Row(
            modifier =
                Modifier.padding(horizontal = Spacing.cardPadding, vertical = Spacing.medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.medium),
        ) {
          TripThumbnail(tripId, photos[tripId])
          Column(modifier = Modifier.weight(1f)) {
            Text(
                tripMarkers.first().title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val first = tripMarkers.first()
            val subtitle = tripRowSubtitle(first, tripMarkers, today)
            // A trip named after its only destination would otherwise say the same thing twice.
            if (subtitle != first.title) {
              Text(
                  subtitle,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
              )
            }
          }
          if (tripId in photos) {
            IconButton(
                onClick = { creditsFor = tripId },
                modifier =
                    Modifier.size(CREDIT_BUTTON_SIZE).testTag(TripRowTestTags.credit(tripId)),
            ) {
              Icon(
                  Icons.Outlined.Info,
                  stringResource(
                      R.string.destination_photo_info_description,
                      tripMarkers.first().locationName,
                  ),
                  Modifier.size(CREDIT_ICON_SIZE),
              )
            }
          }
          Icon(
              painter = painterResource(R.drawable.ic_c2_chevron_right),
              contentDescription = null,
              modifier = Modifier.size(CHEVRON_SIZE),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
  creditsFor?.let { tripId ->
    photos[tripId]?.let { photo ->
      PhotoCreditsDialog(
          title = photo.title,
          creator = photo.creator,
          credit = photo.credit,
          license = photo.license,
          sourceUrl = photo.sourceUrl,
          licenseUrl = photo.licenseUrl,
          closeLabel = stringResource(android.R.string.ok),
          onDismiss = { creditsFor = null },
      )
    }
  }
}

/**
 * The trip's photo, or a neutral placeholder while there is none. While a photo loads, and if it
 * cannot (for example offline once the image cache is gone), the stock destination picture shows
 * instead of an empty box.
 */
@Composable
private fun TripThumbnail(tripId: String, photo: DestinationPhoto?) {
  val shape = MaterialTheme.shapes.small
  Box(
      modifier =
          Modifier.size(THUMBNAIL_SIZE)
              .clip(shape)
              .background(MaterialTheme.colorScheme.surfaceVariant),
      contentAlignment = Alignment.Center,
  ) {
    if (photo == null) {
      Icon(
          Icons.Outlined.Place,
          contentDescription = null,
          modifier = Modifier.testTag(TripRowTestTags.placeholder(tripId)),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    } else {
      AsyncImage(
          model = photo.imageUrl,
          // Decorative: the row already names the trip.
          contentDescription = null,
          contentScale = ContentScale.Crop,
          placeholder = painterResource(R.drawable.destination_placeholder),
          error = painterResource(R.drawable.destination_placeholder),
          // The tag is on the image itself, so it disappears if the image is ever removed.
          modifier = Modifier.fillMaxSize().testTag(TripRowTestTags.photo(tripId)),
      )
    }
  }
}

/** Test tags of the thumbnail and photo credit of a trip row. */
internal object TripRowTestTags {
  fun photo(tripId: String) = "trip_overview_photo_$tripId"

  fun placeholder(tripId: String) = "trip_overview_photo_placeholder_$tripId"

  fun credit(tripId: String) = "trip_overview_photo_credit_$tripId"
}

private val THUMBNAIL_SIZE = 48.dp
private val CREDIT_BUTTON_SIZE = 36.dp
private val CREDIT_ICON_SIZE = 18.dp

private val MAP_CARD_RADIUS = 20.dp

/**
 * The line under a trip's name: its dates and where it stands ("Sat 12 Oct – Sat 19 Oct · in 3
 * days"), or its destinations when the markers carry no dates.
 */
@Composable
private fun tripRowSubtitle(
    first: TripMarkerUiState,
    tripMarkers: List<TripMarkerUiState>,
    today: LocalDate,
): String {
  val start = first.startDate
  val end = first.endDate
  if (start == null || end == null) return tripMarkers.joinToString(" → ") { it.locationName }
  val formatter = DateTimeFormatter.ofPattern("EEE d MMM", LocalConfiguration.current.locales[0])
  return "${formatter.format(start)} – ${formatter.format(end)} · ${scheduleStatus(start, end, today)}"
}

/** Where a trip stands today: past, in progress, starting in N days, or still being planned. */
@Composable
private fun scheduleStatus(start: LocalDate, end: LocalDate, today: LocalDate): String =
    when (val schedule = tripScheduleOf(start, end, today)) {
      TripSchedule.Past -> stringResource(R.string.trip_schedule_past)
      TripSchedule.InProgress -> stringResource(R.string.trip_schedule_in_progress)
      is TripSchedule.StartsIn ->
          pluralStringResource(R.plurals.trip_schedule_starts_in, schedule.days, schedule.days)
      TripSchedule.Planning -> stringResource(R.string.trip_schedule_planning)
    }

/**
 * Where the trip of a pin stands ("in 3 days"), or null when the marker carries no dates. It is
 * kept apart from the trip name so that a long name is shortened and the status stays whole.
 */
@Composable
internal fun pinStatus(marker: TripMarkerUiState, today: LocalDate): String? {
  val start = marker.startDate
  val end = marker.endDate
  if (start == null || end == null) return null
  return scheduleStatus(start, end, today)
}

private val TRIP_ROWS_MAX_HEIGHT = 168.dp
private val LANDSCAPE_ROWS_WIDTH = 320.dp
private val CHEVRON_SIZE = 18.dp
