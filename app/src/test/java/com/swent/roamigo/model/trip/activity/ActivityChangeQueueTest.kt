// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.Activity
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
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
class ActivityChangeQueueTest {
  @get:Rule val folder = TemporaryFolder()

  private val draft =
      ActivityDraft(
          "Museum",
          null,
          TripLocation(48.86, 2.34, "Paris", "FR"),
          Instant.parse("2026-12-10T14:00:00Z"),
          null,
      )
  private val renamed = draft.copy(name = "Renamed")
  private val upstream = FakeActivityRepository(currentUserId = "owner")
  private val attempts = mutableListOf<String>()
  private var user: String? = "owner"
  private var failure: suspend (String) -> Exception? = { null }
  private val remote =
      object : ActivityRepository by upstream {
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
          attempts += "edit:$activityId:$operationId"
          failure("edit:$activityId")?.let { throw it }
          return upstream.updateActivity(tripId, activityId, draft, original, operationId)
        }
      }

  @Test
  fun changesKeepTheirAccountOrderAndDetailsAfterReopeningTheStore() = runBlocking {
    withQueue { queue ->
      queue.enqueueChange(key("museum"), "first", ActivityChange.Edit(renamed, draft))
      queue.enqueueChange(key("museum", "second"), "other", ActivityChange.Edit(renamed, draft))
      queue.enqueueChange(key("park"), "second", ActivityChange.Edit(draft, renamed))
    }
    withQueue { reopened ->
      val saved = reopened.observeChanges("owner").first()
      assertEquals(listOf("first", "second"), saved.map { it.operationId })
      assertEquals(listOf(1L, 2L), saved.map { it.sequence })
      assertEquals(ActivityChange.Edit(renamed, draft), saved.first().change)
      assertEquals(ActivityCreationStatus.Waiting, saved.first().status)
      assertEquals(
          listOf("other"),
          reopened.observeChanges("second").first().map { it.operationId },
      )
      // Changes are not mistaken for creations of the same account.
      assertTrue(reopened.observe("owner").first().isEmpty())
    }
  }

  @Test
  fun onlyAWaitingChangeReceivesAnOutcome() = runBlocking {
    withQueue { queue ->
      val saved = queue.enqueueChange(key("museum"), "edit", ActivityChange.Edit(renamed, draft))

      queue.setChangeStatus(saved, ActivityCreationStatus.Confirmed)
      queue.setChangeStatus(saved, ActivityCreationStatus.AccessRejected)

      assertEquals(
          ActivityCreationStatus.Confirmed,
          queue.observeChanges("owner").first().single().status,
      )
    }
  }

  @Test
  fun replaySendsTheChangesOfEachActivityAfterItsEarlierWork() = runBlocking {
    upstream.createActivity("trip", "museum", draft)
    withQueue { queue ->
      queue.enqueue(QueuedActivityCreation(key("park"), draft, Instant.EPOCH))
      queue.enqueueChange(key("park"), "park-edit", ActivityChange.Edit(renamed, draft))
      queue.enqueueChange(key("museum"), "museum-edit", ActivityChange.Edit(renamed, draft))
      failure = { if (it == "create:park") ActivityCreationException.Network() else null }

      // The park's edit waits for its creation, but the museum's edit is sent.
      assertTrue(sync(queue).replay("owner"))
      assertEquals(listOf("create:park", "edit:museum:museum-edit"), attempts)

      failure = { null }
      attempts.clear()
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("create:park", "edit:park:park-edit"), attempts)
      assertTrue(upstream.observeActivities("trip").first().all { it.name == "Renamed" })
      assertTrue(
          queue.observeChanges("owner").first().all {
            it.status == ActivityCreationStatus.Confirmed
          }
      )
    }
  }

  @Test
  fun replayKeepsRejectionsAndRetriesTransientFailuresWithTheSameOperation() = runBlocking {
    upstream.createActivity("trip", "park", draft)
    upstream.createActivity("trip", "zoo", draft)
    withQueue { queue ->
      queue.enqueueChange(key("museum"), "missing", ActivityChange.Edit(renamed, draft))
      queue.enqueueChange(key("park"), "denied", ActivityChange.Edit(renamed, draft))
      queue.enqueueChange(key("zoo"), "lost", ActivityChange.Edit(renamed, draft))
      // The zoo's edit is applied, then its answer is lost.
      failure = {
        when (it) {
          "edit:park" -> ActivityChangeException.PermissionDenied()
          "edit:zoo" -> {
            upstream.updateActivity("trip", "zoo", renamed, draft, "lost")
            ActivityChangeException.Network()
          }
          else -> null
        }
      }

      assertTrue(sync(queue).replay("owner"))
      assertEquals(
          mapOf(
              "museum" to ActivityCreationStatus.NotFound,
              "park" to ActivityCreationStatus.AccessRejected,
              "zoo" to ActivityCreationStatus.Waiting,
          ),
          queue.observeChanges("owner").first().associate { it.key.activityId to it.status },
      )

      // Another member renames the zoo before the retry, which must not undo their edit.
      upstream.updateActivity("trip", "zoo", draft.copy(name = "Theirs"), renamed)
      failure = { null }
      assertFalse(sync(queue).replay("owner"))
      assertEquals("edit:zoo:lost", attempts.last())
      assertEquals("Theirs", upstream.getAcceptedActivity("trip", "zoo")?.name)
    }
  }

  @Test
  fun anotherAccountCannotReplayTheChangesAndTheOwnerResumesThem() = runBlocking {
    upstream.createActivity("trip", "museum", draft)
    withQueue { queue ->
      queue.enqueueChange(key("museum"), "edit", ActivityChange.Edit(renamed, draft))

      user = "second"
      assertFalse(sync(queue).replay("owner"))
      assertTrue(attempts.isEmpty())

      user = "owner"
      failure = { ActivityChangeException.NotAuthenticated() }
      assertFalse(sync(queue).replay("owner"))
      assertEquals(
          ActivityCreationStatus.Waiting,
          queue.observeChanges("owner").first().single().status,
      )

      failure = { null }
      assertFalse(sync(queue).replay("owner"))
      assertEquals("Renamed", upstream.getAcceptedActivity("trip", "museum")?.name)
    }
  }

  private fun key(activityId: String, userId: String = "owner") =
      QueuedActivityKey(userId, "trip", activityId)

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
}
