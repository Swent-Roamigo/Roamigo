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
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

internal class ActivityCreationSync(
    private val queue: ActivityCreationQueue,
    private val remote: (String) -> ActivityRepository,
    private val currentUserId: () -> String?,
) {
  /** Returns whether another attempt is needed. Durable rows keep their original identity. */
  suspend fun replay(userId: String): Boolean {
    if (currentUserId() != userId) return false
    var needsRetry = false
    for (entry in queue.observe(userId).first()) {
      if (entry.status != ActivityCreationStatus.Waiting) continue
      if (currentUserId() != userId) return false
      val status =
          try {
            replayCreation(entry)
          } catch (_: ActivityCreationException.NotAuthenticated) {
            return false
          } catch (_: ActivityCreationException.Network) {
            needsRetry = true
            continue
          }
      if (currentUserId() != userId) return false
      queue.setStatus(entry.key, status)
    }
    return needsRetry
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
}

internal class ActivityCreationWork(private val manager: () -> WorkManager) {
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

  suspend fun cancel(userId: String) {
    manager().cancelUniqueWork(workName(userId)).await()
  }

  private fun workName(userId: String): String = "offline-activity-creation-$userId"
}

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
