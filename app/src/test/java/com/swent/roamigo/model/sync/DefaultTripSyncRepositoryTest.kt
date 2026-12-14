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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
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
  private val work = MutableStateFlow(idle)
  private var user: String? = "owner"
  private val repository by lazy {
    DefaultTripSyncRepository(
        activities,
        photos,
        connectivity,
        { userId -> work.also { assertEquals(user, userId) } },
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
    work.value = bothActive
    awaitState(TripSyncState.Offline(2))

    connectivity.online.value = true
    awaitState(TripSyncState.Syncing)

    photos.setStatus("p1", PhotoUploadStatus.UPLOADING)
    activities.setStatus(key("a1"), ActivityCreationStatus.Confirmed)
    awaitState(TripSyncState.Syncing)

    photos.remove("p1")
    awaitState(TripSyncState.Synced)
  }

  @Test
  fun aFailedPhotoTheJobsGaveUpOnIsNotSentRatherThanSynced() = runBlocking {
    connectivity.online.value = true
    work.value = bothActive
    // A refused change no longer waits, so it does not keep the trip from being synced.
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    activities.setStatus(key("a1"), ActivityCreationStatus.AccessRejected)
    awaitState(TripSyncState.Synced)

    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    photos.setStatus("p1", PhotoUploadStatus.FAILED)
    awaitState(TripSyncState.Syncing)

    // The upload job gave up: the photo stays on the device, so the trip is not synced.
    work.value = idle
    awaitState(TripSyncState.NotSent(1))

    photos.remove("p1")
    awaitState(TripSyncState.Synced)
  }

  @Test
  fun anActivityJobForAnotherTripDoesNotHideThisTripsFailedPhoto() = runBlocking {
    connectivity.online.value = true
    activities.enqueue(QueuedActivityCreation(key("a1", tripId = "t2"), draft, Instant.EPOCH))
    photos.add(
        pendingPhoto("p1", tripId = "t1", userId = "owner", status = PhotoUploadStatus.FAILED)
    )
    work.value = SyncWorkState(activityActive = true, photoActive = false)

    assertEquals(TripSyncState.NotSent(1), repository.observe("t1").first())
  }

  @Test
  fun anActivityJobCountsWhileAChangeOfThisTripWaitsNextToAFailedPhoto() = runBlocking {
    connectivity.online.value = true
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    photos.add(
        pendingPhoto("p1", tripId = "t1", userId = "owner", status = PhotoUploadStatus.FAILED)
    )
    work.value = SyncWorkState(activityActive = true, photoActive = false)
    assertEquals(TripSyncState.Syncing, repository.observe("t1").first())

    work.value = idle
    assertEquals(TripSyncState.NotSent(2), repository.observe("t1").first())
  }

  @Test
  fun aPhotoJobCountsForThisTripsFailedPhotoUntilItEnds() = runBlocking {
    connectivity.online.value = true
    photos.add(
        pendingPhoto("p1", tripId = "t1", userId = "owner", status = PhotoUploadStatus.FAILED)
    )
    work.value = SyncWorkState(activityActive = false, photoActive = true)
    assertEquals(TripSyncState.Syncing, repository.observe("t1").first())

    work.value = idle
    assertEquals(TripSyncState.NotSent(1), repository.observe("t1").first())
  }

  @Test
  fun waitingWorkWhoseJobIsNotScheduledYetIsSyncingNotSynced() = runBlocking {
    connectivity.online.value = true
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))

    awaitState(TripSyncState.Syncing)
  }

  @Test
  fun signedOutFollowsOnlyTheConnection() = runBlocking {
    user = null
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))

    awaitState(TripSyncState.Offline(0))
  }

  @Test
  fun offlineWithOnlyQueuedChangesCountsThemAndReconnectSyncsThemUntilConfirmed() = runBlocking {
    val edit = activities.enqueueChange(key("a1"), "edit", ActivityChange.Edit(draft, draft))
    activities.enqueueChange(
        key("a2"),
        "remove",
        ActivityChange.Removal("Park", Instant.EPOCH),
    )
    work.value = bothActive
    awaitState(TripSyncState.Offline(2))

    connectivity.online.value = true
    awaitState(TripSyncState.Syncing)

    activities.setChangeStatus(edit, ActivityCreationStatus.Confirmed)
    awaitState(TripSyncState.Syncing)
    activities.setChangeStatus(
        activities.observeChanges("owner").first().single { it.operationId == "remove" },
        ActivityCreationStatus.Confirmed,
    )
    awaitState(TripSyncState.Synced)
  }

  @Test
  fun offlineWithNothingQueuedIsJustOffline() = runBlocking {
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    activities.setStatus(key("a1"), ActivityCreationStatus.Confirmed)

    awaitState(TripSyncState.Offline(0))
  }

  @Test
  fun partialFailureCountsOnlyTheItemsStillWaiting() = runBlocking {
    activities.enqueue(QueuedActivityCreation(key("waiting"), draft, Instant.EPOCH))
    activities.enqueue(QueuedActivityCreation(key("sent"), draft, Instant.EPOCH))
    activities.setStatus(key("sent"), ActivityCreationStatus.Confirmed)
    activities.enqueue(QueuedActivityCreation(key("refused"), draft, Instant.EPOCH))
    activities.setStatus(key("refused"), ActivityCreationStatus.DraftRejected)
    activities.enqueueChange(key("a1"), "pending", ActivityChange.Edit(draft, draft))
    val conflict =
        activities.enqueueChange(key("a2"), "conflict", ActivityChange.Edit(draft, draft))
    activities.setChangeStatus(conflict, ActivityCreationStatus.Conflict)
    val confirmed =
        activities.enqueueChange(key("a3"), "confirmed", ActivityChange.Edit(draft, draft))
    activities.setChangeStatus(confirmed, ActivityCreationStatus.Confirmed)

    awaitState(TripSyncState.Offline(2))
  }

  @Test
  fun noFinalStatusOfAQueuedCreationOrChangeCountsAsWaiting() = runBlocking {
    val finalStatuses = ActivityCreationStatus.entries - ActivityCreationStatus.Waiting
    for (status in finalStatuses) {
      // Each status gets its own trips, so it is the only entry each trip has.
      val creationTrip = "creation-${status.name}"
      activities.enqueue(QueuedActivityCreation(key("a1", creationTrip), draft, Instant.EPOCH))
      activities.setStatus(key("a1", creationTrip), status)
      val changeTrip = "change-${status.name}"
      val change =
          activities.enqueueChange(key("a1", changeTrip), "op", ActivityChange.Edit(draft, draft))
      activities.setChangeStatus(change, status)

      awaitState(TripSyncState.Offline(0), creationTrip)
      awaitState(TripSyncState.Offline(0), changeTrip)
    }
  }

  @Test
  fun failedPhotoIsRetriedSoItStillWaits() = runBlocking {
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    photos.add(pendingPhoto("p2", tripId = "t1", userId = "owner"))
    photos.setStatus("p2", PhotoUploadStatus.FAILED)

    awaitState(TripSyncState.Offline(2))
  }

  @Test
  fun changesAndFailuresOfAnotherTripOrAccountAreIgnored() = runBlocking {
    activities.enqueueChange(key("a1"), "mine", ActivityChange.Edit(draft, draft))
    activities.enqueueChange(key("a2", tripId = "t2"), "trip", ActivityChange.Edit(draft, draft))
    activities.enqueueChange(
        key("a3", userId = "guest"),
        "guest",
        ActivityChange.Edit(draft, draft),
    )
    activities.enqueue(QueuedActivityCreation(key("x", tripId = "t2"), draft, Instant.EPOCH))
    activities.setStatus(key("x", tripId = "t2"), ActivityCreationStatus.AccessRejected)
    activities.enqueue(QueuedActivityCreation(key("y", userId = "guest"), draft, Instant.EPOCH))
    activities.setStatus(key("y", userId = "guest"), ActivityCreationStatus.ReplayFailed)
    photos.add(
        pendingPhoto("p1", tripId = "t2", userId = "owner", status = PhotoUploadStatus.FAILED)
    )
    photos.add(
        pendingPhoto("p2", tripId = "t1", userId = "guest", status = PhotoUploadStatus.FAILED)
    )

    awaitState(TripSyncState.Offline(1))
  }

  @Test
  fun theAccountSignedInWhenObservingDecidesWhoseWorkCounts() = runBlocking {
    user = "guest"
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    activities.enqueue(QueuedActivityCreation(key("b1", userId = "guest"), draft, Instant.EPOCH))
    activities.enqueue(QueuedActivityCreation(key("b2", userId = "guest"), draft, Instant.EPOCH))
    connectivity.online.value = true
    work.value = bothActive

    awaitState(TripSyncState.Syncing)
    connectivity.online.value = false
    awaitState(TripSyncState.Offline(2))
  }

  @Test
  fun anUnchangedStateIsNotEmittedAgain() = runBlocking {
    connectivity.online.value = true
    work.value = bothActive
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    val states = mutableListOf<TripSyncState>()
    val observer = launch { repository.observe("t1").collect { states += it } }
    withTimeout(5_000) { while (states.isEmpty()) yield() }

    // Each change leaves the trip syncing; the collector runs on this thread after each one.
    photos.setStatus("p1", PhotoUploadStatus.UPLOADING)
    settle()
    photos.add(pendingPhoto("p2", tripId = "t1", userId = "owner"))
    settle()
    photos.remove("p1")
    settle()
    photos.remove("p2")
    withTimeout(5_000) { while (states.size < 2) yield() }
    observer.cancelAndJoin()

    assertEquals(listOf(TripSyncState.Syncing, TripSyncState.Synced), states)
  }

  @Test
  fun cancellingTheObserverStopsFollowingTheConnectionAndTheJobs() = runBlocking {
    val observer = launch { repository.observe("t1").collect {} }
    withTimeout(5_000) {
      connectivity.online.subscriptionCount.first { it == 1 }
      work.subscriptionCount.first { it == 1 }
    }

    observer.cancelAndJoin()

    assertEquals(0, connectivity.online.subscriptionCount.value)
    assertEquals(0, work.subscriptionCount.value)
  }

  private suspend fun settle() = repeat(20) { yield() }

  private suspend fun awaitState(expected: TripSyncState, tripId: String = "t1") {
    withTimeout(5_000) { repository.observe(tripId).first { it == expected } }
  }

  private companion object {
    val idle = SyncWorkState(activityActive = false, photoActive = false)
    val bothActive = SyncWorkState(activityActive = true, photoActive = true)
  }

  private fun key(activityId: String, tripId: String = "t1", userId: String = "owner") =
      QueuedActivityKey(userId, tripId, activityId)
}
