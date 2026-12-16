// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import com.swent.roamigo.model.connectivity.FakeConnectivityRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TripSyncStateTest {

  @Test
  fun offlineCarriesTheWaitingCountIncludingZero() {
    assertEquals(TripSyncState.Offline(0), tripSyncState(false, 0, false, workActive = true))
    assertEquals(TripSyncState.Offline(3), tripSyncState(false, 3, false, workActive = false))
  }

  @Test
  fun onlineWithWaitingWorkAndAnActiveJobIsSyncing() {
    assertEquals(TripSyncState.Syncing, tripSyncState(true, 2, false, workActive = true))
    assertEquals(TripSyncState.Syncing, tripSyncState(true, 2, true, workActive = true))
  }

  @Test
  fun onlineWithWaitingWorkBeforeItsJobIsScheduledIsSyncing() {
    assertEquals(TripSyncState.Syncing, tripSyncState(true, 1, false, workActive = false))
  }

  @Test
  fun onlineWithNothingWaitingIsSyncedEvenWhileAnotherTripsJobRuns() {
    assertEquals(TripSyncState.Synced, tripSyncState(true, 0, false, workActive = true))
  }

  @Test
  fun onlineWithAFailedUploadTheJobsGaveUpOnIsNotSentRatherThanSynced() {
    assertEquals(TripSyncState.NotSent(2), tripSyncState(true, 2, true, workActive = false))
  }

  @Test
  fun offlineIgnoresFailedUploads() {
    assertEquals(TripSyncState.Offline(1), tripSyncState(false, 1, true, false))
  }

  @Test
  fun connectivityOnlyRepositoryFollowsTheConnection() = runBlocking {
    val connectivity = FakeConnectivityRepository(isOnlineInitially = false)
    val repository = ConnectivityTripSyncRepository(connectivity)

    assertEquals(TripSyncState.Offline(0), repository.observe("trip").first())
    connectivity.online.value = true
    assertEquals(TripSyncState.Synced, repository.observe("trip").first())
  }

  @Test
  fun aRepositoryWithoutTheQueuesNeverConfirmsAnything() = runBlocking {
    val connectivity = FakeConnectivityRepository(isOnlineInitially = true)
    val repository = ConnectivityTripSyncRepository(connectivity)

    assertEquals(
        emptyList<TripSentWork>(),
        repository.confirmations("trip", repository.observe("trip")).toList(),
    )
  }
}
