// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.trip

import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.location.LocationRepository
import com.swent.roamigo.model.location.LocationSharingException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EndedTripSharingViewModelTest {

  private val locations = FakeLocationRepository()
  private val viewModel = EndedTripSharingViewModel("trip-id", locations)

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun stopsTheSharingOnceEvenWhenAskedAgain() {
    viewModel.stopSharing()
    viewModel.stopSharing()

    assertEquals(listOf("trip-id"), locations.stopSharingCalls)
    assertFalse(viewModel.stopFailed.value)
  }

  @Test
  fun doesNotStartASecondStopWhileOneIsRunning() {
    val stopping = CompletableDeferred<Unit>()
    val calls = mutableListOf<String>()
    val slowLocations =
        object : LocationRepository by locations {
          override suspend fun stopSharing(tripId: String) {
            calls += tripId
            stopping.await()
          }
        }
    val slowViewModel = EndedTripSharingViewModel("trip-id", slowLocations)

    slowViewModel.stopSharing()
    slowViewModel.stopSharing()
    stopping.complete(Unit)

    assertEquals(listOf("trip-id"), calls)
    assertFalse(slowViewModel.stopFailed.value)
  }

  @Test
  fun reportsAFailedStopAndClearsItOnASuccessfulRetry() {
    locations.stopSharingError = LocationSharingException("offline")
    viewModel.stopSharing()
    assertTrue(viewModel.stopFailed.value)

    locations.stopSharingError = null
    viewModel.stopSharing()

    assertFalse(viewModel.stopFailed.value)
    assertEquals(listOf("trip-id", "trip-id"), locations.stopSharingCalls)
  }
}
