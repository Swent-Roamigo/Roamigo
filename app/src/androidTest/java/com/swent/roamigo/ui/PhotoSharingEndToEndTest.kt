// AI assistance was used for implementation support.
package com.swent.roamigo.ui

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.swent.roamigo.EmulatorMember
import com.swent.roamigo.R
import com.swent.roamigo.emulatorCall
import com.swent.roamigo.hasTestTagStartingWith
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthRepositoryFirebase
import com.swent.roamigo.model.destination.FakeDestinationRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.location.DeviceLocation
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.photo.DataStorePhotoQueue
import com.swent.roamigo.model.photo.DefaultPhotoRepository
import com.swent.roamigo.model.photo.PendingPhoto
import com.swent.roamigo.model.photo.PhotoCoordinates
import com.swent.roamigo.model.photo.PhotoFileStore
import com.swent.roamigo.model.photo.PhotoGalleryFirestore
import com.swent.roamigo.model.photo.PhotoModule
import com.swent.roamigo.model.photo.PhotoScheduler
import com.swent.roamigo.model.photo.PhotoSyncer
import com.swent.roamigo.model.photo.PhotoUploadStatus
import com.swent.roamigo.model.photo.PhotoUploaderFirestore
import com.swent.roamigo.model.sync.SentWorkLog
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.waitFor
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A traveller takes photos on a trip: they are saved on the device, shrunk, uploaded and shown in
 * the gallery, and a teammate sees them while an outsider does not. The traveller is driven through
 * the UI, from the Take photo button to the preview's Save button, with the app's real photo queue,
 * uploader and gallery. The camera is the only part not exercised: a fake camera answers the
 * request and writes the photo file it would hand over. The teammate joins through the real
 * invitation function, so the rules that decide who may read photos are the real ones.
 *
 * Requires the Auth, Firestore and Functions emulators for demo-roamigo.
 */
@RunWith(AndroidJUnit4::class)
class PhotoSharingEndToEndTest {
  @get:Rule
  val cameraPermission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
  private lateinit var traveller: EmulatorMember
  private lateinit var teammate: EmulatorMember
  private lateinit var outsider: EmulatorMember
  private lateinit var repository: DefaultPhotoRepository
  private val tripId = "photos-e2e-${UUID.randomUUID()}"
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var photoDirectory: File? = null
  private val lausanne = PhotoCoordinates(46.5197, 6.6323)

  /** What the fake camera writes next; each tap on Take photo uses the first one. */
  private val pictures = ArrayDeque<(File) -> Unit>()
  private val taken = mutableListOf<File>()

  /** The size of each photo as the camera wrote it, before the app could shrink or delete it. */
  private val takenSizes = mutableListOf<Long>()

  /** Where the fake device is: null means no position is available, as without the permission. */
  private var deviceFix: PhotoCoordinates? = lausanne

  @Before
  fun setUp(): Unit = runBlocking {
    withTimeout(90_000.milliseconds) {
      traveller = EmulatorMember.signIn(composeRule.activity, "traveller", "Alex")
      teammate = EmulatorMember.signIn(composeRule.activity, "teammate", "Maya")
      outsider = EmulatorMember.signIn(composeRule.activity, "outsider", "Eve")
      val start = Instant.now().plus(1, ChronoUnit.DAYS)
      traveller.trips.createTrip(
          tripId,
          TripDraft(
              name = "Lausanne weekend",
              destinations = listOf(TripLocation(46.5197, 6.6323, "Lausanne", "CH")),
              startDate = start,
              endDate = start.plus(3, ChronoUnit.DAYS),
              flexibleDates = false,
              travelMode = TravelMode.GROUP,
              travelerCount = 3,
          ),
      )
      teammate.invitations.accept(traveller.invitations.createLink(tripId).token)
    }
    repository = photoRepository()
  }

  @After
  fun tearDown() {
    scope.cancel()
    photoDirectory?.deleteRecursively()
    if (::outsider.isInitialized) outsider.close()
    if (::teammate.isInitialized) teammate.close()
    if (::traveller.isInitialized) traveller.close()
  }

  @Test
  fun aPhotoIsShrunkUploadedAndSeenByTheTeammateButNotByAnOutsider() {
    pictures += { writeNoisyJpeg(it, width = 2400, height = 1600) }
    openPhotosAsTraveller()
    val before = System.currentTimeMillis()

    takeAndKeepAPhoto()

    val photo = taken.single()
    // Measured when the camera wrote it: once Save is pressed the upload may already have deleted
    // the file.
    assertTrue(
        "the camera's photo is larger than what the rules accept",
        takenSizes.single() > 800_000,
    )
    // The upload is awaited through the queue, not the screen: the grid may not show a row that is
    // scrolled away or not composed yet, so its absence proves nothing. The server then holds the
    // photo, and it is read through the teammate's client, as the server has it.
    awaitQueue { it.isEmpty() }
    composeRule.waitFor(hasTestTagStartingWith(C.Tag.photos_uploaded_prefix))
    val stored = serverPhotos(teammate).single()
    assertEquals(photo.nameWithoutExtension, stored.id)
    assertEquals(traveller.uid, stored.getString(PhotoUploaderFirestore.UPLOADED_BY))
    // The photo is stamped when the camera returns it, which is while the test waits for the UI.
    val takenAt = requireNotNull(stored.getLong(PhotoUploaderFirestore.TAKEN_AT))
    assertTrue("taken at $takenAt", takenAt in before..System.currentTimeMillis())
    assertEquals(lausanne.latitude, stored.getDouble(PhotoUploaderFirestore.LATITUDE)!!, 1e-9)
    assertEquals(lausanne.longitude, stored.getDouble(PhotoUploaderFirestore.LONGITUDE)!!, 1e-9)
    val image = requireNotNull(stored.getBlob(PhotoUploaderFirestore.IMAGE)).toBytes()
    assertTrue("the stored photo is shrunk (${image.size} bytes)", image.size in 1..700_000)
    assertNotNull("the stored photo is a readable image", decode(image))

    // The queue entry is removed before the file is deleted, so wait for the file to go.
    emulatorCall(10.seconds) { while (photo.exists()) delay(50.milliseconds) }

    // The teammate opens the trip's gallery from their own account and sees the same photo.
    val seenByTeammate = emulatorCall { observeGallery(teammate).single() }
    assertEquals(stored.id, seenByTeammate.id)
    assertEquals(traveller.uid, seenByTeammate.uploadedBy)
    assertEquals(lausanne, seenByTeammate.position)

    // Someone who is not on the trip is refused by the rules, not just hidden by the screen. The
    // read goes to the server: a listener's first snapshot could come from an empty local cache.
    try {
      serverPhotos(outsider)
      fail("an outsider must not read the photos of a trip")
    } catch (e: FirebaseFirestoreException) {
      assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, e.code)
    }
  }

  @Test
  fun aPhotoThatCannotBeReadIsReportedAndDoesNotBlockTheNextOne() {
    pictures += { it.writeBytes("this is not a JPEG".toByteArray()) }
    pictures += { writeNoisyJpeg(it, width = 640, height = 480) }
    // No position is known, so the photo must be stored without one.
    deviceFix = null
    openPhotosAsTraveller()

    takeAndKeepAPhoto()
    takeAndKeepAPhoto()

    val (broken, good) = taken
    // The queue is the source of truth: the good photo has left it, uploaded, and the broken one is
    // explicitly FAILED, waiting for a retry. Only then is the server read.
    awaitQueue { queue ->
      queue.map { it.id to it.status } ==
          listOf(broken.nameWithoutExtension to PhotoUploadStatus.FAILED)
    }
    val uploaded = serverPhotos(teammate)
    assertEquals(listOf(good.nameWithoutExtension), uploaded.map { it.id })
    // A photo without a known position is stored without one, never with a made-up position.
    val stored = uploaded.single()
    assertFalse("no latitude is stored", stored.contains(PhotoUploaderFirestore.LATITUDE))
    assertFalse("no longitude is stored", stored.contains(PhotoUploaderFirestore.LONGITUDE))

    // The screen tells the traveller about the photo that failed, and shows the one that went up.
    composeRule.waitFor(hasTestTag(C.Tag.photos_failed_banner))
    composeRule.waitFor(hasTestTagStartingWith(C.Tag.photos_uploaded_prefix))
  }

  /**
   * Taps Take photo, lets the fake camera answer with the next of [pictures], and presses Save in
   * the preview, as the traveller does. The photo file is recorded in [taken].
   */
  private fun takeAndKeepAPhoto() {
    composeRule.waitFor(hasTestTag(C.Tag.photos_take_photo))
    composeRule.onNodeWithTag(C.Tag.photos_take_photo).performClick()
    composeRule.waitFor(hasTestTag(C.Tag.photo_preview_save))
    composeRule.onNodeWithTag(C.Tag.photo_preview_save).performClick()
    composeRule.waitFor(hasTestTag(C.Tag.photos_screen))
  }

  /** Waits until the traveller's photos still on the device satisfy [condition], within a bound. */
  private fun awaitQueue(condition: (List<PendingPhoto>) -> Boolean) {
    emulatorCall { repository.pendingPhotos(tripId).first { condition(it) } }
  }

  private fun openPhotosAsTraveller() {
    val camera = FakeCameraRegistry()
    composeRule.setContent {
      RoamigoTheme {
        CompositionLocalProvider(
            LocalActivityResultRegistryOwner provides
                object : ActivityResultRegistryOwner {
                  override val activityResultRegistry = camera
                }
        ) {
          TestRoamigoApp(
              friendRepository = FakeFriendRepository(traveller.uid),
              voteRepository = VoteRepositoryFirestore(traveller.db),
              destinationRepository = FakeDestinationRepository(),
              tripRepository = traveller.trips,
              authRepository = AuthRepositoryFirebase(traveller.auth),
              photoRepository = repository,
              locationRepository =
                  FakeLocationRepository(
                      hasPermission = deviceFix != null,
                      currentLocation =
                          deviceFix?.let {
                            DeviceLocation(
                                it.latitude,
                                it.longitude,
                                timestampMillis = System.currentTimeMillis(),
                            )
                          },
                  ),
          )
        }
      }
    }
    composeRule.waitFor(hasTestTag(C.Tag.trips_main_trip_card))
    composeRule.onNodeWithTag(C.Tag.trips_main_trip_card).performClick()
    composeRule.waitFor(hasText(composeRule.activity.getString(R.string.trips_nav_photos)))
    composeRule
        .onNodeWithText(composeRule.activity.getString(R.string.trips_nav_photos))
        .performClick()
    composeRule.waitFor(hasTestTag(C.Tag.photos_screen))
  }

  /** Answers the camera request by writing the next of [pictures] into the file it was handed. */
  private inner class FakeCameraRegistry : ActivityResultRegistry() {
    @Suppress("UNCHECKED_CAST")
    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) {
      when (contract) {
        is ActivityResultContracts.TakePicture -> {
          val file = File(photoFolder(), requireNotNull((input as Uri).lastPathSegment))
          pictures.removeFirst()(file)
          taken += file
          takenSizes += file.length()
          dispatchResult(requestCode, true as O)
        }
        is ActivityResultContracts.RequestPermission -> dispatchResult(requestCode, true as O)
      }
    }
  }

  private fun photoFolder() = File(requireNotNull(photoDirectory), "files")

  /** The app's real queue, uploader and gallery, on the traveller's emulator session. */
  private fun photoRepository(): DefaultPhotoRepository {
    val context = composeRule.activity
    // Under the folder the real FileProvider shares (photo_paths.xml), or the fake camera's Uri
    // would be refused before the capture completes.
    val directory =
        File(context.filesDir, "${PhotoModule.PHOTO_DIRECTORY}/photo-e2e-${UUID.randomUUID()}")
    photoDirectory = directory
    val files = PhotoFileStore(File(directory, "files"))
    val queue =
        DataStorePhotoQueue(
            PreferenceDataStoreFactory.create(scope = scope) {
              File(directory, "queue.preferences_pb").also { it.parentFile?.mkdirs() }
            }
        )
    val syncer =
        PhotoSyncer(
            queue,
            files,
            PhotoUploaderFirestore({ traveller.db }),
            { traveller.auth.currentUser?.uid },
            SentWorkLog(),
        )
    // WorkManager would run this once the device is online; here the round starts at once.
    val scheduler =
        object : PhotoScheduler {
          override fun schedule() {
            scope.launch { syncer.sync() }
          }
        }
    return DefaultPhotoRepository(
        queue = queue,
        files = files,
        scheduler = scheduler,
        gallery = PhotoGalleryFirestore({ traveller.db }),
        currentUserId = { traveller.auth.currentUser?.uid },
    )
  }

  private fun newPhotoFile(): File = repository.newPhotoFile()

  /**
   * The gallery of the trip as the app shows it to [member]: the first list its listener emits.
   * That list is not proof of what the server holds, so server state is checked with
   * [serverPhotos].
   */
  private suspend fun observeGallery(member: EmulatorMember) =
      PhotoGalleryFirestore({ member.db }).observe(tripId).first()

  /** The photo documents of the trip as the server holds them, read by [member] from the server. */
  private fun serverPhotos(member: EmulatorMember): List<DocumentSnapshot> = emulatorCall {
    member.db
        .collection("trips")
        .document(tripId)
        .collection("photos")
        .get(Source.SERVER)
        .await()
        .documents
  }

  private fun decode(bytes: ByteArray) = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

  /** A JPEG of random noise, which compresses badly and so is as large as a real photo gets. */
  private fun writeNoisyJpeg(file: File, width: Int, height: Int) {
    val random = Random(seed = 42)
    val pixels = IntArray(width * height) { random.nextInt() or OPAQUE }
    val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }
    bitmap.recycle()
  }

  private companion object {
    const val OPAQUE = 0xFF000000.toInt()
  }
}
