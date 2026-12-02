// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.swent.roamigo.ui.theme.Spacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Places the Mapbox compass and scale bar of the Trip Map relative to the banners over it, and
 * leaves them out when they would reach the Mapbox logo or the bottom actions.
 */
class TripMapOrnamentPaddingTest {

  @Test
  fun withoutBanners_ornamentsSitAMediumSpacingFromTheTopOfTheMap() {
    assertEquals(Spacing.medium, tripMapOrnamentPadding(0.dp).calculateTopPadding())
  }

  @Test
  fun withBanners_ornamentsSitAMediumSpacingBelowTheLastBanner() {
    val bannersHeight = 56.dp
    // The banners themselves start a medium spacing below the top of the map.
    val bannersBottom = Spacing.medium + bannersHeight

    assertEquals(
        bannersBottom + Spacing.medium,
        tripMapOrnamentPadding(bannersHeight).calculateTopPadding(),
    )
  }

  @Test
  fun tallerBanners_pushTheOrnamentsDownByTheSameAmount() {
    val shortTop = tripMapOrnamentPadding(40.dp).calculateTopPadding()
    val tallTop = tripMapOrnamentPadding(120.dp).calculateTopPadding()

    assertEquals(80.dp, tallTop - shortTop)
  }

  @Test
  fun ornamentsKeepAMediumSpacingFromTheSidesAndNoneFromTheBottom() {
    listOf(0.dp, 56.dp).forEach { bannersHeight ->
      val padding = tripMapOrnamentPadding(bannersHeight)
      LayoutDirection.entries.forEach { direction ->
        assertSides(Spacing.medium, padding, direction)
      }
      assertEquals(0.dp, padding.calculateBottomPadding())
    }
  }

  private fun assertSides(expected: Dp, padding: PaddingValues, direction: LayoutDirection) {
    assertEquals(expected, padding.calculateLeftPadding(direction))
    assertEquals(expected, padding.calculateRightPadding(direction))
  }

  @Test
  fun ornamentEndingAMediumSpacingAboveTheLogo_fits() {
    // The boundary case: the ornament's bottom plus the spacing reaches the logo's top exactly.
    val mapHeight = ornamentBottom + Spacing.medium + LOGO_AREA_HEIGHT

    assertTrue(fits(mapHeight = mapHeight))
  }

  @Test
  fun ornamentEndingLessThanAMediumSpacingAboveTheLogo_doesNotFit() {
    val mapHeight = ornamentBottom + Spacing.medium + LOGO_AREA_HEIGHT - 1.dp

    assertFalse(fits(mapHeight = mapHeight))
  }

  @Test
  fun bottomActionsTallerThanTheLogo_leaveLessRoom() {
    val mapHeight = ornamentBottom + Spacing.medium + LOGO_AREA_HEIGHT

    assertFalse(fits(mapHeight = mapHeight, bottomActionsHeight = LOGO_AREA_HEIGHT + 1.dp))
    assertTrue(fits(mapHeight = mapHeight + 1.dp, bottomActionsHeight = LOGO_AREA_HEIGHT + 1.dp))
  }

  @Test
  fun bannersTallerThanTheMap_leaveNoRoom() {
    // Measured in landscape on a 640x360 dp phone: the map is 47 dp tall and the sharing chip
    // alone takes 47 dp, with its padding.
    val padding = tripMapOrnamentPadding(bannersHeight = 35.dp)

    assertFalse(
        tripMapOrnamentFits(
            padding = padding,
            ornamentHeight = SCALE_BAR_HEIGHT,
            mapHeight = 47.dp,
            logoAreaHeight = LOGO_AREA_HEIGHT,
            bottomActionsHeight = 0.dp,
        )
    )
  }

  @Test
  fun unmeasuredMap_leavesNoRoom() {
    assertFalse(fits(mapHeight = 0.dp))
  }

  private val ornamentBottom =
      tripMapOrnamentPadding(BANNERS_HEIGHT).calculateTopPadding() + SCALE_BAR_HEIGHT

  private fun fits(mapHeight: Dp, bottomActionsHeight: Dp = 0.dp): Boolean =
      tripMapOrnamentFits(
          padding = tripMapOrnamentPadding(BANNERS_HEIGHT),
          ornamentHeight = SCALE_BAR_HEIGHT,
          mapHeight = mapHeight,
          logoAreaHeight = LOGO_AREA_HEIGHT,
          bottomActionsHeight = bottomActionsHeight,
      )

  private companion object {
    val BANNERS_HEIGHT = 48.dp
    // Sizes measured on the emulator at font scale 1: Mapbox's logo is 21 dp tall with 4 dp of
    // padding, and its scale bar 22 dp.
    val LOGO_AREA_HEIGHT = 25.dp
    val SCALE_BAR_HEIGHT = 22.dp
  }
}
