// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.voting

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.R
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.voting.*
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.TripActivityState
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RuntimeEnvironment

@RunWith(AndroidJUnit4::class)
class TieResolutionRouteTest {
  @get:Rule val composeRule = createComposeRule()
  private val original =
      interactionVote()
          .copy(
              status = VoteStatus.CLOSED,
              options = interactionVote().options + VoteOption("c", "Pizza"),
          )
  private val backend =
      InMemoryVoteRepository(listOf(original)).also {
        it.finalBallotSource("trip", "vote").value =
            Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
        it.emitBallots(
            "trip",
            "vote",
            listOf(
                VoteBallot("one", "a", Timestamp(1, 0)),
                VoteBallot("two", "b", Timestamp(1, 0)),
            ),
        )
      }
  private val trips =
      mock(TripRepository::class.java).also {
        runBlocking {
          `when`(it.getTrip("trip"))
              .thenReturn(
                  votingTestTrip()
                      .copy(
                          endDate = Timestamp(4102444800L, 0),
                          memberIds = listOf("alex", "member"),
                      )
              )
        }
      }

  private lateinit var resolutionModel: TieResolutionViewModel

  private fun controlledList(
      tripRepository: TripRepository = trips,
      readOnly: () -> Boolean = { false },
      canWrite: () -> Boolean = { !readOnly() },
      openVote: Vote? = null,
      onCreateVote: () -> Unit = {},
      onCloseVote: ((String) -> Unit)? = null,
  ): MutableStateFlow<VotesUiState> {
    val result =
        calculateVoteResult(
            original.options,
            listOf(
                VoteBallot("one", "a", Timestamp(1, 0)),
                VoteBallot("two", "b", Timestamp(1, 0)),
            ),
        )
    val state =
        MutableStateFlow<VotesUiState>(
            VotesUiState.Ready(
                listOfNotNull(openVote),
                listOf(original),
                liveSummaries =
                    openVote
                        ?.let { mapOf(it.uid to LiveVoteSummary(emptyMap(), false, true)) }
                        .orEmpty(),
                finalSummaries = mapOf(original.uid to result),
            )
        )
    val model = mock(VotesViewModel::class.java)
    `when`(model.uiState).thenReturn(state)
    `when`(model.stateForVote(original.uid)).thenAnswer {
      (state.value as? VotesUiState.Ready)?.takeIf { ready ->
        ready.closedVotes.any { vote -> vote.uid == original.uid }
      }
    }
    openVote?.let { open ->
      `when`(model.stateForVote(open.uid)).thenAnswer {
        (state.value as? VotesUiState.Ready)?.takeIf { ready ->
          ready.liveVotes.any { vote -> vote.uid == open.uid }
        }
      }
    }
    `when`(model.hintVisible).thenReturn(MutableStateFlow(false))
    composeRule.setContent {
      RoamigoTheme {
        VotesRoute(
            backend,
            "trip",
            "alex",
            {},
            {},
            onCreateVote,
            tripRepository = tripRepository,
            readOnly = readOnly(),
            canWrite = canWrite,
            onCloseVote = onCloseVote,
            votesViewModelFactory = viewModelFactory { initializer { model } },
            resolutionViewModelFactory =
                viewModelFactory {
                  initializer {
                    TieResolutionViewModel(backend, tripRepository, "trip", "alex", false).also {
                      resolutionModel = it
                    }
                  }
                },
        )
      }
    }
    return state
  }

  @Test
  fun routineRefreshKeepsTieActionsVisibleWithoutCheckingText() {
    val trip = votingTestTrip().copy(endDate = Timestamp(4102444800L, 0))
    val gate = CompletableDeferred<Trip?>()
    var refreshing = false
    val repository =
        object : TripRepository by trips {
          override suspend fun getTrip(tripId: String): Trip? =
              if (refreshing) gate.await() else trip
        }
    controlledList(repository)
    composeRule.onNodeWithText("Revote").assertIsDisplayed()
    composeRule.onNodeWithText("Owner decides").assertIsDisplayed()
    composeRule.runOnIdle {
      refreshing = true
      resolutionModel.refreshEligibility()
    }
    composeRule.onNodeWithText("Revote").assertIsDisplayed()
    composeRule.onNodeWithText("Owner decides").assertIsDisplayed()
    composeRule
        .onNodeWithText("Checking vote-resolution permissions", substring = true)
        .assertDoesNotExist()
    composeRule.runOnIdle {
      assertTrue(resolutionModel.state.value.refreshing)
      assertTrue(resolutionModel.state.value.canResolve)
      gate.complete(trip)
    }
    composeRule.onNodeWithText("Revote").assertIsDisplayed()
    composeRule.onNodeWithText("Owner decides").assertIsDisplayed()
    composeRule.runOnIdle { assertFalse(resolutionModel.state.value.refreshing) }
  }

  @Test
  fun ownerSelectionSurvivesLoadingMissingSummariesAndRecoverableListErrors() {
    val state = controlledList()
    val initial = state.value as VotesUiState.Ready
    composeRule.onNodeWithText("Owner decides").performClick()
    composeRule.onNode(hasText("Market") and isSelectable()).performClick()
    for (transient in
        listOf(
            VotesUiState.Loading,
            initial.copy(finalSummaries = emptyMap()),
            initial.copy(
                liveVotes = listOf(original.copy(status = VoteStatus.OPEN)),
                closedVotes = emptyList(),
                finalSummaries = emptyMap(),
            ),
            VotesUiState.Error,
            initial.copy(syncState = VotesSyncState.FAILED),
            initial.copy(syncState = VotesSyncState.RETRYING),
        )) {
      composeRule.runOnIdle { state.value = transient }
      composeRule.onNode(hasText("Market") and isSelectable()).assertIsSelected()
      composeRule.onNodeWithText("Confirm decision").assertIsNotEnabled()
      composeRule.onNodeWithText("Cancel").assertIsEnabled()
      composeRule.runOnIdle { state.value = initial }
      composeRule.onNode(hasText("Market") and isSelectable()).assertIsSelected()
      composeRule.onNodeWithText("Confirm decision").assertIsEnabled()
    }
    composeRule.onNodeWithText("Cancel").performClick()
    composeRule.onNodeWithText("Confirm decision").assertDoesNotExist()
  }

  @Test
  fun readOnlyTransitionDismissesResolutionAndDoesNotReopenItOnRecovery() {
    val readOnly = mutableStateOf(false)
    controlledList(readOnly = { readOnly.value })
    composeRule.onNodeWithText("Owner decides").performClick()
    composeRule.onNode(hasText("Market") and isSelectable()).performClick()
    composeRule.onNodeWithText("Confirm decision").assertIsEnabled()

    composeRule.runOnIdle { readOnly.value = true }
    composeRule.onNodeWithText("Confirm decision").assertDoesNotExist()
    composeRule.runOnIdle { readOnly.value = false }
    composeRule.onNodeWithText("Confirm decision").assertDoesNotExist()
    composeRule.onNodeWithText("Owner decides").performClick()
    composeRule.onNode(hasText("Market") and isSelectable()).performClick()
    composeRule.onNodeWithText("Confirm decision").assertIsEnabled()
  }

  @Test
  fun oldCloseCallbackCannotActAfterItsVoteListBecomesUnavailable() {
    val vote = original.copy(uid = "open", status = VoteStatus.OPEN)
    val closed = mutableListOf<String>()
    val state = controlledList(openVote = vote, onCloseVote = closed::add)
    val initial = state.value
    val button = composeRule.onNodeWithText("Close vote").assertIsDisplayed()
    button.performClick()
    val oldClose =
        checkNotNull(button.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action)
    composeRule.runOnIdle {
      assertEquals(listOf(vote.uid), closed)
      state.value = VotesUiState.Error
      oldClose()
      assertEquals(listOf(vote.uid), closed)
      state.value = initial
    }
    composeRule.onNodeWithText("Close vote").performClick()
    composeRule.runOnIdle { assertEquals(listOf(vote.uid, vote.uid), closed) }
  }

  @Test
  fun staleCreationActionExplainsLostWritabilityAndWorksAfterRecovery() {
    var writable = true
    var creations = 0
    controlledList(canWrite = { writable }, onCreateVote = { creations++ })
    val button = composeRule.onNodeWithText("New vote").assertIsDisplayed()
    val click = checkNotNull(button.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
    composeRule.runOnIdle {
      click()
      assertEquals(1, creations)
      writable = false
      click()
      assertEquals(1, creations)
    }
    val message = RuntimeEnvironment.getApplication().getString(R.string.vote_write_unavailable)
    composeRule.onNodeWithText(message).assertIsDisplayed()
    composeRule.runOnIdle {
      writable = true
      click()
      assertEquals(2, creations)
    }
  }

  @Test
  fun staleOwnerCallbackAndSuspendedConfirmationRecheckWritability() {
    val trip = votingTestTrip().copy(endDate = Timestamp(4102444800L, 0))
    backend.tripOwnerIds["trip"] = "alex"
    val gate = CompletableDeferred<Trip?>()
    var holdRefresh = false
    var writable = true
    val repository =
        object : TripRepository by trips {
          override suspend fun getTrip(tripId: String): Trip? =
              if (holdRefresh) gate.await() else trip
        }
    controlledList(tripRepository = repository, canWrite = { writable })
    val oldOpen =
        checkNotNull(
            composeRule
                .onNodeWithText("Owner decides")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.OnClick)
                ?.action
        )
    composeRule.runOnIdle {
      writable = false
      oldOpen()
    }
    composeRule.onNodeWithText("Confirm decision").assertDoesNotExist()
    composeRule.runOnIdle { writable = true }
    composeRule.onNodeWithText("Owner decides").performClick()
    composeRule.onNode(hasText("Market") and isSelectable()).performClick()
    composeRule.runOnIdle { holdRefresh = true }
    composeRule.onNodeWithText("Confirm decision").performClick()
    composeRule.waitUntil { resolutionModel.state.value.refreshing }
    composeRule.runOnIdle {
      writable = false
      gate.complete(trip)
    }
    composeRule.waitUntil { !resolutionModel.state.value.submitting }
    composeRule.runOnIdle {
      assertNull(runBlocking { backend.getVote("trip", original.uid) }?.resolvedOptionId)
      writable = true
    }
    composeRule.onNodeWithText("Confirm decision").performClick()
    composeRule.waitUntil {
      runBlocking { backend.getVote("trip", original.uid) }?.resolvedOptionId == "a"
    }
  }

  @Test
  fun authorizationLossDismissesAnOpenRevoteDraft() {
    val state = controlledList()
    val initial = state.value as VotesUiState.Ready
    composeRule.onNodeWithText("Revote").performClick()
    composeRule.onNodeWithText("Start vote").assertIsDisplayed()
    composeRule.runOnIdle {
      state.value = initial.copy(activityState = TripActivityState.Invalidated.PERMISSION_DENIED)
    }
    composeRule.onNodeWithText("Start vote").assertDoesNotExist()
    composeRule.runOnIdle { state.value = initial }
    composeRule.onNodeWithText("Start vote").assertDoesNotExist()
    composeRule.onNodeWithText("Revote").performClick()
    composeRule.onNodeWithText("Start vote").assertIsDisplayed()
  }

  @Test
  fun confirmClickFromPreviousFrameRechecksCurrentBallotResult() {
    val state = controlledList()
    val initial = state.value as VotesUiState.Ready
    composeRule.onNodeWithText("Owner decides").performClick()
    composeRule.onNode(hasText("Market") and isSelectable()).performClick()
    val click =
        checkNotNull(
            composeRule
                .onNodeWithText("Confirm decision")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.OnClick)
                ?.action
        )
    composeRule.runOnIdle {
      state.value = initial.copy(finalSummaries = emptyMap())
      click()
      assertFalse(resolutionModel.state.value.submitting)
    }
    composeRule.onNodeWithText("Confirm decision").assertIsNotEnabled()
    composeRule
        .onNodeWithText("Tie actions are unavailable. Check the latest results.")
        .assertIsDisplayed()
  }

  @Test
  fun ownerDraftAndCancelSurviveEligibilityRefreshFailureUntilRetryRestoresConfirmation() {
    controlledList()
    composeRule.onNodeWithText("Owner decides").performClick()
    composeRule.onNode(hasText("Market") and isSelectable()).performClick()
    composeRule.runOnIdle {
      runBlocking { `when`(trips.getTrip("trip")).thenThrow(IllegalStateException("offline")) }
      resolutionModel.refreshEligibility()
    }
    composeRule
        .onNode(
            hasText("Unable to check vote-resolution permissions. Please retry.") and
                hasAnyAncestor(isDialog())
        )
        .assertIsDisplayed()
    composeRule.onNodeWithText("Confirm decision").assertIsNotEnabled()
    composeRule.onNodeWithText("Cancel").assertIsEnabled()
    composeRule.onNode(hasText("Market") and isSelectable()).assertIsSelected()
    composeRule.runOnIdle {
      runBlocking {
        doReturn(votingTestTrip().copy(endDate = Timestamp(4102444800L, 0)))
            .`when`(trips)
            .getTrip("trip")
      }
    }
    composeRule.onNode(hasText("Retry") and hasAnyAncestor(isDialog())).performClick()
    composeRule.onNodeWithText("Confirm decision").assertIsEnabled()
    composeRule.onNode(hasText("Market") and isSelectable()).assertIsSelected()
    composeRule.onNodeWithText("Cancel").performClick()
  }

  @Test
  fun confirmedExternalResolutionDelegationOrChangedOutcomeDismissesOwnerDialog() {
    val state = controlledList()
    val initial = state.value as VotesUiState.Ready
    for (external in
        listOf(
            initial.copy(closedVotes = listOf(original.copy(resolvedOptionId = "b"))),
            initial.copy(closedVotes = listOf(original.copy(nextRoundVoteId = "round2"))),
            initial.copy(
                finalSummaries =
                    mapOf(
                        original.uid to VoteResult(mapOf("a" to 2, "b" to 1, "c" to 0), setOf("a"))
                    )
            ),
        )) {
      composeRule.runOnIdle { state.value = initial }
      composeRule.onNodeWithText("Owner decides").performClick()
      composeRule.onNodeWithText("Confirm decision").assertIsNotEnabled()
      composeRule.onNode(hasText("Market") and isSelectable()).performClick()
      composeRule.runOnIdle { state.value = external }
      composeRule.onNodeWithText("Confirm decision").assertDoesNotExist()
    }
  }

  @Test
  fun eligibilityFailureIsVisibleAndRetryRestoresActionsWithoutBlockingVoteViewing() {
    runBlocking { `when`(trips.getTrip("trip")).thenReturn(null) }
    val opened = mutableListOf<String>()
    composeRule.setContent {
      RoamigoTheme {
        VotesRoute(backend, "trip", "alex", opened::add, {}, {}, tripRepository = trips)
      }
    }
    composeRule
        .onNodeWithText("Trip unavailable. Unable to check vote-resolution permissions.")
        .assertIsDisplayed()
    composeRule.onNodeWithText("Revote").assertDoesNotExist()
    composeRule.onNodeWithText("Dinner?").performClick()
    composeRule.runOnIdle {
      assertEquals(listOf("vote"), opened)
      runBlocking { `when`(trips.getTrip("trip")).thenThrow(IllegalStateException("offline")) }
    }
    composeRule.onNodeWithText("Retry").performClick()
    composeRule
        .onNodeWithText("Unable to check vote-resolution permissions. Please retry.")
        .assertIsDisplayed()
    composeRule.runOnIdle {
      runBlocking {
        doReturn(votingTestTrip().copy(endDate = Timestamp(4102444800L, 0)))
            .`when`(trips)
            .getTrip("trip")
      }
    }
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.onNodeWithText("Revote").assertIsDisplayed()
    composeRule.onNodeWithText("Owner decides").assertIsDisplayed()
  }

  @Test
  fun aCommittedRevoteDoesNotOpenAVotingDialogAfterWritabilityIsLost() {
    val started = CompletableDeferred<Vote>()
    val gate = CompletableDeferred<Unit>()
    var writable = true
    val opened = mutableListOf<String>()
    val repository =
        object : VoteRepository by backend {
          override suspend fun createRevote(vote: Vote) {
            started.complete(vote)
            gate.await()
            backend.createRevote(vote)
          }
        }
    composeRule.setContent {
      RoamigoTheme {
        VotesRoute(
            repository,
            "trip",
            "member",
            {},
            opened::add,
            {},
            tripRepository = trips,
            canWrite = { writable },
        )
      }
    }
    composeRule.onNodeWithText("Revote").performClick()
    composeRule.onNodeWithText("Start vote").performClick()
    composeRule.waitUntil { started.isCompleted }
    composeRule.runOnIdle {
      writable = false
      gate.complete(Unit)
    }
    composeRule.onNodeWithText("Start vote").assertDoesNotExist()
    composeRule.runOnIdle {
      val created = runBlocking { started.await() }
      assertEquals(created.uid, runBlocking { backend.getVote("trip", created.uid) }?.uid)
      assertTrue(opened.isEmpty())
    }
  }

  @Test
  fun cancellingRevoteRestoresScrolledListAndReopeningGetsAFreshDraft() {
    val preceding =
        (0..10).map {
          original.copy(uid = "live-$it", question = "Earlier vote $it", status = VoteStatus.OPEN)
        }
    backend.snapshots.value = Result.success(preceding + original)
    val calls = mutableListOf<Vote>()
    val opened = mutableListOf<String>()
    var fail = true
    val gate = CompletableDeferred<Unit>()
    lateinit var backDispatcher: OnBackPressedDispatcher
    val repository =
        object : VoteRepository by backend {
          override suspend fun createRevote(vote: Vote) {
            calls += vote
            if (fail) throw IllegalStateException("offline")
            gate.await()
            backend.createRevote(vote)
          }
        }
    composeRule.setContent {
      backDispatcher =
          checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
      RoamigoTheme {
        VotesRoute(
            repository,
            "trip",
            "member",
            {},
            opened::add,
            {},
            tripRepository = trips,
        )
      }
    }
    composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Revote"))
    composeRule.onNodeWithText("Revote").performClick()
    composeRule.runOnUiThread { backDispatcher.onBackPressed() }
    composeRule.onNodeWithText("Revote").assertIsDisplayed()
    composeRule.onNodeWithText("Earlier vote 0").assertDoesNotExist()
    composeRule.runOnIdle { assertTrue(calls.isEmpty()) }
    composeRule.onNodeWithText("Revote").performClick()
    composeRule.onNodeWithText("Start vote").performClick()
    composeRule.onNodeWithText("Unable to create the vote. Please try again.").assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Close").performClick()
    composeRule.onNodeWithText("Revote").assertIsDisplayed().performClick()
    composeRule.onNodeWithText("Unable to create the vote. Please try again.").assertDoesNotExist()
    composeRule.runOnIdle { fail = false }
    composeRule.onNodeWithText("Start vote").performClick()
    composeRule.onNodeWithContentDescription("Close").assertIsNotEnabled()
    composeRule.runOnUiThread { backDispatcher.onBackPressed() }
    composeRule.onNodeWithContentDescription("Close").assertIsNotEnabled()
    composeRule.onNodeWithTag(C.Tag.vote_submit).assertIsNotEnabled()
    composeRule.runOnIdle { gate.complete(Unit) }
    composeRule.runOnIdle {
      assertEquals(2, calls.size)
      assertNotEquals(calls[0].uid, calls[1].uid)
      assertEquals(listOf(calls[1].uid), opened)
    }
    composeRule.onNodeWithText("Start vote").assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(1, opened.size) }
  }

  private fun assertResolutionUnavailable(readOnly: Boolean, endDate: Timestamp) {
    runBlocking {
      `when`(trips.getTrip("trip"))
          .thenReturn(
              votingTestTrip().copy(endDate = endDate, memberIds = listOf("alex", "member"))
          )
    }
    composeRule.setContent {
      RoamigoTheme {
        VotesRoute(
            backend,
            "trip",
            "alex",
            {},
            {},
            {},
            readOnly = readOnly,
            tripRepository = trips,
        )
      }
    }
    composeRule.onNodeWithText("Tie · no final decision").assertIsDisplayed()
    composeRule.onNodeWithText("Revote").assertDoesNotExist()
    composeRule.onNodeWithText("Owner decides").assertDoesNotExist()
  }

  @Test
  fun readOnlyListNeverOffersResolution() =
      assertResolutionUnavailable(true, Timestamp(4102444800L, 0))

  @Test
  fun endedTripListNeverOffersResolution() = assertResolutionUnavailable(false, Timestamp(1, 0))

  @Test
  fun tiesStayResolvableOnTheTripsLastDayAsToldByTheGivenClock() {
    // The test trip ends on 19 October 2026, a day the system clock has already passed.
    val trip = votingTestTrip().copy(memberIds = listOf("alex", "member"))
    val lastDay = Clock.fixed(Instant.parse("2026-10-19T12:00:00Z"), ZoneOffset.UTC)
    runBlocking { `when`(trips.getTrip("trip")).thenReturn(trip) }
    composeRule.setContent {
      RoamigoTheme {
        VotesRoute(
            backend,
            "trip",
            "alex",
            {},
            {},
            {},
            tripRepository = trips,
            clock = lastDay,
        )
      }
    }

    composeRule.onNodeWithText("Revote").assertIsDisplayed()
  }

  @Test
  fun revoteOpensPrefilledCreateFlowAndPersistsOnlyAfterStart() {
    val created = mutableListOf<Vote>()
    val opened = mutableListOf<String>()
    val repository =
        object : VoteRepository by backend {
          override suspend fun createRevote(vote: Vote) {
            created += vote
          }
        }
    composeRule.setContent {
      RoamigoTheme {
        VotesRoute(
            repository,
            "trip",
            "member",
            {},
            opened::add,
            {},
            tripRepository = trips,
        )
      }
    }
    composeRule.onNodeWithText("Owner decides").assertDoesNotExist()
    composeRule.onNodeWithText("Revote").performClick()
    composeRule.onNodeWithText("Dinner?").assertIsNotEnabled()
    composeRule.onNodeWithText("Market").assertIsNotEnabled()
    composeRule.onNodeWithText("Restaurant").assertIsNotEnabled()
    composeRule.onNodeWithText("Pizza").assertDoesNotExist()
    composeRule.runOnIdle { assertTrue(created.isEmpty()) }
    composeRule.onNodeWithText("Start vote").performClick()
    composeRule.runOnIdle {
      val next = created.single()
      assertEquals("vote", next.parentVoteId)
      assertEquals(original.options.take(2), next.options)
      assertNotEquals(original.uid, next.uid)
      assertEquals(listOf(next.uid), opened)
    }
  }

  @Test
  fun revoteDraftRequiresCurrentBallotsAndStillRetriesTheSameCommittedRound() {
    val calls = mutableListOf<Vote>()
    val opened = mutableListOf<String>()
    var failEligibility = false
    val controlledTrips =
        object : TripRepository by trips {
          override suspend fun getTrip(tripId: String): Trip? {
            if (failEligibility) throw IllegalStateException("Permissions unavailable")
            return trips.getTrip(tripId)
          }
        }
    val repository =
        object : VoteRepository by backend {
          override suspend fun createRevote(vote: Vote) {
            calls += vote
            backend.createRevote(vote)
            if (calls.size == 1) throw IllegalStateException("Response lost")
          }
        }
    composeRule.setContent {
      RoamigoTheme {
        VotesRoute(
            repository,
            "trip",
            "member",
            {},
            opened::add,
            {},
            tripRepository = controlledTrips,
        )
      }
    }
    composeRule.onNodeWithText("Revote").performClick()
    composeRule.runOnIdle { failEligibility = true }
    composeRule.onNodeWithText("Start vote").performClick()
    composeRule
        .onNodeWithText("Unable to check vote-resolution permissions. Please retry.")
        .assertIsDisplayed()
    composeRule.runOnIdle {
      assertTrue(calls.isEmpty())
      failEligibility = false
    }
    composeRule.onNodeWithText("Retry").performClick()
    val source = backend.finalBallotSource("trip", "vote")
    composeRule.runOnIdle { source.value = Result.success(VoteSnapshotSource.CACHED) }
    composeRule.onNodeWithText("Start vote").performClick()
    composeRule
        .onNodeWithText("Final results need server confirmation. Try again once connected.")
        .assertIsDisplayed()
    composeRule.onNodeWithText("Unable to create the vote. Please try again.").assertDoesNotExist()
    composeRule.onNodeWithText("Dinner?").assertIsDisplayed()
    composeRule.onNodeWithText("Market").assertIsDisplayed()
    composeRule.onNodeWithText("Restaurant").assertIsDisplayed()
    composeRule.runOnIdle { assertTrue(calls.isEmpty()) }

    val originalBallots = runBlocking { backend.observeBallots("trip", "vote").first() }
    composeRule.runOnIdle {
      source.value = Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
      backend.emitBallots("trip", "vote", originalBallots.take(1))
    }
    composeRule.onNodeWithText("Start vote").performClick()
    composeRule
        .onNodeWithText("The tie changed. Return to Votes to check the latest results.")
        .assertIsDisplayed()
    composeRule.runOnIdle {
      assertTrue(calls.isEmpty())
      backend.emitBallots("trip", "vote", originalBallots)
    }
    composeRule.onNodeWithText("Start vote").performClick()
    composeRule.onNodeWithText("Unable to create the vote. Please try again.").assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(1, calls.size) }
    composeRule.runOnIdle { source.value = Result.success(VoteSnapshotSource.CACHED) }
    composeRule.onNodeWithText("Start vote").performClick()
    composeRule.runOnIdle {
      assertEquals(2, calls.size)
      assertEquals(calls[0], calls[1])
      assertEquals(listOf(calls[0].uid), opened)
    }
  }

  @Test
  fun previousFrameRevoteRejectsAMissingSourceAndRecoversWithTheTie() {
    val state = controlledList()
    val available = state.value
    val revote = composeRule.onNodeWithText("Revote").assertIsDisplayed()
    val click = checkNotNull(revote.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
    composeRule.runOnIdle {
      state.value = VotesUiState.Error
      click()
      assertNull(resolutionModel.state.value.revoteSource)
      state.value = available
    }
    composeRule
        .onNodeWithText("Tie actions are unavailable. Check the latest results.")
        .assertIsDisplayed()
    revote.performClick()
    composeRule.runOnIdle {
      assertEquals(original.uid, resolutionModel.state.value.revoteSource?.uid)
    }
  }

  @Test
  fun previousFrameCloseRechecksTheCurrentVoteAndAuthorization() {
    val vote = interactionVote()
    val available =
        VotesUiState.Ready(
            listOf(vote),
            emptyList(),
            liveSummaries = mapOf(vote.uid to LiveVoteSummary(emptyMap(), false, true)),
        )
    val model = mock(VotesViewModel::class.java)
    var current: VotesUiState.Ready? = available
    `when`(model.uiState).thenReturn(MutableStateFlow<VotesUiState>(available))
    `when`(model.hintVisible).thenReturn(MutableStateFlow(false))
    `when`(model.stateForVote(vote.uid)).thenAnswer { current }
    val closed = mutableListOf<String>()
    val opened = mutableListOf<String>()
    composeRule.setContent {
      RoamigoTheme {
        VotesRoute(
            backend,
            "trip",
            "alex",
            opened::add,
            opened::add,
            {},
            tripRepository = trips,
            onCloseVote = closed::add,
            votesViewModelFactory = viewModelFactory { initializer { model } },
        )
      }
    }
    val button = composeRule.onNodeWithTag(C.Tag.closeVote(vote.uid)).assertIsDisplayed()
    val click = checkNotNull(button.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
    val voteAction = composeRule.onNodeWithTag(C.Tag.voteAction(vote.uid))
    val open = checkNotNull(voteAction.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
    composeRule.runOnIdle {
      open()
      click()
      assertEquals(listOf(vote.uid), closed)
      current = null
      click()
      current = available.copy(activityState = TripActivityState.Invalidated.PERMISSION_DENIED)
      click()
      open()
      assertEquals(listOf(vote.uid), opened)
      assertEquals(listOf(vote.uid), closed)
      current = available
      click()
      assertEquals(listOf(vote.uid, vote.uid), closed)
    }
  }

  @Test
  fun ownerSelectsTiedOptionAndConfirmsWithoutChangingBallotCounts() {
    val calls = mutableListOf<String>()
    val serverDecision = CompletableDeferred<Unit>()
    val repository =
        object : VoteRepository by backend {
          override suspend fun resolveByOwner(
              tripId: String,
              voteId: String,
              optionId: String,
              userId: String,
          ) {
            calls += optionId
            serverDecision.await()
            backend.snapshots.value =
                Result.success(
                    listOf(original.copy(resolvedOptionId = optionId, resolvedByUserId = userId))
                )
          }
        }
    composeRule.setContent {
      RoamigoTheme { VotesRoute(repository, "trip", "alex", {}, {}, {}, tripRepository = trips) }
    }
    composeRule.onNodeWithText("Revote").assertIsDisplayed()
    composeRule.onNodeWithText("Owner decides").performClick()
    composeRule.onNodeWithText("Confirm decision").assertIsNotEnabled()
    composeRule.onNode(hasText("Pizza") and isSelectable()).assertDoesNotExist()
    // The modal shows only tied choices; selecting does not write.
    composeRule.onNode(hasText("Market") and isSelectable()).performClick()
    composeRule.runOnIdle { assertTrue(calls.isEmpty()) }
    val source = backend.finalBallotSource("trip", "vote")
    composeRule.runOnIdle { source.value = Result.success(VoteSnapshotSource.PENDING_WRITES) }
    composeRule.onNodeWithText("Confirm decision").assertIsNotEnabled()
    composeRule.onNode(hasText("Market") and isSelectable()).assertIsSelected()
    composeRule.runOnIdle { source.value = Result.success(VoteSnapshotSource.SERVER_CONFIRMED) }
    composeRule.onNodeWithText("Confirm decision").assertIsEnabled().performClick()
    composeRule.onNodeWithText("Confirm decision").assertIsNotEnabled()
    composeRule.onNodeWithText("Revote").assertDoesNotExist()
    composeRule.runOnIdle { serverDecision.complete(Unit) }
    composeRule.onNodeWithText("Owner decided").assertIsDisplayed()
    composeRule.onNodeWithText("Decided · Market").assertIsDisplayed()
    composeRule.onNodeWithText("Revote").assertDoesNotExist()
    composeRule.onNodeWithText("Owner decides").assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(
          listOf("a", "b"),
          kotlinx.coroutines
              .runBlocking { backend.observeBallots("trip", "vote").first() }
              .map { it.optionId },
      )
    }
    composeRule.runOnIdle { assertEquals(listOf("a"), calls) }
  }
}
