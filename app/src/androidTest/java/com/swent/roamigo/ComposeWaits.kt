// AI assistance was used for implementation support.
package com.swent.roamigo

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController

/** How long a journey waits for the emulators and the UI to catch up before it fails. */
private const val JOURNEY_TIMEOUT_MILLIS = 30_000L

/** Waits until a node matching [matcher] is on screen; the emulators answer asynchronously. */
internal fun ComposeTestRule.waitFor(matcher: SemanticsMatcher, useUnmergedTree: Boolean = false) {
  waitUntil(JOURNEY_TIMEOUT_MILLIS) {
    onAllNodes(matcher, useUnmergedTree).fetchSemanticsNodes().isNotEmpty()
  }
}

/** Waits until no node matching [matcher] is left on screen. */
internal fun ComposeTestRule.waitUntilGone(
    matcher: SemanticsMatcher,
    useUnmergedTree: Boolean = false,
) {
  waitUntil(JOURNEY_TIMEOUT_MILLIS) {
    onAllNodes(matcher, useUnmergedTree).fetchSemanticsNodes().isEmpty()
  }
}

/** Returns the entry observed at [route] once it can handle user actions. */
internal fun ComposeTestRule.awaitDestination(
    route: String,
    controller: () -> NavController?,
): NavBackStackEntry {
  var resumedEntry: NavBackStackEntry? = null
  waitUntil(JOURNEY_TIMEOUT_MILLIS) {
    resumedEntry = runOnUiThread {
      controller()?.currentBackStackEntry?.takeIf {
        it.destination.route == route && it.lifecycle.currentState == Lifecycle.State.RESUMED
      }
    }
    resumedEntry != null
  }
  waitForIdle()
  return checkNotNull(resumedEntry)
}

/** Matches a node whose test tag starts with [prefix], for tags that end in a generated id. */
internal fun hasTestTagStartingWith(prefix: String) =
    SemanticsMatcher("has a test tag starting with $prefix") { node ->
      node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }
