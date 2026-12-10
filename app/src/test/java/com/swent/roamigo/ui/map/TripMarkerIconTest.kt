// AI assistance was used for implementation support.
package com.swent.roamigo.ui.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.ui.theme.RoamigoTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripMarkerIconTest {
  @get:Rule val composeRule = createComposeRule()

  private fun show(
      kind: TripMarkerKind = TripMarkerKind.ACTIVITY,
      label: String = "London",
      status: String? = null,
  ) {
    composeRule.setContent {
      RoamigoTheme {
        // The map wraps each pin in a tagged, clickable annotation, as here.
        Box(Modifier.testTag("pin").clickable {}) { TripMarkerIcon(label, kind, status) }
      }
    }
  }

  @Test
  fun theStatusIsPartOfTheNameOfThePin() {
    show(label = "Lisbon", status = "in 3 days")

    composeRule.onNodeWithTag("pin").assertContentDescriptionEquals("Lisbon · in 3 days")
  }

  @Test
  fun aLongTripNameKeepsTheStatusInView() {
    val status = "in 3 days"
    show(label = "A very long journey through many cities and countries", status = status)

    // The status sits in its own text, so shortening the name cannot cut it.
    composeRule.onNodeWithText(" · $status", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun theWrappingAnnotationIsNamedAfterThePlaceItMarks() {
    show()

    composeRule.onNodeWithTag("pin").assertContentDescriptionEquals("London")
  }

  @Test
  fun aSuggestionPinSaysItIsASuggestion() {
    show(TripMarkerKind.SUGGESTION)

    composeRule.onNodeWithTag("pin").assertContentDescriptionEquals("Suggestion: London")
  }
}
