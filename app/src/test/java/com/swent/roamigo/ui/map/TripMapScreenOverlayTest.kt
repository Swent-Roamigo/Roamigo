// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.map

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.Timestamp
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * JVM tests for the parts of [TripMapScreen] drawn around the map: status overlays, banners,
 * sharing controls and the location error snackbar.
 *
 * Mapbox cannot render under Robolectric, so the screen is shown in inspection mode, where Mapbox
 * draws a static placeholder as in Android Studio previews. The Mapbox map itself is covered by the
 * instrumented tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TripMapScreenOverlayTest {
  @get:Rule val composeRule = createComposeRule()

  private val context = ApplicationProvider.getApplicationContext<Context>()

  private val uiState = mutableStateOf<TripMapUiState>(TripMapUiState.Loading)
  private val isSharing = mutableStateOf(false)
  private val isStartingSharing = mutableStateOf(false)
  private var turnOnSharingRequests = 0
  private var pauseSharingRequests = 0
  private val locationErrorMessage = mutableStateOf<Int?>(null)
  private val locationErrorActionLabel = mutableStateOf<Int?>(null)
  private var onLocationErrorAction: () -> Unit = {}
  private val isOffline = mutableStateOf(false)
  private val fontScale = mutableStateOf(1f)
  private lateinit var cameraState: TripMapCameraState
  private val loadedState =
      TripMapUiState.Loaded(
          trip =
              Trip(
                  uid = "trip",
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
              ),
          viewport = TripMapViewport.Centered(38.7223, -9.1393),
          members = emptyMap(),
          activitiesLoadState = ActivitiesLoadState.LOADED,
      )
  private val updatedState =
      loadedState.copy(
          viewport =
              tripMapViewportOf(
                  listOf(MapCoordinate(38.7223, -9.1393), MapCoordinate(51.5074, -0.1278))
              )
      )

  @Test
  fun readOnlyMapShowsTheLoadingOverlayAndOfflineBannerWithoutSharingControls() {
    setContent(TripMapUiState.Loading, readOnly = true, isOffline = true)

    composeRule.onNodeWithTag(C.Tag.trip_map_loading).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_map_offline).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_map_map).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_banner).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_button).assertDoesNotExist()
  }

  @Test
  fun readOnlyErrorMapShowsTheErrorAndRetryInvokesTheCallback() {
    var retryRequests = 0
    setContent(TripMapUiState.Error("failure"), readOnly = true, onRetry = { retryRequests++ })

    composeRule.onNodeWithTag(C.Tag.trip_map_error).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_button).assertDoesNotExist()

    composeRule.onNodeWithTag(C.Tag.trip_map_retry).performClick()

    composeRule.runOnIdle { assertEquals(1, retryRequests) }
  }

  @Test
  fun showAllLocationsRequiresAGestureAndSubsequentViewportUpdate() {
    setContent(loadedState)
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertDoesNotExist()

    composeRule.runOnIdle { uiState.value = updatedState }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertDoesNotExist()
    composeRule.runOnIdle { cameraState.onCameraGesture(updatedState.viewport) }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertDoesNotExist()

    composeRule.runOnIdle { uiState.value = loadedState }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertIsDisplayed()
    composeRule
        .onNodeWithText(context.getString(R.string.trip_map_show_all_locations))
        .performClick()

    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertDoesNotExist()
    composeRule.runOnIdle { uiState.value = updatedState }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertDoesNotExist()
  }

  @Test
  fun pendingViewportSurvivesFurtherGesturesFailuresAndRetries() {
    setContent(loadedState, readOnly = true)
    composeRule.runOnIdle {
      cameraState.onCameraGesture(loadedState.viewport)
      uiState.value = updatedState
    }
    composeRule.runOnIdle {
      cameraState.onCameraGesture(updatedState.viewport)
      uiState.value = updatedState.copy(activitiesLoadState = ActivitiesLoadState.ERROR)
    }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_map_retry_activities).assertIsDisplayed()
    composeRule.runOnIdle {
      uiState.value = updatedState.copy(activitiesLoadState = ActivitiesLoadState.LOADING)
    }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertIsDisplayed()
    composeRule.runOnIdle { uiState.value = TripMapUiState.Loading }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertDoesNotExist()
    composeRule.runOnIdle { uiState.value = updatedState }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertIsDisplayed()
  }

  @Test
  fun showAllLocationsRequiresCoordinatesAndHidesWhenTheViewportReturnsToItsOriginalBounds() {
    val emptyState = loadedState.copy(viewport = TripMapViewport.None)
    setContent(emptyState)
    composeRule.runOnIdle { cameraState.onCameraGesture(TripMapViewport.None) }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertDoesNotExist()

    composeRule.runOnIdle { uiState.value = loadedState }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertIsDisplayed()
    composeRule.runOnIdle { uiState.value = emptyState }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertDoesNotExist()
  }

  @Test
  fun pendingViewportRemainsAvailableAfterSavedStateRestoration() {
    val restorationTester = StateRestorationTester(composeRule)
    uiState.value = loadedState
    restorationTester.setContent { Screen() }
    composeRule.runOnIdle {
      cameraState.onCameraGesture(loadedState.viewport)
      uiState.value = updatedState
    }
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertIsDisplayed()

    restorationTester.emulateSavedInstanceStateRestore()

    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_map_show_all_locations).assertDoesNotExist()
  }

  /**
   * Regression test for the banner stack: it grows and shrinks back, and no banners overlap. It
   * reads the banners' on-screen bounds, not the `bannersHeight` that [TripMapScreen] measures, so
   * it would also pass on main. The ornament placement is covered by `TripMapOrnamentPaddingTest`
   * (the spacing rule) and `TripMapOrnamentsTest` (the real Mapbox map).
   */
  @Test
  fun bannerStackGrowsWhenTheOfflineBannerAppearsAndShrinksBackWhenItGoes() {
    setContent(loadedState)
    val onlineHeight = bannerStackHeight()

    composeRule.runOnIdle { isOffline.value = true }
    val offlineBannerHeight =
        composeRule.onNodeWithTag(C.Tag.trip_map_offline).getUnclippedBoundsInRoot().let {
          it.bottom - it.top
        }
    val offlineHeight = bannerStackHeight()

    assertTrue(
        "The banners are $offlineHeight high offline, expected more than $onlineHeight plus " +
            "the $offlineBannerHeight of the offline banner",
        offlineHeight >= onlineHeight + offlineBannerHeight,
    )
    assertBannersDoNotOverlap()

    composeRule.runOnIdle { isOffline.value = false }
    composeRule.onNodeWithTag(C.Tag.trip_map_offline).assertDoesNotExist()
    assertEquals(onlineHeight, bannerStackHeight())
  }

  /**
   * Same banner stack regression test with a large font scale, which only Robolectric's native
   * graphics apply to text. It also reads the banners' bounds, not `bannersHeight`, so it would
   * pass on main too; `TripMapOrnamentPaddingTest` and `TripMapOrnamentsTest` cover the ornaments.
   */
  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun bannerStackGrowsWithALargeFontScaleAndShrinksBackWithTheDefaultOne() {
    setContent(loadedState, isOffline = true)
    val defaultHeight = bannerStackHeight()

    composeRule.runOnIdle { fontScale.value = LARGE_FONT_SCALE }
    val largeHeight = bannerStackHeight()

    assertTrue(
        "The banners are $largeHeight high with a large font, expected more than $defaultHeight",
        largeHeight > defaultHeight,
    )
    assertBannersDoNotOverlap()

    composeRule.runOnIdle { fontScale.value = 1f }
    assertEquals(defaultHeight, bannerStackHeight())
  }

  @Test
  fun sharingChipAndButtonFollowTheSharingStateAndCallTheirCallbacks() {
    setContent(loadedState, isOffline = true)
    val offTitle = context.getString(R.string.trip_map_sharing_off_title)
    val onTitle = context.getString(R.string.trip_map_sharing_on_title)

    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_banner).assertIsDisplayed()
    composeRule.onNodeWithText(offTitle).assertIsDisplayed()
    composeRule
        .onNodeWithTag(C.Tag.trip_map_sharing_button)
        .assertTextEquals(context.getString(R.string.trip_map_turn_on_sharing))
        .performClick()
    composeRule.runOnIdle {
      assertEquals(1, turnOnSharingRequests)
      assertEquals(0, pauseSharingRequests)
      isSharing.value = true
    }

    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_banner).assertIsDisplayed()
    composeRule.onNodeWithText(onTitle).assertIsDisplayed()
    composeRule.onNodeWithText(offTitle).assertDoesNotExist()
    composeRule
        .onNodeWithTag(C.Tag.trip_map_sharing_button)
        .assertTextEquals(context.getString(R.string.trip_map_pause_sharing))
        .performClick()
    composeRule.runOnIdle {
      assertEquals(1, turnOnSharingRequests)
      assertEquals(1, pauseSharingRequests)
    }
    assertBannersDoNotOverlap()
  }

  @Test
  fun tappingTheLocationOffChipTurnsOnSharing() {
    setContent(loadedState)
    val chip = composeRule.onNodeWithTag(C.Tag.trip_map_sharing_banner)
    chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    chip.assert(hasClickLabel(R.string.trip_map_sharing_chip_turn_on))

    chip.performClick()

    composeRule.runOnIdle {
      assertEquals(1, turnOnSharingRequests)
      assertEquals(0, pauseSharingRequests)
    }
  }

  @Test
  fun tappingTheSharingLocationChipPausesSharing() {
    isSharing.value = true
    setContent(loadedState)
    val chip = composeRule.onNodeWithTag(C.Tag.trip_map_sharing_banner)
    chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    chip.assert(hasClickLabel(R.string.trip_map_sharing_chip_pause))

    chip.performClick()

    composeRule.runOnIdle {
      assertEquals(1, pauseSharingRequests)
      assertEquals(0, turnOnSharingRequests)
    }
  }

  @Test
  fun sharingChipIsDisabledWhileSharingIsStarting() {
    isStartingSharing.value = true
    setContent(loadedState)

    composeRule
        .onNodeWithTag(C.Tag.trip_map_sharing_banner)
        .assertIsNotEnabled()
        .assertHasNoClickAction()
        // Merged with its title, so TalkBack reads the state and "disabled" together.
        .assertTextEquals(context.getString(R.string.trip_map_sharing_starting_title))
  }

  @Test
  fun newLocationErrorReplacesTheShownOne() {
    setContent(TripMapUiState.Loading)
    showError(R.string.trip_map_error_sharing_failed)
    assertSnackbarShows(R.string.trip_map_error_sharing_failed)

    showError(R.string.trip_map_error_locations_unavailable)

    assertSnackbarShows(R.string.trip_map_error_locations_unavailable)
    assertNoSnackbarText(R.string.trip_map_error_sharing_failed)
  }

  @Test
  fun locationErrorActionInvokesTheCallback() {
    var actions = 0
    locationErrorActionLabel.value = R.string.trip_map_turn_on_location
    onLocationErrorAction = { actions++ }
    setContent(TripMapUiState.Loading)
    showError(R.string.trip_map_error_location_disabled)
    assertSnackbarShows(R.string.trip_map_error_location_disabled)

    composeRule.onNodeWithText(context.getString(R.string.trip_map_turn_on_location)).performClick()

    composeRule.runOnIdle { assertEquals(1, actions) }
    assertNoSnackbarText(R.string.trip_map_error_location_disabled)
  }

  @Test
  fun locationErrorWithoutActionShowsNoActionButton() {
    setContent(TripMapUiState.Loading)
    showError(R.string.trip_map_error_sharing_failed)

    assertSnackbarShows(R.string.trip_map_error_sharing_failed)
    assertNoSnackbarText(R.string.trip_map_turn_on_location)
  }

  @Test
  fun dismissedLocationErrorIsNotShownAgainWhileItStays() {
    setContent(TripMapUiState.Loading)
    showError(R.string.trip_map_error_sharing_failed)
    dismissSnackbar()
    assertNoSnackbarText(R.string.trip_map_error_sharing_failed)

    // The screen recomposes with the same error, e.g. when sharing changes.
    composeRule.runOnIdle { isSharing.value = true }
    showError(R.string.trip_map_error_sharing_failed)

    assertNoSnackbarText(R.string.trip_map_error_sharing_failed)
  }

  @Test
  fun clearedLocationErrorIsShownAgainWhenItComesBack() {
    setContent(TripMapUiState.Loading)
    showError(R.string.trip_map_error_sharing_failed)
    dismissSnackbar()

    // Cleared after its dismissal, so no snackbar is left to dismiss.
    showError(null)
    showError(R.string.trip_map_error_sharing_failed)
    assertSnackbarShows(R.string.trip_map_error_sharing_failed)

    // Cleared while shown, so its snackbar is dismissed.
    showError(null)
    assertNoSnackbarText(R.string.trip_map_error_sharing_failed)
    showError(R.string.trip_map_error_sharing_failed)
    assertSnackbarShows(R.string.trip_map_error_sharing_failed)
  }

  @Test
  fun locationErrorAlreadyShownIsNotShownAgainAfterRestoration() {
    val restorationTester = StateRestorationTester(composeRule)
    locationErrorMessage.value = R.string.trip_map_error_sharing_failed
    restorationTester.setContent { Screen() }
    assertSnackbarShows(R.string.trip_map_error_sharing_failed)
    dismissSnackbar()

    restorationTester.emulateSavedInstanceStateRestore()

    assertNoSnackbarText(R.string.trip_map_error_sharing_failed)
  }

  private fun setContent(
      initialState: TripMapUiState,
      readOnly: Boolean = false,
      isOffline: Boolean = false,
      onRetry: () -> Unit = {},
  ) {
    uiState.value = initialState
    this.isOffline.value = isOffline
    composeRule.setContent { Screen(readOnly = readOnly, onRetry = onRetry) }
  }

  @Composable
  private fun Screen(readOnly: Boolean = false, onRetry: () -> Unit = {}) {
    val rememberedCameraState = rememberTripMapCameraState()
    SideEffect { cameraState = rememberedCameraState }
    val density = LocalDensity.current
    RoamigoTheme {
      CompositionLocalProvider(
          LocalInspectionMode provides true,
          LocalDensity provides Density(density.density, fontScale.value),
      ) {
        TripMapScreen(
            uiState = uiState.value,
            isSharing = isSharing.value,
            isStartingSharing = isStartingSharing.value,
            onRetry = onRetry,
            onRetryActivities = {},
            onTurnOnSharing = { turnOnSharingRequests++ },
            onPauseSharing = { pauseSharingRequests++ },
            readOnly = readOnly,
            locationErrorMessage = locationErrorMessage.value,
            locationErrorActionLabel = locationErrorActionLabel.value,
            onLocationErrorAction = onLocationErrorAction,
            isOffline = isOffline.value,
            cameraState = rememberedCameraState,
        )
      }
    }
  }

  /** Tags of the banners stacked over the top of the map, in their order from the top. */
  private val bannerTags =
      listOf(
          C.Tag.trip_map_sharing_banner,
          C.Tag.trip_map_offline,
          C.Tag.trip_map_photos_loading,
          C.Tag.trip_map_photos_error,
          C.Tag.trip_map_photos_empty,
      )

  /**
   * Distance from the top of the first banner shown to the bottom of the last one, which the
   * compass and scale bar are placed below.
   */
  private fun bannerStackHeight(): Dp {
    val bounds = shownBannerBounds()
    return bounds.maxOf { it.bottom } - bounds.minOf { it.top }
  }

  private fun assertBannersDoNotOverlap() {
    shownBannerBounds().zipWithNext().forEach { (upper, lower) ->
      assertTrue(
          "A banner ending at ${upper.bottom} overlaps the next one starting at ${lower.top}",
          upper.bottom <= lower.top,
      )
    }
  }

  private fun shownBannerBounds() =
      bannerTags
          .filter { composeRule.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }
          .map { composeRule.onNodeWithTag(it).getUnclippedBoundsInRoot() }
          .also { assertTrue("No banner is shown", it.isNotEmpty()) }

  private fun hasClickLabel(@StringRes label: Int): SemanticsMatcher {
    val expected = context.getString(label)
    return SemanticsMatcher("has click label '$expected'") {
      it.config.getOrNull(SemanticsActions.OnClick)?.label == expected
    }
  }

  private fun showError(@StringRes message: Int?) {
    composeRule.runOnIdle { locationErrorMessage.value = message }
  }

  /** Closes the snackbar through its dismiss action, as the user would. */
  private fun dismissSnackbar() {
    composeRule.onNodeWithContentDescription(DISMISS_DESCRIPTION).performClick()
  }

  private fun assertSnackbarShows(@StringRes message: Int) {
    composeRule.onNodeWithText(context.getString(message)).assertIsDisplayed()
  }

  private fun assertNoSnackbarText(@StringRes message: Int) {
    composeRule.onNodeWithText(context.getString(message)).assertDoesNotExist()
  }

  private companion object {
    // Label of the snackbar's dismiss action, from Material 3.
    const val DISMISS_DESCRIPTION = "Dismiss"
    const val LARGE_FONT_SCALE = 2f
  }
}
