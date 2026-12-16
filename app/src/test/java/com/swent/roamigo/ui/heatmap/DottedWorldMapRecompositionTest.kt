// AI assistance was used for implementation support.
package com.swent.roamigo.ui.heatmap

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.R
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Checks the drawn dot colours, not only [colorForVisits], when the visit counts change. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w800dp-h1600dp")
class DottedWorldMapRecompositionTest {

  @get:Rule val composeRule = createComposeRule()

  private val context = RuntimeEnvironment.getApplication()

  private val dots =
      context.assets.open("world_dots.csv").bufferedReader().use { reader ->
        parseWorldDots(reader.lineSequence())
      }

  @Test
  fun recoloursCountriesWhenAnotherCountryBecomesTheMostVisited() {
    var visitCounts by mutableStateOf(mapOf("BR" to 2, "AU" to 1))
    composeRule.setContent { DottedWorldMap(visitCounts = visitCounts) }

    // The dots load from the asset off the main thread, so wait for the first drawing.
    composeRule.waitUntil(timeoutMillis = 10_000) { dotColor("BR") == HeatmapDark }
    assertEquals(HeatmapMedium, dotColor("AU"))

    visitCounts = mapOf("BR" to 2, "AU" to 4)
    composeRule.waitForIdle()

    assertEquals(HeatmapDark, dotColor("AU"))
    assertEquals(HeatmapMedium, dotColor("BR"))
  }

  /**
   * The colour at the centre of [countryCode]'s dot that lies furthest from other countries' dots,
   * so a neighbouring country drawn on top cannot hide it.
   */
  private fun dotColor(countryCode: String): Color {
    val image =
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.heatmap_map_description))
            .captureToImage()
            .toPixelMap()
    val others = dots.filter { it.countryCode != countryCode }
    val dot =
        dots
            .filter { it.countryCode == countryCode }
            .maxBy { dot ->
              others.minOf { other ->
                hypot((dot.x - other.x) * image.width, (dot.y - other.y) * image.height)
              }
            }
    return image[(dot.x * image.width).toInt(), (dot.y * image.height).toInt()]
  }
}
