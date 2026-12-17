// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.swent.roamigo.model.sync.SentWorkLog
import java.time.Clock
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

/**
 * Sends the activity creations and changes that were saved offline, in order, once the server can
 * be reached.
 *
 * @param sent counts each creation and change the server confirmed, for the trip screen.
 */
internal class ActivityCreationSync(
    private val queue: ActivityCreationQueue,
    private val remote: (String) -> ActivityRepository,
    private val currentUserId: () -> String?,
    private val sent: SentWorkLog,
    private val clock: Clock = Clock.systemUTC(),
) {
  /** Returns whether another attempt is needed. Durable rows keep their original identity. */
  suspend fun replay(userId: String): Boolean {
    if (!stillOwnedBy(userId)) return false
    // Activities with an earlier change still waiting, so their later changes keep their order.
    val blocked = mutableSetOf<QueuedActivityKey>()
    val creationsNeedRetry = replayCreations(userId, blocked) ?: return false
    val changesNeedRetry = replayChanges(userId, blocked) ?: return false
    return creationsNeedRetry || changesNeedRetry
  }

  /**
   * Returns whether a creation needs another attempt, or `null` when the pass must stop because
   * [userId] is no longer signed in.
   */
  private suspend fun replayCreations(
      userId: String,
      blocked: MutableSet<QueuedActivityKey>,
  ): Boolean? {
    var needsRetry = false
    for (entry in queue.observe(userId).first()) {
      if (entry.status != ActivityCreationStatus.Waiting) continue
      if (!stillOwnedBy(userId)) return null
      val status =
          try {
            replayCreation(entry)
          } catch (_: ActivityCreationException.NotAuthenticated) {
            return null
          } catch (_: ActivityCreationException.Network) {
            needsRetry = true
            blocked += entry.key
            continue
          }
      if (!stillOwnedBy(userId)) return null
      // A creation's operation ID is its activity ID.
      recordIfConfirmed(entry.key, entry.key.activityId, status, isCreation = true)
      queue.setStatus(entry.key, status)
    }
    return needsRetry
  }

  /**
   * Returns whether a change needs another attempt, or `null` when the pass must stop because
   * [userId] is no longer signed in.
   */
  private suspend fun replayChanges(
      userId: String,
      blocked: MutableSet<QueuedActivityKey>,
  ): Boolean? {
    var needsRetry = false
    for (entry in queue.observeChanges(userId).first()) {
      if (entry.status != ActivityCreationStatus.Waiting || entry.key in blocked) continue
      val retry = replayChange(userId, entry) ?: return null
      if (retry) {
        needsRetry = true
        blocked += entry.key
      }
    }
    return needsRetry
  }

  /** Returns whether [entry] needs another attempt, or `null` when the pass must stop. */
  private suspend fun replayChange(userId: String, entry: QueuedActivityChange): Boolean? {
    if (!stillOwnedBy(userId)) return null
    val change = entry.change
    // A removal is never sent while the user can still undo it.
    if (change is ActivityChange.Removal && clock.instant() < change.deadline) return true
    // The list was read before: the removal may have been undone since.
    if (change is ActivityChange.Removal && !queue.isStillWaiting(entry)) return false
    val status =
        try {
          send(userId, entry)
          ActivityCreationStatus.Confirmed
        } catch (_: ActivityChangeException.NotAuthenticated) {
          return null
        } catch (_: ActivityChangeException.Unknown) {
          if (!stillOwnedBy(userId)) return null
          return queue.countChangeFailure(entry, MAX_CHANGE_FAILURES)
        } catch (failure: ActivityChangeException) {
          failure.rejection() ?: return true
        }
    if (!stillOwnedBy(userId)) return null
    recordIfConfirmed(entry.key, entry.operationId, status)
    queue.setChangeStatus(entry, status)
    return false
  }

  private fun stillOwnedBy(userId: String): Boolean = currentUserId() == userId

  // Recorded before the status is saved, so the trip never shows as synced without its count.
  private fun recordIfConfirmed(
      key: QueuedActivityKey,
      operationId: String,
      status: ActivityCreationStatus,
      isCreation: Boolean = false,
  ) {
    if (status == ActivityCreationStatus.Confirmed)
        sent.recordActivityChange(key.userId, key.tripId, operationId, isCreation)
  }

  private suspend fun replayCreation(entry: QueuedActivityCreation): ActivityCreationStatus =
      try {
        val key = entry.key
        remote(key.userId).createActivity(key.tripId, key.activityId, entry.draft)
        ActivityCreationStatus.Confirmed
      } catch (_: ActivityCreationException.PermissionDenied) {
        ActivityCreationStatus.AccessRejected
      } catch (_: ActivityCreationException.Validation) {
        ActivityCreationStatus.DraftRejected
      } catch (_: ActivityCreationException.TypeConflict) {
        ActivityCreationStatus.Conflict
      } catch (_: ActivityCreationException.PairConflict) {
        ActivityCreationStatus.Conflict
      } catch (_: ActivityCreationException.Unknown) {
        ActivityCreationStatus.ReplayFailed
      }

  private suspend fun send(userId: String, entry: QueuedActivityChange) {
    val (_, tripId, activityId) = entry.key
    when (val change = entry.change) {
      is ActivityChange.Edit ->
          remote(userId)
              .updateActivity(tripId, activityId, change.draft, change.original, entry.operationId)
      is ActivityChange.Removal -> remote(userId).deleteActivity(tripId, activityId)
    }
  }
}

/** The final status of a change the server rejected, or `null` when a retry may succeed. */
internal fun ActivityChangeException.rejection(): ActivityCreationStatus? =
    when (this) {
      is ActivityChangeException.PermissionDenied -> ActivityCreationStatus.AccessRejected
      is ActivityChangeException.Validation -> ActivityCreationStatus.DraftRejected
      is ActivityChangeException.NotFound -> ActivityCreationStatus.NotFound
      is ActivityChangeException.NotAccepted -> ActivityCreationStatus.Conflict
      is ActivityChangeException.NotAuthenticated,
      is ActivityChangeException.Network,
      is ActivityChangeException.Unknown -> null
    }

/** Schedules and cancels the background run of [ActivityCreationSync] for one account. */
internal class ActivityCreationWork(private val manager: () -> WorkManager) {
  /**
   * Runs the sync for [userId] as unique work. It starts once the network is available and a run in
   * progress is followed by another, so writes saved meanwhile are not missed.
   */
  suspend fun schedule(userId: String) {
    val request =
        OneTimeWorkRequestBuilder<ActivityCreationWorker>()
            .setInputData(workDataOf(OWNER to userId))
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
    // Preserve work already in progress and pick up writes enqueued during its current pass.
    manager()
        .enqueueUniqueWork(workName(userId), ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        .await()
  }

  /** Cancels the sync work of [userId], for example on sign-out. */
  suspend fun cancel(userId: String) {
    manager().cancelUniqueWork(workName(userId)).await()
  }

  companion object {
    /** The name of the unique sync work of [userId]. */
    fun workName(userId: String): String = "offline-activity-creation-$userId"
  }
}

/**
 * The WorkManager job that replays one account's queue and asks for another run while something is
 * still waiting.
 */
internal class ActivityCreationWorker(
    context: Context,
    parameters: WorkerParameters,
    private val sync: ActivityCreationSync,
) : CoroutineWorker(context, parameters) {
  override suspend fun doWork(): Result {
    val userId = inputData.getString(OWNER) ?: return Result.failure()
    return if (sync.replay(userId)) Result.retry() else Result.success()
  }
}

/** Gives [ActivityCreationWorker] its sync, which WorkManager cannot create by itself. */
internal class ActivityCreationWorkerFactory(private val sync: () -> ActivityCreationSync) :
    WorkerFactory() {
  override fun createWorker(
      appContext: Context,
      workerClassName: String,
      workerParameters: WorkerParameters,
  ): ActivityCreationWorker? =
      if (workerClassName == ActivityCreationWorker::class.java.name) {
        ActivityCreationWorker(appContext, workerParameters, sync())
      } else null
}

private const val OWNER = "owner"

/**
 * Unknown failures include transient server errors, such as an aborted transaction, so a change is
 * retried a few times. A change that keeps failing would otherwise hold back the later changes of
 * its activity for good.
 */
internal const val MAX_CHANGE_FAILURES = 5
