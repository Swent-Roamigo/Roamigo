// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.itinerary

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActivityRemovalUndoWindowTest {
  @get:Rule val compose = createComposeRule()

  /** Asks for four times longer, but only for messages with both text and controls. */
  private val slowReader =
      object : AccessibilityManager {
        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long,
            containsIcons: Boolean,
            containsText: Boolean,
            containsControls: Boolean,
        ) =
            if (containsText && containsControls) originalTimeoutMillis * 4
            else originalTimeoutMillis
      }

  private fun undoWindowWith(manager: AccessibilityManager?): Long {
    var window = 0L
    compose.setContent {
      CompositionLocalProvider(LocalAccessibilityManager provides manager) {
        window = activityRemovalUndoWindowMillis()
      }
    }
    compose.waitForIdle()
    return window
  }

  @Test
  fun anAccessibilityServiceGetsALongerWindowForTheUndoAction() {
    assertEquals(ActivityRemovalViewModel.UNDO_WINDOW_MILLIS * 4, undoWindowWith(slowReader))
  }

  @Test
  fun withoutAnAccessibilityManagerTheWindowIsTheDefault() {
    assertEquals(ActivityRemovalViewModel.UNDO_WINDOW_MILLIS, undoWindowWith(null))
  }
}
