// AI assistance was used for trip creation, user directory integration, and live map activities.
package com.swent.roamigo

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.swent.roamigo.model.authentication.FirestoreSession
import com.swent.roamigo.model.country.CachedCountryCodeResolver
import com.swent.roamigo.model.country.DataStoreCountryCodeCache
import com.swent.roamigo.model.country.GeoNamesCountryCodeLookup
import com.swent.roamigo.model.country.VisitedCountryRepository
import com.swent.roamigo.model.friends.FriendRepositoryFirestore
import com.swent.roamigo.model.notification.NotificationRepositoryFirestore
import com.swent.roamigo.model.trip.TripDeletionServiceFunctions
import com.swent.roamigo.model.trip.TripRepositoryFirestore
import com.swent.roamigo.model.trip.activity.ActivityRepositoryFirestore
import com.swent.roamigo.model.trip.activity.OfflineActivityRepository
import com.swent.roamigo.model.trip.inviting.TripInvitationServiceFunctions
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.model.users.CachingUserRepository
import com.swent.roamigo.model.users.UserRepositoryFirestore
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.RoamigoApp
import com.swent.roamigo.ui.heatmap.VisitedCountryCounts
import com.swent.roamigo.ui.theme.RoamigoTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The app's only activity: it hosts the Compose UI and takes the shared repositories from
 * [RoamigoApplication].
 */
class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val app = application as RoamigoApplication
    setContent {
      RoamigoTheme {
        // A surface container using the 'background' color from the theme
        Surface(
            modifier = Modifier.fillMaxSize().semantics { testTag = C.Tag.main_screen_container },
            color = MaterialTheme.colorScheme.background,
        ) {
          FirestoreSessionHost(app.firestoreSession, ::restartAfterFirestoreReset) { database ->
            LaunchedEffect(app) {
              app.authRepository
                  .observeCurrentUser()
                  .map { it?.uid }
                  .distinctUntilChanged()
                  .collect { owner ->
                    if (owner != null) {
                      // Resume saved writes when their owner starts a session.
                      app.photos.scheduler.schedule()
                      app.activityCreationWork.schedule(owner)
                    }
                  }
            }
            RoamigoSession(app, database)
          }
        }
      }
    }
  }

  private fun restartAfterFirestoreReset(error: Throwable?) {
    if (error != null) {
      Log.w("MainActivity", "Could not reset Firestore on sign-out", error)
      Toast.makeText(application, R.string.profile_sign_out_failed, Toast.LENGTH_SHORT).show()
    }
    // A fresh task drops the old navigation state and every ViewModel holding the closed client.
    startActivity(Intent.makeRestartActivityTask(componentName))
  }
}

/** Keeps the activity's saved-state owner until its Firestore client is replaced. */
@Composable
internal fun FirestoreSessionHost(
    session: FirestoreSession,
    onDatabaseReplaced: (Throwable?) -> Unit,
    content: @Composable (FirebaseFirestore) -> Unit,
) {
  // Keep the original client across rotation, including a reset that completes during rotation.
  val host = viewModel { FirestoreHostViewModel(session.binding.value.database) }
  val binding by session.binding.collectAsStateWithLifecycle()
  if (binding.database === host.database) {
    content(host.database)
  } else {
    LaunchedEffect(binding) { onDatabaseReplaced(binding.resetError) }
  }
}

private class FirestoreHostViewModel(val database: FirebaseFirestore) : ViewModel()

@Composable
private fun RoamigoSession(app: RoamigoApplication, database: FirebaseFirestore) {
  val auth = remember { FirebaseAuth.getInstance() }
  val authRepository = app.authRepository
  val tripQueryCache = app.tripQueryCache
  val tripRepository = remember {
    TripRepositoryFirestore(database, tripQueryCache) { authRepository.getCurrentUser()?.uid }
  }
  val remoteActivities =
      remember(database) {
        ActivityRepositoryFirestore(database, tripQueryCache, currentUserId = app::activeUserId)
      }
  val activityRepository =
      remember(remoteActivities, tripRepository) {
        OfflineActivityRepository(
            remote = remoteActivities,
            trips = tripRepository,
            queue = app.activityCreationQueue,
            connectivity = app.connectivityRepository,
            currentUserId = app::activeUserId,
            scheduleSync = app.activityCreationWork::schedule,
        )
      }
  val voteRepository = remember { VoteRepositoryFirestore(database) }
  val friendRepository = remember { FriendRepositoryFirestore(database, auth) }

  val userRepository = remember {
    CachingUserRepository(
        UserRepositoryFirestore(
            database,
            auth,
        )
    )
  }

  val visitedCountryRepository =
      remember(tripRepository) {
        VisitedCountryRepository(
            tripRepository = tripRepository,
            resolver =
                CachedCountryCodeResolver(
                    lookup = GeoNamesCountryCodeLookup(),
                    cache = DataStoreCountryCodeCache(app),
                ),
        )
      }

  val countryCounts =
      remember(visitedCountryRepository) {
        VisitedCountryCounts { visitedCountryRepository.visitCounts() }
      }

  RoamigoApp(
      friendRepository = friendRepository,
      notificationRepository =
          remember {
            NotificationRepositoryFirestore(
                database,
                auth,
            )
          },
      tripRepository = tripRepository,
      activityRepository = activityRepository,
      suggestionVoteRepository = remoteActivities,
      authRepository = authRepository,
      voteRepository = voteRepository,
      destinationRepository = app.destinationRepository,
      photoRepository = app.photos.repository,
      locationRepository = app.locationRepository,
      placeRepository = app.placeRepository,
      countryCounts = countryCounts,
      weatherRepository = app.weatherRepository,
      userRepository = userRepository,
      placePhotoRepository = app.placePhotoRepository,
      popularPlaceRepository = app.popularPlaceRepository,
      invitationService = remember { TripInvitationServiceFunctions() },
      tripDeletionService = remember { TripDeletionServiceFunctions() },
      accountSignOut = app.accountSignOut,
      connectivityRepository = app.connectivityRepository,
      tripSyncRepository = app.tripSyncRepository,
  )
}
