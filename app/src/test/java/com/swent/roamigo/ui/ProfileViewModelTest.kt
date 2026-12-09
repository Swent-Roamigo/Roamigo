// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui

import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.location.LocationSharingException
import com.swent.roamigo.model.notification.FakeNotificationRepository
import com.swent.roamigo.model.notification.NotificationEvent
import com.swent.roamigo.model.notification.NotificationRepository
import com.swent.roamigo.ui.notifications.notificationFixture
import com.swent.roamigo.ui.profile.ProfileViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val models = mutableListOf<ProfileViewModel>()
  private val locations = FakeLocationRepository(hasPermission = true)
  private val repository =
      FakeAuthRepository(AuthenticatedUser("alex", "Alex", null, null), initiallySignedIn = true)
  private val unreadVote =
      notificationFixture(
          uid = "vote",
          recipientUserId = "alex",
          event = NotificationEvent.TripVoteCreated("trip", "vote"),
      )

  private fun viewModel(user: AuthenticatedUser, signedIn: Boolean = true) =
      viewModel(FakeAuthRepository(user, initiallySignedIn = signedIn))

  private fun viewModel(
      auth: AuthRepository = repository,
      notifications: NotificationRepository = FakeNotificationRepository(),
      endSession: suspend () -> Result<Unit> = { auth.signOut() },
  ): ProfileViewModel =
      ProfileViewModel(auth, notifications, locations, endSession).also { models.add(it) }

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After
  fun tearDown() {
    models.forEach { it.viewModelScope.cancel() }
    Dispatchers.resetMain()
  }

  @Test
  fun showsTheSignedInAccount() {
    val state =
        viewModel(AuthenticatedUser("u1", "Sam Rivers", "sam@gmail.com", "https://img/sam.png"))
            .uiState
            .value

    assertEquals("u1", state.user.uid)
    assertEquals("Sam Rivers", state.user.displayName)
    assertEquals("https://img/sam.png", state.user.profilePictureUrl)
    assertEquals("sam@gmail.com", state.email)
  }

  @Test
  fun usesAFallbackNameWhenTheAccountHasNone() {
    assertEquals(
        "Traveler",
        viewModel(AuthenticatedUser("u1", null, "sam@gmail.com", null))
            .uiState
            .value
            .user
            .displayName,
    )
    assertEquals(
        "Traveler",
        viewModel(AuthenticatedUser("u1", "  ", "sam@gmail.com", null))
            .uiState
            .value
            .user
            .displayName,
    )
  }

  @Test
  fun hasNoEmailWhenTheAccountHasNone() {
    assertNull(viewModel(AuthenticatedUser("u1", "Sam", null, null)).uiState.value.email)
  }

  @Test
  fun showsTheFallbackWhenNobodyIsSignedIn() {
    val state =
        viewModel(AuthenticatedUser("u1", "Sam", "sam@gmail.com", null), signedIn = false)
            .uiState
            .value

    assertEquals("Traveler", state.user.displayName)
    assertEquals("", state.user.uid)
    assertNull(state.email)
  }

  @Test
  fun signOutClearsSessionAndReportsSuccess() =
      runTest(dispatcher) {
        val viewModel = viewModel()
        viewModel.signOut()
        runCurrent()
        assertTrue(viewModel.uiState.value.signedOut)
        assertFalse(viewModel.uiState.value.signingOut)
        assertNull(viewModel.uiState.value.errorMessageRes)
        assertNull(repository.getCurrentUser())

        viewModel.signOut()
        runCurrent()
        assertEquals(1, locations.stopAllSharingCalls)
        assertTrue(viewModel.uiState.value.signedOut)
      }

  @Test
  fun factoryDefaultsToSigningOutThroughTheSuppliedAuthRepository() =
      runTest(dispatcher) {
        val factory = ProfileViewModel.factory(repository, FakeNotificationRepository(), locations)
        val model = factory.create(ProfileViewModel::class.java, CreationExtras.Empty)
        models.add(model)

        model.signOut()
        runCurrent()

        assertTrue(model.uiState.value.signedOut)
        assertNull(repository.getCurrentUser())
      }

  @Test
  fun signOutUsesTheRequiredLocationRepository() =
      runTest(dispatcher) {
        val model =
            ProfileViewModel(
                repository,
                FakeNotificationRepository(),
                locations,
                endSession = { repository.signOut() },
            )
        models.add(model)

        model.signOut()
        runCurrent()

        assertTrue(model.uiState.value.signedOut)
        assertNull(repository.getCurrentUser())
      }

  @Test
  fun failureKeepsSessionAndAllowsRetry() =
      runTest(dispatcher) {
        repository.signOutFailure = IllegalStateException("Technical details")
        val viewModel = viewModel()
        viewModel.signOut()
        runCurrent()
        assertFalse(viewModel.uiState.value.signedOut)
        assertFalse(viewModel.uiState.value.signingOut)
        assertEquals(R.string.profile_sign_out_failed, viewModel.uiState.value.errorMessageRes)
        assertEquals("alex", repository.getCurrentUser()?.uid)
        repository.signOutFailure = null
        viewModel.signOut()
        runCurrent()
        assertTrue(viewModel.uiState.value.signedOut)
        assertNull(viewModel.uiState.value.errorMessageRes)
        assertEquals(2, locations.stopAllSharingCalls)
      }

  /** Counts sign-out requests that reach [delegate]. */
  private class CountingAuth(private val delegate: FakeAuthRepository) :
      AuthRepository by delegate {
    var signOutCalls = 0
      private set

    override fun signOut(): Result<Unit> {
      signOutCalls++
      return delegate.signOut()
    }
  }

  @Test
  fun signOutStopsSharingOnEveryTrip() =
      runTest(dispatcher) {
        val trips = listOf("lisbon", "kyoto", "oslo")
        trips.forEach { locations.startSharing(it) }
        assertTrue(trips.all { locations.isSharing(it).first() })

        viewModel().signOut()
        runCurrent()

        assertTrue(trips.none { locations.isSharing(it).first() })
        assertTrue(locations.sharedTripIds.isEmpty())
        assertEquals(1, locations.stopAllSharingCalls)
        assertNull(repository.getCurrentUser())
      }

  @Test
  fun sharingStopsWhileTheUserIsStillSignedIn() =
      runTest(dispatcher) {
        locations.startSharing("lisbon")
        val removal = CompletableDeferred<Unit>()
        locations.stopAllSharingGate = removal
        val model = viewModel()

        model.signOut()
        runCurrent()
        assertEquals(1, locations.stopAllSharingCalls)
        assertEquals("alex", repository.getCurrentUser()?.uid)
        assertTrue(model.uiState.value.signingOut)
        assertFalse(model.uiState.value.signedOut)

        removal.complete(Unit)
        runCurrent()
        assertNull(repository.getCurrentUser())
        assertTrue(model.uiState.value.signedOut)
        assertFalse(model.uiState.value.signingOut)
      }

  @Test
  fun failedLocationRemovalDoesNotBlockSignOut() =
      runTest(dispatcher) {
        locations.startSharing("lisbon")
        locations.stopAllSharingError = LocationSharingException("Removal failed")
        val model = viewModel()

        model.signOut()
        runCurrent()

        assertEquals(1, locations.stopAllSharingCalls)
        assertFalse(locations.isSharing("lisbon").first())
        assertTrue(model.uiState.value.signedOut)
        assertFalse(model.uiState.value.signingOut)
        assertNull(model.uiState.value.errorMessageRes)
        assertNull(repository.getCurrentUser())
      }

  @Test
  fun signOutRequestsAreIgnoredWhileSigningOut() =
      runTest(dispatcher) {
        val auth = CountingAuth(repository)
        val removal = CompletableDeferred<Unit>()
        locations.stopAllSharingGate = removal
        val model = viewModel(auth = auth)

        model.signOut()
        runCurrent()
        model.signOut()
        model.signOut()
        runCurrent()
        removal.complete(Unit)
        runCurrent()
        model.signOut()
        runCurrent()

        assertEquals(1, locations.stopAllSharingCalls)
        assertEquals(1, auth.signOutCalls)
        assertTrue(model.uiState.value.signedOut)
      }

  @Test
  fun cancellingTheRemovalDoesNotSignOut() =
      runTest(dispatcher) {
        val auth = CountingAuth(repository)
        val removal = CompletableDeferred<Unit>()
        locations.stopAllSharingGate = removal
        val model = viewModel(auth = auth)

        model.signOut()
        runCurrent()
        model.viewModelScope.cancel()
        removal.complete(Unit)
        runCurrent()

        assertEquals(0, auth.signOutCalls)
        assertEquals("alex", repository.getCurrentUser()?.uid)
        assertFalse(model.uiState.value.signedOut)
      }

  @Test
  fun signOutWaitsForCleanupAndIgnoresRepeatTaps() =
      runTest(dispatcher) {
        val finishCleanup = CompletableDeferred<Unit>()
        var attempts = 0
        val viewModel =
            viewModel(
                endSession = {
                  attempts++
                  finishCleanup.await()
                  repository.signOut()
                }
            )

        viewModel.signOut()
        runCurrent()
        viewModel.signOut()
        runCurrent()

        assertEquals(1, attempts)
        assertTrue(viewModel.uiState.value.signingOut)
        assertFalse(viewModel.uiState.value.signedOut)
        assertEquals("alex", repository.getCurrentUser()?.uid)

        finishCleanup.complete(Unit)
        runCurrent()
        assertFalse(viewModel.uiState.value.signingOut)
        assertTrue(viewModel.uiState.value.signedOut)
        assertNull(repository.getCurrentUser())
      }

  @Test
  fun unreadCountClearsAndStaysScopedToTheProfileAfterAnAccountSwitch() =
      runTest(dispatcher) {
        val inbox = FakeNotificationRepository(listOf(unreadVote))
        val model = viewModel(notifications = inbox)
        backgroundScope.launch { model.unreadCount.collect() }
        runCurrent()
        assertEquals(1, model.unreadCount.value)

        repository.setCurrentAccount(AuthenticatedUser("other", "Other account", null, null))
        runCurrent()
        assertEquals(0, model.unreadCount.value)

        inbox.entries.value = listOf(unreadVote.copy(recipientUserId = "other"))
        runCurrent()
        assertEquals(0, model.unreadCount.value)
      }

  @Test
  fun unreadCountClearsWhenTheProfileSignsOut() =
      runTest(dispatcher) {
        val model = viewModel(notifications = FakeNotificationRepository(listOf(unreadVote)))
        backgroundScope.launch { model.unreadCount.collect() }
        runCurrent()
        assertEquals(1, model.unreadCount.value)

        model.signOut()
        runCurrent()
        assertEquals(0, model.unreadCount.value)
      }

  @Test
  fun unreadCountClearsWhenTheInboxObserverFails() =
      runTest(dispatcher) {
        val failObservation = CompletableDeferred<Unit>()
        val inbox =
            FakeNotificationRepository(
                inboxUpdates =
                    flow {
                      emit(listOf(unreadVote))
                      failObservation.await()
                      error("Inbox unavailable")
                    }
            )
        val model = viewModel(notifications = inbox)
        backgroundScope.launch { model.unreadCount.collect() }
        runCurrent()
        assertEquals(1, model.unreadCount.value)

        failObservation.complete(Unit)
        runCurrent()
        assertEquals(0, model.unreadCount.value)
      }
}
