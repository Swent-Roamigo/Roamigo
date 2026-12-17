// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.util.Consumer
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.exceptions.ClearCredentialException
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navDeepLink
import com.swent.roamigo.R
import com.swent.roamigo.RoamigoApplication
import com.swent.roamigo.model.authentication.AccountSignOut
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthRepositoryFirebase
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.destination.DestinationRepository
import com.swent.roamigo.model.friends.FriendRepository
import com.swent.roamigo.model.location.LocationRepository
import com.swent.roamigo.model.notification.Notification
import com.swent.roamigo.model.notification.NotificationEvent
import com.swent.roamigo.model.notification.NotificationRepository
import com.swent.roamigo.model.photo.PhotoRepository
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.place.PopularPlaceRepository
import com.swent.roamigo.model.sync.TripSyncRepository
import com.swent.roamigo.model.trip.TripDeletionService
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.model.trip.inviting.InvitationLinks
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.model.weather.WeatherRepository
import com.swent.roamigo.ui.authentication.AuthenticationRoute
import com.swent.roamigo.ui.components.LocalHasPendingFriendRequests
import com.swent.roamigo.ui.friends.FriendsRoute
import com.swent.roamigo.ui.friends.FriendsSearchRoute
import com.swent.roamigo.ui.friends.PendingFriendRequestsViewModel
import com.swent.roamigo.ui.heatmap.ExploredWorldRoute
import com.swent.roamigo.ui.heatmap.VisitedCountryCounts
import com.swent.roamigo.ui.map.LocationSharingRestoreViewModel
import com.swent.roamigo.ui.map.TripOverviewMapRoute
import com.swent.roamigo.ui.navigation.Route
import com.swent.roamigo.ui.navigation.activityFormDay
import com.swent.roamigo.ui.navigation.activityFormTrip
import com.swent.roamigo.ui.navigation.activityId
import com.swent.roamigo.ui.navigation.highlightedVoteId
import com.swent.roamigo.ui.navigation.isReadOnly
import com.swent.roamigo.ui.navigation.opensMap
import com.swent.roamigo.ui.navigation.token
import com.swent.roamigo.ui.navigation.tripId
import com.swent.roamigo.ui.navigation.tripIdOrNull
import com.swent.roamigo.ui.navigation.voteId
import com.swent.roamigo.ui.notifications.NotificationsRoute
import com.swent.roamigo.ui.notifications.inboxViewModel
import com.swent.roamigo.ui.permissions.PermissionsScreen
import com.swent.roamigo.ui.profile.ProfileRoute
import com.swent.roamigo.ui.profile.isProfileSigningOut
import com.swent.roamigo.ui.trip.TripRoute
import com.swent.roamigo.ui.trip.TripScopeStore
import com.swent.roamigo.ui.trip.activity.ActivityFormMode
import com.swent.roamigo.ui.trip.activity.ActivityFormRoute
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.EditActivityRoute
import com.swent.roamigo.ui.trip.creation.CreateTripRoute
import com.swent.roamigo.ui.trip.creation.TripReadyRoute
import com.swent.roamigo.ui.trip.history.TripHistoryRoute
import com.swent.roamigo.ui.trip.inviting.DirectInvitationSheetRoute
import com.swent.roamigo.ui.trip.inviting.IncomingInvitationsRoute
import com.swent.roamigo.ui.trip.inviting.IncomingInvitationsViewModel
import com.swent.roamigo.ui.trip.inviting.JoinTripRoute
import com.swent.roamigo.ui.trip.inviting.JoinWithCodeDialog
import com.swent.roamigo.ui.trip.itinerary.ActivityRemovalViewModel
import com.swent.roamigo.ui.trip.itinerary.PendingActivityRemoval
import com.swent.roamigo.ui.trip.itinerary.activityRemovalUndoWindowMillis
import com.swent.roamigo.ui.trip.members.TripMembersRoute
import com.swent.roamigo.ui.trip.suggestion.SuggestionFormRoute
import com.swent.roamigo.ui.trip.suggestion.SuggestionFormSession
import com.swent.roamigo.ui.trip.voting.CreateVoteRoute
import com.swent.roamigo.ui.trip.voting.VoteRoute
import com.swent.roamigo.ui.trips.TripsRoute
import java.io.Serializable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * New sign-ins continue through the permissions explainer to trips; existing sessions open trips.
 *
 * Data sources have no placeholder defaults, so the app always shows what its caller wires in:
 * MainActivity passes the production repositories, and tests pass fakes explicitly.
 *
 * @param activityRepository Provides live activity and suggestion updates for the trip map, and
 *   stores the activities created with the activity form.
 * @param voteRepository Shared backend for trip vote discovery, creation, and individual ballots.
 * @param photoRepository Takes trip photos and keeps them until they are uploaded.
 * @param connectivityRepository Tells whether the device is online; the device's own by default.
 * @param tripSyncRepository Tells the trip header how far the trip's offline work has been sent;
 *   without it the header only follows [connectivityRepository].
 * @param invitationService Creates, previews and accepts the links that invite people to a trip.
 * @param tripDeletionService Lets the organiser delete a trip from its Members screen.
 * @param locationRepository Shares the user's location on a trip map, and resumes at startup the
 *   sharing left on by a previous process. It must be the app-wide instance, since sharing must go
 *   through a single instance.
 * @param weatherRepository Forecasts the weather of a trip; the trip screen shows no forecast
 *   without one, so tests that do not care about it never reach the network.
 * @param placePhotoRepository Finds a photo for the place of each activity of the plan; `null`
 *   shows the place icon only, as the tests do.
 * @param popularPlaceRepository Suggests the best-known places of the trip's city when the user
 *   picks the place of an activity; `null` suggests none, as the tests do.
 * @param placeRepository Searches places for activity and suggestion forms; the app-wide instance
 *   of [RoamigoApplication] by default, since Search Box keeps one provider session.
 */
@Composable
fun RoamigoApp(
    voteRepository: VoteRepository,
    friendRepository: FriendRepository,
    tripRepository: TripRepository,
    activityRepository: ActivityRepository,
    suggestionVoteRepository: SuggestionVoteRepository,
    userRepository: UserRepository,
    navController: NavHostController = rememberNavController(),
    authRepository: AuthRepository = remember { AuthRepositoryFirebase() },
    credentialManager: CredentialManager? = null,
    destinationRepository: DestinationRepository,
    photoRepository: PhotoRepository,
    connectivityRepository: ConnectivityRepository? = null,
    tripSyncRepository: TripSyncRepository? = null,
    locationRepository: LocationRepository,
    placeRepository: PlaceRepository? = null,
    placePhotoRepository: PlacePhotoRepository? = null,
    popularPlaceRepository: PopularPlaceRepository? = null,
    weatherRepository: WeatherRepository? = null,
    countryCounts: VisitedCountryCounts,
    invitationService: TripInvitationService,
    tripDeletionService: TripDeletionService,
    notificationRepository: NotificationRepository,
    accountSignOut: AccountSignOut = AccountSignOut.Direct,
) {
  ProvidePendingFriendRequests(authRepository, friendRepository) {
    RoamigoNavigation(
        voteRepository = voteRepository,
        friendRepository = friendRepository,
        tripRepository = tripRepository,
        activityRepository = activityRepository,
        suggestionVoteRepository = suggestionVoteRepository,
        userRepository = userRepository,
        navController = navController,
        authRepository = authRepository,
        credentialManager = credentialManager,
        destinationRepository = destinationRepository,
        photoRepository = photoRepository,
        connectivityRepository = connectivityRepository,
        tripSyncRepository = tripSyncRepository,
        locationRepository = locationRepository,
        placeRepository = placeRepository,
        weatherRepository = weatherRepository,
        placePhotoRepository = placePhotoRepository,
        popularPlaceRepository = popularPlaceRepository,
        countryCounts = countryCounts,
        invitationService = invitationService,
        tripDeletionService = tripDeletionService,
        notificationRepository = notificationRepository,
        accountSignOut = accountSignOut,
    )
  }
}

@Composable
private fun RoamigoNavigation(
    voteRepository: VoteRepository,
    friendRepository: FriendRepository,
    tripRepository: TripRepository,
    activityRepository: ActivityRepository,
    suggestionVoteRepository: SuggestionVoteRepository,
    userRepository: UserRepository,
    navController: NavHostController,
    authRepository: AuthRepository,
    credentialManager: CredentialManager?,
    destinationRepository: DestinationRepository,
    photoRepository: PhotoRepository,
    connectivityRepository: ConnectivityRepository?,
    tripSyncRepository: TripSyncRepository?,
    locationRepository: LocationRepository,
    placeRepository: PlaceRepository?,
    weatherRepository: WeatherRepository?,
    placePhotoRepository: PlacePhotoRepository?,
    popularPlaceRepository: PopularPlaceRepository?,
    countryCounts: VisitedCountryCounts,
    invitationService: TripInvitationService,
    tripDeletionService: TripDeletionService,
    notificationRepository: NotificationRepository,
    accountSignOut: AccountSignOut,
) {
  val context = LocalContext.current
  val manager = credentialManager ?: remember(context) { CredentialManager.create(context) }
  // Restore independently of the start destination, without delaying navigation.
  viewModel<LocationSharingRestoreViewModel>(
      factory =
          LocationSharingRestoreViewModel.factory(
              locationRepository = locationRepository,
              authRepository = authRepository,
          )
  )
  // Keep the Undo window when the user leaves the activity form or the trip screen.
  val activityRemovals: ActivityRemovalViewModel =
      viewModel(factory = ActivityRemovalViewModel.factory(activityRepository, authRepository))
  val scope = rememberCoroutineScope()
  // Profile and the new-intent listener's lookup of Profile's ViewModel share this, so both build
  // that ViewModel the same way.
  val endProfileSession = accountSessionEnd(accountSignOut, authRepository, manager)
  // MainActivity is singleTop, so a link opened while the app is running arrives as a new intent
  // on the same activity. The navigation graph only follows it when it is told about it.
  val hostActivity = LocalActivity.current as? ComponentActivity
  // An invitation opened while signed out, or received while signing out, is kept and followed
  // once the user has signed in. If that sign-out fails, or the process dies during it, Profile
  // settles back in the signed-in state and the invitation opens then, so it never waits for a
  // sign-in that could be by another account. A sign-out can fail after the account was already
  // signed out; the invitation is then dropped rather than kept for whoever signs in next.
  var pendingJoinToken by rememberSaveable { mutableStateOf<String?>(null) }
  DisposableEffect(navController, hostActivity) {
    val listener =
        Consumer<Intent> { intent ->
          // A link from another app comes with FLAG_ACTIVITY_NEW_TASK, and handleDeepLink then
          // rebuilds the back stack. The app is running, so the join screen opens on top instead.
          // The token is not checked here, as for a link that starts the app: the server answers
          // "invalid" for a truncated one, so the user sees the same result either way.
          val link = intent.data
          if (
              link?.scheme.equals(InvitationLinks.SCHEME, ignoreCase = true) &&
                  link?.host.equals(InvitationLinks.HOST, ignoreCase = true)
          ) {
            link
                ?.lastPathSegment
                ?.takeIf { it.isNotBlank() }
                ?.let { token ->
                  // Opening Join over Profile while signing out would stop Profile from reacting
                  // when the sign-out completes, leaving the user signed out on Join.
                  if (
                      isSigningOutFromProfile(
                          navController,
                          authRepository,
                          notificationRepository,
                          locationRepository,
                          endProfileSession,
                      )
                  ) {
                    pendingJoinToken = token
                  } else {
                    navController.navigate(Route.join(token)) { launchSingleTop = true }
                  }
                }
          }
        }
    hostActivity?.addOnNewIntentListener(listener)
    onDispose { hostActivity?.removeOnNewIntentListener(listener) }
  }
  // The trip whose invitation sheet is open, and whether the "join with a code" dialog is.
  var inviteTripId by rememberSaveable { mutableStateOf<String?>(null) }
  var joinCodeOpen by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(authRepository, userRepository) {
    if (authRepository.getCurrentUser() != null) {
      publishProfileSafely(userRepository)
    }
  }
  // Bottom-bar destinations are defined once so every screen switches tabs the same way.
  val onMapClick: () -> Unit = { navigateRoot(navController, Route.TRIP_OVERVIEW_MAP) }
  val onFriendsClick: () -> Unit = { navigateRoot(navController, Route.FRIENDS) }
  val onTripsClick: () -> Unit = { navController.popBackStack(Route.TRIPS, inclusive = false) }
  val startDestination =
      remember(authRepository) {
        if (authRepository.getCurrentUser() == null) Route.AUTHENTICATION else Route.TRIPS
      }
  NavHost(navController = navController, startDestination = startDestination) {
    composable(Route.PERMISSIONS) {
      PermissionsScreen(
          onContinue = {
            navController.navigate(Route.TRIPS) {
              popUpTo(Route.PERMISSIONS) { inclusive = true }
              launchSingleTop = true
            }
            pendingJoinToken?.let { token ->
              pendingJoinToken = null
              navController.navigate(Route.join(token))
            }
          }
      )
    }
    composable(Route.AUTHENTICATION) {
      AuthenticationRoute(
          authRepository = authRepository,
          credentialManager = credentialManager,
          onSignedIn = {
            scope.launch { publishProfileSafely(userRepository) }

            // Back from trips must not return to authentication or permissions.
            navController.navigate(Route.PERMISSIONS) {
              popUpTo(Route.AUTHENTICATION) { inclusive = true }
              launchSingleTop = true
            }
          },
      )
    }
    composable(Route.TRIPS) { entry ->
      val refreshRequested by
          entry.savedStateHandle.getStateFlow(TRIP_CREATED_KEY, false).collectAsState()
      TripsRoute(
          refreshRequested = refreshRequested,
          onRefreshConsumed = { entry.savedStateHandle[TRIP_CREATED_KEY] = false },
          onMapClick = onMapClick,
          tripRepository = tripRepository,
          userRepository = userRepository,
          destinationRepository = destinationRepository,
          authRepository = authRepository,
          weatherRepository = weatherRepository,
          onInviteTrip = { tripId -> inviteTripId = tripId },
          onJoinClick = { joinCodeOpen = true },
          onNewTripClick = { navController.navigate(Route.NEW_TRIP) },
          onProfileClick = { navController.navigate(Route.PROFILE) },
          onFriendsClick = onFriendsClick,
          onHistoryClick = {
            navController.navigate(Route.TRIP_HISTORY) { launchSingleTop = true }
          },
          onOpenTrip = { tripId -> navController.navigate(Route.tripDetails(tripId)) },
      )
    }
    composable(Route.VOTE) { entry ->
      val tripId = entry.tripId()
      val voteId = entry.voteId()
      SignedIn(authRepository, navController) { userId ->
        val store = viewModel<TripScopeStore>(factory = TripScopeStore.factory(authRepository))
        val session by store.session.collectAsStateWithLifecycle()
        if (session.userId != userId) return@SignedIn
        key(session) {
          CompositionLocalProvider(
              LocalViewModelStoreOwner provides store.ownerFor(tripId, entry)
          ) {
            VoteRoute(
                userRepository = userRepository,
                voteRepository = voteRepository,
                tripId = tripId,
                voteId = voteId,
                currentUserId = userId,
                onBack = dropUnlessResumed { navController.popBackStack() },
                readOnly = entry.isReadOnly(),
            )
          }
        }
      }
    }
    composable(Route.NEW_VOTE) { entry ->
      val tripId = entry.tripId()
      SignedIn(authRepository, navController) { userId ->
        // Ignores a second back or save during the exit animation, which would also pop the trip.
        val leave = dropUnlessResumed { navController.popBackStack() }
        CreateVoteRoute(
            voteRepository = voteRepository,
            tripId = tripId,
            currentUserId = userId,
            onBack = leave,
            onVoteCreated = { leave() },
        )
      }
    }
    composable(Route.NEW_ACTIVITY) { entry ->
      val tripId = entry.tripId()
      val trip = remember(entry) { entry.activityFormTrip() }
      val day = remember(entry) { entry.activityFormDay() }
      val places = rememberPlaceRepository(placeRepository)
      SignedIn(authRepository, navController) {
        // Ignores a second ✕ or back during the exit animation, which would also pop the trip.
        val leave = dropUnlessResumed { navController.popBackStack() }
        ActivityFormRoute(
            activityRepository = activityRepository,
            tripRepository = tripRepository,
            placeRepository = places,
            mode = ActivityFormMode.Create(tripId, defaultDate = day),
            trip = trip,
            onClose = leave,
            onActivitySaved = { leave() },
            placePhotos = placePhotoRepository,
            popularPlaces = popularPlaceRepository,
            connectivityRepository = connectivityRepository,
        )
      }
    }
    composable(Route.NEW_SUGGESTION) { entry ->
      SuggestionDestination(
          entry,
          navController,
          authRepository,
          tripRepository,
          suggestionVoteRepository,
          rememberPlaceRepository(placeRepository),
      )
    }
    composable(Route.EDIT_ACTIVITY) { entry ->
      val tripId = entry.tripId()
      val activityId = entry.activityId()
      val trip = remember(entry) { entry.activityFormTrip() }
      val places = rememberPlaceRepository(placeRepository)
      val undoWindow = activityRemovalUndoWindowMillis()
      SignedIn(authRepository, navController) {
        val leave = dropUnlessResumed { navController.popBackStack() }
        EditActivityRoute(
            activityRepository = activityRepository,
            tripRepository = tripRepository,
            placeRepository = places,
            tripId = tripId,
            activityId = activityId,
            trip = trip,
            onClose = leave,
            onActivitySaved = { leave() },
            onActivityDeleted = { activity ->
              activityRemovals.remove(
                  PendingActivityRemoval(tripId, activity.uid, activity.name),
                  undoWindow,
              )
              leave()
            },
        )
      }
    }
    composable(Route.MEMBERS) { entry ->
      val tripId = entry.tripId()
      SignedIn(authRepository, navController) { userId ->
        TripMembersRoute(
            tripId = tripId,
            currentUserId = userId,
            tripRepository = tripRepository,
            userRepository = userRepository,
            invitationService = invitationService,
            onBack = dropUnlessResumed { navController.popBackStack() },
            onInviteClick = { inviteTripId = tripId },
            // The profile source may not know the signed-in user; their account name does.
            currentUserName = authRepository.getCurrentUser()?.displayName,
            deletionService = tripDeletionService,
            onTripDeleted = {
              requestTripsRefresh(navController)
              leaveForTrips(navController)
            },
        )
      }
    }
    composable(Route.FRIENDS) {
      SignedIn(authRepository, navController) { userId ->
        FriendsRoute(
            friendRepository = friendRepository,
            userRepository = userRepository,
            authRepository = authRepository,
            currentUserId = userId,
            onSessionEnded = { redirectToAuthentication(navController) },
            onTripsClick = onTripsClick,
            onMapClick = onMapClick,
            onAddFriendClick = { navController.navigate(Route.FRIENDS_SEARCH) },
            tripRepository = tripRepository,
        )
      }
    }

    composable(Route.FRIENDS_SEARCH) {
      SignedIn(authRepository, navController) { userId ->
        FriendsSearchRoute(
            userRepository = userRepository,
            friendRepository = friendRepository,
            authRepository = authRepository,
            currentUserId = userId,
            onBack = dropUnlessResumed { navController.popBackStack() },
            onSessionEnded = { redirectToAuthentication(navController) },
        )
      }
    }
    composable(Route.PROFILE) {
      ProfileRoute(
          authRepository = authRepository,
          notificationRepository = notificationRepository,
          locationRepository = locationRepository,
          onNotificationsClick =
              dropUnlessResumed {
                navController.navigate(Route.NOTIFICATIONS) { launchSingleTop = true }
              },
          endSession = endProfileSession,
          onSignedOut = {
            navController.navigate(Route.AUTHENTICATION) {
              popUpTo(navController.graph.id)
              launchSingleTop = true
            }
          },
          onStillSignedIn = {
            pendingJoinToken?.let { token ->
              pendingJoinToken = null
              if (authRepository.getCurrentUser() != null) {
                navController.navigate(Route.join(token)) { launchSingleTop = true }
              }
            }
          },
          onTripsClick = onTripsClick,
          onMapClick = onMapClick,
          onFriendsClick = onFriendsClick,
          onIncomingInvitationsClick =
              dropUnlessResumed {
                navController.navigate(Route.INCOMING_INVITATIONS) { launchSingleTop = true }
              },
      )
    }

    composable(Route.NOTIFICATIONS) {
      SignedIn(authRepository, navController) { userId ->
        NotificationsRoute(
            notificationRepository = notificationRepository,
            authRepository = authRepository,
            currentUserId = userId,
            onBack = dropUnlessResumed { navController.popBackStack() },
            onSessionEnded = { redirectToAuthentication(navController) },
            onOpenNotification = { notification ->
              openNotification(
                  navController,
                  authRepository,
                  userId,
                  notification,
              )
            },
        )
      }
    }

    composable(Route.INCOMING_INVITATIONS) { entry ->
      IncomingInvitationsDestination(
          entry = entry,
          navController = navController,
          authRepository = authRepository,
          invitationService = invitationService,
      )
    }

    composable(Route.TRIP_HISTORY) { entry ->
      TripHistoryRoute(
          tripRepository = tripRepository,
          countryCounts = countryCounts,
          sharedOwner = entry,
          onBackClick = dropUnlessResumed { navController.popBackStack() },
          onMapClick = onMapClick,
          onTripsClick = onTripsClick,
          onOpenTrip = { tripId ->
            navController.navigate(Route.tripDetails(tripId, readOnly = true))
          },
          onOpenWorldMapClick = {
            navController.navigate(Route.EXPLORED_WORLD) { launchSingleTop = true }
          },
          onFriendsClick = onFriendsClick,
      )
    }

    composable(Route.EXPLORED_WORLD) { entry ->
      val historyEntry = remember(entry) { navController.getBackStackEntry(Route.TRIP_HISTORY) }

      ExploredWorldRoute(
          tripRepository = tripRepository,
          countryCounts = countryCounts,
          sharedOwner = historyEntry,
          onBackClick = dropUnlessResumed { navController.popBackStack() },
      )
    }

    @Composable
    fun TripDetailsDestination(
        entry: NavBackStackEntry,
        markHighlightedVoteRead: (() -> Unit)? = null,
    ) {
      val tripId = entry.tripId()
      val fromHistory = entry.isReadOnly()
      val suggestionAuthor by
          entry.savedStateHandle
              .getStateFlow<String?>(SUGGESTION_CREATED_KEY, null)
              .collectAsStateWithLifecycle()
      TripRoute(
          tripId = tripId,
          entryOwner = entry,
          fromHistory = fromHistory,
          openMap = entry.opensMap(),
          highlightedVoteId = entry.highlightedVoteId(),
          onHighlightedVoteVisible = suggestionAwareVoteRead(entry, markHighlightedVoteRead),
          onVotesTabSelected = {
            if (markHighlightedVoteRead != null) {
              entry.savedStateHandle[SUGGESTION_RETURN_KEY] = false
            }
          },
          authRepository = authRepository,
          tripRepository = tripRepository,
          activityRepository = activityRepository,
          userRepository = userRepository,
          voteRepository = voteRepository,
          photoRepository = photoRepository,
          connectivityRepository = connectivityRepository,
          locationRepository = locationRepository,
          tripSyncRepository = tripSyncRepository,
          weatherRepository = weatherRepository,
          placePhotoRepository = placePhotoRepository,
          onBack = dropUnlessResumed { navController.leaveTripDetails(entry) },
          onAuthenticationRequired = { redirectToAuthentication(navController) },
          onOpenVote = { voteId, readOnly ->
            navController.navigate(Route.vote(tripId, voteId, readOnly))
          },
          onCreateVote = { navController.navigate(Route.newVote(tripId)) },
          onCreateActivity = { trip, day ->
            navController.openTripForm(entry, Route.newActivity(tripId, trip, day))
          },
          consumeSuggestionResult =
              suggestionAuthor?.let { { consumeSuggestionResult(entry, authRepository, context) } },
          onCreateSuggestion = { trip, author ->
            openSuggestionForm(entry, navController, author, trip)
          },
          onEditActivity = { trip, activityId ->
            navController.openTripForm(entry, Route.editActivity(tripId, activityId, trip))
          },
          activityRemovals = activityRemovals,
          onMembersClick = { navController.navigate(Route.members(tripId)) },
          onInviteClick = { inviteTripId = tripId },
          onTripsClick = onTripsClick,
          onMapClick = onMapClick,
          onFriendsClick = onFriendsClick,
      )
    }
    composable(Route.TRIP_DETAILS) { TripDetailsDestination(it) }
    composable(Route.TRIP_DETAILS_FOR_VOTE) { entry ->
      TripDetailsDestination(
          entry,
          voteNotificationReadAction(entry, navController, notificationRepository, authRepository),
      )
    }

    composable(Route.TRIP_READY) { entry ->
      val id = entry.tripId()
      val photo by
          entry.savedStateHandle.getStateFlow<Bundle?>("ready_photo", null).collectAsState()
      fun openTrip(openMap: Boolean) {
        navController.navigate(Route.tripDetails(id, openMap = openMap)) {
          popUpTo(Route.TRIP_READY) { inclusive = true }
          launchSingleTop = true
        }
      }
      TripReadyRoute(
          tripRepository = tripRepository,
          tripId = id,
          photo = photo,
          onInviteClick = { inviteTripId = id },
          onShareLocationClick = { openTrip(openMap = true) },
          onOpenItineraryClick = { openTrip(openMap = false) },
          // Repeated taps must not start another navigation while this screen is leaving.
          onBackToTripsClick = dropUnlessResumed { leaveForTrips(navController) },
          currentUserId = authRepository.getCurrentUser()?.uid.orEmpty(),
      )
    }

    composable(
        Route.JOIN,
        deepLinks =
            listOf(
                navDeepLink {
                  uriPattern = "${InvitationLinks.SCHEME}://${InvitationLinks.HOST}/{token}"
                }
            ),
    ) { entry ->
      val token = entry.token()
      if (authRepository.getCurrentUser() == null) {
        LaunchedEffect(token) {
          pendingJoinToken = token
          redirectToAuthentication(navController)
        }
      } else {
        JoinTripRoute(
            token = token,
            service = invitationService,
            onJoined = { tripId ->
              // The join screen is removed, not the trips list below it, which can be missing (a
              // link
              // opened while Permissions was showing). Otherwise back would return to a joined
              // screen that joins again.
              // Trips home does not know the trip yet. Creating a trip refreshes it the same way.
              requestTripsRefresh(navController)
              navController.navigate(Route.tripDetails(tripId)) {
                popUpTo(Route.JOIN) { inclusive = true }
                launchSingleTop = true
              }
            },
            onClose =
                dropUnlessResumed {
                  if (!navController.popBackStack()) {
                    navController.navigate(Route.TRIPS) { launchSingleTop = true }
                  }
                },
        )
      }
    }

    composable(Route.NEW_TRIP) { entry ->
      CreateTripRoute(
          tripRepository = tripRepository,
          destinationRepository = destinationRepository,
          savedStateHandle = entry.savedStateHandle,
          onClose = dropUnlessResumed { navController.popBackStack() },
          onSignIn = {
            navController.navigate(Route.AUTHENTICATION) {
              popUpTo(Route.TRIPS) { inclusive = true }
              launchSingleTop = true
            }
          },
          onTripCreated = { tripId, photo ->
            requestTripsRefresh(navController)
            navController.navigate(Route.tripReady(tripId)) {
              popUpTo(Route.NEW_TRIP) { inclusive = true }
              launchSingleTop = true
            }
            if (photo != null) {
              navController.currentBackStackEntry
                  ?.savedStateHandle
                  ?.set(
                      "ready_photo",
                      Bundle().apply {
                        putString("url", photo.imageUrl)
                        putString("creator", photo.creator)
                        putString("source", photo.sourceUrl)
                        putString("license", photo.license)
                        putString("licenseUrl", photo.licenseUrl)
                        putString("title", photo.title)
                        putString("credit", photo.credit)
                      },
                  )
            }
          },
      )
    }

    composable(Route.TRIP_OVERVIEW_MAP) {
      TripOverviewMapRoute(
          tripRepository = tripRepository,
          onMarkerClick = { tripId ->
            navController.navigate(Route.tripDetails(tripId, openMap = true))
          },
          onTripsClick = onTripsClick,
          onMapClick = {},
          onFriendsClick = onFriendsClick,
          destinationRepository = destinationRepository,
      )
    }
  }
  // After the NavHost, so that it is asked first (the last handler added is).
  IgnoreSystemBackWhileNavigating(navController)
  inviteTripId?.let { tripId ->
    DirectInvitationSheetRoute(
        tripId = tripId,
        service = invitationService,
        friendRepository = friendRepository,
        tripRepository = tripRepository,
        userRepository = userRepository,
        authRepository = authRepository,
        onDismiss = { inviteTripId = null },
    )
  }
  if (joinCodeOpen) {
    JoinWithCodeDialog(
        onSubmit = { token ->
          joinCodeOpen = false
          navController.navigate(Route.join(token))
        },
        onDismiss = { joinCodeOpen = false },
    )
  }
}

/**
 * Ignores the system Back while a screen is still arriving or leaving. The Back buttons already
 * ignore a tap then ([dropUnlessResumed]), but the system Back goes to the NavHost's own handler,
 * which pops again for each press and so could leave two screens at once.
 *
 * The handler is switched by navigation and lifecycle events and not by composition, so it is up to
 * date at the moment of a press even when no frame has been drawn since the last one.
 */
@Composable
private fun IgnoreSystemBackWhileNavigating(navController: NavHostController) {
  val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher ?: return
  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(navController, dispatcher, lifecycleOwner) {
    // Added after the NavHost's own handler, so it is asked first (the last one added is).
    val ignoreBack =
        object : OnBackPressedCallback(false) {
          override fun handleOnBackPressed() = Unit
        }
    var watched: NavBackStackEntry? = null
    val resumed = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) ignoreBack.isEnabled = false
    }
    val onDestination = NavController.OnDestinationChangedListener { controller, _, _ ->
      watched?.lifecycle?.removeObserver(resumed)
      // The controller only reports a destination that has an entry on the back stack.
      val entry = controller.currentBackStackEntry!!
      watched = entry
      ignoreBack.isEnabled = entry.lifecycle.currentState != Lifecycle.State.RESUMED
      entry.lifecycle.addObserver(resumed)
    }
    dispatcher.addCallback(lifecycleOwner, ignoreBack)
    navController.addOnDestinationChangedListener(onDestination)
    onDispose {
      navController.removeOnDestinationChangedListener(onDestination)
      watched?.lifecycle?.removeObserver(resumed)
      ignoreBack.remove()
    }
  }
}

/** Returns [injected], or the app-wide place repository when none was injected. */
@Composable
private fun rememberPlaceRepository(injected: PlaceRepository?): PlaceRepository {
  val context = LocalContext.current
  return injected
      ?: remember(context) { (context.applicationContext as RoamigoApplication).placeRepository }
}

private fun NavHostController.leaveTripDetails(entry: NavBackStackEntry) {
  if (currentBackStackEntry != entry) return
  if (entry.isReadOnly()) popBackStack() else popBackStack(Route.TRIPS, inclusive = false)
}

private fun NavHostController.openTripForm(
    origin: NavBackStackEntry,
    route: String,
): NavBackStackEntry? {
  // A second tap during the transition would stack another form above the first one.
  if (currentBackStackEntry != origin) return null
  navigate(route)
  return currentBackStackEntry
}

private fun openSuggestionForm(
    origin: NavBackStackEntry,
    navController: NavHostController,
    author: String,
    trip: ActivityFormTrip,
) {
  val form =
      navController.openTripForm(origin, Route.newSuggestion(origin.tripId(), trip)) ?: return
  // Persist the opening account and entry rather than inferring them during restoration.
  form.savedStateHandle[SUGGESTION_ORIGIN_KEY] = origin.id
  form.savedStateHandle[SUGGESTION_AUTHOR_KEY] = author
}

@Composable
private fun suggestionAwareVoteRead(
    entry: NavBackStackEntry,
    markRead: (() -> Unit)?,
): (() -> Unit)? {
  if (markRead == null) return null
  val suppressed = entry.savedStateHandle.getStateFlow(SUGGESTION_RETURN_KEY, false)
  val returningFromSuggestion by suppressed.collectAsStateWithLifecycle()
  if (returningFromSuggestion) return null
  return { if (!suppressed.value) markRead() }
}

@Composable
private fun SuggestionDestination(
    entry: NavBackStackEntry,
    navController: NavHostController,
    authRepository: AuthRepository,
    tripRepository: TripRepository,
    repository: SuggestionVoteRepository,
    places: PlaceRepository,
) {
  val tripId = entry.tripId()
  val trip = remember(entry) { entry.activityFormTrip() }
  val session =
      SuggestionFormSession(
          authRepository,
          tripRepository,
          entry.savedStateHandle.get<String>(SUGGESTION_AUTHOR_KEY),
          readOnly = suggestionOrigin(entry, navController)?.isReadOnly() == true,
      )
  val leave = dropUnlessResumed {
    if (navController.currentBackStackEntry == entry) {
      val returnedToTrip =
          suggestionOrigin(entry, navController) != null && navController.popBackStack()
      if (!returnedToTrip) leaveForTrips(navController)
    }
  }
  SuggestionFormRoute(
      repository = repository,
      placeRepository = places,
      tripId = tripId,
      trip = trip,
      session = session,
      onClose = leave,
      isCurrent = { navController.currentBackStackEntry == entry },
      onAccountInvalidated = leaveInvalidSuggestion(navController, authRepository),
      onSaved = {
        // A confirmed write without a matching origin must not notify another trip.
        suggestionOrigin(entry, navController)?.let {
          it.savedStateHandle[SUGGESTION_CREATED_KEY] = session.userId
          // The automatic return to Votes is independent of the notification read action.
          if (it.destination.route == Route.TRIP_DETAILS_FOR_VOTE) {
            it.savedStateHandle[SUGGESTION_RETURN_KEY] = true
          }
        }
        leave()
      },
  )
}

private fun leaveInvalidSuggestion(
    navController: NavHostController,
    authRepository: AuthRepository,
): () -> Unit = {
  if (authRepository.getCurrentUser() == null) redirectToAuthentication(navController)
  else leaveForTrips(navController)
}

private fun consumeSuggestionResult(
    entry: NavBackStackEntry,
    authRepository: AuthRepository,
    context: Context,
): Boolean {
  val author = entry.savedStateHandle.get<String>(SUGGESTION_CREATED_KEY) ?: return false
  entry.savedStateHandle[SUGGESTION_CREATED_KEY] = null
  if (authRepository.getCurrentUser()?.uid != author) return false
  // Selecting Votes takes the Plan tab's Undo snackbar host out of composition.
  Toast.makeText(context, R.string.suggestion_added, Toast.LENGTH_SHORT).show()
  return true
}

private fun suggestionOrigin(entry: NavBackStackEntry, navController: NavController) =
    navController.previousBackStackEntry?.takeIf {
      it.id == entry.savedStateHandle.get<String>(SUGGESTION_ORIGIN_KEY) &&
          it.tripIdOrNull() == entry.tripId() &&
          (it.destination.route == Route.TRIP_DETAILS ||
              it.destination.route == Route.TRIP_DETAILS_FOR_VOTE)
    }

private fun leaveForTrips(navController: NavHostController) {
  if (!navController.popBackStack(Route.TRIPS, inclusive = false)) {
    navController.navigate(Route.TRIPS) {
      popUpTo(navController.graph.id)
      launchSingleTop = true
    }
  }
}

@Composable
private fun IncomingInvitationsDestination(
    entry: NavBackStackEntry,
    navController: NavHostController,
    authRepository: AuthRepository,
    invitationService: TripInvitationService,
) {
  SignedIn(authRepository, navController) { userId ->
    // Keep an in-flight response and its recovery when the invitation destination is popped.
    val owner =
        remember(entry) {
          try {
            navController.getBackStackEntry(Route.TRIPS)
          } catch (_: IllegalArgumentException) {
            null
          }
        }
    if (owner == null) {
      // A restored or malformed stack without Trips cannot own a recipient operation.
      LaunchedEffect(entry) {
        if (navController.currentBackStackEntry == entry) leaveForTrips(navController)
      }
      return@SignedIn
    }
    val refreshHandle = owner.savedStateHandle
    val model: IncomingInvitationsViewModel =
        viewModel(
            viewModelStoreOwner = owner,
            key = "incoming_invitations_$userId",
            factory =
                IncomingInvitationsViewModel.factory(userId, invitationService, authRepository) {
                  refreshHandle[TRIP_CREATED_KEY] = true
                },
        )
    IncomingInvitationsRoute(
        sharedModel = model,
        service = invitationService,
        authRepository = authRepository,
        currentUserId = userId,
        onBack = dropUnlessResumed { navController.popBackStack() },
        onSessionEnded = {
          if (navController.currentBackStackEntry == entry) {
            redirectToAuthentication(navController)
          }
        },
        onAccepted = { tripId ->
          if (
              authRepository.getCurrentUser()?.uid == userId &&
                  navController.currentBackStackEntry == entry
          ) {
            navController.navigate(Route.tripDetails(tripId)) {
              popUpTo(Route.TRIPS)
              launchSingleTop = true
            }
          }
        },
    )
  }
}

/**
 * Shows [content] for the signed-in user, or sends the user to authentication when the session is
 * gone, so routes that need an account do not each repeat the check.
 */
@Composable
private fun SignedIn(
    authRepository: AuthRepository,
    navController: NavHostController,
    content: @Composable (userId: String) -> Unit,
) {
  val userId = authRepository.getCurrentUser()?.uid
  if (userId == null) {
    LaunchedEffect(Unit) { redirectToAuthentication(navController) }
  } else {
    content(userId)
  }
}

private fun redirectToAuthentication(navController: NavHostController) {
  navController.navigate(Route.AUTHENTICATION) {
    popUpTo(navController.graph.id)
    launchSingleTop = true
  }
}

/** Signs the account out, then clears its saved credentials, within [accountSignOut]. */
private fun accountSessionEnd(
    accountSignOut: AccountSignOut,
    authRepository: AuthRepository,
    credentialManager: CredentialManager,
): suspend () -> Result<Unit> = {
  accountSignOut.end {
    authRepository.signOut().getOrThrow()
    try {
      credentialManager.clearCredentialState(ClearCredentialStateRequest())
    } catch (e: ClearCredentialException) {
      Log.w("RoamigoApp", "Could not clear credential state", e)
    }
  }
}

private fun navigateRoot(navController: NavHostController, route: String) {
  navController.navigate(route) {
    popUpTo(Route.TRIPS)
    launchSingleTop = true
  }
}

/**
 * Whether Profile is on screen with a sign-out in progress or just completed. The state itself is
 * read by [isProfileSigningOut], which owns the coupling to Profile's ViewModel.
 */
private fun isSigningOutFromProfile(
    navController: NavHostController,
    authRepository: AuthRepository,
    notificationRepository: NotificationRepository,
    locationRepository: LocationRepository,
    endSession: suspend () -> Result<Unit>,
): Boolean {
  // NavHost sets the graph first, so an entry is expected; without one, opening Join is safe.
  val entry = navController.currentBackStackEntry ?: return false
  if (entry.destination.route != Route.PROFILE) return false
  return isProfileSigningOut(
      entry,
      authRepository,
      notificationRepository,
      locationRepository,
      endSession,
  )
}

/** Makes the signed-in account's pending request indicator available across app destinations. */
@Composable
private fun ProvidePendingFriendRequests(
    authRepository: AuthRepository,
    friendRepository: FriendRepository,
    content: @Composable () -> Unit,
) {
  val model: PendingFriendRequestsViewModel =
      viewModel(factory = PendingFriendRequestsViewModel.factory(authRepository, friendRepository))
  val hasPendingFriendRequests by model.hasPending.collectAsStateWithLifecycle()
  CompositionLocalProvider(
      LocalHasPendingFriendRequests provides hasPendingFriendRequests,
      content = content,
  )
}

private suspend fun publishProfileSafely(userRepository: UserRepository) {
  try {
    userRepository.publishCurrentUser()
  } catch (error: CancellationException) {
    throw error
  } catch (error: Exception) {
    Log.w("RoamigoApp", "Could not publish user directory profile", error)
  }
}

/** The account that opened the form, stored on the suggestion form entry. */
internal const val SUGGESTION_AUTHOR_KEY = "suggestion_author"

/** The originating trip entry ID, stored on the suggestion form entry. */
internal const val SUGGESTION_ORIGIN_KEY = "suggestion_origin"

/** The author of the saved suggestion, stored on the trip entry until confirmation is consumed. */
internal const val SUGGESTION_CREATED_KEY = "suggestion_created"

/**
 * Stored on the notification trip entry so the automatic return to Votes leaves its highlighted
 * notification unread until the user explicitly selects Votes.
 */
internal const val SUGGESTION_RETURN_KEY = "suggestion_return"

/** The saved-state key that asks Trips home to reload, after a trip was created or joined. */
private const val TRIP_CREATED_KEY = "trip_created"
private const val VOTE_NOTIFICATION_CONTEXT = "vote_notification_context"

private data class OpenedVoteNotification(val notificationId: String, val userId: String) :
    Serializable

private fun openNotification(
    navController: NavController,
    authRepository: AuthRepository,
    userId: String,
    notification: Notification,
) {
  // The account can switch before the inbox's auth observer clears its rows.
  if (
      authRepository.getCurrentUser()?.uid != userId ||
          navController.currentDestination?.route != Route.NOTIFICATIONS
  )
      return

  when (val event = notification.event) {
    is NotificationEvent.TripVoteCreated ->
        openVoteNotification(
            navController,
            userId,
            notification.uid,
            event,
        )

    is NotificationEvent.TripInvitationReceived ->
        navController.navigate(Route.INCOMING_INVITATIONS) { launchSingleTop = true }
  }
}

private fun openVoteNotification(
    navController: NavController,
    userId: String,
    notificationId: String,
    vote: NotificationEvent.TripVoteCreated,
) {
  navController.navigate(Route.tripDetailsForVote(vote.tripId, vote.voteId))

  navController
      .getBackStackEntry(Route.TRIP_DETAILS_FOR_VOTE)
      .savedStateHandle[VOTE_NOTIFICATION_CONTEXT] = OpenedVoteNotification(notificationId, userId)
}

@Composable
private fun voteNotificationReadAction(
    entry: NavBackStackEntry,
    navController: NavController,
    notificationRepository: NotificationRepository,
    authRepository: AuthRepository,
): (() -> Unit)? {
  val notification by
      entry.savedStateHandle
          .getStateFlow<OpenedVoteNotification?>(VOTE_NOTIFICATION_CONTEXT, null)
          .collectAsStateWithLifecycle()
  val opened = notification ?: return null
  // The inbox stays on the back stack when it opens a vote notification.
  val inboxEntry = remember(entry) { navController.getBackStackEntry(Route.NOTIFICATIONS) }
  val inbox = inboxViewModel(notificationRepository, authRepository, opened.userId, inboxEntry)
  return { inbox.markAsReadAfterViewing(opened.notificationId) }
}

/**
 * Asks Trips home to reload. Trips home is missing from the back stack only when a link was opened
 * while Permissions was still showing; it then loads fresh when it is opened.
 */
private fun requestTripsRefresh(navController: NavHostController) {
  try {
    navController.getBackStackEntry(Route.TRIPS).savedStateHandle[TRIP_CREATED_KEY] = true
  } catch (_: IllegalArgumentException) {
    // Trips home is not on the back stack.
  }
}
