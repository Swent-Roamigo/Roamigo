// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import androidx.work.WorkManager
import com.swent.roamigo.model.photo.PhotoSchedulerWorkManager
import com.swent.roamigo.model.trip.activity.ActivityCreationWork
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Whether each background job that sends a user's offline work is scheduled or running.
 *
 * The two jobs are reported apart because each one only sends its own kind of work: an activity job
 * does not upload a photo, and a photo job does not send an itinerary change.
 *
 * @property activityActive the user's job that replays queued activity creations and changes.
 * @property photoActive the job that uploads the queued photos.
 */
data class SyncWorkState(val activityActive: Boolean, val photoActive: Boolean)

/** Tells whether the background jobs that send a user's offline work are scheduled or running. */
fun interface SyncWorkMonitor {
  /** Emits the state of the sync jobs of [userId], then again on every change. */
  fun state(userId: String): Flow<SyncWorkState>
}

/**
 * [SyncWorkMonitor] that reads WorkManager's state of the unique activity sync work of the user and
 * of the photo upload work.
 *
 * WorkManager is the source rather than a flag set while `ActivityCreationSync.replay` runs because
 * the jobs run when WorkManager decides, possibly in a process with no screen open, and a flag
 * would fall back to "idle" between two attempts of a retry with backoff, or while a removal still
 * waits for its Undo window. A job that is enqueued, blocked or running counts as active; a job
 * that succeeded, failed or was cancelled does not.
 */
internal class WorkManagerSyncWorkMonitor(private val workManager: () -> WorkManager) :
    SyncWorkMonitor {
  override fun state(userId: String): Flow<SyncWorkState> {
    val manager = workManager()
    return combine(
            manager.getWorkInfosForUniqueWorkFlow(ActivityCreationWork.workName(userId)),
            manager.getWorkInfosForUniqueWorkFlow(PhotoSchedulerWorkManager.WORK_NAME),
        ) { activityJobs, photoJobs ->
          SyncWorkState(
              activityActive = activityJobs.any { !it.state.isFinished },
              photoActive = photoJobs.any { !it.state.isFinished },
          )
        }
        .distinctUntilChanged()
  }
}
