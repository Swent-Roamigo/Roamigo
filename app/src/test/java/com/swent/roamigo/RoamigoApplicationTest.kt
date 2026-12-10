// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
package com.swent.roamigo

import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import coil.annotation.ExperimentalCoilApi
import com.google.android.gms.tasks.Tasks
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.AuthResult
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Transaction
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.destination.CachingDestinationRepository
import com.swent.roamigo.model.network.ROAMIGO_USER_AGENT
import com.swent.roamigo.model.photo.PhotoSchedulerWorkManager
import com.swent.roamigo.model.trip.TripReadQuery
import com.swent.roamigo.model.trip.activity.ActivityCreationStatus
import com.swent.roamigo.model.trip.activity.ActivityCreationWorker
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.QueuedActivityCreation
import com.swent.roamigo.model.trip.activity.QueuedActivityKey
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoamigoApplicationTest {
  @Test
  fun signOutCancelsPhotoSyncAndClearsOnlyTheOutgoingSessionsDownloadedMetadata() {
    val app = RuntimeEnvironment.getApplication() as RoamigoApplication
    val firebaseApp =
        FirebaseApp.getApps(app).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
            ?: FirebaseApp.initializeApp(
                app,
                FirebaseOptions.Builder()
                    .setApplicationId("1:1:android:offline-session-test")
                    .setProjectId("demo-roamigo")
                    .setApiKey("fake-api-key")
                    .build(),
            )
    WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
    val work = WorkManager.getInstance(app)
    val oldDatabase = mock(FirebaseFirestore::class.java)
    val newDatabase = mock(FirebaseFirestore::class.java)
    val auth = mock(FirebaseAuth::class.java)
    val user = mock(FirebaseUser::class.java)
    `when`(user.uid).thenReturn("alice")
    val signedInUser = AtomicReference<FirebaseUser?>(user)
    `when`(auth.currentUser).thenAnswer { signedInUser.get() }
    // The SDK validates the token shape before our account guard runs.
    val testToken =
        "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ0ZXN0IiwiZW1haWwiOiJ0ZXN0QGV4YW1wbGUuY29tIn0.c2lnbmF0dXJl"
    val credential =
        GoogleIdTokenCredential.Builder().setId("test@example.com").setIdToken(testToken).build()
    `when`(auth.signInWithCredential(any()))
        .thenReturn(Tasks.forException<AuthResult>(IllegalStateException("Test Firebase response")))
    `when`(oldDatabase.terminate()).thenReturn(Tasks.forResult(null))
    `when`(oldDatabase.clearPersistence()).thenReturn(Tasks.forResult(null))

    mockStatic(FirebaseAuth::class.java).use { authFactory ->
      authFactory.`when`<FirebaseAuth> { FirebaseAuth.getInstance(firebaseApp) }.thenReturn(auth)
      authFactory.`when`<FirebaseAuth> { FirebaseAuth.getInstance() }.thenReturn(auth)
      mockStatic(FirebaseFirestore::class.java).use { firestoreFactory ->
        firestoreFactory
            .`when`<FirebaseFirestore> { FirebaseFirestore.getInstance() }
            .thenReturn(oldDatabase, newDatabase)
        val cache = app.tripQueryCache
        val pendingPhoto = app.photos.repository.newPhotoFile().also { it.writeText("queued") }
        app.photos.scheduler.schedule()
        val pendingSync =
            work
                .getWorkInfosForUniqueWork(PhotoSchedulerWorkManager.WORK_NAME)
                .get(5, TimeUnit.SECONDS)
                .single()
        assertFalse(pendingSync.state.isFinished)
        runBlocking { app.activityCreationWork.schedule("alice") }
        val pendingActivitySync =
            work
                .getWorkInfosForUniqueWork("offline-activity-creation-alice")
                .get(5, TimeUnit.SECONDS)
                .single()
        assertFalse(pendingActivitySync.state.isFinished)

        runBlocking {
          val trips = mock(CollectionReference::class.java)
          val trip = mock(DocumentReference::class.java)
          val activities = mock(CollectionReference::class.java)
          val activity = mock(DocumentReference::class.java)
          `when`(oldDatabase.collection("trips")).thenReturn(trips)
          `when`(trips.document("trip")).thenReturn(trip)
          `when`(trip.collection("activities")).thenReturn(activities)
          `when`(activities.document("visit")).thenReturn(activity)
          val rejected =
              FirebaseFirestoreException(
                  "Membership changed",
                  FirebaseFirestoreException.Code.PERMISSION_DENIED,
              )
          doReturn(Tasks.forException<Any?>(rejected))
              .`when`(oldDatabase)
              .runTransaction(any<Transaction.Function<Any?>>())
          val time = Instant.parse("2026-12-08T10:00:00Z")
          val queue = app.activityCreationQueue
          queue.enqueue(
              QueuedActivityCreation(
                  QueuedActivityKey("alice", "trip", "visit"),
                  ActivityDraft("Visit", null, TripLocation(38.72, -9.14, "Lisbon"), time, null),
                  time,
              )
          )
          val creationWorker =
              TestListenableWorkerBuilder<ActivityCreationWorker>(app)
                  .setWorkerFactory(app.workManagerConfiguration.workerFactory)
                  .setInputData(workDataOf("owner" to "alice"))
                  .build()
          assertEquals(ListenableWorker.Result.success(), creationWorker.doWork())
          assertEquals(
              ActivityCreationStatus.AccessRejected,
              queue.observe("alice").first().single().status,
          )
          cache.recordServerResult("alice", TripReadQuery.Trips, empty = true)
          assertTrue(cache.wasConfirmedEmpty("alice", TripReadQuery.Trips))
          cache.recordServerResult("bob", TripReadQuery.Trips, empty = true)
          assertFalse(cache.wasConfirmedEmpty("bob", TripReadQuery.Trips))
          app.accountSignOut
              .end {
                assertTrue(app.authRepository.signInWithGoogle(credential).isFailure)
                verify(auth, never()).signInWithCredential(any())
                cache.recordServerResult("alice", TripReadQuery.Trips, empty = true)
                assertFalse(cache.wasConfirmedEmpty("alice", TripReadQuery.Trips))
                signedInUser.set(null)
              }
              .getOrThrow()
          app.authRepository.signInWithGoogle(credential)
          verify(auth).signInWithCredential(any())
          cache.recordServerResult("alice", TripReadQuery.Trips, empty = true)
          assertFalse(cache.wasConfirmedEmpty("alice", TripReadQuery.Trips))
        }

        assertEquals(
            androidx.work.WorkInfo.State.CANCELLED,
            work.getWorkInfoById(pendingSync.id).get(5, TimeUnit.SECONDS)?.state,
        )
        assertEquals(
            androidx.work.WorkInfo.State.CANCELLED,
            work.getWorkInfoById(pendingActivitySync.id).get(5, TimeUnit.SECONDS)?.state,
        )
        assertTrue(pendingPhoto.exists())
        assertSame(newDatabase, app.firestoreSession.requireDatabase())
      }
    }
  }

  @Test
  fun placeSearchIsOneRealInstanceForTheWholeApp() {
    val application = RuntimeEnvironment.getApplication() as RoamigoApplication
    assertSame(application.placeRepository, application.placeRepository)
    assertTrue(application.placeRepository is com.swent.roamigo.model.place.MapboxPlaceRepository)
  }

  @Test
  fun destinationImageRequestsIdentifyTheApp() {
    val application = RuntimeEnvironment.getApplication() as RoamigoApplication
    val request = Request.Builder().url("https://images.example/city.jpg").build()
    val chain =
        mock(
            Interceptor.Chain::class.java,
            Answer { invocation ->
              when (invocation.method.name) {
                "request" -> request
                "proceed" ->
                    Response.Builder()
                        .request(invocation.getArgument(0))
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .build()
                else -> null
              }
            },
        )

    val response = application.destinationImageHttpClient().interceptors.single().intercept(chain)

    assertEquals(ROAMIGO_USER_AGENT, response.request.header("User-Agent"))
  }

  @OptIn(ExperimentalCoilApi::class)
  @Test
  fun imageLoaderUsesBoundedDestinationCacheInsideAppCacheDirectory() {
    val application = RuntimeEnvironment.getApplication() as RoamigoApplication
    val imageLoader = application.newImageLoader()

    try {
      val diskCache = imageLoader.diskCache
      assertNotNull(diskCache)
      assertEquals(50L * 1024 * 1024, diskCache!!.maxSize)
      assertEquals(
          application.cacheDir.resolve("destination-images").absolutePath,
          diskCache.directory.toString(),
      )
    } finally {
      imageLoader.shutdown()
    }
  }

  @Test
  fun theDestinationCacheIsOneInstanceForTheWholeApp() {
    val application = RuntimeEnvironment.getApplication() as RoamigoApplication

    assertTrue(application.destinationRepository is CachingDestinationRepository)
    assertSame(application.destinationRepository, application.destinationRepository)
  }
}
