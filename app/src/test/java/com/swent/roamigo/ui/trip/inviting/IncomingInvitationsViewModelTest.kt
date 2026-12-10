// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.FakeTripInvitationService
import com.swent.roamigo.model.trip.inviting.IncomingTripInvitation
import com.swent.roamigo.model.trip.inviting.InvitationException
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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

@OptIn(ExperimentalCoroutinesApi::class)
class IncomingInvitationsViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val models = ViewModelStore()

  private val bob = AuthenticatedUser("bob", "Bob", null, null)
  private val carol = AuthenticatedUser("carol", "Carol", null, null)
  private val auth = FakeAuthRepository(bob, initiallySignedIn = true)
  private val fake = FakeTripInvitationService()

  private val first =
      IncomingTripInvitation(
          key = DirectInvitationKey("invitation-1", "generation-1"),
          tripId = "lisbon",
          tripName = "Lisbon",
          inviterUserId = "alice",
          inviterName = null,
          expiresAt = Instant.parse("2100-01-01T00:00:00Z"),
      )

  private val second =
      first.copy(
          key = DirectInvitationKey("invitation-2", "generation-1"),
          tripId = "paris",
          tripName = "Paris",
          inviterUserId = "sarah",
          inviterName = "Sarah",
      )

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After
  fun tearDown() {
    models.clear()
    Dispatchers.resetMain()
  }

  private fun model(
      service: TripInvitationService = fake,
      currentUserId: String = bob.uid,
      load: Boolean = true,
      authRepository: AuthRepository = auth,
      onMembershipMayHaveChanged: () -> Unit = {},
  ): IncomingInvitationsViewModel =
      ViewModelProvider(
              models,
              IncomingInvitationsViewModel.factory(
                  currentUserId,
                  service,
                  authRepository,
                  onMembershipMayHaveChanged,
              ),
          )[IncomingInvitationsViewModel::class.java]
          .also { if (load) it.refreshOnResume() }

  private fun assertSessionEnded(vm: IncomingInvitationsViewModel) {
    assertEquals(
        IncomingInvitationsUiState(
            loadState = InvitationLoadState.SESSION_ENDED,
        ),
        vm.uiState.value,
    )
    assertFalse(vm.isSessionActive())
  }

  @Test
  fun acceptanceInvalidatesTripsBeforeReloadAndRetainsItsOrigin() =
      runTest(dispatcher) {
        fake.incomingInvitations += first
        val reloadGate = CompletableDeferred<Unit>()
        var refreshes = 0
        val service =
            object : TripInvitationService by fake {
              override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
                return fake.acceptDirectInvitation(key).also { fake.gate = reloadGate }
              }
            }
        val vm = model(service = service, onMembershipMayHaveChanged = { refreshes++ })
        runCurrent()
        vm.accept(first.key, "original-screen")
        runCurrent()
        assertEquals(1, refreshes)
        assertEquals("original-screen", vm.uiState.value.responseOrigin)
        assertEquals(
            IncomingInvitationResponse.Accepted(first.key, first.tripId),
            vm.uiState.value.response,
        )
        assertEquals(InvitationLoadState.LOADING, vm.uiState.value.loadState)
        reloadGate.complete(Unit)
        runCurrent()
        vm.acknowledgeResponse(requireNotNull(vm.uiState.value.response))
        assertNull(vm.uiState.value.responseOrigin)
        assertEquals(1, refreshes)
      }

  @Test
  fun uncertainAcceptanceInvalidatesTripsAgainWhenRecoveryIsDismissed() =
      runTest(dispatcher) {
        fake.incomingInvitations += first
        var refreshes = 0
        val service =
            object : TripInvitationService by fake {
              override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
                fake.acceptDirectInvitation(key)
                throw java.io.IOException("response lost")
              }
            }
        val vm = model(service = service, onMembershipMayHaveChanged = { refreshes++ })
        runCurrent()
        vm.accept(first.key, "old-screen")
        runCurrent()
        assertEquals(1, refreshes)
        assertTrue(vm.uiState.value.invitations.isEmpty())
        val recovery = requireNotNull(vm.uiState.value.unconfirmedResponse)
        vm.dismissUnconfirmedResponse(recovery)
        runCurrent()
        assertEquals(2, refreshes)
        assertNull(vm.uiState.value.unconfirmedResponse)
        assertEquals(listOf(first.key), fake.directAccepted)
      }

  @Test
  fun dismissingUnconfirmedDeclineDoesNotInvalidateTrips() =
      runTest(dispatcher) {
        fake.incomingInvitations += first
        var refreshes = 0
        val service =
            object : TripInvitationService by fake {
              override suspend fun declineDirectInvitation(key: DirectInvitationKey) {
                fake.declineDirectInvitation(key)
                throw java.io.IOException("response lost")
              }
            }
        val vm = model(service = service, onMembershipMayHaveChanged = { refreshes++ })
        runCurrent()
        vm.decline(first.key)
        runCurrent()
        val recovery = requireNotNull(vm.uiState.value.unconfirmedResponse)
        assertEquals(IncomingInvitationAction.DECLINE, recovery.action)
        assertEquals(0, refreshes)
        vm.dismissUnconfirmedResponse(recovery)
        runCurrent()
        assertNull(vm.uiState.value.unconfirmedResponse)
        assertNull(vm.uiState.value.actionError)
        assertEquals(listOf(first.key), fake.directDeclined)
        assertTrue(fake.directAccepted.isEmpty())
        assertEquals(0, refreshes)
      }

  @Test
  fun declineDoesNotInvalidateTrips() =
      runTest(dispatcher) {
        fake.incomingInvitations += first
        var refreshes = 0
        val vm = model(onMembershipMayHaveChanged = { refreshes++ })
        runCurrent()
        vm.decline(first.key, "screen")
        runCurrent()
        assertEquals(0, refreshes)
        assertEquals("screen", vm.uiState.value.responseOrigin)
        assertEquals(IncomingInvitationResponse.Declined(first.key), vm.uiState.value.response)
      }

  @Test
  fun accountChangeDuringAcceptanceDoesNotInvalidateAnotherAccountsTrips() =
      runTest(dispatcher) {
        fake.incomingInvitations += first
        var refreshes = 0
        val vm = model(onMembershipMayHaveChanged = { refreshes++ })
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        fake.gate = gate
        vm.accept(first.key, "screen")
        runCurrent()
        auth.setCurrentAccount(carol)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertSessionEnded(vm)
        assertEquals(0, refreshes)
      }

  @Test
  fun loadsInvitationsOnResumeAndRefreshesToAnEmptyList() =
      runTest(dispatcher) {
        fake.incomingInvitations.addAll(listOf(first, second))
        val vm = model(load = false)
        runCurrent()

        assertTrue(vm.isSessionActive())
        assertEquals(0, fake.incomingInvitationsRequested)

        val gate = CompletableDeferred<Unit>()
        fake.gate = gate

        vm.refreshOnResume()
        runCurrent()

        assertEquals(InvitationLoadState.LOADING, vm.uiState.value.loadState)
        assertFalse(vm.uiState.value.canAct)

        vm.accept(first.key)
        vm.refresh()
        vm.refreshOnResume()
        runCurrent()

        assertEquals(1, fake.incomingInvitationsRequested)
        assertTrue(fake.directAccepted.isEmpty())

        gate.complete(Unit)
        runCurrent()

        assertEquals(
            IncomingInvitationsUiState(
                loadState = InvitationLoadState.READY,
                invitations = listOf(first, second),
            ),
            vm.uiState.value,
        )
        assertTrue(vm.uiState.value.canAct)
        assertNull(vm.uiState.value.invitations.first().inviterName)

        fake.incomingInvitations.clear()
        vm.refresh()
        runCurrent()

        assertEquals(InvitationLoadState.READY, vm.uiState.value.loadState)
        assertTrue(vm.uiState.value.invitations.isEmpty())
        assertEquals(2, fake.incomingInvitationsRequested)
      }

  @Test
  fun acceptanceExposesTheJoinedTripBeforeReconciliationFinishes() =
      runTest(dispatcher) {
        fake.incomingInvitations.addAll(listOf(first, second))
        val gate = CompletableDeferred<Unit>()

        val service =
            object : TripInvitationService by fake {
              override suspend fun listIncomingInvitations(): List<IncomingTripInvitation> {
                if (fake.directAccepted.isNotEmpty()) gate.await()
                return fake.listIncomingInvitations()
              }
            }

        val vm = model(service)
        runCurrent()

        vm.accept(first.key)
        runCurrent()

        val accepted = IncomingInvitationResponse.Accepted(first.key, first.tripId)

        assertEquals(listOf(first.key), fake.directAccepted)
        assertEquals(listOf(second), vm.uiState.value.invitations)
        assertEquals(accepted, vm.uiState.value.response)
        assertEquals(InvitationLoadState.LOADING, vm.uiState.value.loadState)
        assertFalse(vm.uiState.value.canAct)

        gate.complete(Unit)
        runCurrent()

        assertEquals(InvitationLoadState.READY, vm.uiState.value.loadState)
        assertNull(vm.uiState.value.processingKey)
        assertFalse(vm.uiState.value.canAct)

        vm.decline(second.key)
        vm.acknowledgeResponse(IncomingInvitationResponse.Declined(first.key))
        runCurrent()

        assertTrue(fake.directDeclined.isEmpty())
        assertEquals(accepted, vm.uiState.value.response)

        vm.acknowledgeResponse(accepted)

        assertNull(vm.uiState.value.response)
        assertTrue(vm.uiState.value.canAct)
        assertEquals(2, fake.incomingInvitationsRequested)
      }

  @Test
  fun declineRemovesOnlyTheSelectedInvitationWithoutAcceptingIt() =
      runTest(dispatcher) {
        fake.incomingInvitations.addAll(listOf(first, second))
        val vm = model()
        runCurrent()

        vm.decline(second.key)
        runCurrent()

        val declined = IncomingInvitationResponse.Declined(second.key)

        assertEquals(listOf(second.key), fake.directDeclined)
        assertTrue(fake.directAccepted.isEmpty())
        assertEquals(listOf(first), fake.incomingInvitations)
        assertEquals(listOf(first), vm.uiState.value.invitations)
        assertEquals(declined, vm.uiState.value.response)

        vm.acknowledgeResponse(declined)

        assertTrue(vm.uiState.value.canAct)
        assertNull(vm.uiState.value.response)
        assertNull(vm.uiState.value.actionError)
      }

  @Test
  fun duplicateResponsesAndRefreshesCannotOverlap() =
      runTest(dispatcher) {
        fake.incomingInvitations.addAll(listOf(first, second))
        val vm = model()
        runCurrent()

        val gate = CompletableDeferred<Unit>()
        fake.gate = gate

        vm.accept(first.key)
        vm.accept(first.key)
        vm.decline(second.key)
        runCurrent()

        assertEquals(first.key, vm.uiState.value.processingKey)
        assertFalse(vm.uiState.value.canAct)

        vm.accept(first.key)
        vm.decline(first.key)
        vm.decline(second.key)
        vm.refresh()
        vm.refreshOnResume()
        runCurrent()

        assertEquals(listOf(first.key), fake.directAccepted)
        assertTrue(fake.directDeclined.isEmpty())
        assertEquals(1, fake.incomingInvitationsRequested)

        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(first.key), fake.directAccepted)
        assertEquals(listOf(second), vm.uiState.value.invitations)
        assertEquals(2, fake.incomingInvitationsRequested)
        assertNull(vm.uiState.value.processingKey)

        vm.acknowledgeResponse(IncomingInvitationResponse.Accepted(first.key, first.tripId))

        assertTrue(vm.uiState.value.canAct)
      }

  @Test
  fun obsoleteGenerationIsReconciledWithoutActingOnItsReplacement() =
      runTest(dispatcher) {
        fake.incomingInvitations += first
        val vm = model()
        runCurrent()

        val replacement = first.copy(key = first.key.copy(requestId = "generation-2"))
        fake.incomingInvitations[0] = replacement

        // The displayed invitation became obsolete before the user's tap.
        vm.accept(first.key)
        runCurrent()

        assertEquals(listOf(first.key), fake.directAccepted)
        assertEquals(listOf(replacement), vm.uiState.value.invitations)
        assertEquals(R.string.direct_invite_invalid, vm.uiState.value.actionError)
        assertNull(vm.uiState.value.response)

        // The obsolete generation is no longer displayed and must not reach the service.
        vm.accept(first.key)
        vm.decline(first.key)
        vm.accept(second.key)
        runCurrent()

        assertEquals(listOf(first.key), fake.directAccepted)
        assertTrue(fake.directDeclined.isEmpty())
        assertEquals(listOf(replacement), fake.incomingInvitations)

        vm.refreshOnResume()
        runCurrent()

        assertEquals(R.string.direct_invite_invalid, vm.uiState.value.actionError)

        vm.refresh()
        runCurrent()

        assertNull(vm.uiState.value.actionError)

        vm.decline(replacement.key)
        runCurrent()

        assertEquals(listOf(replacement.key), fake.directDeclined)
        assertTrue(vm.uiState.value.invitations.isEmpty())
      }

  @Test
  fun failedRefreshRetainsRowsButDisablesActionsAndNotAllowedClearsRows() =
      runTest(dispatcher) {
        fake.incomingInvitations += first
        val vm = model()
        runCurrent()

        fake.failure = InvitationException.Unavailable()

        vm.refresh()
        runCurrent()

        assertEquals(InvitationLoadState.FAILED, vm.uiState.value.loadState)
        assertEquals(listOf(first), vm.uiState.value.invitations)
        assertFalse(vm.uiState.value.canAct)

        vm.accept(first.key)
        vm.decline(first.key)
        runCurrent()

        assertTrue(fake.directAccepted.isEmpty())
        assertTrue(fake.directDeclined.isEmpty())

        fake.failure = InvitationException.NotAllowed()

        vm.refresh()
        runCurrent()

        assertEquals(InvitationLoadState.NOT_ALLOWED, vm.uiState.value.loadState)
        assertTrue(vm.uiState.value.invitations.isEmpty())
        assertFalse(vm.uiState.value.canAct)

        fake.failure = null
        vm.refresh()
        runCurrent()

        assertEquals(InvitationLoadState.READY, vm.uiState.value.loadState)
        assertEquals(listOf(first), vm.uiState.value.invitations)
        assertTrue(vm.uiState.value.canAct)
      }

  @Test
  fun actionFailuresProvideAppropriateFeedbackAndReconcileTheList() =
      runTest(dispatcher) {
        fake.incomingInvitations += first

        var failure: Exception = InvitationException.Unavailable()
        val attempts = mutableListOf<DirectInvitationKey>()

        val service =
            object : TripInvitationService by fake {
              override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
                attempts += key
                throw failure
              }
            }

        val vm = model(service)
        runCurrent()

        val cases =
            listOf(
                InvitationException.Conflict() to R.string.direct_invite_conflict,
                InvitationException.NotAllowed() to R.string.direct_invite_not_allowed,
                InvitationException.Unavailable() to R.string.direct_invite_action_failed,
            )

        for ((exception, expectedMessage) in cases) {
          failure = exception

          vm.accept(first.key)
          runCurrent()

          assertEquals(expectedMessage, vm.uiState.value.actionError)
          assertEquals(InvitationLoadState.READY, vm.uiState.value.loadState)
          assertEquals(listOf(first), vm.uiState.value.invitations)
          assertNull(vm.uiState.value.processingKey)
          assertNull(vm.uiState.value.response)
          val ambiguous = exception is InvitationException.Unavailable

          assertEquals(!ambiguous, vm.uiState.value.canAct)
          assertEquals(ambiguous, vm.uiState.value.canRetryResponse)
          assertEquals(
              if (ambiguous) {
                UnconfirmedInvitationResponse(
                    first.key,
                    IncomingInvitationAction.ACCEPT,
                )
              } else null,
              vm.uiState.value.unconfirmedResponse,
          )
        }

        assertEquals(List(cases.size) { first.key }, attempts)
        assertEquals(cases.size + 1, fake.incomingInvitationsRequested)
      }

  @Test
  fun tripBecomingFullRemovesTheUnavailableInvitationAndShowsFeedback() =
      runTest(dispatcher) {
        fake.incomingInvitations.addAll(listOf(first, second))

        val service =
            object : TripInvitationService by fake {
              override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
                // The backend excludes invitations to full trips from subsequent list results.
                fake.incomingInvitations.removeAll { it.key == key }
                throw InvitationException.Full()
              }
            }

        val vm = model(service)
        runCurrent()

        vm.accept(first.key)
        runCurrent()

        assertEquals(R.string.direct_invite_full, vm.uiState.value.actionError)
        assertEquals(listOf(second), vm.uiState.value.invitations)
        assertEquals(InvitationLoadState.READY, vm.uiState.value.loadState)
        assertNull(vm.uiState.value.response)
        assertTrue(vm.uiState.value.canAct)
      }

  @Test
  fun confirmedResponsesSurviveFailedReconciliation() =
      runTest(dispatcher) {
        fake.incomingInvitations.addAll(listOf(first, second))

        val service =
            object : TripInvitationService by fake {
              override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
                val tripId = fake.acceptDirectInvitation(key)
                fake.failure = InvitationException.Unavailable()
                return tripId
              }

              override suspend fun declineDirectInvitation(key: DirectInvitationKey) {
                fake.declineDirectInvitation(key)
                fake.failure = InvitationException.Unavailable()
              }
            }

        val vm = model(service)
        runCurrent()

        vm.accept(first.key)
        runCurrent()

        val accepted = IncomingInvitationResponse.Accepted(first.key, first.tripId)

        assertEquals(accepted, vm.uiState.value.response)
        assertEquals(listOf(second), vm.uiState.value.invitations)
        assertEquals(InvitationLoadState.FAILED, vm.uiState.value.loadState)
        assertNull(vm.uiState.value.actionError)
        assertFalse(vm.uiState.value.canAct)

        fake.failure = null
        vm.refresh()
        runCurrent()

        assertEquals(accepted, vm.uiState.value.response)
        assertEquals(InvitationLoadState.READY, vm.uiState.value.loadState)
        assertFalse(vm.uiState.value.canAct)

        vm.acknowledgeResponse(accepted)

        vm.decline(second.key)
        runCurrent()

        val declined = IncomingInvitationResponse.Declined(second.key)

        assertEquals(declined, vm.uiState.value.response)
        assertTrue(vm.uiState.value.invitations.isEmpty())
        assertEquals(InvitationLoadState.FAILED, vm.uiState.value.loadState)
        assertNull(vm.uiState.value.actionError)

        vm.acknowledgeResponse(accepted)

        assertEquals(declined, vm.uiState.value.response)

        vm.acknowledgeResponse(declined)
        fake.failure = null
        vm.refresh()
        runCurrent()

        assertTrue(vm.uiState.value.invitations.isEmpty())
        assertTrue(vm.uiState.value.canAct)
        assertEquals(listOf(first.key), fake.directAccepted)
        assertEquals(listOf(second.key), fake.directDeclined)
      }

  @Test
  fun cancelledUnderlyingTasksAllowRecoveryWhenTheSessionIsStillActive() =
      runTest(dispatcher) {
        fake.incomingInvitations += first
        fake.failure = CancellationException("Cancelled list task")

        val service =
            object : TripInvitationService by fake {
              override suspend fun declineDirectInvitation(key: DirectInvitationKey) {
                throw CancellationException("Cancelled response task")
              }
            }

        val vm = model(service)
        runCurrent()

        assertEquals(InvitationLoadState.FAILED, vm.uiState.value.loadState)
        assertTrue(vm.isSessionActive())

        fake.failure = null
        vm.refresh()
        runCurrent()

        assertTrue(vm.uiState.value.canAct)

        vm.decline(first.key)
        runCurrent()

        assertEquals(R.string.direct_invite_action_failed, vm.uiState.value.actionError)
        assertEquals(InvitationLoadState.READY, vm.uiState.value.loadState)
        assertEquals(listOf(first), vm.uiState.value.invitations)
        assertNull(vm.uiState.value.response)
        assertFalse(vm.uiState.value.canAct)
        assertTrue(vm.uiState.value.canRetryResponse)
        assertEquals(
            UnconfirmedInvitationResponse(
                first.key,
                IncomingInvitationAction.DECLINE,
            ),
            vm.uiState.value.unconfirmedResponse,
        )
      }

  @Test
  fun signedOutOrDifferentAccountCannotLoadInvitations() =
      runTest(dispatcher) {
        for (account in listOf(null, carol)) {
          models.clear()
          auth.setCurrentAccount(account)

          val vm = model()
          runCurrent()

          assertSessionEnded(vm)

          vm.refresh()
          vm.accept(first.key)
          vm.decline(first.key)
          runCurrent()
        }

        assertEquals(0, fake.incomingInvitationsRequested)
        assertTrue(fake.directAccepted.isEmpty())
        assertTrue(fake.directDeclined.isEmpty())
      }

  @Test
  fun accountChangeDuringLoadingDiscardsThePreviousAccountsData() =
      runTest(dispatcher) {
        fake.incomingInvitations += first

        val gate = CompletableDeferred<Unit>()
        fake.gate = gate

        val vm = model()
        runCurrent()

        assertEquals(1, fake.incomingInvitationsRequested)

        auth.setCurrentAccount(carol)
        runCurrent()

        gate.complete(Unit)
        vm.refresh()
        runCurrent()

        assertSessionEnded(vm)
        assertEquals(1, fake.incomingInvitationsRequested)
      }

  @Test
  fun signOutDuringAResponseCancelsLocalWorkAndClearsState() =
      runTest(dispatcher) {
        fake.incomingInvitations += first
        val vm = model()
        runCurrent()

        val gate = CompletableDeferred<Unit>()
        fake.gate = gate

        vm.accept(first.key)
        runCurrent()

        assertEquals(first.key, vm.uiState.value.processingKey)

        auth.signOut()
        runCurrent()

        gate.complete(Unit)
        vm.refresh()
        vm.decline(first.key)
        runCurrent()

        assertSessionEnded(vm)
        assertEquals(listOf(first.key), fake.directAccepted)
        assertEquals(listOf(first), fake.incomingInvitations)
        assertTrue(fake.directDeclined.isEmpty())
        assertEquals(1, fake.incomingInvitationsRequested)
      }

  @Test
  fun accountChangeBeforePublishingAServiceResultNeverLeaksState() =
      runTest(dispatcher) {
        for (duringResponse in listOf(false, true)) {
          for (failAfterSwitch in listOf(false, true)) {
            models.clear()
            auth.setCurrentAccount(bob)

            val observedAccount = MutableStateFlow<AuthenticatedUser?>(bob)
            val laggingAuth =
                object : AuthRepository by auth {
                  override fun observeCurrentUser() = observedAccount
                }

            val delegate = FakeTripInvitationService().apply { incomingInvitations += first }

            val service =
                object : TripInvitationService by delegate {
                  private fun switchAccount() {
                    auth.setCurrentAccount(carol)
                    if (failAfterSwitch) {
                      throw InvitationException.Unavailable()
                    }
                  }

                  override suspend fun listIncomingInvitations(): List<IncomingTripInvitation> {
                    val invitations = delegate.listIncomingInvitations()
                    if (!duringResponse) switchAccount()
                    return invitations
                  }

                  override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
                    val tripId = delegate.acceptDirectInvitation(key)
                    if (duringResponse) switchAccount()
                    return tripId
                  }
                }

            var refreshes = 0
            val vm =
                model(
                    service,
                    load = false,
                    authRepository = laggingAuth,
                    onMembershipMayHaveChanged = { refreshes++ },
                )

            val leakedStates = mutableListOf<IncomingInvitationsUiState>()
            val collector =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                  vm.uiState.collect { state ->
                    if (
                        auth.getCurrentUser()?.uid != bob.uid &&
                            state.loadState != InvitationLoadState.SESSION_ENDED
                    ) {
                      leakedStates += state
                    }
                  }
                }

            vm.refreshOnResume()
            runCurrent()

            if (duringResponse) {
              assertTrue(vm.uiState.value.canAct)
              vm.accept(first.key)
              runCurrent()
            }

            assertEquals(carol, auth.getCurrentUser())
            assertEquals(bob, observedAccount.value)
            assertTrue(leakedStates.isEmpty())

            assertSessionEnded(vm)
            assertEquals(0, refreshes)
            assertEquals(1, delegate.incomingInvitationsRequested)

            collector.cancel()
          }
        }
      }

  @Test
  fun accountChangeClearsAnUnconsumedAcceptanceResult() =
      runTest(dispatcher) {
        fake.incomingInvitations += first
        val vm = model()
        runCurrent()

        vm.accept(first.key)
        runCurrent()

        val accepted = IncomingInvitationResponse.Accepted(first.key, first.tripId)
        assertEquals(accepted, vm.uiState.value.response)

        auth.setCurrentAccount(carol)
        runCurrent()

        vm.acknowledgeResponse(accepted)
        vm.refreshOnResume()
        runCurrent()

        assertSessionEnded(vm)
        assertEquals(2, fake.incomingInvitationsRequested)
      }

  @Test
  fun lostAcceptanceResponseCanBeRetriedAfterItsInvitationDisappears() =
      runTest(dispatcher) {
        fake.incomingInvitations.addAll(listOf(first, second))

        val attempts = mutableListOf<DirectInvitationKey>()
        val retryGate = CompletableDeferred<Unit>()
        var committedTripId: String? = null

        val service =
            object : TripInvitationService by fake {
              override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
                attempts += key

                // Simulate the backend's idempotent terminal response.
                committedTripId?.let {
                  retryGate.await()
                  return it
                }

                committedTripId = fake.acceptDirectInvitation(key)
                throw InvitationException.Unavailable()
              }
            }

        val vm = model(service)
        runCurrent()

        val request =
            UnconfirmedInvitationResponse(
                first.key,
                IncomingInvitationAction.ACCEPT,
            )

        vm.accept(first.key)
        runCurrent()

        assertEquals(listOf(second), vm.uiState.value.invitations)
        assertEquals(request, vm.uiState.value.unconfirmedResponse)
        assertNull(vm.uiState.value.response)
        assertEquals(R.string.direct_invite_action_failed, vm.uiState.value.actionError)
        assertFalse(vm.uiState.value.canAct)
        assertTrue(vm.uiState.value.canRetryResponse)

        // An ordinary refresh must not replay a mutation.
        vm.refresh()
        runCurrent()

        assertEquals(request, vm.uiState.value.unconfirmedResponse)
        assertEquals(R.string.direct_invite_action_failed, vm.uiState.value.actionError)

        val staleRequest = request.copy(key = first.key.copy(requestId = "obsolete"))

        vm.retryResponse(staleRequest)
        vm.dismissUnconfirmedResponse(staleRequest)
        vm.decline(second.key)
        runCurrent()

        assertEquals(listOf(first.key), attempts)
        assertTrue(fake.directDeclined.isEmpty())
        assertEquals(request, vm.uiState.value.unconfirmedResponse)

        vm.retryResponse(request)
        vm.retryResponse(request)
        runCurrent()

        assertEquals(first.key, vm.uiState.value.processingKey)
        assertFalse(vm.uiState.value.canRetryResponse)

        vm.retryResponse(request)
        vm.dismissUnconfirmedResponse(request)
        runCurrent()

        assertEquals(listOf(first.key, first.key), attempts)

        retryGate.complete(Unit)
        runCurrent()

        val accepted = IncomingInvitationResponse.Accepted(first.key, first.tripId)

        assertEquals(accepted, vm.uiState.value.response)
        assertNull(vm.uiState.value.unconfirmedResponse)
        assertNull(vm.uiState.value.actionError)
        assertEquals(listOf(second), vm.uiState.value.invitations)

        // Two response attempts, but only one simulated mutation.
        assertEquals(listOf(first.key), fake.directAccepted)
        assertEquals(listOf(second), fake.incomingInvitations)

        vm.acknowledgeResponse(accepted)
        assertTrue(vm.uiState.value.canAct)

        vm.retryResponse(request)
        runCurrent()

        assertEquals(listOf(first.key, first.key), attempts)
      }

  @Test
  fun lostDeclineResponseCanBeRetriedAfterFailedRefresh() =
      runTest(dispatcher) {
        fake.incomingInvitations += first

        val attempts = mutableListOf<DirectInvitationKey>()
        var committed = false

        val service =
            object : TripInvitationService by fake {
              override suspend fun declineDirectInvitation(key: DirectInvitationKey) {
                attempts += key

                if (!committed) {
                  fake.declineDirectInvitation(key)
                  committed = true
                  fake.failure = InvitationException.Unavailable()
                  throw InvitationException.Unavailable()
                }
              }
            }

        val vm = model(service)
        runCurrent()

        val request =
            UnconfirmedInvitationResponse(
                first.key,
                IncomingInvitationAction.DECLINE,
            )

        vm.decline(first.key)
        runCurrent()

        assertEquals(InvitationLoadState.FAILED, vm.uiState.value.loadState)
        assertEquals(request, vm.uiState.value.unconfirmedResponse)
        assertNull(vm.uiState.value.response)
        assertTrue(vm.uiState.value.canRetryResponse)

        fake.failure = null

        vm.retryResponse(request)
        runCurrent()

        val declined = IncomingInvitationResponse.Declined(first.key)

        assertEquals(declined, vm.uiState.value.response)
        assertNull(vm.uiState.value.unconfirmedResponse)
        assertNull(vm.uiState.value.actionError)
        assertTrue(vm.uiState.value.invitations.isEmpty())

        assertEquals(listOf(first.key, first.key), attempts)
        assertEquals(listOf(first.key), fake.directDeclined)
        assertTrue(fake.directAccepted.isEmpty())

        vm.acknowledgeResponse(declined)
        assertTrue(vm.uiState.value.canAct)
      }

  @Test
  fun retryOfAnUnconfirmedResponseCannotAffectAReplacementGeneration() =
      runTest(dispatcher) {
        fake.incomingInvitations += first

        val attempts = mutableListOf<DirectInvitationKey>()

        val service =
            object : TripInvitationService by fake {
              override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
                attempts += key

                if (attempts.size == 1) {
                  throw InvitationException.Unavailable()
                }

                return fake.acceptDirectInvitation(key)
              }
            }

        val vm = model(service)
        runCurrent()

        val request =
            UnconfirmedInvitationResponse(
                first.key,
                IncomingInvitationAction.ACCEPT,
            )

        vm.accept(first.key)
        runCurrent()

        assertEquals(request, vm.uiState.value.unconfirmedResponse)

        val replacement = first.copy(key = first.key.copy(requestId = "generation-2"))

        fake.incomingInvitations[0] = replacement

        vm.refresh()
        runCurrent()

        assertEquals(listOf(replacement), vm.uiState.value.invitations)

        vm.retryResponse(request)
        runCurrent()

        assertEquals(listOf(first.key, first.key), attempts)
        assertEquals(listOf(replacement), fake.incomingInvitations)
        assertEquals(listOf(replacement), vm.uiState.value.invitations)
        assertEquals(R.string.direct_invite_invalid, vm.uiState.value.actionError)
        assertNull(vm.uiState.value.unconfirmedResponse)
        assertNull(vm.uiState.value.response)
        assertTrue(vm.uiState.value.canAct)

        vm.retryResponse(request)
        runCurrent()

        assertEquals(2, attempts.size)
      }

  @Test
  fun unresolvedResponseCanBeDismissedAndCannotSurviveAccountChange() =
      runTest(dispatcher) {
        fake.incomingInvitations += first

        val attempts = mutableListOf<DirectInvitationKey>()

        val service =
            object : TripInvitationService by fake {
              override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
                attempts += key
                throw InvitationException.Unavailable()
              }
            }

        val vm = model(service)
        runCurrent()

        val request =
            UnconfirmedInvitationResponse(
                first.key,
                IncomingInvitationAction.ACCEPT,
            )

        vm.accept(first.key)
        runCurrent()

        assertFalse(vm.uiState.value.canAct)
        assertEquals(request, vm.uiState.value.unconfirmedResponse)

        fake.failure = InvitationException.NotAllowed()
        vm.refresh()
        runCurrent()

        assertEquals(InvitationLoadState.NOT_ALLOWED, vm.uiState.value.loadState)
        assertFalse(vm.uiState.value.canRetryResponse)

        vm.dismissUnconfirmedResponse(request)
        runCurrent()

        assertEquals(request, vm.uiState.value.unconfirmedResponse)

        fake.failure = null
        vm.refresh()
        runCurrent()

        assertTrue(vm.uiState.value.canRetryResponse)

        vm.dismissUnconfirmedResponse(request)
        runCurrent()

        assertNull(vm.uiState.value.unconfirmedResponse)
        assertNull(vm.uiState.value.actionError)
        assertTrue(vm.uiState.value.canAct)
        assertEquals(listOf(first.key), attempts)

        vm.accept(first.key)
        runCurrent()

        assertEquals(request, vm.uiState.value.unconfirmedResponse)

        auth.setCurrentAccount(carol)
        runCurrent()

        assertSessionEnded(vm)

        vm.retryResponse(request)
        vm.dismissUnconfirmedResponse(request)
        runCurrent()

        assertSessionEnded(vm)
        assertEquals(listOf(first.key, first.key), attempts)
      }
}
