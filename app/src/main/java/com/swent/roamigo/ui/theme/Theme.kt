// AI assistance was used for implementation support.
package com.swent.roamigo.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

internal val LightColorScheme =
    lightColorScheme(
        primary = Lagoon,
        onPrimary = Paper,
        primaryContainer = LagoonMist,
        onPrimaryContainer = LagoonPressed,
        secondary = Sun,
        onSecondary = Ink,
        secondaryContainer = SunSoft,
        onSecondaryContainer = SunText,
        tertiary = Coral,
        onTertiary = Ink,
        tertiaryContainer = CoralSoft,
        onTertiaryContainer = CoralText,
        error = Danger,
        onError = Paper,
        errorContainer = DangerSoft,
        onErrorContainer = CoralText,
        background = Canvas,
        onBackground = Ink,
        surface = Paper,
        onSurface = Ink,
        surfaceVariant = PaperSubtle,
        onSurfaceVariant = InkMuted,
        surfaceTint = Lagoon,
        surfaceDim = CanvasDeep,
        surfaceBright = Paper,
        surfaceContainerLowest = Paper,
        surfaceContainerLow = Paper,
        surfaceContainer = PaperSubtle,
        surfaceContainerHigh = CanvasDeep,
        surfaceContainerHighest = CanvasDeep,
        outline = InkMuted,
        outlineVariant = Border,
        inverseSurface = Ink,
        inverseOnSurface = Paper,
        inversePrimary = LagoonLight,
    )

// Use only the light palette until a dark design is provided.
/** Applies the Roamigo colours, typography and shapes to [content]. */
@Composable
fun RoamigoTheme(content: @Composable () -> Unit) {
  val colorScheme = LightColorScheme
  val view = LocalView.current
  if (!view.isInEditMode) {
    SideEffect {
      val window = (view.context as Activity).window
      WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = true
    }
  }

  MaterialTheme(
      colorScheme = colorScheme,
      typography = Typography,
      shapes = Shapes,
      content = content,
  )
}
