// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.voting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.isWritableBy
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteRepository
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the tie resolution dialog shows. */
data class TieResolutionState(
    val eligibility: ResolutionEligibility = ResolutionEligibility.Loading,
    val refreshing: Boolean = false,
    val revoteSource: Vote? = null,
    val ownerVoteId: String? = null,
    val ownerOptions: List<VoteOption> = emptyList(),
    val selectedOptionId: String? = null,
    val submitting: Boolean = false,
    val failed: Boolean = false,
) {
  val canResolve: Boolean
    get() = eligibility.canResolve

  val isOwner: Boolean
    get() = (eligibility as? ResolutionEligibility.Ready)?.isOwner == true
}

/** Whether a revote may start. */
enum class RevoteCheck {
  ALLOWED,
  NOT_ELIGIBLE,
  RESULT_UNCONFIRMED,
  RESULT_CHANGED,
}

/**
 * Owns resolution drafts; all writes revalidate final results and permissions in the repository.
 */
class TieResolutionViewModel(
    private val repository: VoteRepository,
    private val tripRepository: TripRepository,
    private val tripId: String,
    private val userId: String,
    private var readOnly: Boolean,
    private val clock: Clock = Clock.systemDefaultZone(),
) : ViewModel() {
  private val _state = MutableStateFlow(TieResolutionState())
  val state = _state.asStateFlow()

  private var eligibilityRequest: Deferred<ResolutionEligibility>? = null

  init {
    refreshEligibility()
  }

  /** Tells the ViewModel whether the trip is read-only. */
  internal fun updateReadOnly(value: Boolean) {
    if (readOnly == value) return
    readOnly = value
    if (value) invalidateDraft()
    refreshEligibility()
  }

  /** Single-flight refresh on retry, resume, calendar-day changes and before each write. */
  fun refreshEligibility() {
    viewModelScope.launch { reloadEligibility() }
  }

  private suspend fun reloadEligibility(): ResolutionEligibility {
    val request =
        eligibilityRequest?.takeIf { it.isActive }
            ?: viewModelScope
                .async {
                  // Keep the last result visible; only the initial state is Loading.
                  _state.update { it.copy(refreshing = true) }
                  val eligibility =
                      try {
                        val trip = tripRepository.getTrip(tripId)
                        if (trip == null) ResolutionEligibility.Failed(missingTrip = true)
                        else
                            ResolutionEligibility.Ready(
                                isOwner = trip.ownerId == userId,
                                restriction =
                                    when {
                                      readOnly -> ResolutionRestriction.READ_ONLY
                                      trip.isWritableBy(userId, LocalDate.now(clock), clock.zone) ->
                                          null
                                      userId !in trip.memberIds -> ResolutionRestriction.NOT_MEMBER
                                      else -> ResolutionRestriction.ENDED
                                    },
                            )
                      } catch (cancelled: CancellationException) {
                        _state.update { it.copy(refreshing = false) }
                        throw cancelled
                      } catch (_: Exception) {
                        ResolutionEligibility.Failed()
                      }
                  _state.update { it.copy(eligibility = eligibility, refreshing = false) }
                  eligibility
                }
                .also { eligibilityRequest = it }
    return request.await()
  }

  /** Refreshes eligibility, then checks the latest observed tie before a revote write. */
  fun validateRevoteSubmission(
      retryVoteId: String?,
      votesState: StateFlow<VotesUiState>,
      canWrite: () -> Boolean = { true },
  ): Deferred<RevoteCheck> = viewModelScope.async {
    if (!reloadEligibility().canResolve) RevoteCheck.NOT_ELIGIBLE
    else currentRevoteCheck(retryVoteId, votesState.value, canWrite)
  }

  /** Rechecks observed eligibility at the write boundary after the refresh has been awaited. */
  internal fun currentRevoteCheck(
      retryVoteId: String?,
      votesState: VotesUiState,
      canWrite: () -> Boolean,
  ): RevoteCheck {
    if (!_state.value.canResolve || !canWrite()) return RevoteCheck.NOT_ELIGIBLE
    val source = _state.value.revoteSource ?: return RevoteCheck.RESULT_CHANGED
    val state = votesState as? VotesUiState.Ready ?: return RevoteCheck.RESULT_UNCONFIRMED
    val vote =
        state.closedVotes.firstOrNull { it.uid == source.uid } ?: return RevoteCheck.RESULT_CHANGED
    if (!state.allowsResolutionDraft(vote.uid)) return RevoteCheck.RESULT_CHANGED
    // The backend can acknowledge an already committed retry with the same child ID.
    if (retryVoteId != null && vote.nextRoundVoteId == retryVoteId) return RevoteCheck.ALLOWED
    if (state.syncState != VotesSyncState.SYNCED) return RevoteCheck.RESULT_UNCONFIRMED
    if (
        vote.nextRoundVoteId != null ||
            vote.resolvedOptionId != null ||
            vote.question != source.question ||
            vote.round != source.round
    ) {
      return RevoteCheck.RESULT_CHANGED
    }
    if (
        vote.uid in state.suggestionVoting.suggestionVoteIds &&
            !state.suggestionVoting.linksConfirmed
    )
        return RevoteCheck.RESULT_UNCONFIRMED
    val result = state.finalSummaries[vote.uid] ?: return RevoteCheck.RESULT_UNCONFIRMED
    if (!state.allowsVoteAction(vote.uid, SuggestionOutcome.UNRESOLVED_TIE))
        return RevoteCheck.RESULT_CHANGED
    val tiedOptions = vote.options.filter { it.uid in result.winningOptionIds }
    return if (result.isTie && tiedOptions == source.options) RevoteCheck.ALLOWED
    else RevoteCheck.RESULT_CHANGED
  }

  private fun eligible(closed: VoteUiState.Closed): Boolean =
      _state.value.canResolve && !_state.value.submitting && closed.isUnresolvedTie

  /** Starts a revote of the tied vote [closed]. */
  fun startRevote(closed: VoteUiState.Closed) {
    if (!eligible(closed)) return
    _state.update {
      it.copy(
          revoteSource =
              closed.vote.copy(
                  options =
                      closed.vote.options.filter { option ->
                        option.uid in closed.result.winningOptionIds
                      }
              ),
          failed = false,
      )
    }
  }

  /** Starts the owner's decision on the tied vote [closed]. */
  fun startOwnerDecision(closed: VoteUiState.Closed) {
    if (!eligible(closed) || !_state.value.isOwner) return
    _state.update {
      it.copy(
          ownerVoteId = closed.vote.uid,
          ownerOptions =
              closed.vote.options.filter { option -> option.uid in closed.result.winningOptionIds },
          selectedOptionId = null,
          failed = false,
      )
    }
  }

  /** Selects the option the owner decides for. */
  fun selectOwnerOption(id: String) {
    if (_state.value.submitting || _state.value.ownerOptions.none { it.uid == id }) return
    _state.update { it.copy(selectedOptionId = id) }
  }

  /** Closes the dialog, unless a decision is being submitted. */
  fun dismiss() {
    if (!_state.value.submitting) invalidateDraft()
  }

  /** Discards the draft of a revote or decision. */
  internal fun invalidateDraft() {
    _state.update {
      it.copy(
          revoteSource = null,
          ownerVoteId = null,
          ownerOptions = emptyList(),
          selectedOptionId = null,
          failed = false,
      )
    }
  }

  /** Submits the owner's decision on [closed]. */
  fun confirmOwnerDecision(
      closed: VoteUiState.Closed,
      currentTie: () -> VoteUiState.Closed? = { closed },
  ) {
    val selected = _state.value.selectedOptionId ?: return
    if (closed.vote.uid != _state.value.ownerVoteId) return
    if (!eligible(closed) || !_state.value.isOwner || selected !in closed.result.winningOptionIds)
        return
    _state.update { it.copy(submitting = true, failed = false) }
    viewModelScope.launch {
      try {
        val eligibility = reloadEligibility()
        if (!canConfirmOwnerDecision(closed, eligibility, currentTie)) return@launch
        repository.resolveByOwner(tripId, closed.vote.uid, selected, userId)
        _state.update {
          it.copy(
              submitting = false,
              ownerVoteId = null,
              ownerOptions = emptyList(),
              selectedOptionId = null,
          )
        }
      } catch (cancelled: CancellationException) {
        _state.update { it.copy(submitting = false) }
        throw cancelled
      } catch (_: Exception) {
        _state.update { it.copy(failed = true) }
      } finally {
        _state.update { it.copy(submitting = false) }
      }
    }
  }

  private fun canConfirmOwnerDecision(
      closed: VoteUiState.Closed,
      eligibility: ResolutionEligibility,
      currentTie: () -> VoteUiState.Closed?,
  ): Boolean {
    if (_state.value.ownerVoteId != closed.vote.uid) return false
    if (
        eligibility is ResolutionEligibility.Ready &&
            (!eligibility.canResolve || !eligibility.isOwner)
    ) {
      invalidateDraft()
      return false
    }
    if (!eligibility.canResolve) return false
    val refreshedTie = currentTie()
    if (refreshedTie == null) {
      _state.update { it.copy(failed = true) }
      return false
    }
    if (refreshedTie.result.winningOptionIds != closed.result.winningOptionIds) {
      invalidateDraft()
      return false
    }
    return true
  }

  companion object {
    internal fun factory(
        repository: VoteRepository,
        trips: TripRepository,
        tripId: String,
        userId: String,
        readOnly: Boolean,
        clock: Clock,
    ) = viewModelFactory {
      initializer { TieResolutionViewModel(repository, trips, tripId, userId, readOnly, clock) }
    }
  }
}
