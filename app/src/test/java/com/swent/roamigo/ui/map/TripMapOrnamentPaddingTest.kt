// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.swent.roamigo.ui.theme.Spacing
import org.junit.Assert.assertEquals
import org.junit.Test

/** Places the Mapbox compass and scale bar of the Trip Map relative to the banners over it. */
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
}
