// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import com.swent.roamigo.model.connectivity.FakeConnectivityRepository
import kotlinx.coroutines.flow.first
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
    assertEquals(TripSyncState.Syncing(), tripSyncState(true, 2, false, workActive = true))
  }

  @Test
  fun onlineWithNothingWaitingIsSyncedEvenWhileAnotherTripsJobRuns() {
    assertEquals(TripSyncState.Synced(), tripSyncState(true, 0, false, workActive = true))
  }

  @Test
  fun onlineWithWorkTheJobsGaveUpOnIsSyncedWithAFailure() {
    assertEquals(TripSyncState.Synced(true), tripSyncState(true, 1, true, workActive = false))
  }

  @Test
  fun failureIsKeptWhileOfflineAndSyncing() {
    assertEquals(TripSyncState.Offline(1, true), tripSyncState(false, 1, true, false))
    assertEquals(TripSyncState.Syncing(true), tripSyncState(true, 1, true, true))
  }

  @Test
  fun connectivityOnlyRepositoryFollowsTheConnection() = runBlocking {
    val connectivity = FakeConnectivityRepository(isOnlineInitially = false)
    val repository = ConnectivityTripSyncRepository(connectivity)

    assertEquals(TripSyncState.Offline(0), repository.observe("trip").first())
    connectivity.online.value = true
    assertEquals(TripSyncState.Synced(), repository.observe("trip").first())
  }
}
