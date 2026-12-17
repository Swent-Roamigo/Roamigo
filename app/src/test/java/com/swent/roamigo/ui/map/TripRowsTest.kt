// AI assistance was used for implementation support.
package com.swent.roamigo.ui.map

import android.content.Context
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.R
import com.swent.roamigo.model.destination.DestinationPhoto
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
class TripRowsTest {
  @get:Rule val composeRule = createComposeRule()

  private fun marker(id: String, tripId: String, title: String, place: String) =
      TripMarkerUiState(
          id = id,
          tripId = tripId,
          title = title,
          locationName = place,
          latitude = 0.0,
          longitude = 0.0,
      )

  @Test
  fun eachTripGetsOneRowListingItsDestinationsInOrder() {
    composeRule.setContent {
      RoamigoTheme {
        TripRows(
            markers =
                listOf(
                    marker("a1", "trip-a", "Portugal", "Lisbon"),
                    marker("a2", "trip-a", "Portugal", "Porto"),
                    marker("b1", "trip-b", "Japan", "Kyoto"),
                ),
            onTripClick = {},
        )
      }
    }

    composeRule.onNodeWithTag(C.Tag.trip_overview_row_prefix + "trip-a").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_overview_row_prefix + "trip-b").assertIsDisplayed()
    composeRule.onNodeWithText("Lisbon → Porto").assertIsDisplayed()
    composeRule.onNodeWithText("Kyoto").assertIsDisplayed()
  }

  @Test
  fun clickingARowOpensThatTrip() {
    val opened = mutableListOf<String>()
    composeRule.setContent {
      RoamigoTheme {
        TripRows(
            markers =
                listOf(
                    marker("a1", "trip-a", "Portugal", "Lisbon"),
                    marker("b1", "trip-b", "Japan", "Kyoto"),
                ),
            onTripClick = { opened += it },
        )
      }
    }

    composeRule.onNodeWithTag(C.Tag.trip_overview_row_prefix + "trip-b").performClick()

    assertEquals(listOf("trip-b"), opened)
  }

  @Test
  fun aTripNamedAfterItsOnlyDestinationIsNotRepeatedInItsRow() {
    composeRule.setContent {
      RoamigoTheme {
        TripRows(
            markers = listOf(marker("w1", "trip-w", "Warsaw", "Warsaw")),
            onTripClick = {},
        )
      }
    }

    composeRule.onAllNodesWithText("Warsaw").assertCountEquals(1)
  }

  @Test
  fun aRowShowsTheTripDatesAndHowSoonItStarts() {
    composeRule.setContent {
      RoamigoTheme {
        TripRows(
            markers =
                listOf(
                    marker("a1", "trip-a", "Portugal", "Lisbon")
                        .copy(
                            startDate = LocalDate.of(2026, 10, 12),
                            endDate = LocalDate.of(2026, 10, 19),
                        )
                ),
            onTripClick = {},
            today = LocalDate.of(2026, 10, 9),
        )
      }
    }

    composeRule.onNodeWithText("Mon 12 Oct – Mon 19 Oct · in 3 days").assertIsDisplayed()
  }

  @Test
  fun withoutTripsNoRowIsShown() {
    composeRule.setContent { RoamigoTheme { TripRows(markers = emptyList(), onTripClick = {}) } }

    composeRule.onNodeWithTag(C.Tag.trip_overview_row_prefix + "trip-a").assertDoesNotExist()
  }

  private val photo =
      DestinationPhoto(
          // A local drawable: the test must not depend on the network.
          imageUrl = TEST_PHOTO_URI,
          creator = "Ann Photographer",
          sourceUrl = "https://commons/lisbon",
          license = "CC BY 4.0",
          licenseUrl = "https://license/by",
      )

  @Test
  fun aRowShowsThePhotoOfItsTripOrAPlaceholderAndOnlyAPhotoHasACredit() {
    composeRule.setContent {
      RoamigoTheme {
        TripRows(
            markers =
                listOf(
                    marker("a1", "trip-a", "Portugal", "Lisbon"),
                    marker("b1", "trip-b", "Japan", "Kyoto"),
                ),
            onTripClick = {},
            photos = mapOf("trip-a" to photo),
        )
      }
    }

    composeRule
        .onNodeWithTag(TripRowTestTags.photo("trip-a"), useUnmergedTree = true)
        .assertExists()
    composeRule
        .onNodeWithTag(TripRowTestTags.placeholder("trip-a"), useUnmergedTree = true)
        .assertDoesNotExist()
    composeRule
        .onNodeWithTag(TripRowTestTags.placeholder("trip-b"), useUnmergedTree = true)
        .assertIsDisplayed()
    composeRule
        .onNodeWithTag(TripRowTestTags.photo("trip-b"), useUnmergedTree = true)
        .assertDoesNotExist()
    composeRule
        .onNodeWithTag(TripRowTestTags.credit("trip-a"), useUnmergedTree = true)
        .assertIsDisplayed()
    composeRule
        .onNodeWithTag(TripRowTestTags.credit("trip-b"), useUnmergedTree = true)
        .assertDoesNotExist()
  }

  @Test
  fun thePhotoCreditOpensWithoutOpeningTheTripAndCanBeClosed() {
    val opened = mutableListOf<String>()
    composeRule.setContent {
      RoamigoTheme {
        TripRows(
            markers = listOf(marker("a1", "trip-a", "Portugal", "Lisbon")),
            onTripClick = { opened += it },
            photos = mapOf("trip-a" to photo),
        )
      }
    }

    composeRule
        .onNodeWithTag(TripRowTestTags.credit("trip-a"), useUnmergedTree = true)
        .performClick()

    composeRule.onNodeWithText("Photo: Ann Photographer").assertIsDisplayed()
    composeRule.onNodeWithText("CC BY 4.0 · Cropped for display").assertIsDisplayed()
    assertEquals(emptyList<String>(), opened)

    composeRule.onNodeWithText("Close").performClick()
    composeRule.onNodeWithText("Photo: Ann Photographer").assertDoesNotExist()
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun aPhotoThatLoadsIsDrawnInTheThumbnail() {
    composeRule.setContent {
      RoamigoTheme {
        TripRows(
            markers = listOf(marker("a1", "trip-a", "Portugal", "Lisbon")),
            onTripClick = {},
            photos = mapOf("trip-a" to photo),
        )
      }
    }

    // The fixture is solid magenta, so its centre pixel shows the image rather than the stock
    // placeholder or an empty box. The image loads off the main thread, hence the wait.
    composeRule.waitUntil(timeoutMillis = 5_000) { centrePixel("trip-a") == PHOTO_COLOR }
  }

  private fun centrePixel(tripId: String): Int {
    val bitmap =
        composeRule
            .onNodeWithTag(TripRowTestTags.photo(tripId), useUnmergedTree = true)
            .captureToImage()
            .asAndroidBitmap()
    return bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
  }

  private companion object {
    val TEST_PHOTO_URI =
        "android.resource://${ApplicationProvider.getApplicationContext<Context>().packageName}/" +
            R.drawable.test_trip_photo
    const val PHOTO_COLOR = 0xFFFF00FF.toInt()
  }
}
