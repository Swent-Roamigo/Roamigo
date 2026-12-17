// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.sync.SentWorkLog
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
  private val settlementTime = Instant.parse("2026-12-11T00:00:00Z")
  private var now = settlementTime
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
      // The order continues after a restart instead of starting again.
      val next = reopened.enqueueChange(key("park"), "third", ActivityChange.Edit(renamed, draft))
      assertEquals(3L, next.sequence)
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

  @Test
  fun everyDraftFieldAndMissingValueSurviveReopeningTheStore() = runBlocking {
    val complete =
        ActivityDraft(
            "Louvre",
            "Bring the tickets",
            TripLocation(48.8606, 2.3376, "Louvre Museum", "FR"),
            Instant.parse("2026-12-10T09:30:00Z"),
            Instant.parse("2026-12-10T12:15:00Z"),
        )
    val sparse = ActivityDraft("Walk", null, TripLocation(-33.5, 151.25, "Harbour"), null, null)
    lateinit var saved: List<QueuedActivityChange>
    withQueue { queue ->
      saved =
          listOf(
              queue.enqueueChange(key("louvre"), "full", ActivityChange.Edit(complete, sparse)),
              queue.enqueueChange(key("walk"), "sparse", ActivityChange.Edit(sparse, complete)),
          )
      queue.setChangeStatus(saved[1], ActivityCreationStatus.DraftRejected)
    }
    withQueue { reopened ->
      assertEquals(
          listOf(
              saved[0],
              saved[1].copy(status = ActivityCreationStatus.DraftRejected),
          ),
          reopened.observeChanges("owner").first(),
      )
    }
  }

  @Test
  fun creationsAndChangesOfTheSameActivityStaySeparate() = runBlocking {
    withQueue { queue ->
      val creation = queue.enqueue(QueuedActivityCreation(key("museum"), draft, Instant.EPOCH))
      val change = queue.enqueueChange(key("museum"), "museum", ActivityChange.Edit(renamed, draft))

      queue.setStatus(key("museum"), ActivityCreationStatus.Confirmed)

      assertEquals(1L, change.sequence)
      assertEquals(
          listOf(
              creation.copy(status = ActivityCreationStatus.Confirmed, finishedAt = settlementTime)
          ),
          queue.observe("owner").first(),
      )
      assertEquals(listOf(change), queue.observeChanges("owner").first())
    }
  }

  @Test
  fun anOutcomeOnlyUpdatesTheGivenChange() = runBlocking {
    withQueue { queue ->
      val first = queue.enqueueChange(key("museum"), "first", ActivityChange.Edit(renamed, draft))
      val second = queue.enqueueChange(key("museum"), "second", ActivityChange.Edit(draft, renamed))
      val elsewhere =
          queue.enqueueChange(key("museum", "second"), "first", ActivityChange.Edit(renamed, draft))

      queue.setChangeStatus(first, ActivityCreationStatus.NotFound)
      // An outcome for a change that was never saved does not create it.
      queue.setChangeStatus(
          first.copy(operationId = "unknown"),
          ActivityCreationStatus.Confirmed,
      )

      assertEquals(
          listOf(
              first.copy(status = ActivityCreationStatus.NotFound),
              second,
          ),
          queue.observeChanges("owner").first(),
      )
      assertEquals(listOf(elsewhere), queue.observeChanges("second").first())
    }
  }

  @Test
  fun eachRejectionKeepsItsOutcomeAndLaterChangesStillSync() = runBlocking {
    for (id in listOf("museum", "park", "zoo")) upstream.createActivity("trip", id, draft)
    withQueue { queue ->
      queue.enqueueChange(key("museum"), "invalid", ActivityChange.Edit(renamed, draft))
      queue.enqueueChange(key("park"), "accepted", ActivityChange.Edit(renamed, draft))
      queue.enqueueChange(key("zoo"), "unknown", ActivityChange.Edit(renamed, draft))
      queue.enqueueChange(key("museum"), "after-invalid", ActivityChange.Edit(renamed, draft))
      queue.enqueueChange(key("zoo"), "after-unknown", ActivityChange.Edit(draft, renamed))
      failure = {
        when (it) {
          "edit:museum" ->
              if (attempts.size == 1) ActivityChangeException.Validation(emptyList()) else null
          "edit:park" -> ActivityChangeException.NotAccepted(ActivityType.SUGGESTION)
          "edit:zoo" -> ActivityChangeException.Unknown(null)
          else -> null
        }
      }

      assertTrue(sync(queue).replay("owner"))
      assertEquals(
          listOf(
              "edit:museum:invalid",
              "edit:park:accepted",
              "edit:zoo:unknown",
              "edit:museum:after-invalid",
          ),
          attempts,
      )
      assertEquals(
          listOf(
              key("museum") to ActivityCreationStatus.DraftRejected,
              key("park") to ActivityCreationStatus.Conflict,
              key("zoo") to ActivityCreationStatus.Waiting,
              key("museum") to ActivityCreationStatus.Confirmed,
              key("zoo") to ActivityCreationStatus.Waiting,
          ),
          queue.observeChanges("owner").first().map { it.key to it.status },
      )
    }
  }

  @Test
  fun anUnknownFailureEndsAfterBoundedAttemptsAndLaterChangesThenSync() = runBlocking {
    upstream.createActivity("trip", "museum", draft)
    withQueue { queue ->
      queue.enqueueChange(key("museum"), "broken", ActivityChange.Edit(draft, renamed))
      queue.enqueueChange(key("museum"), "later", ActivityChange.Edit(renamed, draft))
      failure = {
        if (attempts.last().endsWith(":broken")) ActivityChangeException.Unknown(null) else null
      }
    }
    // The count survives restarts, and the later edit waits behind the failing one meanwhile.
    repeat(MAX_CHANGE_FAILURES - 1) {
      withQueue { queue -> assertTrue(sync(queue).replay("owner")) }
    }
    assertEquals(List(MAX_CHANGE_FAILURES - 1) { "edit:museum:broken" }, attempts)

    withQueue { queue ->
      assertFalse(sync(queue).replay("owner"))
      assertEquals(
          listOf(ActivityCreationStatus.ReplayFailed, ActivityCreationStatus.Confirmed),
          queue.observeChanges("owner").first().map { it.status },
      )
      assertEquals(MAX_CHANGE_FAILURES, queue.observeChanges("owner").first().first().failures)
      assertEquals("Renamed", upstream.getAcceptedActivity("trip", "museum")?.name)

      attempts.clear()
      assertFalse(sync(queue).replay("owner"))
      assertTrue(attempts.isEmpty())
    }
  }

  @Test
  fun onlyAWaitingChangeCountsAFailure() = runBlocking {
    withQueue { queue ->
      val saved = queue.enqueueChange(key("museum"), "edit", ActivityChange.Edit(renamed, draft))

      assertTrue(queue.countChangeFailure(saved, limit = 2))
      queue.setChangeStatus(saved, ActivityCreationStatus.Confirmed)

      assertFalse(queue.countChangeFailure(saved, limit = 2))
      assertEquals(
          saved.copy(
              status = ActivityCreationStatus.Confirmed,
              failures = 1,
              finishedAt = settlementTime,
          ),
          queue.observeChanges("owner").first().single(),
      )
    }
  }

  @Test
  fun aSignOutDuringReplayLeavesTheChangeWaitingForItsOwner() = runBlocking {
    upstream.createActivity("trip", "museum", draft)
    upstream.createActivity("trip", "park", draft)
    withQueue { queue ->
      queue.enqueueChange(key("museum"), "museum-edit", ActivityChange.Edit(renamed, draft))
      queue.enqueueChange(key("park"), "park-edit", ActivityChange.Edit(renamed, draft))
      failure = {
        user = "second"
        null
      }

      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("edit:museum:museum-edit"), attempts)
      assertTrue(
          queue.observeChanges("owner").first().all { it.status == ActivityCreationStatus.Waiting }
      )

      user = "owner"
      failure = { null }
      attempts.clear()
      assertFalse(sync(queue).replay("owner"))
      assertEquals(listOf("edit:museum:museum-edit", "edit:park:park-edit"), attempts)
      assertTrue(
          queue.observeChanges("owner").first().all {
            it.status == ActivityCreationStatus.Confirmed
          }
      )
    }
  }

  @Test
  fun onlyFinalRejectionsHaveAnOutcome() {
    assertEquals(
        listOf(
            ActivityCreationStatus.AccessRejected,
            ActivityCreationStatus.DraftRejected,
            ActivityCreationStatus.NotFound,
            ActivityCreationStatus.Conflict,
            null,
            null,
            null,
        ),
        listOf(
                ActivityChangeException.PermissionDenied(),
                ActivityChangeException.Validation(listOf(ActivityDraftError.BlankName)),
                ActivityChangeException.NotFound(),
                ActivityChangeException.NotAccepted(ActivityType.SUGGESTION),
                ActivityChangeException.NotAuthenticated(),
                ActivityChangeException.Network(),
                ActivityChangeException.Unknown(null),
            )
            .map { it.rejection() },
    )
  }

  @Test
  fun savingAnOperationAgainKeepsItsPlaceAndOutcome() = runBlocking {
    withQueue { queue ->
      val first = queue.enqueueChange(key("museum"), "first", ActivityChange.Edit(renamed, draft))
      val later = queue.enqueueChange(key("museum"), "later", ActivityChange.Edit(draft, renamed))
      queue.setChangeStatus(first, ActivityCreationStatus.DraftRejected)

      val again = queue.enqueueChange(key("museum"), "first", ActivityChange.Edit(draft, renamed))

      val rejected = first.copy(status = ActivityCreationStatus.DraftRejected)
      assertEquals(rejected, again)
      assertEquals(listOf(rejected, later), queue.observeChanges("owner").first())
    }
  }

  @Test
  fun cleanupSurvivesRestartAndPreservesTheHighestLegacySequence() = runBlocking {
    val heldRemoval = ActivityChange.Removal("Museum", settlementTime.plus(Duration.ofDays(10)))
    withStore { store ->
      val queue = ActivityCreationQueue(store, Clock.fixed(now, ZoneOffset.UTC))
      queue.enqueue(QueuedActivityCreation(key("success"), draft, Instant.EPOCH))
      queue.enqueue(QueuedActivityCreation(key("failure"), draft, Instant.EPOCH))
      queue.enqueue(QueuedActivityCreation(key("success", "second"), draft, Instant.EPOCH))
      queue.setStatus(key("success"), ActivityCreationStatus.Confirmed)
      queue.setStatus(key("failure"), ActivityCreationStatus.AccessRejected)
      queue.setStatus(key("success", "second"), ActivityCreationStatus.Confirmed)
      queue.enqueueChange(key("museum"), "held", heldRemoval)
      queue.enqueueChange(key("museum"), "blocked", ActivityChange.Edit(renamed, draft))
      val rejected =
          queue.enqueueChange(key("park"), "rejected", ActivityChange.Edit(renamed, draft))
      val confirmed = queue.enqueueChange(key("park"), "confirmed", heldRemoval)
      val other = queue.enqueueChange(key("park", "second"), "confirmed", heldRemoval)
      queue.setChangeStatus(rejected, ActivityCreationStatus.DraftRejected)
      queue.setChangeStatus(confirmed, ActivityCreationStatus.Confirmed)
      queue.setChangeStatus(other, ActivityCreationStatus.Confirmed)
      // Recreate the pre-upgrade store, whose highest sequence is only on a row about to be
      // removed.
      store.edit {
        it.remove(androidx.datastore.preferences.core.longPreferencesKey("sequence:5:owner"))
      }
    }
    withQueue { queue ->
      queue.forgetRejected("owner", "trip", setOf("failure", "rejected", "held")) { true }
      val removal = queue.observeChanges("owner").first().single { it.operationId == "confirmed" }
      queue.markServerObserved("owner", listOf(removal)) { true }
      queue.acknowledgeConfirmed(
          "owner",
          "trip",
          setOf(
              ActivityOperationId("success", true),
              ActivityOperationId("confirmed", false),
              ActivityOperationId("held", false),
              ActivityOperationId("blocked", false),
          ),
      ) {
        true
      }
    }
    withQueue { reopened ->
      assertTrue(reopened.observe("owner").first().isEmpty())
      assertEquals(
          listOf("held", "blocked"),
          reopened.observeChanges("owner").first().map { it.operationId },
      )
      assertEquals(listOf("success"), reopened.observe("second").first().map { it.key.activityId })
      assertEquals(
          listOf("confirmed"),
          reopened.observeChanges("second").first().map { it.operationId },
      )
      assertTrue(reopened.undoRemoval(key("museum")) { now })
      val next = reopened.enqueueChange(key("park"), "next", ActivityChange.Edit(renamed, draft))
      assertEquals(5L, next.sequence)
    }
  }

  @Test
  fun retentionExpiresConfirmedChangesEvenWithoutASnapshotButKeepsWaitingWork() = runBlocking {
    withQueue { queue ->
      val creation = queue.enqueue(QueuedActivityCreation(key("museum"), draft, Instant.EPOCH))
      queue.setStatus(creation.key, ActivityCreationStatus.Confirmed)
      val rejected =
          queue.enqueueChange(key("museum"), "refused", ActivityChange.Edit(renamed, draft))
      queue.setChangeStatus(rejected, ActivityCreationStatus.DraftRejected)
      val confirmed =
          queue.enqueueChange(key("museum"), "confirmed", ActivityChange.Edit(renamed, draft))
      queue.setChangeStatus(confirmed, ActivityCreationStatus.Confirmed)
      queue.enqueueChange(key("park"), "waiting", ActivityChange.Edit(renamed, draft))
      queue.pruneExpired("owner", "trip") { true }
    }
    now = settlementTime.plus(Duration.ofDays(7)).minusSeconds(1)
    withQueue { queue ->
      queue.pruneExpired("owner", "trip") { true }
      assertEquals(1, queue.observe("owner").first().size)
      assertEquals(3, queue.observeChanges("owner").first().size)
    }
    now = now.plusSeconds(1)
    withQueue { queue ->
      queue.pruneExpired("owner", "trip") { false }
      assertEquals(1, queue.observe("owner").first().size)
      queue.pruneExpired("owner", "another-trip") { true }
      assertTrue(queue.observe("owner").first().isEmpty())
      assertEquals(listOf("waiting"), queue.observeChanges("owner").first().map { it.operationId })
    }
  }

  @Test
  fun legacyOutcomesStartTheirRetentionWindowOnTheFirstCleanup() = runBlocking {
    val legacyChangeKey = stringPreferencesKey("5:owner~4:triplegacy-edit")
    withStore { store ->
      val queue = ActivityCreationQueue(store, Clock.fixed(settlementTime, ZoneOffset.UTC))
      queue.enqueue(
          QueuedActivityCreation(
              key("museum"),
              draft,
              Instant.EPOCH,
              ActivityCreationStatus.Confirmed,
          )
      )
      val edit =
          queue.enqueueChange(key("museum"), "legacy-edit", ActivityChange.Edit(renamed, draft))
      queue.setChangeStatus(edit, ActivityCreationStatus.Confirmed)
      store.edit { preferences ->
        val record = JSONObject(checkNotNull(preferences[legacyChangeKey]))
        record.remove("finishedAt")
        preferences[legacyChangeKey] = record.toString()
      }
    }

    now = settlementTime.plus(Duration.ofDays(30))
    withQueue { queue ->
      queue.pruneExpired("owner", "another-trip") { true }
      assertEquals(now, queue.observe("owner").first().single().finishedAt)
      assertEquals(now, queue.observeChanges("owner").first().single().finishedAt)
    }

    now = now.plus(Duration.ofDays(7))
    withQueue { queue ->
      queue.pruneExpired("owner", "another-trip") { true }
      assertTrue(queue.observe("owner").first().isEmpty())
      assertTrue(queue.observeChanges("owner").first().isEmpty())
    }
  }

  @Test
  fun refusalsKeepTheirFullWindowAfterTheFirstOpeningOfTheirTrip() = runBlocking {
    withQueue { queue ->
      val activity = key("museum")
      queue.enqueue(QueuedActivityCreation(activity, draft, Instant.EPOCH))
      queue.setStatus(activity, ActivityCreationStatus.Conflict)
      val edit = queue.enqueueChange(activity, "refused", ActivityChange.Edit(renamed, draft))
      queue.setChangeStatus(edit, ActivityCreationStatus.AccessRejected)
    }
    now = now.plus(Duration.ofDays(8))
    withQueue { queue ->
      queue.pruneExpired("owner", "another-trip") { true }
      assertEquals(null, queue.observe("owner").first().single().finishedAt)
      assertEquals(null, queue.observeChanges("owner").first().single().finishedAt)
      queue.pruneExpired("owner", "trip") { true }
      assertEquals(now, queue.observe("owner").first().single().finishedAt)
      assertEquals(now, queue.observeChanges("owner").first().single().finishedAt)
    }
    now = now.plus(Duration.ofDays(7))
    withQueue { queue ->
      queue.pruneExpired("owner", "another-trip") { true }
      assertTrue(queue.observe("owner").first().isEmpty())
      assertTrue(queue.observeChanges("owner").first().isEmpty())
    }
  }

  @Test
  fun aServerSnapshotCanClearAnExpiredChangeBeforeTheNextScheduledPrune() = runBlocking {
    withQueue { queue ->
      val edit = queue.enqueueChange(key("museum"), "edit", ActivityChange.Edit(renamed, draft))
      queue.setChangeStatus(edit, ActivityCreationStatus.Confirmed)
    }
    now = now.plus(Duration.ofDays(7))
    withQueue { queue ->
      queue.markServerObserved("owner", queue.observeChanges("owner").first()) { true }
      assertTrue(queue.observeChanges("owner").first().isEmpty())
    }
  }

  @Test
  fun cleanupCallbacksForADepartingOwnerLeaveAllOutcomesIntact() = runBlocking {
    withQueue { queue ->
      val activity = key("museum")
      val refused = queue.enqueue(QueuedActivityCreation(activity, draft, Instant.EPOCH))
      queue.setStatus(activity, ActivityCreationStatus.DraftRejected)
      val edit = queue.enqueueChange(activity, "edit", ActivityChange.Edit(renamed, draft))
      queue.setChangeStatus(edit, ActivityCreationStatus.Confirmed)
      val confirmed = queue.observeChanges("owner").first().single()

      queue.forgetRejected("owner", "trip", setOf("museum")) { false }
      queue.acknowledgeConfirmed("owner", "trip", setOf(ActivityOperationId("edit", false))) {
        false
      }
      queue.markServerObserved("owner", listOf(confirmed)) { false }

      assertEquals(
          refused.copy(status = ActivityCreationStatus.DraftRejected),
          queue.observe("owner").first().single(),
      )
      assertEquals(listOf(confirmed), queue.observeChanges("owner").first())
    }
  }

  @Test
  fun repeatingAConfirmationLeavesWaitingCreationsAndChangesIntact() = runBlocking {
    withQueue { queue ->
      val waiting = queue.enqueue(QueuedActivityCreation(key("museum"), draft, Instant.EPOCH))
      val sent = queue.enqueue(QueuedActivityCreation(key("sent"), draft, Instant.EPOCH))
      queue.setStatus(sent.key, ActivityCreationStatus.Confirmed)
      val edit = queue.enqueueChange(waiting.key, "edit", ActivityChange.Edit(renamed, draft))
      val removal =
          queue.enqueueChange(
              sent.key,
              "remove",
              ActivityChange.Removal("Sent", now),
          )
      queue.setChangeStatus(removal, ActivityCreationStatus.Confirmed)
      queue.markServerObserved("owner", listOf(removal)) { true }

      val operations =
          setOf(
              ActivityOperationId("museum", true),
              ActivityOperationId("sent", true),
              ActivityOperationId("edit", false),
              ActivityOperationId("remove", false),
          )
      repeat(2) { queue.acknowledgeConfirmed("owner", "trip", operations) { true } }
      queue.acknowledgeConfirmed("owner", "trip", emptySet()) { true }

      assertEquals(listOf(waiting), queue.observe("owner").first())
      assertEquals(listOf(edit), queue.observeChanges("owner").first())
    }
  }

  @Test
  fun serverObservationIsIdempotentAndAnOldCallbackCannotAcknowledgeAReplacement() = runBlocking {
    withQueue { queue ->
      val activity = key("museum")
      val operation = ActivityOperationId("edit", false)
      val first = queue.enqueueChange(activity, operation.id, ActivityChange.Edit(renamed, draft))
      queue.setChangeStatus(first, ActivityCreationStatus.Confirmed)
      val confirmed = queue.observeChanges("owner").first().single()
      repeat(2) { queue.markServerObserved("owner", listOf(confirmed)) { true } }
      assertTrue(queue.observeChanges("owner").first().single().serverObserved)

      queue.acknowledgeConfirmed("owner", "trip", setOf(operation)) { true }
      assertTrue(queue.observeChanges("owner").first().isEmpty())
      queue.markServerObserved("owner", listOf(confirmed)) { true }
      val replacement =
          queue.enqueueChange(activity, operation.id, ActivityChange.Edit(draft, renamed))
      queue.setChangeStatus(replacement, ActivityCreationStatus.Confirmed)
      queue.markServerObserved("owner", listOf(confirmed)) { true }

      val saved = queue.observeChanges("owner").first().single()
      assertEquals(
          replacement.copy(status = ActivityCreationStatus.Confirmed, finishedAt = now),
          saved,
      )
    }
  }

  @Test
  fun unreadableChangesAreSkippedAndReplacedBySavingThemAgain() = runBlocking {
    withStore { store ->
      store.edit {
        it[stringPreferencesKey("5:owner~4:tripbroken")] = "{not json"
        it[stringPreferencesKey("5:owner~4:tripold")] = """{"tripId":"trip","status":"Waiting"}"""
      }
      val queue = ActivityCreationQueue(store)
      assertTrue(queue.observeChanges("owner").first().isEmpty())
      assertTrue(queue.observe("owner").first().isEmpty())

      val saved = queue.enqueueChange(key("museum"), "broken", ActivityChange.Edit(renamed, draft))

      assertEquals(listOf(saved), queue.observeChanges("owner").first())
      assertEquals(1L, saved.sequence)
    }
  }

  @Test
  fun accountsWhoseIdsShareAPrefixDoNotSeeEachOthersChanges() = runBlocking {
    withQueue { queue ->
      val user =
          queue.enqueueChange(key("museum", "user"), "edit", ActivityChange.Edit(renamed, draft))
      val longer =
          queue.enqueueChange(key("museum", "user2"), "edit", ActivityChange.Edit(draft, renamed))
      queue.enqueue(QueuedActivityCreation(key("museum", "user2"), draft, Instant.EPOCH))

      assertEquals(listOf(user), queue.observeChanges("user").first())
      assertEquals(listOf(longer), queue.observeChanges("user2").first())
      assertTrue(queue.observe("user").first().isEmpty())
    }
  }

  private fun key(activityId: String, userId: String = "owner") =
      QueuedActivityKey(userId, "trip", activityId)

  private fun sync(queue: ActivityCreationQueue) =
      ActivityCreationSync(queue, { remote }, { user }, SentWorkLog())

  private suspend fun withQueue(test: suspend (ActivityCreationQueue) -> Unit) = withStore {
    test(ActivityCreationQueue(it, Clock.fixed(now, ZoneOffset.UTC)))
  }

  private suspend fun withStore(test: suspend (DataStore<Preferences>) -> Unit) {
    val job = SupervisorJob()
    val store =
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
          folder.root.resolve("changes.preferences_pb")
        }
    try {
      test(store)
    } finally {
      job.cancelAndJoin()
    }
  }
}
