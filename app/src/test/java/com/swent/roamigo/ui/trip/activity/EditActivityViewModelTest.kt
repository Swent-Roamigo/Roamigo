// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.TRIP_ID
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.place
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.storedActivity
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.storedStart
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditActivityViewModelTest {
  private val dispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun loadsTheAcceptedActivity() = runTest {
    val activity = storedActivity()
    val loader =
        EditActivityViewModel(FakeActivityRepository(listOf(activity)), TRIP_ID, activity.uid)
    assertEquals(EditActivityUnavailable.Loading, loader.uiState.value)

    advanceUntilIdle()

    assertEquals(EditActivityUiState.Loaded(activity), loader.uiState.value)
  }

  @Test
  fun anActivityTheRepositoryDoesNotReturnIsNotFound() = runTest {
    val loader = EditActivityViewModel(FakeActivityRepository(), TRIP_ID, "missing")
    advanceUntilIdle()

    assertEquals(EditActivityUnavailable.NotFound, loader.uiState.value)
  }

  @Test
  fun aFailedReadCanBeRetriedOnceAndIsNotReadAgainOnceLoaded() = runTest {
    val activity = storedActivity()
    val repository = ControlledReads(FakeActivityRepository(listOf(activity)), failures = 1)
    val loader = EditActivityViewModel(repository, TRIP_ID, activity.uid)
    advanceUntilIdle()
    assertEquals(EditActivityUnavailable.Failed, loader.uiState.value)

    loader.load()
    assertEquals(EditActivityUnavailable.Loading, loader.uiState.value)
    advanceUntilIdle()
    assertEquals(EditActivityUiState.Loaded(activity), loader.uiState.value)

    loader.load()
    advanceUntilIdle()
    assertEquals(2, repository.reads)
  }

  @Test
  fun aRetryWhileReadingStartsNoSecondRead() = runTest {
    val activity = storedActivity()
    val gate = CompletableDeferred<Unit>()
    val repository = ControlledReads(FakeActivityRepository(listOf(activity)), gate = gate)
    val loader = EditActivityViewModel(repository, TRIP_ID, activity.uid)
    runCurrent()

    loader.load()
    gate.complete(Unit)
    advanceUntilIdle()

    assertEquals(1, repository.reads)
    assertEquals(EditActivityUiState.Loaded(activity), loader.uiState.value)
  }

  @Test
  fun anInvalidIdIsACallerBugInsteadOfAFailureToRetry() {
    assertThrows(IllegalArgumentException::class.java) {
      runTest {
        EditActivityViewModel(FakeActivityRepository(), TRIP_ID, "a/b")
        advanceUntilIdle()
      }
    }
  }

  @Test
  fun aChangeAfterLoadingDoesNotReplaceTheLoadedActivity() = runTest {
    val activity = storedActivity()
    val repository = FakeActivityRepository(listOf(activity))
    val loader = EditActivityViewModel(repository, TRIP_ID, activity.uid)
    advanceUntilIdle()

    repository.updateActivity(
        TRIP_ID,
        activity.uid,
        ActivityDraft("Changed", null, place, storedStart, null),
    )
    advanceUntilIdle()

    assertEquals(EditActivityUiState.Loaded(activity), loader.uiState.value)
  }

  /** Counts reads, fails the first [failures] ones, and holds each read until [gate] completes. */
  private class ControlledReads(
      private val delegate: ActivityRepository,
      private var failures: Int = 0,
      private val gate: CompletableDeferred<Unit>? = null,
  ) : ActivityRepository by delegate {
    var reads = 0

    override suspend fun getAcceptedActivity(tripId: String, activityId: String): Activity? {
      reads++
      gate?.await()
      if (failures-- > 0) throw IOException("offline")
      return delegate.getAcceptedActivity(tripId, activityId)
    }
  }
}
