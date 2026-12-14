// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.connectivity.FakeConnectivityRepository
import com.swent.roamigo.model.photo.InMemoryPhotoQueue
import com.swent.roamigo.model.photo.PhotoUploadStatus
import com.swent.roamigo.model.photo.pendingPhoto
import com.swent.roamigo.model.trip.activity.ActivityChange
import com.swent.roamigo.model.trip.activity.ActivityCreationQueue
import com.swent.roamigo.model.trip.activity.ActivityCreationStatus
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.QueuedActivityCreation
import com.swent.roamigo.model.trip.activity.QueuedActivityKey
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DefaultTripSyncRepositoryTest {
  @get:Rule val folder = TemporaryFolder()

  private val job = SupervisorJob()
  private val activities by lazy {
    ActivityCreationQueue(
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
          folder.root.resolve("queue.preferences_pb")
        }
    )
  }
  private val photos = InMemoryPhotoQueue()
  private val connectivity = FakeConnectivityRepository(isOnlineInitially = false)
  private val workActive = MutableStateFlow(false)
  private var user: String? = "owner"
  private val repository by lazy {
    DefaultTripSyncRepository(
        activities,
        photos,
        connectivity,
        { userId -> workActive.also { assertEquals("owner", userId) } },
        { user },
    )
  }
  private val draft =
      ActivityDraft("Museum", null, TripLocation(48.86, 2.34, "Paris", "FR"), null, null)

  @After fun tearDown() = runBlocking { job.cancelAndJoin() }

  @Test
  fun offlineCountsOnlyTheSignedInUsersWorkForThisTrip() = runBlocking {
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    activities.enqueueChange(key("a2"), "edit", ActivityChange.Edit(draft, draft))
    activities.enqueue(QueuedActivityCreation(key("other", tripId = "t2"), draft, Instant.EPOCH))
    activities.enqueue(QueuedActivityCreation(key("b1", userId = "guest"), draft, Instant.EPOCH))
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    photos.add(pendingPhoto("p2", tripId = "t1", userId = "guest"))
    photos.add(pendingPhoto("p3", tripId = "t2", userId = "owner"))

    awaitState(TripSyncState.Offline(3))
  }

  @Test
  fun reconnectSyncsThenReportsSyncedOnceTheQueueIsEmpty() = runBlocking {
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    workActive.value = true
    awaitState(TripSyncState.Offline(2))

    connectivity.online.value = true
    awaitState(TripSyncState.Syncing())

    photos.setStatus("p1", PhotoUploadStatus.UPLOADING)
    activities.setStatus(key("a1"), ActivityCreationStatus.Confirmed)
    awaitState(TripSyncState.Syncing())

    photos.remove("p1")
    awaitState(TripSyncState.Synced())
  }

  @Test
  fun aRejectedChangeAndAFailedPhotoAreReportedAsFailures() = runBlocking {
    connectivity.online.value = true
    workActive.value = true
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    activities.setStatus(key("a1"), ActivityCreationStatus.AccessRejected)
    awaitState(TripSyncState.Synced(hasFailure = true))

    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    photos.setStatus("p1", PhotoUploadStatus.FAILED)
    awaitState(TripSyncState.Syncing(hasFailure = true))

    // The upload job gave up: the photo stays on the device, the header no longer says syncing.
    workActive.value = false
    awaitState(TripSyncState.Synced(hasFailure = true))
  }

  @Test
  fun signedOutFollowsOnlyTheConnection() = runBlocking {
    user = null
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))

    awaitState(TripSyncState.Offline(0))
  }

  private suspend fun awaitState(expected: TripSyncState) {
    withTimeout(5_000) { repository.observe("t1").first { it == expected } }
  }

  private fun key(activityId: String, tripId: String = "t1", userId: String = "owner") =
      QueuedActivityKey(userId, tripId, activityId)
}
