// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.map

import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mapbox.maps.ScreenCoordinate
import com.swent.roamigo.model.location.MemberLocation
import com.swent.roamigo.model.photo.PhotoCoordinates
import com.swent.roamigo.model.photo.TripPhoto
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Checks that the Trip Map places every marker when markers overlap, whether or not the user shares
 * their location, and that their stacking order lets the user reach what is in front. Placed live
 * locations may still be covered, since they are drawn behind the trip content.
 *
 * The screen receives fake states and a local empty style, so no tiles or other network resources
 * are loaded.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class TripMapMarkerOverlapTest {
  // Mapbox annotation cleanup must run immediately on the UI lifecycle thread.
  @get:Rule
  val composeRule =
      createAndroidComposeRule<ComponentActivity>(effectContext = UnconfinedTestDispatcher())

  private val tripState = mutableStateOf<TripMapUiState>(TripMapUiState.Loading)
  private val memberLocations = mutableStateOf<List<MemberLocation>>(emptyList())
  private val myLocation = mutableStateOf<MemberLocation?>(null)
  private val directionsRequests = mutableListOf<TripMarkerUiState>()
  private val loaded: TripMapUiState.Loaded
    get() = tripState.value as TripMapUiState.Loaded

  private val tripContentTags =
      listOf(
          TripMarkerTestTags.markerFor(ACTIVITY_ID),
          TripMarkerTestTags.markerFor(SUGGESTION_ID),
          photoMarkerTag(HERE),
          photoMarkerTag(NEAR),
      )

  @Test
  fun everyMarkerAtTheSameSpotIsPlaced() {
    showCrowdedSpot()

    (tripContentTags + MEMBER_TAG + C.Tag.trip_map_my_location).forEach { tag ->
      waitForTag(tag)
      composeRule.onNodeWithTag(tag).assertIsDisplayed()
    }
  }

  @Test
  fun turningSharingOffAndOnKeepsTheTripContentVisible() {
    showCrowdedSpot()
    tripContentTags.forEach(::waitForTag)

    awaitMapIdleAfter { myLocation.value = null }
    composeRule.waitUntil(timeoutMillis = MAP_TEST_TIMEOUT_MILLIS) {
      !exists(C.Tag.trip_map_my_location)
    }
    assertTripContentExists()

    awaitMapIdleAfter { myLocation.value = here("user_1") }
    waitForTag(C.Tag.trip_map_my_location)
    assertTripContentExists()

    awaitMapIdleAfter {
      tripState.value =
          loaded.copy(
              photoMarkers =
                  listOf(group(HERE, photo("here", 1), photo("here_new", 2)), nearGroup())
          )
    }
    composeRule.waitUntil(timeoutMillis = MAP_TEST_TIMEOUT_MILLIS) {
      composeRule
          .onAllNodesWithTag(C.Tag.trip_map_photo_marker_count, useUnmergedTree = true)
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    assertTripContentExists()
  }

  @Test
  fun popupIsInFrontOfThePhotoGroupAtItsSpot() {
    showCrowdedSpot()
    tripContentTags.forEach(::waitForTag)

    composeRule.onNodeWithTag(TripMarkerTestTags.markerFor(ACTIVITY_ID)).performClick()
    waitForTag(C.Tag.trip_map_activity_directions)
    waitForTag(photoMarkerTag(HERE))
    val overlap = bounds(C.Tag.trip_map_activity_directions).intersect(bounds(photoMarkerTag(HERE)))
    assertFalse("Directions must hang over the photo group, got $overlap", overlap.isEmpty)

    // Compose test clicks go to the node itself, whatever is drawn above it. A tap through the
    // window reaches whichever annotation Mapbox stacks in front.
    tapThroughWindow(overlap.center)

    composeRule.runOnIdle {
      assertEquals(
          listOf(loaded.activityMarkers.first { it.id == ACTIVITY_ID }),
          directionsRequests,
      )
      assertNull(loaded.selectedPhotoCoordinate)
    }
    composeRule.onNodeWithTag(C.Tag.photo_viewer).assertDoesNotExist()

    tapEmptyMap()
    composeRule.waitUntil(timeoutMillis = MAP_TEST_TIMEOUT_MILLIS) {
      !exists(C.Tag.trip_map_activity_popup)
    }
    waitForTag(photoMarkerTag(HERE))
    composeRule.onNodeWithTag(photoMarkerTag(HERE)).performClick()

    composeRule.runOnIdle { assertEquals(HERE, loaded.selectedPhotoCoordinate) }
    composeRule.onNodeWithTag(C.Tag.photo_viewer).assertExists()
  }

  @Test
  fun popupStaysInFrontOfAPhotoGroupAddedAfterIt() {
    showCrowdedSpot()
    tripContentTags.forEach(::waitForTag)
    composeRule.onNodeWithTag(TripMarkerTestTags.markerFor(ACTIVITY_ID)).performClick()
    waitForTag(C.Tag.trip_map_activity_directions)

    // Mapbox breaks priority ties by fewer anchor options, then by the order annotations were
    // added. A group added after the popup, with a single anchor, wins both unless the popup's
    // priority keeps it in front.
    val directions = bounds(C.Tag.trip_map_activity_directions)
    val underDirections = coordinateAt(Offset(directions.center.x, directions.top))
    composeRule.runOnIdle {
      tripState.value =
          loaded.copy(photoMarkers = loaded.photoMarkers + group(underDirections, photo("late", 3)))
    }
    waitForTag(photoMarkerTag(underDirections))
    val overlap = directions.intersect(bounds(photoMarkerTag(underDirections)))
    assertFalse("The new group must lie under Directions, got $overlap", overlap.isEmpty)

    tapThroughWindow(overlap.center)

    composeRule.runOnIdle {
      assertEquals(
          listOf(loaded.activityMarkers.first { it.id == ACTIVITY_ID }),
          directionsRequests,
      )
      assertNull(loaded.selectedPhotoCoordinate)
    }
  }

  // Members and the user's dot have no click handler, yet the annotation drawn in front still
  // takes a tap that lands on it. The pin gets the tap only if its priority draws it in front: with
  // the member and dot priorities above the pin's, these tests select nothing.
  @Test
  fun tapOnAPinOverAMemberSelectsThePin() {
    showCrowdedSpot()
    tripContentTags.forEach(::waitForTag)
    waitForTag(MEMBER_TAG)
    val overlap = bounds(TripMarkerTestTags.markerFor(ACTIVITY_ID)).intersect(bounds(MEMBER_TAG))
    assertFalse("The pin must cover the member, got $overlap", overlap.isEmpty)

    // Above the user's dot, which sits at the bottom of both.
    tapThroughWindow(Offset(overlap.center.x, overlap.top + overlap.height / 4))

    assertAPinIsSelected()
  }

  @Test
  fun tapOnAPinOverTheUsersDotSelectsThePin() {
    showCrowdedSpot()
    tripContentTags.forEach(::waitForTag)
    waitForTag(C.Tag.trip_map_my_location)
    val overlap =
        bounds(TripMarkerTestTags.markerFor(ACTIVITY_ID))
            .intersect(bounds(C.Tag.trip_map_my_location))
    assertFalse("The pin must cover the dot, got $overlap", overlap.isEmpty)

    tapThroughWindow(overlap.center)

    assertAPinIsSelected()
  }

  @Test
  fun usersDotIsDrawnInFrontOfTheMembers() {
    showCrowdedSpot()
    waitForTag(MEMBER_TAG)
    waitForTag(C.Tag.trip_map_my_location)

    // Neither marker is clickable, so a tap cannot tell which one is in front. Mapbox stacks the
    // annotation views in drawing order, the frontmost last.
    val order = composeRule.runOnIdle {
      composeRule.findMapView().descendants.filterIsInstance<ViewRootForTest>().toList()
    }
    assertTrue(
        "The dot must be drawn after the member",
        order.indexOfFirst { it.hosts(MEMBER_TAG) } <
            order.indexOfFirst { it.hosts(C.Tag.trip_map_my_location) },
    )
  }

  /**
   * Shows an activity pin and a photo group at [HERE], a suggestion pin and another photo group
   * about 1 m away, and a member and the user's own location at [HERE].
   */
  private fun showCrowdedSpot() {
    composeRule.setContent {
      RoamigoTheme {
        TripMapScreen(
            uiState = tripState.value,
            isSharing = myLocation.value != null,
            memberLocations = memberLocations.value,
            myLocation = myLocation.value,
            nowMillis = LOCATION_TEST_NOW_MILLIS,
            onRetry = {},
            onRetryActivities = {},
            onTurnOnSharing = {},
            onPauseSharing = {},
            // Selection is updated as TripMapViewModel updates it.
            onPhotoMarkerClick = { coordinate ->
              if (loaded.photoMarkers.any { it.coordinate == coordinate }) {
                tripState.value = loaded.copy(selectedPhotoCoordinate = coordinate)
              }
            },
            onPhotoViewerClose = { tripState.value = loaded.copy(selectedPhotoCoordinate = null) },
            onActivityMarkerClick = { id ->
              if (loaded.activityMarkers.any { it.id == id }) {
                tripState.value = loaded.copy(selectedActivityId = id)
              }
            },
            onActivityPopupDismiss = { tripState.value = loaded.copy(selectedActivityId = null) },
            onDirectionsClick = { directionsRequests += it },
        )
      }
    }
    composeRule.loadLocalMapStyle()
    awaitMapIdleAfter {
      tripState.value =
          lisbonTripMapState.copy(
              activityMarkers =
                  listOf(
                      pin(ACTIVITY_ID, "Museum", HERE, TripMarkerKind.ACTIVITY),
                      pin(SUGGESTION_ID, "Cafe", NEAR, TripMarkerKind.SUGGESTION),
                  ),
              activitiesLoadState = ActivitiesLoadState.LOADED,
              photoMarkers = listOf(group(HERE, photo("here", 1)), nearGroup()),
              photosLoadState = PhotosLoadState.LOADED,
          )
      memberLocations.value = listOf(here(MEMBER_ID))
      myLocation.value = here("user_1")
    }
  }

  /**
   * Runs [action] on the UI thread and waits for Mapbox to go idle after the resulting composition,
   * so that the annotations have been placed again with the change.
   *
   * A test tag appears or disappears as soon as Compose recomposes, before Mapbox places the
   * annotations, so it cannot tell whether that placement hides anything.
   */
  private fun awaitMapIdleAfter(action: () -> Unit) {
    val idleEvents = AtomicInteger()
    val subscription = composeRule.runOnIdle {
      composeRule
          .findMapView()
          .mapboxMap
          .subscribeMapIdle { idleEvents.incrementAndGet() }
          .also { action() }
    }
    try {
      // Waiting for idle applies the change and handles idle events already queued for frames
      // drawn before it, so only later events count. The repaint ensures one comes even if the map
      // was already idle.
      val idleEventsBefore = composeRule.runOnIdle {
        composeRule.findMapView().mapboxMap.triggerRepaint()
        idleEvents.get()
      }
      composeRule.waitUntil(
          conditionDescription = "Mapbox to go idle after the change",
          timeoutMillis = MAP_TEST_TIMEOUT_MILLIS,
      ) {
        idleEvents.get() > idleEventsBefore
      }
    } finally {
      composeRule.runOnUiThread { subscription.cancel() }
    }
  }

  private fun assertTripContentExists() {
    tripContentTags.forEach { tag -> assertTrue("$tag is hidden", exists(tag)) }
  }

  /**
   * Taps [point], in window coordinates, as a finger would, through the activity's window once it
   * has focus.
   */
  private fun tapThroughWindow(point: Offset) {
    // The tap goes to the focused window, which a system dialog can take from the activity.
    composeRule.waitUntil(timeoutMillis = MAP_TEST_TIMEOUT_MILLIS) {
      composeRule.runOnUiThread<Boolean> { composeRule.activity.hasWindowFocus() }
    }
    val origin = composeRule.runOnIdle {
      IntArray(2).also(composeRule.activity.window.decorView::getLocationOnScreen)
    }
    val x = point.x + origin[0]
    val y = point.y + origin[1]
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val downTime = SystemClock.uptimeMillis()
    listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
      val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
      try {
        instrumentation.sendPointerSync(event)
      } finally {
        event.recycle()
      }
    }
    composeRule.waitForIdle()
  }

  private fun assertAPinIsSelected() {
    composeRule.runOnIdle {
      assertTrue(
          "A pin must take the tap, got ${loaded.selectedActivityId}",
          loaded.selectedActivityId in setOf(ACTIVITY_ID, SUGGESTION_ID),
      )
    }
  }

  private fun ViewRootForTest.hosts(tag: String) =
      semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).any {
        it.config.getOrNull(SemanticsProperties.TestTag) == tag
      }

  /** The coordinate shown at [point], in window coordinates. */
  private fun coordinateAt(point: Offset): MapCoordinate = composeRule.runOnIdle {
    val mapView = composeRule.findMapView()
    val mapOrigin = IntArray(2).also(mapView::getLocationInWindow)
    val coordinate =
        mapView.mapboxMap.coordinateForPixel(
            ScreenCoordinate(
                (point.x - mapOrigin[0]).toDouble(),
                (point.y - mapOrigin[1]).toDouble(),
            )
        )
    MapCoordinate(coordinate.latitude(), coordinate.longitude())
  }

  /** Taps the map near its left edge, away from the centered markers and the popup. */
  private fun tapEmptyMap() {
    composeRule.onNodeWithTag(C.Tag.trip_map_map).performTouchInput {
      click(Offset(width * 0.08f, height * 0.85f))
    }
  }

  private fun waitForTag(tag: String) {
    composeRule.waitUntil(timeoutMillis = MAP_TEST_TIMEOUT_MILLIS) { exists(tag) }
  }

  private fun exists(tag: String) =
      composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

  private fun bounds(tag: String): Rect =
      composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow

  private fun pin(id: String, title: String, coordinate: MapCoordinate, kind: TripMarkerKind) =
      TripMarkerUiState(
          id = id,
          tripId = lisbonTripMapState.trip.uid,
          title = title,
          locationName = title,
          latitude = coordinate.latitude,
          longitude = coordinate.longitude,
          kind = kind,
      )

  private fun here(userId: String) =
      MemberLocation(userId, HERE.latitude, HERE.longitude, LOCATION_TEST_NOW_MILLIS)

  private fun nearGroup() = group(NEAR, photo("near", 1))

  private fun group(coordinate: MapCoordinate, vararg photos: TripPhoto) =
      PhotoMarkerUiState(coordinate, photos.toList())

  private fun photo(id: String, takenAtMillis: Long) =
      TripPhoto(
          id,
          "alex",
          takenAtMillis,
          PhotoCoordinates(LISBON_LATITUDE, LISBON_LONGITUDE),
          byteArrayOf(1, 2, 3),
      )

  private companion object {
    const val ACTIVITY_ID = "activity_museum"
    const val SUGGESTION_ID = "suggestion_cafe"
    const val MEMBER_ID = "alex"
    const val MEMBER_TAG = C.Tag.trip_map_member_marker_prefix + MEMBER_ID
    val HERE = MapCoordinate(LISBON_LATITUDE, LISBON_LONGITUDE)
    // About 1 m north: the same spot on screen at the trip's zoom.
    val NEAR = MapCoordinate(LISBON_LATITUDE + 0.00001, LISBON_LONGITUDE)
  }
}
