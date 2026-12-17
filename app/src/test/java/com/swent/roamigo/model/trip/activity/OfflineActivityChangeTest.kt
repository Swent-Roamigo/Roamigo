// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.sync.SentWorkLog
import com.swent.roamigo.model.sync.sentEdits
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.InMemoryPreferencesStore
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.TripStatus
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineActivityChangeTest {
  @get:Rule val folder = TemporaryFolder()

  private val draft =
      ActivityDraft(
          "Museum",
          "Meet at the entrance",
          TripLocation(48.86, 2.34, "Paris", "FR"),
          Instant.parse("2026-12-10T14:00:00Z"),
          null,
      )
  private val clock = MutableClock(Instant.parse("2026-12-08T14:30:00Z"))
  private val timestamp = Timestamp(clock.instant().epochSecond, 0)
  private val trip =
      Trip(
          "trip",
          "Paris",
          null,
          listOf(draft.location),
          timestamp,
          timestamp,
          false,
          TravelMode.GROUP,
          2,
          "owner",
          listOf("owner", "second"),
          TripStatus.PLANNED,
          timestamp,
      )
  private val online = MutableStateFlow(false)
  private val upstream = FakeActivityRepository(currentUserId = "owner")
  private val attempts = mutableListOf<String>()
  private val schedules = mutableListOf<String>()
  private var user: String? = "owner"
  private var failure: suspend (String) -> Exception? = { null }
  private val operations = mutableListOf<String?>()
  private var serverRead: (List<Activity>) -> TripReadResult<List<Activity>> = {
    TripReadResult.Cached(it)
  }
  private var tripRead: TripReadResult<Trip?> = TripReadResult.Cached(trip)
  // The server copy as a listener receives it, which a test updates itself when set.
  private var liveRead: MutableStateFlow<TripReadResult<List<Activity>>>? = null
  private val remote =
      object : ActivityRepository by upstream {
        override fun observeActivityReads(tripId: String): Flow<TripReadResult<List<Activity>>> =
            liveRead ?: MutableStateFlow(serverRead(storedActivities(tripId)))

        override suspend fun getAcceptedActivity(tripId: String, activityId: String): Activity? {
          attempts += "read:$activityId"
          failure("read:$activityId")?.let { throw it }
          return upstream.getAcceptedActivity(tripId, activityId)
        }

        // The offline repository reads snapshots, so they follow the reads this test controls.
        override fun observeActivitySnapshots(tripId: String) =
            observeActivityReads(tripId).map { it.asSnapshot() }

        override suspend fun createActivity(
            tripId: String,
            activityId: String,
            draft: ActivityDraft,
        ): Activity {
          attempts += "create:$activityId"
          failure("create:$activityId")?.let { throw it }
          return upstream.createActivity(tripId, activityId, draft)
        }

        override suspend fun updateActivity(
            tripId: String,
            activityId: String,
            draft: ActivityDraft,
            original: ActivityDraft?,
            operationId: String?,
        ): Activity {
          attempts += "edit:$activityId"
          operations += operationId
          failure("edit:$activityId")?.let { throw it }
          return upstream.updateActivity(tripId, activityId, draft, original, operationId)
        }

        override suspend fun deleteActivity(tripId: String, activityId: String) {
          attempts += "delete:$activityId"
          failure("delete:$activityId")?.let { throw it }
          upstream.deleteActivity(tripId, activityId)
        }
      }

  @Test
  fun offlineEditIsShownAtOnceAndSurvivesReopeningTheStore() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val edited = repository(queue).updateActivity("trip", "museum", renamed(), draft)
      assertEquals("Renamed", edited.name)
      assertEquals(listOf("owner"), schedules)
      assertTrue(attempts.isEmpty())
    }
    withQueue { reopened ->
      val repository = repository(reopened)
      assertEquals("Renamed", repository.observeActivities("trip").first().single().name)
      assertEquals("Renamed", repository.getAcceptedActivity("trip", "museum")?.name)
      assertEquals(1, repository.observeSyncState("trip").first().pendingCount)
    }
  }

  @Test
  fun heldRemovalIsHiddenAndUndoBeforeItsDeadlineRestoresItAfterReopening() = runBlocking {
    seed("museum")
    val deadline = clock.instant().plusSeconds(5)
    withQueue { queue ->
      repository(queue).holdRemoval("trip", "museum", "Museum", deadline)
      assertTrue(repository(queue).observeActivities("trip").first().isEmpty())
      online.value = true
      // Online too, the removal is not sent before its deadline.
      repository(queue).deleteActivity("trip", "museum")
      assertTrue(sync(queue).replay("owner"))
      assertTrue(attempts.isEmpty())
    }
    withQueue { reopened ->
      val repository = repository(reopened)
      assertEquals(
          listOf(HeldActivityRemoval("trip", "museum", "Museum", deadline)),
          repository.observeHeldRemovals().first(),
      )
      assertTrue(repository.undoRemoval("trip", "museum"))
      assertEquals(listOf("museum"), repository.observeActivities("trip").first().map { it.uid })

      clock.now = deadline.plusSeconds(1)
      assertFalse(sync(reopened).replay("owner"))
      assertTrue(attempts.isEmpty())
      assertEquals(ActivitySyncState(), repository.observeSyncState("trip").first())
    }
  }

  @Test
  fun undoAfterTheDeadlineIsRefusedAndTheRemovalIsSent() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      repository.holdRemoval("trip", "museum", "Museum", clock.instant().plusSeconds(5))
      clock.now = clock.instant().plusSeconds(5)

      assertFalse(repository.undoRemoval("trip", "museum"))
      online.value = true
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("delete:museum"), attempts)
      assertTrue(storedActivities().isEmpty())
      val outcome = repository.observeSyncState("trip").first().outcomes.single()
      assertEquals(ActivityChangeKind.Remove, outcome.kind)
      assertNull(outcome.failure)
    }
  }

  @Test
  fun onlineRemovalAtItsDeadlineIsSentAtOnceAndConfirmed() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      repository.holdRemoval("trip", "museum", "Museum", clock.instant())
      repository.deleteActivity("trip", "museum")

      assertEquals(listOf("delete:museum"), attempts)
      assertEquals(0, repository.observeSyncState("trip").first().pendingCount)
      assertTrue(repository.observeHeldRemovals().first().isEmpty())
    }
  }

  @Test
  fun anOnlineRemovalCommittedBeforeAnAccountChangeIsDoneAndConfirmed() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      repository.holdRemoval("trip", "museum", "Museum", clock.instant())
      // The server commits the removal, then the account changes before the result is returned.
      failure = {
        user = "second"
        null
      }

      repository.deleteActivity("trip", "museum")

      assertTrue(storedActivities().isEmpty())
      val held = queue.observeChanges("owner").first().single()
      assertEquals(ActivityCreationStatus.Confirmed, held.status)
      assertTrue(queue.observeChanges("second").first().isEmpty())
    }
  }

  @Test
  fun onlineRemovalKeepsTransientFailuresForTheSyncAndReportsRejections() = runBlocking {
    seed("museum", "park")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      failure = {
        when (it) {
          "delete:museum" -> ActivityChangeException.Unknown(null)
          "delete:park" -> ActivityChangeException.PermissionDenied()
          else -> null
        }
      }
      repository.holdRemoval("trip", "museum", "Museum", clock.instant())
      repository.holdRemoval("trip", "park", "Park", clock.instant())
      schedules.clear()

      repository.deleteActivity("trip", "museum")
      val denied = runCatching { repository.deleteActivity("trip", "park") }

      assertTrue(denied.exceptionOrNull() is ActivityChangeException.PermissionDenied)
      assertEquals(listOf("owner"), schedules)
      val state = repository.observeSyncState("trip").first()
      assertEquals(1, state.pendingCount)
      assertEquals(ActivitySyncFailure.PermissionDenied, state.outcomes.single().failure)
      // The rejected removal shows the park again; the museum stays hidden until it is sent.
      assertEquals(listOf("park"), repository.observeActivities("trip").first().map { it.uid })
    }
  }

  @Test
  fun aHeldRemovalIsHiddenFromServerReadsOnlineAndSchedulesTheSync() = runBlocking {
    seed("museum", "zoo")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      serverRead = { TripReadResult.ServerConfirmed(it) }
      val deadline = clock.instant().plusSeconds(5)

      repository.holdRemoval("trip", "museum", "Museum", deadline)

      // The itinerary and the map read the server copy without the removed activity.
      val read = repository.observeActivityReads("trip").first()
      assertEquals(listOf("zoo"), (read as TripReadResult.Cached).value.map { it.uid })
      assertEquals(listOf("zoo"), repository.observeActivities("trip").first().map { it.uid })
      // Scheduled now, so the removal is completed even if the app is closed before its deadline.
      assertEquals(listOf("owner"), schedules)
      assertTrue(attempts.isEmpty())
      assertEquals(ActivitySyncState(1, emptyList()), repository.observeSyncState("trip").first())
    }
  }

  @Test
  fun holdingTheSameRemovalTwiceKeepsItsFirstDeadline() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      val deadline = clock.instant().plusSeconds(5)
      repository.holdRemoval("trip", "museum", "Museum", deadline)
      repository.holdRemoval("trip", "museum", "Museum", deadline.plusSeconds(60))

      assertEquals(
          listOf(HeldActivityRemoval("trip", "museum", "Museum", deadline)),
          repository.observeHeldRemovals().first(),
      )
      assertEquals(1, repository.observeSyncState("trip").first().pendingCount)
    }
  }

  @Test
  fun aRemovalIsSentOnceAfterItsDeadlineAndRepeatingItIsHarmless() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      repository.holdRemoval("trip", "museum", "Museum", clock.instant().plusSeconds(5))
      clock.now = clock.instant().plusSeconds(5)
      // Offline after the deadline, the removal still waits for the connection.
      repository.deleteActivity("trip", "museum")
      assertTrue(attempts.isEmpty())

      online.value = true
      assertFalse(sync(queue).replay("owner"))
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("delete:museum"), attempts)

      // The Undo timer ends after the sync sent it: removing it again changes nothing.
      repository.deleteActivity("trip", "museum")
      online.value = false
      repository.deleteActivity("trip", "museum")
      assertEquals(listOf("delete:museum", "delete:museum"), attempts)
      assertTrue(storedActivities().isEmpty())
      val state = repository.observeSyncState("trip").first()
      assertEquals(0, state.pendingCount)
      assertEquals(
          listOf(
              ActivitySyncOutcome(
                  state.outcomes.single().operationId,
                  "museum",
                  ActivityChangeKind.Remove,
                  null,
              )
          ),
          state.outcomes,
      )
      assertTrue(repository.observeHeldRemovals().first().isEmpty())
    }
  }

  @Test
  fun aRemovalUndoneWhileTheSyncSendsEarlierChangesIsNeverSent() = runBlocking {
    seed("museum", "park")
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "park", renamed(), draft)
      val deadline = clock.instant().plusSeconds(5)
      repository.holdRemoval("trip", "museum", "Museum", deadline)
      // The sync already read the removal when the user undoes it, just before its deadline.
      failure = {
        if (it == "edit:park") {
          assertTrue(repository.undoRemoval("trip", "museum"))
          clock.now = deadline
        }
        null
      }

      online.value = true
      assertFalse(sync(queue).replay("owner"))

      assertEquals(listOf("edit:park"), attempts)
      assertEquals(setOf("museum", "park"), storedActivities().map { it.uid }.toSet())
      assertTrue(repository.observeHeldRemovals().first().isEmpty())
    }
  }

  @Test
  fun anOnlineRemovalWaitsBehindAnEarlierEditWhichIsReplayedFirst() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "museum", renamed(), draft)
      repository.holdRemoval("trip", "museum", "Renamed", clock.instant())

      online.value = true
      repository.deleteActivity("trip", "museum")
      assertTrue(attempts.isEmpty())
      assertEquals(2, repository.observeSyncState("trip").first().pendingCount)

      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("edit:museum", "delete:museum"), attempts)
      assertTrue(storedActivities().isEmpty())
      assertEquals(
          listOf(ActivityChangeKind.Edit, ActivityChangeKind.Remove),
          repository.observeSyncState("trip").first().outcomes.map { it.kind },
      )
    }
  }

  @Test
  fun rejectedRemovalsAreReportedWithTheActivityWhichShowsAgainIfItStillExists() = runBlocking {
    seed("museum", "park", "zoo")
    withQueue { queue ->
      val repository = repository(queue)
      for (id in listOf("museum", "park", "zoo")) {
        repository.holdRemoval("trip", id, "Museum", clock.instant().plusSeconds(5))
      }
      clock.now = clock.instant().plusSeconds(5)
      // Another member removed the museum, and the park is no longer removable by this member.
      upstream.deleteActivity("trip", "museum")
      failure = {
        when (it) {
          "delete:museum" -> ActivityChangeException.NotFound()
          "delete:park" -> ActivityChangeException.PermissionDenied()
          else -> null
        }
      }

      online.value = true
      assertFalse(sync(queue).replay("owner"))

      val state = repository.observeSyncState("trip").first()
      assertEquals(0, state.pendingCount)
      assertEquals(
          mapOf(
              "museum" to ActivitySyncFailure.NotFound,
              "park" to ActivitySyncFailure.PermissionDenied,
              "zoo" to null,
          ),
          state.outcomes.associate { it.activityId to it.failure },
      )
      assertTrue(state.outcomes.all { it.kind == ActivityChangeKind.Remove })
      assertEquals(listOf("park"), repository.observeActivities("trip").first().map { it.uid })
    }
  }

  @Test
  fun anOnlineRemovalOfAnActivityAnotherMemberRemovedIsHarmlessOrReportedNotFound() = runBlocking {
    seed("museum", "park")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      upstream.deleteActivity("trip", "museum")
      upstream.deleteActivity("trip", "park")
      repository.holdRemoval("trip", "museum", "Museum", clock.instant())
      repository.holdRemoval("trip", "park", "Park", clock.instant())

      repository.deleteActivity("trip", "museum")
      failure = { if (it == "delete:park") ActivityChangeException.NotFound() else null }
      val missing = runCatching { repository.deleteActivity("trip", "park") }

      assertTrue(missing.exceptionOrNull() is ActivityChangeException.NotFound)
      assertEquals(
          mapOf("museum" to null, "park" to ActivitySyncFailure.NotFound),
          repository.observeSyncState("trip").first().outcomes.associate {
            it.activityId to it.failure
          },
      )
      assertTrue(repository.observeActivities("trip").first().isEmpty())
    }
  }

  @Test
  fun anUnheldRemovalIsSentOnlineOrSavedOfflineToBeSentOnReconnect() = runBlocking {
    seed("museum", "park", "zoo")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      repository.deleteActivity("trip", "museum")
      assertEquals(listOf("delete:museum"), attempts)
      assertTrue(queue.observeChanges("owner").first().isEmpty())

      // A lost connection, or no connection at all, saves the removal for the sync.
      failure = { if (it == "delete:park") ActivityChangeException.Network() else null }
      repository.deleteActivity("trip", "park")
      online.value = false
      repository.deleteActivity("trip", "zoo")
      // An activity no longer shown has nothing to remove.
      repository.deleteActivity("trip", "gone")
      assertEquals(listOf("owner", "owner"), schedules)
      assertTrue(repository.observeActivities("trip").first().isEmpty())
      assertEquals(2, repository.observeSyncState("trip").first().pendingCount)

      failure = { null }
      online.value = true
      assertFalse(sync(queue).replay("owner"))
      assertTrue(storedActivities().isEmpty())
      failure = { ActivityChangeException.PermissionDenied() }
      val denied = runCatching { repository.deleteActivity("trip", "other") }
      assertTrue(denied.exceptionOrNull() is ActivityChangeException.PermissionDenied)
      assertEquals(0, repository.observeSyncState("trip").first().pendingCount)
    }
  }

  @Test
  fun heldRemovalsAreScopedToTheAccountAndListedForEveryTrip() = runBlocking {
    seed("museum")
    upstream.createActivity("other", "elsewhere", draft)
    withQueue { queue ->
      val repository = repository(queue)
      val deadline = clock.instant().plusSeconds(5)
      repository.holdRemoval("trip", "museum", "Museum", deadline)
      repository.holdRemoval("other", "elsewhere", "Museum", deadline)

      assertEquals(
          setOf(
              HeldActivityRemoval("trip", "museum", "Museum", deadline),
              HeldActivityRemoval("other", "elsewhere", "Museum", deadline),
          ),
          repository.observeHeldRemovals().first().toSet(),
      )
      assertEquals(1, repository.observeSyncState("trip").first().pendingCount)
      assertEquals(1, repository.observeSyncState("other").first().pendingCount)
      assertEquals(ActivitySyncState(), repository.observeSyncState("third").first())

      user = null
      assertTrue(repository.observeHeldRemovals().first().isEmpty())
      assertEquals(ActivitySyncState(), repository.observeSyncState("trip").first())
      assertFalse(repository.undoRemoval("trip", "museum"))
      val signedOut = runCatching { repository.holdRemoval("trip", "museum", "Museum", deadline) }
      assertTrue(signedOut.exceptionOrNull() is ActivityChangeException.NotAuthenticated)

      user = "second"
      repository.holdRemoval("trip", "museum", "Museum", deadline)
      assertTrue(repository.undoRemoval("trip", "museum"))
      user = "owner"
      assertEquals(2, repository.observeHeldRemovals().first().size)
    }
  }

  @Test
  fun undoKeepsTheActivitysEditAndIsRefusedOnceTheRemovalWasSent() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "museum", renamed(), draft)
      repository.holdRemoval("trip", "museum", "Renamed", clock.instant().plusSeconds(5))

      // Undo forgets the removal only: the earlier edit still waits to be sent.
      assertTrue(repository.undoRemoval("trip", "museum"))
      assertEquals("Renamed", repository.observeActivities("trip").first().single().name)
      assertEquals(1, repository.observeSyncState("trip").first().pendingCount)

      repository.holdRemoval("trip", "museum", "Renamed", clock.instant())
      online.value = true
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("edit:museum", "delete:museum"), attempts)

      // The sent removal is no longer waiting, so a late Undo cannot restore the activity.
      assertFalse(repository.undoRemoval("trip", "museum"))
      assertTrue(storedActivities().isEmpty())
      assertTrue(repository.observeActivities("trip").first().isEmpty())
    }
  }

  @Test
  fun replayCountsOnlyTheChangesTheServerConfirmed() = runBlocking {
    seed("museum", "park")
    withQueue { queue ->
      val repository = repository(queue)
      val sent = SentWorkLog()
      repository.createActivity("trip", "cafe", draft.copy(name = "Cafe"))
      repository.updateActivity("trip", "museum", renamed(), draft, "museum-edit")
      repository.holdRemoval("trip", "park", "Park", clock.instant())
      failure = {
        when (it) {
          "edit:museum" -> ActivityChangeException.Network()
          "delete:park" -> ActivityChangeException.PermissionDenied()
          else -> null
        }
      }

      online.value = true
      assertTrue(sync(queue, sent).replay("owner"))

      // The creation was sent; the edit waits for a retry and the removal was refused.
      assertEquals(
          setOf(ActivityOperationId("cafe", isCreation = true)),
          sent.take("owner", "trip")?.activityConfirmation?.operations,
      )
      failure = { null }
      assertFalse(sync(queue, sent).replay("owner"))
      assertEquals(sentEdits("museum-edit"), sent.take("owner", "trip"))
      assertNull(sent.take("owner", "trip"))
    }
  }

  @Test
  fun dismissingForgetsOnlyTheRefusedChanges() = runBlocking {
    seed("museum", "park")
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "cafe", draft.copy(name = "Cafe"))
      repository.holdRemoval("trip", "museum", "Museum", clock.instant())
      repository.holdRemoval("trip", "park", "Park", clock.instant())
      failure = {
        when (it) {
          "create:cafe" -> ActivityCreationException.Validation(emptyList())
          "delete:park" -> ActivityChangeException.NotAccepted(ActivityType.SUGGESTION)
          else -> null
        }
      }
      online.value = true
      assertFalse(sync(queue).replay("owner"))
      val outcomes = repository.observeSyncState("trip").first().outcomes

      repository.dismissSyncFailures("trip", outcomes.map { it.operationId }.toSet())

      // Even when asked, a confirmed change is kept; only the refusals are forgotten.
      val left = repository.observeSyncState("trip").first().outcomes
      assertEquals(listOf("museum" to null), left.map { it.activityId to it.failure })
    }
  }

  @Test
  fun removingASuccessDoesNotBringBackTheRefusalItSuperseded() = runBlocking {
    withQueue { queue ->
      val key = QueuedActivityKey("owner", "trip", "museum")
      val refused = queue.enqueueChange(key, "refused", ActivityChange.Edit(renamed(), draft))
      queue.setChangeStatus(refused, ActivityCreationStatus.DraftRejected)
      val successful =
          queue.enqueueChange(key, "removed", ActivityChange.Removal("Museum", clock.instant()))
      queue.setChangeStatus(successful, ActivityCreationStatus.Confirmed)
      queue.markServerObserved("owner", listOf(successful)) { true }

      queue.acknowledgeConfirmed(
          "owner",
          "trip",
          setOf(ActivityOperationId("removed", isCreation = false)),
      ) {
        user == "owner"
      }

      assertTrue(repository(queue).observeSyncState("trip").first().outcomes.isEmpty())
      assertEquals("refused", queue.observeChanges("owner").first().single().operationId)
    }
  }

  @Test
  fun removingSuccessesKeepsOldCreationAndEditRefusalsHiddenButLeavesANewerRefusalVisible() =
      runBlocking {
        withQueue { queue ->
          val key = QueuedActivityKey("owner", "trip", "museum")
          queue.enqueue(QueuedActivityCreation(key, draft, clock.instant()))
          queue.setStatus(key, ActivityCreationStatus.Conflict)
          val edit = ActivityChange.Edit(renamed(), draft)
          val older = queue.enqueueChange(key, "older-refusal", edit)
          queue.setChangeStatus(older, ActivityCreationStatus.DraftRejected)
          val firstSuccess = queue.enqueueChange(key, "first-success", edit)
          val secondSuccess = queue.enqueueChange(key, "second-success", edit)
          for (success in listOf(firstSuccess, secondSuccess)) {
            queue.setChangeStatus(success, ActivityCreationStatus.Confirmed)
          }
          val newer = queue.enqueueChange(key, "newer-refusal", edit)
          queue.setChangeStatus(newer, ActivityCreationStatus.AccessRejected)
          val confirmed =
              queue.observeChanges("owner").first().filter {
                it.status == ActivityCreationStatus.Confirmed
              }
          queue.markServerObserved("owner", confirmed) { true }

          for (success in confirmed) {
            queue.acknowledgeConfirmed(
                "owner",
                "trip",
                setOf(ActivityOperationId(success.operationId, false)),
            ) {
              true
            }
            assertEquals(
                listOf("newer-refusal"),
                repository(queue)
                    .observeSyncState("trip")
                    .first()
                    .outcomes
                    .filter { it.failure != null }
                    .map { it.operationId },
            )
          }
          assertTrue(queue.observe("owner").first().single().failureSuperseded)
          val refusals = queue.observeChanges("owner").first()
          assertTrue(refusals.first().failureSuperseded)
          assertFalse(refusals.last().failureSuperseded)
        }
      }

  @Test
  fun aServerSnapshotStillLoadsIfRemovingAnAcknowledgedEditFails() = runBlocking {
    seed("museum")
    serverRead = { TripReadResult.ServerConfirmed(it) }
    val store = InMemoryPreferencesStore()
    val queue = ActivityCreationQueue(store, clock)
    val edit =
        queue.enqueueChange(
            QueuedActivityKey("owner", "trip", "museum"),
            "rename",
            ActivityChange.Edit(renamed(), draft),
        )
    assertFalse(sync(queue).replay("owner"))
    queue.acknowledgeConfirmed(
        "owner",
        "trip",
        setOf(ActivityOperationId(edit.operationId, false)),
    ) {
      true
    }
    store.failWrites = true
    val repository = repository(queue)
    assertEquals(serverConfirmed(), repository.observeActivityReads("trip").first())
    assertEquals(edit.operationId, queue.observeChanges("owner").first().single().operationId)

    store.failWrites = false
    assertEquals(serverConfirmed(), repository.observeActivityReads("trip").first())
    assertTrue(queue.observeChanges("owner").first().isEmpty())
  }

  @Test
  fun signingOutDuringSnapshotCleanupDoesNotPublishThePreviousOwnersPlan() = runBlocking {
    seed("museum")
    serverRead = { TripReadResult.ServerConfirmed(it) }
    val backingStore = InMemoryPreferencesStore()
    var signOutOnWrite = false
    val store =
        object : DataStore<Preferences> by backingStore {
          override suspend fun updateData(
              transform: suspend (Preferences) -> Preferences
          ): Preferences = backingStore.updateData { preferences ->
            if (signOutOnWrite) user = null
            transform(preferences)
          }
        }
    val queue = ActivityCreationQueue(store, clock)
    val edit =
        queue.enqueueChange(
            QueuedActivityKey("owner", "trip", "museum"),
            "rename",
            ActivityChange.Edit(renamed(), draft),
        )
    assertFalse(sync(queue).replay("owner"))
    queue.acknowledgeConfirmed(
        "owner",
        "trip",
        setOf(ActivityOperationId(edit.operationId, false)),
    ) {
      true
    }

    signOutOnWrite = true
    assertEquals(TripReadResult.SignedOut, repository(queue).observeActivityReads("trip").first())
    assertEquals(edit.operationId, queue.observeChanges("owner").first().single().operationId)
  }

  @Test
  fun replayStoppedBySignOutCountsNothing() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      val sent = SentWorkLog()
      repository.updateActivity("trip", "museum", renamed(), draft)
      // The server applies the edit, but the user signs out before the answer is recorded.
      failure = {
        user = null
        null
      }

      online.value = true
      assertFalse(sync(queue, sent).replay("owner"))

      assertNull(sent.take("owner", "trip"))
    }
  }

  @Test
  fun replayCountsEachConfirmedChangeOfItsTripInOrderAndNotTheRefusedOnes() = runBlocking {
    seed("museum", "park", "zoo")
    upstream.createActivity("other-trip", "tower", draft)
    withQueue { queue ->
      val repository = repository(queue)
      val sent = SentWorkLog()
      repository.createActivity("trip", "cafe", draft.copy(name = "Cafe"))
      repository.updateActivity("trip", "museum", renamed(), draft, "museum-edit")
      repository.updateActivity("trip", "zoo", renamed(), draft)
      repository.holdRemoval("trip", "park", "Park", clock.instant())
      val parkRemoval = queue.observeChanges("owner").first().single { it.key.activityId == "park" }
      queue.enqueueChange(
          QueuedActivityKey("owner", "other-trip", "tower"),
          "tower-edit",
          ActivityChange.Edit(renamed(), draft),
      )
      queue.enqueueChange(
          QueuedActivityKey("second", "trip", "museum"),
          "their-edit",
          ActivityChange.Edit(renamed(), draft),
      )
      failure = { if (it == "edit:zoo") ActivityChangeException.PermissionDenied() else null }

      online.value = true
      assertFalse(sync(queue, sent).replay("owner"))

      assertEquals(
          listOf("create:cafe", "edit:museum", "edit:zoo", "delete:park", "edit:tower"),
          attempts,
      )
      assertEquals(
          setOf(
              ActivityOperationId("cafe", isCreation = true),
              ActivityOperationId("museum-edit", isCreation = false),
              ActivityOperationId(parkRemoval.operationId, isCreation = false),
          ),
          sent.take("owner", "trip")?.activityConfirmation?.operations,
      )
      assertEquals(sentEdits("tower-edit", tripId = "other-trip"), sent.take("owner", "other-trip"))
      assertNull(sent.take("second", "trip"))
      // The refused edit is not counted and still reported for the user to see.
      assertEquals(
          listOf("zoo" to ActivitySyncFailure.PermissionDenied),
          repository
              .observeSyncState("trip")
              .first()
              .outcomes
              .filter { it.failure != null }
              .map { it.activityId to it.failure },
      )
    }
  }

  @Test
  fun aCreationAppliedAfterASignOutStopsThePassAndCountsNothing() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      val sent = SentWorkLog()
      repository.createActivity("trip", "cafe", draft.copy(name = "Cafe"))
      repository.updateActivity("trip", "museum", renamed(), draft)
      // The server creates the activity, but the user signs out before the answer is recorded.
      failure = {
        if (it == "create:cafe") user = null
        null
      }

      online.value = true
      assertFalse(sync(queue, sent).replay("owner"))

      assertEquals(listOf("create:cafe"), attempts)
      assertNull(sent.take("owner", "trip"))
    }
  }

  @Test
  fun dismissingKeepsACreationThatStillWaits() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "cafe", draft.copy(name = "Cafe"))

      repository.dismissSyncFailures("trip", setOf("cafe"))

      assertEquals(1, repository.observeSyncState("trip").first().pendingCount)
      online.value = true
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("create:cafe"), attempts)
    }
  }

  @Test
  fun dismissingKeepsWaitingChangesAndDoesNothingSignedOut() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "cafe", draft.copy(name = "Cafe"))
      repository.updateActivity("trip", "museum", renamed(), draft)
      failure = {
        when (it) {
          "create:cafe" -> ActivityCreationException.Validation(emptyList())
          "edit:museum" -> ActivityChangeException.Network()
          else -> null
        }
      }
      online.value = true
      assertTrue(sync(queue).replay("owner"))
      val waiting = queue.observeChanges("owner").first().single().operationId

      user = null
      repository.dismissSyncFailures("trip", setOf("cafe", waiting))
      user = "owner"
      assertEquals(
          listOf("cafe"),
          repository.observeSyncState("trip").first().outcomes.map { it.activityId },
      )

      repository.dismissSyncFailures("trip", setOf("cafe", waiting))
      val state = repository.observeSyncState("trip").first()
      assertEquals(emptyList<ActivitySyncOutcome>(), state.outcomes)
      assertEquals(1, state.pendingCount)
    }
  }

  @Test
  fun anOnlineRemovalOfAnActivityCreatedOfflineWaitsForItsCreation() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "park", draft.copy(name = "Park"))
      repository.holdRemoval("trip", "park", "Park", clock.instant())

      online.value = true
      repository.deleteActivity("trip", "park")
      assertTrue(attempts.isEmpty())
      assertEquals(2, repository.observeSyncState("trip").first().pendingCount)
      assertTrue(repository.observeActivities("trip").first().isEmpty())

      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("create:park", "delete:park"), attempts)
      assertTrue(storedActivities().isEmpty())
    }
  }

  @Test
  fun anOnlineRemovalRefusedForTheSignedOutAccountKeepsNothingNewAndItsHeldRemoval() = runBlocking {
    seed("museum", "zoo")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      val deadline = clock.instant()
      repository.holdRemoval("trip", "museum", "Museum", deadline)
      failure = { ActivityChangeException.NotAuthenticated() }

      val held = runCatching { repository.deleteActivity("trip", "museum") }
      val unheld = runCatching { repository.deleteActivity("trip", "zoo") }

      assertTrue(held.exceptionOrNull() is ActivityChangeException.NotAuthenticated)
      assertTrue(unheld.exceptionOrNull() is ActivityChangeException.NotAuthenticated)
      // The held removal still waits for the sync; nothing is saved for the zoo.
      assertEquals(
          listOf(HeldActivityRemoval("trip", "museum", "Museum", deadline)),
          repository.observeHeldRemovals().first(),
      )
      assertEquals(ActivitySyncState(1, emptyList()), repository.observeSyncState("trip").first())
      assertEquals(listOf("zoo"), repository.observeActivities("trip").first().map { it.uid })
    }
  }

  @Test
  fun removingASuggestionOfflineSavesNothing() = runBlocking {
    upstream.createSuggestionWithVote("trip", "idea", draft.copy(name = "Idea"), "owner")
    withQueue { queue ->
      val repository = repository(queue)

      repository.deleteActivity("trip", "idea")

      assertTrue(queue.observeChanges("owner").first().isEmpty())
      assertTrue(schedules.isEmpty())
      assertEquals(listOf("idea"), storedActivities().map { it.uid })
    }
  }

  @Test
  fun aRemovalIsRefusedBeforeSavingWithoutACachedMembership() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      tripRead = TripReadResult.ServerConfirmed(trip.copy(memberIds = listOf("second")))
      val denied = runCatching {
        repository.holdRemoval("trip", "museum", "Museum", clock.instant().plusSeconds(5))
      }
      tripRead = TripReadResult.UnavailableOffline
      val uncached = runCatching { repository.deleteActivity("trip", "museum") }

      assertTrue(denied.exceptionOrNull() is ActivityChangeException.PermissionDenied)
      assertTrue(uncached.exceptionOrNull() is ActivityChangeException.Network)
      assertTrue(queue.observeChanges("owner").first().isEmpty())
      assertEquals(listOf("museum"), repository.observeActivities("trip").first().map { it.uid })
    }
  }

  @Test
  fun replayKeepsTheOrderOfEachActivityIncludingAnOfflineCreation() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "park", draft.copy(name = "Park"))
      repository.updateActivity("trip", "park", renamed(), draft.copy(name = "Park"))
      repository.updateActivity("trip", "museum", draft.copy(description = "Moved"), draft)
      repository.holdRemoval("trip", "park", "Renamed", clock.instant())
      repository.deleteActivity("trip", "park")
      assertEquals(listOf("museum"), repository.observeActivities("trip").first().map { it.uid })

      // The creation fails for now, so the later changes of the park wait, but not the museum's.
      failure = { if (it == "create:park") ActivityCreationException.Network() else null }
      online.value = true
      assertTrue(sync(queue).replay("owner"))
      assertEquals(listOf("create:park", "edit:museum"), attempts)

      failure = { null }
      attempts.clear()
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("create:park", "edit:park", "delete:park"), attempts)
      assertEquals(listOf("museum"), storedActivities().map { it.uid })
      assertEquals("Moved", storedActivities().single().description)
    }
  }

  @Test
  fun aLostAcknowledgementDoesNotApplyTheEditTwice() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      // The first answer is lost after the server applied the edit.
      var lost = true
      failure = {
        if (it == "edit:museum" && lost) {
          lost = false
          upstream.updateActivity("trip", "museum", renamed(), draft, "operation")
          ActivityChangeException.Network()
        } else null
      }
      repository.updateActivity("trip", "museum", renamed(), draft, "operation")
      // Another member renames it meanwhile: the retry must not undo their edit.
      upstream.updateActivity("trip", "museum", draft.copy(name = "Theirs"), renamed())

      assertFalse(sync(queue).replay("owner"))
      assertEquals("Theirs", storedActivities().single().name)
      assertEquals(listOf("edit:museum", "edit:museum"), attempts)
    }
  }

  @Test
  fun editsSendOnlyTheirChangedFieldsSoConcurrentEditsOfOtherFieldsStay() = runBlocking {
    seed("museum")
    withQueue { queue ->
      repository(queue).updateActivity("trip", "museum", renamed(), draft)
      upstream.updateActivity("trip", "museum", draft.copy(description = "Theirs"), draft)

      online.value = true
      assertFalse(sync(queue).replay("owner"))
      val stored = storedActivities().single()
      assertEquals("Renamed", stored.name)
      assertEquals("Theirs", stored.description)
    }
  }

  @Test
  fun rejectedChangesKeepTheActivityAndReasonWithoutBlockingOthers() = runBlocking {
    seed("museum", "park", "zoo")
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "museum", renamed(), draft)
      repository.updateActivity("trip", "park", renamed(), draft)
      repository.updateActivity("trip", "zoo", renamed(), draft)
      // Another member removed the museum, and the park is no longer editable by this member.
      upstream.deleteActivity("trip", "museum")
      failure = { if (it == "edit:park") ActivityChangeException.PermissionDenied() else null }

      online.value = true
      assertFalse(sync(queue).replay("owner"))
      val state = repository.observeSyncState("trip").first()
      assertEquals(0, state.pendingCount)
      assertEquals(
          mapOf(
              "museum" to ActivitySyncFailure.NotFound,
              "park" to ActivitySyncFailure.PermissionDenied,
              "zoo" to null,
          ),
          state.outcomes.associate { it.activityId to it.failure },
      )
      assertEquals("Renamed", storedActivities().single { it.uid == "zoo" }.name)
    }
  }

  @Test
  fun transientFailuresRetryAndAnotherAccountCannotSeeOrReplayTheChanges() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "museum", renamed(), draft)
      repository.holdRemoval("trip", "museum", "Museum", clock.instant().plusSeconds(5))

      user = "second"
      assertTrue(repository.observeHeldRemovals().first().isEmpty())
      assertEquals(ActivitySyncState(), repository.observeSyncState("trip").first())
      assertEquals("Museum", repository.observeActivities("trip").first().single().name)
      assertFalse(repository.undoRemoval("trip", "museum"))
      online.value = true
      assertFalse(sync(queue).replay("owner"))
      assertTrue(attempts.isEmpty())

      user = "owner"
      // The owner's held removal hides the museum again, behind its waiting edit.
      assertTrue(repository.observeActivities("trip").first().isEmpty())
      assertEquals(1, repository.observeHeldRemovals().first().size)
      assertEquals(2, repository.observeSyncState("trip").first().pendingCount)
      failure = { ActivityChangeException.Network() }
      assertTrue(sync(queue).replay("owner"))
      failure = { null }
      clock.now = clock.instant().plusSeconds(5)
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("edit:museum", "edit:museum", "delete:museum"), attempts)
      assertTrue(storedActivities().isEmpty())
    }
  }

  @Test
  fun onlineEditIsSentDirectlyWithoutQueuing() = runBlocking {
    seed("museum")
    withQueue { queue ->
      online.value = true
      val edited = repository(queue).updateActivity("trip", "museum", renamed(), draft)
      assertEquals("Renamed", edited.name)
      assertEquals("Renamed", storedActivities().single().name)
      assertTrue(queue.observeChanges("owner").first().isEmpty())
      assertTrue(schedules.isEmpty())
    }
  }

  @Test
  fun offlineChangesRequireACachedMembershipAndAValidResult() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      val invalid = runCatching {
        repository.updateActivity("trip", "museum", draft.copy(name = " "), draft)
      }
      assertTrue(invalid.exceptionOrNull() is ActivityChangeException.Validation)
      user = "stranger"
      val denied = runCatching { repository.updateActivity("trip", "museum", renamed(), draft) }
      assertTrue(denied.exceptionOrNull() is ActivityChangeException.PermissionDenied)
      assertTrue(queue.observeChanges("owner").first().isEmpty())
    }
  }

  @Test
  fun waitingEditsAreShownInEveryReadTheItineraryAndMapUse() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      serverRead = { TripReadResult.ServerConfirmed(it) }
      val serverVersion = repository.observeActivityReads("trip").first()
      assertEquals(TripReadResult.ServerConfirmed(storedActivities()), serverVersion)

      repository.updateActivity("trip", "museum", renamed(), draft)
      val edited = repository.observeActivityReads("trip").first()
      assertEquals("Renamed", (edited as TripReadResult.Cached).value.single().name)
      assertEquals("Renamed", repository.observeActivities("trip").first().single().name)

      serverRead = { TripReadResult.PermissionDenied }
      assertEquals(TripReadResult.PermissionDenied, repository.observeActivityReads("trip").first())

      // Once the server applied the edit, its version is shown as confirmed again.
      serverRead = { TripReadResult.ServerConfirmed(it) }
      online.value = true
      assertFalse(sync(queue).replay("owner"))
      val confirmed = repository.observeActivityReads("trip").first()
      assertEquals(TripReadResult.ServerConfirmed(storedActivities()), confirmed)
    }
  }

  @Test
  fun anOfflineCreationCannotBeEditedWithoutCachedTripData() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      serverRead = { TripReadResult.UnavailableOffline }
      repository.createActivity("trip", "park", draft.copy(name = "Park"))

      // A cache miss keeps the itinerary unavailable, so its waiting creation cannot be edited.
      assertEquals(
          TripReadResult.UnavailableOffline,
          repository.observeActivityReads("trip").first(),
      )
      val edit = runCatching {
        repository.updateActivity("trip", "park", renamed(), draft.copy(name = "Park"))
      }
      assertTrue(edit.exceptionOrNull() is ActivityChangeException.Network)
      assertEquals(1, repository.observeSyncState("trip").first().pendingCount)
    }
  }

  @Test
  fun anOnlineEditIsSentWithAStableOperationId() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      repository.updateActivity("trip", "museum", renamed(), draft, "chosen")
      repository.updateActivity("trip", "museum", draft, renamed())

      assertEquals("chosen", operations[0])
      assertTrue(operations[1].orEmpty().isNotBlank())
      assertTrue(operations[0] != operations[1])
      assertEquals("Museum", storedActivities().single().name)
    }
  }

  @Test
  fun aTransientOnlineFailureQueuesTheEditWithTheOperationIdAlreadySent() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      failure = { if (it == "edit:museum") ActivityChangeException.Network() else null }

      val edited = repository.updateActivity("trip", "museum", renamed(), draft)

      assertEquals("Renamed", edited.name)
      val queued = queue.observeChanges("owner").first().single()
      assertEquals(operations.single(), queued.operationId)
      assertEquals(ActivityChange.Edit(renamed(), draft), queued.change)
      assertEquals(listOf("owner"), schedules)
      assertEquals("Renamed", repository.observeActivities("trip").first().single().name)
    }
  }

  @Test
  fun anOnlineRejectionIsReportedWithoutQueuing() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      val rejections =
          listOf(
              ActivityChangeException.PermissionDenied(),
              ActivityChangeException.NotFound(),
              ActivityChangeException.Validation(listOf(ActivityDraftError.BlankName)),
              ActivityChangeException.Unknown(null),
          )
      for (rejection in rejections) {
        failure = { rejection }
        val result = runCatching { repository.updateActivity("trip", "museum", renamed(), draft) }
        assertSame(rejection, result.exceptionOrNull())
      }
      assertTrue(queue.observeChanges("owner").first().isEmpty())
      assertTrue(schedules.isEmpty())
      assertEquals(ActivitySyncState(), repository.observeSyncState("trip").first())
    }
  }

  @Test
  fun anOnlineEditWaitsBehindEarlierWorkOfTheSameActivity() = runBlocking {
    seed("museum", "zoo")
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "museum", renamed(), draft)
      repository.createActivity("trip", "park", draft.copy(name = "Park"))

      online.value = true
      val museum =
          repository.updateActivity(
              "trip",
              "museum",
              renamed().copy(description = "Later"),
              renamed(),
          )
      val park = repository.updateActivity("trip", "park", renamed(), draft.copy(name = "Park"))
      repository.updateActivity("trip", "zoo", renamed(), draft)

      assertEquals("Later", museum.description)
      assertEquals("Renamed", museum.name)
      assertEquals("Renamed", park.name)
      // Only the zoo has nothing waiting, so only its edit is sent at once.
      assertEquals(listOf("edit:zoo"), attempts)
      assertEquals(4, repository.observeSyncState("trip").first().pendingCount)

      attempts.clear()
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("create:park", "edit:museum", "edit:museum", "edit:park"), attempts)
      val stored = storedActivities().associateBy { it.uid }
      assertEquals("Later", stored.getValue("museum").description)
      assertEquals("Renamed", stored.getValue("park").name)
    }
  }

  @Test
  fun offlineEditsAreRefusedBeforeQueuingWithoutAValidCachedMembership() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      val refusals =
          mapOf(
              TripReadResult.UnavailableOffline to ActivityChangeException.Network::class,
              TripReadResult.PermissionDenied to ActivityChangeException.PermissionDenied::class,
              TripReadResult.SignedOut to ActivityChangeException.NotAuthenticated::class,
              TripReadResult.Cached(null) to ActivityChangeException.PermissionDenied::class,
              TripReadResult.ServerConfirmed(trip.copy(memberIds = listOf("second"))) to
                  ActivityChangeException.PermissionDenied::class,
          )
      for ((read, expected) in refusals) {
        tripRead = read
        val result = runCatching { repository.updateActivity("trip", "museum", renamed(), draft) }
        assertEquals(read.toString(), expected, result.exceptionOrNull()!!::class)
      }
      tripRead = TripReadResult.ServerConfirmed(trip)
      val missing = runCatching { repository.updateActivity("trip", "gone", renamed(), draft) }
      assertTrue(missing.exceptionOrNull() is ActivityChangeException.NotFound)
      serverRead = { TripReadResult.UnavailableOffline }
      val uncached = runCatching { repository.updateActivity("trip", "museum", renamed(), draft) }
      assertTrue(uncached.exceptionOrNull() is ActivityChangeException.Network)
      user = null
      val signedOut = runCatching { repository.updateActivity("trip", "museum", renamed(), draft) }
      assertTrue(signedOut.exceptionOrNull() is ActivityChangeException.NotAuthenticated)

      assertTrue(queue.observeChanges("owner").first().isEmpty())
      assertTrue(schedules.isEmpty())
    }
  }

  @Test
  fun aSuggestionCannotBeEditedOrOpenedAsAnAcceptedActivity() = runBlocking {
    upstream.createSuggestionWithVote("trip", "idea", draft.copy(name = "Idea"), "owner")
    withQueue { queue ->
      val repository = repository(queue)
      val offline = runCatching { repository.updateActivity("trip", "idea", renamed(), draft) }
      assertTrue(offline.exceptionOrNull() is ActivityChangeException.NotAccepted)
      assertNull(repository.getAcceptedActivity("trip", "idea"))

      online.value = true
      val sent = runCatching { repository.updateActivity("trip", "idea", renamed(), draft) }
      assertTrue(sent.exceptionOrNull() is ActivityChangeException.NotAccepted)
      assertTrue(queue.observeChanges("owner").first().isEmpty())
      assertEquals("Idea", storedActivities().single().name)
    }
  }

  @Test
  fun theEditFormReadsTheLocalVersionWhileOfflineOrWhileChangesWait() = runBlocking {
    seed("museum", "zoo")
    withQueue { queue ->
      val repository = repository(queue)
      assertEquals("Museum", repository.getAcceptedActivity("trip", "museum")?.name)
      repository.updateActivity("trip", "museum", renamed(), draft)
      assertEquals("Renamed", repository.getAcceptedActivity("trip", "museum")?.name)
      assertTrue(attempts.isEmpty())

      online.value = true
      assertEquals("Renamed", repository.getAcceptedActivity("trip", "museum")?.name)
      assertEquals("Museum", repository.getAcceptedActivity("trip", "zoo")?.name)
      assertEquals(listOf("read:zoo"), attempts)

      // The device reports a connection that is lost: the local version is shown instead.
      failure = { if (it == "read:zoo") ActivityChangeException.Network() else null }
      assertEquals("Museum", repository.getAcceptedActivity("trip", "zoo")?.name)
      failure = { if (it == "read:zoo") ActivityChangeException.Unknown(null) else null }
      assertEquals("Museum", repository.getAcceptedActivity("trip", "zoo")?.name)
      failure = { if (it == "read:zoo") IllegalArgumentException("caller bug") else null }
      val bug = runCatching { repository.getAcceptedActivity("trip", "zoo") }
      assertTrue(bug.exceptionOrNull() is IllegalArgumentException)
      val cancelled = CancellationException("left the form")
      failure = { if (it == "read:zoo") cancelled else null }
      assertSame(
          cancelled,
          runCatching { repository.getAcceptedActivity("trip", "zoo") }.exceptionOrNull(),
      )

      online.value = false
      serverRead = { TripReadResult.UnavailableOffline }
      val uncached = runCatching { repository.getAcceptedActivity("trip", "zoo") }
      assertTrue(uncached.exceptionOrNull() is ActivityChangeException.Network)
      serverRead = { TripReadResult.PermissionDenied }
      val denied = runCatching { repository.getAcceptedActivity("trip", "zoo") }
      assertTrue(denied.exceptionOrNull() is ActivityChangeException.PermissionDenied)
      serverRead = { TripReadResult.SignedOut }
      val signedOut = runCatching { repository.getAcceptedActivity("trip", "zoo") }
      assertTrue(signedOut.exceptionOrNull() is ActivityChangeException.NotAuthenticated)
    }
  }

  @Test
  fun theEditFormReportsARefusedServerReadInsteadOfTheLocalVersion() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      // A member removed from the trip must not get an edit form from the local copy.
      val denied = ActivityChangeException.PermissionDenied()
      failure = { denied }
      assertSame(
          denied,
          runCatching { repository.getAcceptedActivity("trip", "museum") }.exceptionOrNull(),
      )
      val signedOut = ActivityChangeException.NotAuthenticated()
      failure = { signedOut }
      assertSame(
          signedOut,
          runCatching { repository.getAcceptedActivity("trip", "museum") }.exceptionOrNull(),
      )
      val malformed = IllegalStateException("malformed")
      failure = { malformed }
      assertSame(
          malformed,
          runCatching { repository.getAcceptedActivity("trip", "museum") }.exceptionOrNull(),
      )
    }
  }

  @Test
  fun syncStateReportsEachTripsPendingChangesAndOutcomes() = runBlocking {
    seed("museum", "park", "zoo", "garden", "tower")
    upstream.createActivity("other", "elsewhere", draft)
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "new", draft.copy(name = "New"))
      repository.createActivity("trip", "invalid", draft.copy(name = "Invalid"))
      for (id in listOf("museum", "park", "zoo", "garden", "tower")) {
        repository.updateActivity("trip", id, renamed(), draft, "op-$id")
      }
      repository.updateActivity("other", "elsewhere", renamed(), draft, "op-elsewhere")
      assertEquals(7, repository.observeSyncState("trip").first().pendingCount)
      assertEquals(1, repository.observeSyncState("other").first().pendingCount)

      failure = {
        when (it) {
          "create:invalid" -> ActivityCreationException.Validation(emptyList())
          "edit:park" -> ActivityChangeException.PermissionDenied()
          "edit:zoo" -> ActivityChangeException.Validation(emptyList())
          "edit:garden" -> ActivityChangeException.NotAccepted(ActivityType.SUGGESTION)
          "edit:tower" -> ActivityChangeException.Network()
          else -> null
        }
      }
      upstream.deleteActivity("trip", "museum")
      online.value = true
      assertTrue(sync(queue).replay("owner"))

      val state = repository.observeSyncState("trip").first()
      assertEquals(1, state.pendingCount)
      val create = ActivityChangeKind.Create
      val edit = ActivityChangeKind.Edit
      assertEquals(
          setOf(
              ActivitySyncOutcome("new", "new", create, null),
              ActivitySyncOutcome("invalid", "invalid", create, ActivitySyncFailure.InvalidDetails),
              ActivitySyncOutcome("op-museum", "museum", edit, ActivitySyncFailure.NotFound),
              ActivitySyncOutcome("op-park", "park", edit, ActivitySyncFailure.PermissionDenied),
              ActivitySyncOutcome("op-zoo", "zoo", edit, ActivitySyncFailure.InvalidDetails),
              ActivitySyncOutcome("op-garden", "garden", edit, ActivitySyncFailure.Conflict),
          ),
          state.outcomes.toSet(),
      )
      assertEquals(6, state.outcomes.size)
      assertEquals(
          ActivitySyncState(
              0,
              listOf(ActivitySyncOutcome("op-elsewhere", "elsewhere", edit, null)),
          ),
          repository.observeSyncState("other").first(),
      )
      // A rejected edit is no longer shown, so the itinerary matches the server again.
      assertEquals(
          "Museum",
          repository.observeActivities("trip").first().single { it.uid == "park" }.name,
      )

      user = "second"
      assertEquals(ActivitySyncState(), repository.observeSyncState("trip").first())
      user = null
      assertEquals(ActivitySyncState(), repository.observeSyncState("trip").first())
    }
  }

  @Test
  fun anEditOfAnActivityAnotherMemberRemovedEndsNotFoundWithItsId() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "museum", renamed(), draft, "rename")
      upstream.deleteActivity("trip", "museum")

      online.value = true
      assertFalse(sync(queue).replay("owner"))

      assertEquals(
          ActivitySyncState(
              0,
              listOf(
                  ActivitySyncOutcome(
                      "rename",
                      "museum",
                      ActivityChangeKind.Edit,
                      ActivitySyncFailure.NotFound,
                  )
              ),
          ),
          repository.observeSyncState("trip").first(),
      )
      assertTrue(repository.observeActivities("trip").first().isEmpty())
    }
  }

  @Test
  fun anOnlineEditCommittedBeforeAnAccountChangeIsReturnedAsApplied() = runBlocking {
    seed("museum")
    withQueue { queue ->
      online.value = true
      // The server commits the edit, then the account changes before the result is returned.
      failure = {
        user = "second"
        null
      }
      val updated = repository(queue).updateActivity("trip", "museum", renamed(), draft)

      assertEquals("Renamed", updated.name)
      assertEquals(updated, storedActivities().single())
      assertTrue(queue.observeChanges("owner").first().isEmpty())
      assertTrue(queue.observeChanges("second").first().isEmpty())
    }
  }

  @Test
  fun aWaitingEditThatNoLongerAppliesIsNotShownAndIsRejected() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      val end = Instant.parse("2026-12-10T16:00:00Z")
      repository.updateActivity("trip", "museum", draft.copy(endTime = end), draft, "end")
      // Another member moves the start after this end, so the edit would end before it starts.
      val later = draft.copy(startTime = Instant.parse("2026-12-10T18:00:00Z"))
      upstream.updateActivity("trip", "museum", later, draft)

      val shown = repository.observeActivities("trip").first().single()
      assertEquals(storedActivities().single(), shown)

      online.value = true
      assertFalse(sync(queue).replay("owner"))
      assertEquals(
          ActivitySyncFailure.InvalidDetails,
          repository.observeSyncState("trip").first().outcomes.single().failure,
      )
    }
  }

  @Test
  fun aConfirmedEditStaysShownUntilTheServerCopyArrives() = runBlocking {
    seed("museum")
    val server = MutableStateFlow<TripReadResult<List<Activity>>>(serverConfirmed())
    liveRead = server
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "museum", renamed(), draft, "museum-edit")
      val reads = MutableStateFlow<List<TripReadResult<List<Activity>>>>(emptyList())
      val collector =
          launch(Dispatchers.Default) {
            repository.observeActivityReads("trip").collect { read -> reads.update { it + read } }
          }
      fun shownName() = (reads.value.last() as? TripReadResult.Cached)?.value?.single()?.name
      withTimeout(5_000) { reads.first { it.isNotEmpty() && shownName() == "Renamed" } }
      val beforeReplay = reads.value.size
      val museumBeforeReplay = storedActivities()

      online.value = true
      assertFalse(sync(queue).replay("owner"))
      // The server applied the edit, but its new version has not reached the listener yet.
      val afterReplay = withTimeout(5_000) { reads.first { it.size > beforeReplay } }
      assertEquals("Renamed", shownName())
      assertEquals(beforeReplay + 1, afterReplay.size)
      queue.acknowledgeConfirmed(
          "owner",
          "trip",
          setOf(ActivityOperationId("museum-edit", isCreation = false)),
      ) {
        user == "owner"
      }
      assertTrue(queue.observeChanges("owner").first().single().outcomeShown)
      // Only the metadata of the old copy changes, for example once it is read from the cache.
      val beforeCached = reads.value.size
      server.value = TripReadResult.Cached(museumBeforeReplay)
      withTimeout(5_000) { reads.first { it.size > beforeCached } }
      assertEquals("Renamed", shownName())

      server.value = serverConfirmed()
      withTimeout(5_000) { reads.first { it.last() == serverConfirmed() } }
      assertTrue(queue.observeChanges("owner").first().isEmpty())
      // A later server version is shown as is: the confirmed edit is not applied again.
      upstream.updateActivity("trip", "museum", draft.copy(name = "Theirs"), renamed())
      server.value = serverConfirmed()
      withTimeout(5_000) {
        reads.first {
          (it.last() as? TripReadResult.ServerConfirmed)?.value?.single()?.name == "Theirs"
        }
      }
      collector.cancelAndJoin()
    }
  }

  @Test
  fun anAcknowledgedRemovalStaysHiddenUntilTheServerSnapshotOmitsIt() = runBlocking {
    seed("museum", "zoo")
    val oldActivities = storedActivities()
    val server =
        MutableStateFlow<TripReadResult<List<Activity>>>(
            TripReadResult.ServerConfirmed(oldActivities)
        )
    liveRead = server
    withQueue { queue ->
      val repository = repository(queue)
      repository.holdRemoval("trip", "museum", "Museum", clock.instant())
      val shown = MutableStateFlow<List<Activity>?>(null)
      val collector = launch { repository.observeActivities("trip").collect { shown.value = it } }
      try {
        withTimeout(5_000) { shown.first { it?.map(Activity::uid) == listOf("zoo") } }
        assertFalse(sync(queue).replay("owner"))
        val removal = queue.observeChanges("owner").first().single()
        queue.acknowledgeConfirmed(
            "owner",
            "trip",
            setOf(ActivityOperationId(removal.operationId, false)),
        ) {
          true
        }
        assertTrue(queue.observeChanges("owner").first().single().outcomeShown)

        // A server read can update the plan while it still has the removed activity.
        server.value =
            TripReadResult.ServerConfirmed(
                oldActivities.map { if (it.uid == "zoo") it.copy(name = "New zoo name") else it },
            )
        val delayed =
            withTimeout(5_000) {
              shown.first { it?.any { day -> day.name == "New zoo name" } == true }
            }
        assertEquals(listOf("zoo"), delayed?.map(Activity::uid))
        assertEquals(
            removal.operationId,
            queue.observeChanges("owner").first().single().operationId,
        )

        server.value = serverConfirmed()
        withTimeout(5_000) { queue.observeChanges("owner").first { it.isEmpty() } }
        assertEquals(listOf("zoo"), shown.value?.map(Activity::uid))
      } finally {
        collector.cancelAndJoin()
      }
    }
  }

  @Test
  fun aSecondListenerAndAnEditFormReadCannotAcknowledgeAnOldServerSnapshot() = runBlocking {
    seed("museum", "zoo")
    val server = MutableStateFlow<TripReadResult<List<Activity>>>(serverConfirmed())
    liveRead = server
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "museum", renamed(), draft, "museum-edit")
      val shown = MutableStateFlow<List<Activity>?>(null)
      val collector = launch { repository.observeActivities("trip").collect { shown.value = it } }
      try {
        withTimeout(5_000) {
          shown.first {
            it?.singleOrNull { activity -> activity.uid == "museum" }?.name == "Renamed"
          }
        }
        assertFalse(sync(queue).replay("owner"))
        queue.acknowledgeConfirmed(
            "owner",
            "trip",
            setOf(ActivityOperationId("museum-edit", false)),
        ) {
          true
        }

        // A second listener receives the same server-confirmed snapshot as the first.
        repository.observeActivityReads("trip").first()
        // Queuing another edit also reads a snapshot once to load the current activity.
        repository.updateActivity(
            "trip",
            "zoo",
            draft.copy(name = "New zoo name"),
            draft,
            "zoo-edit",
        )
        val stale = queue.observeChanges("owner").first().single { it.operationId == "museum-edit" }
        assertTrue(stale.outcomeShown)
        assertFalse(stale.serverObserved)
        val stillShown =
            withTimeout(5_000) {
              shown.first { it?.any { activity -> activity.name == "New zoo name" } == true }
            }
        assertEquals("Renamed", stillShown?.single { it.uid == "museum" }?.name)

        server.value = serverConfirmed()
        withTimeout(5_000) {
          queue.observeChanges("owner").first {
            it.none { entry -> entry.operationId == "museum-edit" }
          }
        }
        assertEquals("Renamed", shown.value?.single { it.uid == "museum" }?.name)
      } finally {
        collector.cancelAndJoin()
      }
    }
  }

  @Test
  fun aConfirmedEditStaysShownWhileAnotherActivityChangesBeforeItsServerCopy() = runBlocking {
    seed("museum", "zoo")
    val server = MutableStateFlow<TripReadResult<List<Activity>>>(serverConfirmed())
    liveRead = server
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "museum", renamed(), draft)
      val reads = MutableStateFlow<List<TripReadResult<List<Activity>>>>(emptyList())
      val collector =
          launch(Dispatchers.Default) {
            repository.observeActivityReads("trip").collect { read -> reads.update { it + read } }
          }
      fun shownMuseum() =
          (reads.value.last() as? TripReadResult.Cached)?.value?.single { it.uid == "museum" }?.name
      withTimeout(5_000) { reads.first { it.isNotEmpty() && shownMuseum() == "Renamed" } }
      val beforeReplay = storedActivities()
      val readsBeforeReplay = reads.value.size

      online.value = true
      assertFalse(sync(queue).replay("owner"))
      val afterReplay = withTimeout(5_000) { reads.first { it.size > readsBeforeReplay } }
      assertEquals("Renamed", shownMuseum())
      // Another member renames the zoo, and that snapshot still has the old museum.
      server.value =
          TripReadResult.ServerConfirmed(
              beforeReplay.map { if (it.uid == "zoo") it.copy(name = "Their zoo") else it }
          )
      withTimeout(5_000) { reads.first { it.size > afterReplay.size } }
      assertEquals("Renamed", shownMuseum())

      server.value = serverConfirmed()
      withTimeout(5_000) { reads.first { it.last() == serverConfirmed() } }
      collector.cancelAndJoin()
    }
  }

  @Test
  fun outcomesListCreationsBeforeEditsEachInTheirSavedOrder() = runBlocking {
    seed("museum", "zoo")
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "zoo", renamed(), draft, "zoo-edit")
      repository.createActivity("trip", "park", draft.copy(name = "Park"))
      repository.updateActivity("trip", "museum", renamed(), draft, "museum-edit")
      clock.now = clock.instant().plusSeconds(1)
      repository.createActivity("trip", "garden", draft.copy(name = "Garden"))

      online.value = true
      assertFalse(sync(queue).replay("owner"))
      assertEquals(
          listOf("park", "garden", "zoo-edit", "museum-edit"),
          repository.observeSyncState("trip").first().outcomes.map { it.operationId },
      )
    }
  }

  @Test
  fun aCreationTheServerFailedToReplayIsReportedAsAnUnknownFailure() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "park", draft.copy(name = "Park"))
      failure = { if (it == "create:park") ActivityCreationException.Unknown(null) else null }

      online.value = true
      assertFalse(sync(queue).replay("owner"))
      val state = repository.observeSyncState("trip").first()
      assertEquals(0, state.pendingCount)
      assertEquals(
          listOf(
              ActivitySyncOutcome(
                  "park",
                  "park",
                  ActivityChangeKind.Create,
                  ActivitySyncFailure.Unknown,
              )
          ),
          state.outcomes,
      )
    }
  }

  @Test
  fun anEditThatKeepsFailingUnexpectedlyIsReportedAsAnUnknownFailure() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      repository.updateActivity("trip", "museum", renamed(), draft, "rename")
      failure = { if (it == "edit:museum") ActivityChangeException.Unknown(null) else null }

      online.value = true
      repeat(MAX_CHANGE_FAILURES - 1) { assertTrue(sync(queue).replay("owner")) }
      assertEquals(1, repository.observeSyncState("trip").first().pendingCount)
      assertFalse(sync(queue).replay("owner"))

      assertEquals(
          ActivitySyncState(
              0,
              listOf(
                  ActivitySyncOutcome(
                      "rename",
                      "museum",
                      ActivityChangeKind.Edit,
                      ActivitySyncFailure.Unknown,
                  )
              ),
          ),
          repository.observeSyncState("trip").first(),
      )
    }
  }

  private fun renamed() = draft.copy(name = "Renamed")

  private fun serverConfirmed() = TripReadResult.ServerConfirmed(storedActivities())

  private suspend fun seed(vararg ids: String) {
    for (id in ids) upstream.createActivity("trip", id, draft)
  }

  private fun storedActivities(tripId: String = "trip"): List<Activity> = runBlocking {
    upstream.observeActivities(tripId).first()
  }

  private fun repository(queue: ActivityCreationQueue): OfflineActivityRepository {
    val trips =
        object : TripRepository by FakeTripRepository() {
          override suspend fun readTrip(tripId: String) = tripRead
        }
    val connectivity =
        object : ConnectivityRepository {
          override val isOnline: Flow<Boolean> = online
        }
    return OfflineActivityRepository(
        remote,
        trips,
        queue,
        connectivity,
        { user },
        { schedules.add(it) },
        clock,
    )
  }

  private fun sync(queue: ActivityCreationQueue, sent: SentWorkLog = SentWorkLog()) =
      ActivityCreationSync(queue, { remote }, { user }, sent, clock)

  private suspend fun withQueue(test: suspend (ActivityCreationQueue) -> Unit) {
    val job = SupervisorJob()
    val store =
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
          folder.root.resolve("changes.preferences_pb")
        }
    try {
      test(ActivityCreationQueue(store))
    } finally {
      job.cancelAndJoin()
    }
  }

  private fun TripReadResult<List<Activity>>.asSnapshot(): TripReadResult<ActivitySnapshot> =
      when (this) {
        is TripReadResult.ServerConfirmed ->
            TripReadResult.ServerConfirmed(
                ActivitySnapshot(value, ActivitySnapshotSource.SERVER_CONFIRMED)
            )
        is TripReadResult.Cached ->
            TripReadResult.Cached(ActivitySnapshot(value, ActivitySnapshotSource.CACHED))
        TripReadResult.UnavailableOffline -> TripReadResult.UnavailableOffline
        TripReadResult.PermissionDenied -> TripReadResult.PermissionDenied
        TripReadResult.SignedOut -> TripReadResult.SignedOut
      }

  private class MutableClock(var now: Instant) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now
  }
}
