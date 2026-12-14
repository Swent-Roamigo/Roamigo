// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.swent.roamigo.model.photo.PhotoSchedulerWorkManager
import com.swent.roamigo.model.trip.activity.ActivityCreationWork
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Runs against WorkManager's in-memory test instance: jobs are only enqueued and cancelled, never
 * run, so no sync and no network call happens.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkManagerSyncWorkMonitorTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private lateinit var workManager: WorkManager
  private lateinit var monitor: WorkManagerSyncWorkMonitor

  @Before
  fun setUp() {
    WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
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

  private suspend fun awaitActive(userId: String, expected: Boolean) {
    withTimeout(5_000) { monitor.isActive(userId).first { it == expected } }
  }
}
