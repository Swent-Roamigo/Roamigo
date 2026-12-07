// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trips

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.destination.DestinationPhoto
import com.swent.roamigo.model.destination.DestinationRepository
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.model.weather.WeatherRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.AppBottomBar
import com.swent.roamigo.ui.components.markNotImplemented
import com.swent.roamigo.ui.components.rememberNotImplementedAction
import com.swent.roamigo.ui.trips.components.HistoryButton
import com.swent.roamigo.ui.trips.components.JoinTripButton
import com.swent.roamigo.ui.trips.components.MainTripCard
import com.swent.roamigo.ui.trips.components.NextActivityCard
import com.swent.roamigo.ui.trips.components.OtherTripCard
import com.swent.roamigo.ui.trips.components.SectionTitle
import com.swent.roamigo.ui.trips.components.TripsHeader
import java.time.Clock

/**
 * Connects repository-backed trip data to the stateless [TripsScreen].
 *
 * This entry point owns the [TripsViewModel] integration while keeping navigation and user actions
 * delegated to the caller.
 *
 * @param tripRepository the repository providing trips, activities, and trip members.
 * @param userRepository the repository providing the current user and member profiles.
 * @param mainTripImageRes the optional image resource displayed for the highlighted trip.
 * @param nextActivityImageRes the optional image resource displayed for the next activity.
 * @param onInviteTrip invoked with the highlighted trip's ID when the user selects the invite
 *   action. Shows the "not implemented" feedback when it is not set.
 * @param onJoinClick invoked when the user wants to join a trip with a code. The action is only
 *   shown when it is set.
 * @param onNewTripClick invoked when the user selects the new-trip action.
 * @param onTripsClick invoked when the Trips navigation destination is selected.
 * @param onMapClick invoked when the Map navigation destination is selected.
 * @param onFriendsClick invoked when the Friends navigation destination is selected.
 * @param onProfileClick invoked when the user selects their profile avatar.
 * @param onHistoryClick invoked when the user opens Trip History.
 * @param clock the clock used for time-dependent presentation logic.
 * @param refreshRequested whether a completed creation requires fresh trip data.
 * @param onRefreshConsumed clears the one-time creation result after starting the refresh.
 * @param onOpenTrip opens the selected trip's details.
 */
@Composable
fun TripsRoute(
    tripRepository: TripRepository,
    userRepository: UserRepository,
    destinationRepository: DestinationRepository? = null,
    authRepository: AuthRepository? = null,
    weatherRepository: WeatherRepository? = null,
    @DrawableRes mainTripImageRes: Int? = null,
    @DrawableRes nextActivityImageRes: Int? = null,
    onInviteTrip: ((tripId: String) -> Unit)? = null,
    onJoinClick: (() -> Unit)? = null,
    onNewTripClick: () -> Unit = rememberNotImplementedAction(),
    onTripsClick: () -> Unit = {},
    onMapClick: () -> Unit = rememberNotImplementedAction(),
    onFriendsClick: () -> Unit = rememberNotImplementedAction(),
    onProfileClick: () -> Unit = rememberNotImplementedAction(),
    clock: Clock = Clock.systemDefaultZone(),
    refreshRequested: Boolean = false,
    onRefreshConsumed: () -> Unit = {},
    onHistoryClick: () -> Unit = rememberNotImplementedAction(),
    onOpenTrip: (String) -> Unit = {},
) {
  val viewModel: TripsViewModel =
      viewModel(
          factory =
              TripsViewModel.factory(
                  tripRepository = tripRepository,
                  userRepository = userRepository,
                  clock = clock,
                  destinationRepository = destinationRepository,
                  authRepository = authRepository,
                  weatherRepository = weatherRepository,
              )
      )

  // The date, the greeting and the badge belong to a day, so coming back on another day reloads.
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshIfNewDay() }
  LaunchedEffect(refreshRequested) {
    if (refreshRequested) {
      viewModel.refresh()
      onRefreshConsumed()
    }
  }
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val inviteNotImplemented = rememberNotImplementedAction()
  // Without a handler the action stays the not-implemented one, so its semantics flag is kept.
  val inviteMainTrip: () -> Unit =
      if (onInviteTrip == null) inviteNotImplemented
      else {
        { uiState.mainTrip?.id?.let(onInviteTrip) }
      }

  TripsScreen(
      uiState = uiState,
      mainTripImageRes = mainTripImageRes,
      nextActivityImageRes = nextActivityImageRes,
      onInviteClick = inviteMainTrip,
      onJoinClick = onJoinClick,
      onNewTripClick = onNewTripClick,
      onTripsClick = onTripsClick,
      onMapClick = onMapClick,
      onFriendsClick = onFriendsClick,
      onProfileClick = onProfileClick,
      onHistoryClick = onHistoryClick,
      onOpenTrip = onOpenTrip,
      onRetryClick = viewModel::refresh,
      onPhotoLoadError = viewModel::onPhotoLoadError,
  )
}

/**
 * Renders the Trips Home screen from presentation-ready state.
 *
 * The composable performs no repository access or trip-selection logic. Navigation and user actions
 * are exposed through callbacks so they can be handled outside the screen.
 *
 * @param uiState the state rendered by the screen.
 * @param mainTripImageRes the optional image resource displayed for the highlighted trip.
 * @param nextActivityImageRes the optional image resource displayed for the next activity.
 * @param onInviteClick invoked when the user selects the invite action.
 * @param onJoinClick invoked when the user wants to join a trip with a code, shown when set.
 * @param onNewTripClick invoked when the user selects the new-trip action.
 * @param onTripsClick invoked when the Trips navigation destination is selected.
 * @param onMapClick invoked when the Map navigation destination is selected.
 * @param onFriendsClick invoked when the Friends navigation destination is selected.
 * @param onProfileClick invoked when the user selects their profile avatar.
 * @param onHistoryClick invoked when the user opens Trip History.
 * @param onOpenTrip opens the selected trip's details.
 * @param onRetryClick retries loading trips after an error.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripsScreen(
    uiState: TripsUiState,
    @DrawableRes mainTripImageRes: Int? = null,
    @DrawableRes nextActivityImageRes: Int? = null,
    onInviteClick: () -> Unit = rememberNotImplementedAction(),
    onJoinClick: (() -> Unit)? = null,
    onNewTripClick: () -> Unit = rememberNotImplementedAction(),
    onTripsClick: () -> Unit = {},
    onMapClick: () -> Unit = rememberNotImplementedAction(),
    onFriendsClick: () -> Unit = rememberNotImplementedAction(),
    onProfileClick: () -> Unit = rememberNotImplementedAction(),
    onHistoryClick: () -> Unit = rememberNotImplementedAction(),
    onOpenTrip: (String) -> Unit = {},
    onRetryClick: () -> Unit = {},
    onPhotoLoadError: (DestinationPhoto) -> Unit = {},
) {
  val mainTrip = uiState.mainTrip
  Scaffold(
      modifier = Modifier.fillMaxSize().semantics { testTag = C.Tag.trips_screen },
      containerColor = MaterialTheme.colorScheme.background,
      bottomBar = {
        Column {
          NewTripButton(onClick = onNewTripClick)
          AppBottomBar(
              onTripsClick = onTripsClick,
              onMapClick = onMapClick,
              onFriendsClick = onFriendsClick,
          )
        }
      },
  ) { innerPadding ->
    PullToRefreshBox(
        isRefreshing = uiState.isRefreshing,
        onRefresh = { if (!uiState.isLoading && !uiState.isRefreshing) onRetryClick() },
        modifier = Modifier.fillMaxSize().padding(innerPadding),
    ) {
      LazyColumn(
          modifier = Modifier.fillMaxSize().semantics { testTag = C.Tag.trips_list },
          contentPadding =
              PaddingValues(
                  start = 20.dp,
                  top = 20.dp,
                  end = 20.dp,
                  bottom = 28.dp,
              ),
          verticalArrangement = Arrangement.spacedBy(20.dp),
      ) {
        item {
          TripsHeader(
              greeting = uiState.greeting,
              todayLabel = uiState.todayLabel,
              mainTripName = uiState.mainTrip?.name,
              mainTripBadge = uiState.mainTrip?.badge,
              userName = uiState.currentUserName,
              userInitial = uiState.currentUserInitial,
              photoUrl = uiState.currentUserPhotoUrl,
              onProfileClick = onProfileClick,
          )
        }

        if (uiState.isLoading) {
          item {
            Box(
                modifier = Modifier.fillMaxWidth().height(160.dp),
                contentAlignment = Alignment.Center,
            ) {
              CircularProgressIndicator()
            }
          }
        } else {
          uiState.errorMessage?.let { errorMessage ->
            item {
              TripsLoadError(message = stringResource(errorMessage), onRetryClick = onRetryClick)
            }
          }

          uiState.refreshError?.let { messageRes ->
            item {
              TripsLoadError(
                  message = stringResource(messageRes),
                  onRetryClick = onRetryClick,
              )
            }
          }

          if (uiState.errorMessage == null) {
            if (uiState.mainTrip == null && uiState.otherTrips.isEmpty()) {
              item {
                Text(
                    text = stringResource(R.string.trips_empty),
                    modifier = Modifier.semantics { testTag = C.Tag.trips_empty },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            uiState.mainTrip?.let { trip ->
              item {
                MainTripCard(
                    trip = trip,
                    imageRes = mainTripImageRes,
                    photo = uiState.mainTripPhoto,
                    photoAttempt = uiState.mainTripPhotoAttempt,
                    onPhotoLoadError = onPhotoLoadError,
                    onInviteClick = onInviteClick,
                    onOpenTrip = { onOpenTrip(trip.id) },
                    weather = uiState.mainTripWeather,
                )
              }
            }

            uiState.nextActivity?.let { activity ->
              item {
                SectionTitle(stringResource(R.string.trips_next_up))

                Spacer(modifier = Modifier.height(12.dp))

                NextActivityCard(
                    activity = activity,
                    imageRes = nextActivityImageRes,
                )
              }
            }
          }

          item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
              if (uiState.errorMessage == null && uiState.otherTrips.isNotEmpty()) {
                // The title gives way to the buttons on narrow screens or with large fonts.
                SectionTitle(stringResource(R.string.trips_other_trips), Modifier.weight(1f))
              } else {
                Spacer(modifier = Modifier.weight(1f))
              }

              Row(verticalAlignment = Alignment.CenterVertically) {
                if (onJoinClick != null) JoinTripButton(onClick = onJoinClick)
                HistoryButton(onClick = onHistoryClick)
              }
            }
          }
          if (uiState.errorMessage == null) {
            items(
                items = uiState.otherTrips,
                key = { trip -> trip.id },
            ) { trip ->
              OtherTripCard(
                  trip,
                  onClick = { onOpenTrip(trip.id) },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun TripsLoadError(message: String, onRetryClick: () -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.error,
    )
    OutlinedButton(
        onClick = onRetryClick,
        modifier = Modifier.semantics { testTag = C.Tag.trips_retry },
    ) {
      Text(stringResource(R.string.trips_retry))
    }
  }
}

@Composable
private fun NewTripButton(onClick: () -> Unit) {
  Button(
      onClick = onClick,
      modifier =
          Modifier.fillMaxWidth()
              .padding(horizontal = 20.dp, vertical = 8.dp)
              .height(50.dp)
              .markNotImplemented(onClick)
              .semantics { testTag = C.Tag.trips_new_trip_button },
      shape = MaterialTheme.shapes.medium,
      colors =
          ButtonDefaults.buttonColors(
              containerColor = MaterialTheme.colorScheme.primary,
              contentColor = MaterialTheme.colorScheme.onPrimary,
          ),
  ) {
    Icon(imageVector = Icons.Default.Add, contentDescription = null)
    Spacer(modifier = Modifier.width(8.dp))
    Text(
        text = stringResource(R.string.trips_new_trip),
        style = MaterialTheme.typography.titleMedium,
    )
  }
}
