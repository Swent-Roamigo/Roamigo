// AI assistance was used for implementation support.
package com.swent.roamigo.ui.friends

import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.friends.FriendRepositoryException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalCoroutinesApi::class)
class PendingFriendRequestsViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val firstAccount = AuthenticatedUser("first", "First", null, null)
  private val otherAccount = AuthenticatedUser("other", "Other", null, null)
  private val auth = FakeAuthRepository(firstAccount, initiallySignedIn = true)
  private val requests = FakeFriendRepository.Store()
  private val friends = FakeFriendRepository(firstAccount.uid, requests)
  private val sender = FakeFriendRepository("sender", requests)
  private lateinit var model: PendingFriendRequestsViewModel

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After
  fun tearDown() {
    if (::model.isInitialized) model.viewModelScope.cancel()
    Dispatchers.resetMain()
  }

  @Test
  fun dotFollowsTheNewAccountAndIgnoresRequestsForThePreviousOne() =
      runTest(dispatcher) {
        sender.sendFriendRequest(firstAccount.uid)
        val dot = observeDot()
        runCurrent()
        assertTrue(dot.value)

        switchToOtherAccount()
        runCurrent()
        assertFalse(dot.value)

        sender.sendFriendRequest(otherAccount.uid)
        runCurrent()
        assertTrue(dot.value)
      }

  @Test
  fun signOutClearsTheDotAndStopsObservingRequests() =
      runTest(dispatcher) {
        sender.sendFriendRequest(firstAccount.uid)
        val dot = observeDot()
        runCurrent()
        assertTrue(dot.value)

        auth.signOut()
        runCurrent()

        assertFalse(dot.value)
        assertEquals(0, friends.activeObservers)
      }

  @Test
  fun requestFailureHidesTheDotAndASecondAccountCanObserveAgain() =
      runTest(dispatcher) {
        sender.sendFriendRequest(firstAccount.uid)
        val dot = observeDot()
        runCurrent()
        assertTrue(dot.value)

        friends.failure = FriendRepositoryException.Network()
        runCurrent()
        assertFalse(dot.value)

        friends.failure = null
        switchToOtherAccount()
        sender.sendFriendRequest(otherAccount.uid)
        runCurrent()
        assertTrue(dot.value)
      }

  @Test
  fun authObserverFailureHidesTheDotAndStopsObservingRequests() =
      runTest(dispatcher) {
        sender.sendFriendRequest(firstAccount.uid)
        val failObservation = CompletableDeferred<Unit>()
        val failingAuth =
            object : AuthRepository by auth {
              override fun observeCurrentUser(): Flow<AuthenticatedUser?> = flow {
                emit(firstAccount)
                failObservation.await()
                error("Auth observer unavailable")
              }
            }
        val dot = observeDot(failingAuth)
        runCurrent()
        assertTrue(dot.value)

        failObservation.complete(Unit)
        runCurrent()

        assertFalse(dot.value)
        assertEquals(0, friends.activeObservers)
      }

  private fun TestScope.observeDot(authRepository: AuthRepository = auth): StateFlow<Boolean> {
    model = PendingFriendRequestsViewModel(authRepository, friends)
    return model.hasPending.also { dot -> backgroundScope.launch { dot.collect() } }
  }

  private fun switchToOtherAccount() {
    friends.currentUserId = otherAccount.uid
    auth.setCurrentAccount(otherAccount)
  }
}
