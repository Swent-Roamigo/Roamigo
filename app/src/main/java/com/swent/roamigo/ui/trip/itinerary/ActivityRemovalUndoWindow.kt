// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.itinerary

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalAccessibilityManager

/**
 * Returns how long a removed activity can be undone, in milliseconds.
 *
 * It is [ActivityRemovalViewModel.UNDO_WINDOW_MILLIS], made longer when an accessibility service
 * needs more time to reach the Undo action of the snackbar.
 */
@Composable
internal fun activityRemovalUndoWindowMillis(): Long =
    LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        ActivityRemovalViewModel.UNDO_WINDOW_MILLIS,
        containsText = true,
        containsControls = true,
    ) ?: ActivityRemovalViewModel.UNDO_WINDOW_MILLIS
