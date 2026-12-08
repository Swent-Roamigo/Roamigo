// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.itinerary

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.trip.activity.ActivityChangeException
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import java.time.Instant
import kotlin.coroutines.Continuation
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityRemovalViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val repository = FakeActivityRepository()
  private val lunch = PendingActivityRemoval("trip-1", "lunch", "Lunch")

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private suspend fun addLunch() {
    repository.createActivity(
        "trip-1",
        "lunch",
        ActivityDraft(
            "Lunch",
            null,
            TripLocation(38.7, -9.1, "Market"),
            Instant.ofEpochSecond(1_900_000_000),
            null,
        ),
    )
  }

  private suspend fun storedIds() = repository.observeActivities("trip-1").first().map { it.uid }

  @Test
  fun aRemovalIsHiddenAtOnceAndStoredOnlyAfterTheUndoWindow() = runTest {
    addLunch()
    val removals = ActivityRemovalViewModel(repository)

    removals.remove(lunch, undoWindowMillis = 1_000)
    assertEquals(setOf("lunch"), removals.uiState.value.hiddenActivityIds("trip-1"))
    assertTrue(removals.uiState.value.hiddenActivityIds("trip-2").isEmpty())
    advanceTimeBy(999)
    runCurrent()
    assertEquals(listOf("lunch"), storedIds())

    advanceTimeBy(1)
    runCurrent()

    assertTrue(storedIds().isEmpty())
    assertTrue(removals.uiState.value.pending.isEmpty())
    // Still hidden, so the plan doesn't show it again before its live update arrives.
    assertEquals(setOf("lunch"), removals.uiState.value.hiddenActivityIds("trip-1"))
  }

  @Test
  fun eachTripsPlanIsGivenItsHiddenActivitiesAsSoonAsARemovalStarts() = runTest {
    val removals = ActivityRemovalViewModel(repository)

    removals.remove(lunch)

    assertEquals(setOf("lunch"), removals.hiddenActivityIds("trip-1").first())
    assertTrue(removals.hiddenActivityIds("trip-2").first().isEmpty())
  }

  @Test
  fun undoBeforeTheWindowEndsKeepsTheActivity() = runTest {
    addLunch()
    val removals = ActivityRemovalViewModel(repository)
    removals.remove(lunch)

    removals.undo(lunch)
    advanceUntilIdle()

    assertEquals(listOf("lunch"), storedIds())
    assertEquals(ActivityRemovalUiState(), removals.uiState.value)
  }

  @Test
  fun aPendingRemovalCannotSurviveAnAccountChange() = runTest {
    addLunch()
    val auth =
        FakeAuthRepository(
            AuthenticatedUser("first", "First", null, null),
            initiallySignedIn = true,
        )
    val removals = ActivityRemovalViewModel(repository, auth)
    runCurrent()
    removals.remove(lunch)
    assertEquals(setOf("lunch"), removals.uiState.value.hiddenActivityIds("trip-1"))

    auth.setCurrentAccount(AuthenticatedUser("second", "Second", null, null))
    advanceUntilIdle()

    assertEquals("second", removals.accountId.value)
    assertEquals(ActivityRemovalUiState(), removals.uiState.value)
    assertEquals(listOf("lunch"), storedIds())
    removals.viewModelScope.cancel()
  }

  @Test
  fun aPendingRemovalCannotBeUndoneOrSentOnceTheAccountHasSignedOut() = runTest {
    addLunch()
    val first = AuthenticatedUser("first", "First", null, null)
    val auth = FakeAuthRepository(first, initiallySignedIn = true)
    val reported = MutableStateFlow<AuthenticatedUser?>(first)
    val delayedAuth =
        object : AuthRepository by auth {
          override fun observeCurrentUser() = reported
        }
    val owner =
        object : ViewModelStoreOwner {
          override val viewModelStore = ViewModelStore()
        }
    val removals =
        ViewModelProvider.create(
                owner,
                ActivityRemovalViewModel.factory(repository, delayedAuth),
            )[ActivityRemovalViewModel::class]

    try {
      runCurrent()
      removals.remove(lunch, undoWindowMillis = 1_000)
      auth.signOut()
      removals.undo(lunch)
      removals.remove(PendingActivityRemoval("trip-1", "dinner", "Dinner"))
      assertEquals(listOf(lunch), removals.uiState.value.pending)

      advanceTimeBy(1_000)
      runCurrent()
      assertEquals(listOf("lunch"), storedIds())
      assertTrue(removals.uiState.value.storing.isEmpty())

      reported.value = null
      runCurrent()
      assertEquals(ActivityRemovalUiState(), removals.uiState.value)
    } finally {
      owner.viewModelStore.clear()
    }
  }

  @Test
  fun obsoleteWriteSuccessAndFailureCannotChangeTheNextAccountsRemovals() = runTest {
    val first = AuthenticatedUser("first", "First", null, null)
    val second = AuthenticatedUser("second", "Second", null, null)
    for (result in
        listOf(Result.success(Unit), Result.failure(IllegalStateException("write failed")))) {
      for (observerDeliversBeforeCompletion in listOf(false, true)) {
        val auth = FakeAuthRepository(first, initiallySignedIn = true)
        val reported = MutableStateFlow<AuthenticatedUser?>(first)
        val delayedAuth =
            object : AuthRepository by auth {
              override fun observeCurrentUser() = reported
            }
        lateinit var write: Continuation<Unit>
        val suspended =
            object : ActivityRepository by repository {
              override suspend fun deleteActivity(tripId: String, activityId: String) {
                suspendCoroutine { write = it }
              }
            }
        val removals = ActivityRemovalViewModel(suspended, delayedAuth)
        try {
          runCurrent()
          removals.remove(lunch, undoWindowMillis = 0)
          runCurrent()
          assertEquals(listOf(lunch), removals.uiState.value.storing)

          auth.setCurrentAccount(second)
          if (observerDeliversBeforeCompletion) {
            reported.value = second
            runCurrent()
            assertEquals(ActivityRemovalUiState(), removals.uiState.value)
            removals.remove(lunch)
          }

          write.resumeWith(result)
          runCurrent()
          assertTrue(removals.uiState.value.removed.isEmpty())
          assertNull(removals.uiState.value.failedRemoval)
          if (observerDeliversBeforeCompletion) {
            assertEquals(listOf(lunch), removals.uiState.value.pending)
            removals.undo(lunch)
            assertEquals(ActivityRemovalUiState(), removals.uiState.value)
          } else {
            reported.value = second
            runCurrent()
            assertEquals(ActivityRemovalUiState(), removals.uiState.value)
          }
        } finally {
          removals.viewModelScope.cancel()
        }
      }
    }
  }

  @Test
  fun removingTheSameActivityTwiceStartsOneWindow() = runTest {
    addLunch()
    var deletions = 0
    val counting =
        object : ActivityRepository by repository {
          override suspend fun deleteActivity(tripId: String, activityId: String) {
            deletions++
            repository.deleteActivity(tripId, activityId)
          }
        }
    val removals = ActivityRemovalViewModel(counting)

    removals.remove(lunch)
    removals.remove(lunch)
    advanceUntilIdle()

    assertEquals(1, deletions)
    assertEquals(listOf(lunch), removals.uiState.value.removed)
  }

  @Test
  fun aFailedRemovalShowsTheActivityAgainAndIsReportedOnce() = runTest {
    val removals =
        ActivityRemovalViewModel(
            FakeActivityRepository(failure = ActivityChangeException.Network())
        )

    removals.remove(lunch)
    advanceUntilIdle()

    assertTrue(removals.uiState.value.hiddenActivityIds("trip-1").isEmpty())
    assertEquals(RemovalMessage.Failed(lunch), removals.uiState.value.messageFor("trip-1"))

    removals.consumeFailure(lunch)

    assertNull(removals.uiState.value.messageFor("trip-1"))
  }

  @Test
  fun consumingAnotherRemovalsFailureKeepsThisOne() = runTest {
    val removals =
        ActivityRemovalViewModel(
            FakeActivityRepository(failure = ActivityChangeException.Network())
        )
    removals.remove(lunch)
    advanceUntilIdle()

    removals.consumeFailure(lunch.copy(tripId = "trip-2"))

    assertEquals(lunch, removals.uiState.value.failedRemoval)
  }

  @Test
  fun undoAfterTheWindowChangesNothing() = runTest {
    addLunch()
    val removals = ActivityRemovalViewModel(repository)
    removals.remove(lunch)
    advanceUntilIdle()
    val stored = removals.uiState.value

    removals.undo(lunch)

    assertEquals(stored, removals.uiState.value)
    assertTrue(storedIds().isEmpty())
  }

  @Test
  fun cancellingWhileRemovingIsNotReportedAsAFailure() = runTest {
    val gate = CompletableDeferred<Unit>()
    val slow =
        object : ActivityRepository by repository {
          override suspend fun deleteActivity(tripId: String, activityId: String) = gate.await()
        }
    val removals = ActivityRemovalViewModel(slow)
    removals.remove(lunch, undoWindowMillis = 0)
    runCurrent()

    removals.viewModelScope.cancel()
    runCurrent()

    assertNull(removals.uiState.value.failedRemoval)
    assertEquals(listOf(lunch), removals.uiState.value.storing)
  }

  @Test
  fun undoWhileTheRemovalIsStoredNoLongerOffersToStopIt() = runTest {
    addLunch()
    val gate = CompletableDeferred<Unit>()
    val slow =
        object : ActivityRepository by repository {
          override suspend fun deleteActivity(tripId: String, activityId: String) {
            gate.await()
            repository.deleteActivity(tripId, activityId)
          }
        }
    val removals = ActivityRemovalViewModel(slow)
    removals.remove(lunch, undoWindowMillis = 0)
    runCurrent()
    // The window ended: the plan keeps hiding the activity but no longer offers Undo.
    assertNull(removals.uiState.value.messageFor("trip-1"))
    assertEquals(setOf("lunch"), removals.uiState.value.hiddenActivityIds("trip-1"))

    removals.undo(lunch)
    gate.complete(Unit)
    runCurrent()

    assertTrue(storedIds().isEmpty())
    assertEquals(ActivityRemovalUiState(removed = listOf(lunch)), removals.uiState.value)
  }

  @Test
  fun eachPlanIsToldItsLatestUndoableRemovalFirstThenItsFailure() {
    val dinner = lunch.copy(activityId = "dinner", name = "Dinner")
    val otherTrip = lunch.copy(tripId = "trip-2")

    assertNull(ActivityRemovalUiState().messageFor("trip-1"))
    assertEquals(
        RemovalMessage.Undoable(dinner),
        ActivityRemovalUiState(pending = listOf(lunch, dinner, otherTrip)).messageFor("trip-1"),
    )
    // A short Undo window must not wait behind a failure's snackbar.
    assertEquals(
        RemovalMessage.Undoable(dinner),
        ActivityRemovalUiState(pending = listOf(dinner), failedRemoval = lunch)
            .messageFor("trip-1"),
    )
    assertEquals(
        RemovalMessage.Failed(lunch),
        ActivityRemovalUiState(pending = listOf(otherTrip), failedRemoval = lunch)
            .messageFor("trip-1"),
    )
    // Another trip's failure waits for that trip's plan.
    assertNull(ActivityRemovalUiState(failedRemoval = otherTrip).messageFor("trip-1"))
  }
}
