// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip

import android.Manifest
import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.connectivity.FakeConnectivityRepository
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.location.LocationSharingException
import com.swent.roamigo.model.photo.FakePhotoRepository
import com.swent.roamigo.model.photo.PhotoCoordinates
import com.swent.roamigo.model.photo.PhotoModule
import com.swent.roamigo.model.photo.PhotoRepository
import com.swent.roamigo.model.photo.TripPhoto
import com.swent.roamigo.model.photo.tripPhoto
import com.swent.roamigo.model.sync.FakeTripSyncRepository
import com.swent.roamigo.model.sync.TripSentWork
import com.swent.roamigo.model.sync.TripSyncRepository
import com.swent.roamigo.model.sync.TripSyncState
import com.swent.roamigo.model.sync.sentEdits
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripPlanRead
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import com.swent.roamigo.model.trip.activity.ActivitySnapshotSource
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.PayloadActivityRepository
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.model.trip.activity.newSuggestionPair
import com.swent.roamigo.model.trip.activity.toActivity
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteSnapshot
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.model.weather.DailyForecast
import com.swent.roamigo.model.weather.FakeWeatherRepository
import com.swent.roamigo.model.weather.WeatherCondition
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.map.TripMapUiState
import com.swent.roamigo.ui.map.TripMapViewModel
import com.swent.roamigo.ui.map.toTripMarkerUiState
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.itinerary.ActivityRemovalViewModel
import com.swent.roamigo.ui.trip.itinerary.PendingActivityRemoval
import com.swent.roamigo.ui.trip.voting.interactionVote
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Takes every picture successfully and answers permission requests with a grant. */
private class RecordingRegistry : ActivityResultRegistry() {
  val launched = mutableListOf<Pair<ActivityResultContract<*, *>, Any?>>()

  @Suppress("UNCHECKED_CAST")
  override fun <I, O> onLaunch(
      requestCode: Int,
      contract: ActivityResultContract<I, O>,
      input: I,
      options: ActivityOptionsCompat?,
  ) {
    launched += contract to input
    when (contract) {
      is ActivityResultContracts.RequestPermission -> dispatchResult(requestCode, true as O)
      is ActivityResultContracts.TakePicture -> dispatchResult(requestCode, true as O)
    }
  }
}

@RunWith(AndroidJUnit4::class)
class TripRouteTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun staysReadOnlyAcrossTabsUntilTripLoadSucceeds() {
    val auth = signedInAuth()
    composeRule.setContent {
      RoamigoTheme {
        TripRoute(
            tripId = "unavailable-trip",
            fromHistory = false,
            openMap = false,
            authRepository = auth,
            tripRepository = FakeTripRepository(failure = IOException("backend detail")),
            activityRepository = FakeActivityRepository(),
            userRepository = FakeUserRepository(User("member", "Member", null)),
            voteRepository = InMemoryVoteRepository(),
            photoRepository = FakePhotoRepository(composeRule.activity.cacheDir),
            connectivityRepository = FakeConnectivityRepository(),
            locationRepository = FakeLocationRepository(),
            onBack = {},
            onAuthenticationRequired = {},
            onOpenVote = { _, _ -> },
            onCreateVote = {},
            onCreateActivity = { _, _ -> },
            onMembersClick = {},
            onTripsClick = {},
            onMapClick = {},
            onFriendsClick = {},
        )
      }
    }

    composeRule
        .onNodeWithText("We couldn't load the plan. Check your connection and try again.")
        .assertIsDisplayed()
    composeRule.onNodeWithText("Votes").performClick()
    composeRule.onNodeWithText("New vote").assertDoesNotExist()
    composeRule.onNodeWithText("Photos").performClick()
    composeRule.onNodeWithText("Take a photo").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.photos_screen).assertIsDisplayed()
  }

  @Test
  fun tripPhotosAreRequestedOnlyOnceTheMapTabIsOpened() {
    val trip = trip()
    val photoRequests = mutableListOf<String>()
    val photos = countingPhotos(photoRequests)
    composeRule.setContent {
      RoamigoTheme {
        CompositionLocalProvider(LocalInspectionMode provides true) {
          TripRoute(
              tripId = trip.uid,
              fromHistory = false,
              openMap = false,
              authRepository = signedInAuth(),
              tripRepository = FakeTripRepository(trips = listOf(trip)),
              activityRepository = FakeActivityRepository(),
              userRepository = FakeUserRepository(User("member", "Member", null)),
              voteRepository = InMemoryVoteRepository(),
              photoRepository = photos,
              connectivityRepository = FakeConnectivityRepository(),
              locationRepository = FakeLocationRepository(),
              onBack = {},
              onAuthenticationRequired = {},
              onOpenVote = { _, _ -> },
              onCreateVote = {},
              onCreateActivity = { _, _ -> },
              onMembersClick = {},
              onTripsClick = {},
              onMapClick = {},
              onFriendsClick = {},
          )
        }
      }
    }

    composeRule.onNodeWithText(trip.name).assertIsDisplayed()
    composeRule.runOnIdle { assertTrue(photoRequests.isEmpty()) }

    // The trip's tab row comes before the app's bottom bar, which also has a Map item.
    composeRule
        .onAllNodesWithText(composeRule.activity.getString(R.string.trips_nav_map))[0]
        .performClick()
    composeRule.onNodeWithTag(C.Tag.trip_map_map).assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(listOf(trip.uid), photoRequests) }

    composeRule
        .onNodeWithText(composeRule.activity.getString(R.string.trip_details_tab))
        .performClick()
    composeRule
        .onAllNodesWithText(composeRule.activity.getString(R.string.trips_nav_map))[0]
        .performClick()
    composeRule.runOnIdle { assertEquals(listOf(trip.uid), photoRequests) }
  }

  @Test
  fun slowActivitiesDoNotDelayTheHeaderTripActionsOrLocationObservation() {
    val trip = trip()
    val photoRequests = mutableListOf<String>()
    val photos = countingPhotos(photoRequests)
    val pendingActivities = CompletableDeferred<List<Activity>>()
    val activities =
        object : PayloadActivityRepository() {
          override fun observeActivities(tripId: String): Flow<List<Activity>> = flow {
            emit(pendingActivities.await())
          }
        }
    val locations = FakeLocationRepository()
    composeRule.setContent {
      RoamigoTheme {
        CompositionLocalProvider(LocalInspectionMode provides true) {
          TripRoute(
              tripId = trip.uid,
              fromHistory = false,
              openMap = true,
              authRepository = signedInAuth(),
              tripRepository = FakeTripRepository(trips = listOf(trip)),
              activityRepository = activities,
              userRepository = FakeUserRepository(User("member", "Member", null)),
              voteRepository = InMemoryVoteRepository(),
              photoRepository = photos,
              connectivityRepository = FakeConnectivityRepository(),
              locationRepository = locations,
              onBack = {},
              onAuthenticationRequired = {},
              onOpenVote = { _, _ -> },
              onCreateVote = {},
              onCreateActivity = { _, _ -> },
              onMembersClick = {},
              onTripsClick = {},
              onMapClick = {},
              onFriendsClick = {},
          )
        }
      }
    }

    composeRule.onNodeWithText(trip.name).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_banner).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_button).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_map_loading).assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(1, locations.observeMemberLocationsCalls)
      assertEquals(listOf(trip.uid), photoRequests)
    }

    composeRule
        .onNodeWithText(composeRule.activity.getString(R.string.trip_details_tab))
        .performClick()
    composeRule.onNodeWithTag(C.Tag.trip_add_button).assertIsDisplayed()
  }

  @Test
  fun offLocationPillInThePhotoPreviewOpensTheMapTabOfTheSameTrip() {
    val registry = RecordingRegistry()
    val locations = FakeLocationRepository()
    showOffLocationPhotoPreview(signedInAuth(), registry, locations) {}

    composeRule.onNodeWithTag(C.Tag.photo_preview_location).performClick()

    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_button).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photo_preview).assertDoesNotExist()
    assertTrue(
        registry.launched.none { it.first is ActivityResultContracts.RequestMultiplePermissions }
    )
    assertTrue(
        registry.launched
            .filter { it.first is ActivityResultContracts.RequestPermission }
            .all { it.second == Manifest.permission.CAMERA }
    )
    assertTrue(locations.startSharingCalls.isEmpty())
  }

  @Test
  fun photoPreviewIsKeptAndSaysLocationAppliesToTheNextPhotoAfterGrantingItOnTheMap() {
    val registry = RecordingRegistry()
    val locations = FakeLocationRepository()
    showOffLocationPhotoPreview(signedInAuth(), registry, locations) {}
    val picturesTaken = {
      registry.launched.count { it.first is ActivityResultContracts.TakePicture }
    }
    assertEquals(1, picturesTaken())

    composeRule.onNodeWithTag(C.Tag.photo_preview_location).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_button).assertIsDisplayed()
    locations.hasPermission = true
    composeRule
        .onNodeWithText(composeRule.activity.getString(R.string.trips_nav_photos))
        .performClick()

    composeRule.onNodeWithTag(C.Tag.photo_preview).assertIsDisplayed()
    composeRule.waitUntil(5_000) {
      runCatching {
        composeRule
            .onNodeWithTag(C.Tag.photo_preview_location)
            .assertTextEquals("Location is on for your next photo · Retake to add it")
      }
          .isSuccess
    }
    assertEquals(1, picturesTaken())
    assertTrue(locations.startSharingCalls.isEmpty())
  }

  @Test
  fun offLocationPillAsksASignedOutUserToSignInInsteadOfOpeningTheMap() {
    val auth = signedInAuth()
    var authenticationRequests = 0
    showOffLocationPhotoPreview(
        authBeforeObserverUpdate(auth),
        RecordingRegistry(),
        FakeLocationRepository(),
    ) {
      authenticationRequests++
    }

    auth.signOut()
    composeRule.onNodeWithTag(C.Tag.photo_preview_location).performClick()

    assertEquals(1, authenticationRequests)
    composeRule.onNodeWithTag(C.Tag.trip_map_sharing_button).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.photo_preview).assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "w640dp-h360dp-land")
  fun photoPreviewFitsInsideTheTripScreenInALandscapePhoneWithEveryMessage() {
    val failingSaves =
        object :
            PhotoRepository by FakePhotoRepository(
                File(composeRule.activity.filesDir, PhotoModule.PHOTO_DIRECTORY)
            ) {
          override suspend fun savePhoto(
              tripId: String,
              file: File,
              takenAtMillis: Long,
              coordinates: PhotoCoordinates?,
          ) = throw IOException("disk full")
        }
    showOffLocationPhotoPreview(
        signedInAuth(),
        RecordingRegistry(),
        FakeLocationRepository(),
        connectivity = FakeConnectivityRepository(isOnlineInitially = false),
        photos = failingSaves,
        onAuthenticationRequired = {},
    )
    composeRule.onNodeWithTag(C.Tag.photo_preview_save).performClick()
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag(C.Tag.photo_preview_error).fetchSemanticsNodes().isNotEmpty()
    }

    val tags =
        listOf(
            C.Tag.photo_preview_location,
            C.Tag.photo_preview_offline,
            C.Tag.photo_preview_error,
            C.Tag.photo_preview_close,
            C.Tag.photo_preview_save,
            C.Tag.photo_preview_retake,
        )
    tags.forEach { composeRule.onNodeWithTag(it).assertIsDisplayed() }
    val root = composeRule.onRoot().getUnclippedBoundsInRoot()
    val bounds = tags.associateWith { composeRule.onNodeWithTag(it).getUnclippedBoundsInRoot() }
    bounds.forEach { (tag, box) ->
      assertTrue(
          "$tag $box is not inside the root $root",
          box.left >= root.left &&
              box.top >= root.top &&
              box.right <= root.right &&
              box.bottom <= root.bottom,
      )
    }
    tags.forEachIndexed { i, first ->
      tags.drop(i + 1).forEach { second ->
        val a = bounds.getValue(first)
        val b = bounds.getValue(second)
        val overlaps = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
        assertTrue("$first $a overlaps $second $b", !overlaps)
      }
    }
  }

  private fun showOffLocationPhotoPreview(
      auth: AuthRepository,
      registry: RecordingRegistry,
      locations: FakeLocationRepository,
      connectivity: FakeConnectivityRepository = FakeConnectivityRepository(),
      photos: PhotoRepository =
          FakePhotoRepository(File(composeRule.activity.filesDir, PhotoModule.PHOTO_DIRECTORY)),
      onAuthenticationRequired: () -> Unit,
  ) {
    val trip = trip()
    val owner =
        object : ActivityResultRegistryOwner {
          override val activityResultRegistry = registry
        }
    shadowOf(composeRule.activity.application).grantPermissions(Manifest.permission.CAMERA)
    composeRule.setContent {
      RoamigoTheme {
        CompositionLocalProvider(
            LocalInspectionMode provides true,
            LocalActivityResultRegistryOwner provides owner,
        ) {
          TripRoute(
              tripId = trip.uid,
              fromHistory = false,
              openMap = false,
              authRepository = auth,
              tripRepository = FakeTripRepository(trips = listOf(trip)),
              activityRepository = FakeActivityRepository(),
              userRepository = FakeUserRepository(User("member", "Member", null)),
              voteRepository = InMemoryVoteRepository(),
              photoRepository = photos,
              photoUri = Uri::fromFile,
              connectivityRepository = connectivity,
              locationRepository = locations,
              onBack = {},
              onAuthenticationRequired = onAuthenticationRequired,
              onOpenVote = { _, _ -> },
              onCreateVote = {},
              onCreateActivity = { _, _ -> },
              onMembersClick = {},
              onTripsClick = {},
              onMapClick = {},
              onFriendsClick = {},
          )
        }
      }
    }

    composeRule
        .onNodeWithText(composeRule.activity.getString(R.string.trips_nav_photos))
        .performClick()
    composeRule.onNodeWithTag(C.Tag.photos_take_photo).assertIsDisplayed().performClick()
    composeRule.waitUntil(5_000) {
      runCatching {
        composeRule
            .onNodeWithTag(C.Tag.photo_preview_location)
            .assertTextEquals("Location off · Turn on in Map")
      }
          .isSuccess
    }
    composeRule.onNodeWithTag(C.Tag.photo_preview).assertIsDisplayed()
  }

  @Test
  fun detailRetryRefreshesTheSharedTripStateAndRestoresEditing() {
    val trip = trip()
    val delegate = FakeTripRepository(trips = listOf(trip))
    var failLoads = true
    val repository =
        object : TripRepository by delegate {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            if (failLoads) throw IOException("temporary failure")
            return delegate.readTripPlan(tripId)
          }
        }
    val activities =
        object : ActivityRepository by FakeActivityRepository() {
          override fun observeActivitySnapshots(tripId: String) =
              MutableStateFlow(
                  TripReadResult.ServerConfirmed(
                      ActivitySnapshot(emptyList(), ActivitySnapshotSource.SERVER_CONFIRMED)
                  )
              )
        }
    val votes =
        object : VoteRepository by InMemoryVoteRepository() {
          override fun observeVoteSnapshots(tripId: String) =
              MutableStateFlow(VoteSnapshot(emptyList(), VoteSnapshotSource.SERVER_CONFIRMED))
        }
    composeRule.setContent {
      RoamigoTheme {
        TripRoute(
            tripId = trip.uid,
            fromHistory = false,
            openMap = false,
            authRepository = signedInAuth(),
            tripRepository = repository,
            activityRepository = activities,
            userRepository = FakeUserRepository(User("member", "Member", null)),
            voteRepository = votes,
            photoRepository = FakePhotoRepository(composeRule.activity.cacheDir),
            connectivityRepository = FakeConnectivityRepository(),
            locationRepository = FakeLocationRepository(),
            onBack = {},
            onAuthenticationRequired = {},
            onOpenVote = { _, _ -> },
            onCreateVote = {},
            onCreateActivity = { _, _ -> },
            onMembersClick = {},
            onTripsClick = {},
            onMapClick = {},
            onFriendsClick = {},
        )
      }
    }

    composeRule
        .onNodeWithText("We couldn't load the plan. Check your connection and try again.")
        .assertIsDisplayed()
    composeRule.runOnUiThread { failLoads = false }
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.onNodeWithText(trip.name).assertIsDisplayed()
    composeRule.onNodeWithText("Votes").performClick()
    composeRule.onNodeWithText("Start a vote").assertIsDisplayed()
    composeRule.onNodeWithText("Photos").performClick()
    composeRule.onNodeWithText("Take a photo").assertIsDisplayed()
  }

  @Test
  fun openingACompletedTripStopsAnyRestoredLocationShare() {
    val trip = trip(endDate = LocalDate.now(ZoneId.systemDefault()).minusDays(1))
    val locationRepository = FakeLocationRepository(hasPermission = true)
    runBlocking { locationRepository.startSharing(trip.uid) }

    composeRule.setContent {
      RoamigoTheme {
        TripRoute(
            tripId = trip.uid,
            fromHistory = false,
            openMap = false,
            authRepository = signedInAuth(),
            tripRepository = FakeTripRepository(trips = listOf(trip)),
            activityRepository = FakeActivityRepository(),
            userRepository = FakeUserRepository(User("member", "Member", null)),
            voteRepository = InMemoryVoteRepository(),
            photoRepository = FakePhotoRepository(composeRule.activity.cacheDir),
            connectivityRepository = FakeConnectivityRepository(),
            locationRepository = locationRepository,
            onBack = {},
            onAuthenticationRequired = {},
            onOpenVote = { _, _ -> },
            onCreateVote = {},
            onCreateActivity = { _, _ -> },
            onMembersClick = {},
            onTripsClick = {},
            onMapClick = {},
            onFriendsClick = {},
        )
      }
    }

    composeRule.waitUntil { locationRepository.stopSharingCalls.contains(trip.uid) }
    assertTrue(locationRepository.sharedTripIds.isEmpty())
  }

  @Test
  fun aFailedStopOnACompletedTripIsShownAndCanBeRetried() {
    val locations = FakeLocationRepository(hasPermission = true)
    runBlocking { locations.startSharing("trip-id") }
    locations.stopSharingError = LocationSharingException("offline")

    showRoute(fromHistory = false, ended = true, locationRepository = locations)

    composeRule.onNodeWithTag(C.Tag.trip_sharing_stop_error).assertIsDisplayed()
    composeRule.runOnIdle { locations.stopSharingError = null }
    composeRule.onNodeWithTag(C.Tag.trip_sharing_stop_retry).performClick()

    composeRule.onNodeWithTag(C.Tag.trip_sharing_stop_error).assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(listOf("trip-id", "trip-id"), locations.stopSharingCalls) }
  }

  @Test
  fun thePhotosTabCountsThePhotosWithoutReadingThemTwice() {
    val photoRequests = mutableListOf<String>()
    val photos = countingPhotos(photoRequests, listOf(tripPhoto("a"), tripPhoto("b")))
    showRoute(fromHistory = false, photoRepository = photos)

    composeRule.onNodeWithText("Photos").performClick()

    composeRule.onNodeWithTag(C.Tag.photos_summary).assertTextEquals("2 photos · 1 person")
    composeRule.runOnIdle { assertEquals(listOf("trip-id"), photoRequests) }
  }

  @Test
  fun aGalleryPhotoByAnotherMemberIsCreditedToThem() {
    openGalleryPhotoBy(
        "alice",
        FakeUserRepository(User("member", "Member", null), listOf(User("alice", "Alice", null))),
    )

    composeRule.onNodeWithTag(C.Tag.photo_viewer_caption).assertTextContains("Alice")
  }

  @Test
  fun aGalleryPhotoByTheSignedInUserIsCreditedToYou() {
    openGalleryPhotoBy(
        "member",
        FakeUserRepository(User("member", "Member", null), listOf(User("alice", "Alice", null))),
    )

    composeRule.onNodeWithTag(C.Tag.photo_viewer_caption).assertTextContains("You")
  }

  @Test
  fun aGalleryPhotoByAMemberWithoutAProfileIsCreditedToAnUnknownPhotographer() {
    openGalleryPhotoBy("alice", FakeUserRepository(User("member", "Member", null)))

    composeRule.onNodeWithTag(C.Tag.photo_viewer_caption).assertTextContains("Unknown photographer")
  }

  @Test
  fun aGalleryPhotoIsNotCreditedToAnUnknownPhotographerWhenProfilesCannotBeRead() {
    openGalleryPhotoBy(
        "alice",
        FakeUserRepository(User("member", "Member", null), failure = IOException("Offline")),
    )

    composeRule
        .onNodeWithTag(C.Tag.photo_viewer_caption)
        .assertTextContains("Photographer unavailable")
  }

  /** Opens, from the Photos tab, a photo uploaded by [uploaderId], a member of the trip. */
  private fun openGalleryPhotoBy(uploaderId: String, users: UserRepository) {
    val photos = FakePhotoRepository(composeRule.activity.cacheDir)
    photos.setUploaded(listOf(tripPhoto("a", uploadedBy = uploaderId)))
    showRoute(fromHistory = false, users = users, photoRepository = photos, ownerId = uploaderId)

    composeRule.onNodeWithText("Photos").performClick()
    composeRule.onNodeWithTag(C.Tag.photos_uploaded_prefix + "a").performClick()
  }

  @Test
  fun aTripThatEndsWhileItsMapIsOpenStopsSharingAndListeningToMembers() {
    val zone = ZoneId.systemDefault()
    val lastDay = LocalDate.now(zone)
    val clock = MutableClock(lastDay.atTime(23, 59).atZone(zone).toInstant(), zone)
    val trip = trip(endDate = lastDay)
    val locations = FakeLocationRepository(hasPermission = true)
    runBlocking { locations.startSharing(trip.uid) }
    composeRule.setContent {
      RoamigoTheme {
        CompositionLocalProvider(LocalInspectionMode provides true) {
          TripRoute(
              tripId = trip.uid,
              fromHistory = false,
              openMap = true,
              authRepository = signedInAuth(),
              tripRepository = FakeTripRepository(trips = listOf(trip)),
              activityRepository = FakeActivityRepository(),
              userRepository = FakeUserRepository(User("member", "Member", null)),
              voteRepository = InMemoryVoteRepository(),
              photoRepository = FakePhotoRepository(composeRule.activity.cacheDir),
              connectivityRepository = FakeConnectivityRepository(),
              locationRepository = locations,
              onBack = {},
              onAuthenticationRequired = {},
              onOpenVote = { _, _ -> },
              onCreateVote = {},
              onCreateActivity = { _, _ -> },
              onMembersClick = {},
              onTripsClick = {},
              onMapClick = {},
              onFriendsClick = {},
              clock = clock,
          )
        }
      }
    }
    composeRule.onNodeWithTag(C.Tag.trip_map_map).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_ended_banner).assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(1, locations.memberLocations.subscriptionCount.value) }

    clock.instant = lastDay.plusDays(1).atStartOfDay(zone).toInstant()
    composeRule.mainClock.advanceTimeBy(Duration.ofMinutes(2).toMillis())

    composeRule.onNodeWithTag(C.Tag.trip_ended_banner).assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(listOf(trip.uid), locations.stopSharingCalls)
      assertTrue(locations.sharedTripIds.isEmpty())
      // Only the map's ViewModel stops observing the members, who must no longer be seen.
      assertEquals(0, locations.memberLocations.subscriptionCount.value)
    }
  }

  private fun fadoSuggestion() =
      ActivityDraft("Fado night", null, TripLocation(38.71, -9.13, "Alfama"), null, null)
          .newSuggestionPair("trip-id", "fado", initialSuggestionVoteId("fado"), "member")

  @Test
  fun suggestionVoterListUsesTripProfilesAndDisappearsOnSignOut() {
    val (suggestion, vote) = fadoSuggestion()
    val backend = InMemoryVoteRepository(listOf(vote))
    val votes =
        object : VoteRepository by backend {
          override fun observeConfirmedMemberIds(tripId: String) = MutableStateFlow(setOf("member"))

          override fun observeBallotSnapshots(tripId: String, voteId: String) =
              backend.observeFinalBallotSnapshots(tripId, voteId)
        }
    backend.finalBallotSource(vote.tripId, vote.uid).value =
        Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
    runBlocking {
      backend.submitBallot(vote.tripId, vote.uid, VoteBallot("member", "YES", Timestamp(1, 0)))
    }
    val auth = signedInAuth()
    showRoute(
        false,
        voteRepository = votes,
        authRepository = auth,
        activityRepository = FakeActivityRepository(listOf(suggestion)),
        users = FakeUserRepository(User("member", "Mia", null)),
    )
    composeRule.onNodeWithText("Votes").performClick()
    composeRule.onNodeWithTag(C.Tag.voters(vote.uid, "NO")).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.voters(vote.uid, "YES")).performScrollTo().performClick()
    composeRule.onNodeWithTag(C.Tag.voter_list).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithText("Mia").assertIsDisplayed()
    composeRule.runOnIdle { auth.signOut() }
    composeRule.onNodeWithTag(C.Tag.voter_list).assertDoesNotExist()
    composeRule.onNodeWithText("Mia").assertDoesNotExist()
  }

  @Test
  fun signOutDisposesSuggestionParticipationAndRejectsRetainedConfirmation() {
    val (suggestion, vote) = fadoSuggestion()
    val backend = InMemoryVoteRepository(listOf(vote))
    val members = MutableStateFlow(setOf("member"))
    val votes =
        object : VoteRepository by backend {
          override fun observeConfirmedMemberIds(tripId: String) = members

          override fun observeBallotSnapshots(tripId: String, voteId: String) =
              backend.observeFinalBallotSnapshots(tripId, voteId)
        }
    backend.finalBallotSource(vote.tripId, vote.uid).value =
        Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
    val auth = signedInAuth()
    showRoute(
        fromHistory = false,
        voteRepository = votes,
        authRepository = auth,
        activityRepository = FakeActivityRepository(listOf(suggestion)),
    )
    composeRule.onNodeWithText("Votes").performClick()
    composeRule.onNodeWithTag(C.Tag.closeVote(vote.uid)).performClick()
    composeRule.onNodeWithText("1 member hasn't voted yet.").assertIsDisplayed()
    val confirm =
        checkNotNull(
            composeRule
                .onNodeWithTag(C.Tag.vote_close_confirm)
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
                .action
        )
    composeRule.runOnIdle {
      auth.signOut()
      confirm()
    }
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(0, members.subscriptionCount.value)
      assertEquals(listOf(vote), backend.snapshots.value.getOrThrow())
    }
  }

  @Test
  fun anOpenBallotDialogCannotSubmitAfterTheTripEndsBeforeTheNextFrame() {
    val zone = ZoneId.systemDefault()
    val lastDay = LocalDate.now(zone).plusDays(1)
    val clock = MutableClock(lastDay.atTime(23, 59).atZone(zone).toInstant(), zone)
    fun dialogText(text: String) =
        composeRule.onNode(hasText(text) and hasAnyAncestor(hasTestTag(C.Tag.vote_dialog)))
    val vote = interactionVote().copy(tripId = "trip-id", createdByUserId = "member")
    val votes = InMemoryVoteRepository(listOf(vote))
    showRoute(fromHistory = false, voteRepository = votes, clock = clock)
    composeRule.onNodeWithText("Votes").performClick()
    val openClose =
        checkNotNull(
            composeRule
                .onNodeWithTag(C.Tag.closeVote(vote.uid))
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
                .action
        )
    composeRule.onNodeWithTag(C.Tag.voteAction(vote.uid)).performClick()
    dialogText("Market").performClick()
    dialogText("Submit vote").performClick()
    composeRule.onNodeWithText("Change vote").performClick()
    dialogText("Restaurant").performClick()
    val submit =
        checkNotNull(
            dialogText("Update vote").fetchSemanticsNode().config[SemanticsActions.OnClick].action
        )
    composeRule.runOnIdle {
      assertEquals(1, votes.submissions.size)
      clock.instant = lastDay.plusDays(1).atStartOfDay(zone).toInstant()
      submit()
      openClose()
    }
    composeRule.runOnIdle { assertEquals(1, votes.submissions.size) }
    composeRule.mainClock.advanceTimeBy(Duration.ofMinutes(2).toMillis())
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertDoesNotExist()
  }

  @Test
  fun anOpenBallotDialogClosesWhenTheServerConfirmsItsVoteIsGone() {
    val vote = interactionVote().copy(tripId = "trip-id", createdByUserId = "member")
    val confirmed =
        MutableStateFlow(VoteSnapshot(listOf(vote), VoteSnapshotSource.SERVER_CONFIRMED))
    val votes =
        object : VoteRepository by InMemoryVoteRepository(listOf(vote)) {
          override fun observeVoteSnapshots(tripId: String) = confirmed
        }
    showRoute(fromHistory = false, voteRepository = votes)
    composeRule.onNodeWithText("Votes").performClick()
    composeRule.onNodeWithTag(C.Tag.voteAction(vote.uid)).performClick()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertIsDisplayed()

    composeRule.runOnIdle {
      confirmed.value = VoteSnapshot(emptyList(), VoteSnapshotSource.SERVER_CONFIRMED)
    }

    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
  }

  @Test
  fun anOpenBallotDialogClosesWhenTheTripHasNoVoteOrSuggestionLeft() {
    val vote = interactionVote().copy(tripId = "trip-id", createdByUserId = "member")
    val confirmed =
        MutableStateFlow(VoteSnapshot(listOf(vote), VoteSnapshotSource.SERVER_CONFIRMED))
    val votes =
        object : VoteRepository by InMemoryVoteRepository(listOf(vote)) {
          override fun observeVoteSnapshots(tripId: String) = confirmed
        }
    val activities =
        object : ActivityRepository by FakeActivityRepository() {
          override fun observeActivitySnapshots(tripId: String) =
              MutableStateFlow(
                  TripReadResult.ServerConfirmed(
                      ActivitySnapshot(emptyList(), ActivitySnapshotSource.SERVER_CONFIRMED)
                  )
              )
        }
    showRoute(fromHistory = false, voteRepository = votes, activityRepository = activities)
    composeRule.onNodeWithText("Votes").performClick()
    composeRule.onNodeWithTag(C.Tag.voteAction(vote.uid)).performClick()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertIsDisplayed()

    composeRule.runOnIdle {
      confirmed.value = VoteSnapshot(emptyList(), VoteSnapshotSource.SERVER_CONFIRMED)
    }

    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
  }

  @Test
  fun aRetainedTripWithoutMembershipCannotOpenOrCreateABallot() {
    val vote = interactionVote().copy(tripId = "trip-id")
    val votes = InMemoryVoteRepository(listOf(vote))
    var created = 0
    showRoute(
        fromHistory = false,
        voteRepository = votes,
        onCreateVote = { created++ },
        tripRepositoryFor = { trip ->
          FakeTripRepository(trips = listOf(trip.copy(memberIds = listOf("different-member"))))
        },
    )
    composeRule.onNodeWithText("Votes").performClick()
    composeRule.onNodeWithTag(C.Tag.voteAction(vote.uid)).performScrollTo().performClick()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithText("New vote").assertDoesNotExist()
    composeRule.onNodeWithText("Start a vote").assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(0, created)
      assertTrue(votes.submissions.isEmpty())
    }
  }

  @Test
  fun votesHintIsShownOnceAndStaysDismissedOnALaterVisit() {
    val hintPreferences =
        composeRule.activity.getSharedPreferences("roamigo_hints", Context.MODE_PRIVATE)
    hintPreferences.edit().clear().commit()
    val vote = interactionVote().copy(tripId = "trip-id")

    fun showVotes() {
      composeRule.setContent {
        RoamigoTheme {
          TripRoute(
              tripId = "trip-id",
              fromHistory = false,
              openMap = false,
              authRepository = signedInAuth(),
              tripRepository = FakeTripRepository(trips = listOf(trip())),
              activityRepository = FakeActivityRepository(),
              userRepository = FakeUserRepository(User("member", "Member", null)),
              voteRepository = InMemoryVoteRepository(listOf(vote)),
              photoRepository = FakePhotoRepository(composeRule.activity.cacheDir),
              connectivityRepository = FakeConnectivityRepository(),
              locationRepository = FakeLocationRepository(),
              onBack = {},
              onAuthenticationRequired = {},
              onOpenVote = { _, _ -> },
              onCreateVote = {},
              onCreateActivity = { _, _ -> },
              onMembersClick = {},
              onTripsClick = {},
              onMapClick = {},
              onFriendsClick = {},
          )
        }
      }
      composeRule.onNodeWithText("Votes").performClick()
    }

    showVotes()
    composeRule.onNodeWithTag(C.Tag.votes_hint).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.votes_hint_dismiss).performClick()
    composeRule.onNodeWithTag(C.Tag.votes_hint).assertDoesNotExist()
    assertTrue(hintPreferences.getBoolean("votes_hint_seen", false))

    // A new composition stands for a later visit: only the stored flag can keep the hint hidden.
    composeRule.activityRule.scenario.recreate()
    showVotes()
    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.votes_hint).assertDoesNotExist()
  }

  @Test
  fun planAndMapShareOneActivityListenerAndRetryFromEitherTab() {
    val activities = ControlledTripActivities()
    var profileLookups = 0
    val users =
        object : UserRepository by FakeUserRepository(User("member", "Member", null)) {
          override suspend fun getUsers(userIds: Set<String>): List<User> {
            profileLookups++
            return listOf(User("member", "Member", null))
          }
        }

    showRoute(
        fromHistory = false,
        activityRepository = activities,
        users = users,
        inspectMap = true,
    )
    val lunch = activities.activity("lunch")
    composeRule.runOnIdle {
      assertEquals(1, activities.requests.size)
      activities.emit(
          0,
          listOf(lunch, lunch.copy(uid = "suggestion", activityType = ActivityType.SUGGESTION)),
      )
    }
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("lunch")).assertExists()
    assertTrue(!activityRowExists("suggestion"))

    composeRule.runOnIdle { activities.fail(0) }
    composeRule.onNodeWithTag(C.Tag.itinerary_retry).performClick()
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("lunch")).assertExists()
    openMapTab()
    composeRule.runOnIdle {
      assertEquals(2, activities.requests.size)
      assertEquals(1, activities.active)
      activities.fail(1)
    }

    composeRule.onNodeWithTag(C.Tag.trip_map_retry_activities).performClick()
    composeRule.runOnIdle {
      assertEquals(3, activities.requests.size)
      activities.emit(2, listOf(lunch.copy(name = "Updated lunch")))
    }
    openPlanTab()
    composeRule.onNodeWithText("Updated lunch").assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(3, activities.requests.size)
      assertEquals(1, activities.maxActive)
      assertEquals(1, profileLookups)
    }
  }

  @Test
  fun replacingTheAccountOrTripDiscardsTheOldPlan() {
    val activities = ControlledTripActivities()
    val auth = signedInAuth()
    val currentTrip = mutableStateOf("trip-id")
    showRoute(
        fromHistory = false,
        activityRepository = activities,
        authRepository = auth,
        displayedTripId = { currentTrip.value },
    )

    composeRule.runOnIdle { activities.emit(0, listOf(activities.activity("old"))) }
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("old")).assertExists()
    composeRule.runOnIdle {
      auth.setCurrentAccount(AuthenticatedUser("other", "Other", "other@example.com", null))
    }
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("old")).assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(listOf("trip-id", "trip-id"), activities.requests.map { it.first })
      assertEquals(1, activities.active)
      activities.emit(0, listOf(activities.activity("obsolete-account")))
      activities.emit(1, listOf(activities.activity("new-account")))
    }
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("new-account")).assertExists()
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("obsolete-account")).assertDoesNotExist()

    composeRule.runOnIdle { currentTrip.value = "another-trip" }
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("new-account")).assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals("another-trip", activities.requests.last().first)
      assertEquals(1, activities.active)
      activities.emit(1, listOf(activities.activity("obsolete-trip")))
      activities.emit(2, listOf(activities.activity("new-trip", "another-trip")))
    }
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("new-trip")).assertExists()
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("obsolete-trip")).assertDoesNotExist()
  }

  @Test
  fun editingKeepsTheTripEntryAndItsPlanAndMapStateUntilTheTripIsPopped() {
    val activities = ControlledTripActivities()
    var tripFetches = 0
    var profileLookups = 0
    val users =
        object : UserRepository by FakeUserRepository(User("member", "Member", null)) {
          override suspend fun getUsers(userIds: Set<String>): List<User> {
            profileLookups++
            return listOf(User("member", "Member", null))
          }
        }
    lateinit var nav: NavHostController
    showRoute(
        fromHistory = false,
        activityRepository = activities,
        users = users,
        onTripFetch = { tripFetches++ },
        onNavReady = { nav = it },
        onEditActivity = { _, _ -> nav.navigate("edit") },
    )

    fun modelForEntry(): TripMapViewModel {
      val entry = nav.getBackStackEntry("trip")
      val holder = ViewModelProvider.create(entry)[TripScopeStore::class]
      return ViewModelProvider.create(holder.ownerFor("trip-id", entry))[
              "trip_map_trip-id", TripMapViewModel::class]
    }

    composeRule.onNodeWithText("Open trip").performClick()
    val tomorrow = today().plusDays(1)
    val lunch = lunchOn(tomorrow).toActivity("lunch", "trip-id", "member", Timestamp(900, 0))
    val markerId = lunch.toTripMarkerUiState().id
    lateinit var originalModel: TripMapViewModel
    lateinit var originalMap: TripMapUiState.Loaded
    composeRule.runOnIdle {
      activities.emit(0, listOf(lunch))
      originalModel = modelForEntry()
    }
    composeRule.onNodeWithTag(C.Tag.itineraryDay(tomorrow)).performClick()
    composeRule.runOnIdle {
      originalModel.selectActivity(markerId)
      originalMap = originalModel.uiState.value as TripMapUiState.Loaded
      assertEquals(markerId, originalMap.selectedActivityId)
    }
    composeRule.onNode(clickableInRow(lunch.uid)).performClick()
    composeRule.onNodeWithText("Editing activity").assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(1, activities.active)
      nav.popBackStack()
    }

    composeRule.onNodeWithTag(C.Tag.itineraryDay(tomorrow)).assertIsSelected()
    composeRule.onNodeWithTag(C.Tag.itineraryActivity(lunch.uid)).assertExists()
    composeRule.runOnIdle {
      assertSame(originalModel, modelForEntry())
      val map = modelForEntry().uiState.value as TripMapUiState.Loaded
      assertSame(originalMap.viewport, map.viewport)
      assertEquals(markerId, map.selectedActivityId)
      assertEquals(1, tripFetches)
      assertEquals(1, profileLookups)
      assertEquals(1, activities.requests.size)
      nav.popBackStack()
    }

    composeRule.onNodeWithText("Open trip").assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(0, activities.active) }
    composeRule.onNodeWithText("Open trip").performClick()
    composeRule.runOnIdle {
      assertTrue(originalModel !== modelForEntry())
      assertEquals(2, activities.requests.size)
      assertEquals(2, tripFetches)
      assertEquals(2, profileLookups)
      assertEquals(1, activities.active)
    }
  }

  @Test
  fun accountChangeWhileEditingCancelsTheHiddenTripAndDoesNotRestoreItsRows() {
    val activities = ControlledTripActivities()
    val auth = signedInAuth()
    lateinit var nav: NavHostController
    showRoute(
        fromHistory = false,
        authRepository = auth,
        activityRepository = activities,
        onNavReady = { nav = it },
        onEditActivity = { _, _ -> nav.navigate("edit") },
    )
    composeRule.onNodeWithText("Open trip").performClick()
    composeRule.runOnIdle { activities.emit(0, listOf(activities.activity("old"))) }
    composeRule.onNode(clickableInRow("old")).performClick()
    composeRule.onNodeWithText("Editing activity").assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(1, activities.active)
      auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null))
    }
    composeRule.runOnIdle {
      assertEquals(0, activities.active)
      activities.emit(0, listOf(activities.activity("obsolete")))
      nav.popBackStack()
    }
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("old")).assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(2, activities.requests.size)
      assertEquals(1, activities.maxActive)
      activities.emit(1, listOf(activities.activity("new")))
    }
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("new")).assertExists()
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("obsolete")).assertDoesNotExist()
  }

  private fun openMapTab() {
    composeRule
        .onAllNodesWithText(composeRule.activity.getString(R.string.trips_nav_map))[0]
        .performClick()
  }

  private fun openPlanTab() {
    composeRule
        .onNodeWithText(composeRule.activity.getString(R.string.trip_details_tab))
        .performClick()
  }

  private inner class ControlledTripActivities : PayloadActivityRepository() {
    val requests = mutableListOf<Pair<String, Channel<Result<List<Activity>>>>>()
    var active = 0
      private set

    var maxActive = 0
      private set

    override fun observeActivities(tripId: String): Flow<List<Activity>> = flow {
      val updates = Channel<Result<List<Activity>>>(Channel.UNLIMITED)
      requests += tripId to updates
      active++
      maxActive = maxOf(maxActive, active)
      try {
        for (update in updates) emit(update.getOrThrow())
      } finally {
        active--
      }
    }

    fun emit(index: Int, activities: List<Activity>) {
      requests[index].second.trySend(Result.success(activities))
    }

    fun fail(index: Int) {
      requests[index].second.trySend(Result.failure(IOException("Activity listener failed")))
    }

    fun activity(id: String, tripId: String = "trip-id"): Activity =
        lunchOn(today()).toActivity(id, tripId, "member", Timestamp(900, 0))
  }

  private fun showRoute(
      fromHistory: Boolean,
      clock: Clock = Clock.systemDefaultZone(),
      ended: Boolean = fromHistory,
      historyMode: () -> Boolean = { fromHistory },
      onCreateVote: () -> Unit = {},
      onCreateActivity: (ActivityFormTrip, LocalDate?) -> Unit = { _, _ -> },
      onEditActivity: ((ActivityFormTrip, String) -> Unit)? = null,
      onMembersClick: () -> Unit = {},
      onCreateSuggestion: ((ActivityFormTrip, String) -> Unit)? = null,
      suggestionAction: () -> ((ActivityFormTrip, String) -> Unit)? = { onCreateSuggestion },
      activityRepository: ActivityRepository = FakeActivityRepository(),
      voteRepository: VoteRepository = InMemoryVoteRepository(),
      authRepository: AuthRepository = signedInAuth(),
      onAuthenticationRequired: () -> Unit = {},
      tripStored: Boolean = true,
      users: UserRepository = FakeUserRepository(User("member", "Member", null)),
      inspectMap: Boolean = false,
      displayedTripId: () -> String = { "trip-id" },
      onTripFetch: () -> Unit = {},
      onNavReady: ((NavHostController) -> Unit)? = null,
      highlightedVoteId: String? = null,
      weatherRepository: FakeWeatherRepository? = null,
      destinations: List<TripLocation> = listOf(TripLocation(38.7, -9.1, "Lisbon")),
      connectivity: ConnectivityRepository? = FakeConnectivityRepository(),
      tripSync: TripSyncRepository? = null,
      activityRemovals: ActivityRemovalViewModel? = null,
      tripRepositoryFor: (Trip) -> TripRepository = {
        FakeTripRepository(trips = listOfNotNull(it.takeIf { tripStored }))
      },
      locationRepository: FakeLocationRepository = FakeLocationRepository(),
      photoRepository: PhotoRepository = FakePhotoRepository(composeRule.activity.cacheDir),
      ownerId: String = "member",
      onInviteClick: (() -> Unit)? = null,
      restoration: StateRestorationTester? = null,
  ) {
    val trip =
        trip(
            endDate =
                if (ended) LocalDate.now(ZoneId.systemDefault()).minusDays(1)
                else LocalDate.now(ZoneId.systemDefault()).plusDays(1),
            destinations = destinations,
            ownerId = ownerId,
        )
    val delegate = tripRepositoryFor(trip)
    val trips =
        object : TripRepository by delegate {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            onTripFetch()
            val result = delegate.readTripPlan(tripId)
            val loadedTrip =
                when (val read = result.trip) {
                  is TripReadResult.ServerConfirmed -> read.value
                  is TripReadResult.Cached -> read.value
                  else -> null
                }
            if (loadedTrip != null) return result
            if (
                result.trip == TripReadResult.UnavailableOffline ||
                    result.trip == TripReadResult.PermissionDenied ||
                    result.trip == TripReadResult.SignedOut
            )
                return result
            val fallbackTrip =
                listOfNotNull(trip.takeIf { tripStored }, trip.copy(uid = "another-trip"))
                    .firstOrNull { it.uid == tripId }
            return fallbackTrip?.let {
              TripPlanRead(
                  TripReadResult.ServerConfirmed(it),
                  TripReadResult.ServerConfirmed(emptyList()),
              )
            } ?: result
          }

          override suspend fun getTrips(): List<Trip> {
            return listOfNotNull(trip.takeIf { tripStored }, trip.copy(uid = "another-trip"))
          }
        }
    val setContent: (@Composable () -> Unit) -> Unit =
        restoration?.let { it::setContent } ?: composeRule::setContent
    setContent {
      RoamigoTheme {
        val route: @Composable () -> Unit = {
          CompositionLocalProvider(LocalInspectionMode provides inspectMap) {
            TripRoute(
                tripId = displayedTripId(),
                fromHistory = historyMode(),
                openMap = false,
                authRepository = authRepository,
                tripRepository = trips,
                activityRepository = activityRepository,
                userRepository = users,
                voteRepository = voteRepository,
                photoRepository = photoRepository,
                connectivityRepository = connectivity,
                locationRepository = locationRepository,
                tripSyncRepository = tripSync,
                activityRemovals = activityRemovals,
                weatherRepository = weatherRepository,
                onBack = {},
                onAuthenticationRequired = onAuthenticationRequired,
                onOpenVote = { _, _ -> },
                onCreateVote = onCreateVote,
                onCreateActivity = onCreateActivity,
                onCreateSuggestion = suggestionAction(),
                onEditActivity = onEditActivity,
                onMembersClick = onMembersClick,
                onInviteClick = onInviteClick,
                onTripsClick = {},
                onMapClick = {},
                onFriendsClick = {},
                highlightedVoteId = highlightedVoteId,
                clock = clock,
            )
          }
        }
        if (onNavReady == null) route()
        else {
          val nav = rememberNavController()
          SideEffect { onNavReady(nav) }
          NavHost(nav, startDestination = "home") {
            composable("home") { Button(onClick = { nav.navigate("trip") }) { Text("Open trip") } }
            composable("trip") { route() }
            composable("edit") { Text("Editing activity") }
          }
        }
      }
    }
  }

  @Test
  fun headerFollowsTheTripsSyncStateRatherThanTheConnectionAlone() {
    val sync = FakeTripSyncRepository(TripSyncState.Offline(2))
    showRoute(fromHistory = false, tripSync = sync)

    composeRule.onNodeWithText("Offline · 2 waiting").assertIsDisplayed()
    composeRule.runOnIdle { sync.state.value = TripSyncState.Syncing }
    composeRule.onNodeWithText("Syncing…").assertIsDisplayed()
    composeRule.runOnIdle { sync.state.value = TripSyncState.Synced }
    composeRule.onNodeWithText("Synced").assertIsDisplayed()
  }

  @Test
  fun anAccountChangeDropsTheOldAccountsSyncStateBeforeTheNewOneArrives() {
    val auth = signedInAuth()
    val first = MutableStateFlow<TripSyncState>(TripSyncState.Offline(2))
    // The second account's queues have not been read yet: its first state comes later.
    val second = MutableStateFlow<TripSyncState?>(null)
    val sync = TripSyncRepository {
      if (auth.getCurrentUser()?.uid == "member") first else second.filterNotNull()
    }
    showRoute(fromHistory = false, authRepository = auth, tripSync = sync)
    composeRule.onNodeWithText("Offline · 2 waiting").assertIsDisplayed()

    composeRule.runOnIdle {
      auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null))
    }
    composeRule.onNodeWithText("Offline · 2 waiting").assertDoesNotExist()
    composeRule.onNodeWithText("Synced").assertDoesNotExist()

    composeRule.runOnIdle { first.value = TripSyncState.Offline(5) }
    composeRule.onNodeWithText("Offline · 5 waiting").assertDoesNotExist()

    composeRule.runOnIdle { second.value = TripSyncState.Synced }
    composeRule.onNodeWithText("Synced").assertIsDisplayed()
    composeRule.runOnIdle { first.value = TripSyncState.Offline(7) }
    composeRule.onNodeWithText("Synced").assertIsDisplayed()
    composeRule.onNodeWithText("Offline · 7 waiting").assertDoesNotExist()
  }

  @Test
  fun anAccountChangeDropsTheOldAccountsConfirmationAndOfflineBanner() {
    val auth = signedInAuth()
    val first = FakeTripSyncRepository(TripSyncState.Offline(1))
    val second = FakeTripSyncRepository(TripSyncState.Synced)
    val sync =
        object : TripSyncRepository {
          private fun current() = if (auth.getCurrentUser()?.uid == "member") first else second

          override fun observe(tripId: String) = current().observe(tripId)

          override fun confirmations(tripId: String, states: Flow<TripSyncState>) =
              current().confirmations(tripId, states)
        }
    showRoute(fromHistory = false, authRepository = auth, tripSync = sync)
    composeRule.waitUntil(timeoutMillis = 5_000) { offlineBanners() == 1 }
    composeRule.runOnIdle { first.sent.tryEmit(TripSentWork(photos = 1)) }
    composeRule.onNodeWithText("Back online · sent 1 photo").assertIsDisplayed()

    composeRule.runOnIdle {
      auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null))
    }
    composeRule.onNodeWithText("Synced").assertIsDisplayed()
    composeRule.onNodeWithText("Back online", substring = true).assertDoesNotExist()
    assertEquals(0, offlineBanners())

    // The first account's sync is no longer followed.
    composeRule.runOnIdle { first.sent.tryEmit(TripSentWork(photos = 5)) }
    composeRule.onNodeWithText("Back online", substring = true).assertDoesNotExist()

    // The new account is told its own work only, without the first account's photo.
    composeRule.runOnIdle { second.sent.tryEmit(TripSentWork(photos = 2)) }
    composeRule.onNodeWithText("Back online · sent 2 photos").assertIsDisplayed()
    composeRule.runOnIdle { second.state.value = TripSyncState.Offline(0) }
    composeRule.waitUntil(timeoutMillis = 5_000) { offlineBanners() == 1 }
  }

  private fun offlineBanners(): Int =
      composeRule.onAllNodesWithTag(C.Tag.itinerary_offline_banner).fetchSemanticsNodes().size

  @Test
  fun aTripChangeDropsTheOldTripsSyncStateBeforeTheNewOneArrives() {
    val currentTrip = mutableStateOf("trip-id")
    val first = MutableStateFlow<TripSyncState>(TripSyncState.Offline(2))
    // The second trip's queues have not been read yet: its first state comes later.
    val second = MutableStateFlow<TripSyncState?>(null)
    val sync = TripSyncRepository { tripId ->
      if (tripId == "trip-id") first else second.filterNotNull()
    }
    showRoute(fromHistory = false, displayedTripId = { currentTrip.value }, tripSync = sync)
    composeRule.onNodeWithText("Offline · 2 waiting").assertIsDisplayed()

    composeRule.runOnIdle { currentTrip.value = "another-trip" }
    composeRule.onNodeWithText("Offline · 2 waiting").assertDoesNotExist()

    composeRule.runOnIdle { first.value = TripSyncState.Offline(5) }
    composeRule.onNodeWithText("Offline · 5 waiting").assertDoesNotExist()

    composeRule.runOnIdle { second.value = TripSyncState.Synced }
    composeRule.onNodeWithText("Synced").assertIsDisplayed()
  }

  @Test
  fun aTripChangeDropsTheOldTripsConfirmation() {
    val currentTrip = mutableStateOf("trip-id")
    val first = FakeTripSyncRepository()
    val second = FakeTripSyncRepository()
    val sync =
        object : TripSyncRepository {
          private fun of(tripId: String) = if (tripId == "trip-id") first else second

          override fun observe(tripId: String) = of(tripId).observe(tripId)

          override fun confirmations(tripId: String, states: Flow<TripSyncState>) =
              of(tripId).confirmations(tripId, states)
        }
    showRoute(fromHistory = false, displayedTripId = { currentTrip.value }, tripSync = sync)
    composeRule.runOnIdle { first.sent.tryEmit(TripSentWork(photos = 1)) }
    composeRule.onNodeWithText("Back online · sent 1 photo").assertIsDisplayed()

    composeRule.runOnIdle { currentTrip.value = "another-trip" }
    composeRule.onNodeWithText("Back online", substring = true).assertDoesNotExist()
    composeRule.runOnIdle { first.sent.tryEmit(TripSentWork(photos = 5)) }
    composeRule.onNodeWithText("Back online", substring = true).assertDoesNotExist()

    composeRule.runOnIdle { second.sent.tryEmit(TripSentWork(photos = 2)) }
    composeRule.onNodeWithText("Back online · sent 2 photos").assertIsDisplayed()
  }

  @Test
  fun theFirstFrameOfAnotherTripNeverShowsTheOldTripsSyncState() {
    val currentTrip = mutableStateOf("trip-id")
    var newTripComposed = false
    val sync = TripSyncRepository { tripId ->
      newTripComposed = tripId == "another-trip"
      flowOf(if (newTripComposed) TripSyncState.Synced else TripSyncState.Offline(2))
    }
    showRoute(fromHistory = false, displayedTripId = { currentTrip.value }, tripSync = sync)
    composeRule.onNodeWithText("Offline · 2 waiting").assertIsDisplayed()

    composeRule.mainClock.autoAdvance = false
    composeRule.runOnUiThread {
      currentTrip.value = "another-trip"
      // With the clock paused, the change must be sent to the composition by hand.
      Snapshot.sendApplyNotifications()
    }
    // The new trip is first observed in the frame that first shows it.
    var frames = 0
    while (!newTripComposed && frames++ < 10) composeRule.mainClock.advanceTimeByFrame()
    assertTrue(newTripComposed)

    composeRule.onNodeWithText("Offline · 2 waiting").assertDoesNotExist()
  }

  @Test
  fun aSyncConfirmationWaitsUntilUndoIsNoLongerOffered() {
    val sync = FakeTripSyncRepository()
    val auth = signedInAuth()
    val removals = ActivityRemovalViewModel(FakeActivityRepository(), auth)
    val lunch = PendingActivityRemoval("trip-id", "lunch", "Lunch")
    showRoute(
        fromHistory = false,
        authRepository = auth,
        tripSync = sync,
        activityRemovals = removals,
    )
    composeRule.runOnIdle {
      removals.remove(lunch, undoWindowMillis = 600_000)
      sync.sent.tryEmit(TripSentWork(photos = 1))
    }
    composeRule.onNodeWithText("Undo").assertIsDisplayed()
    composeRule.onNodeWithText("Back online", substring = true).assertDoesNotExist()

    composeRule.onNodeWithText("Undo").performClick()

    composeRule.onNodeWithText("Undo").assertDoesNotExist()
    composeRule.onNodeWithText("Back online · sent 1 photo").assertIsDisplayed()
  }

  @Test
  fun aSyncThatEndsBehindAnotherPageIsConfirmedOnReturn() {
    val sync = FakeTripSyncRepository()
    lateinit var nav: NavHostController
    showRoute(fromHistory = false, tripSync = sync, onNavReady = { nav = it })
    composeRule.onNodeWithText("Open trip").performClick()
    composeRule.onNodeWithText("Synced").assertIsDisplayed()
    composeRule.runOnIdle { nav.navigate("edit") }
    composeRule.onNodeWithText("Editing activity").assertIsDisplayed()

    composeRule.runOnIdle { sync.sent.tryEmit(sentEdits("edit")) }
    composeRule.runOnIdle { nav.popBackStack() }

    composeRule.onNodeWithText("Back online · sent 1 plan change").assertIsDisplayed()
  }

  @Test
  fun aSyncConfirmationSaysWhatWasSent() {
    val sync = FakeTripSyncRepository(TripSyncState.Syncing)
    val shown = sentEdits("one", "two", photos = 1)
    showRoute(fromHistory = false, tripSync = sync)

    composeRule.runOnIdle {
      sync.state.value = TripSyncState.Synced
      sync.sent.tryEmit(shown)
    }

    composeRule
        .onNodeWithTag(C.Tag.trip_sync_confirmation)
        .assert(hasAnyDescendant(hasText("Back online · sent 2 plan changes and 1 photo")))
    composeRule.runOnIdle { assertTrue(sync.acknowledged.isEmpty()) }
    composeRule.onNodeWithContentDescription("Dismiss").performClick()
    composeRule.runOnIdle { assertEquals(listOf(shown), sync.acknowledged.map { it.second }) }
  }

  @Test
  fun aSyncConfirmationSurvivesRotationAndIsNotShownAgainOnceDismissed() {
    val sync = FakeTripSyncRepository(TripSyncState.Syncing)
    val restoration = StateRestorationTester(composeRule)
    showRoute(fromHistory = false, tripSync = sync, restoration = restoration)
    val message = "Back online · sent 3 photos"

    composeRule.runOnIdle {
      sync.state.value = TripSyncState.Synced
      sync.sent.tryEmit(TripSentWork(photos = 3))
    }
    composeRule.onAllNodesWithText(message).assertCountEquals(1)

    // The header recomposes with each state; the confirmation is not repeated.
    composeRule.runOnIdle { sync.state.value = TripSyncState.Syncing }
    composeRule.runOnIdle { sync.state.value = TripSyncState.Synced }
    composeRule.onAllNodesWithText(message).assertCountEquals(1)

    // The user was not told everything yet, so the rotated screen still says it.
    restoration.emulateSavedInstanceStateRestore()
    composeRule.onAllNodesWithText(message).assertCountEquals(1)

    composeRule.onNodeWithContentDescription("Dismiss").performClick()
    composeRule.onNodeWithText(message).assertDoesNotExist()
    restoration.emulateSavedInstanceStateRestore()
    composeRule.onNodeWithText(message).assertDoesNotExist()
  }

  @Test
  fun aSecondConfirmationWhileTheFirstIsShownIsAddedToIt() {
    val sync = FakeTripSyncRepository(TripSyncState.Syncing)
    showRoute(fromHistory = false, tripSync = sync)

    composeRule.runOnIdle {
      sync.state.value = TripSyncState.Synced
      sync.sent.tryEmit(TripSentWork(photos = 1))
    }
    composeRule.onNodeWithText("Back online · sent 1 photo").assertIsDisplayed()
    composeRule.runOnIdle { sync.sent.tryEmit(TripSentWork(photos = 1)) }

    composeRule.onNodeWithText("Back online · sent 2 photos").assertIsDisplayed()
  }

  @Test
  fun aDismissedConfirmationDoesNotComeBackWhenTheStateChanges() {
    val sync = FakeTripSyncRepository(TripSyncState.Syncing)
    showRoute(fromHistory = false, tripSync = sync)
    val message = "Back online · sent 1 plan change"

    composeRule.runOnIdle {
      sync.state.value = TripSyncState.Synced
      sync.sent.tryEmit(sentEdits("edit"))
    }
    composeRule.onNodeWithText(message).assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Dismiss").performClick()
    composeRule.onNodeWithText(message).assertDoesNotExist()

    composeRule.runOnIdle { sync.state.value = TripSyncState.Offline(0) }
    composeRule.runOnIdle { sync.state.value = TripSyncState.Synced }
    composeRule.onNodeWithText(message).assertDoesNotExist()
  }

  @Test
  fun thePlanTabShowsOneOfflineBannerOnlyWhileOffline() {
    val sync = FakeTripSyncRepository(TripSyncState.Offline(1))
    showRoute(fromHistory = false, tripSync = sync)

    composeRule.waitUntil(timeoutMillis = 5_000) {
      composeRule
          .onAllNodesWithTag(C.Tag.itinerary_offline_banner)
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    composeRule.onAllNodesWithTag(C.Tag.itinerary_offline_banner).assertCountEquals(1)
    composeRule.onNodeWithTag(C.Tag.itinerary_offline_banner).assertIsDisplayed()

    composeRule.runOnIdle { sync.state.value = TripSyncState.Syncing }
    composeRule.onNodeWithTag(C.Tag.itinerary_offline_banner).assertDoesNotExist()
    composeRule.runOnIdle { sync.state.value = TripSyncState.Synced }
    composeRule.onNodeWithTag(C.Tag.itinerary_offline_banner).assertDoesNotExist()

    composeRule.runOnIdle { sync.state.value = TripSyncState.Offline(0) }
    composeRule.onAllNodesWithTag(C.Tag.itinerary_offline_banner).assertCountEquals(1)
  }

  @Test
  fun lastTimeIsKeptWhileOfflineAndSyncingUntilAServerConfirmedRefresh() {
    val connectivity = FakeConnectivityRepository(isOnlineInitially = false)
    val sync = FakeTripSyncRepository(TripSyncState.Offline(1))
    val zone = ZoneId.systemDefault()
    val previous = today().atTime(9, 15).atZone(zone).toInstant()
    val refreshed = today().atTime(17, 40).atZone(zone).toInstant()
    var confirmed = false
    showRoute(
        fromHistory = false,
        connectivity = connectivity,
        tripSync = sync,
        tripRepositoryFor = { trip ->
          object : TripRepository by FakeTripRepository(trips = listOf(trip)) {
            // Until the server confirms the plan, reads come from the cache with the stored time.
            override suspend fun readTripPlan(tripId: String): TripPlanRead =
                if (confirmed) {
                  TripPlanRead(TripReadResult.ServerConfirmed(trip), lastConfirmedAt = refreshed)
                } else {
                  TripPlanRead(TripReadResult.Cached(trip), lastConfirmedAt = previous)
                }
          }
        },
    )
    val shownBefore = lastText()

    composeRule.runOnIdle {
      sync.state.value = TripSyncState.Syncing
      connectivity.online.value = true
    }
    composeRule.onNodeWithText("Syncing…").assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(shownBefore, lastText()) }

    composeRule.runOnIdle {
      confirmed = true
      connectivity.online.value = false
    }
    composeRule.runOnIdle { connectivity.online.value = true }
    composeRule.waitUntil(timeoutMillis = 5_000) { lastText() != shownBefore }
  }

  private fun lastText(): String =
      composeRule
          .onNodeWithTag(C.Tag.trip_sync_last, useUnmergedTree = true)
          .fetchSemanticsNode()
          .config[SemanticsProperties.Text]
          .joinToString()

  @Test
  fun reconnectRefreshesTheCachedPlanAndPublishesItsFirstConfirmedTime() {
    val connectivity = FakeConnectivityRepository(isOnlineInitially = false)
    var reads = 0
    showRoute(
        fromHistory = false,
        connectivity = connectivity,
        tripRepositoryFor = { trip ->
          object : TripRepository by FakeTripRepository(trips = listOf(trip)) {
            override suspend fun readTripPlan(tripId: String): TripPlanRead {
              assertEquals(trip.uid, tripId)
              reads++
              return if (connectivity.online.value) {
                TripPlanRead(TripReadResult.ServerConfirmed(trip), lastConfirmedAt = Instant.EPOCH)
              } else {
                TripPlanRead(TripReadResult.Cached(trip))
              }
            }
          }
        },
    )

    composeRule.onNodeWithText("Offline").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_sync_last).assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(1, reads)
      connectivity.online.value = true
    }
    composeRule.onNodeWithText("Synced").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_sync_last).assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(2, reads) }
  }

  @Test
  fun reconnectRefreshFailureKeepsTheCachedPlanVisible() {
    val connectivity = FakeConnectivityRepository(isOnlineInitially = false)
    val activities = ControlledTripActivities()
    var reads = 0
    showRoute(
        fromHistory = false,
        activityRepository = activities,
        connectivity = connectivity,
        tripRepositoryFor = { trip ->
          object : TripRepository by FakeTripRepository(trips = listOf(trip)) {
            override suspend fun readTripPlan(tripId: String): TripPlanRead {
              reads++
              if (reads > 1) throw IOException("Refresh failed")
              return TripPlanRead(
                  TripReadResult.Cached(trip),
                  TripReadResult.Cached(emptyList()),
              )
            }
          }
        },
    )

    composeRule.onNodeWithText("Lisbon & Porto").assertIsDisplayed()
    composeRule.runOnIdle {
      activities.emit(0, listOf(activities.activity("cached")))
      connectivity.online.value = true
    }
    composeRule.waitUntil(timeoutMillis = 5_000) { reads == 2 }

    composeRule.onNodeWithText("Lisbon & Porto").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("cached")).assertExists()
    composeRule.runOnIdle { assertEquals(1, activities.requests.size) }
  }

  @Test
  fun tripUnavailableOfflineShowsDedicatedMessage() {
    var reads = 0
    showRoute(
        fromHistory = false,
        connectivity = FakeConnectivityRepository(isOnlineInitially = false),
        tripRepositoryFor = {
          object : TripRepository by FakeTripRepository() {
            override suspend fun readTripPlan(tripId: String): TripPlanRead {
              reads++
              return TripPlanRead(TripReadResult.UnavailableOffline)
            }
          }
        },
    )

    composeRule
        .onNodeWithText("This trip is unavailable offline. Reconnect and try again.")
        .assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerary_retry).performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) { reads == 2 }
  }

  @Test
  fun highlightedVoteShowsOfflineMessageWhenTripIsUnavailable() {
    showRoute(
        fromHistory = false,
        highlightedVoteId = "vote-id",
        connectivity = FakeConnectivityRepository(isOnlineInitially = false),
        tripRepositoryFor = {
          object : TripRepository by FakeTripRepository() {
            override suspend fun readTripPlan(tripId: String): TripPlanRead =
                TripPlanRead(TripReadResult.UnavailableOffline)
          }
        },
    )

    composeRule
        .onNodeWithText("This trip is unavailable offline. Reconnect and try again.")
        .assertIsDisplayed()
  }

  @Test
  fun highlightedVoteShowsRetryableMessageWhenTripLoadFails() {
    showRoute(
        fromHistory = false,
        highlightedVoteId = "vote-id",
        tripRepositoryFor = {
          object : TripRepository by FakeTripRepository() {
            override suspend fun readTripPlan(tripId: String): TripPlanRead =
                throw IOException("Trip load failed")
          }
        },
    )

    composeRule
        .onNodeWithText(composeRule.activity.getString(R.string.trip_map_trip_load_error))
        .assertIsDisplayed()
  }

  @Test
  fun defaultConnectivityRepositoryCanBeCreated() {
    showRoute(fromHistory = false, connectivity = null)

    composeRule.onNodeWithText("Lisbon & Porto").assertIsDisplayed()
  }

  @Test
  fun goingOfflineDoesNotRefreshTheTrip() {
    val connectivity = FakeConnectivityRepository()
    var reads = 0
    showRoute(
        fromHistory = false,
        connectivity = connectivity,
        tripRepositoryFor = { trip ->
          object : TripRepository by FakeTripRepository(trips = listOf(trip)) {
            override suspend fun readTripPlan(tripId: String): TripPlanRead {
              reads++
              return TripPlanRead(TripReadResult.ServerConfirmed(trip))
            }
          }
        },
    )

    composeRule.runOnIdle {
      assertEquals(1, reads)
      connectivity.online.value = false
    }
    composeRule.onNodeWithText("Offline").assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(1, reads) }
  }

  @Test
  fun tappingAnActivityOfAnActiveTripOpensItWithTheTripDates() {
    val activities = FakeActivityRepository(currentUserId = "member")
    val lunch = runBlocking { activities.createActivity("trip-id", "lunch", lunchOn(today())) }
    val opened = mutableListOf<Pair<ActivityFormTrip, String>>()
    showRoute(
        fromHistory = false,
        activityRepository = activities,
        onEditActivity = { trip, id -> opened += trip to id },
    )

    composeRule.waitUntil(5_000) { activityRowExists(lunch.uid) }
    composeRule.onNode(clickableInRow(lunch.uid)).performClick()

    composeRule.runOnIdle {
      assertEquals(
          listOf(
              ActivityFormTrip("Lisbon & Porto", today().minusDays(1), today().plusDays(1)) to
                  "lunch"
          ),
          opened,
      )
    }
  }

  // Each test sets only one of the two read-only reasons, so neither can hide the other's removal.
  @Test
  fun activitiesOfAnEndedTripOpenedNormallyCannotBeOpenedForEditing() {
    assertActivitiesCannotBeEdited(fromHistory = false, ended = true)
  }

  @Test
  fun activitiesOfAnActiveTripOpenedFromHistoryCannotBeOpenedForEditing() {
    assertActivitiesCannotBeEdited(fromHistory = true, ended = false)
  }

  private fun assertActivitiesCannotBeEdited(fromHistory: Boolean, ended: Boolean) {
    val activities = FakeActivityRepository(currentUserId = "member")
    // The plan opens on today while the trip runs, and on its last day once it has ended.
    val day = if (ended) today().minusDays(1) else today()
    val lunch = runBlocking { activities.createActivity("trip-id", "lunch", lunchOn(day)) }
    val opened = mutableListOf<String>()
    showRoute(
        fromHistory = fromHistory,
        ended = ended,
        activityRepository = activities,
        onEditActivity = { _, id -> opened += id },
    )

    // The row is shown, so the missing click action is not just a missing row.
    composeRule.waitUntil(5_000) { activityRowExists(lunch.uid) }
    composeRule.onAllNodes(clickableInRow(lunch.uid)).assertCountEquals(0)
    composeRule.runOnIdle { assertTrue(opened.isEmpty()) }
  }

  private fun today(): LocalDate = LocalDate.now(ZoneId.systemDefault())

  private fun lunchOn(day: LocalDate) =
      ActivityDraft(
          "Lunch",
          null,
          TripLocation(38.7, -9.1, "Time Out Market"),
          day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant(),
          null,
      )

  private fun activityRowExists(activityId: String) =
      composeRule
          .onAllNodesWithTag(C.Tag.itineraryActivity(activityId))
          .fetchSemanticsNodes()
          .isNotEmpty()

  private fun clickableInRow(activityId: String) =
      hasClickAction() and
          (hasTestTag(C.Tag.itineraryActivity(activityId)) or
              hasAnyAncestor(hasTestTag(C.Tag.itineraryActivity(activityId))))

  @Test
  fun anOpenAddSheetClosesWhenTheTripBecomesReadOnly() {
    val historyMode = mutableStateOf(false)
    showRoute(
        fromHistory = false,
        historyMode = { historyMode.value },
        onCreateSuggestion = { _, _ -> error("A read-only trip cannot open suggestion creation") },
    )
    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    composeRule.onNodeWithText("Suggest a place").assertIsDisplayed()

    composeRule.runOnIdle { historyMode.value = true }

    composeRule.onNodeWithTag(C.Tag.trip_add_sheet).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.trip_add_button).assertDoesNotExist()

    composeRule.runOnIdle { historyMode.value = false }

    composeRule.onNodeWithTag(C.Tag.trip_add_sheet).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_add_sheet).assertIsDisplayed()
  }

  @Test
  fun openAddSheetUsesTheUpdatedSuggestionAction() {
    val calls = mutableListOf<String>()
    val action =
        mutableStateOf<(ActivityFormTrip, String) -> Unit>({ _, _ -> calls.add("initial") })
    showRoute(fromHistory = false, suggestionAction = { action.value })
    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    val suggest = composeRule.onNodeWithText("Suggest a place")
    suggest.assertIsDisplayed()

    composeRule.runOnIdle { action.value = { _, author -> calls.add("updated by $author") } }
    suggest.performClick()

    composeRule.runOnIdle { assertEquals(listOf("updated by member"), calls) }
  }

  @Test
  fun accountChangeBeforeTheObserverUpdatesBlocksOldPlanActionsAndRendering() {
    val auth = signedInAuth()
    val reported = MutableStateFlow(auth.getCurrentUser())
    val delayedAuth =
        object : AuthRepository by auth {
          override fun observeCurrentUser() = reported
        }
    val activities = ControlledTripActivities()
    val history = mutableStateOf(false)
    var editClicks = 0
    var memberClicks = 0
    showRoute(
        fromHistory = false,
        historyMode = { history.value },
        authRepository = delayedAuth,
        activityRepository = activities,
        onEditActivity = { _, _ -> editClicks++ },
        onMembersClick = { memberClicks++ },
    )
    composeRule.runOnIdle { activities.emit(0, listOf(activities.activity("old"))) }
    val edit = composeRule.onNode(clickableInRow("old"))
    val members = composeRule.onNodeWithTag(C.Tag.trip_member_avatars)
    edit.performClick()
    members.performClick()

    val next = AuthenticatedUser("second", "Second", null, null)
    composeRule.runOnIdle { auth.setCurrentAccount(next) }
    edit.performClick()
    members.performClick()
    composeRule.runOnIdle {
      assertEquals(1, editClicks)
      assertEquals(1, memberClicks)
      history.value = true
    }
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("old")).assertDoesNotExist()

    composeRule.runOnIdle { reported.value = next }
    composeRule.runOnIdle {
      assertEquals(2, activities.requests.size)
      activities.emit(1, listOf(activities.activity("current")))
    }
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("current")).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itineraryActivity("old")).assertDoesNotExist()
  }

  @Test
  fun aTabCannotBeOpenedForThePreviousAccountBeforeTheObserverUpdates() {
    val auth = signedInAuth()
    val reported = MutableStateFlow(auth.getCurrentUser())
    val delayedAuth =
        object : AuthRepository by auth {
          override fun observeCurrentUser() = reported
        }
    showRoute(fromHistory = false, authRepository = delayedAuth)

    composeRule.runOnIdle {
      auth.setCurrentAccount(AuthenticatedUser("second", "Second", null, null))
    }
    composeRule.onNodeWithText("Votes").performClick()

    composeRule.onNodeWithText("Votes").assertIsNotSelected()
  }

  @Test
  fun addMenuChecksAuthenticationAgainWhenStartingAVote() {
    val auth = signedInAuth()
    var votesStarted = 0
    var signInRequests = 0
    showRoute(
        fromHistory = false,
        authRepository = authBeforeObserverUpdate(auth),
        onCreateVote = { votesStarted++ },
        onAuthenticationRequired = { signInRequests++ },
    )
    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    val vote = composeRule.onNodeWithText("Start a vote")
    vote.assertIsDisplayed()
    auth.signOut()

    vote.performClick()

    composeRule.runOnIdle {
      assertEquals(0, votesStarted)
      assertTrue(signInRequests > 0)
    }
  }

  @Test
  fun aSuggestionChoiceFromTheOldAccountCannotOpenTheForm() {
    val auth = signedInAuth()
    var formsOpened = 0
    showRoute(
        fromHistory = false,
        authRepository = authBeforeObserverUpdate(auth),
        onCreateSuggestion = { _, _ -> formsOpened++ },
    )
    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    val suggest = composeRule.onNodeWithText("Suggest a place")
    suggest.assertIsDisplayed()
    auth.setCurrentAccount(AuthenticatedUser("second", "Second", null, null))

    suggest.performClick()

    composeRule.runOnIdle { assertEquals(0, formsOpened) }
  }

  @Test
  fun addMenuOmitsSuggestionsForAnAccountOutsideTheTrip() {
    val auth =
        FakeAuthRepository(
            AuthenticatedUser("visitor", "Visitor", null, null),
            initiallySignedIn = true,
        )
    showRoute(fromHistory = false, authRepository = auth, onCreateSuggestion = { _, _ -> })
    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    addActivityInSheet().assertIsDisplayed()
    composeRule.onNodeWithText("Suggest a place").assertDoesNotExist()
  }

  @Test
  fun pausingSharingFromThePlanStopsTheMapSession() {
    val locations = FakeLocationRepository(hasPermission = true)
    runBlocking { locations.startSharing("trip-id") }
    showRoute(fromHistory = false, inspectMap = true, locationRepository = locations)
    openMapTab()
    openPlanTab()

    composeRule.onNodeWithText("Pause sharing").performClick()

    composeRule.onNodeWithText("Pause sharing").assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(listOf("trip-id"), locations.stopSharingCalls) }
  }

  @Test
  fun addSheetOffersThreeActionsAndStartsAVote() {
    var createVoteClicks = 0
    showRoute(
        fromHistory = false,
        onCreateVote = { createVoteClicks++ },
        onCreateSuggestion = { _, _ -> },
    )

    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    addActivityInSheet().assertIsDisplayed()
    composeRule.onNodeWithText("Suggest a place").assertIsDisplayed()
    composeRule.onNodeWithText("Start a vote").performClick()

    composeRule.runOnIdle { assertEquals(1, createVoteClicks) }
  }

  @Test
  fun addMenuOpensTheActivityFormOnTheDayShownInThePlan() {
    val days = mutableListOf<LocalDate?>()
    showRoute(fromHistory = false, onCreateActivity = { _, day -> days += day })
    val tomorrow = today().plusDays(1)

    composeRule.onNodeWithTag(C.Tag.itineraryDay(tomorrow)).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    addActivityInSheet().performClick()

    composeRule.runOnIdle { assertEquals(listOf<LocalDate?>(tomorrow), days) }
  }

  @Test
  fun addSheetLetsTheOrganizerInvitePeople() {
    var inviteClicks = 0
    showRoute(fromHistory = false, onInviteClick = { inviteClicks++ })

    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    composeRule.onNodeWithText("Invite people").performClick()

    composeRule.onNodeWithTag(C.Tag.trip_add_sheet).assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(1, inviteClicks) }
  }

  @Test
  fun addSheetHidesInviteFromMembersWhoAreNotTheOrganizer() {
    showRoute(fromHistory = false, ownerId = "organizer", onInviteClick = {})

    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    addActivityInSheet().assertIsDisplayed()
    composeRule.onNodeWithText("Invite people").assertDoesNotExist()
  }

  @Test
  fun addingAnActivityOpensTheFormForTheLoadedTrip() {
    val opened = mutableListOf<Pair<ActivityFormTrip, LocalDate?>>()
    showRoute(fromHistory = false, onCreateActivity = { trip, day -> opened += trip to day })

    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    addActivityInSheet().performClick()

    // Without another choice the form starts on the day the Plan shows, which is today.
    val today = LocalDate.now(ZoneId.systemDefault())
    composeRule.runOnIdle {
      assertEquals(
          listOf(
              ActivityFormTrip("Lisbon & Porto", today.minusDays(1), today.plusDays(1)) to today
          ),
          opened,
      )
    }
  }

  @Test
  fun addingFromAnEmptyDayOfThePlanOpensTheFormOnThatDay() {
    val days = mutableListOf<LocalDate?>()
    showRoute(fromHistory = false, onCreateActivity = { _, day -> days += day })
    val tomorrow = LocalDate.now(ZoneId.systemDefault()).plusDays(1)

    composeRule.onNodeWithTag(C.Tag.itineraryDay(tomorrow)).performClick()
    composeRule.onNodeWithTag(C.Tag.itinerary_add_activity).performClick()

    composeRule.runOnIdle { assertEquals(listOf<LocalDate?>(tomorrow), days) }
  }

  /** A sunny forecast for the remaining days of the trip [showRoute] opens. */
  private fun sunnyTrip(): FakeWeatherRepository {
    val destinationToday = today()
    return FakeWeatherRepository(
        days =
            (0L..1L).map {
              DailyForecast(destinationToday.plusDays(it), WeatherCondition.SUNNY, 16, 10, 5)
            },
        destinationToday = destinationToday,
    )
  }

  @Test
  fun thePlanShowsTheForecastOfTheFirstDestination() {
    val weather = sunnyTrip()
    showRoute(
        fromHistory = false,
        weatherRepository = weather,
        destinations =
            listOf(TripLocation(38.72, -9.14, "Lisbon"), TripLocation(41.15, -8.61, "Porto")),
    )

    composeRule.onNodeWithTag(C.Tag.weather_card).assertIsDisplayed()
    composeRule.onNodeWithText("Weather in Lisbon").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerary_list).assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(1, weather.requests.size) }
  }

  @Test
  fun thePlanShowsNoForecastWithoutAWeatherRepository() {
    showRoute(fromHistory = false)

    composeRule.onNodeWithTag(C.Tag.itinerary_list).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.weather_card).assertDoesNotExist()
  }

  @Test
  fun thePlanShowsNoForecastForATripWithoutADestination() {
    val weather = sunnyTrip()
    showRoute(fromHistory = false, weatherRepository = weather, destinations = emptyList())

    composeRule.onNodeWithTag(C.Tag.itinerary_list).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.weather_card).assertDoesNotExist()
    composeRule.runOnIdle { assertTrue(weather.requests.isEmpty()) }
  }

  @Test
  fun aTripThatCannotBeFoundSaysSoOnThePlanWithoutARetry() {
    showRoute(fromHistory = false, tripStored = false)

    composeRule
        .onNodeWithText("We couldn't open this trip. It may be private or no longer available.")
        .assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerary_retry).assertDoesNotExist()
  }

  @Test
  fun addSheetHasNoPhotoShortcutUntilItCanTakeAPhotoDirectly() {
    showRoute(fromHistory = false)

    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()

    // A shortcut that only switched tabs added little, so it is not offered for now.
    composeRule.onNodeWithTag(C.Tag.trip_add_sheet).assertIsDisplayed()
    composeRule.onNodeWithText("Take a photo").assertDoesNotExist()
  }

  @Test
  fun aSuggestionWithAnOpenVoteLeadsFromThePlanToItsVote() {
    val (suggestion, vote) = fadoSuggestion()
    showRoute(
        fromHistory = false,
        activityRepository = FakeActivityRepository(listOf(suggestion)),
        voteRepository = InMemoryVoteRepository(listOf(vote)),
    )

    composeRule.onNodeWithText("Fado night").assertDoesNotExist()
    composeRule.onNodeWithText("1 suggestion waiting for votes").performClick()

    composeRule.onNodeWithText("Fado night").assertIsDisplayed()
  }

  @Test
  fun theSuggestionsRowAsksASignedOutUserToSignInAndStaysOnThePlan() {
    val (suggestion, vote) = fadoSuggestion()
    val auth = signedInAuth()
    var authenticationRequests = 0
    showRoute(
        fromHistory = false,
        activityRepository = FakeActivityRepository(listOf(suggestion)),
        voteRepository = InMemoryVoteRepository(listOf(vote)),
        authRepository = authBeforeObserverUpdate(auth),
        onAuthenticationRequired = { authenticationRequests++ },
    )

    auth.signOut()
    composeRule.onNodeWithText("1 suggestion waiting for votes").performClick()

    composeRule.runOnIdle { assertEquals(1, authenticationRequests) }
    composeRule.onNodeWithTag(C.Tag.itinerary_screen).assertIsDisplayed()
    composeRule.onNodeWithText("Fado night").assertDoesNotExist()
  }

  @Test
  fun addButtonIsHiddenOnAPastTrip() {
    showRoute(fromHistory = true)

    composeRule.onAllNodesWithTag(C.Tag.trip_add_button).assertCountEquals(0)
  }

  // Let the click see the new session before the auth observer delivers it to the route.
  private fun authBeforeObserverUpdate(auth: FakeAuthRepository): AuthRepository {
    val account = auth.getCurrentUser()
    return object : AuthRepository by auth {
      override fun observeCurrentUser() = flowOf(account)
    }
  }

  /** A photo repository that records each read of the trip's photos in [requests]. */
  private fun countingPhotos(
      requests: MutableList<String>,
      photos: List<TripPhoto> = emptyList(),
  ): PhotoRepository =
      object : PhotoRepository by FakePhotoRepository(composeRule.activity.cacheDir) {
        override fun tripPhotos(tripId: String): Flow<List<TripPhoto>> {
          requests += tripId
          return flowOf(photos)
        }
      }

  private fun signedInAuth() =
      FakeAuthRepository(
          AuthenticatedUser("member", "Member", null, null),
          initiallySignedIn = true,
      )

  private fun trip(
      endDate: LocalDate = LocalDate.now(ZoneId.systemDefault()).plusDays(1),
      destinations: List<TripLocation> = listOf(TripLocation(38.7, -9.1, "Lisbon")),
      ownerId: String = "member",
  ): Trip {
    val zone = ZoneId.systemDefault()
    val start = LocalDate.now(zone).minusDays(1).atStartOfDay(zone).toInstant()
    val end = endDate.atStartOfDay(zone).toInstant()
    return Trip(
        uid = "trip-id",
        name = "Lisbon & Porto",
        description = null,
        destinations = destinations,
        startDate = Timestamp(start.epochSecond, start.nano),
        endDate = Timestamp(end.epochSecond, end.nano),
        flexibleDates = false,
        travelMode = TravelMode.GROUP,
        travelerCount = 2,
        ownerId = ownerId,
        memberIds = listOf("member", ownerId).distinct(),
        status = TripStatus.ACTIVE,
        createdAt = Timestamp(Instant.EPOCH.epochSecond, 0),
    )
  }

  // The empty plan offers the same action, so only the add sheet's option is targeted.
  private fun addActivityInSheet() =
      composeRule.onNode(
          hasText("Add an activity") and hasAnyAncestor(hasTestTag(C.Tag.trip_add_sheet))
      )
}

/** A clock whose time a test moves forward, e.g. past midnight. */
private class MutableClock(var instant: Instant, private val zone: ZoneId) : Clock() {
  override fun getZone(): ZoneId = zone

  override fun withZone(zone: ZoneId): Clock = MutableClock(instant, zone)

  override fun instant(): Instant = instant
}
