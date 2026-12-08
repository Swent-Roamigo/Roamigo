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
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
  private val upstream = FakeActivityRepository(currentUserId = "owner")
  private var remoteCreate: suspend (String, String, ActivityDraft) -> Activity =
      upstream::createActivity
  private val remote =
      object : ActivityRepository by upstream {
        override fun observeActivityReads(tripId: String) = serverReads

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
          listOf("museum"),
          repository(reopened).observeActivities("trip").first().map { it.uid },
      )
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
          override suspend fun readTrip(tripId: String) =
              TripReadResult.Cached(trip.takeIf { it.uid == tripId })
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

  private fun sync(queue: ActivityCreationQueue) = ActivityCreationSync(queue, { remote }, { user })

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
