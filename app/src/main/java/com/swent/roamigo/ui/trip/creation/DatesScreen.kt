// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
package com.swent.roamigo.ui.trip.creation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.TripCreationException
import com.swent.roamigo.ui.trip.creation.components.CalendarCard
import com.swent.roamigo.ui.trip.creation.components.CreateTripScaffold
import com.swent.roamigo.ui.trip.creation.components.DateSummary
import java.time.LocalDate

/** Renders date selection from [uiState] and forwards user actions. */
@Composable
fun DatesScreen(
    uiState: CreateTripUiState,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onCreateTrip: () -> Unit,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onSignIn: () -> Unit = {},
) {
  val error = uiState.creationError
  val needsSignIn = error is TripCreationException.NotAuthenticated
  CreateTripScaffold(
      step = 2,
      title = stringResource(R.string.c2_title),
      onBack = onBack,
      onClose = onClose,
      primaryActionLabel =
          stringResource(
              when (error) {
                is TripCreationException.NotAuthenticated -> R.string.create_trip_sign_in
                is TripCreationException.Network,
                is TripCreationException.Unknown -> R.string.create_trip_retry
                else -> R.string.c2_create_trip
              }
          ),
      onPrimaryAction = if (needsSignIn) onSignIn else onCreateTrip,
      primaryActionEnabled = uiState.canCreateTrip,
      navigationEnabled = !uiState.isSubmitting,
  ) {
    if (uiState.isSubmitting) {
      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
      }
    } else {
      Column(
          modifier =
              Modifier.fillMaxSize()
                  .verticalScroll(rememberScrollState())
                  .testTag(DatesScreenTestTags.SCREEN),
          verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        if (error != null) {
          Text(
              text =
                  stringResource(
                      when (error) {
                        is TripCreationException.NotAuthenticated -> R.string.create_trip_auth_error
                        is TripCreationException.PermissionDenied ->
                            R.string.create_trip_permission_error
                        is TripCreationException.Validation -> R.string.create_trip_validation_error
                        is TripCreationException.Network -> R.string.create_trip_network_error
                        is TripCreationException.Unknown -> R.string.create_trip_unknown_error
                      }
                  ),
              color = MaterialTheme.colorScheme.error,
          )
        }
        CalendarCard(
            state = uiState,
            onPreviousMonth = onPreviousMonth,
            onNextMonth = onNextMonth,
            onSelectDate = onSelectDate,
        )
        DateSummary(state = uiState)
      }
    }
  }
}

/** Test tags of [DatesScreen]. */
internal object DatesScreenTestTags {
  const val SCREEN = "c2_screen"
}
