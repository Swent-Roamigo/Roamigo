// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.creation

import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.ui.components.PhotoCreditsDialogTestTags
import com.swent.roamigo.ui.components.markNotImplemented
import com.swent.roamigo.ui.trip.creation.components.TripReadyCard
import com.swent.roamigo.ui.trip.creation.components.TripReadyHeader
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Test tags of the trip-ready screen. */
internal object TripReadyTestTags {
  const val TITLE = "trip_ready_title"
  const val SUMMARY = "trip_ready_summary_title"
  const val ROUTE = "trip_ready_summary_detail"
  const val LOCATION = "trip_ready_location_title"
  const val RETRY = "trip_ready_retry"
  const val PHOTO_CREDITS = "trip_ready_photo_credits"
  const val PHOTO_TITLE = PhotoCreditsDialogTestTags.TITLE
  const val PHOTO_CREATOR = PhotoCreditsDialogTestTags.CREATOR
  const val PHOTO_CREDIT = PhotoCreditsDialogTestTags.CREDIT
  const val PHOTO_CLOSE = PhotoCreditsDialogTestTags.CLOSE
  const val LOADING = "trip_ready_loading"
  const val ERROR = "trip_ready_error"
  const val ITINERARY = "trip_ready_itinerary"
  const val SHARE = "trip_ready_share"
  const val BACK_TO_TRIPS = "trip_ready_back_to_trips"
  const val INVITE_CARD = "trip_ready_invite"
  const val SUGGEST_CARD = "trip_ready_suggest"
  const val LOCATION_CARD = "trip_ready_location"
}

/**
 * Connects [tripRepository] to [TripReadyScreen] for the selected [tripId].
 *
 * @param onInviteClick Opens the invitation sheet; the action is only shown when the current user
 *   is eligible to invite.
 * @param onSuggestClick Opens place suggestions; the card is hidden while it is null.
 * @param onShareTripClick Shares the trip; the button is hidden while it is null.
 * @param onBackToTripsClick Returns to Trips home, where the new trip is listed.
 */
@Composable
fun TripReadyRoute(
    tripRepository: TripRepository,
    tripId: String,
    photo: Bundle?,
    onInviteClick: () -> Unit,
    onShareLocationClick: () -> Unit,
    onOpenItineraryClick: () -> Unit,
    onBackToTripsClick: () -> Unit,
    onSuggestClick: (() -> Unit)? = null,
    onShareTripClick: (() -> Unit)? = null,
    currentUserId: String,
) {
  val viewModel =
      viewModel<TripReadyViewModel>(
          key = "trip_ready_${tripId}_$currentUserId",
      ) {
        TripReadyViewModel(tripRepository, tripId, currentUserId)
      }
  val state by key(viewModel) { viewModel.state.collectAsStateWithLifecycle() }
  TripReadyScreen(
      state = state,
      photo = photo,
      onRetry = viewModel::retry,
      onInviteClick = onInviteClick,
      onSuggestClick = onSuggestClick,
      onShareLocationClick = onShareLocationClick,
      onOpenItineraryClick = onOpenItineraryClick,
      onBackToTripsClick = onBackToTripsClick,
      onShareTripClick = onShareTripClick,
  )
}

/**
 * Renders [state] and forwards retry and trip actions to the caller.
 *
 * The invitation card is only shown when [TripReadyState.Ready.canInvite] is true and
 * [onInviteClick] is provided. A null [onSuggestClick] or [onShareTripClick] hides its
 * corresponding action.
 */
@Composable
internal fun TripReadyScreen(
    state: TripReadyState,
    photo: Bundle?,
    onRetry: () -> Unit,
    onInviteClick: (() -> Unit)?,
    onShareLocationClick: () -> Unit,
    onOpenItineraryClick: () -> Unit,
    onBackToTripsClick: () -> Unit,
    onSuggestClick: (() -> Unit)? = null,
    onShareTripClick: (() -> Unit)? = null,
) {
  when (state) {
    TripReadyState.Loading ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(Modifier.semantics { testTag = TripReadyTestTags.LOADING })
        }
    TripReadyState.Error ->
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
          Text(
              stringResource(R.string.trip_ready_error),
              Modifier.semantics { testTag = TripReadyTestTags.ERROR },
          )
          Button(
              onClick = onRetry,
              modifier = Modifier.semantics { testTag = TripReadyTestTags.RETRY },
          ) {
            Text(stringResource(R.string.destination_search_retry))
          }
        }
    is TripReadyState.Ready ->
        TripReadySuccessContent(
            state,
            photo,
            onInviteClick = onInviteClick,
            onSuggestClick = onSuggestClick,
            onShareLocationClick = onShareLocationClick,
            onOpenItineraryClick = onOpenItineraryClick,
            onBackToTripsClick = onBackToTripsClick,
            onShareTripClick = onShareTripClick,
        )
  }
}

@Composable
private fun TripReadySuccessContent(
    state: TripReadyState.Ready,
    photo: Bundle?,
    onInviteClick: (() -> Unit)?,
    onShareLocationClick: () -> Unit,
    onOpenItineraryClick: () -> Unit,
    onBackToTripsClick: () -> Unit,
    onSuggestClick: (() -> Unit)?,
    onShareTripClick: (() -> Unit)?,
) {
  val trip = state.trip
  val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
  val stopsText =
      pluralStringResource(
          R.plurals.trips_stop_count,
          trip.destinations.size,
          trip.destinations.size,
      )
  val durationText =
      pluralStringResource(R.plurals.trips_duration_days, state.days.toInt(), state.days)
  val dateSummary =
      stringResource(
          R.string.trip_ready_dates,
          trip.name,
          formatter.format(state.startDate),
          formatter.format(state.endDate),
      )

  Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).semantics {
        testTag = "trip_ready"
      }
  ) {
    TripReadyHeader(dateSummary = dateSummary, photo = photo)
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      TripReadyCard(
          title = stringResource(R.string.trip_ready_summary, stopsText, durationText),
          detail = trip.destinations.joinToString(" → ") { it.name },
          tag = "summary",
          onClick = null,
      )
      if (state.canInvite && onInviteClick != null) {
        TripReadyCard(
            title = stringResource(R.string.trip_ready_invite),
            detail = stringResource(R.string.trip_ready_invite_detail),
            tag = "invite",
            onClick = onInviteClick,
        )
      }
      if (onSuggestClick != null) {
        TripReadyCard(
            title = stringResource(R.string.trip_ready_suggest),
            detail = stringResource(R.string.trip_ready_suggest_detail),
            tag = "suggest",
            onClick = onSuggestClick,
        )
      }
      TripReadyCard(
          title = stringResource(R.string.trip_ready_location),
          detail = stringResource(R.string.trip_ready_location_detail),
          tag = "location",
          onClick = onShareLocationClick,
      )
      Button(
          onClick = onOpenItineraryClick,
          modifier =
              Modifier.fillMaxWidth().markNotImplemented(onOpenItineraryClick).semantics {
                testTag = TripReadyTestTags.ITINERARY
              },
      ) {
        Text(stringResource(R.string.trip_ready_itinerary))
      }
      if (onShareTripClick != null) {
        OutlinedButton(
            onClick = onShareTripClick,
            modifier = Modifier.fillMaxWidth().semantics { testTag = TripReadyTestTags.SHARE },
        ) {
          Text(stringResource(R.string.trip_ready_share))
        }
      }
      TextButton(
          onClick = onBackToTripsClick,
          modifier =
              Modifier.fillMaxWidth().semantics { testTag = TripReadyTestTags.BACK_TO_TRIPS },
      ) {
        Text(stringResource(R.string.trip_ready_back_to_trips))
      }
    }
  }
}
