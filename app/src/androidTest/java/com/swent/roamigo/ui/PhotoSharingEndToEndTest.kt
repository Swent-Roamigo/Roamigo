// AI assistance was used for implementation support.
package com.swent.roamigo.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.swent.roamigo.EmulatorMember
import com.swent.roamigo.R
import com.swent.roamigo.hasTestTagStartingWith
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthRepositoryFirebase
import com.swent.roamigo.model.destination.FakeDestinationRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.photo.DataStorePhotoQueue
import com.swent.roamigo.model.photo.DefaultPhotoRepository
import com.swent.roamigo.model.photo.PhotoCoordinates
import com.swent.roamigo.model.photo.PhotoFileStore
import com.swent.roamigo.model.photo.PhotoGalleryFirestore
import com.swent.roamigo.model.photo.PhotoScheduler
import com.swent.roamigo.model.photo.PhotoSyncer
import com.swent.roamigo.model.photo.PhotoUploaderFirestore
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.waitFor
import com.swent.roamigo.waitUntilGone
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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
 * the UI with the app's real photo queue, uploader and gallery; the camera is the only part not
 * exercised, as the photo file it would hand over is written by the test. The teammate joins
 * through the real invitation function, so the rules that decide who may read photos are the real
 * ones.
 *
 * Requires the Auth, Firestore and Functions emulators for demo-roamigo.
 */
@RunWith(AndroidJUnit4::class)
class PhotoSharingEndToEndTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
  private lateinit var traveller: EmulatorMember
  private lateinit var teammate: EmulatorMember
  private lateinit var outsider: EmulatorMember
  private lateinit var repository: DefaultPhotoRepository
  private val tripId = "photos-e2e-${UUID.randomUUID()}"
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var photoDirectory: File? = null
  private val lausanne = PhotoCoordinates(46.5197, 6.6323)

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
    openPhotosAsTraveller()
    val photo = newPhotoFile()
    writeNoisyJpeg(photo, width = 2400, height = 1600)
    assertTrue("the camera's photo is larger than what the rules accept", photo.length() > 800_000)
    val takenAt = System.currentTimeMillis()

    runBlocking { repository.savePhoto(tripId, photo, takenAt, lausanne) }

    composeRule.waitFor(hasTestTagStartingWith(C.Tag.photos_uploaded_prefix))
    // The gallery shows the photo from the local write, before the server has confirmed it, and a
    // read through the traveller's own client would include that unconfirmed write. So the upload
    // is awaited, and the document is read through the teammate's client, as the server holds it.
    composeRule.waitUntilGone(hasTestTagStartingWith(C.Tag.photos_item_prefix))
    val stored = runBlocking {
      withTimeout(30_000.milliseconds) {
        teammate.db
            .collection("trips")
            .document(tripId)
            .collection("photos")
            .get(Source.SERVER)
            .await()
            .documents
            .single()
      }
    }
    assertEquals(photo.nameWithoutExtension, stored.id)
    assertEquals(traveller.uid, stored.getString(PhotoUploaderFirestore.UPLOADED_BY))
    assertEquals(takenAt, stored.getLong(PhotoUploaderFirestore.TAKEN_AT))
    assertEquals(lausanne.latitude, stored.getDouble(PhotoUploaderFirestore.LATITUDE)!!, 1e-9)
    assertEquals(lausanne.longitude, stored.getDouble(PhotoUploaderFirestore.LONGITUDE)!!, 1e-9)
    val image = requireNotNull(stored.getBlob(PhotoUploaderFirestore.IMAGE)).toBytes()
    assertTrue("the stored photo is shrunk (${image.size} bytes)", image.size in 1..700_000)
    assertNotNull("the stored photo is a readable image", decode(image))

    // Nothing waits on the device any more, and the file it came from is gone.
    assertTrue(runBlocking { repository.pendingPhotos(tripId).first() }.isEmpty())
    // The queue entry is removed before the file is deleted, so wait for the file to go.
    runBlocking {
      withTimeout(10_000.milliseconds) { while (photo.exists()) delay(50.milliseconds) }
    }

    // The teammate reads the same photo from their own account.
    val seenByTeammate = runBlocking {
      withTimeout(30_000.milliseconds) { gallery(teammate).single() }
    }
    assertEquals(stored.id, seenByTeammate.id)
    assertEquals(traveller.uid, seenByTeammate.uploadedBy)
    assertEquals(lausanne, seenByTeammate.position)

    // Someone who is not on the trip is refused by the rules, not just hidden by the screen.
    try {
      runBlocking { withTimeout(30_000.milliseconds) { gallery(outsider) } }
      fail("an outsider must not read the photos of a trip")
    } catch (e: FirebaseFirestoreException) {
      assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, e.code)
    }
  }

  @Test
  fun aPhotoThatCannotBeReadIsReportedAndDoesNotBlockTheNextOne() {
    openPhotosAsTraveller()
    val broken = newPhotoFile()
    broken.writeBytes("this is not a JPEG".toByteArray())
    val good = newPhotoFile()
    writeNoisyJpeg(good, width = 640, height = 480)

    runBlocking {
      repository.savePhoto(tripId, broken, System.currentTimeMillis(), null)
      repository.savePhoto(tripId, good, System.currentTimeMillis(), null)
    }

    // The unreadable photo is reported, and the good one still reaches the server: its waiting row
    // disappears once the upload is confirmed, and the teammate can read it.
    composeRule.waitFor(hasTestTag(C.Tag.photos_failed_banner))
    composeRule.waitUntilGone(hasTestTag(C.Tag.photos_item_prefix + good.nameWithoutExtension))
    composeRule.waitFor(hasTestTagStartingWith(C.Tag.photos_item_prefix))
    val uploaded = runBlocking { withTimeout(30_000.milliseconds) { gallery(teammate) } }
    assertEquals(listOf(good.nameWithoutExtension), uploaded.map { it.id })
    assertEquals(
        listOf(broken.nameWithoutExtension),
        runBlocking { repository.pendingPhotos(tripId).first() }.map { it.id },
    )
    // A photo without a known position is stored without one, never with a made-up position.
    assertEquals(null, uploaded.single().position)
  }

  private fun openPhotosAsTraveller() {
    composeRule.setContent {
      RoamigoTheme {
        TestRoamigoApp(
            friendRepository = FakeFriendRepository(traveller.uid),
            voteRepository = VoteRepositoryFirestore(traveller.db),
            destinationRepository = FakeDestinationRepository(),
            tripRepository = traveller.trips,
            authRepository = AuthRepositoryFirebase(traveller.auth),
            photoRepository = repository,
        )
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

  /** The app's real queue, uploader and gallery, on the traveller's emulator session. */
  private fun photoRepository(): DefaultPhotoRepository {
    val context = composeRule.activity
    val directory = File(context.cacheDir, "photo-e2e-${UUID.randomUUID()}")
    photoDirectory = directory
    val files = PhotoFileStore(File(directory, "files"))
    val queue =
        DataStorePhotoQueue(
            PreferenceDataStoreFactory.create(scope = scope) {
              File(directory, "queue.preferences_pb").also { it.parentFile?.mkdirs() }
            }
        )
    val syncer =
        PhotoSyncer(queue, files, PhotoUploaderFirestore({ traveller.db })) {
          traveller.auth.currentUser?.uid
        }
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

  /** The gallery of the trip as [member] reads it, from the server. */
  private suspend fun gallery(member: EmulatorMember) =
      PhotoGalleryFirestore({ member.db }).observe(tripId).first()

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
