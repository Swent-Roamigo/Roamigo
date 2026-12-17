// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip

import androidx.lifecycle.ViewModelStore
import com.swent.roamigo.model.sync.FakeTripSyncRepository
import com.swent.roamigo.model.sync.TripSentWork
import com.swent.roamigo.model.sync.TripSyncRepository
import com.swent.roamigo.model.sync.TripSyncState
import com.swent.roamigo.model.sync.sentEdits
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TripSyncViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val store = ViewModelStore()

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  private fun create(repository: TripSyncRepository) =
      TripSyncViewModel("trip", repository).also { store.put("sync", it) }

  @Test
  fun theStateAndTheConfirmationComeFromOneObservation() =
      runTest(dispatcher) {
        val source = MutableSharedFlow<TripSyncState>(extraBufferCapacity = 8)
        val observed = mutableListOf<String>()
        val repository =
            object : TripSyncRepository {
              override fun observe(tripId: String): Flow<TripSyncState> {
                observed += tripId
                return source
              }

              override fun confirmations(
                  tripId: String,
                  states: Flow<TripSyncState>,
              ): Flow<TripSentWork> =
                  states.filter { it is TripSyncState.Offline }.map { TripSentWork(photos = 1) }
            }
        val model = create(repository)
        runCurrent()
        assertNull(model.syncState.value)

        // An offline period too short for the header still reaches the confirmation.
        source.tryEmit(TripSyncState.Offline(1))
        source.tryEmit(TripSyncState.Synced)
        runCurrent()

        assertEquals(TripSyncState.Synced, model.syncState.value)
        assertEquals(TripSentWork(photos = 1), model.confirmation.value)
        assertEquals(listOf("trip"), observed)
        assertEquals(1, source.subscriptionCount.value)
      }

  @Test
  fun confirmationsNotShownYetAddUpUntilTheUserIsTold() =
      runTest(dispatcher) {
        val repository = FakeTripSyncRepository()
        val model = create(repository)
        runCurrent()
        assertNull(model.confirmation.value)

        repository.sent.tryEmit(TripSentWork(photos = 1))
        runCurrent()
        repository.sent.tryEmit(sentEdits("one", "two"))
        runCurrent()
        assertEquals(sentEdits("one", "two", photos = 1), model.confirmation.value)

        // The first one was told, but not what was added to it since.
        model.onConfirmationShown(TripSentWork(photos = 1))
        assertEquals(sentEdits("one", "two", photos = 1), model.confirmation.value)

        model.onConfirmationShown(sentEdits("one", "two", photos = 1))
        assertNull(model.confirmation.value)

        repository.sent.tryEmit(TripSentWork(photos = 3))
        runCurrent()
        assertEquals(TripSentWork(photos = 3), model.confirmation.value)
      }

  @Test
  fun aClearedModelStopsFollowingTheTrip() =
      runTest(dispatcher) {
        val repository = FakeTripSyncRepository()
        create(repository)
        runCurrent()
        assertEquals(1, repository.state.subscriptionCount.value)
        assertEquals(1, repository.sent.subscriptionCount.value)

        store.clear()
        runCurrent()

        assertEquals(0, repository.state.subscriptionCount.value)
        assertEquals(0, repository.sent.subscriptionCount.value)
      }

  @Test
  fun aFailedAcknowledgementDoesNotReplayTheSnackbarOrBlockTheNextOne() =
      runTest(dispatcher) {
        val fake = FakeTripSyncRepository()
        val first = sentEdits("first")
        val next = sentEdits("next")
        val repository =
            object : TripSyncRepository by fake {
              override suspend fun acknowledgeConfirmation(tripId: String, shown: TripSentWork) {
                if (shown == first) throw IOException("Could not write the queue")
                fake.acknowledgeConfirmation(tripId, shown)
              }
            }
        val model = create(repository)
        runCurrent()
        fake.sent.emit(first)
        runCurrent()
        assertEquals(first, model.confirmation.value)

        model.onConfirmationShown(first)
        runCurrent()
        assertNull(model.confirmation.value)

        fake.sent.emit(next)
        runCurrent()
        assertEquals(next, model.confirmation.value)
        model.onConfirmationShown(next)
        runCurrent()
        assertEquals(listOf("trip" to next), fake.acknowledged)
      }
}
