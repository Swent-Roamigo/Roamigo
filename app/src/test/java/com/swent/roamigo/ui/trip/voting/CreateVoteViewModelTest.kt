// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import androidx.lifecycle.SavedStateHandle
import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.voting.BallotSnapshot
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteStatus
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CreateVoteViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val repository = FakeVoteRepository()
  private val now = Instant.parse("2026-10-12T10:00:00Z")
  private lateinit var viewModel: CreateVoteViewModel

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
    viewModel = newVote(SavedStateHandle())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun revoteRequiresConfirmationAndCreatesFreshLinkedRoundWithNormalMetadata() = runTest {
    val calls = mutableListOf<Vote>()
    val backend =
        object : VoteRepository by repository {
          override suspend fun createRevote(vote: Vote) {
            calls += vote
          }
        }
    val original = interactionVote().copy(status = VoteStatus.CLOSED, question = " Dinner? ")
    val vm =
        CreateVoteViewModel(
            backend,
            "trip",
            "member",
            Clock.fixed(now, ZoneOffset.UTC),
            original,
            savedStateHandle = null,
        )
    assertTrue(vm.uiState.value.isRevote)
    assertEquals(original.question, vm.uiState.value.question)
    assertEquals(original.options.map { it.name }, vm.uiState.value.options)
    assertTrue(calls.isEmpty())
    vm.updateQuestion("Changed")
    vm.updateOption(0, "Changed")
    vm.removeOption(0)
    assertEquals(original.question, vm.uiState.value.question)
    assertEquals(original.options.map { it.name }, vm.uiState.value.options)
    vm.submitVote()
    vm.submitVote()
    advanceUntilIdle()
    val next = calls.single()
    assertNotEquals(original.uid, next.uid)
    assertEquals(original.uid, next.parentVoteId)
    assertEquals(original.options, next.options)
    assertEquals(2, next.round)
    assertEquals(VoteStatus.OPEN, next.status)
    assertEquals("member", next.createdByUserId)
    assertEquals(Timestamp(now.epochSecond, now.nano), next.creationTime)
    assertEquals(VoteStatus.CLOSED, original.status)
  }

  @Test
  fun initialState() {
    assertEquals(CreateVoteUiState(), viewModel.uiState.value)
    assertFalse(viewModel.uiState.value.canSubmit)
  }

  @Test
  fun updatesQuestion() {
    viewModel.updateQuestion("Dinner?")
    assertEquals("Dinner?", viewModel.uiState.value.question)
  }

  @Test
  fun addsEditsAndRemovesOptionsInOrder() {
    viewModel.updateOption(0, "First")
    viewModel.addOption()
    viewModel.updateOption(2, "Third")
    viewModel.removeOption(1)
    assertEquals(listOf("First", "Third"), viewModel.uiState.value.options)
  }

  @Test
  fun aRecreatedViewModelRestoresTheQuestionAndUnfinishedOptionsInOrder() {
    val saved = SavedStateHandle()
    val draft = newVote(saved)
    draft.updateQuestion(" Dinner? ")
    draft.updateOption(0, " Market ")
    draft.addOption()
    draft.updateOption(2, "Restaurant")
    draft.addOption()
    draft.removeOption(1)

    val restoredState = afterProcessDeath(saved)
    val restored = newVote(restoredState)
    assertEquals(" Dinner? ", restored.uiState.value.question)
    assertEquals(listOf(" Market ", "Restaurant", ""), restored.uiState.value.options)
    assertTrue(restored.uiState.value.hasUnsavedDraft)
    assertFalse(restored.uiState.value.canSubmit)
    assertTrue(repository.createCalls.isEmpty())

    restored.removeOption(2)
    restored.removeOption(1)
    restored.removeOption(0)
    assertEquals(
        emptyList<String>(),
        newVote(afterProcessDeath(restoredState)).uiState.value.options,
    )
  }

  @Test
  fun aConfirmedDiscardClearsTheSavedDraft() {
    val saved = SavedStateHandle()
    val draft = newVote(saved)
    draft.updateQuestion("Dinner?")
    draft.updateOption(0, "Market")
    draft.discardDraft()

    assertEquals(CreateVoteUiState(), draft.uiState.value)
    draft.discardDraft()
    assertEquals(CreateVoteUiState(), newVote(afterProcessDeath(saved)).uiState.value)
  }

  @Test
  fun aRestoredValidDraftWaitsForTheUsersFirstSubmission() = runTest {
    val saved = SavedStateHandle()
    val draft = newVote(saved)
    draft.updateQuestion("Dinner?")
    draft.updateOption(0, "Market")
    draft.updateOption(1, "Restaurant")

    val restored = newVote(afterProcessDeath(saved))
    advanceUntilIdle()
    assertTrue(restored.uiState.value.canSubmit)
    assertTrue(repository.createCalls.isEmpty())

    restored.submitVote()
    advanceUntilIdle()
    val vote = repository.created.single()
    assertEquals("Dinner?", vote.question)
    assertEquals(listOf("Market", "Restaurant"), vote.options.map { it.name })
  }

  @Test
  fun retryAfterProcessDeathReusesTheWholeCreationRequest() = runTest {
    val saved = SavedStateHandle()
    val draft = newVote(saved)
    draft.updateQuestion("Dinner?")
    draft.updateOption(0, "Market")
    draft.updateOption(1, "Restaurant")
    repository.failure = IllegalStateException("Lost response")
    draft.submitVote()
    advanceUntilIdle()
    val firstRequest = repository.createCalls.single()

    repository.failure = null
    val restoredState = afterProcessDeath(saved)
    val restored = newVote(restoredState, now.plusSeconds(60))
    assertFalse(restored.uiState.value.isSubmitting)
    assertEquals(CreateVoteError.SUBMISSION_FAILED, restored.uiState.value.error)
    restored.updateQuestion("Dinner?")
    assertEquals(CreateVoteError.SUBMISSION_FAILED, restored.uiState.value.error)
    restored.submitVote()
    advanceUntilIdle()
    assertEquals(listOf(firstRequest, firstRequest), repository.createCalls)
    assertEquals(firstRequest.uid, restored.consumeVoteCreated())

    val completed = newVote(afterProcessDeath(restoredState))
    assertEquals(firstRequest.uid, completed.consumeVoteCreated())
    assertFalse(completed.uiState.value.hasUnsavedDraft)
    completed.submitVote()
    advanceUntilIdle()
    assertEquals(2, repository.createCalls.size)
  }

  @Test
  fun editingARestoredRequestStartsANewVote() = runTest {
    val saved = SavedStateHandle()
    val draft = newVote(saved)
    draft.updateQuestion("Dinner?")
    draft.updateOption(0, "Market")
    draft.updateOption(1, "Restaurant")
    repository.failure = IllegalStateException("Lost response")
    draft.submitVote()
    advanceUntilIdle()
    val first = repository.createCalls.single()

    repository.failure = null
    val restored = newVote(afterProcessDeath(saved))
    restored.updateOption(1, "Picnic")
    assertNull(restored.uiState.value.error)
    restored.submitVote()
    advanceUntilIdle()

    val created = repository.created.single()
    assertTrue(first.uid != created.uid)
    assertEquals(listOf("Market", "Picnic"), created.options.map { it.name })
  }

  @Test
  fun oversizedPastesAreBoundedBeforeTheDraftIsSaved() {
    val saved = SavedStateHandle()
    val draft = newVote(saved)
    draft.updateQuestion("q".repeat(10_000))
    draft.updateOption(0, "o".repeat(10_000))

    val restored = newVote(afterProcessDeath(saved)).uiState.value
    assertEquals("q".repeat(500), restored.question)
    assertEquals("o".repeat(256), restored.options.first())
    assertEquals(draft.uiState.value, restored)
  }

  @Test
  fun pastingAnEmojiDoesNotSplitItsSurrogatePairAtTheDraftLimit() {
    val saved = SavedStateHandle()
    val draft = newVote(saved)
    val emoji = "\uD83D\uDE00"
    val questionPrefix = "q".repeat(499)
    val optionAtLimit = "a".repeat(254) + emoji
    val optionPrefix = "b".repeat(255)

    draft.updateQuestion(questionPrefix + emoji)
    draft.updateOption(0, optionAtLimit + "!")
    draft.updateOption(1, optionPrefix + emoji)

    val state = draft.uiState.value
    assertEquals(questionPrefix, state.question)
    assertEquals(listOf(optionAtLimit, optionPrefix), state.options)
    assertEquals(state, newVote(afterProcessDeath(saved)).uiState.value)
  }

  @Test
  fun incompleteSavedRequestKeepsTheDraftAndAllowsAFreshSubmission() = runTest {
    val saved = SavedStateHandle()
    val draft = newVote(saved)
    draft.updateQuestion("Dinner?")
    draft.updateOption(0, "Market")
    draft.updateOption(1, "Restaurant")
    repository.failure = IllegalStateException("Lost response")
    draft.submitVote()
    advanceUntilIdle()
    val firstRequest = repository.createCalls.single()
    repository.failure = null

    val incompleteRequests =
        listOf(
            "vote.submission.options" to null,
            "vote.submission.time" to null,
            "vote.submission.options" to arrayListOf("first-option"),
            "vote.submission.time" to "invalid timestamp",
        )
    for ((key, value) in incompleteRequests) {
      val incomplete = afterProcessDeath(saved).apply { set(key, value) }
      val restored = newVote(incomplete)
      assertTrue(restored.uiState.value.canSubmit)
      restored.submitVote()
      advanceUntilIdle()

      val vote = repository.createCalls.last()
      assertTrue(vote.uid != firstRequest.uid)
      assertEquals(firstRequest.question, vote.question)
      assertEquals(firstRequest.options.map { it.name }, vote.options.map { it.name })
    }
    assertEquals(4, repository.created.size)
  }

  private fun newVote(saved: SavedStateHandle, time: Instant = now) =
      CreateVoteViewModel(
          repository,
          "trip",
          "member",
          Clock.fixed(time, ZoneOffset.UTC),
          savedStateHandle = saved,
      )

  private fun afterProcessDeath(saved: SavedStateHandle) =
      SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })

  @Test
  fun fewerThanTwoOptionsCannotSubmit() = runTest {
    validDraft()
    viewModel.removeOption(0)
    assertInvalid()
    viewModel.removeOption(0)
    assertInvalid()
  }

  @Test
  fun blankQuestionCannotSubmit() = runTest {
    validDraft()
    viewModel.updateQuestion(" \n ")
    assertInvalid()
  }

  @Test
  fun anyBlankOptionCannotSubmitEvenWithTwoFilledOptions() = runTest {
    validDraft()
    viewModel.updateOption(1, " \t ")
    assertInvalid()
    viewModel.updateOption(1, "Second")
    viewModel.addOption()
    assertInvalid()
    viewModel.removeOption(2)
    assertTrue(viewModel.uiState.value.canSubmit)
    assertNull(viewModel.uiState.value.error)
  }

  @Test
  fun anEmptyOrBlankFormHasNothingToLose() {
    assertFalse(viewModel.uiState.value.hasUnsavedDraft)
    viewModel.updateQuestion(" \n ")
    viewModel.updateOption(0, " \t ")
    assertFalse(viewModel.uiState.value.hasUnsavedDraft)
  }

  @Test
  fun aTypedQuestionOrOptionIsAnUnsavedDraft() {
    viewModel.updateQuestion("Dinner?")
    assertTrue(viewModel.uiState.value.hasUnsavedDraft)
    viewModel.updateQuestion("")
    assertFalse(viewModel.uiState.value.hasUnsavedDraft)
    viewModel.updateOption(1, "Market")
    assertTrue(viewModel.uiState.value.hasUnsavedDraft)
  }

  @Test
  fun aRevoteOrACreatedVoteHasNothingToLose() {
    val revote =
        CreateVoteUiState(isRevote = true, question = "Dinner?", options = listOf("A", "B"))
    assertFalse(revote.hasUnsavedDraft)
    assertFalse(CreateVoteUiState(question = "Dinner?", createdVoteId = "vote").hasUnsavedDraft)
  }

  @Test
  fun validDraftEnablesSubmission() {
    validDraft()
    assertTrue(viewModel.uiState.value.canSubmit)
  }

  @Test
  fun submissionCreatesExpectedVoteAndExposesSuccess() = runTest {
    validDraft()
    viewModel.submitVote()
    advanceUntilIdle()
    val vote = repository.created.single()
    UUID.fromString(vote.uid)
    vote.options.forEach { UUID.fromString(it.uid) }
    assertEquals(2, vote.options.map { it.uid }.distinct().size)
    assertEquals("trip", vote.tripId)
    assertEquals("member", vote.createdByUserId)
    assertEquals("Dinner?", vote.question)
    assertEquals(listOf("Market", "Restaurant"), vote.options.map { it.name })
    assertEquals(VoteStatus.OPEN, vote.status)
    assertEquals(Timestamp(now.epochSecond, now.nano), vote.creationTime)
    assertNull(vote.closingTime)
    assertNull(vote.winningOptionId)
    assertEquals(vote.uid, viewModel.uiState.value.createdVoteId)
    assertFalse(viewModel.uiState.value.isSubmitting)
    assertNull(viewModel.uiState.value.error)
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(1, repository.created.size)
  }

  @Test
  fun loadingPreventsRepeatedSubmissionAndDraftChanges() = runTest {
    repository.gate = CompletableDeferred()
    validDraft()
    val options = viewModel.uiState.value.options
    viewModel.submitVote()
    viewModel.submitVote()
    assertTrue(viewModel.uiState.value.isSubmitting)
    assertFalse(viewModel.uiState.value.canSubmit)
    runCurrent()
    assertEquals(1, repository.createCalls.size)
    assertTrue(repository.created.isEmpty())
    viewModel.updateQuestion("Changed")
    viewModel.addOption()
    viewModel.updateOption(0, "Changed")
    viewModel.removeOption(1)
    viewModel.discardDraft()
    assertEquals("  Dinner?  ", viewModel.uiState.value.question)
    assertEquals(options, viewModel.uiState.value.options)
    repository.gate!!.complete(Unit)
    advanceUntilIdle()
    assertFalse(viewModel.uiState.value.isSubmitting)
  }

  @Test
  fun failureShowsErrorPreservesDraftAndAllowsRetry() = runTest {
    repository.failure = IllegalStateException("offline")
    validDraft()
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(CreateVoteError.SUBMISSION_FAILED, viewModel.uiState.value.error)
    assertNull(viewModel.uiState.value.createdVoteId)
    assertFalse(viewModel.uiState.value.isSubmitting)
    assertTrue(viewModel.uiState.value.canSubmit)
    assertEquals("  Dinner?  ", viewModel.uiState.value.question)
    assertTrue(repository.created.isEmpty())
    val firstAttempt = repository.createCalls.single()
    repository.failure = null
    viewModel.submitVote()
    assertNull(viewModel.uiState.value.error)
    advanceUntilIdle()
    assertNotNull(viewModel.uiState.value.createdVoteId)
    assertEquals(2, repository.createCalls.size)
    assertSame(firstAttempt, repository.createCalls.last())
    assertEquals(firstAttempt.uid, repository.created.single().uid)
    assertEquals(firstAttempt.options, repository.created.single().options)
    assertEquals(
        firstAttempt.options.map { it.uid },
        repository.created.single().options.map { it.uid },
    )
    assertEquals(firstAttempt.uid, viewModel.consumeVoteCreated())
    assertNull(viewModel.consumeVoteCreated())
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(2, repository.createCalls.size)
  }

  @Test
  fun successIsConsumedOnceWithoutUnlockingTheCompletedDraft() = runTest {
    validDraft()
    viewModel.submitVote()
    advanceUntilIdle()
    val voteId = repository.created.single().uid
    assertEquals(voteId, viewModel.consumeVoteCreated())
    assertNull(viewModel.consumeVoteCreated())
    assertNull(viewModel.uiState.value.pendingVoteCreatedId)
    assertEquals(voteId, viewModel.uiState.value.createdVoteId)
    assertFalse(viewModel.uiState.value.canSubmit)
    val completed = viewModel.uiState.value
    viewModel.updateQuestion("Changed")
    viewModel.updateOption(0, "Changed")
    viewModel.addOption()
    viewModel.removeOption(0)
    viewModel.submitVote()
    advanceUntilIdle()
    assertEquals(completed, viewModel.uiState.value)
    assertEquals(1, repository.createCalls.size)
  }

  @Test
  fun editingAfterFailureBuildsANewLogicalSubmission() = runTest {
    val edits: List<() -> Unit> =
        listOf(
            { viewModel.updateQuestion("Lunch?") },
            { viewModel.updateOption(0, "Cafe") },
            {
              viewModel.addOption()
              viewModel.updateOption(2, "Bakery")
            },
            {
              viewModel.removeOption(0)
              viewModel.addOption()
              viewModel.updateOption(1, "Bakery")
            },
        )
    for (edit in edits) {
      viewModel = newVote(SavedStateHandle())
      repository.failure = IllegalStateException("offline")
      validDraft()
      viewModel.submitVote()
      advanceUntilIdle()
      val previous = repository.createCalls.last()
      edit()
      viewModel.submitVote()
      advanceUntilIdle()
      val next = repository.createCalls.last()
      assertNotEquals(previous.uid, next.uid)
      assertTrue(
          previous.options.map { it.uid }.intersect(next.options.map { it.uid }.toSet()).isEmpty()
      )
      assertTrue(repository.created.isEmpty())
    }
  }

  @Test
  fun addingStopsAtTenAndRemovingReenablesAdding() {
    repeat(8) { viewModel.addOption() }
    assertEquals(10, viewModel.uiState.value.options.size)
    assertFalse(viewModel.uiState.value.canAddOption)
    viewModel.addOption()
    assertEquals(10, viewModel.uiState.value.options.size)
    viewModel.removeOption(9)
    assertTrue(viewModel.uiState.value.canAddOption)
    viewModel.addOption()
    assertEquals(10, viewModel.uiState.value.options.size)
  }

  @Test
  fun everySupportedOptionCountCanBeSubmitted() = runTest {
    for (count in 2..10) {
      viewModel = newVote(SavedStateHandle())
      viewModel.updateQuestion("Where next?")
      repeat(count - 2) { viewModel.addOption() }
      repeat(count) { viewModel.updateOption(it, "Option $it") }
      assertTrue(viewModel.uiState.value.canSubmit)
      viewModel.submitVote()
      advanceUntilIdle()
      assertEquals(count, repository.created.last().options.size)
    }
    assertEquals(9, repository.created.size)
  }

  @Test
  fun oversizedDraftIsInvalid() {
    val state = CreateVoteUiState(question = "Where next?", options = List(11) { "Option $it" })
    assertFalse(state.isValid)
    assertFalse(state.canSubmit)
    assertFalse(state.canAddOption)
  }

  @Test
  fun revoteSubmissionWaitsForFreshEligibilityAndCanRetryAfterAccessRecovers() = runTest {
    val original = interactionVote().copy(status = VoteStatus.CLOSED)
    val calls = mutableListOf<Vote>()
    val backend =
        object : VoteRepository by repository {
          override suspend fun createRevote(vote: Vote) {
            calls += vote
          }
        }
    var allowed = false
    val gate = CompletableDeferred<Unit>()
    val vm =
        CreateVoteViewModel(
            backend,
            "trip",
            "member",
            revoteSource = original,
            savedStateHandle = null,
            beforeSubmit = {
              gate.await()
              if (allowed) RevoteCheck.ALLOWED else RevoteCheck.NOT_ELIGIBLE
            },
        )
    vm.submitVote()
    runCurrent()
    assertTrue(vm.uiState.value.isSubmitting)
    assertTrue(calls.isEmpty())
    gate.complete(Unit)
    advanceUntilIdle()
    assertFalse(vm.uiState.value.isSubmitting)
    assertNull(vm.uiState.value.error)
    assertTrue(calls.isEmpty())
    allowed = true
    vm.submitVote()
    advanceUntilIdle()
    assertEquals(1, calls.size)
    assertEquals(calls.single().uid, vm.consumeVoteCreated())
    assertNull(vm.consumeVoteCreated())
  }

  private fun validDraft() {
    viewModel.updateQuestion("  Dinner?  ")
    viewModel.updateOption(0, " Market ")
    viewModel.updateOption(1, " Restaurant ")
  }

  private fun assertInvalid() {
    assertFalse(viewModel.uiState.value.canSubmit)
    viewModel.submitVote()
    // The synchronous guard must avoid even scheduling a repository operation.
    assertEquals(CreateVoteError.INVALID_INPUT, viewModel.uiState.value.error)
    assertFalse(viewModel.uiState.value.isSubmitting)
    assertTrue(repository.createCalls.isEmpty())
    assertTrue(repository.created.isEmpty())
  }
}

internal class FakeVoteRepository : VoteRepository {
  val backend = InMemoryVoteRepository()

  override suspend fun createRevote(vote: Vote) {
    createCalls += vote
    gate?.await()
    failure?.let { throw it }
    backend.createRevote(vote)
    created += vote
  }

  override suspend fun resolveByOwner(
      tripId: String,
      voteId: String,
      optionId: String,
      userId: String,
  ) = backend.resolveByOwner(tripId, voteId, optionId, userId)

  override suspend fun closeVote(tripId: String, voteId: String) = error("Not used")

  val createCalls = mutableListOf<Vote>()
  val created = mutableListOf<Vote>()
  var gate: CompletableDeferred<Unit>? = null
  var failure: Exception? = null

  override suspend fun createVote(vote: Vote) {
    createCalls += vote
    gate?.await()
    failure?.let { throw it }
    backend.createVote(vote)
    created += vote
  }

  override suspend fun getVote(tripId: String, voteId: String): Vote? = error("Not used")

  override fun observeVote(tripId: String, voteId: String): Flow<Vote?> = error("Not used")

  override fun observeVotes(tripId: String): Flow<List<Vote>> = error("Not used")

  override suspend fun submitBallot(tripId: String, voteId: String, ballot: VoteBallot) =
      error("Not used")

  override fun observeFinalBallotSnapshots(tripId: String, voteId: String): Flow<BallotSnapshot> =
      error("Not used")

  override fun observeBallots(tripId: String, voteId: String): Flow<List<VoteBallot>> =
      error("Not used")
}
