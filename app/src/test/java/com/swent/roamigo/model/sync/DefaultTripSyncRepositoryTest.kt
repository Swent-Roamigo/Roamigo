// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.connectivity.FakeConnectivityRepository
import com.swent.roamigo.model.photo.InMemoryPhotoQueue
import com.swent.roamigo.model.photo.PhotoUploadStatus
import com.swent.roamigo.model.photo.pendingPhoto
import com.swent.roamigo.model.trip.InMemoryPreferencesStore
import com.swent.roamigo.model.trip.activity.ActivityChange
import com.swent.roamigo.model.trip.activity.ActivityCreationQueue
import com.swent.roamigo.model.trip.activity.ActivityCreationStatus
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityOperationId
import com.swent.roamigo.model.trip.activity.QueuedActivityCreation
import com.swent.roamigo.model.trip.activity.QueuedActivityKey
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DefaultTripSyncRepositoryTest {
  @get:Rule val folder = TemporaryFolder()

  // The queue, the repository and the test share one scheduler, so runCurrent() delivers every
  // change to the collectors before the test goes on.
  private val dispatcher = StandardTestDispatcher()
  private val testScope = TestScope(dispatcher)
  private val job = SupervisorJob()
  private val activities by lazy {
    ActivityCreationQueue(
        store =
            PreferenceDataStoreFactory.create(scope = CoroutineScope(dispatcher + job)) {
              folder.root.resolve("queue.preferences_pb")
            },
        dispatcher = dispatcher,
    )
  }
  private val photos = InMemoryPhotoQueue()
  private val connectivity = FakeConnectivityRepository(isOnlineInitially = false)
  private val work = MutableStateFlow(idle)
  private var user: String? = "owner"
  private val sent = SentWorkLog()
  private val repository by lazy { repositoryWith(activities) }

  private fun repositoryWith(queue: ActivityCreationQueue) =
      DefaultTripSyncRepository(
          queue,
          photos,
          connectivity,
          { userId -> work.also { assertEquals(user, userId) } },
          { user },
          sent,
          dispatcher,
      )

  private val draft =
      ActivityDraft("Museum", null, TripLocation(48.86, 2.34, "Paris", "FR"), null, null)

  @After
  fun tearDown() {
    job.cancel()
    // Drain the cancellation on this thread so DataStore releases the file before the folder goes.
    dispatcher.scheduler.advanceUntilIdle()
  }

  @Test
  fun offlineCountsOnlyTheSignedInUsersWorkForThisTrip() = testScope.runTest {
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    activities.enqueueChange(key("a2"), "edit", ActivityChange.Edit(draft, draft))
    activities.enqueue(QueuedActivityCreation(key("other", tripId = "t2"), draft, Instant.EPOCH))
    activities.enqueue(QueuedActivityCreation(key("b1", userId = "guest"), draft, Instant.EPOCH))
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    photos.add(pendingPhoto("p2", tripId = "t1", userId = "guest"))
    photos.add(pendingPhoto("p3", tripId = "t2", userId = "owner"))

    assertState(TripSyncState.Offline(3))
  }

  @Test
  fun aCleanupWriteFailureKeepsTheHeaderWorkingAndTheNextObservationRetries() = testScope.runTest {
    val store = InMemoryPreferencesStore()
    val queue = ActivityCreationQueue(store, dispatcher = dispatcher)
    val repository = repositoryWith(queue)
    val legacy =
        QueuedActivityCreation(key("a1"), draft, Instant.EPOCH, ActivityCreationStatus.Confirmed)
    queue.enqueue(legacy)

    repository.acknowledgeConfirmation("t1", TripSentWork(photos = 1))
    assertEquals(listOf(legacy), queue.observe("owner").first())

    store.failWrites = true
    assertEquals(TripSyncState.Offline(0), repository.observe("t1").first())
    assertEquals(listOf(legacy), queue.observe("owner").first())

    store.failWrites = false
    assertEquals(TripSyncState.Offline(0), repository.observe("t1").first())
    assertNotNull(queue.observe("owner").first().single().finishedAt)
  }

  @Test
  fun reconnectSyncsThenReportsSyncedOnceTheQueueIsEmpty() = testScope.runTest {
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    work.value = bothActive
    val states = follow()
    assertEquals(listOf(TripSyncState.Offline(2)), states)

    connectivity.online.value = true
    runCurrent()
    assertEquals(listOf(TripSyncState.Offline(2), TripSyncState.Syncing), states)

    // While the change or the photo still waits, the trip stays syncing.
    photos.setStatus("p1", PhotoUploadStatus.UPLOADING)
    runCurrent()
    activities.setStatus(key("a1"), ActivityCreationStatus.Confirmed)
    runCurrent()
    assertEquals(listOf(TripSyncState.Offline(2), TripSyncState.Syncing), states)

    photos.remove("p1")
    runCurrent()
    assertEquals(
        listOf(TripSyncState.Offline(2), TripSyncState.Syncing, TripSyncState.Synced),
        states,
    )
  }

  @Test
  fun reconnectConfirmsWhatWasSentOnceTheTripIsSyncedAndOnlyOnce() = testScope.runTest {
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    val confirmations = followConfirmations()
    connectivity.online.value = true
    runCurrent()

    // The syncs record each item before they mark it sent.
    sent.recordActivityChange("owner", "t1", "a1", isCreation = true)
    activities.setStatus(key("a1"), ActivityCreationStatus.Confirmed)
    runCurrent()
    sent.recordPhoto("owner", "t1", "p1")
    sent.recordPhoto("owner", "t2", "p9")
    // The photo still waits, so nothing is confirmed yet.
    assertEquals(emptyList<TripSentWork>(), confirmations)
    photos.remove("p1")
    runCurrent()
    val shown =
        TripSentWork(
            photos = 1,
            activityConfirmation =
                TripActivityConfirmation(
                    "owner",
                    "t1",
                    setOf(ActivityOperationId("a1", isCreation = true)),
                ),
        )
    assertEquals(listOf(shown), confirmations)
    assertEquals(listOf("a1"), activities.observe("owner").first().map { it.key.activityId })

    user = "guest"
    repository.acknowledgeConfirmation("t1", shown)
    user = "owner"
    repository.acknowledgeConfirmation("t2", shown)
    assertEquals(listOf("a1"), activities.observe("owner").first().map { it.key.activityId })
    repository.acknowledgeConfirmation("t1", shown)
    assertEquals(emptyList<QueuedActivityCreation>(), activities.observe("owner").first())

    // Returning to the screen does not confirm the same pass again; another trip keeps its own.
    assertEquals(emptyList<TripSentWork>(), followConfirmations())
    assertEquals(TripSentWork(photos = 1), sent.take("owner", "t2"))
  }

  @Test
  fun aPhotoUploadedWhileOnlineIsNotConfirmedNorAddedToTheNextReconnect() = testScope.runTest {
    connectivity.online.value = true
    val confirmations = followConfirmations()

    // Every photo goes through the queue, online too.
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    runCurrent()
    sent.recordPhoto("owner", "t1", "p1")
    photos.remove("p1")
    runCurrent()
    assertEquals(emptyList<TripSentWork>(), confirmations)

    connectivity.online.value = false
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    runCurrent()
    connectivity.online.value = true
    runCurrent()
    sent.recordActivityChange("owner", "t1", "a1")
    activities.setStatus(key("a1"), ActivityCreationStatus.Confirmed)
    runCurrent()

    assertEquals(listOf(sentEdits("a1", tripId = "t1")), confirmations)
  }

  @Test
  fun aSyncThatSentNothingConfirmsNothing() = testScope.runTest {
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    val confirmations = followConfirmations()
    connectivity.online.value = true
    runCurrent()

    // The server refused the only change, so the trip is synced without anything sent.
    activities.setStatus(key("a1"), ActivityCreationStatus.AccessRejected)
    runCurrent()

    assertState(TripSyncState.Synced)
    assertEquals(emptyList<TripSentWork>(), confirmations)
  }

  @Test
  fun aPartlyFailedPassShowsTheFailureAndConfirmsOnlyOnceEverythingIsSent() = testScope.runTest {
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    photos.add(pendingPhoto("p2", tripId = "t1", userId = "owner"))
    work.value = bothActive
    val confirmations = followConfirmations()
    connectivity.online.value = true
    runCurrent()

    sent.recordActivityChange("owner", "t1", "a1")
    activities.setStatus(key("a1"), ActivityCreationStatus.Confirmed)
    sent.recordPhoto("owner", "t1", "p1")
    photos.remove("p1")
    photos.setStatus("p2", PhotoUploadStatus.FAILED)
    work.value = idle
    runCurrent()
    // The failed photo stays visible and no confirmation hides it.
    assertState(TripSyncState.NotSent(1))
    assertEquals(emptyList<TripSentWork>(), confirmations)

    sent.recordPhoto("owner", "t1", "p2")
    photos.remove("p2")
    runCurrent()
    assertEquals(listOf(sentEdits("a1", tripId = "t1", photos = 2)), confirmations)
  }

  @Test
  fun signedOutConfirmsNothingAndKeepsTheCountForItsAccount() = testScope.runTest {
    user = null
    connectivity.online.value = true
    sent.recordPhoto("owner", "t1", "p1")

    val confirmations = repository.confirmations("t1", repository.observe("t1")).toList()
    assertEquals(emptyList<TripSentWork>(), confirmations)
    assertEquals(TripSentWork(photos = 1), sent.take("owner", "t1"))
  }

  @Test
  fun anotherAccountIsNotConfirmedTheOwnersWork() = testScope.runTest {
    user = "guest"
    sent.recordActivityChange("owner", "t1", "a1")
    val confirmations = followConfirmations()
    connectivity.online.value = true
    runCurrent()

    assertState(TripSyncState.Synced)
    assertEquals(emptyList<TripSentWork>(), confirmations)
    assertEquals(sentEdits("a1", tripId = "t1"), sent.take("owner", "t1"))
  }

  @Test
  fun aFailedPhotoTheJobsGaveUpOnIsNotSentRatherThanSynced() = testScope.runTest {
    connectivity.online.value = true
    work.value = bothActive
    // A refused change no longer waits, so it does not keep the trip from being synced.
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    activities.setStatus(key("a1"), ActivityCreationStatus.AccessRejected)
    val states = follow()
    assertEquals(listOf(TripSyncState.Synced), states)

    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    runCurrent()
    photos.setStatus("p1", PhotoUploadStatus.FAILED)
    runCurrent()
    assertEquals(listOf(TripSyncState.Synced, TripSyncState.Syncing), states)

    // The upload job gave up: the photo stays on the device, so the trip is not synced.
    work.value = idle
    runCurrent()
    photos.remove("p1")
    runCurrent()
    assertEquals(
        listOf(
            TripSyncState.Synced,
            TripSyncState.Syncing,
            TripSyncState.NotSent(1),
            TripSyncState.Synced,
        ),
        states,
    )
  }

  @Test
  fun anActivityJobForAnotherTripDoesNotHideThisTripsFailedPhoto() = testScope.runTest {
    connectivity.online.value = true
    activities.enqueue(QueuedActivityCreation(key("a1", tripId = "t2"), draft, Instant.EPOCH))
    photos.add(
        pendingPhoto("p1", tripId = "t1", userId = "owner", status = PhotoUploadStatus.FAILED)
    )
    work.value = SyncWorkState(activityActive = true, photoActive = false)

    assertEquals(TripSyncState.NotSent(1), repository.observe("t1").first())
  }

  @Test
  fun anActivityJobCountsWhileAChangeOfThisTripWaitsNextToAFailedPhoto() = testScope.runTest {
    connectivity.online.value = true
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    photos.add(
        pendingPhoto("p1", tripId = "t1", userId = "owner", status = PhotoUploadStatus.FAILED)
    )
    work.value = SyncWorkState(activityActive = true, photoActive = false)
    val states = follow()

    work.value = idle
    runCurrent()
    assertEquals(listOf(TripSyncState.Syncing, TripSyncState.NotSent(2)), states)
  }

  @Test
  fun aPhotoJobCountsForThisTripsFailedPhotoUntilItEnds() = testScope.runTest {
    connectivity.online.value = true
    photos.add(
        pendingPhoto("p1", tripId = "t1", userId = "owner", status = PhotoUploadStatus.FAILED)
    )
    work.value = SyncWorkState(activityActive = false, photoActive = true)
    val states = follow()

    work.value = idle
    runCurrent()
    assertEquals(listOf(TripSyncState.Syncing, TripSyncState.NotSent(1)), states)
  }

  @Test
  fun waitingWorkWhoseJobIsNotScheduledYetIsSyncingNotSynced() = testScope.runTest {
    connectivity.online.value = true
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))

    assertState(TripSyncState.Syncing)
  }

  @Test
  fun signedOutFollowsOnlyTheConnection() = testScope.runTest {
    user = null
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))

    assertState(TripSyncState.Offline(0))
  }

  @Test
  fun offlineWithOnlyQueuedChangesCountsThemAndReconnectSyncsThemUntilConfirmed() =
      testScope.runTest {
        val edit = activities.enqueueChange(key("a1"), "edit", ActivityChange.Edit(draft, draft))
        activities.enqueueChange(
            key("a2"),
            "remove",
            ActivityChange.Removal("Park", Instant.EPOCH),
        )
        work.value = bothActive
        val states = follow()

        connectivity.online.value = true
        runCurrent()
        activities.setChangeStatus(edit, ActivityCreationStatus.Confirmed)
        runCurrent()
        // The removal still waits, so the trip stays syncing.
        assertEquals(listOf(TripSyncState.Offline(2), TripSyncState.Syncing), states)

        activities.setChangeStatus(
            activities.observeChanges("owner").first().single { it.operationId == "remove" },
            ActivityCreationStatus.Confirmed,
        )
        runCurrent()
        assertEquals(
            listOf(TripSyncState.Offline(2), TripSyncState.Syncing, TripSyncState.Synced),
            states,
        )
      }

  @Test
  fun offlineWithNothingQueuedIsJustOffline() = testScope.runTest {
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    activities.setStatus(key("a1"), ActivityCreationStatus.Confirmed)

    assertState(TripSyncState.Offline(0))
  }

  @Test
  fun partialFailureCountsOnlyTheItemsStillWaiting() = testScope.runTest {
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

    assertState(TripSyncState.Offline(2))
  }

  @Test
  fun noFinalStatusOfAQueuedCreationOrChangeCountsAsWaiting() = testScope.runTest {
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

      assertState(TripSyncState.Offline(0), creationTrip)
      assertState(TripSyncState.Offline(0), changeTrip)
    }
  }

  @Test
  fun failedPhotoIsRetriedSoItStillWaits() = testScope.runTest {
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    photos.add(pendingPhoto("p2", tripId = "t1", userId = "owner"))
    photos.setStatus("p2", PhotoUploadStatus.FAILED)

    assertState(TripSyncState.Offline(2))
  }

  @Test
  fun changesAndFailuresOfAnotherTripOrAccountAreIgnored() = testScope.runTest {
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

    assertState(TripSyncState.Offline(1))
  }

  @Test
  fun theAccountSignedInWhenObservingDecidesWhoseWorkCounts() = testScope.runTest {
    user = "guest"
    activities.enqueue(QueuedActivityCreation(key("a1"), draft, Instant.EPOCH))
    activities.enqueue(QueuedActivityCreation(key("b1", userId = "guest"), draft, Instant.EPOCH))
    activities.enqueue(QueuedActivityCreation(key("b2", userId = "guest"), draft, Instant.EPOCH))
    connectivity.online.value = true
    work.value = bothActive
    val states = follow()

    connectivity.online.value = false
    runCurrent()
    assertEquals(listOf(TripSyncState.Syncing, TripSyncState.Offline(2)), states)
  }

  @Test
  fun anUnchangedStateIsNotEmittedAgain() = testScope.runTest {
    connectivity.online.value = true
    work.value = bothActive
    photos.add(pendingPhoto("p1", tripId = "t1", userId = "owner"))
    val states = follow()

    // Each change leaves the trip syncing, and reaches the state mapping before the next one.
    photos.setStatus("p1", PhotoUploadStatus.UPLOADING)
    runCurrent()
    photos.add(pendingPhoto("p2", tripId = "t1", userId = "owner"))
    runCurrent()
    photos.remove("p1")
    runCurrent()
    photos.remove("p2")
    runCurrent()

    assertEquals(listOf(TripSyncState.Syncing, TripSyncState.Synced), states)
  }

  @Test
  fun cancellingTheObserverStopsFollowingTheConnectionAndTheJobs() = testScope.runTest {
    val observer = launch { repository.observe("t1").collect {} }
    runCurrent()
    assertEquals(1, connectivity.online.subscriptionCount.value)
    assertEquals(1, work.subscriptionCount.value)

    observer.cancelAndJoin()

    assertEquals(0, connectivity.online.subscriptionCount.value)
    assertEquals(0, work.subscriptionCount.value)
  }

  /** Collects the trip's states until the test ends, after the first one has been emitted. */
  private fun TestScope.follow(tripId: String = "t1"): List<TripSyncState> {
    val states = mutableListOf<TripSyncState>()
    backgroundScope.launch { repository.observe(tripId).collect { states += it } }
    runCurrent()
    check(states.isNotEmpty()) { "No sync state was emitted" }
    return states
  }

  /** Collects the trip's confirmations until the test ends, from the current state on. */
  private fun TestScope.followConfirmations(): List<TripSentWork> {
    val confirmations = mutableListOf<TripSentWork>()
    backgroundScope.launch {
      repository.confirmations("t1", repository.observe("t1")).collect { confirmations += it }
    }
    runCurrent()
    return confirmations
  }

  private suspend fun assertState(expected: TripSyncState, tripId: String = "t1") {
    assertEquals(expected, repository.observe(tripId).first())
  }

  private companion object {
    val idle = SyncWorkState(activityActive = false, photoActive = false)
    val bothActive = SyncWorkState(activityActive = true, photoActive = true)
  }

  private fun key(activityId: String, tripId: String = "t1", userId: String = "owner") =
      QueuedActivityKey(userId, tripId, activityId)
}
