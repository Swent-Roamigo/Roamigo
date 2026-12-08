// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.TripStatus
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
  private val remote =
      object : ActivityRepository by upstream {
        override fun observeActivityReads(tripId: String): Flow<TripReadResult<List<Activity>>> =
            MutableStateFlow(TripReadResult.Cached(storedActivities()))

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
  fun replayKeepsTheOrderOfEachActivityIncludingAnOfflineCreation() = runBlocking {
    seed("museum")
    withQueue { queue ->
      val repository = repository(queue)
      repository.createActivity("trip", "park", draft.copy(name = "Park"))
      repository.updateActivity("trip", "park", renamed(), draft.copy(name = "Park"))
      repository.updateActivity("trip", "museum", draft.copy(description = "Moved"), draft)
      assertEquals(
          listOf("Museum", "Renamed"),
          repository.observeActivities("trip").first().map { it.name },
      )

      // The creation fails for now, so the later changes of the park wait, but not the museum's.
      failure = { if (it == "create:park") ActivityCreationException.Network() else null }
      online.value = true
      assertTrue(sync(queue).replay("owner"))
      assertEquals(listOf("create:park", "edit:museum"), attempts)

      failure = { null }
      attempts.clear()
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("create:park", "edit:park"), attempts)
      assertEquals("Renamed", storedActivities().single { it.uid == "park" }.name)
      assertEquals("Moved", storedActivities().single { it.uid == "museum" }.description)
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

      user = "second"
      assertEquals(ActivitySyncState(), repository.observeSyncState("trip").first())
      assertEquals("Museum", repository.observeActivities("trip").first().single().name)
      online.value = true
      assertFalse(sync(queue).replay("owner"))
      assertTrue(attempts.isEmpty())

      user = "owner"
      failure = { ActivityChangeException.Network() }
      assertTrue(sync(queue).replay("owner"))
      failure = { null }
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("edit:museum", "edit:museum"), attempts)
      assertEquals("Renamed", storedActivities().single().name)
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

  private fun renamed() = draft.copy(name = "Renamed")

  private suspend fun seed(vararg ids: String) {
    for (id in ids) upstream.createActivity("trip", id, draft)
  }

  private fun storedActivities(): List<Activity> = runBlocking {
    upstream.observeActivities("trip").first()
  }

  private fun repository(queue: ActivityCreationQueue): OfflineActivityRepository {
    val trips =
        object : TripRepository by FakeTripRepository() {
          override suspend fun readTrip(tripId: String) = TripReadResult.Cached(trip)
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

  private fun sync(queue: ActivityCreationQueue) = ActivityCreationSync(queue, { remote }, { user })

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
