// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.swent.roamigo.model.photo.PhotoSchedulerWorkManager
import com.swent.roamigo.model.trip.activity.ActivityCreationWork
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Runs against WorkManager's in-memory test instance: the real sync jobs wait for a network that
 * never comes and are only enqueued and cancelled, so no sync and no network call happens. Only
 * [FinishingWorker], which does nothing, is run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkManagerSyncWorkMonitorTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private lateinit var workManager: WorkManager
  private lateinit var monitor: WorkManagerSyncWorkMonitor

  @Before
  fun setUp() {
    WorkManagerTestInitHelper.initializeTestWorkManager(
        context,
        Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
    )
    workManager = WorkManager.getInstance(context)
    monitor = WorkManagerSyncWorkMonitor { workManager }
  }

  @Test fun nothingScheduledIsIdle() = runBlocking { awaitActive("owner", false) }

  @Test
  fun theUsersActivitySyncIsActiveUntilItIsCancelled() = runBlocking {
    val activityWork = ActivityCreationWork { workManager }
    activityWork.schedule("owner")
    awaitActive("owner", true)

    activityWork.cancel("owner")
    awaitActive("owner", false)
  }

  @Test
  fun anotherAccountsActivitySyncDoesNotCount() = runBlocking {
    ActivityCreationWork { workManager }.schedule("guest")

    awaitActive("guest", true)
    awaitActive("owner", false)
  }

  @Test
  fun thePhotoUploadIsActiveUntilItIsCancelled() = runBlocking {
    PhotoSchedulerWorkManager { workManager }.schedule()
    awaitActive("owner", true)

    workManager.cancelUniqueWork(PhotoSchedulerWorkManager.WORK_NAME)
    awaitActive("owner", false)
  }

  @Test
  fun aJobThatFinishedWithoutBeingCancelledIsIdle() = runBlocking {
    // A photo job that gave up after its last attempt ends as SUCCEEDED, not CANCELLED.
    val request = OneTimeWorkRequestBuilder<FinishingWorker>().build()
    workManager
        .enqueueUniqueWork(
            ActivityCreationWork.workName("owner"),
            ExistingWorkPolicy.REPLACE,
            request,
        )
        .result
        .get()

    awaitActive("owner", false)
    assertEquals(WorkInfo.State.SUCCEEDED, workManager.getWorkInfoById(request.id).get()?.state)
  }

  private suspend fun awaitActive(userId: String, expected: Boolean) {
    withTimeout(5_000) { monitor.isActive(userId).first { it == expected } }
  }
}

/** Ends at once, as a sync job does once it has nothing left or has given up. */
class FinishingWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
  override fun doWork(): Result = Result.success()
}
