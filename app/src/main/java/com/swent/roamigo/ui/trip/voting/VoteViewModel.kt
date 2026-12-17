// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.voting.BallotSnapshot
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.trip.voting.calculateVoteResult
import com.swent.roamigo.model.trip.voting.confirmedResult
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Interacts with an existing vote. The caller supplies the authenticated member's ID; membership
 * authorization and one ballot per user are enforced by the repository/backend.
 *
 * @param observeParticipation Enabled only for the dialog that confirms closing this round.
 */
class VoteViewModel(
    private val voteRepository: VoteRepository,
    private val tripId: String,
    private val voteId: String,
    private val userId: String,
    private val clock: Clock = Clock.systemUTC(),
    private val observeParticipation: Boolean = false,
    private val canWrite: () -> Boolean = { true },
) : ViewModel() {
  private val _uiState = MutableStateFlow<VoteUiState>(VoteUiState.Loading)
  val uiState: StateFlow<VoteUiState> = _uiState.asStateFlow()
  private var observationJob: Job? = null

  init {
    loadVote()
  }

  /** Loads the vote again after a failure. */
  fun retryLoad() {
    when (val state = _uiState.value) {
      is VoteUiState.LoadError -> if (state.canRetry) loadVote()
      is VoteUiState.Ready -> {
        if (state.syncState != VoteSyncState.Failed || state.isSubmitting || state.isClosing) return
        val previous = observationJob
        previous?.cancel()
        updateReady { it.copy(syncState = VoteSyncState.Retrying) }
        observationJob = viewModelScope.launch {
          previous?.join()
          observeBallots()
        }
      }
      VoteUiState.Loading,
      is VoteUiState.Final -> Unit
    }
  }

  private fun loadVote() {
    val previous = observationJob
    previous?.cancel()
    _uiState.value = VoteUiState.Loading
    observationJob = viewModelScope.launch {
      previous?.join()
      try {
        voteRepository.getVote(tripId, voteId)
            ?: run {
              _uiState.value = VoteUiState.LoadError(VoteLoadError.NOT_FOUND)
              return@launch
            }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        _uiState.value = VoteUiState.LoadError(VoteLoadError.VOTE_FAILED)
        return@launch
      }
      observeBallots()
    }
  }

  /** Closes only the creator's open vote, claiming the operation before launching the write. */
  fun closeVote() {
    val state = _uiState.value as? VoteUiState.Ready ?: return
    if (!state.canClose) return
    updateReady { it.copy(closingState = VoteSubmissionState.Submitting) }
    viewModelScope.launch {
      if (!canWrite()) {
        updateReady { it.copy(closingState = VoteSubmissionState.Failed) }
        return@launch
      }
      try {
        voteRepository.closeVote(tripId, voteId)
        loadVote()
      } catch (cancelled: CancellationException) {
        updateReady { it.copy(closingState = VoteSubmissionState.Idle) }
        throw cancelled
      } catch (_: Exception) {
        // A concurrent close (or an ambiguous write result) is confirmed by reading the backend.
        val current = lookupAfterFailedClose()
        if (current?.status == VoteStatus.CLOSED) {
          loadVote()
        } else {
          updateReady { it.copy(closingState = VoteSubmissionState.Failed) }
        }
      }
    }
  }

  private suspend fun observeBallots() {
    try {
      val votes =
          voteRepository.observeVote(tripId, voteId).distinctUntilChanged().onEach { current ->
            clearFinalResult()
            if (observeParticipation && current?.status == VoteStatus.OPEN) {
              // The replacement ballot listener may take time to deliver its first snapshot.
              updateReady {
                it.copy(
                    vote = current,
                    isCreator = current.createdByUserId == userId,
                    missingVoters = null,
                    syncState = VoteSyncState.Retrying,
                )
              }
            }
          }
      votes.collectLatest { current ->
        if (current == null) {
          _uiState.value = VoteUiState.LoadError(VoteLoadError.NOT_FOUND)
          return@collectLatest
        }
        observeCurrentBallots(current)
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      _uiState.update { state ->
        when (state) {
          is VoteUiState.Ready ->
              state.copy(
                  syncState = VoteSyncState.Failed,
                  missingVoters = null,
                  optionByVoter = null,
              )
          else -> VoteUiState.LoadError(VoteLoadError.BALLOTS_FAILED)
        }
      }
    }
  }

  private suspend fun observeCurrentBallots(current: Vote) {
    if (current.status == VoteStatus.CLOSED) {
      _uiState.value = VoteUiState.Loading
      voteRepository
          .observeFinalBallotSnapshots(tripId, voteId)
          .onCompletion { clearFinalResult() }
          .collect { snapshot ->
            _uiState.value =
                snapshot.confirmedResult(current.options, userId)?.let {
                  VoteUiState.Closed(current, it)
                } ?: VoteUiState.AwaitingFinal(snapshot.source)
          }
    } else if (observeParticipation && current.createdByUserId == userId) {
      observeClosingParticipation(current)
    } else {
      voteRepository
          .observeBallotSnapshots(tripId, voteId)
          .failOnBallotListenerCompletion()
          .collect { snapshot ->
            val result = calculateVoteResult(current.options, snapshot.ballots, userId)
            publishBallots(
                current,
                result,
                includeAttribution = snapshot.source == VoteSnapshotSource.SERVER_CONFIRMED,
            )
          }
    }
  }

  private fun clearFinalResult() {
    _uiState.update { if (it is VoteUiState.Final) VoteUiState.Loading else it }
  }

  private suspend fun observeClosingParticipation(current: Vote) {
    // Membership is advisory. Never wait for it or propagate its errors to ballot sync.
    val members =
        flow<Set<String>?> {
              emit(null)
              emitAll(voteRepository.observeConfirmedMemberIds(tripId))
              emit(null)
            }
            .catch { emit(null) }
    voteRepository
        .observeBallotSnapshots(tripId, voteId)
        .failOnBallotListenerCompletion()
        .map { calculateVoteResult(current.options, it.ballots, userId) to it.source }
        .combine(members) { (result, source), ids -> result to missingVoters(result, source, ids) }
        .collect { (result, missing) ->
          // Close confirmation shows a participation warning and has no options to attribute.
          publishBallots(current, result, missing, includeAttribution = false)
        }
  }

  private fun missingVoters(
      result: VoteResult,
      source: VoteSnapshotSource,
      members: Set<String>?,
  ): Int? {
    if (source != VoteSnapshotSource.SERVER_CONFIRMED || members == null || userId !in members)
        return null
    val choices = result.optionByVoter ?: return null
    return members.count { it !in choices }.takeIf { it > 0 }
  }

  private fun publishBallots(
      current: Vote,
      result: VoteResult,
      missing: Int? = null,
      includeAttribution: Boolean,
  ) {
    _uiState.update { state ->
      when (state) {
        is VoteUiState.Ready -> state.withBallotSnapshot(result, missing, includeAttribution)
        VoteUiState.Loading ->
            VoteUiState.Ready(
                current,
                result.currentUserOptionId,
                isCreator = current.createdByUserId == userId,
                voteCounts = result.counts,
                optionByVoter = result.optionByVoter.takeIf { includeAttribution },
                missingVoters = missing,
            )
        else -> state
      }
    }
  }

  /** Chooses the option the user votes for. */
  fun selectOption(optionId: String) {
    val state = _uiState.value as? VoteUiState.Ready ?: return
    if (!state.canSelect || state.vote.options.none { it.uid == optionId }) return
    updateReady { it.copy(selectedOptionId = optionId, submissionState = VoteSubmissionState.Idle) }
  }

  private suspend fun lookupAfterFailedClose(): Vote? =
      try {
        voteRepository.getVote(tripId, voteId)
      } catch (cancelled: CancellationException) {
        updateReady { it.copy(closingState = VoteSubmissionState.Idle) }
        throw cancelled
      } catch (_: Exception) {
        null
      }

  /** Sends the user's ballot. */
  fun submitVote() {
    val state = _uiState.value as? VoteUiState.Ready ?: return
    if (!state.canSubmit) return
    if (!canWrite()) {
      updateReady { it.copy(submissionState = VoteSubmissionState.Failed) }
      return
    }
    val optionId = requireNotNull(state.selectedOptionId)
    // Claim submission synchronously so repeated taps cannot schedule multiple writes.
    updateReady { it.copy(submissionState = VoteSubmissionState.Submitting) }
    viewModelScope.launch {
      try {
        val currentVote = voteRepository.getVote(tripId, voteId)
        if (currentVote == null) {
          observationJob?.cancel()
          _uiState.value = VoteUiState.LoadError(VoteLoadError.NOT_FOUND)
          return@launch
        }
        if (currentVote.status != VoteStatus.OPEN) {
          loadVote()
          return@launch
        }
        require(currentVote.options.any { it.uid == optionId })
        val now = clock.instant()
        val ballot = VoteBallot(userId, optionId, Timestamp(now.epochSecond, now.nano))
        if (!canWrite()) {
          updateReady { it.copy(submissionState = VoteSubmissionState.Failed) }
          return@launch
        }
        voteRepository.submitBallot(tripId, voteId, ballot)
        // The listener, not this write's completion, confirms the persisted selection. It may
        // already have emitted the echo, or emit it later; neither ordering discards the draft.
        updateReady { it.copy(submissionState = VoteSubmissionState.Saved) }
      } catch (cancelled: CancellationException) {
        updateReady { it.copy(submissionState = VoteSubmissionState.Idle) }
        throw cancelled
      } catch (_: Exception) {
        updateReady { it.copy(submissionState = VoteSubmissionState.Failed) }
      }
    }
  }

  private fun updateReady(transform: (VoteUiState.Ready) -> VoteUiState.Ready) {
    _uiState.update { if (it is VoteUiState.Ready) transform(it) else it }
  }
}

/** Remote changes follow a clean selection, but cannot replace a draft or an in-flight choice. */
private fun VoteUiState.Ready.withBallotSnapshot(
    result: VoteResult,
    missing: Int?,
    includeAttribution: Boolean,
): VoteUiState.Ready =
    copy(
        persistedOptionId = result.currentUserOptionId,
        missingVoters = missing,
        voteCounts = result.counts,
        optionByVoter = result.optionByVoter.takeIf { includeAttribution },
        selectedOptionId =
            if (hasUnsavedSelection || isSubmitting) selectedOptionId
            else result.currentUserOptionId,
        syncState = VoteSyncState.Synced,
    )

internal fun Flow<BallotSnapshot>.failOnBallotListenerCompletion(): Flow<BallotSnapshot> =
    onCompletion { cause ->
      if (cause == null) error("Ballot listener ended")
    }
