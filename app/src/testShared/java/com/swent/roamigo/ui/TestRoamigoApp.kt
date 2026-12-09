// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.credentials.CredentialManager
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.destination.DestinationRepository
import com.swent.roamigo.model.friends.FriendRepository
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.location.LocationRepository
import com.swent.roamigo.model.notification.FakeNotificationRepository
import com.swent.roamigo.model.notification.NotificationRepository
import com.swent.roamigo.model.photo.FakePhotoRepository
import com.swent.roamigo.model.photo.PhotoRepository
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.trip.FakeTripDeletionService
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TripDeletionService
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.model.trip.inviting.FakeTripInvitationService
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.ui.heatmap.VisitedCountryCounts

/**
 * [RoamigoApp] with in-memory data sources, so a test only passes the ones it is about. The fakes
 * live here, not in [RoamigoApp], so the production app can never fall back to sample data.
 * [authRepository] has no default so that no test can reach the real Firebase Authentication.
 * When supplying an [activityRepository], also supply the matching [suggestionVoteRepository].
 */
@Composable
internal fun TestRoamigoApp(
    voteRepository: VoteRepository,
    friendRepository: FriendRepository,
    destinationRepository: DestinationRepository,
    authRepository: AuthRepository,
    tripRepository: TripRepository = remember { FakeTripRepository() },
    activityRepository: ActivityRepository? = null,
    suggestionVoteRepository: SuggestionVoteRepository? = null,
    userRepository: UserRepository = remember { FakeUserRepository(User("alex", "Alex", null)) },
    navController: NavHostController = rememberNavController(),
    credentialManager: CredentialManager? = null,
    photoRepository: PhotoRepository = remember { FakePhotoRepository() },
    connectivityRepository: ConnectivityRepository? = null,
    locationRepository: LocationRepository = remember { FakeLocationRepository() },
    placeRepository: PlaceRepository? = null,
    countryCounts: VisitedCountryCounts = remember { VisitedCountryCounts { emptyMap() } },
    invitationService: TripInvitationService = remember { FakeTripInvitationService() },
    tripDeletionService: TripDeletionService = remember { FakeTripDeletionService() },
    notificationRepository: NotificationRepository = remember { FakeNotificationRepository() },
) {
  val defaultActivities =
      if (activityRepository == null) remember { FakeActivityRepository() } else null
  RoamigoApp(
      voteRepository = voteRepository,
      friendRepository = friendRepository,
      tripRepository = tripRepository,
      activityRepository = activityRepository ?: checkNotNull(defaultActivities),
      suggestionVoteRepository =
          requireNotNull(suggestionVoteRepository ?: defaultActivities) {
            "Provide a suggestion repository with the custom activity repository"
          },
      userRepository = userRepository,
      navController = navController,
      authRepository = authRepository,
      credentialManager = credentialManager,
      destinationRepository = destinationRepository,
      photoRepository = photoRepository,
      connectivityRepository = connectivityRepository,
      locationRepository = locationRepository,
      placeRepository = placeRepository,
      countryCounts = countryCounts,
      invitationService = invitationService,
      tripDeletionService = tripDeletionService,
      notificationRepository = notificationRepository,
  )
}
