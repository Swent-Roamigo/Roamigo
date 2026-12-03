package com.swent.roamigo.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/** The text colours of the colour scheme stay readable (WCAG AA, 4.5:1) on what they sit on. */
class ThemeContrastTest {
  private val scheme = LightColorScheme

  private fun contrast(a: Color, b: Color): Double {
    val lighter = maxOf(a.luminance(), b.luminance()).toDouble()
    val darker = minOf(a.luminance(), b.luminance()).toDouble()
    return (lighter + 0.05) / (darker + 0.05)
  }

  @Test
  fun everyTextRoleHasAtLeastAA() {
    val pairs =
        mapOf(
            "onPrimary/primary" to (scheme.onPrimary to scheme.primary),
            "onPrimaryContainer/primaryContainer" to
                (scheme.onPrimaryContainer to scheme.primaryContainer),
            "onSecondary/secondary" to (scheme.onSecondary to scheme.secondary),
            "onSecondaryContainer/secondaryContainer" to
                (scheme.onSecondaryContainer to scheme.secondaryContainer),
            "onTertiary/tertiary" to (scheme.onTertiary to scheme.tertiary),
            "onTertiaryContainer/tertiaryContainer" to
                (scheme.onTertiaryContainer to scheme.tertiaryContainer),
            "onError/error" to (scheme.onError to scheme.error),
            "onErrorContainer/errorContainer" to (scheme.onErrorContainer to scheme.errorContainer),
            "onBackground/background" to (scheme.onBackground to scheme.background),
            "onSurface/surface" to (scheme.onSurface to scheme.surface),
            "onSurfaceVariant/surface" to (scheme.onSurfaceVariant to scheme.surface),
            "onSurfaceVariant/background" to (scheme.onSurfaceVariant to scheme.background),
            "onSurfaceVariant/surfaceVariant" to (scheme.onSurfaceVariant to scheme.surfaceVariant),
            "onSurface/surfaceContainerHigh" to (scheme.onSurface to scheme.surfaceContainerHigh),
            "inverseOnSurface/inverseSurface" to (scheme.inverseOnSurface to scheme.inverseSurface),
            "primary on surface (links, icons)" to (scheme.primary to scheme.surface),
            "Success on surface" to (Success to scheme.surface),
            "Success on SuccessSurface" to (Success to SuccessSurface),
            "Warning on surface" to (Warning to scheme.surface),
            "Warning on background" to (Warning to scheme.background),
            "Warning on surfaceVariant" to (Warning to scheme.surfaceVariant),
            "Warning on WarningSurface" to (Warning to WarningSurface),
            "SunText on SunSoft" to (SunText to SunSoft),
            "InkMuted on surfaceDim" to (InkMuted to scheme.surfaceDim),
        )
    val failing = pairs.filter { (_, pair) -> contrast(pair.first, pair.second) < 4.5 }
    assertTrue(
        "Below 4.5:1: " +
            failing.map { (name, pair) ->
              "$name = ${"%.2f".format(contrast(pair.first, pair.second))}"
            },
        failing.isEmpty(),
    )
  }

  @Test
  fun theBrandIsTealAndTheButtonTextIsWhite() {
    assertTrue(scheme.primary == Lagoon && scheme.onPrimary == Paper)
  }
}
