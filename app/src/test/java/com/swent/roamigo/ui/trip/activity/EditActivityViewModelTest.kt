// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.TRIP_ID
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.storedActivity
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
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
    assertEquals(EditActivityUiState.Loading, loader.uiState.value)

    advanceUntilIdle()

    assertEquals(EditActivityUiState.Loaded(activity), loader.uiState.value)
  }

  @Test
  fun aMissingActivityOrASuggestionIsNotFound() = runTest {
    val suggestion = storedActivity().copy(uid = "s", activityType = ActivityType.SUGGESTION)
    val repository = FakeActivityRepository(listOf(suggestion))

    listOf("missing", suggestion.uid).forEach { id ->
      val loader = EditActivityViewModel(repository, TRIP_ID, id)
      advanceUntilIdle()
      assertEquals(id, EditActivityUiState.NotFound, loader.uiState.value)
    }
  }

  @Test
  fun aFailedLoadCanBeRetried() = runTest {
    val activity = storedActivity()
    val delegate = FakeActivityRepository(listOf(activity))
    var failures = 1
    val repository =
        object : ActivityRepository by delegate {
          override fun observeActivities(tripId: String): Flow<List<Activity>> =
              if (failures-- > 0) flow { throw IOException("offline") }
              else delegate.observeActivities(tripId)
        }
    val loader = EditActivityViewModel(repository, TRIP_ID, activity.uid)
    advanceUntilIdle()
    assertEquals(EditActivityUiState.Failed, loader.uiState.value)

    loader.load()
    assertEquals(EditActivityUiState.Loading, loader.uiState.value)
    advanceUntilIdle()

    assertEquals(EditActivityUiState.Loaded(activity), loader.uiState.value)
    loader.load()
    assertEquals(EditActivityUiState.Loaded(activity), loader.uiState.value)
  }
}
