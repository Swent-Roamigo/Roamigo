// AI assistance was used for trip creation, user directory integration, and live map activities.
package com.swent.roamigo

import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.swent.roamigo.model.country.CachedCountryCodeResolver
import com.swent.roamigo.model.country.DataStoreCountryCodeCache
import com.swent.roamigo.model.country.GeoNamesCountryCodeLookup
import com.swent.roamigo.model.country.VisitedCountryRepository
import com.swent.roamigo.model.friends.FriendRepositoryFirestore
import com.swent.roamigo.model.notification.NotificationRepositoryFirestore
import com.swent.roamigo.model.trip.TripRepositoryFirestore
import com.swent.roamigo.model.trip.activity.ActivityRepositoryFirestore
import com.swent.roamigo.model.trip.inviting.TripInvitationServiceFunctions
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.model.users.UserRepositoryFirestore
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.RoamigoApp
import com.swent.roamigo.ui.heatmap.VisitedCountryCounts
import com.swent.roamigo.ui.theme.RoamigoTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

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
          val binding by app.firestoreSession.binding.collectAsStateWithLifecycle()
          LaunchedEffect(binding.database) {
            app.authRepository
                .observeCurrentUser()
                .map { it?.uid }
                .distinctUntilChanged()
                .collect {
                  // Retry photos still on the device when their owner starts a session.
                  if (it != null) app.photos.scheduler.schedule()
                }
          }
          LaunchedEffect(binding) {
            binding.resetError?.let {
              Log.w("MainActivity", "Could not reset Firestore on sign-out", it)
              Toast.makeText(app, R.string.profile_sign_out_failed, Toast.LENGTH_SHORT).show()
            }
          }
          key(binding.database) {
            // Dispose the navigation stack and ViewModels that hold the previous Firestore client.
            CompositionLocalProvider(
                LocalViewModelStoreOwner provides rememberViewModelStoreOwner()
            ) {
              RoamigoSession(app, binding.database)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun RoamigoSession(app: RoamigoApplication, database: FirebaseFirestore) {
  val auth = remember { FirebaseAuth.getInstance() }
  val authRepository = app.authRepository
  val tripQueryCache = app.tripQueryCache
  val tripRepository = remember {
    TripRepositoryFirestore(database, tripQueryCache) { authRepository.getCurrentUser()?.uid }
  }
  val activityRepository =
      remember(authRepository) {
        ActivityRepositoryFirestore(database, tripQueryCache) {
          authRepository.getCurrentUser()?.uid
        }
      }
  val voteRepository = remember { VoteRepositoryFirestore(database) }
  val friendRepository = remember { FriendRepositoryFirestore(database, auth) }

  val userRepository = remember {
    UserRepositoryFirestore(
        database,
        auth,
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
      accountSignOut = app.accountSignOut,
  )
}
