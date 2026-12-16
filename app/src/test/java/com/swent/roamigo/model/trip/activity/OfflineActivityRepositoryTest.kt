// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.sync.SentWorkLog
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.TripStatus
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineActivityRepositoryTest {
  @get:Rule val folder = TemporaryFolder()

  private val draft =
      ActivityDraft(
          "Museum",
          "Meet at the entrance",
          TripLocation(48.86, 2.34, "Paris", "FR"),
          Instant.parse("2026-12-10T14:00:00Z"),
          null,
      )
  private val now = Instant.parse("2026-12-08T14:30:00Z")
  private val timestamp = Timestamp(now.epochSecond, 0)
  private val trip =
      Trip(
          "trip",
          "Paris",
          null,
          listOf(draft.location),
          timestamp,
          timestamp,
          false,
          TravelMode.SOLO,
          1,
          "owner",
          listOf("owner"),
          TripStatus.PLANNED,
          timestamp,
      )
  private val online = MutableStateFlow(false)
  private val serverReads =
      MutableStateFlow<TripReadResult<List<Activity>>>(TripReadResult.UnavailableOffline)
  private val attempts = mutableListOf<String>()
  private val schedules = mutableListOf<String>()
  private var user: String? = "owner"
  private var tripRead: TripReadResult<Trip?> = TripReadResult.Cached(trip)
  private val upstream = FakeActivityRepository(currentUserId = "owner")
  private var remoteCreate: suspend (String, String, ActivityDraft) -> Activity =
      upstream::createActivity
  private val remote =
      object : ActivityRepository by upstream {
        override fun observeActivitySnapshots(tripId: String) = serverReads.map { read ->
          when (read) {
            is TripReadResult.ServerConfirmed ->
                TripReadResult.ServerConfirmed(
                    ActivitySnapshot(read.value, ActivitySnapshotSource.SERVER_CONFIRMED)
                )
            is TripReadResult.Cached ->
                TripReadResult.Cached(ActivitySnapshot(read.value, ActivitySnapshotSource.CACHED))
            TripReadResult.UnavailableOffline -> TripReadResult.UnavailableOffline
            TripReadResult.PermissionDenied -> TripReadResult.PermissionDenied
            TripReadResult.SignedOut -> TripReadResult.SignedOut
          }
        }

        override suspend fun createActivity(
            tripId: String,
            activityId: String,
            draft: ActivityDraft,
        ): Activity {
          attempts += activityId
          return remoteCreate(tripId, activityId, draft)
        }
      }

  @Test
  fun onlineSuccessReturnsTheRemoteActivityWithoutEnqueuingWork() = runBlocking {
    withQueue { queue ->
      online.value = true
      val created = repository(queue).createActivity("trip", "online", draft)
      assertEquals(upstream.observeActivities("trip").first().single(), created)
      assertTrue(queue.observe("owner").first().isEmpty())
      assertTrue(schedules.isEmpty())
    }
  }

  @Test
  fun accountChangeAfterAnOnlineWriteSuppressesTheOldAccountsResult() = runBlocking {
    withQueue { queue ->
      online.value = true
      remoteCreate = { tripId, id, changed ->
        val created = upstream.createActivity(tripId, id, changed)
        user = "another"
        created
      }
      val failure = runCatching {
        repository(queue).createActivity("trip", "museum", draft)
      }
          .exceptionOrNull()
      assertTrue(failure is ActivityCreationException.NotAuthenticated)
      assertTrue(queue.observe("another").first().isEmpty())
      assertTrue(schedules.isEmpty())
    }
  }

  @Test
  fun aDuplicateSubmissionPreservesTheStoredOutcomeAfterReplay() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      val created = repository.createActivity("trip", "confirmed", draft)
      for (id in listOf("denied", "invalid", "conflict", "missing")) {
        repository.createActivity("trip", id, draft)
      }
      queue.setStatus(
          QueuedActivityKey("owner", "trip", "confirmed"),
          ActivityCreationStatus.Confirmed,
      )
      queue.setStatus(
          QueuedActivityKey("owner", "trip", "denied"),
          ActivityCreationStatus.AccessRejected,
      )
      queue.setStatus(
          QueuedActivityKey("owner", "trip", "invalid"),
          ActivityCreationStatus.DraftRejected,
      )
      queue.setStatus(
          QueuedActivityKey("owner", "trip", "conflict"),
          ActivityCreationStatus.Conflict,
      )
      queue.setStatus(
          QueuedActivityKey("owner", "trip", "missing"),
          ActivityCreationStatus.NotFound,
      )
      schedules.clear()

      assertEquals(created, repository.createActivity("trip", "confirmed", draft))
      val failures =
          listOf("denied", "invalid", "conflict", "missing").map { id ->
            runCatching { repository.createActivity("trip", id, draft) }.exceptionOrNull()
          }
      assertTrue(failures[0] is ActivityCreationException.PermissionDenied)
      assertTrue(failures[1] is ActivityCreationException.Unknown)
      assertTrue(failures[2] is ActivityCreationException.Unknown)
      assertTrue(failures[3] is ActivityCreationException.Unknown)
      assertTrue(schedules.isEmpty())
    }
  }

  @Test
  fun unavailableTripsAndInvalidDraftsAreNeverEnqueued() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      user = null
      val signedOut = runCatching { repository.createActivity("trip", "museum", draft) }
      assertTrue(signedOut.exceptionOrNull() is ActivityCreationException.NotAuthenticated)
      user = "owner"
      val cases =
          listOf(
              TripReadResult.UnavailableOffline to ActivityCreationException.Network::class,
              TripReadResult.PermissionDenied to ActivityCreationException.PermissionDenied::class,
              TripReadResult.SignedOut to ActivityCreationException.NotAuthenticated::class,
              TripReadResult.Cached(null) to ActivityCreationException.PermissionDenied::class,
              TripReadResult.Cached(trip.copy(memberIds = listOf("another"))) to
                  ActivityCreationException.PermissionDenied::class,
          )
      for ((result, expectedFailure) in cases) {
        tripRead = result
        val error = runCatching {
          repository.createActivity("trip", "museum", draft)
        }
            .exceptionOrNull()
        assertEquals(expectedFailure, error?.let { it::class })
      }
      tripRead = TripReadResult.ServerConfirmed(trip)
      val error = runCatching {
        repository.createActivity("trip", "museum", draft.copy(startTime = null))
      }
          .exceptionOrNull()
      assertTrue(error is ActivityCreationException.Validation)
      assertTrue(queue.observe("owner").first().isEmpty())
      assertTrue(schedules.isEmpty())
    }
  }

  @Test
  fun cachedAndConfirmedSnapshotsBothIncludeWaitingRows() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      val waiting = repository.createActivity("trip", "museum", draft)
      val existing = upstream.createActivity("trip", "dinner", draft)
      for (read in
          listOf(
              TripReadResult.Cached(listOf(existing)),
              TripReadResult.ServerConfirmed(listOf(existing)),
          )) {
        serverReads.value = read
        assertEquals(
            TripReadResult.Cached(listOf(existing, waiting)),
            repository.observeActivityReads("trip").first(),
        )
      }
      user = null
      assertEquals(TripReadResult.SignedOut, repository.observeActivityReads("trip").first())
      val error = runCatching { repository.observeActivities("trip").first() }.exceptionOrNull()
      assertTrue(error is ActivityCreationException.NotAuthenticated)
    }
  }

  @Test
  fun replayRecordsValidationAndIdConflictsWithoutRetryingThem() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "invalid", draft)
      repository.createActivity("trip", "conflict", draft)
      repository.createActivity("trip", "pair-conflict", draft)
      remoteCreate = { _, id, _ ->
        if (id == "invalid") {
          throw ActivityCreationException.Validation(listOf(ActivityDraftError.MissingStartTime))
        }
        if (id == "pair-conflict") throw ActivityCreationException.PairConflict()
        throw ActivityCreationException.TypeConflict(
            ActivityType.ACCEPTED,
            ActivityType.SUGGESTION,
        )
      }
      assertFalse(sync(queue).replay("owner"))
      val outcomes = queue.observe("owner").first().associate { it.key.activityId to it.status }
      assertEquals(ActivityCreationStatus.DraftRejected, outcomes["invalid"])
      assertEquals(ActivityCreationStatus.Conflict, outcomes["conflict"])
      assertEquals(ActivityCreationStatus.Conflict, outcomes["pair-conflict"])
    }
  }

  @Test
  fun activityWorkerFactoryLeavesOtherWorkerTypesToTheDelegates() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val factory = ActivityCreationWorkerFactory {
      error("An unrelated worker must not load the queue")
    }

    assertNull(
        factory.createWorker(context, "example.OtherWorker", mock(WorkerParameters::class.java))
    )
  }

  @Test
  fun workerRetriesTransientFailuresThenAcknowledgesTheSameDraft() = runBlocking {
    withQueue { queue ->
      repository(queue).createActivity("trip", "museum", draft)
      val context = ApplicationProvider.getApplicationContext<Context>()
      val factory = ActivityCreationWorkerFactory { sync(queue) }
      suspend fun runWorker(owner: String?): ListenableWorker.Result =
          TestListenableWorkerBuilder<ActivityCreationWorker>(context)
              .setInputData(workDataOf("owner" to owner))
              .setWorkerFactory(factory)
              .build()
              .doWork()

      assertEquals(ListenableWorker.Result.failure(), runWorker(null))
      remoteCreate = { _, _, _ -> throw ActivityCreationException.Network() }
      assertEquals(ListenableWorker.Result.retry(), runWorker("owner"))
      assertEquals(ActivityCreationStatus.Waiting, queue.observe("owner").first().single().status)
      remoteCreate = upstream::createActivity
      assertEquals(ListenableWorker.Result.success(), runWorker("owner"))
      assertEquals(ActivityCreationStatus.Confirmed, queue.observe("owner").first().single().status)
    }
  }

  @Test
  fun cancellingOneOwnersWorkLeavesTheOtherOwnersConnectedWorkEnqueued() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
    val workManager = WorkManager.getInstance(context)
    val work = ActivityCreationWork { workManager }
    work.schedule("owner")
    work.schedule("another")
    work.cancel("owner")

    val stopped =
        workManager.getWorkInfosForUniqueWork("offline-activity-creation-owner").get().single()
    val pending =
        workManager.getWorkInfosForUniqueWork("offline-activity-creation-another").get().single()
    assertEquals(WorkInfo.State.CANCELLED, stopped.state)
    assertEquals(WorkInfo.State.ENQUEUED, pending.state)
    assertEquals(NetworkType.CONNECTED, pending.constraints.requiredNetworkType)
  }

  @Test
  fun anOpenActivityStreamDropsPendingRowsAfterTheAccountChanges() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      val waiting = repository.createActivity("trip", "museum", draft)
      serverReads.value = TripReadResult.Cached(emptyList())
      val readings = Channel<TripReadResult<ActivitySnapshot>>(Channel.UNLIMITED)
      val listener = launch {
        repository.observeActivitySnapshots("trip").collect { readings.send(it) }
      }
      try {
        assertEquals(
            TripReadResult.Cached(
                ActivitySnapshot(listOf(waiting), ActivitySnapshotSource.PENDING_WRITES)
            ),
            withTimeout(5_000) { readings.receive() },
        )
        user = "another"
        serverReads.value = TripReadResult.ServerConfirmed(emptyList())
        assertEquals(TripReadResult.SignedOut, withTimeout(5_000) { readings.receive() })
      } finally {
        listener.cancelAndJoin()
      }
    }
  }

  @Test
  fun replayKeepsTheDraftWaitingIfSignOutInterruptsAcknowledgement() = runBlocking {
    withQueue { queue ->
      repository(queue).createActivity("trip", "museum", draft)
      val sync = sync(queue)
      remoteCreate = { _, _, _ -> throw ActivityCreationException.NotAuthenticated() }
      assertFalse(sync.replay("owner"))
      assertEquals(ActivityCreationStatus.Waiting, queue.observe("owner").first().single().status)
      remoteCreate = { tripId, id, changed ->
        val result = upstream.createActivity(tripId, id, changed)
        user = null
        result
      }
      assertFalse(sync.replay("owner"))
      assertEquals(ActivityCreationStatus.Waiting, queue.observe("owner").first().single().status)
      user = "owner"
      remoteCreate = upstream::createActivity
      assertFalse(sync.replay("owner"))
      assertEquals(ActivityCreationStatus.Confirmed, queue.observe("owner").first().single().status)
      assertEquals(1, upstream.observeActivities("trip").first().size)
    }
  }

  @Test
  fun queueRetainsOptionalDraftFieldsAndDoesNotRewriteAnOutcome() = runBlocking {
    withQueue { queue ->
      val optional =
          draft.copy(
              description = null,
              location = draft.location.copy(countryCode = null),
              endTime = draft.startTime?.plusSeconds(3_600),
          )
      val key = QueuedActivityKey("owner", "trip", "museum")
      val original = queue.enqueue(QueuedActivityCreation(key, optional, now))
      val duplicate = queue.enqueue(QueuedActivityCreation(key, draft, now.plusSeconds(1)))
      assertEquals(original, duplicate)
      queue.setStatus(key, ActivityCreationStatus.AccessRejected)
      queue.setStatus(key, ActivityCreationStatus.Confirmed)
      queue.setStatus(key.copy(activityId = "missing"), ActivityCreationStatus.Confirmed)
      val saved = queue.observe("owner").first().single()
      assertEquals(optional, saved.draft)
      assertEquals(ActivityCreationStatus.AccessRejected, saved.status)
    }
  }

  @Test
  fun anotherTripsPendingActivityNeverAppearsInThePlan() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "museum", draft)
      serverReads.value = TripReadResult.ServerConfirmed(emptyList())

      assertEquals(emptyList<Activity>(), repository.observeActivities("another-trip").first())
      assertEquals(listOf("museum"), repository.observeActivities("trip").first().map { it.uid })
      queue.setStatus(
          QueuedActivityKey("owner", "trip", "museum"),
          ActivityCreationStatus.AccessRejected,
      )
      assertEquals(emptyList<Activity>(), repository.observeActivities("trip").first())
    }
  }

  @Test
  fun offlineSaveKeepsFirstDraftAndSurvivesReopeningTheStore() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      val created = repository.createActivity("trip", "museum", draft)
      val retry = repository.createActivity("trip", "museum", draft.copy(startTime = null))

      assertEquals(created, retry)
      assertEquals(listOf("owner", "owner"), schedules)
      assertTrue(attempts.isEmpty())
    }
    withQueue { reopened ->
      val saved = reopened.observe("owner").first().single()
      assertEquals(draft, saved.draft)
      assertEquals(now, saved.createdAt)
      assertEquals(ActivityCreationStatus.Waiting, saved.status)
      assertEquals(
          TripReadResult.UnavailableOffline,
          repository(reopened).observeActivitySnapshots("trip").first(),
      )
      serverReads.value = TripReadResult.Cached(emptyList())
      assertEquals(
          listOf("museum"),
          repository(reopened).observeActivities("trip").first().map { it.uid },
      )
    }
  }

  @Test
  fun unknownReplayFailureKeepsTheDraftAndLetsOtherCreationsFinish() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "museum", draft)
      repository.createActivity("trip", "park", draft)
      remoteCreate = { tripId, id, savedDraft ->
        if (id == "museum") throw ActivityCreationException.Unknown(null)
        upstream.createActivity(tripId, id, savedDraft)
      }

      assertFalse(sync(queue).replay("owner"))
      val saved = queue.observe("owner").first().associateBy { it.key.activityId }
      assertEquals(ActivityCreationStatus.ReplayFailed, saved.getValue("museum").status)
      assertEquals(draft, saved.getValue("museum").draft)
      assertEquals(ActivityCreationStatus.Confirmed, saved.getValue("park").status)
      assertFalse(sync(queue).replay("owner"))
      assertEquals(1, attempts.count { it == "museum" })
    }
  }

  @Test
  fun lostResponseReplaysTheSameIdAndShowsOnlyOneActivity() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      online.value = true
      remoteCreate = { tripId, id, draft ->
        upstream.createActivity(tripId, id, draft)
        throw ActivityCreationException.Network()
      }
      repository.createActivity("trip", "museum", draft)
      assertTrue(sync(queue).replay("owner"))
      remoteCreate = upstream::createActivity

      val committed = upstream.observeActivities("trip").first()
      serverReads.value = TripReadResult.ServerConfirmed(committed)
      assertEquals(
          TripReadResult.ServerConfirmed(committed),
          repository.observeActivityReads("trip").first(),
      )
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("museum", "museum", "museum"), attempts)
      assertEquals(listOf("museum"), committed.map { it.uid })
      assertEquals(ActivityCreationStatus.Confirmed, queue.observe("owner").first().single().status)
    }
  }

  @Test
  fun anotherAccountCannotReadOrReplayTheQueueAndTheOwnerCanResume() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "museum", draft)
      user = "second"
      assertTrue(queue.observe("second").first().isEmpty())
      assertEquals(
          TripReadResult.UnavailableOffline,
          repository.observeActivityReads("trip").first(),
      )
      assertFalse(sync(queue).replay("owner"))
      assertTrue(attempts.isEmpty())
      user = "owner"
      val unavailable = TripReadResult.PermissionDenied
      serverReads.value = unavailable
      assertEquals(unavailable, repository.observeActivityReads("trip").first())

      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("museum"), attempts)
    }
  }

  @Test
  fun permissionRejectionPreservesDraftAndLetsOtherCreationsReplay() = runBlocking {
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "rejected", draft)
      repository.createActivity("trip", "saved", draft)
      remoteCreate = { tripId, id, draft ->
        if (id == "rejected") throw ActivityCreationException.PermissionDenied()
        upstream.createActivity(tripId, id, draft)
      }

      assertFalse(sync(queue).replay("owner"))
      val outcomes = queue.observe("owner").first().associateBy { it.key.activityId }
      assertEquals(ActivityCreationStatus.AccessRejected, outcomes.getValue("rejected").status)
      assertEquals(draft, outcomes.getValue("rejected").draft)
      assertEquals(ActivityCreationStatus.Confirmed, outcomes.getValue("saved").status)
    }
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
        Clock.fixed(now, ZoneOffset.UTC),
    )
  }

  private fun sync(queue: ActivityCreationQueue) =
      ActivityCreationSync(queue, { remote }, { user }, SentWorkLog())

  private suspend fun withQueue(test: suspend (ActivityCreationQueue) -> Unit) {
    val job = SupervisorJob()
    val store =
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
          folder.root.resolve("creations.preferences_pb")
        }
    try {
      test(ActivityCreationQueue(store))
    } finally {
      job.cancelAndJoin()
    }
  }
}
