// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import androidx.lifecycle.ViewModelStore
import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.voting.BallotSnapshot
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource.*
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.trip.voting.calculateVoteResult
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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

internal fun interactionVote() =
    Vote(
        "vote",
        "trip",
        "Dinner?",
        listOf(VoteOption("a", "Market"), VoteOption("b", "Restaurant")),
        "owner",
        VoteStatus.OPEN,
        Timestamp(0, 0),
        null,
        null,
    )

@OptIn(ExperimentalCoroutinesApi::class)
class VoteViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val repository = InteractionVoteRepository()
  private val store = ViewModelStore()
  private lateinit var viewModel: VoteViewModel
  private val now = Instant.parse("2026-10-14T10:00:00Z")

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  private fun createViewModel() {
    viewModel =
        VoteViewModel(repository, "trip", "vote", "member", Clock.fixed(now, ZoneOffset.UTC))
    store.put("vote", viewModel)
  }

  private fun ready() = viewModel.uiState.value as VoteUiState.Ready

  private fun assertClosedResult() {
    val closed = viewModel.uiState.value as VoteUiState.Closed
    assertEquals(repository.vote, closed.vote)
    assertEquals(VoteStatus.CLOSED, closed.vote.status)
    assertEquals(SERVER_CONFIRMED, closed.source)
    assertEquals(
        calculateVoteResult(closed.vote.options, repository.ballots.value, "member"),
        closed.result,
    )
  }

  private fun ballot(optionId: String) = VoteBallot("member", optionId, Timestamp(1, 0))

  private fun TestScope.openConfirmation(
      vote: Vote = interactionVote().copy(createdByUserId = "member"),
      source: VoteRepository = repository,
  ) {
    repository.vote = vote
    repository.liveSource.value = SERVER_CONFIRMED
    viewModel = VoteViewModel(source, vote.tripId, vote.uid, "member", observeParticipation = true)
    store.put("vote", viewModel)
    runCurrent()
  }

  private fun TestScope.confirmMembers(vararg ids: String) {
    repository.members.value = Result.success(ids.toSet())
    runCurrent()
  }

  @Test
  fun payloadOnlyRepositoryKeepsClosingAvailableWithoutParticipation() = runTest {
    val vote = interactionVote()
    val backend = InMemoryVoteRepository(listOf(vote))
    backend.emitBallots(vote.tripId, vote.uid, listOf(ballot("a")))
    viewModel =
        VoteViewModel(
            backend,
            vote.tripId,
            vote.uid,
            vote.createdByUserId,
            observeParticipation = true,
        )
    store.put("vote", viewModel)
    runCurrent()
    assertNull(ready().missingVoters)
    assertEquals(1, ready().voteCounts["a"])
    assertTrue(ready().canClose)
  }

  @Test
  fun closeConfirmationCountsConfirmedBallotsWithoutExposingVoterChoices() = runTest {
    openConfirmation()
    confirmMembers("member", "other", "third")
    repository.ballots.value = listOf(ballot("a"), ballot("b").copy(userId = "other"))
    runCurrent()

    assertEquals(mapOf("a" to 1, "b" to 1), ready().voteCounts)
    assertEquals(1, ready().missingVoters)
    assertNull(ready().optionByVoter)
  }

  @Test
  fun confirmationTracksCurrentMembersWithoutDroppingFormerBallots() = runTest {
    openConfirmation()
    assertNull(ready().missingVoters)
    assertTrue(ready().canClose)
    confirmMembers()
    assertNull(ready().missingVoters)
    confirmMembers("member", "other", "third")
    assertEquals(3, ready().missingVoters)
    repository.ballots.value = listOf(ballot("a"), ballot("b").copy(userId = "other"))
    runCurrent()
    assertEquals(1, ready().missingVoters)
    confirmMembers("member", "third")
    assertEquals(1, ready().missingVoters)
    assertEquals(mapOf("a" to 1, "b" to 1), ready().voteCounts)
    confirmMembers("member")
    assertNull(ready().missingVoters)
    confirmMembers("third")
    assertNull(ready().missingVoters)
  }

  @Test
  fun revoteUsesOnlySelectedRoundAndReleasesBothListeners() = runTest {
    openConfirmation(
        interactionVote()
            .copy(uid = "new", parentVoteId = "vote", round = 2, createdByUserId = "member")
    )
    confirmMembers("member")
    assertEquals("new", repository.ballotRound)
    assertEquals(1, ready().missingVoters)
    assertEquals(1, repository.activeObservers)
    assertEquals(1, repository.members.subscriptionCount.value)
    val atDisposal = ready()
    store.clear()
    runCurrent()
    assertEquals(0, repository.activeObservers)
    assertEquals(0, repository.members.subscriptionCount.value)
    confirmMembers("member", "other")
    assertEquals(atDisposal, ready())
    repository.ballots.value = listOf(ballot("a"))
    runCurrent()
    assertEquals(atDisposal, ready())
  }

  @Test
  fun changedVoteRevokesParticipationAndCreatorAccessBeforeReplacementBallots() = runTest {
    openConfirmation()
    confirmMembers("member")
    assertEquals(1, ready().missingVoters)
    val gate = CompletableDeferred<Unit>()
    repository.observationGate = gate
    repository.vote = interactionVote().copy(createdByUserId = "other")
    runCurrent()
    assertNull(ready().missingVoters)
    assertFalse(ready().canClose)
    assertEquals(0, repository.members.subscriptionCount.value)
    gate.complete(Unit)
    runCurrent()
    assertEquals(repository.vote, ready().vote)
    assertFalse(ready().canClose)
    assertNull(ready().missingVoters)
  }

  @Test
  fun confirmationRequiresBothSourcesAndPreservesDraftAcrossMetadataChanges() = runTest {
    repository.ballots.value = listOf(ballot("a"))
    openConfirmation()
    confirmMembers("member", "other")
    viewModel.selectOption("b")
    val original = ready()
    assertEquals("b", original.selectedOptionId)
    assertEquals(1, original.missingVoters)
    for (source in listOf(CACHED, PENDING_WRITES, UNKNOWN)) {
      repository.liveSource.value = source
      runCurrent()
      assertEquals(original.copy(missingVoters = null), ready())
      repository.liveSource.value = SERVER_CONFIRMED
      runCurrent()
      assertEquals(original, ready())
    }
    repository.members.value = Result.success(null)
    runCurrent()
    assertEquals(original.copy(missingVoters = null), ready())
    confirmMembers("member", "other")
    assertEquals(original, ready())
  }

  @Test
  fun malformedBallotsHideParticipationButPreserveOrdinaryCounts() = runTest {
    openConfirmation()
    confirmMembers("member", "other")
    assertEquals(2, ready().missingVoters)
    val unknown = ballot("unknown").copy(userId = "former")
    for (bad in listOf(ballot("a"), ballot("a").copy(userId = " "), unknown)) {
      repository.ballots.value = listOf(ballot("a"), bad)
      runCurrent()
      assertNull(ready().missingVoters)
      val count = if (bad == unknown) 1 else 2
      assertEquals(mapOf("a" to count, "b" to 0), ready().voteCounts)
      assertTrue(ready().canClose)
    }
  }

  @Test
  fun membershipFailureClearsCountButDoesNotBlockClosing() = runTest {
    openConfirmation()
    confirmMembers("member")
    assertEquals(1, ready().missingVoters)
    repository.members.value = Result.failure(IllegalStateException())
    runCurrent()
    assertNull(ready().missingVoters)
    viewModel.closeVote()
    runCurrent()
    assertEquals(1, repository.closeCalls)
    assertEquals(VoteStatus.CLOSED, repository.vote?.status)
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
    viewModel = VoteViewModel(source, "trip", "vote", "member")
    store.put("vote", viewModel)
    runCurrent()
    assertEquals(mapOf("member" to "a"), ready().optionByVoter)

    finish.complete(Unit)
    runCurrent()
    assertEquals(VoteSyncState.Failed, ready().syncState)
    assertNull(ready().optionByVoter)
    assertEquals(1, ready().voteCounts["a"])
  }

  @Test
  fun completedBallotListenerRevokesParticipationAndRequiresRetry() = runTest {
    val finish = CompletableDeferred<Unit>()
    val source =
        object : VoteRepository by repository {
          override fun observeBallotSnapshots(tripId: String, voteId: String) = flow {
            emit(BallotSnapshot(emptyList(), SERVER_CONFIRMED))
            finish.await()
          }
        }
    openConfirmation(source = source)
    confirmMembers("member")
    assertEquals(1, ready().missingVoters)
    finish.complete(Unit)
    runCurrent()
    assertNull(ready().missingVoters)
    assertEquals(VoteSyncState.Failed, ready().syncState)
    assertFalse(ready().canClose)
  }

  @Test
  fun ballotFailureClearsParticipationUntilSuccessfulRetry() = runTest {
    openConfirmation()
    confirmMembers("member")
    assertEquals(1, ready().missingVoters)
    repository.observationFailure = IllegalStateException()
    repository.ballots.value = listOf(ballot("a"))
    runCurrent()
    assertNull(ready().missingVoters)
    assertFalse(ready().canClose)
    assertEquals(0, repository.members.subscriptionCount.value)
    repository.observationFailure = null
    confirmMembers("member", "other", "third")
    viewModel.retryLoad()
    runCurrent()
    assertTrue(ready().canClose)
    assertEquals(2, ready().missingVoters)
  }

  @Test
  fun submissionRechecksEligibilityAfterSuspendedVoteLookup() = runTest {
    var writable = true
    var lookupGate: CompletableDeferred<Unit>? = null
    val gatedRepository =
        object : VoteRepository by repository {
          override suspend fun getVote(tripId: String, voteId: String): Vote? {
            lookupGate?.await()
            return repository.getVote(tripId, voteId)
          }
        }
    viewModel = VoteViewModel(gatedRepository, "trip", "vote", "member", canWrite = { writable })
    store.put("vote", viewModel)
    runCurrent()
    viewModel.selectOption("a")
    writable = false
    viewModel.submitVote()
    runCurrent()
    assertEquals(VoteSubmissionState.Failed, ready().submissionState)
    assertTrue(repository.calls.isEmpty())
    writable = true
    val gate = CompletableDeferred<Unit>()
    lookupGate = gate
    viewModel.submitVote()
    runCurrent()
    assertEquals(VoteSubmissionState.Submitting, ready().submissionState)
    writable = false
    gate.complete(Unit)
    runCurrent()
    assertEquals(VoteSubmissionState.Failed, ready().submissionState)
    assertTrue(repository.calls.isEmpty())
    writable = true
    viewModel.submitVote()
    runCurrent()
    assertEquals("a", repository.calls.single().third.optionId)
  }

  @Test
  fun creatorCannotCloseBeforeOrAfterWritabilityIsLost() = runTest {
    var writable = false
    repository.vote = interactionVote().copy(createdByUserId = "member")
    viewModel = VoteViewModel(repository, "trip", "vote", "member", canWrite = { writable })
    store.put("vote", viewModel)
    runCurrent()
    assertTrue(ready().canClose)
    viewModel.closeVote()
    runCurrent()
    assertEquals(0, repository.closeCalls)
    assertEquals(VoteSubmissionState.Failed, ready().closingState)

    writable = true
    viewModel.closeVote()
    assertEquals(VoteSubmissionState.Submitting, ready().closingState)
    writable = false
    runCurrent()
    assertEquals(VoteSubmissionState.Failed, ready().closingState)
    assertEquals(0, repository.closeCalls)

    writable = true
    viewModel.closeVote()
    runCurrent()
    assertEquals(1, repository.closeCalls)
  }

  @Test
  fun unchangedBallotCannotSubmitAndSwitchingBackDisablesUpdate() = runTest {
    repository.ballots.value = listOf(ballot("a"))
    createViewModel()
    advanceUntilIdle()
    assertFalse(ready().canSubmit)
    viewModel.submitVote()
    advanceUntilIdle()
    assertTrue(repository.calls.isEmpty())
    viewModel.selectOption("b")
    assertTrue(ready().canSubmit)
    viewModel.selectOption("a")
    assertFalse(ready().canSubmit)
  }

  @Test
  fun selectedVoteIgnoresUnrelatedVotesAndCollectionErrorsWhileDraftAndBallotsStayLive() = runTest {
    createViewModel()
    runCurrent()
    viewModel.selectOption("b")
    val emissions = repository.selectedVoteEmissions
    repository.addUnrelatedVote(
        interactionVote().copy(uid = "unrelated", status = VoteStatus.CLOSED)
    )
    runCurrent()
    assertEquals(emissions, repository.selectedVoteEmissions)
    assertEquals("b", ready().selectedOptionId)
    assertEquals(0, repository.collectionObservations)
    repository.ballots.value = listOf(ballot("a"))
    runCurrent()
    assertEquals("a", ready().persistedOptionId)
    assertEquals("b", ready().selectedOptionId)
    assertEquals(1, ready().voteCounts["a"])
    assertEquals("trip" to "vote", repository.selectedObservation)
  }

  @Test
  fun closingFinalizesPersistedBallotWithoutSubmitting() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.vote = interactionVote().copy(createdByUserId = "member")
    val original = ballot("a")
    repository.submitBallot("trip", "vote", original)
    createViewModel()
    advanceUntilIdle()
    assertEquals("a", ready().persistedOptionId)
    viewModel.closeVote()
    advanceUntilIdle()
    assertClosedResult()
    assertEquals(listOf(original), repository.ballots.value)
    assertEquals(original, repository.persisted["member"])
    assertEquals(1, repository.calls.size)
    assertEquals(1, repository.closeCalls)
  }

  @Test
  fun closingWithoutABallotDoesNotCreateOne() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.vote = interactionVote().copy(createdByUserId = "member")
    createViewModel()
    advanceUntilIdle()
    viewModel.closeVote()
    advanceUntilIdle()
    assertClosedResult()
    assertTrue(repository.ballots.value.isEmpty())
    assertTrue(repository.persisted.isEmpty())
    assertTrue(repository.calls.isEmpty())
    assertEquals(1, repository.closeCalls)
  }

  @Test
  fun creatorCanCloseAndRepeatedActionsAreBlocked() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.vote = interactionVote().copy(createdByUserId = "member")
    createViewModel()
    advanceUntilIdle()
    assertTrue(ready().canClose)
    repository.closeGate = CompletableDeferred()
    viewModel.closeVote()
    viewModel.closeVote()
    viewModel.selectOption("a")
    viewModel.submitVote()
    assertTrue(ready().isClosing)
    assertFalse(ready().canSubmit)
    runCurrent()
    assertEquals(1, repository.closeCalls)
    repository.closeGate!!.complete(Unit)
    advanceUntilIdle()
    assertClosedResult()
    assertEquals(VoteStatus.CLOSED, repository.vote?.status)
    assertTrue(repository.calls.isEmpty())
  }

  @Test
  fun failedCloseAndFailedReconciliationReadKeepVoteOpenForRetry() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.vote = interactionVote().copy(createdByUserId = "member")
    createViewModel()
    advanceUntilIdle()
    repository.closeFailure = IllegalStateException("write failed")
    repository.loadFailure = IllegalStateException("offline")
    viewModel.closeVote()
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Failed, ready().closingState)
    assertTrue(ready().canClose)
    repository.closeFailure = null
    repository.loadFailure = null
    viewModel.closeVote()
    advanceUntilIdle()
    assertClosedResult()
  }

  @Test
  fun cancellationDuringCloseReconciliationReleasesTheCloseForRetry() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.vote = interactionVote().copy(createdByUserId = "member")
    createViewModel()
    advanceUntilIdle()
    val previousLookups = repository.lookupCount
    repository.closeFailure = IllegalStateException("write response lost")
    repository.loadFailure = kotlinx.coroutines.CancellationException("verification cancelled")

    viewModel.closeVote()
    advanceUntilIdle()
    assertEquals(1, repository.closeCalls)
    assertEquals(previousLookups + 1, repository.lookupCount)
    assertEquals(VoteSubmissionState.Idle, ready().closingState)
    assertTrue(ready().canClose)
    assertEquals(VoteStatus.OPEN, repository.vote?.status)

    repository.closeFailure = null
    repository.loadFailure = null
    viewModel.closeVote()
    advanceUntilIdle()
    assertEquals(2, repository.closeCalls)
    assertClosedResult()
  }

  @Test
  fun cancelledCloseRestoresInteractionsWithoutClosing() = runTest {
    repository.vote = interactionVote().copy(createdByUserId = "member")
    createViewModel()
    advanceUntilIdle()
    repository.closeFailure = kotlinx.coroutines.CancellationException("cancelled")
    viewModel.closeVote()
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Idle, ready().closingState)
    assertTrue(ready().canClose)
    assertEquals(VoteStatus.OPEN, repository.vote?.status)
  }

  @Test
  fun closingIsRejectedWhileBallotIsBeingSubmitted() = runTest {
    repository.vote = interactionVote().copy(createdByUserId = "member")
    createViewModel()
    advanceUntilIdle()
    repository.submitGate = CompletableDeferred()
    viewModel.selectOption("a")
    viewModel.submitVote()
    viewModel.closeVote()
    runCurrent()
    assertEquals(0, repository.closeCalls)
    assertFalse(ready().canClose)
    repository.submitGate!!.complete(Unit)
    advanceUntilIdle()
    assertTrue(ready().canClose)
  }

  @Test
  fun nonCreatorCannotCloseOrObserveParticipation() = runTest {
    openConfirmation(interactionVote().copy(createdByUserId = "other"))
    assertEquals(0, repository.members.subscriptionCount.value)
    assertFalse(ready().canClose)
    viewModel.closeVote()
    advanceUntilIdle()
    assertEquals(0, repository.closeCalls)
  }

  @Test
  fun failedCloseKeepsOpenVoteAndAllowsRetry() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.vote = interactionVote().copy(createdByUserId = "member")
    repository.closeFailure = IllegalStateException("offline")
    createViewModel()
    advanceUntilIdle()
    viewModel.closeVote()
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Failed, ready().closingState)
    assertEquals(VoteStatus.OPEN, ready().vote.status)
    assertTrue(ready().canClose)
    repository.closeFailure = null
    viewModel.closeVote()
    advanceUntilIdle()
    assertClosedResult()
  }

  @Test
  fun remoteCloseIsTerminalEvenDuringFailedWriteAndLateBallots() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.vote = interactionVote().copy(createdByUserId = "member")
    createViewModel()
    advanceUntilIdle()
    repository.closeGate = CompletableDeferred()
    repository.closeFailure = IllegalStateException("already closed")
    viewModel.closeVote()
    runCurrent()
    repository.vote = repository.vote!!.copy(status = VoteStatus.CLOSED)
    runCurrent()
    repository.ballots.value = listOf(ballot("a"))
    repository.closeGate!!.complete(Unit)
    advanceUntilIdle()
    assertClosedResult()
    viewModel.submitVote()
    viewModel.closeVote()
    assertTrue(repository.calls.isEmpty())
    assertEquals(1, repository.closeCalls)
  }

  @Test
  fun voteRemovedBeforeSubmissionDoesNotWrite() = runTest {
    createViewModel()
    runCurrent()
    viewModel.selectOption("a")
    repository.vote = null
    viewModel.submitVote()
    runCurrent()
    assertEquals(VoteUiState.LoadError(VoteLoadError.NOT_FOUND), viewModel.uiState.value)
    assertTrue(repository.calls.isEmpty())
  }

  @Test
  fun voteClosedBeforeSubmissionDoesNotWrite() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    createViewModel()
    runCurrent()
    viewModel.selectOption("a")
    repository.vote = repository.vote!!.copy(status = VoteStatus.CLOSED)
    viewModel.submitVote()
    runCurrent()
    assertClosedResult()
    assertTrue(repository.calls.isEmpty())
  }

  @Test
  fun optionRemovedBeforeSubmissionDoesNotWrite() = runTest {
    createViewModel()
    runCurrent()
    viewModel.selectOption("a")
    repository.vote = repository.vote!!.copy(options = listOf(VoteOption("b", "Restaurant")))
    viewModel.submitVote()
    runCurrent()
    assertEquals(VoteSubmissionState.Failed, ready().submissionState)
    assertTrue(repository.calls.isEmpty())
  }

  @Test
  fun loadsQuestionOptionsAndNoInitialChoice() = runTest {
    createViewModel()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
    advanceUntilIdle()
    assertEquals("trip" to "vote", repository.lookup)
    assertEquals(repository.vote, ready().vote)
    assertEquals("Dinner?", ready().vote.question)
    assertEquals(listOf("Market", "Restaurant"), ready().vote.options.map { it.name })
    assertNull(ready().selectedOptionId)
    assertNull(ready().persistedOptionId)
    assertFalse(ready().canSubmit)
    assertEquals(mapOf("a" to 0, "b" to 0), ready().voteCounts)
  }

  @Test
  fun waitsForInitialBallotsBeforeEnablingInteraction() = runTest {
    repository.observationGate = CompletableDeferred()
    repository.ballots.value = listOf(ballot("b"))
    createViewModel()
    runCurrent()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
    viewModel.selectOption("a")
    viewModel.submitVote()
    assertTrue(repository.calls.isEmpty())
    repository.observationGate!!.complete(Unit)
    advanceUntilIdle()
    assertTrue(ready().canSelect)
    assertEquals(mapOf("a" to 0, "b" to 1), ready().voteCounts)
    assertEquals("b", ready().persistedOptionId)
    assertEquals("b", ready().selectedOptionId)
  }

  @Test
  fun restoresOnlyCurrentMembersBallot() = runTest {
    repository.ballots.value = listOf(VoteBallot("other", "a", Timestamp(1, 0)), ballot("b"))
    createViewModel()
    advanceUntilIdle()
    assertEquals("b", ready().persistedOptionId)
    assertEquals("b", ready().selectedOptionId)
    assertTrue(ready().hasPersistedBallot)
    assertFalse(ready().hasUnsavedSelection)
  }

  @Test
  fun selectionIsLocalAndInvalidSelectionIsIgnored() = runTest {
    repository.ballots.value = listOf(ballot("a"))
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("b")
    viewModel.selectOption("invalid")
    assertEquals("b", ready().selectedOptionId)
    assertEquals("a", ready().persistedOptionId)
    assertTrue(ready().hasUnsavedSelection)
    assertTrue(repository.calls.isEmpty())
  }

  @Test
  fun submitWithoutChoiceIsPrevented() = runTest {
    createViewModel()
    advanceUntilIdle()
    viewModel.submitVote()
    advanceUntilIdle()
    assertTrue(repository.calls.isEmpty())
    assertEquals(VoteSubmissionState.Idle, ready().submissionState)
  }

  @Test
  fun writesCorrectBallotAndUpdatesSameUserOnSecondSubmission() = runTest {
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("a")
    viewModel.submitVote()
    advanceUntilIdle()
    val expected = VoteBallot("member", "a", Timestamp(now.epochSecond, now.nano))
    assertEquals(Triple("trip", "vote", expected), repository.calls.single())
    assertEquals("a", ready().persistedOptionId)
    assertEquals(mapOf("a" to 1, "b" to 0), ready().voteCounts)
    assertFalse(ready().hasUnsavedSelection)
    viewModel.selectOption("b")
    assertEquals("a", ready().persistedOptionId)
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(2, repository.calls.size)
    assertEquals(setOf("member"), repository.calls.map { it.third.userId }.toSet())
    assertEquals(1, repository.persisted.size)
    assertEquals("b", repository.persisted["member"]?.optionId)
    assertEquals(mapOf("a" to 0, "b" to 1), ready().voteCounts)
    assertEquals("b", ready().persistedOptionId)
    assertEquals(VoteSubmissionState.Saved, ready().submissionState)
    assertFalse(ready().canSubmit)
  }

  @Test
  fun repeatedSubmissionAndSelectionWhileSubmittingArePrevented() = runTest {
    createViewModel()
    advanceUntilIdle()
    repository.submitGate = CompletableDeferred()
    viewModel.selectOption("a")
    viewModel.submitVote()
    viewModel.submitVote()
    viewModel.selectOption("b")
    assertEquals(VoteSubmissionState.Submitting, ready().submissionState)
    assertEquals("a", ready().selectedOptionId)
    assertFalse(ready().canSubmit)
    runCurrent()
    assertEquals(1, repository.calls.size)
    repository.submitGate!!.complete(Unit)
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Saved, ready().submissionState)
  }

  @Test
  fun failurePreservesSelectionAndRetrySucceeds() = runTest {
    createViewModel()
    advanceUntilIdle()
    repository.submitFailure = IllegalStateException("backend detail")
    viewModel.selectOption("b")
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Failed, ready().submissionState)
    assertEquals("b", ready().selectedOptionId)
    assertNull(ready().persistedOptionId)
    assertTrue(ready().canSubmit)
    repository.submitFailure = null
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Saved, ready().submissionState)
    assertEquals("b", ready().persistedOptionId)
  }

  /** Counts every state published as saved, including ones replaced before the test reads them. */
  private fun TestScope.countSavedStates(): () -> Int {
    var saved = 0
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      viewModel.uiState.collect {
        if ((it as? VoteUiState.Ready)?.submissionState == VoteSubmissionState.Saved) saved++
      }
    }
    return { saved }
  }

  @Test
  fun savedStateFollowsOnlyASuccessfulWriteAndAnotherChoiceClearsIt() = runTest {
    createViewModel()
    advanceUntilIdle()
    val saved = countSavedStates()
    repository.submitFailure = IllegalStateException("backend detail")
    viewModel.selectOption("a")
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(0, saved())
    repository.submitFailure = null
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Saved, ready().submissionState)
    assertEquals("a", ready().persistedOptionId)
    viewModel.selectOption("b")
    assertEquals(VoteSubmissionState.Idle, ready().submissionState)
    assertTrue(ready().canSubmit)
  }

  @Test
  fun voteClosedBeforeSubmissionIsNeverSaved() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    createViewModel()
    advanceUntilIdle()
    val saved = countSavedStates()
    viewModel.selectOption("a")
    repository.vote = repository.vote!!.copy(status = VoteStatus.CLOSED)
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(0, saved())
    assertTrue(repository.calls.isEmpty())
    assertClosedResult()
  }

  @Test
  fun missingVoteIsNotRetryable() = runTest {
    repository.vote = null
    createViewModel()
    advanceUntilIdle()
    val error = viewModel.uiState.value as VoteUiState.LoadError
    assertEquals(VoteLoadError.NOT_FOUND, error.reason)
    assertFalse(error.canRetry)
    viewModel.retryLoad()
    advanceUntilIdle()
    assertEquals(error, viewModel.uiState.value)
    assertEquals(1, repository.lookupCount)
    assertEquals(0, repository.activeObservers)
  }

  @Test
  fun voteLoadFailureCanBeRetried() = runTest {
    repository.loadFailure = IllegalStateException("offline")
    createViewModel()
    advanceUntilIdle()
    val error = viewModel.uiState.value as VoteUiState.LoadError
    assertEquals(VoteLoadError.VOTE_FAILED, error.reason)
    assertTrue(error.canRetry)
    repository.loadFailure = null
    viewModel.retryLoad()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
    advanceUntilIdle()
    assertEquals(repository.vote, ready().vote)
  }

  @Test
  fun initialObservationFailureExposesLoadErrorAndRetryRestoresBallot() = runTest {
    repository.observationFailure = IllegalStateException("listener failed")
    createViewModel()
    advanceUntilIdle()
    assertEquals(VoteUiState.LoadError(VoteLoadError.BALLOTS_FAILED), viewModel.uiState.value)
    assertTrue((viewModel.uiState.value as VoteUiState.LoadError).canRetry)
    repository.observationFailure = null
    repository.ballots.value = listOf(ballot("a"))
    viewModel.retryLoad()
    advanceUntilIdle()
    assertEquals("a", ready().persistedOptionId)
    assertEquals("a", ready().selectedOptionId)
  }

  @Test
  fun remoteChangesFollowCleanSelectionAndPreserveUnsavedDraft() = runTest {
    createViewModel()
    advanceUntilIdle()
    repository.ballots.value = listOf(ballot("a"))
    runCurrent()
    assertEquals("a", ready().persistedOptionId)
    assertEquals("a", ready().selectedOptionId)
    repository.ballots.value = listOf(ballot("b"))
    runCurrent()
    assertEquals("b", ready().persistedOptionId)
    assertEquals("b", ready().selectedOptionId)
    viewModel.selectOption("a")
    repository.ballots.value = emptyList()
    runCurrent()
    assertNull(ready().persistedOptionId)
    assertEquals("a", ready().selectedOptionId)
  }

  @Test
  fun matchingEmissionConvergesDraftThenLaterRemoteChangeFollowsIt() = runTest {
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("a")
    repository.ballots.value = listOf(ballot("a"))
    runCurrent()
    assertFalse(ready().hasUnsavedSelection)
    repository.ballots.value = listOf(ballot("b"))
    runCurrent()
    assertEquals("b", ready().selectedOptionId)
    assertEquals("b", ready().persistedOptionId)
  }

  @Test
  fun returningToPersistedChoiceLetsRemoteChangesFollowAgain() = runTest {
    repository.ballots.value = listOf(ballot("a"))
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("b")
    viewModel.selectOption("a")
    repository.ballots.value = listOf(ballot("b"))
    runCurrent()
    assertEquals("b", ready().selectedOptionId)
    assertFalse(ready().hasUnsavedSelection)
  }

  @Test
  fun otherMembersEmissionsDoNotDiscardDraft() = runTest {
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("b")
    repository.ballots.value = listOf(VoteBallot("other", "a", Timestamp(1, 0)))
    runCurrent()
    assertNull(ready().persistedOptionId)
    assertEquals("b", ready().selectedOptionId)
  }

  @Test
  fun attributionTracksOnlyValidConfirmedBallotsAndNeverTheDraft() = runTest {
    repository.liveSource.value = SERVER_CONFIRMED
    createViewModel()
    runCurrent()
    assertEquals(emptyMap<String, String>(), ready().optionByVoter)
    repository.ballots.value = listOf(ballot("a"))
    runCurrent()
    viewModel.selectOption("b")
    assertEquals(mapOf("member" to "a"), ready().optionByVoter)
    repository.liveSource.value = PENDING_WRITES
    runCurrent()
    assertNull(ready().optionByVoter)
    assertEquals("b", ready().selectedOptionId)
    repository.liveSource.value = SERVER_CONFIRMED
    repository.ballots.value = listOf(ballot("b"))
    runCurrent()
    assertEquals(mapOf("member" to "b"), ready().optionByVoter)
    repository.ballots.value = listOf(ballot("a"), ballot("b"))
    runCurrent()
    assertNull(ready().optionByVoter)
    assertEquals(mapOf("a" to 1, "b" to 1), ready().voteCounts)
  }

  @Test
  fun observerFailureKeepsReadyStateAndRetriesOnlyListener() = runTest {
    repository.liveSource.value = SERVER_CONFIRMED
    repository.ballots.value = listOf(ballot("a"))
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("b")
    assertEquals(mapOf("member" to "a"), ready().optionByVoter)
    repository.observationFailure = IllegalStateException("listener disconnected")
    repository.ballots.value = listOf(ballot("a"), VoteBallot("other", "a", Timestamp(1, 0)))
    runCurrent()
    assertEquals(VoteSyncState.Failed, ready().syncState)
    assertNull(ready().optionByVoter)
    assertEquals(mapOf("a" to 1, "b" to 0), ready().voteCounts)
    assertEquals(interactionVote(), ready().vote)
    assertEquals("a", ready().persistedOptionId)
    assertEquals("b", ready().selectedOptionId)
    assertFalse(ready().canSelect)
    assertEquals(0, repository.activeObservers)
    repository.observationFailure = null
    repository.observationGate = CompletableDeferred()
    viewModel.retryLoad()
    viewModel.retryLoad()
    assertEquals(VoteSyncState.Retrying, ready().syncState)
    assertEquals(mapOf("a" to 1, "b" to 0), ready().voteCounts)
    assertEquals("b", ready().selectedOptionId)
    assertFalse(ready().canSubmit)
    runCurrent()
    assertEquals(1, repository.activeObservers)
    repository.observationGate!!.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, repository.lookupCount)
    assertEquals(mapOf("a" to 2, "b" to 0), ready().voteCounts)
    assertEquals(VoteSyncState.Synced, ready().syncState)
    assertEquals("a", ready().persistedOptionId)
    assertEquals("b", ready().selectedOptionId)
    assertTrue(ready().canSubmit)
  }

  @Test
  fun repositoryEchoDuringWriteKeepsChoiceAndReopeningRestoresIt() = runTest {
    createViewModel()
    advanceUntilIdle()
    repository.submitGate = CompletableDeferred()
    viewModel.selectOption("b")
    viewModel.submitVote()
    runCurrent()
    val written = repository.calls.single().third
    repository.ballots.value = listOf(written)
    runCurrent()
    assertEquals("b", ready().selectedOptionId)
    assertEquals("b", ready().persistedOptionId)
    assertTrue(ready().isSubmitting)
    assertEquals(mapOf("a" to 0, "b" to 1), ready().voteCounts)
    repository.submitGate!!.complete(Unit)
    advanceUntilIdle()
    val reopened = VoteViewModel(repository, "trip", "vote", "member")
    store.put("reopened", reopened)
    advanceUntilIdle()
    val reopenedState = reopened.uiState.value as VoteUiState.Ready
    assertEquals("b", reopenedState.persistedOptionId)
    assertEquals("b", reopenedState.selectedOptionId)
  }

  @Test
  fun writeCompletionWaitsForStreamToConfirmPersistedChoice() = runTest {
    repository.emitOnSubmit = false
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("a")
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Saved, ready().submissionState)
    assertNull(ready().persistedOptionId)
    assertEquals("a", ready().selectedOptionId)
    repository.ballots.value = listOf(repository.calls.single().third)
    runCurrent()
    assertEquals("a", ready().persistedOptionId)
    assertFalse(ready().hasUnsavedSelection)
  }

  @Test
  fun writeCompletionDoesNotOverwriteNewerObservedBallot() = runTest {
    repository.emitOnSubmit = false
    repository.submitGate = CompletableDeferred()
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("a")
    viewModel.submitVote()
    runCurrent()
    repository.ballots.value = listOf(ballot("a"))
    runCurrent()
    repository.ballots.value = listOf(ballot("b"))
    runCurrent()
    repository.submitGate!!.complete(Unit)
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Saved, ready().submissionState)
    assertEquals("b", ready().persistedOptionId)
    assertEquals("a", ready().selectedOptionId)
    assertTrue(ready().hasUnsavedSelection)
  }

  @Test
  fun failedUpdateRetainsPreviousPersistedChoiceAndNewDraft() = runTest {
    repository.ballots.value = listOf(ballot("a"))
    repository.submitFailure = IllegalStateException("offline")
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("b")
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals("a", ready().persistedOptionId)
    assertEquals("b", ready().selectedOptionId)
    assertEquals(VoteSubmissionState.Failed, ready().submissionState)
    assertTrue(ready().canSubmit)
  }

  @Test
  fun remoteChangeDuringResubmissionCannotResetInFlightChoice() = runTest {
    repository.ballots.value = listOf(ballot("b"))
    createViewModel()
    advanceUntilIdle()
    repository.submitGate = CompletableDeferred()
    viewModel.selectOption("a")
    viewModel.submitVote()
    runCurrent()
    repository.ballots.value = listOf(ballot("b"))
    runCurrent()
    assertEquals("b", ready().persistedOptionId)
    assertEquals("a", ready().selectedOptionId)
    repository.submitGate!!.complete(Unit)
    advanceUntilIdle()
    assertEquals("a", ready().persistedOptionId)
    assertEquals("a", ready().selectedOptionId)
  }

  @Test
  fun submissionAndObservationFailuresRemainIndependent() = runTest {
    createViewModel()
    advanceUntilIdle()
    repository.submitGate = CompletableDeferred()
    repository.submitFailure = IllegalStateException("write failed")
    viewModel.selectOption("b")
    viewModel.submitVote()
    runCurrent()
    repository.observationFailure = IllegalStateException("stream failed")
    repository.ballots.value = listOf(VoteBallot("other", "a", Timestamp(1, 0)))
    runCurrent()
    viewModel.retryLoad()
    assertEquals(VoteSyncState.Failed, ready().syncState)
    repository.submitGate!!.complete(Unit)
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Failed, ready().submissionState)
    assertEquals(VoteSyncState.Failed, ready().syncState)
    assertEquals("b", ready().selectedOptionId)
    repository.observationFailure = null
    viewModel.retryLoad()
    advanceUntilIdle()
    assertEquals(VoteSyncState.Synced, ready().syncState)
    assertEquals(VoteSubmissionState.Failed, ready().submissionState)
    repository.submitFailure = null
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(VoteSubmissionState.Saved, ready().submissionState)
    assertEquals("b", ready().persistedOptionId)
  }

  @Test
  fun alreadyClosedVoteWaitsForConfirmedBallotsAndBlocksInteraction() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.vote = interactionVote().copy(status = VoteStatus.CLOSED)
    repository.finalConfirmation = CompletableDeferred()
    createViewModel()
    advanceUntilIdle()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
    repository.finalConfirmation!!.complete(Unit)
    advanceUntilIdle()
    val closed = viewModel.uiState.value as VoteUiState.Closed
    assertEquals(mapOf("a" to 0, "b" to 0), closed.result.counts)
    assertTrue(closed.result.hasNoVotes)
    viewModel.selectOption("b")
    viewModel.submitVote()
    viewModel.retryLoad()
    assertClosedResult()
    assertTrue(repository.calls.isEmpty())
    assertEquals(1, repository.activeFinalObservers)
  }

  @Test
  fun closedVoteReopensWithIdenticalBallotDerivedResultsIgnoringStoredWinner() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.vote =
        interactionVote()
            .copy(
                status = VoteStatus.CLOSED,
                winningOptionId = "b",
                options = interactionVote().options + VoteOption("c", "Cafe"),
            )
    repository.ballots.value = listOf(ballot("a"), VoteBallot("other", "a", Timestamp(1, 0)))
    createViewModel()
    advanceUntilIdle()
    val first = viewModel.uiState.value as VoteUiState.Closed
    assertEquals(mapOf("a" to 2, "b" to 0, "c" to 0), first.result.counts)
    assertEquals(setOf("a"), first.result.winningOptionIds)
    createViewModel()
    advanceUntilIdle()
    assertEquals(first, viewModel.uiState.value)
    viewModel.selectOption("b")
    viewModel.submitVote()
    viewModel.closeVote()
    advanceUntilIdle()
    assertEquals(first, viewModel.uiState.value)
    assertTrue(repository.calls.isEmpty())
    assertEquals(0, repository.closeCalls)
  }

  @Test
  fun remoteClosureDiscardsLiveSnapshotAndWaitsForConfirmedFinalBallots() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.ballots.value = listOf(ballot("a"))
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("b")
    repository.finalConfirmation = CompletableDeferred()
    repository.vote = repository.vote!!.copy(status = VoteStatus.CLOSED)
    runCurrent()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
    assertEquals(0, repository.activeObservers)
    assertEquals(1, repository.activeFinalObservers)
    viewModel.selectOption("b")
    viewModel.submitVote()
    repository.ballots.value = listOf(ballot("a"), VoteBallot("other", "b", Timestamp(1, 0)))
    runCurrent()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
    repository.finalConfirmation!!.complete(Unit)
    runCurrent()
    val closed = viewModel.uiState.value as VoteUiState.Closed
    assertEquals(mapOf("a" to 1, "b" to 1), closed.result.counts)
    assertTrue(closed.result.isTie)
    assertEquals(0, repository.activeObservers)
    assertEquals(1, repository.activeFinalObservers)
    assertEquals(1, repository.lookupCount)
    viewModel.submitVote()
    assertTrue(repository.calls.isEmpty())
  }

  @Test
  fun closedBallotLoadFailureCanRetryWithoutExposingVoting() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.vote = interactionVote().copy(status = VoteStatus.CLOSED)
    repository.observationFailure = IllegalStateException("offline")
    createViewModel()
    advanceUntilIdle()
    assertEquals(VoteUiState.LoadError(VoteLoadError.BALLOTS_FAILED), viewModel.uiState.value)
    repository.observationFailure = null
    viewModel.retryLoad()
    advanceUntilIdle()
    assertTrue((viewModel.uiState.value as VoteUiState.Closed).result.hasNoVotes)
  }

  @Test
  fun remoteClosureFinalFailureRetriesWithoutReusingLiveCounts() = runTest {
    repository.finalSource.value = SERVER_CONFIRMED
    repository.ballots.value = listOf(ballot("a"))
    createViewModel()
    runCurrent()
    repository.observationFailure = IllegalStateException("final listener failed")
    repository.vote = repository.vote!!.copy(status = VoteStatus.CLOSED)
    runCurrent()
    assertEquals(VoteUiState.LoadError(VoteLoadError.BALLOTS_FAILED), viewModel.uiState.value)
    assertEquals(0, repository.activeObservers)
    assertEquals(0, repository.activeFinalObservers)
    repository.observationFailure = null
    repository.finalConfirmation = CompletableDeferred()
    viewModel.retryLoad()
    viewModel.retryLoad()
    runCurrent()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
    assertEquals(1, repository.activeFinalObservers)
    viewModel.selectOption("b")
    viewModel.submitVote()
    assertTrue(repository.calls.isEmpty())
    repository.ballots.value = listOf(ballot("b"))
    repository.finalConfirmation!!.complete(Unit)
    runCurrent()
    val closed = viewModel.uiState.value as VoteUiState.Closed
    assertEquals(setOf("b"), closed.result.winningOptionIds)
    assertEquals("b", closed.result.currentUserOptionId)
    store.clear()
    runCurrent()
    assertEquals(0, repository.activeFinalObservers)
  }

  @Test
  fun finalMetadataRevokesAndRestoresEmptyResultOnSameListener() = runTest {
    repository.vote = interactionVote().copy(status = VoteStatus.CLOSED)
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
        )) {
      repository.finalSource.value = source
      runCurrent()
      if (source == SERVER_CONFIRMED) {
        assertTrue((viewModel.uiState.value as VoteUiState.Closed).result.hasNoVotes)
      } else {
        assertEquals(VoteUiState.AwaitingFinal(source), viewModel.uiState.value)
      }
      assertEquals(1, repository.finalObserverStarts)
    }
  }

  @Test
  fun failureAfterConfirmationRequiresNewConfirmationAndCancellationClearsResult() = runTest {
    repository.vote = interactionVote().copy(status = VoteStatus.CLOSED)
    repository.finalSource.value = SERVER_CONFIRMED
    createViewModel()
    runCurrent()
    assertClosedResult()
    repository.observationFailure = IllegalStateException("Lost listener")
    repository.finalSource.value = CACHED
    runCurrent()
    assertEquals(VoteUiState.LoadError(VoteLoadError.BALLOTS_FAILED), viewModel.uiState.value)
    assertEquals(0, repository.activeFinalObservers)

    repository.observationFailure = null
    viewModel.retryLoad()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
    runCurrent()
    assertEquals(VoteUiState.AwaitingFinal(CACHED), viewModel.uiState.value)
    repository.finalSource.value = SERVER_CONFIRMED
    runCurrent()
    assertClosedResult()
    store.clear()
    runCurrent()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
    assertEquals(0, repository.activeFinalObservers)
  }

  @Test
  fun completionOfClosedObservationClearsConfirmation() = runTest {
    val closed = interactionVote().copy(status = VoteStatus.CLOSED)
    repository.vote = closed
    val end = CompletableDeferred<Unit>()
    val source =
        object : VoteRepository by repository {
          override fun observeVote(tripId: String, voteId: String) = flowOf(closed)

          override fun observeFinalBallotSnapshots(tripId: String, voteId: String) = flow {
            emit(BallotSnapshot(emptyList(), SERVER_CONFIRMED))
            end.await()
          }
        }
    viewModel = VoteViewModel(source, "trip", "vote", "member")
    store.put("vote", viewModel)
    runCurrent()
    assertClosedResult()
    end.complete(Unit)
    runCurrent()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
  }

  @Test
  fun incompatibleClosedOptionsAndRemovalCannotKeepFinalResult() = runTest {
    repository.vote = interactionVote().copy(status = VoteStatus.CLOSED)
    repository.ballots.value = listOf(ballot("a"))
    repository.finalSource.value = SERVER_CONFIRMED
    createViewModel()
    runCurrent()
    assertClosedResult()

    repository.finalConfirmation = CompletableDeferred()
    repository.vote = repository.vote!!.copy(options = listOf(VoteOption("b", "Restaurant")))
    runCurrent()
    assertEquals(VoteUiState.Loading, viewModel.uiState.value)
    assertEquals(2, repository.finalObserverStarts)
    assertEquals(1, repository.activeFinalObservers)
    repository.vote = null
    runCurrent()
    assertEquals(VoteUiState.LoadError(VoteLoadError.NOT_FOUND), viewModel.uiState.value)
    assertEquals(0, repository.activeFinalObservers)
  }

  @Test
  fun removalWithoutDraftClearsSelection() = runTest {
    repository.ballots.value = listOf(ballot("a"))
    createViewModel()
    advanceUntilIdle()
    repository.ballots.value = emptyList()
    runCurrent()
    assertNull(ready().selectedOptionId)
    assertNull(ready().persistedOptionId)
  }

  @Test
  fun initialCountsIncludeEveryOptionAndCurrentUsersBallot() = runTest {
    repository.vote =
        interactionVote().copy(options = interactionVote().options + VoteOption("c", "Cafe"))
    repository.ballots.value =
        listOf(
            ballot("a"),
            VoteBallot("other", "a", Timestamp(1, 0)),
            VoteBallot("third", "b", Timestamp(1, 0)),
        )
    createViewModel()
    advanceUntilIdle()
    assertEquals(mapOf("a" to 2, "b" to 1, "c" to 0), ready().voteCounts)
    assertEquals("a", ready().persistedOptionId)
    assertEquals("a", ready().selectedOptionId)
    assertEquals(1, repository.activeObservers)
  }

  @Test
  fun remoteAdditionChangeAndRemovalRecomputeCountsWithoutReloading() = runTest {
    val first = VoteBallot("other", "a", Timestamp(1, 0))
    val second = VoteBallot("third", "b", Timestamp(1, 0))
    repository.ballots.value = listOf(first)
    createViewModel()
    advanceUntilIdle()
    assertEquals(mapOf("a" to 1, "b" to 0), ready().voteCounts)
    repository.ballots.value = listOf(first, second)
    runCurrent()
    assertEquals(mapOf("a" to 1, "b" to 1), ready().voteCounts)
    repository.ballots.value = listOf(first.copy(optionId = "b"), second)
    runCurrent()
    assertEquals(mapOf("a" to 0, "b" to 2), ready().voteCounts)
    repository.ballots.value = listOf(second)
    runCurrent()
    assertEquals(mapOf("a" to 0, "b" to 1), ready().voteCounts)
    repository.ballots.value = emptyList()
    runCurrent()
    assertEquals(mapOf("a" to 0, "b" to 0), ready().voteCounts)
    assertEquals(1, repository.lookupCount)
    assertEquals(1, repository.activeObservers)
  }

  @Test
  fun repeatedResultSnapshotsPreserveDraftAndFollowPersistedSelection() = runTest {
    repository.ballots.value = listOf(ballot("a"))
    createViewModel()
    advanceUntilIdle()
    viewModel.selectOption("b")
    assertEquals(mapOf("a" to 1, "b" to 0), ready().voteCounts)
    val other = VoteBallot("other", "b", Timestamp(1, 0))
    repository.ballots.value = listOf(ballot("a"), other)
    runCurrent()
    assertEquals(mapOf("a" to 1, "b" to 1), ready().voteCounts)
    assertEquals("a", ready().persistedOptionId)
    assertEquals("b", ready().selectedOptionId)
    // A duplicate backend snapshot must neither accumulate counts nor discard a draft.
    repository.ballots.value = repository.ballots.value.reversed()
    runCurrent()
    assertEquals(mapOf("a" to 1, "b" to 1), ready().voteCounts)
    assertEquals("b", ready().selectedOptionId)
    repository.ballots.value = listOf(other)
    runCurrent()
    assertEquals(mapOf("a" to 0, "b" to 1), ready().voteCounts)
    assertNull(ready().persistedOptionId)
    assertEquals("b", ready().selectedOptionId)
    assertTrue(ready().hasUnsavedSelection)
  }

  @Test
  fun unknownOptionBallotIsIgnoredForDisplayedCounts() = runTest {
    repository.ballots.value = listOf(ballot("a"), VoteBallot("other", "removed", Timestamp(1, 0)))
    createViewModel()
    advanceUntilIdle()
    assertEquals(mapOf("a" to 1, "b" to 0), ready().voteCounts)
  }

  @Test
  fun continuousObserverStaysActiveAndIsReleasedWithViewModel() = runTest {
    createViewModel()
    advanceUntilIdle()
    assertEquals(1, repository.activeObservers)
    repository.ballots.value = listOf(ballot("a"))
    runCurrent()
    repository.ballots.value = listOf(ballot("b"))
    runCurrent()
    assertEquals("b", ready().persistedOptionId)
    assertEquals(1, repository.activeObservers)
    store.clear()
    runCurrent()
    assertEquals(0, repository.activeObservers)
  }
}

internal class InteractionVoteRepository : VoteRepository {
  private val votes = MutableStateFlow<List<Vote>>(listOf(interactionVote()))
  var selectedVoteEmissions = 0
  var collectionObservations = 0
  var selectedObservation: Pair<String, String>? = null

  fun addUnrelatedVote(vote: Vote) {
    votes.value = votes.value + vote
  }

  var vote: Vote?
    get() = votes.value.firstOrNull()
    set(value) {
      votes.value = listOfNotNull(value)
    }

  var closeFailure: Exception? = null
  var closeGate: CompletableDeferred<Unit>? = null
  var closeCalls = 0

  override suspend fun closeVote(tripId: String, voteId: String) {
    closeCalls++
    closeGate?.await()
    closeFailure?.let { throw it }
    check(vote?.status == VoteStatus.OPEN)
    vote = vote!!.copy(status = VoteStatus.CLOSED)
  }

  var lookup: Pair<String, String>? = null
  var lookupCount = 0
  var activeObservers = 0
  var emitOnSubmit = true
  val ballots = MutableStateFlow<List<VoteBallot>>(emptyList())
  val calls = mutableListOf<Triple<String, String, VoteBallot>>()
  val persisted = mutableMapOf<String, VoteBallot>()
  var loadFailure: Exception? = null
  var observationFailure: Exception? = null
  var submitFailure: Exception? = null
  var submitGate: CompletableDeferred<Unit>? = null
  var observationGate: CompletableDeferred<Unit>? = null

  override suspend fun getVote(tripId: String, voteId: String): Vote? {
    lookupCount++
    lookup = tripId to voteId
    loadFailure?.let { throw it }
    return vote
  }

  override fun observeBallots(tripId: String, voteId: String): Flow<List<VoteBallot>> = flow {
    activeObservers++
    try {
      observationGate?.await()
      observationFailure?.let { throw it }
      ballots.collect {
        observationFailure?.let { failure -> throw failure }
        emit(it)
      }
    } finally {
      activeObservers--
    }
  }

  val members = MutableStateFlow<Result<Set<String>?>>(Result.success(null))
  val liveSource = MutableStateFlow(UNKNOWN)
  var ballotRound: String? = null

  override fun observeConfirmedMemberIds(tripId: String) = members.map { it.getOrThrow() }

  override fun observeBallotSnapshots(tripId: String, voteId: String): Flow<BallotSnapshot> {
    ballotRound = voteId
    return observeBallots(tripId, voteId).combine(liveSource, ::BallotSnapshot)
  }

  var finalConfirmation: CompletableDeferred<Unit>? = null
  var activeFinalObservers = 0
  var finalObserverStarts = 0
  val finalSource = MutableStateFlow(VoteSnapshotSource.UNKNOWN)

  override fun observeFinalBallotSnapshots(tripId: String, voteId: String): Flow<BallotSnapshot> =
      flow {
        finalObserverStarts++
        activeFinalObservers++
        try {
          observationGate?.await()
          finalConfirmation?.await()
          observationFailure?.let { throw it }
          ballots
              .combine(finalSource) { payload, source -> BallotSnapshot(payload, source) }
              .collect {
                observationFailure?.let { failure -> throw failure }
                emit(it)
              }
        } finally {
          activeFinalObservers--
        }
      }

  override suspend fun submitBallot(tripId: String, voteId: String, ballot: VoteBallot) {
    calls += Triple(tripId, voteId, ballot)
    submitGate?.await()
    submitFailure?.let { throw it }
    persisted[ballot.userId] = ballot
    if (emitOnSubmit)
        ballots.value = ballots.value.filterNot { it.userId == ballot.userId } + ballot
  }

  override suspend fun createRevote(vote: Vote) = resolveWithBackend { it.createRevote(vote) }

  override suspend fun resolveByOwner(
      tripId: String,
      voteId: String,
      optionId: String,
      userId: String,
  ) = resolveWithBackend { backend ->
    backend.tripOwnerIds[tripId] = "owner"
    backend.resolveByOwner(tripId, voteId, optionId, userId)
  }

  private suspend fun resolveWithBackend(action: suspend (InMemoryVoteRepository) -> Unit) {
    val backend = InMemoryVoteRepository(votes.value)
    vote?.let { backend.emitBallots(it.tripId, it.uid, ballots.value) }
    action(backend)
    votes.value = backend.snapshots.value.getOrThrow()
  }

  override suspend fun createVote(vote: Vote) = error("Not used")

  override suspend fun getVotes(tripId: String): List<Vote> = error("Not used")

  override fun observeVote(tripId: String, voteId: String): Flow<Vote?> =
      votes
          .map { snapshot -> snapshot.firstOrNull { it.uid == voteId } }
          .distinctUntilChanged()
          .onEach {
            selectedObservation = tripId to voteId
            selectedVoteEmissions++
          }

  override fun observeVotes(tripId: String): Flow<List<Vote>> {
    collectionObservations++
    error("Malformed unrelated vote: selected interaction must not observe the collection")
  }
}
