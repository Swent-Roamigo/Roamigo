// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import androidx.lifecycle.ViewModelStore
import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.voting.BallotSnapshot
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteSnapshot
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource.*
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.trip.voting.calculateVoteResult
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VotesViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val repository = InMemoryVoteRepository()
  private val store = ViewModelStore()
  private val subscribers = CoroutineScope(dispatcher + SupervisorJob())
  private lateinit var viewModel: VotesViewModel
  private val first = interactionVote().copy(uid = "first", creationTime = Timestamp(1, 0))
  private val second = interactionVote().copy(uid = "second", creationTime = Timestamp(2, 0))

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @After
  fun tearDown() {
    subscribers.cancel()
    store.clear()
    Dispatchers.resetMain()
  }

  private fun createViewModel(tripId: String = "trip") {
    viewModel = VotesViewModel(repository, tripId, "member")
    subscribers.launch { viewModel.uiState.collect() }
    store.put("votes", viewModel)
  }

  private fun ready() = viewModel.uiState.value as VotesUiState.Ready

  private class MemoryHintStore(var seen: Boolean = false) : VotesHintStore {
    override fun isSeen() = seen

    override fun markSeen() {
      seen = true
    }
  }

  @Test
  fun theHintCanBeShownAgainAfterItWasDismissedWithoutForgettingItWasSeen() = runTest {
    val hints = MemoryHintStore()
    viewModel = VotesViewModel(repository, "trip", "member", hints)
    store.put("votes", viewModel)
    viewModel.dismissHint()

    viewModel.showHint()

    assertTrue(viewModel.hintVisible.value)
    assertTrue(hints.seen)
  }

  @Test
  fun aReopenedHintSurvivesAResumeAndGoesWhenDismissedAgain() = runTest {
    val hints = MemoryHintStore()
    viewModel = VotesViewModel(repository, "trip", "member", hints)
    store.put("votes", viewModel)
    viewModel.dismissHint()
    viewModel.showHint()

    // The screen refreshes the hint on every resume.
    viewModel.refreshHint()
    assertTrue(viewModel.hintVisible.value)

    viewModel.dismissHint()
    viewModel.refreshHint()
    assertFalse(viewModel.hintVisible.value)
  }

  @Test
  fun showsTheHintUntilItIsDismissedAndRemembersThat() = runTest {
    val hints = MemoryHintStore()
    viewModel = VotesViewModel(repository, "trip", "member", hints)
    store.put("votes", viewModel)

    assertTrue(viewModel.hintVisible.value)

    viewModel.dismissHint()

    assertFalse(viewModel.hintVisible.value)
    assertTrue(hints.seen)
  }

  @Test
  fun aHintDismissedAndRememberedStaysHiddenInANewViewModel() = runTest {
    val hints = MemoryHintStore()
    viewModel = VotesViewModel(repository, "trip", "member", hints)
    store.put("votes", viewModel)
    viewModel.dismissHint()

    // The screen is recreated with the same store, as after a rotation or a new visit.
    store.clear()
    viewModel = VotesViewModel(repository, "trip", "member", hints)
    store.put("votes", viewModel)

    assertFalse(viewModel.hintVisible.value)
  }

  @Test
  fun comingBackHidesAHintThatWasDismissedInAnotherInstance() = runTest {
    val hints = MemoryHintStore()
    viewModel = VotesViewModel(repository, "trip", "member", hints)
    store.put("votes", viewModel)
    assertTrue(viewModel.hintVisible.value)

    hints.markSeen()
    viewModel.refreshHint()

    assertFalse(viewModel.hintVisible.value)
  }

  @Test
  fun comingBackNeverBringsBackAHintThatWasDismissedWhenSavingFailed() = runTest {
    val hints =
        object : VotesHintStore {
          override fun isSeen() = false

          override fun markSeen() = Unit
        }
    viewModel = VotesViewModel(repository, "trip", "member", hints)
    store.put("votes", viewModel)
    viewModel.dismissHint()

    viewModel.refreshHint()

    assertFalse(viewModel.hintVisible.value)
  }

  @Test
  fun doesNotShowTheHintOnceItWasSeen() = runTest {
    viewModel = VotesViewModel(repository, "trip", "member", MemoryHintStore(seen = true))
    store.put("votes", viewModel)

    assertFalse(viewModel.hintVisible.value)
  }

  @Test
  fun identicalCollectionSnapshotsKeepAllBallotListenersAndRealtimeCounts() = runTest {
    val repeat = CompletableDeferred<Unit>()
    val source =
        object : VoteRepository by repository {
          override fun observeVoteSnapshots(tripId: String) = flow {
            emit(VoteSnapshot(listOf(first, second), UNKNOWN))
            repeat.await()
            emit(VoteSnapshot(listOf(first.copy(), second.copy()), UNKNOWN))
            awaitCancellation()
          }
        }
    viewModel = VotesViewModel(source, "trip", "member")
    store.put("votes", viewModel)
    subscribers.launch { viewModel.uiState.collect() }
    runCurrent()
    assertEquals(mapOf(first.uid to 1, second.uid to 1), repository.ballotObserverStarts)
    repeat.complete(Unit)
    runCurrent()
    assertEquals(mapOf(first.uid to 1, second.uid to 1), repository.ballotObserverStarts)
    repository.snapshots.value = Result.success(listOf(first, second))
    repository.submitBallot("trip", first.uid, VoteBallot("member", "a", Timestamp(1, 0)))
    runCurrent()
    assertEquals(1, ready().liveSummaries.getValue(first.uid).counts["a"])
  }

  @Test
  fun closingMovesVoteToClosedWithFreshFinalResultsWithoutRefresh() = runTest {
    setSource(first.uid, SERVER_CONFIRMED)
    repository.snapshots.value = Result.success(listOf(first))
    createViewModel()
    runCurrent()
    assertEquals(listOf(first), ready().liveVotes)
    repository.closeVote("trip", first.uid)
    runCurrent()
    assertTrue(ready().liveVotes.isEmpty())
    assertEquals(listOf(first.copy(status = VoteStatus.CLOSED)), ready().closedVotes)
    assertTrue(ready().liveSummaries.isEmpty())
    assertEquals(mapOf("a" to 0, "b" to 0), ready().finalSummaries.getValue(first.uid).counts)
    assertTrue(ready().finalSummaries.getValue(first.uid).hasNoVotes)
    assertEquals(1, repository.activeBallotObservers[first.uid])
    assertEquals(2, repository.ballotObserverStarts[first.uid])
  }

  @Test
  fun liveSummaryIncludesZeroCountsAndMovesBallotsWithoutRefresh() = runTest {
    repository.snapshots.value = Result.success(listOf(first))
    createViewModel()
    runCurrent()
    fun summary() = ready().liveSummaries.getValue(first.uid)
    assertEquals(mapOf("a" to 0, "b" to 0), summary().counts)
    assertFalse(summary().hasPersistedBallot)
    repository.submitBallot(
        "trip",
        first.uid,
        VoteBallot("other", "a", Timestamp(1, 0)),
    )
    runCurrent()
    assertEquals(mapOf("a" to 1, "b" to 0), summary().counts)
    assertFalse(summary().hasPersistedBallot)
    val ballotModel = VoteViewModel(repository, "trip", first.uid, "member")
    store.put("ballot", ballotModel)
    runCurrent()
    ballotModel.selectOption("a")
    ballotModel.submitVote()
    runCurrent()
    assertEquals(mapOf("a" to 2, "b" to 0), summary().counts)
    assertTrue(summary().hasPersistedBallot)
    ballotModel.selectOption("b")
    ballotModel.submitVote()
    runCurrent()
    assertEquals(mapOf("a" to 1, "b" to 1), summary().counts)
    assertTrue(summary().hasPersistedBallot)
  }

  @Test
  fun completedMembershipListenerRevokesAccessEvenWithoutProfileLookup() = runTest {
    var subscriptions = 0
    val finish = CompletableDeferred<Unit>()
    val ids = setOf("member", "other")
    val source =
        object : VoteRepository by repository {
          override fun observeConfirmedMemberIds(tripId: String) = flow {
            subscriptions++
            emit(ids)
            finish.await()
          }
        }
    val trip = VoterProfileSource.Trip()
    val model = VoterProfilesViewModel(source, "trip", "member", trip)
    store.put("profiles", model)
    subscribers.launch { model.access.collect() }
    runCurrent()
    assertNull(model.access.value)
    trip.members.value = emptyMap()
    runCurrent()
    assertEquals(VoterProfilesViewModel.Access(ids), model.access.value)

    assertEquals(1, subscriptions)
    finish.complete(Unit)
    runCurrent()
    assertNull(model.access.value)
  }

  @Test
  fun lookupFailureKeepsConfirmedAccessButListenerFailureClearsRecoveredProfiles() = runTest {
    val source = InteractionVoteRepository()
    val login = User("member", "Mia", null)
    val users =
        object : UserRepository by FakeUserRepository(login) {
          override suspend fun getUsers(userIds: Set<String>): List<User> {
            if ("other" in userIds) error("Lookup unavailable")
            return listOf(login)
          }
        }
    val model = VoterProfilesViewModel(source, "trip", login.uid, VoterProfileSource.Detail(users))
    store.put("profiles", model)
    subscribers.launch { model.access.collect() }
    source.members.value = Result.success(setOf("other"))
    runCurrent()
    assertNull(model.access.value)

    val ids = setOf(login.uid, "other")
    source.members.value = Result.success(ids)
    runCurrent()
    assertEquals(VoterProfilesViewModel.Access(ids), model.access.value)
    source.members.value = Result.success(setOf(login.uid))
    runCurrent()
    assertEquals("Mia", model.access.value?.profiles?.get(login.uid)?.displayName)

    source.members.value = Result.failure(IllegalStateException("Membership unavailable"))
    runCurrent()
    assertNull(model.access.value)
  }

  @Test
  fun membershipLossCancelsProfileLoadingAndDiscardsAccess() = runTest {
    val source = InteractionVoteRepository()
    val login = User("member", "Mia", null)
    val lookup = CompletableDeferred<List<User>>()
    val requests = mutableListOf<Set<String>>()
    val users =
        object : UserRepository by FakeUserRepository(login) {
          override suspend fun getUsers(userIds: Set<String>): List<User> {
            requests.add(userIds)
            return lookup.await()
          }
        }
    val model = VoterProfilesViewModel(source, "trip", login.uid, VoterProfileSource.Detail(users))
    store.put("profiles", model)
    val job = subscribers.launch { model.access.collect() }
    runCurrent()
    assertNull(model.access.value)
    val ids = setOf("member", "other")
    source.members.value = Result.success(ids)
    runCurrent()
    assertEquals(listOf(ids), requests)
    assertNull(model.access.value)
    source.members.value = Result.success(null)
    runCurrent()
    lookup.complete(listOf(login, User("other", " ", null), User("outsider", "Leo", null)))
    runCurrent()
    assertNull(model.access.value)
    source.members.value = Result.success(ids)
    runCurrent()
    assertEquals(setOf("member"), model.access.value?.profiles?.keys)
    job.cancel()
    runCurrent()
    assertNull(model.access.value)
    assertEquals(0, source.members.subscriptionCount.value)
  }

  @Test
  fun completedLiveListenerClearsAttributionAndKeepsLastCounts() = runTest {
    val finish = CompletableDeferred<Unit>()
    val ballot = VoteBallot("member", "a", Timestamp(1, 0))
    val source =
        object : VoteRepository by repository {
          override fun observeBallotSnapshots(tripId: String, voteId: String) = flow {
            emit(BallotSnapshot(listOf(ballot), SERVER_CONFIRMED))
            finish.await()
          }
        }
    repository.snapshots.value = Result.success(listOf(first))
    viewModel = VotesViewModel(source, "trip", "member")
    store.put("votes", viewModel)
    subscribers.launch { viewModel.uiState.collect() }
    fun summary() = ready().liveSummaries.getValue(first.uid)
    runCurrent()
    assertEquals(mapOf("member" to "a"), summary().optionByVoter)

    finish.complete(Unit)
    runCurrent()
    assertEquals(VotesSyncState.FAILED, ready().syncState)
    assertNull(summary().optionByVoter)
    assertEquals(1, summary().counts["a"])
  }

  @Test
  fun voterChoicesAreScopedToConfirmedRoundsAndClearedAfterFailure() = runTest {
    val parent = first.copy(status = VoteStatus.CLOSED, nextRoundVoteId = second.uid)
    val child = second.copy(round = 2, parentVoteId = first.uid)
    repository.snapshots.value = Result.success(listOf(parent, child))
    val votes =
        object : VoteRepository by repository {
          override fun observeBallotSnapshots(tripId: String, voteId: String) =
              repository.observeFinalBallotSnapshots(tripId, voteId)
        }
    for (vote in listOf(parent, child)) {
      repository.emitBallots(
          "trip",
          vote.uid,
          listOf(VoteBallot("member", if (vote == parent) "a" else "b", Timestamp(1, 0))),
      )
      repository.finalBallotSource("trip", vote.uid).value = Result.success(SERVER_CONFIRMED)
    }
    viewModel = VotesViewModel(votes, "trip", "member")
    store.put("votes", viewModel)
    subscribers.launch { viewModel.uiState.collect() }
    runCurrent()
    fun current() = ready().liveSummaries.getValue(child.uid)
    assertEquals(mapOf("member" to "a"), ready().finalSummaries.getValue(parent.uid).optionByVoter)
    assertEquals(mapOf("member" to "b"), current().optionByVoter)
    repository.submitBallot("trip", child.uid, VoteBallot("member", "a", Timestamp(2, 0)))
    runCurrent()
    assertEquals(mapOf("member" to "a"), current().optionByVoter)
    repository.finalBallotSource("trip", child.uid).value = Result.success(CACHED)
    runCurrent()
    assertNull(current().optionByVoter)
    repository.finalBallotSource("trip", child.uid).value = Result.success(SERVER_CONFIRMED)
    runCurrent()
    assertNotNull(current().optionByVoter)
    repository.snapshots.value = Result.failure(IllegalStateException("denied"))
    runCurrent()
    assertNull(current().optionByVoter)
    assertEquals(1, current().counts["a"])
    assertTrue(ready().finalSummaries.isEmpty())
  }

  @Test
  fun ballotObserversFollowAllVotesAndStopWithLastSubscriber() = runTest {
    repository.snapshots.value = Result.success(listOf(first, second))
    createViewModel()
    runCurrent()
    assertEquals(mapOf(first.uid to 1, second.uid to 1), repository.activeBallotObservers)
    repository.snapshots.value = Result.success(listOf(second.copy(status = VoteStatus.CLOSED)))
    runCurrent()
    assertEquals(0, repository.activeBallotObservers[first.uid])
    assertEquals(1, repository.activeBallotObservers[second.uid])
    repository.snapshots.value = Result.success(listOf(first))
    runCurrent()
    assertEquals(1, repository.activeBallotObservers[first.uid])
    subscribers.cancel()
    runCurrent()
    assertEquals(0, repository.activeObservers)
    assertTrue(repository.activeBallotObservers.values.all { it == 0 })
  }

  @Test
  fun closedSummariesReuseResultModelAndPersistedUserBallotForAllOutcomes() = runTest {
    val winner = first.copy(status = VoteStatus.CLOSED)
    val tied = second.copy(status = VoteStatus.CLOSED)
    val empty = winner.copy(uid = "empty")
    listOf(winner, tied, empty).forEach { setSource(it.uid, SERVER_CONFIRMED) }
    repository.snapshots.value = Result.success(listOf(winner, tied, empty))
    repository.emitBallots(
        "trip",
        winner.uid,
        listOf(
            VoteBallot("member", "a", Timestamp(1, 0)),
            VoteBallot("other", "a", Timestamp(1, 0)),
        ),
    )
    repository.emitBallots(
        "trip",
        tied.uid,
        listOf(
            VoteBallot("other", "a", Timestamp(1, 0)),
            VoteBallot("third", "b", Timestamp(1, 0)),
        ),
    )
    createViewModel()
    runCurrent()
    val results = ready().finalSummaries
    assertEquals(mapOf("a" to 2, "b" to 0), results.getValue(winner.uid).counts)
    assertEquals(setOf("a"), results.getValue(winner.uid).winningOptionIds)
    assertEquals("a", results.getValue(winner.uid).currentUserOptionId)
    assertTrue(results.getValue(tied.uid).isTie)
    assertEquals(setOf("a", "b"), results.getValue(tied.uid).winningOptionIds)
    assertNull(results.getValue(tied.uid).currentUserOptionId)
    assertTrue(results.getValue(empty.uid).hasNoVotes)
    assertEquals(mapOf("a" to 0, "b" to 0), results.getValue(empty.uid).counts)
    assertTrue(ready().liveSummaries.isEmpty())
    assertEquals(listOf(winner), ready().decidedVotes)
    assertEquals(listOf(tied, empty), ready().unresolvedClosedVotes)
    assertTrue(repository.activeBallotObservers.values.all { it == 1 })
  }

  @Test
  fun closureWaitsForFreshSnapshotRatherThanAnnouncingOldLeaderAndAcceptsLateUpdates() = runTest {
    val finalSnapshot = CompletableDeferred<Unit>()
    var closing = false
    val source =
        object : VoteRepository by repository {
          override fun observeFinalBallotSnapshots(tripId: String, voteId: String) = flow {
            if (closing && voteId == first.uid) finalSnapshot.await()
            repository.observeBallots(tripId, voteId).collect {
              emit(BallotSnapshot(it, SERVER_CONFIRMED))
            }
          }
        }
    repository.snapshots.value = Result.success(listOf(first, second))
    repository.emitBallots("trip", first.uid, listOf(VoteBallot("member", "a", Timestamp(1, 0))))
    viewModel = VotesViewModel(source, "trip", "member")
    store.put("votes", viewModel)
    subscribers.launch { viewModel.uiState.collect() }
    runCurrent()
    assertEquals(1, ready().liveSummaries.getValue(first.uid).counts["a"])
    closing = true
    repository.closeVote("trip", first.uid)
    runCurrent()
    assertEquals(listOf(second), ready().liveVotes)
    assertEquals(listOf(first.copy(status = VoteStatus.CLOSED)), ready().closedVotes)
    assertFalse(ready().liveSummaries.containsKey(first.uid))
    assertFalse(ready().finalSummaries.containsKey(first.uid))
    assertTrue(ready().decidedVotes.isEmpty())
    assertEquals(listOf(first.copy(status = VoteStatus.CLOSED)), ready().unresolvedClosedVotes)
    assertEquals(1, repository.ballotObserverStarts[second.uid])
    val finalBallots =
        listOf(
            VoteBallot("member", "b", Timestamp(2, 0)),
            VoteBallot("other", "b", Timestamp(2, 0)),
        )
    repository.emitBallots("trip", first.uid, finalBallots)
    finalSnapshot.complete(Unit)
    runCurrent()
    val result = ready().finalSummaries.getValue(first.uid)
    assertEquals(mapOf("a" to 0, "b" to 2), result.counts)
    assertEquals(setOf("b"), result.winningOptionIds)
    assertEquals("b", result.currentUserOptionId)
    assertEquals(listOf(first.copy(status = VoteStatus.CLOSED)), ready().decidedVotes)
    assertTrue(ready().unresolvedClosedVotes.isEmpty())
    repository.emitBallots(
        "trip",
        first.uid,
        finalBallots + VoteBallot("last", "a", Timestamp(2, 0)),
    )
    runCurrent()
    assertEquals(mapOf("a" to 1, "b" to 2), ready().finalSummaries.getValue(first.uid).counts)
    assertEquals(1, repository.activeBallotObservers[first.uid])
    assertEquals(1, repository.activeBallotObservers[second.uid])
    store.clear()
    runCurrent()
    assertTrue(repository.activeBallotObservers.values.all { it == 0 })
  }

  private fun setSource(voteId: String, source: VoteSnapshotSource) {
    repository.finalBallotSource("trip", voteId).value = Result.success(source)
  }

  @Test
  fun finalMetadataAloneRemovesAndRestoresTieEligibilityWithoutRestarting() = runTest {
    val closed = first.copy(status = VoteStatus.CLOSED)
    repository.snapshots.value = Result.success(listOf(closed))
    repository.emitBallots(
        "trip",
        first.uid,
        listOf(
            VoteBallot("member", "a", Timestamp(1, 0)),
            VoteBallot("other", "b", Timestamp(1, 0)),
        ),
    )
    setSource(first.uid, CACHED)
    createViewModel()

    for (source in
        listOf(
            CACHED,
            SERVER_CONFIRMED,
            CACHED,
            SERVER_CONFIRMED,
            PENDING_WRITES,
            SERVER_CONFIRMED,
            UNKNOWN,
            SERVER_CONFIRMED,
        )) {
      setSource(first.uid, source)
      runCurrent()
      assertEquals(source, ready().finalBallotSources[first.uid])
      assertEquals(source == SERVER_CONFIRMED, ready().finalSummaries.containsKey(first.uid))
      assertEquals(source == SERVER_CONFIRMED, ready().confirmedTie(first.uid) != null)
      assertEquals(1, repository.ballotObserverStarts[first.uid])
    }
  }

  @Test
  fun confirmedTieRequiresACurrentClosedVoteAndTiedResult() {
    val closed = first.copy(status = VoteStatus.CLOSED)
    val other = second.copy(status = VoteStatus.CLOSED)
    val tie =
        calculateVoteResult(
            closed.options,
            listOf(
                VoteBallot("one", "a", Timestamp(1, 0)),
                VoteBallot("two", "b", Timestamp(1, 0)),
            ),
        )
    val current =
        VotesUiState.Ready(
            emptyList(),
            listOf(other, closed),
            finalSummaries = mapOf(closed.uid to tie),
        )
    assertNull(VotesUiState.Loading.confirmedTie(closed.uid))
    assertNull(current.confirmedTie("missing"))
    assertNull(
        current
            .copy(finalSummaries = mapOf(closed.uid to VoteResult(emptyMap(), emptySet())))
            .confirmedTie(closed.uid)
    )
  }

  @Test
  fun completedVoteCollectionReleasesBallotListenersAndRetryRequiresNewConfirmation() = runTest {
    val closed = first.copy(status = VoteStatus.CLOSED)
    val end = CompletableDeferred<Unit>()
    var starts = 0
    val source =
        object : VoteRepository by repository {
          override fun observeVoteSnapshots(tripId: String) = flow {
            emit(VoteSnapshot(listOf(closed, second), UNKNOWN))
            if (++starts == 1) end.await() else awaitCancellation()
          }
        }
    setSource(first.uid, SERVER_CONFIRMED)
    viewModel = VotesViewModel(source, "trip", "member")
    store.put("votes", viewModel)
    subscribers.launch { viewModel.uiState.collect() }
    runCurrent()
    assertTrue(ready().finalSummaries.getValue(first.uid).hasNoVotes)
    assertEquals(mapOf(first.uid to 1, second.uid to 1), repository.activeBallotObservers)

    end.complete(Unit)
    runCurrent()
    assertEquals(VotesSyncState.FAILED, ready().syncState)
    assertTrue(ready().finalSummaries.isEmpty())
    assertTrue(ready().finalBallotSources.isEmpty())
    assertEquals(mapOf(first.uid to 0, second.uid to 0), repository.activeBallotObservers)

    setSource(first.uid, CACHED)
    viewModel.retry()
    runCurrent()
    assertTrue(ready().finalSummaries.isEmpty())
    assertEquals(CACHED, ready().finalBallotSources[first.uid])
    setSource(first.uid, SERVER_CONFIRMED)
    runCurrent()
    assertTrue(ready().finalSummaries.getValue(first.uid).hasNoVotes)
    assertEquals(mapOf(first.uid to 2, second.uid to 2), repository.ballotObserverStarts)
    assertEquals(mapOf(first.uid to 1, second.uid to 1), repository.activeBallotObservers)
  }

  @Test
  fun emptyBallotsAndListenerFailureRequireNewConfirmationAfterRetryAndResubscription() = runTest {
    repository.snapshots.value = Result.success(listOf(first.copy(status = VoteStatus.CLOSED)))
    setSource(first.uid, SERVER_CONFIRMED)
    viewModel = VotesViewModel(repository, "trip", "member")
    store.put("votes", viewModel)
    val collector = subscribers.launch { viewModel.uiState.collect() }
    runCurrent()
    assertTrue(ready().finalSummaries.getValue(first.uid).hasNoVotes)
    repository.finalBallotSource("trip", first.uid).value =
        Result.failure(IllegalStateException("Offline"))
    runCurrent()
    assertEquals(VotesSyncState.FAILED, ready().syncState)
    assertTrue(ready().finalSummaries.isEmpty())
    assertTrue(ready().finalBallotSources.isEmpty())
    assertEquals(0, repository.activeBallotObservers[first.uid])

    setSource(first.uid, CACHED)
    viewModel.retry()
    assertTrue(ready().finalSummaries.isEmpty())
    runCurrent()
    assertEquals(CACHED, ready().finalBallotSources[first.uid])
    assertTrue(ready().finalSummaries.isEmpty())
    setSource(first.uid, SERVER_CONFIRMED)
    runCurrent()
    assertTrue(ready().finalSummaries.getValue(first.uid).hasNoVotes)

    collector.cancel()
    runCurrent()
    assertTrue(ready().finalSummaries.isEmpty())
    assertTrue(ready().finalBallotSources.isEmpty())
    assertEquals(0, repository.activeBallotObservers[first.uid])
    setSource(first.uid, CACHED)
    subscribers.launch { viewModel.uiState.collect() }
    runCurrent()
    assertEquals(3, repository.ballotObserverStarts[first.uid])
    assertTrue(ready().finalSummaries.isEmpty())
  }

  @Test
  fun changingClosedOptionsAndRemovingVoteDiscardItsPriorResult() = runTest {
    val closed = first.copy(status = VoteStatus.CLOSED)
    val updated =
        closed.copy(options = listOf(VoteOption("b", "Restaurant"), VoteOption("c", "Cafe")))
    val nextListener = CompletableDeferred<Unit>()
    var starts = 0
    val source =
        object : VoteRepository by repository {
          override fun observeFinalBallotSnapshots(tripId: String, voteId: String) = flow {
            if (++starts > 1) nextListener.await()
            repository.observeFinalBallotSnapshots(tripId, voteId).collect { emit(it) }
          }
        }
    setSource(first.uid, SERVER_CONFIRMED)
    repository.snapshots.value = Result.success(listOf(closed, second))
    repository.emitBallots("trip", first.uid, listOf(VoteBallot("member", "a", Timestamp(1, 0))))
    viewModel = VotesViewModel(source, "trip", "member")
    store.put("votes", viewModel)
    subscribers.launch { viewModel.uiState.collect() }
    runCurrent()
    assertEquals(listOf(closed), ready().decidedVotes)

    repository.snapshots.value = Result.success(listOf(updated, second))
    runCurrent()
    assertEquals(listOf(updated), ready().closedVotes)
    assertTrue(ready().finalSummaries.isEmpty())
    assertTrue(ready().finalBallotSources.isEmpty())
    assertEquals(0, repository.activeBallotObservers[first.uid])
    nextListener.complete(Unit)
    runCurrent()
    assertEquals(mapOf("b" to 0, "c" to 0), ready().finalSummaries.getValue(first.uid).counts)

    repository.snapshots.value = Result.success(listOf(second))
    runCurrent()
    assertTrue(ready().finalSummaries.isEmpty())
    assertTrue(ready().finalBallotSources.isEmpty())
    assertEquals(0, repository.activeBallotObservers[first.uid])
    assertEquals(1, repository.ballotObserverStarts[second.uid])
  }

  @Test
  fun remoteClosureWithTieStaysOutsideDecidedWithoutChangingOpenVoteGrouping() = runTest {
    setSource(first.uid, SERVER_CONFIRMED)
    repository.snapshots.value = Result.success(listOf(first, second))
    repository.emitBallots(
        "trip",
        first.uid,
        listOf(
            VoteBallot("member", "a", Timestamp(1, 0)),
            VoteBallot("other", "b", Timestamp(1, 0)),
        ),
    )
    createViewModel()
    runCurrent()
    repository.closeVote("trip", first.uid)
    runCurrent()
    assertEquals(listOf(second), ready().liveVotes)
    assertTrue(ready().decidedVotes.isEmpty())
    assertEquals(listOf(first.copy(status = VoteStatus.CLOSED)), ready().unresolvedClosedVotes)
    assertTrue(ready().finalSummaries.getValue(first.uid).isTie)
    assertEquals(1, repository.ballotObserverStarts[second.uid])
    assertEquals(1, repository.activeBallotObservers[first.uid])
  }

  @Test
  fun addingOrEditingOtherVotesDoesNotRestartExistingBallotListeners() = runTest {
    setSource(first.uid, SERVER_CONFIRMED)
    repository.snapshots.value = Result.success(listOf(first.copy(status = VoteStatus.CLOSED)))
    createViewModel()
    runCurrent()
    repository.createVote(second)
    runCurrent()
    repository.snapshots.value =
        Result.success(
            repository.snapshots.value.getOrThrow().map { it.copy(question = "Updated ${it.uid}") }
        )
    runCurrent()
    assertEquals(mapOf(first.uid to 1, second.uid to 1), repository.ballotObserverStarts)
    assertEquals(2, ready().liveVotes.size + ready().closedVotes.size)
    assertEquals(setOf(first.uid), ready().finalSummaries.keys)
  }

  @Test
  fun noSubscribersMeansNoRepositoryListeners() = runTest {
    viewModel = VotesViewModel(repository, "trip", "member")
    store.put("votes", viewModel)
    runCurrent()
    assertEquals(0, repository.activeObservers)
    assertTrue(repository.activeBallotObservers.isEmpty())
  }

  @Test
  fun resubscribingRestoresFreshCountsWithoutOverlappingListeners() = runTest {
    repository.snapshots.value = Result.success(listOf(first))
    viewModel = VotesViewModel(repository, "trip", "member")
    store.put("votes", viewModel)
    val firstCollector = subscribers.launch { viewModel.uiState.collect() }
    runCurrent()
    firstCollector.cancel()
    runCurrent()
    assertEquals(0, repository.activeObservers)
    assertEquals(0, repository.activeBallotObservers[first.uid])
    repository.submitBallot("trip", first.uid, VoteBallot("member", "b", Timestamp(1, 0)))
    subscribers.launch { viewModel.uiState.collect() }
    runCurrent()
    assertEquals(mapOf("a" to 0, "b" to 1), ready().liveSummaries.getValue(first.uid).counts)
    assertEquals(1, repository.activeObservers)
    assertEquals(1, repository.maximumObservers)
    assertEquals(1, repository.activeBallotObservers[first.uid])
  }

  @Test
  fun startsLoadingAndDoesNotSelectBeforeFirstSnapshot() = runTest {
    createViewModel()
    assertEquals("trip", viewModel.tripId)
    assertEquals(VotesUiState.Loading, viewModel.uiState.value)
    assertNull(viewModel.stateForVote("first"))
  }

  @Test
  fun emptySnapshotShowsEmptyAndKeepsObservationActive() = runTest {
    createViewModel()
    runCurrent()
    assertEquals(VotesUiState.Empty, viewModel.uiState.value)
    assertEquals(listOf("trip"), repository.observedTrips)
    assertEquals(1, repository.activeObservers)
    assertNull(viewModel.stateForVote("first"))
  }

  @Test
  fun observesOnlyTheCurrentTripAndDisplaysMultipleVotes() = runTest {
    repository.snapshots.value = Result.success(listOf(first, second, first.copy(tripId = "other")))
    createViewModel()
    runCurrent()
    assertEquals(listOf(second, first), ready().liveVotes)
    assertTrue(ready().closedVotes.isEmpty())
    assertEquals(VotesSyncState.SYNCED, ready().syncState)
    assertEquals(listOf("trip"), repository.observedTrips)
    assertTrue(repository.lookups.isEmpty())
    assertTrue(repository.submissions.isEmpty())
  }

  @Test
  fun observesTheSuppliedTripInsteadOfAStoredDefault() = runTest {
    val other = first.copy(tripId = "other")
    repository.snapshots.value = Result.success(listOf(first, other))
    createViewModel("other")
    runCurrent()
    assertEquals(listOf(other), ready().liveVotes)
    assertEquals(listOf("other"), repository.observedTrips)
  }

  @Test
  fun creationAppearsAutomaticallyFromEmptyWithoutRefreshing() = runTest {
    createViewModel()
    runCurrent()
    repository.createVote(first)
    runCurrent()
    assertEquals(listOf(first), ready().liveVotes)
    repository.createVote(second)
    runCurrent()
    assertEquals(listOf(second, first), ready().liveVotes)
    assertEquals(listOf("trip"), repository.observedTrips)
  }

  @Test
  fun changedAndRemovedVotesReplaceTheSnapshotIncludingReturningToEmpty() = runTest {
    repository.snapshots.value = Result.success(listOf(first, second))
    createViewModel()
    runCurrent()
    val updated = first.copy(question = "Updated question", status = VoteStatus.CLOSED)
    repository.snapshots.value = Result.success(listOf(updated))
    runCurrent()
    assertTrue(ready().liveVotes.isEmpty())
    assertEquals(listOf(updated), ready().closedVotes)
    assertNull(viewModel.stateForVote(second.uid))
    repository.snapshots.value = Result.success(emptyList())
    runCurrent()
    assertEquals(VotesUiState.Empty, viewModel.uiState.value)
  }

  @Test
  fun groupsByStatusAndSortsByFullTimestampThenVoteId() = runTest {
    val older = first.copy(uid = "older", creationTime = Timestamp(1, 1))
    val a = first.copy(uid = "a", creationTime = Timestamp(1, 2))
    val b = a.copy(uid = "b")
    val oldClosed = older.copy(uid = "oldClosed", status = VoteStatus.CLOSED)
    val newClosed = second.copy(status = VoteStatus.CLOSED)
    repository.snapshots.value = Result.success(listOf(b, oldClosed, older, newClosed, a))
    createViewModel()
    runCurrent()
    assertEquals(listOf(a, b, older), ready().liveVotes)
    assertEquals(listOf(newClosed, oldClosed), ready().closedVotes)
  }

  @Test
  fun initialObservationFailureShowsErrorAndRetryRestartsOnce() = runTest {
    repository.snapshots.value = Result.failure(IllegalStateException("Unavailable"))
    createViewModel()
    runCurrent()
    assertEquals(VotesUiState.Error, viewModel.uiState.value)
    assertNull(viewModel.stateForVote("first"))
    assertEquals(0, repository.activeObservers)
    repository.snapshots.value = Result.success(listOf(first))
    viewModel.retry()
    viewModel.retry()
    assertEquals(VotesUiState.Loading, viewModel.uiState.value)
    runCurrent()
    assertEquals(listOf(first), ready().liveVotes)
    assertEquals(listOf("trip", "trip"), repository.observedTrips)
    assertEquals(1, repository.maximumObservers)
  }

  @Test
  fun failureAfterEmptyOffersInitialErrorAndCanRetryToEmpty() = runTest {
    createViewModel()
    runCurrent()
    repository.snapshots.value = Result.failure(IllegalStateException("Unavailable"))
    runCurrent()
    assertEquals(VotesUiState.Error, viewModel.uiState.value)
    repository.snapshots.value = Result.success(emptyList())
    viewModel.retry()
    runCurrent()
    assertEquals(VotesUiState.Empty, viewModel.uiState.value)
  }

  @Test
  fun failureAfterReadyKeepsLatestContentAndRetryRetainsItUntilNewSnapshot() = runTest {
    repository.snapshots.value = Result.success(listOf(first))
    createViewModel()
    runCurrent()
    repository.snapshots.value = Result.success(listOf(first, second))
    runCurrent()
    repository.snapshots.value = Result.failure(IllegalStateException("Unavailable"))
    runCurrent()
    assertEquals(listOf(second, first), ready().liveVotes)
    assertEquals(VotesSyncState.FAILED, ready().syncState)
    assertEquals(viewModel.uiState.value, viewModel.stateForVote(first.uid))
    viewModel.retry()
    viewModel.retry()
    assertEquals(listOf(second, first), ready().liveVotes)
    assertEquals(VotesSyncState.RETRYING, ready().syncState)
    repository.snapshots.value = Result.success(listOf(second))
    runCurrent()
    assertEquals(listOf(second), ready().liveVotes)
    assertEquals(VotesSyncState.SYNCED, ready().syncState)
    assertEquals(1, repository.maximumObservers)
  }

  @Test
  fun retryFailureKeepsThePreviousReadySnapshot() = runTest {
    repository.snapshots.value = Result.success(listOf(first))
    createViewModel()
    runCurrent()
    repository.snapshots.value = Result.failure(IllegalStateException("Unavailable"))
    runCurrent()
    viewModel.retry()
    runCurrent()
    assertEquals(listOf(first), ready().liveVotes)
    assertEquals(VotesSyncState.FAILED, ready().syncState)
    assertEquals(0, repository.activeObservers)
  }

  @Test
  fun retryOutsideFailureDoesNotStartAdditionalObservation() = runTest {
    createViewModel()
    viewModel.retry()
    runCurrent()
    viewModel.retry()
    repository.snapshots.value = Result.success(listOf(first))
    runCurrent()
    viewModel.retry()
    runCurrent()
    assertEquals(listOf("trip"), repository.observedTrips)
    assertEquals(1, repository.activeObservers)
  }

  @Test
  fun selectsOpenAndClosedVotesButRejectsUnknownIds() = runTest {
    repository.snapshots.value =
        Result.success(listOf(first, second.copy(status = VoteStatus.CLOSED)))
    createViewModel()
    runCurrent()
    assertEquals(viewModel.uiState.value, viewModel.stateForVote(first.uid))
    assertEquals(viewModel.uiState.value, viewModel.stateForVote(second.uid))
    assertNull(viewModel.stateForVote("missing"))
  }

  @Test
  fun clearingViewModelCancelsObservationWithoutAnError() = runTest {
    repository.snapshots.value = Result.success(listOf(first))
    createViewModel()
    runCurrent()
    store.clear()
    runCurrent()
    assertEquals(0, repository.activeObservers)
    assertTrue(repository.activeBallotObservers.values.all { it == 0 })
    assertEquals(VotesSyncState.SYNCED, ready().syncState)
  }

  @Test
  fun cancellationIsNotReportedAsAnObservationError() = runTest {
    repository.snapshots.value = Result.failure(CancellationException("Cancelled"))
    createViewModel()
    runCurrent()
    assertEquals(VotesUiState.Loading, viewModel.uiState.value)
    assertEquals(0, repository.activeObservers)
  }
}
