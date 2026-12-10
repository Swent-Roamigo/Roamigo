// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.creation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swent.roamigo.R

/** Test tags of the trip-creation scaffold. */
internal object CreateTripScaffoldTestTags {
  const val PRIMARY_ACTION = "create_trip_primary_action"
  const val BACK = "create_trip_back"
  const val CLOSE = "create_trip_close"
}

private const val CREATE_TRIP_TOTAL_STEPS = 2

/**
 * The frame of a step of the trip-creation flow: its title, the progress and the back and primary
 * actions.
 */
@Composable
fun CreateTripScaffold(
    step: Int,
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    onClose: () -> Unit,
    primaryActionLabel: String,
    onPrimaryAction: () -> Unit,
    primaryActionEnabled: Boolean = true,
    navigationEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  Column(
      modifier =
          Modifier.fillMaxSize()
              .background(colors.background)
              .navigationBarsPadding()
              .padding(horizontal = 20.dp)
              .padding(top = 8.dp, bottom = 20.dp),
  ) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
      HeaderAction(
          label = stringResource(R.string.create_trip_back),
          glyph = "‹",
          tag = CreateTripScaffoldTestTags.BACK,
          onClick = onBack,
          enabled = navigationEnabled,
      )
      Text(
          stringResource(R.string.create_trip_step, step, CREATE_TRIP_TOTAL_STEPS),
          style = MaterialTheme.typography.labelMedium,
          color = colors.onSurfaceVariant,
      )
      HeaderAction(
          label = stringResource(R.string.create_trip_close),
          glyph = "×",
          tag = CreateTripScaffoldTestTags.CLOSE,
          onClick = onClose,
          enabled = navigationEnabled,
      )
    }
    Spacer(Modifier.height(14.dp))
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(colors.outlineVariant)
    ) {
      Box(
          Modifier.fillMaxWidth((step / CREATE_TRIP_TOTAL_STEPS.toFloat()).coerceIn(0f, 1f))
              .height(6.dp)
              .clip(RoundedCornerShape(3.dp))
              .background(colors.primary)
      )
    }
    Spacer(Modifier.height(14.dp))
    Text(title, style = MaterialTheme.typography.headlineMedium, color = colors.onBackground)
    if (subtitle != null) {
      Spacer(Modifier.height(6.dp))
      Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    Spacer(Modifier.height(16.dp))
    Column(modifier = Modifier.fillMaxWidth().weight(1f), content = content)
    Spacer(Modifier.height(12.dp))
    Button(
        onClick = onPrimaryAction,
        modifier =
            Modifier.fillMaxWidth().height(50.dp).semantics {
              testTag = CreateTripScaffoldTestTags.PRIMARY_ACTION
            },
        enabled = primaryActionEnabled,
        shape = MaterialTheme.shapes.extraSmall,
    ) {
      Text(primaryActionLabel, style = MaterialTheme.typography.labelLarge)
    }
  }
}

@Composable
private fun HeaderAction(
    label: String,
    glyph: String,
    tag: String,
    onClick: () -> Unit,
    enabled: Boolean,
) {
  Box(
      modifier =
          Modifier.size(36.dp)
              .clip(RoundedCornerShape(18.dp))
              .background(MaterialTheme.colorScheme.surfaceVariant)
              .clickable(enabled = enabled, onClick = onClick)
              .semantics {
                contentDescription = label
                testTag = tag
              },
      contentAlignment = Alignment.Center,
  ) {
    Text(
        glyph,
        color = MaterialTheme.colorScheme.onBackground,
        fontSize = 24.sp,
        lineHeight = 24.sp,
    )
  }
}
