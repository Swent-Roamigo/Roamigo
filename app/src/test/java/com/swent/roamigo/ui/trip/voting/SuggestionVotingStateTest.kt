// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.voting

import androidx.lifecycle.ViewModelStore
import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import com.swent.roamigo.model.trip.activity.ActivitySnapshotSource
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.model.trip.activity.newSuggestionPair
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteSnapshot
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.ui.trip.TripActivityObservation
import com.swent.roamigo.ui.trip.TripActivityState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SuggestionVotingStateTest {
  private val dispatcher = StandardTestDispatcher()
  private val store = ViewModelStore()
  private val pair =
      ActivityDraft("Visit EPFL", null, TripLocation(46.52, 6.57, "EPFL"), null, null)
          .newSuggestionPair(
              "trip",
              "epfl",
              initialSuggestionVoteId("epfl"),
              "owner",
              Timestamp(1, 0),
          )
  private val activity = pair.activity
  private val open = pair.vote
  private val closed = open.copy(status = VoteStatus.CLOSED, winningOptionId = "YES")
  private val ordinary = interactionVote()
  private val backend = InMemoryVoteRepository(listOf(closed, ordinary))
  private val votesSource = MutableStateFlow(VoteSnapshotSource.UNKNOWN)
  private val repository: VoteRepository =
      object : VoteRepository by backend {
        override fun observeVoteSnapshots(tripId: String) =
            backend.observeVotes(tripId).combine(votesSource) { votes, source ->
              VoteSnapshot(votes, source)
            }
      }

  private class SharedActivities : TripActivityObservation {
    override val activityState = MutableStateFlow<TripActivityState>(TripActivityState.Loading)

    override fun retryActivities() {
      activityState.value = TripActivityState.Retrying(activityState.value.snapshot)
    }
  }

  private val activityObservation = SharedActivities()
  private lateinit var model: VotesViewModel

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  private fun TestScope.observe(
      userId: String = "member",
      source: VoteRepository = repository,
  ): Job {
    model = VotesViewModel(source, "trip", userId, activityObservation = activityObservation)
    store.put("votes-$userId", model)
    return subscribe()
  }

  private fun TestScope.subscribe() =
      backgroundScope.launch(dispatcher) { model.uiState.collect {} }

  private fun activitySnapshot(source: ActivitySnapshotSource, vararg activities: Activity) =
      ActivitySnapshot(activities.toList(), source)

  private fun showActivity(source: ActivitySnapshotSource, vararg activities: Activity) {
    activityObservation.activityState.value =
        TripActivityState.Current(activitySnapshot(source, *activities))
  }

  private fun setVotes(vararg votes: Vote) {
    backend.snapshots.value = Result.success(votes.toList())
  }

  private fun setFinalSource(vote: Vote, source: VoteSnapshotSource) {
    backend.finalBallotSource("trip", vote.uid).value = Result.success(source)
  }

  private fun ballots(vararg options: String) = options.mapIndexed { index, choice ->
    VoteBallot(if (index == 0) "member" else "member-$index", choice, Timestamp(2, 0))
  }

  private fun confirm(vote: Vote = closed, vararg options: String) {
    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED, activity)
    votesSource.value = VoteSnapshotSource.SERVER_CONFIRMED
    setFinalSource(vote, VoteSnapshotSource.SERVER_CONFIRMED)
    backend.emitBallots("trip", vote.uid, ballots(*options))
  }

  private fun ready() = model.uiState.value as VotesUiState.Ready

  private fun row() = ready().suggestionVoting.suggestions.single()

  private fun assertOutcome(expected: SuggestionOutcome) {
    assertEquals(expected, row().outcome)
    assertEquals(expected == SuggestionOutcome.APPROVED, row().meetsConversionApproval)
    assertEquals(
        expected == SuggestionOutcome.APPROVED || expected == SuggestionOutcome.REJECTED,
        row().hasVerifiedOutcome,
    )
  }

  @Test
  fun openSuggestionUsesExistingLiveSummaryAndOrdinaryVotePresentation() = runTest {
    setVotes(open, ordinary)
    confirm(open, "YES")
    observe()
    runCurrent()
    assertOutcome(SuggestionOutcome.OPEN)
    assertEquals(open, row().currentRound)
    assertEquals(activity, row().activity)
    assertEquals(setOf(open.uid, ordinary.uid), ready().liveVotes.map { it.uid }.toSet())
    assertEquals(setOf(open.uid), ready().suggestionVoting.suggestionVoteIds)
    assertEquals(mapOf("YES" to 1, "NO" to 0), ready().liveSummaries.getValue(open.uid).counts)
    assertTrue(ready().liveSummaries.getValue(open.uid).hasPersistedBallot)
    assertEquals(0, ready().liveSummaries.getValue(ordinary.uid).counts.getValue("a"))
    assertEquals(1, backend.activeObservers)
    assertEquals(1, activityObservation.activityState.subscriptionCount.value)
    assertEquals(mapOf(open.uid to 1, ordinary.uid to 1), backend.ballotObserverStarts)
  }

  @Test
  fun independentlyConfirmingAllThreeInputsEstablishesApproval() = runTest {
    showActivity(ActivitySnapshotSource.CACHED, activity)
    votesSource.value = VoteSnapshotSource.CACHED
    setFinalSource(closed, VoteSnapshotSource.CACHED)
    backend.emitBallots("trip", closed.uid, ballots("YES"))
    observe()
    runCurrent()
    assertOutcome(SuggestionOutcome.AWAITING_DATA)

    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED, activity)
    runCurrent()
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    votesSource.value = VoteSnapshotSource.SERVER_CONFIRMED
    runCurrent()
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    setFinalSource(closed, VoteSnapshotSource.SERVER_CONFIRMED)
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)
  }

  private fun <Source> TestScope.assertMetadataLossAndRecovery(
      unconfirmed: List<Source>,
      confirmed: Source,
      update: (Source) -> Unit,
  ) {
    confirm(closed, "YES")
    observe()
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)
    for (source in unconfirmed) {
      update(source)
      runCurrent()
      assertOutcome(SuggestionOutcome.AWAITING_DATA)
      update(confirmed)
      runCurrent()
      assertOutcome(SuggestionOutcome.APPROVED)
    }
    assertEquals(listOf("trip"), backend.observedTrips)
    assertEquals(mapOf(closed.uid to 1, ordinary.uid to 1), backend.ballotObserverStarts)
  }

  @Test
  fun activityMetadataLossRevokesApprovalWithoutRestartingListeners() = runTest {
    assertMetadataLossAndRecovery(
        listOf(ActivitySnapshotSource.CACHED, ActivitySnapshotSource.PENDING_WRITES),
        ActivitySnapshotSource.SERVER_CONFIRMED,
    ) {
      showActivity(it, activity)
    }
  }

  @Test
  fun voteMetadataLossRevokesApprovalWithoutRestartingListeners() = runTest {
    assertMetadataLossAndRecovery(
        listOf(VoteSnapshotSource.CACHED, VoteSnapshotSource.PENDING_WRITES),
        VoteSnapshotSource.SERVER_CONFIRMED,
    ) {
      votesSource.value = it
    }
  }

  @Test
  fun finalBallotMetadataLossRevokesApprovalWithoutRestartingListeners() = runTest {
    assertMetadataLossAndRecovery(
        listOf(VoteSnapshotSource.CACHED, VoteSnapshotSource.PENDING_WRITES),
        VoteSnapshotSource.SERVER_CONFIRMED,
    ) {
      setFinalSource(closed, it)
    }
  }

  @Test
  fun onlyConfirmedValidBallotsEstablishFinalOutcomes() = runTest {
    confirm(closed)
    observe()
    runCurrent()
    assertOutcome(SuggestionOutcome.NO_BALLOTS)
    for ((choices, outcome) in
        listOf(
            listOf("YES") to SuggestionOutcome.APPROVED,
            listOf("NO") to SuggestionOutcome.REJECTED,
            listOf("YES", "NO") to SuggestionOutcome.UNRESOLVED_TIE,
            listOf("YES", "unrelated") to SuggestionOutcome.INVALID_RESULT,
        )) {
      backend.emitBallots("trip", closed.uid, ballots(*choices.toTypedArray()))
      runCurrent()
      assertOutcome(outcome)
    }
    val yes = ballots("YES").single()
    for (malformed in listOf(listOf(yes, yes), listOf(yes.copy(userId = "")))) {
      backend.emitBallots("trip", closed.uid, malformed)
      runCurrent()
      assertOutcome(SuggestionOutcome.INVALID_RESULT)
    }
    assertEquals("YES", row().currentRound?.winningOptionId)
  }

  @Test
  fun ownerResolutionRequiresAConfirmedTieAndATiedChoice() = runTest {
    confirm(closed, "YES", "NO")
    observe()
    for ((choice, outcome) in
        listOf(
            "YES" to SuggestionOutcome.APPROVED,
            "NO" to SuggestionOutcome.REJECTED,
            "unknown" to SuggestionOutcome.INVALID_LINEAGE,
        )) {
      setVotes(closed.copy(resolvedOptionId = choice, resolvedByUserId = "owner"))
      runCurrent()
      assertOutcome(outcome)
    }
    setVotes(closed.copy(resolvedOptionId = "YES", resolvedByUserId = "owner"))
    for (choices in listOf(listOf("YES"), listOf("NO"), emptyList())) {
      backend.emitBallots("trip", closed.uid, ballots(*choices.toTypedArray()))
      runCurrent()
      assertOutcome(SuggestionOutcome.INVALID_RESULT)
    }
    assertEquals(1, backend.ballotObserverStarts[closed.uid])
  }

  @Test
  fun delegationUsesOnlyTheTerminalRoundAndRetainsHistoricalNavigation() = runTest {
    confirm(closed, "YES")
    observe()
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)

    val successor =
        open.copy(uid = "round-2", parentVoteId = open.uid, suggestionId = null, round = 2)
    val delegated = closed.copy(nextRoundVoteId = successor.uid)
    setVotes(delegated, successor)
    runCurrent()
    assertOutcome(SuggestionOutcome.OPEN)
    assertEquals(successor, row().currentRound)
    assertEquals(setOf(open.uid, successor.uid), ready().suggestionVoting.suggestionVoteIds)
    assertEquals(model.uiState.value, model.stateForVote(open.uid))
    assertEquals(model.uiState.value, model.stateForVote(successor.uid))

    val closedSuccessor = successor.copy(status = VoteStatus.CLOSED)
    setVotes(delegated, closedSuccessor)
    runCurrent()
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    assertTrue(ready().finalSummaries.getValue(open.uid).hasUniqueWinner)
    setFinalSource(closedSuccessor, VoteSnapshotSource.SERVER_CONFIRMED)
    backend.emitBallots("trip", successor.uid, ballots("YES", "NO"))
    runCurrent()
    assertOutcome(SuggestionOutcome.UNRESOLVED_TIE)

    val fork = successor.copy(uid = "fork")
    val cycle = closedSuccessor.copy(nextRoundVoteId = closed.uid)
    val changedOptions = closedSuccessor.copy(options = listOf(VoteOption("YES", "Yes")))
    for (incompatible in
        listOf(
            listOf(delegated),
            listOf(delegated, closedSuccessor, fork),
            listOf(delegated, cycle),
            listOf(delegated, changedOptions),
        )) {
      setVotes(*incompatible.toTypedArray())
      runCurrent()
      assertOutcome(SuggestionOutcome.INVALID_LINEAGE)
      assertNull(row().currentRound)
    }
  }

  @Test
  fun missingLinksAndConversionRemainNonActionable() = runTest {
    confirm(closed, "YES")
    observe()
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)
    val converted = activity.copy(activityType = ActivityType.ACCEPTED, startTime = Timestamp(3, 0))
    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED, converted)
    runCurrent()
    assertOutcome(SuggestionOutcome.CONVERTED)
    assertFalse(ready().allowsVoteAction(closed.uid, SuggestionOutcome.UNRESOLVED_TIE))
    assertEquals(closed, row().currentRound)
    for (source in listOf(ActivitySnapshotSource.CACHED, ActivitySnapshotSource.SERVER_CONFIRMED)) {
      showActivity(source)
      runCurrent()
      assertTrue(ready().suggestionVoting.suggestions.isEmpty())
      assertEquals(setOf(closed.uid), ready().suggestionVoting.votesWithoutLinkedActivity)
      assertEquals(
          source == ActivitySnapshotSource.SERVER_CONFIRMED,
          ready().suggestionVoting.linksConfirmed,
      )
    }
    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED, activity)
    setVotes()
    runCurrent()
    assertOutcome(SuggestionOutcome.INVALID_LINEAGE)
    assertTrue(ready().liveVotes.isEmpty())
    assertTrue(ready().closedVotes.isEmpty())
  }

  @Test
  fun failureWithSuggestionsAndNoVotesShowsTheExistingRetryState() = runTest {
    confirm(closed, "YES")
    setVotes()
    observe()
    runCurrent()
    assertOutcome(SuggestionOutcome.INVALID_LINEAGE)
    assertFalse(ready().hasVotes)
    backend.snapshots.value = Result.failure(IllegalStateException("offline"))
    runCurrent()
    assertEquals(VotesSyncState.FAILED, ready().syncState)
    assertEquals(activity, row().activity)
    assertOutcome(SuggestionOutcome.AWAITING_DATA)

    setVotes(closed)
    model.retry()
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)
  }

  @Test
  fun failureRetryAndResubscriptionClearObsoleteApprovalAndReuseSharedSource() = runTest {
    confirm(closed, "YES")
    observe()
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)
    for (state in
        listOf(
            TripActivityState.Failed(activityObservation.activityState.value.snapshot),
            TripActivityState.Unavailable(activityObservation.activityState.value.snapshot),
        )) {
      activityObservation.activityState.value = state
      runCurrent()
      assertOutcome(SuggestionOutcome.AWAITING_DATA)
    }
    activityObservation.retryActivities()
    runCurrent()
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED, activity)
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)

    backend.snapshots.value = Result.failure(IllegalStateException("offline"))
    runCurrent()
    assertEquals(VotesSyncState.FAILED, ready().syncState)
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    assertEquals(0, backend.activeObservers)
    assertEquals(0, activityObservation.activityState.subscriptionCount.value)
    setVotes(closed, ordinary)
    votesSource.value = VoteSnapshotSource.CACHED
    model.retry()
    runCurrent()
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    votesSource.value = VoteSnapshotSource.SERVER_CONFIRMED
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)

    // Clearing the navigation/account owner cancels both collectors and drops the derived state.
    store.clear()
    runCurrent()
    assertEquals(setOf(closed.uid), ready().suggestionVoting.suggestionVoteIds)
    assertTrue(ready().suggestionVoting.suggestions.isEmpty())
    assertEquals(0, activityObservation.activityState.subscriptionCount.value)
    setFinalSource(closed, VoteSnapshotSource.CACHED)
    observe("another-member")
    runCurrent()
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    assertEquals(1, backend.maximumObservers)
    assertEquals(1, activityObservation.activityState.subscriptionCount.value)
  }

  @Test
  fun sharedActivitiesEmittingFirstKeepLoadingUntilVotesOrSuggestionsArrive() = runTest {
    val firstVotes = CompletableDeferred<VoteSnapshot>()
    val delayed =
        object : VoteRepository by repository {
          override fun observeVoteSnapshots(tripId: String) = flow {
            emit(firstVotes.await())
            CompletableDeferred<Unit>().await()
          }
        }
    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED)
    observe(source = delayed)
    runCurrent()
    assertEquals(VotesUiState.Loading, model.uiState.value)

    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED, activity)
    runCurrent()
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    assertFalse(ready().hasVotes)

    firstVotes.complete(VoteSnapshot(listOf(open), VoteSnapshotSource.SERVER_CONFIRMED))
    runCurrent()
    assertEquals(listOf(open), ready().liveVotes)
    assertOutcome(SuggestionOutcome.OPEN)
  }

  @Test
  fun subscriberRestartAndAuthorizationInvalidationRevokeApproval() = runTest {
    val ordinaryClosed = ordinary.copy(uid = "ordinary-closed", status = VoteStatus.CLOSED)
    setVotes(closed, ordinary, ordinaryClosed)
    confirm(closed, "YES")
    val subscriber = observe()
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)
    subscriber.cancel()
    runCurrent()
    assertEquals(listOf(ordinary), ready().liveVotes)
    assertEquals(setOf(closed, ordinaryClosed), ready().closedVotes.toSet())
    assertEquals(setOf(closed.uid), ready().suggestionVoting.suggestionVoteIds)
    assertTrue(ready().finalSummaries.isEmpty())
    assertTrue(ready().suggestionVoting.suggestions.isEmpty())
    assertFalse(ready().allowsVoteAction(closed.uid, SuggestionOutcome.UNRESOLVED_TIE))
    votesSource.value = VoteSnapshotSource.PENDING_WRITES
    subscribe()
    runCurrent()
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    assertEquals(listOf(ordinary), ready().liveVotes)
    assertEquals(setOf(closed, ordinaryClosed), ready().closedVotes.toSet())
    votesSource.value = VoteSnapshotSource.SERVER_CONFIRMED
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)
    for (invalidated in TripActivityState.Invalidated.entries) {
      activityObservation.activityState.value = invalidated
      runCurrent()
      assertTrue(ready().suggestionVoting.suggestions.isEmpty())
      assertFalse(ready().allowsVoteAction(closed.uid, SuggestionOutcome.UNRESOLVED_TIE))
      showActivity(ActivitySnapshotSource.SERVER_CONFIRMED, activity)
      runCurrent()
      assertOutcome(SuggestionOutcome.APPROVED)
    }
    observe("")
    runCurrent()
    assertEquals(SuggestionVotingState(), ready().suggestionVoting)
  }

  @Test
  fun invalidationBeforeRestartedVoteSnapshotDisablesRetainedOrdinaryActions() = runTest {
    val snapshots = MutableSharedFlow<VoteSnapshot>()
    val delayed =
        object : VoteRepository by repository {
          override fun observeVoteSnapshots(tripId: String) = snapshots
        }
    val subscriber = observe(source = delayed)
    runCurrent()
    snapshots.emit(VoteSnapshot(listOf(ordinary), VoteSnapshotSource.SERVER_CONFIRMED))
    runCurrent()
    assertTrue(ready().allowsVoteAction(ordinary.uid, SuggestionOutcome.OPEN))

    subscriber.cancel()
    runCurrent()
    activityObservation.activityState.value = TripActivityState.Invalidated.PERMISSION_DENIED
    subscribe()
    runCurrent()
    assertEquals(listOf(ordinary), ready().liveVotes)
    assertFalse(ready().allowsVoteAction(ordinary.uid, SuggestionOutcome.OPEN))
    assertNull(model.stateForVote(ordinary.uid))
    snapshots.emit(VoteSnapshot(emptyList(), VoteSnapshotSource.CACHED))
    runCurrent()
    assertEquals(VoteSnapshotSource.CACHED, ready().voteSource)
    assertEquals(listOf(ordinary), ready().liveVotes)
    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED)
    snapshots.emit(VoteSnapshot(emptyList(), VoteSnapshotSource.SERVER_CONFIRMED))
    runCurrent()
    assertEquals(VotesUiState.Empty, model.uiState.value)
  }

  @Test
  fun retriesOnlyRestartObservationForAnUnconfirmedMissingTarget() = runTest {
    setVotes(ordinary, closed)
    votesSource.value = VoteSnapshotSource.CACHED
    observe()
    runCurrent()

    model.retry(ordinary.uid)
    model.retry(closed.uid)
    runCurrent()
    assertEquals(listOf("trip"), backend.observedTrips)

    val target = ordinary.copy(uid = "notification")
    votesSource.value = VoteSnapshotSource.SERVER_CONFIRMED
    runCurrent()
    model.retry(target.uid)
    runCurrent()
    assertEquals(listOf("trip"), backend.observedTrips)

    votesSource.value = VoteSnapshotSource.CACHED
    runCurrent()
    model.retry(target.uid)
    assertEquals(VotesSyncState.RETRYING, ready().syncState)
    model.retry(target.uid)
    runCurrent()
    assertEquals(listOf("trip", "trip"), backend.observedTrips)
    assertEquals(1, backend.maximumObservers)

    setVotes(ordinary, closed, target)
    runCurrent()
    assertNotNull(model.stateForVote(target.uid))
    assertEquals(VotesSyncState.SYNCED, ready().syncState)
  }

  @Test
  fun initiallyDeniedObservationKeepsLoadingAndAnEmptyCacheStaysUnconfirmed() = runTest {
    val snapshots = MutableSharedFlow<VoteSnapshot>()
    val delayed =
        object : VoteRepository by repository {
          override fun observeVoteSnapshots(tripId: String) = snapshots
        }
    activityObservation.activityState.value = TripActivityState.Invalidated.PERMISSION_DENIED
    observe(source = delayed)
    runCurrent()
    assertEquals(VotesUiState.Loading, model.uiState.value)

    snapshots.emit(VoteSnapshot(emptyList(), VoteSnapshotSource.CACHED))
    runCurrent()
    assertFalse(ready().hasVotes)
    assertEquals(VoteSnapshotSource.CACHED, ready().voteSource)
    assertEquals(TripActivityState.Invalidated.PERMISSION_DENIED, ready().activityState)

    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED)
    snapshots.emit(VoteSnapshot(listOf(ordinary), VoteSnapshotSource.SERVER_CONFIRMED))
    runCurrent()
    assertTrue(ready().allowsVoteAction(ordinary.uid, SuggestionOutcome.OPEN))
  }

  @Test
  fun unsubscribingWhileDeniedKeepsAuthorizationInvalidatedUntilRecovery() = runTest {
    setVotes(ordinary)
    val subscriber = observe()
    runCurrent()
    assertTrue(ready().allowsVoteAction(ordinary.uid, SuggestionOutcome.OPEN))
    activityObservation.activityState.value = TripActivityState.Invalidated.PERMISSION_DENIED
    runCurrent()
    subscriber.cancel()
    runCurrent()

    assertEquals(listOf(ordinary), ready().liveVotes)
    assertEquals(TripActivityState.Invalidated.PERMISSION_DENIED, ready().activityState)
    assertFalse(ready().allowsVoteAction(ordinary.uid, SuggestionOutcome.OPEN))
    assertEquals(0, backend.activeObservers)

    subscribe()
    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED)
    runCurrent()
    assertTrue(ready().allowsVoteAction(ordinary.uid, SuggestionOutcome.OPEN))
    assertEquals(1, backend.activeObservers)
  }

  @Test
  fun openVoteActionRequiresTheCurrentCoherentSuggestionEvenWithCachedData() = runTest {
    setVotes(open, ordinary)
    showActivity(ActivitySnapshotSource.CACHED, activity)
    observe()
    runCurrent()
    assertTrue(ready().allowsVoteAction(open.uid, SuggestionOutcome.OPEN))
    assertTrue(ready().allowsVoteAction(ordinary.uid, SuggestionOutcome.OPEN))
    activityObservation.retryActivities()
    runCurrent()
    assertEquals(open, row().currentRound)
    assertFalse(ready().allowsVoteAction(open.uid, SuggestionOutcome.OPEN))
    assertTrue(ready().allowsVoteAction(ordinary.uid, SuggestionOutcome.OPEN))
    val unlinked = activity.copy(uid = "unlinked", linkedVoteId = null)
    showActivity(ActivitySnapshotSource.CACHED, unlinked)
    runCurrent()
    assertFalse(ready().allowsVoteAction(open.uid, SuggestionOutcome.OPEN))
    assertTrue(ready().allowsVoteAction(ordinary.uid, SuggestionOutcome.OPEN))
    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED, activity)
    runCurrent()
    assertTrue(ready().allowsVoteAction(open.uid, SuggestionOutcome.OPEN))
  }

  @Test
  fun voteFailureWithoutRetainedDataOffersRetryAndRecoversSuggestionOnlyState() = runTest {
    setVotes()
    activityObservation.activityState.value = TripActivityState.Unavailable(null)
    observe()
    runCurrent()
    assertFalse(ready().hasVotes)
    assertTrue(ready().suggestionVoting.suggestions.isEmpty())

    backend.snapshots.value = Result.failure(IllegalStateException("offline"))
    runCurrent()
    assertEquals(VotesUiState.Error, model.uiState.value)

    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED, activity)
    setVotes()
    model.retry()
    runCurrent()
    assertFalse(ready().hasVotes)
    assertEquals(activity.uid, row().activity.uid)
  }

  @Test
  fun aRetainedOpenRoundIsBrowsableButCannotActUntilRetryRecovers() = runTest {
    setVotes(open, ordinary)
    showActivity(ActivitySnapshotSource.SERVER_CONFIRMED, activity)
    observe()
    runCurrent()
    assertTrue(ready().allowsVoteAction(open.uid, SuggestionOutcome.OPEN))

    backend.snapshots.value = Result.failure(IllegalStateException("offline"))
    runCurrent()
    assertEquals(open.uid, row().currentRound?.uid)
    assertFalse(ready().allowsVoteAction(open.uid, SuggestionOutcome.OPEN))
    assertTrue(ready().allowsVoteAction(ordinary.uid, SuggestionOutcome.OPEN))

    setVotes(open, ordinary)
    model.retry()
    runCurrent()
    assertTrue(ready().allowsVoteAction(open.uid, SuggestionOutcome.OPEN))
  }

  @Test
  fun completedVoteCollectionRevokesApprovalAndRetryStartsFreshObservers() = runTest {
    confirm(closed, "YES")
    val end = CompletableDeferred<Unit>()
    var starts = 0
    val finite =
        object : VoteRepository by repository {
          override fun observeVoteSnapshots(tripId: String) = flow {
            if (++starts == 1) {
              emit(VoteSnapshot(listOf(closed, ordinary), VoteSnapshotSource.SERVER_CONFIRMED))
              end.await()
            } else {
              repository.observeVoteSnapshots(tripId).collect { emit(it) }
            }
          }
        }
    observe(source = finite)
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)
    end.complete(Unit)
    runCurrent()
    assertEquals(VotesSyncState.FAILED, ready().syncState)
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    assertTrue(ready().finalSummaries.isEmpty())
    assertTrue(ready().finalBallotSources.isEmpty())
    assertEquals(0, activityObservation.activityState.subscriptionCount.value)
    assertEquals(mapOf(closed.uid to 0, ordinary.uid to 0), backend.activeBallotObservers)

    votesSource.value = VoteSnapshotSource.CACHED
    model.retry()
    runCurrent()
    assertOutcome(SuggestionOutcome.AWAITING_DATA)
    assertEquals(1, activityObservation.activityState.subscriptionCount.value)
    assertEquals(mapOf(closed.uid to 1, ordinary.uid to 1), backend.activeBallotObservers)
    votesSource.value = VoteSnapshotSource.SERVER_CONFIRMED
    runCurrent()
    assertOutcome(SuggestionOutcome.APPROVED)
    assertEquals(2, starts)
    assertEquals(mapOf(closed.uid to 2, ordinary.uid to 2), backend.ballotObserverStarts)
  }
}
