// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.map

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.mapbox.maps.CameraOptions
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.theme.Spacing
import kotlin.math.abs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Checks on the real Mapbox map that the banners over the top of the Trip Map never cover its
 * compass or scale bar, and that the compass can still be tapped, whether the user shares their
 * location or not (#184).
 *
 * Every banner is shown, sharing chip, offline banner and photos status, so that the stack is as
 * tall as it gets, and the map is rotated so that Mapbox shows its compass.
 *
 * Short maps, as in landscape on a phone, check that the ornaments never reach the Mapbox logo,
 * which must stay visible: they are left out when there is no room for them under the banners.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class TripMapOrnamentsTest {
  // Mapbox annotation cleanup must run immediately on the UI lifecycle thread.
  @get:Rule
  val composeRule =
      createAndroidComposeRule<ComponentActivity>(effectContext = UnconfinedTestDispatcher())

  private val trip =
      Trip(
          uid = "ornaments-trip",
          name = "Lisbon",
          description = null,
          destinations = listOf(TripLocation(38.7223, -9.1393, "Lisbon")),
          startDate = Timestamp(0, 0),
          endDate = Timestamp(0, 0),
          flexibleDates = false,
          travelMode = TravelMode.GROUP,
          travelerCount = 1,
          ownerId = "member",
          memberIds = listOf("member"),
          status = TripStatus.PLANNED,
          createdAt = Timestamp(0, 0),
      )
  // Photos are still loading, so their status pill is shown under the other banners.
  private val loadedState =
      TripMapUiState.Loaded(
          trip = trip,
          viewport = TripMapViewport.Centered(38.7223, -9.1393),
          members = emptyMap(),
          activitiesLoadState = ActivitiesLoadState.LOADED,
          photosLoadState = PhotosLoadState.LOADING,
      )
  private val uiState = mutableStateOf<TripMapUiState>(TripMapUiState.Loading)
  private val isSharing = mutableStateOf(false)
  private var turnOnRequests = 0
  private var pauseRequests = 0

  @Test
  fun sharingOff_compassAndScaleBarStayClearOfTheBannersAndTheCompassResetsTheBearing() {
    setScreen(sharing = false)

    assertOrnamentsClearOfTheBanners()
    assertCompassResetsTheBearing()
    assertSharingButtonCalls(expectedTurnOn = 1, expectedPause = 0)
  }

  @Test
  fun sharingOn_compassAndScaleBarStayClearOfTheBannersAndTheCompassResetsTheBearing() {
    setScreen(sharing = true)

    assertOrnamentsClearOfTheBanners()
    assertCompassResetsTheBearing()
    assertSharingButtonCalls(expectedTurnOn = 0, expectedPause = 1)
  }

  @Test
  fun largeFontScale_compassAndScaleBarStayClearOfTheTallerBanners() {
    setScreen(sharing = false, fontScale = LARGE_FONT_SCALE)

    assertOrnamentsClearOfTheBanners()
    assertCompassResetsTheBearing()
  }

  @Test
  fun shortMap_ornamentsStayAboveTheLogoAndClearOfTheBanners() {
    setScreen(sharing = false, isOffline = false, screenHeight = FITTING_SCREEN_HEIGHT)
    val banners = listOf(C.Tag.trip_map_sharing_banner, C.Tag.trip_map_photos_loading)

    assertOrnamentsPlacedUnder(banners)
    assertLogoUncovered(banners)
    listOf(C.Tag.trip_map_compass, C.Tag.trip_map_scale_bar).forEach { ornament ->
      (banners + C.Tag.trip_map_logo).forEach { assertDoNotIntersect(ornament, it) }
    }
    assertCompassResetsTheBearing()
  }

  /**
   * Before the ornaments were left out, the scale bar was pushed below the banners onto the Mapbox
   * logo in a map this short, as in landscape on a phone.
   */
  @Test
  fun mapTooShortForTheOrnaments_leavesThemOutAndKeepsTheLogo() {
    setScreen(
        sharing = false,
        isOffline = false,
        screenHeight = TOO_SHORT_SCREEN_HEIGHT,
        expectCompass = false,
    )
    val banners = listOf(C.Tag.trip_map_sharing_banner, C.Tag.trip_map_photos_loading)

    assertTrue(bearingDistanceToNorth() > 1.0)
    composeRule.onNodeWithTag(C.Tag.trip_map_compass).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.trip_map_scale_bar).assertDoesNotExist()
    assertLogoUncovered(banners)
  }

  private fun setScreen(
      sharing: Boolean,
      fontScale: Float = 1f,
      isOffline: Boolean = true,
      screenHeight: Dp? = null,
      expectCompass: Boolean = true,
  ) {
    isSharing.value = sharing
    composeRule.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
        RoamigoTheme {
          TripMapScreen(
              modifier = screenHeight?.let { Modifier.height(it) } ?: Modifier,
              uiState = uiState.value,
              isSharing = isSharing.value,
              isOffline = isOffline,
              onRetry = {},
              onRetryActivities = {},
              onTurnOnSharing = { turnOnRequests++ },
              onPauseSharing = { pauseRequests++ },
          )
        }
      }
    }
    composeRule.loadLocalMapStyle()
    composeRule.runOnIdle { uiState.value = loadedState }
    composeRule.waitUntil(MAP_TEST_TIMEOUT_MILLIS) {
      abs(composeRule.runOnIdle { camera().zoom } - SINGLE_POINT_ZOOM) < CAMERA_TOLERANCE
    }
    // Mapbox hides the compass while the map faces north.
    composeRule.runOnIdle {
      composeRule
          .findMapView()
          .mapboxMap
          .setCamera(CameraOptions.Builder().bearing(ROTATED_BEARING).build())
    }
    if (expectCompass) {
      composeRule.waitUntil(MAP_TEST_TIMEOUT_MILLIS) {
        composeRule.onAllNodesWithTag(C.Tag.trip_map_compass).fetchSemanticsNodes().isNotEmpty()
      }
    }
    composeRule.waitForIdle()
  }

  /** The logo stays in the map's bottom start corner, clear of the banners. */
  private fun assertLogoUncovered(banners: List<String>) {
    val map = bounds(C.Tag.trip_map_map)
    val logo = bounds(C.Tag.trip_map_logo)
    composeRule.onNodeWithTag(C.Tag.trip_map_logo).assertIsDisplayed()
    assertTrue("The logo at $logo lies outside the map at $map", map.contains(logo))
    banners.forEach { assertDoNotIntersect(C.Tag.trip_map_logo, it) }
  }

  private fun assertOrnamentsClearOfTheBanners() {
    val banners =
        listOf(
            C.Tag.trip_map_sharing_banner,
            C.Tag.trip_map_offline,
            C.Tag.trip_map_photos_loading,
        )
    val ornaments = listOf(C.Tag.trip_map_compass, C.Tag.trip_map_scale_bar)
    (banners + ornaments + C.Tag.trip_map_map).forEach {
      composeRule.onNodeWithTag(it).assertIsDisplayed()
    }

    ornaments.forEach { ornament ->
      banners.forEach { banner -> assertDoNotIntersect(ornament, banner) }
    }
    assertDoNotIntersect(C.Tag.trip_map_compass, C.Tag.trip_map_scale_bar)
    assertOrnamentsPlacedUnder(banners)
  }

  /**
   * The no-overlap checks above would still pass if the ornaments drifted further down, for
   * instance if the banners' height were measured with their padding, so their exact place is
   * checked too: [Spacing.medium] below the lowest banner and from their side of the map.
   */
  private fun assertOrnamentsPlacedUnder(banners: List<String>) {
    val map = bounds(C.Tag.trip_map_map)
    val bannersBottom = banners.maxOf { bounds(it).bottom }
    val compass = bounds(C.Tag.trip_map_compass)
    val scaleBar = bounds(C.Tag.trip_map_scale_bar)

    assertGap(
        "Gap between the lowest banner's bottom $bannersBottom and the compass at $compass",
        compass.top - bannersBottom,
    )
    assertGap(
        "Gap between the lowest banner's bottom $bannersBottom and the scale bar at $scaleBar",
        scaleBar.top - bannersBottom,
    )
    assertGap(
        "Gap between the map's start edge at $map and the scale bar at $scaleBar",
        scaleBar.left - map.left,
    )
    assertGap(
        "Gap between the compass at $compass and the map's end edge at $map",
        map.right - compass.right,
    )
    listOf(C.Tag.trip_map_compass to compass, C.Tag.trip_map_scale_bar to scaleBar).forEach {
        (tag, ornament) ->
      assertTrue("$tag at $ornament lies outside the map at $map", map.contains(ornament))
    }
  }

  private fun assertGap(description: String, actual: Dp) {
    assertEquals(
        "$description is $actual, expected ${Spacing.medium}",
        Spacing.medium.value,
        actual.value,
        PIXEL_ROUNDING_TOLERANCE.value,
    )
  }

  private fun assertCompassResetsTheBearing() {
    assertTrue(bearingDistanceToNorth() > 1.0)

    // The compass reacts to raw taps rather than to a click semantics action.
    composeRule.onNodeWithTag(C.Tag.trip_map_compass).performTouchInput { click() }

    composeRule.waitUntil(MAP_TEST_TIMEOUT_MILLIS) { bearingDistanceToNorth() < BEARING_TOLERANCE }
  }

  private fun assertSharingButtonCalls(expectedTurnOn: Int, expectedPause: Int) {
    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_button).assertIsDisplayed().performClick()
    composeRule.runOnIdle {
      assertEquals(expectedTurnOn, turnOnRequests)
      assertEquals(expectedPause, pauseRequests)
    }
  }

  private fun assertDoNotIntersect(firstTag: String, secondTag: String) {
    val first = bounds(firstTag)
    val second = bounds(secondTag)
    assertTrue(
        "$firstTag at $first overlaps $secondTag at $second",
        !first.intersects(second),
    )
  }

  private fun bounds(tag: String): DpRect =
      composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

  private fun DpRect.intersects(other: DpRect): Boolean =
      left < other.right && other.left < right && top < other.bottom && other.top < bottom

  private fun DpRect.contains(other: DpRect): Boolean =
      left <= other.left && top <= other.top && other.right <= right && other.bottom <= bottom

  private fun camera() = composeRule.findMapView().mapboxMap.cameraState

  private fun bearingDistanceToNorth(): Double {
    val bearing = composeRule.runOnIdle { camera().bearing }.mod(360.0)
    return minOf(bearing, 360.0 - bearing)
  }

  private companion object {
    const val CAMERA_TOLERANCE = 0.00001
    const val ROTATED_BEARING = 45.0
    const val BEARING_TOLERANCE = 0.5
    const val LARGE_FONT_SCALE = 2f
    // Heights of the whole screen, sharing button included, chosen so that the map is about as
    // tall as in landscape on a medium phone (TOO_SHORT) or a little taller (FITTING).
    val TOO_SHORT_SCREEN_HEIGHT = 230.dp
    val FITTING_SCREEN_HEIGHT = 300.dp
    // Paddings are rounded to whole pixels, so a measured gap may differ slightly from its dp
    // value.
    val PIXEL_ROUNDING_TOLERANCE = 1.dp
  }
}
