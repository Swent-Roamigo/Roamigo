// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.photos

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.R
import com.swent.roamigo.model.connectivity.FakeConnectivityRepository
import com.swent.roamigo.model.location.DeviceLocation
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.photo.FakePhotoRepository
import com.swent.roamigo.model.photo.PhotoModule
import com.swent.roamigo.model.photo.PhotoRepository
import com.swent.roamigo.model.photo.PhotoUploadStatus
import com.swent.roamigo.model.photo.pendingPhoto
import com.swent.roamigo.model.photo.tripPhoto
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** A screen that can only explain a refusal once, as the system does after the first one. */
class RationaleActivity : ComponentActivity() {
  override fun shouldShowRequestPermissionRationale(permission: String) = true
}

/** Answers the permission dialog and the camera by itself, and records what was launched. */
private class FakeRegistry : ActivityResultRegistry() {
  val launched = mutableListOf<Pair<ActivityResultContract<*, *>, Any?>>()
  var permissionGranted = true
  var pictureTaken = true
  var cameraInstalled = true

  @Suppress("UNCHECKED_CAST")
  override fun <I, O> onLaunch(
      requestCode: Int,
      contract: ActivityResultContract<I, O>,
      input: I,
      options: ActivityOptionsCompat?,
  ) {
    launched += contract to input
    if (contract is ActivityResultContracts.TakePicture && !cameraInstalled) {
      throw ActivityNotFoundException()
    }
    when (contract) {
      is ActivityResultContracts.RequestPermission ->
          dispatchResult(requestCode, permissionGranted as O)
      is ActivityResultContracts.TakePicture -> dispatchResult(requestCode, pictureTaken as O)
    }
  }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PhotosRouteTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

  private val registry = FakeRegistry()
  private val connectivity = FakeConnectivityRepository()
  private lateinit var repository: FakePhotoRepository

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    repository = FakePhotoRepository(File(context.filesDir, PhotoModule.PHOTO_DIRECTORY))
  }

  private fun allowCamera() {
    shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
        .grantPermissions(Manifest.permission.CAMERA)
  }

  private var openMapCalls = 0

  private fun show(
      activity: Activity? = null,
      locationRepository: FakeLocationRepository = FakeLocationRepository(),
      photoRepository: PhotoRepository = repository,
      currentUserId: String? = null,
      photographerNames: Map<String, String> = emptyMap(),
      photographerNamesState: PhotographerNamesState = PhotographerNamesState.LOADED,
  ) {
    val owner =
        object : ActivityResultRegistryOwner {
          override val activityResultRegistry = registry
        }
    composeRule.setContent {
      RoamigoTheme {
        CompositionLocalProvider(
            LocalActivityResultRegistryOwner provides owner,
            LocalActivity provides (activity ?: composeRule.activity),
        ) {
          PhotosRoute(
              photoRepository = photoRepository,
              connectivityRepository = connectivity,
              locationRepository = locationRepository,
              tripId = "trip",
              currentUserId = currentUserId,
              onOpenMap = { openMapCalls++ },
              photographerNames = photographerNames,
              photographerNamesState = photographerNamesState,
              // Keep camera-flow tests independent of the host filesystem's path separators.
              photoUri = { file ->
                Uri.parse("content://com.swent.roamigo.fileprovider/${file.name}")
              },
          )
        }
      }
    }
  }

  private fun tap(tag: String) {
    composeRule.onNodeWithTag(tag).performClick()
    composeRule.waitForIdle()
  }

  /** Stands in for the camera app: writes the picture into the file it was asked to fill. */
  private fun writePicture(): File {
    val uri =
        launched(ActivityResultContracts.TakePicture::class.java).last().second as android.net.Uri
    val folder = File(composeRule.activity.filesDir, PhotoModule.PHOTO_DIRECTORY)
    return File(folder, uri.lastPathSegment!!).also { it.writeText("jpeg") }
  }

  private fun launched(contract: Class<*>) =
      registry.launched.filter { contract.isInstance(it.first) }

  @Test
  fun opensTheCameraStraightAwayWhenItIsAllowed() {
    allowCamera()
    show()

    tap(C.Tag.photos_take_photo)

    assertTrue(launched(ActivityResultContracts.RequestPermission::class.java).isEmpty())
    val uri =
        launched(ActivityResultContracts.TakePicture::class.java).single().second as android.net.Uri
    assertEquals("com.swent.roamigo.fileprovider", uri.authority)
    composeRule.onNodeWithTag(C.Tag.photo_preview).assertIsDisplayed()
  }

  @Test
  fun explainsThenAsksThenOpensTheCamera() {
    show()

    tap(C.Tag.photos_take_photo)
    composeRule.onNodeWithTag(C.Tag.camera_rationale_sheet).assertIsDisplayed()
    tap(C.Tag.camera_rationale_continue)

    assertEquals(
        Manifest.permission.CAMERA,
        launched(ActivityResultContracts.RequestPermission::class.java).single().second,
    )
    assertEquals(1, launched(ActivityResultContracts.TakePicture::class.java).size)
    composeRule.onNodeWithTag(C.Tag.photo_preview).assertIsDisplayed()
  }

  @Test
  fun keepsThePhotoAndGoesBackToTheList() {
    allowCamera()
    registry.pictureTaken = true
    show()
    tap(C.Tag.photos_take_photo)
    writePicture()

    tap(C.Tag.photo_preview_save)

    composeRule.onNodeWithTag(C.Tag.photos_screen).assertIsDisplayed()
    val photos = runBlocking { repository.pendingPhotos("trip").first() }
    assertEquals(1, photos.size)
    composeRule.onNodeWithTag(C.Tag.photos_item_prefix + photos.single().id).assertIsDisplayed()
  }

  @Test
  fun explainsARefusalTheSystemWillRepeat() {
    registry.permissionGranted = false
    val activity = Robolectric.buildActivity(RationaleActivity::class.java).setup().get()
    show(activity)

    tap(C.Tag.photos_take_photo)
    tap(C.Tag.camera_rationale_continue)

    composeRule.onNodeWithTag(C.Tag.camera_denied_sheet).assertIsDisplayed()
    assertTrue(launched(ActivityResultContracts.TakePicture::class.java).isEmpty())
  }

  @Test
  fun sendsTheUserToSettingsAfterAFinalRefusal() {
    registry.permissionGranted = false
    show()

    tap(C.Tag.photos_take_photo)
    tap(C.Tag.camera_rationale_continue)
    composeRule.onNodeWithTag(C.Tag.camera_blocked_sheet).assertIsDisplayed()
    tap(C.Tag.camera_blocked_open_settings)

    val intent: Intent = shadowOf(composeRule.activity).nextStartedActivity
    assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
    assertEquals("package:com.swent.roamigo", intent.data.toString())
  }

  @Test
  fun tellsTheUserWhenTheSettingsCannotBeOpened() {
    registry.permissionGranted = false
    // Makes starting an activity that no app can handle throw, as it does on a locked-down device.
    shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
        .checkActivities(true)
    show()
    tap(C.Tag.photos_take_photo)
    tap(C.Tag.camera_rationale_continue)

    tap(C.Tag.camera_blocked_open_settings)

    assertEquals(
        composeRule.activity.getString(R.string.photos_no_settings),
        ShadowToast.getTextOfLatestToast(),
    )
    composeRule.onNodeWithTag(C.Tag.photos_screen).assertIsDisplayed()

    // Coming back later with the camera allowed must not open it: nothing was waited for.
    allowCamera()
    val scenario = composeRule.activityRule.scenario
    scenario.moveToState(Lifecycle.State.STARTED)
    scenario.moveToState(Lifecycle.State.RESUMED)
    composeRule.waitForIdle()

    assertTrue(launched(ActivityResultContracts.TakePicture::class.java).isEmpty())
  }

  @Test
  fun takesThePhotoAfterTheCameraWasAllowedInSettings() {
    registry.permissionGranted = false
    show()
    tap(C.Tag.photos_take_photo)
    tap(C.Tag.camera_rationale_continue)
    tap(C.Tag.camera_blocked_open_settings)
    assertTrue(launched(ActivityResultContracts.TakePicture::class.java).isEmpty())

    allowCamera()
    // The app goes behind the settings and comes back.
    val scenario = composeRule.activityRule.scenario
    scenario.moveToState(Lifecycle.State.STARTED)
    scenario.moveToState(Lifecycle.State.RESUMED)
    composeRule.waitForIdle()

    assertEquals(1, launched(ActivityResultContracts.TakePicture::class.java).size)
  }

  @Test
  fun doesNotTakeAPhotoOnReturnWhenTheCameraIsStillRefused() {
    registry.permissionGranted = false
    show()
    tap(C.Tag.photos_take_photo)
    tap(C.Tag.camera_rationale_continue)
    tap(C.Tag.camera_blocked_open_settings)

    val scenario = composeRule.activityRule.scenario
    scenario.moveToState(Lifecycle.State.STARTED)
    scenario.moveToState(Lifecycle.State.RESUMED)
    composeRule.waitForIdle()

    assertTrue(launched(ActivityResultContracts.TakePicture::class.java).isEmpty())
  }

  @Test
  fun tellsTheUserWhenThereIsNoCameraApp() {
    allowCamera()
    registry.cameraInstalled = false
    show()

    tap(C.Tag.photos_take_photo)

    assertEquals(
        composeRule.activity.getString(R.string.photos_no_camera),
        ShadowToast.getTextOfLatestToast(),
    )
    composeRule.onNodeWithTag(C.Tag.photos_screen).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photo_preview).assertDoesNotExist()
  }

  @Test
  fun staysOnTheListWhenTheCameraIsCancelled() {
    allowCamera()
    registry.pictureTaken = false
    show()

    tap(C.Tag.photos_take_photo)

    composeRule.onNodeWithTag(C.Tag.photos_screen).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photo_preview).assertDoesNotExist()
  }

  @Test
  fun retakingOpensTheCameraAgain() {
    allowCamera()
    show()
    tap(C.Tag.photos_take_photo)

    tap(C.Tag.photo_preview_retake)

    assertEquals(2, launched(ActivityResultContracts.TakePicture::class.java).size)
  }

  @Test
  fun backClosesThePreviewAndThrowsThePhotoAway() {
    allowCamera()
    show()
    tap(C.Tag.photos_take_photo)
    val file = writePicture()

    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
    composeRule.waitForIdle()

    composeRule.onNodeWithTag(C.Tag.photos_screen).assertIsDisplayed()
    assertFalse(file.exists())
  }

  @Test
  fun closingThePreviewReturnsToTheList() {
    allowCamera()
    show()
    tap(C.Tag.photos_take_photo)

    tap(C.Tag.photo_preview_close)

    composeRule.onNodeWithTag(C.Tag.photos_screen).assertIsDisplayed()
  }

  @Test
  fun anUploadedPhotoOpensFullScreenAndTheCloseButtonGoesBack() {
    repository.setUploaded(listOf(tripPhoto("a")))
    show()

    tap(C.Tag.photos_uploaded_prefix + "a")
    composeRule.onNodeWithTag(C.Tag.photo_viewer).assertIsDisplayed()
    tap(C.Tag.photo_viewer_close)

    composeRule.onNodeWithTag(C.Tag.photos_screen).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photo_viewer).assertDoesNotExist()
  }

  @Test
  fun anotherMembersPhotoIsCreditedToThemInTheViewer() {
    repository.setUploaded(listOf(tripPhoto("a", uploadedBy = "alice")))
    show(currentUserId = "bob", photographerNames = mapOf("alice" to "Alice", "bob" to "Bob"))

    tap(C.Tag.photos_uploaded_prefix + "a")

    composeRule.onNodeWithTag(C.Tag.photo_viewer_caption).assertTextContains("Alice")
  }

  @Test
  fun aPhotoIsNotCreditedToAnUnknownPhotographerWhileNamesLoad() {
    repository.setUploaded(listOf(tripPhoto("a", uploadedBy = "alice")))
    show(currentUserId = "bob", photographerNamesState = PhotographerNamesState.LOADING)

    tap(C.Tag.photos_uploaded_prefix + "a")

    composeRule
        .onNodeWithTag(C.Tag.photo_viewer_caption)
        .assertTextContains("Loading photographer…")
  }

  @Test
  fun backClosesTheFullScreenPhoto() {
    repository.setUploaded(listOf(tripPhoto("a")))
    show()
    tap(C.Tag.photos_uploaded_prefix + "a")

    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
    composeRule.waitForIdle()

    composeRule.onNodeWithTag(C.Tag.photos_screen).assertIsDisplayed()
  }

  @Test
  fun offLocationPillOpensTheMapWithoutAskingForTheLocation() {
    val location = FakeLocationRepository()
    allowCamera()
    show(locationRepository = location)
    tap(C.Tag.photos_take_photo)
    writePicture()
    waitForPill("Location off · Turn on in Map")

    tap(C.Tag.photo_preview_location)

    assertEquals(1, openMapCalls)
    assertTrue(launched(ActivityResultContracts.RequestMultiplePermissions::class.java).isEmpty())
    assertTrue(
        launched(ActivityResultContracts.RequestPermission::class.java).all {
          it.second == Manifest.permission.CAMERA
        }
    )
    assertEquals(0, location.getCurrentLocationCalls)
  }

  @Test
  fun attachedLocationPillDoesNothingWhenTapped() {
    allowCamera()
    show(
        locationRepository =
            FakeLocationRepository(
                hasPermission = true,
                currentLocation = DeviceLocation(46.52, 6.63),
            )
    )
    tap(C.Tag.photos_take_photo)
    writePicture()
    waitForPill("Location attached")

    tap(C.Tag.photo_preview_location)

    assertEquals(0, openMapCalls)
  }

  private fun waitForPill(text: String) {
    composeRule.waitUntil(5_000) {
      runCatching { composeRule.onNodeWithTag(C.Tag.photo_preview_location).assertTextEquals(text) }
          .isSuccess
    }
  }

  @Test
  fun tellsTheUserWhenAFailedPhotoCannotBeQueuedAgain() {
    val failed =
        pendingPhoto("a", tripId = "trip", userId = "alex", status = PhotoUploadStatus.FAILED)
    val base = FakePhotoRepository(repository.newPhotoFile().parentFile!!, "alex", listOf(failed))
    val broken =
        object : PhotoRepository by base {
          override suspend fun retry(photoId: String) = throw java.io.IOException("disk full")
        }
    show(photoRepository = broken)

    tap(C.Tag.photos_retry_prefix + "a")

    assertEquals(
        composeRule.activity.getString(R.string.photos_retry_failed),
        ShadowToast.getTextOfLatestToast(),
    )
  }

  @Test
  fun showsOneMessageWhenSeveralFailedPhotosCannotBeQueuedAgain() {
    val photos =
        listOf("a", "b", "c").map {
          pendingPhoto(it, tripId = "trip", userId = "alex", status = PhotoUploadStatus.FAILED)
        }
    val base = FakePhotoRepository(repository.newPhotoFile().parentFile!!, "alex", photos)
    val broken =
        object : PhotoRepository by base {
          override suspend fun retry(photoId: String) = throw java.io.IOException("disk full")
        }
    show(photoRepository = broken)

    tap(C.Tag.photos_retry_all)
    composeRule.waitForIdle()

    assertEquals(1, ShadowToast.shownToastCount())
  }
}
