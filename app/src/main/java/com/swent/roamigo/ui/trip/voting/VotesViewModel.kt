// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.trip.voting.SuggestionVoteLineage
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteSnapshot
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.trip.voting.calculateVoteResult
import com.swent.roamigo.model.trip.voting.confirmedResult
import com.swent.roamigo.model.trip.voting.resolveSuggestionVoteLineages
import com.swent.roamigo.ui.trip.TripActivityObservation
import com.swent.roamigo.ui.trip.TripActivityState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * Observes the votes belonging to one trip. The repository owns data access and listener cleanup;
 * ballot summaries are collected only while the UI is subscribed. Drafts belong to [VoteViewModel].
 */
class VotesViewModel(
    private val voteRepository: VoteRepository,
    val tripId: String,
    private val userId: String,
    private val hintStore: VotesHintStore = NoVotesHint,
    private val activityObservation: TripActivityObservation? = null,
) : ViewModel() {
  private val _uiState = MutableStateFlow<VotesUiState>(VotesUiState.Loading)
  val uiState: StateFlow<VotesUiState> = _uiState.asStateFlow()

  /**
   * One state instead of a "visible" flag and a "reopened" flag, so a hint that is hidden but
   * reopened cannot exist.
   */
  private enum class HintState {
    Hidden,
    /** Shown because the user has not seen it yet. A dismissal elsewhere hides it. */
    FirstVisit,
    /** Shown because the user asked for it. It stays until they dismiss it. */
    Reopened,
  }

  private var hintState = if (hintStore.isSeen()) HintState.Hidden else HintState.FirstVisit
  private val _hintVisible = MutableStateFlow(hintState != HintState.Hidden)

  /**
   * Whether to explain how votes work: on the first visit, and again whenever the user asks for it.
   */
  val hintVisible: StateFlow<Boolean> = _hintVisible.asStateFlow()

  /** The only place that changes the hint, so the state and what the screen sees cannot differ. */
  private fun setHint(state: HintState) {
    hintState = state
    _hintVisible.value = state != HintState.Hidden
  }

  private var observationJob: Job? = null

  init {
    observeVotes()
  }

  /** Restarts a failed or unconfirmed observation, keeping displayed votes visible. */
  fun retry(missingVoteId: String? = null) {
    val state = _uiState.value
    if (
        state == VotesUiState.Error ||
            (state is VotesUiState.Ready &&
                (state.syncState == VotesSyncState.FAILED ||
                    (missingVoteId != null &&
                        state.syncState == VotesSyncState.SYNCED &&
                        state.voteSource != VoteSnapshotSource.SERVER_CONFIRMED &&
                        state.liveVotes.none { it.uid == missingVoteId } &&
                        state.closedVotes.none { it.uid == missingVoteId })))
    ) {
      observeVotes()
    }
  }

  /** Hides the hint for good. */
  fun dismissHint() {
    setHint(HintState.Hidden)
    hintStore.markSeen()
  }

  /** Shows the hint again on request. It does not clear the "seen" flag. */
  fun showHint() {
    setHint(HintState.Reopened)
  }

  /**
   * Hides the hint if it was dismissed elsewhere, e.g. by another instance of this screen: the flag
   * is shared by the whole app. It never shows the hint again, so a dismissal whose saving failed
   * is not undone.
   */
  fun refreshHint() {
    // A hint the user asked for stays until they dismiss it, whatever the stored flag says.
    if (hintState == HintState.FirstVisit && hintStore.isSeen()) setHint(HintState.Hidden)
  }

  /** Returns the current state for a displayed vote, ignoring stale or unknown selections. */
  internal fun stateForVote(voteId: String): VotesUiState.Ready? {
    if (activityObservation?.activityState?.value is TripActivityState.Invalidated) return null
    val state = _uiState.value as? VotesUiState.Ready ?: return null
    return state.takeIf {
      it.liveVotes.any { vote -> vote.uid == voteId } ||
          it.closedVotes.any { vote -> vote.uid == voteId }
    }
  }

  private fun observeVotes() {
    val previous = observationJob
    previous?.cancel()
    val ready = _uiState.value as? VotesUiState.Ready
    _uiState.value = ready?.copy(syncState = VotesSyncState.RETRYING) ?: VotesUiState.Loading
    observationJob = viewModelScope.launch {
      // Finish cancellation before registering another listener, including during a fast retry.
      previous?.join()
      _uiState.subscriptionCount
          .map { it > 0 }
          .distinctUntilChanged()
          .collectLatest { active ->
            if (!active) return@collectLatest
            try {
              observeTripVotes()
            } catch (cancelled: CancellationException) {
              val latest = (_uiState.value as? VotesUiState.Ready)?.withoutVoters()
              if (latest != null) {
                _uiState.value =
                    if (activityObservation == null) latest
                    else
                        latest.copy(
                            finalSummaries = emptyMap(),
                            finalBallotSources = emptyMap(),
                            suggestionVoting =
                                SuggestionVotingState(
                                    suggestionVoteIds = latest.suggestionVoting.suggestionVoteIds,
                                    historicalVoteIds = latest.suggestionVoting.historicalVoteIds,
                                ),
                            activityState =
                                (activityObservation.activityState.value
                                    as? TripActivityState.Invalidated) ?: TripActivityState.Loading,
                            voteSource = VoteSnapshotSource.UNKNOWN,
                        )
              }
              throw cancelled
            } catch (_: Exception) {
              markObservationFailed()
              return@collectLatest
            }
            // A completed stream cannot supply current ballot results. Retry may start it again.
            markObservationFailed()
          }
    }
  }

  private fun VotesUiState.Ready.withoutVoters() =
      copy(
          liveSummaries = liveSummaries.mapValues { it.value.copy(optionByVoter = null) },
      )

  private fun markObservationFailed() {
    val latest =
        (_uiState.value as? VotesUiState.Ready)?.takeIf {
          it.hasVotes || it.suggestionVoting.suggestions.isNotEmpty()
        }
    _uiState.value =
        latest?.withoutVoters()?.copy(syncState = VotesSyncState.FAILED) ?: VotesUiState.Error
  }

  private suspend fun observeTripVotes() = coroutineScope {
    TripVotesObservation(this).collect()
    // Cancel the ballot and shared-state collectors before joining the completed scope.
    coroutineContext.cancelChildren()
  }

  private inner class TripVotesObservation(private val scope: CoroutineScope) {
    private var votes = emptyList<Vote>()
    private var voteSnapshot: VoteSnapshot? = null
    private var activities: TripActivityState = TripActivityState.Loading
    private var lineage: SuggestionVoteLineage? = null
    // Mutations stay on the ViewModel Main dispatcher in this structured scope and its
    // children, so ordinary mutable maps are safe without synchronization.
    private val listeners = mutableMapOf<String, Job>()
    private val results = mutableMapOf<String, VoteResult>()
    private val ballotSources = mutableMapOf<String, VoteSnapshotSource>()

    private val sharedActivities = activityObservation?.takeIf { userId.isNotBlank() }

    suspend fun collect() {
      sharedActivities?.let { observation ->
        scope.launch { observation.activityState.collect(::updateActivities) }
      }
      voteRepository
          .observeVoteSnapshots(tripId)
          .distinctUntilChanged()
          .onCompletion {
            if (it !is CancellationException) {
              voteSnapshot = voteSnapshot?.copy(source = VoteSnapshotSource.UNKNOWN)
              publish()
            }
          }
          .collect { snapshot -> updateVotes(snapshot) }
    }

    private suspend fun updateVotes(snapshot: VoteSnapshot) {
      val retained = _uiState.value as? VotesUiState.Ready
      if (
          voteSnapshot == null &&
              snapshot.source == VoteSnapshotSource.CACHED &&
              snapshot.votes.isEmpty() &&
              retained?.hasVotes == true
      ) {
        // An empty cache during reconnection does not supersede the retained vote payload.
        _uiState.value =
            retained.copy(syncState = VotesSyncState.SYNCED, voteSource = snapshot.source)
        return
      }
      if (voteSnapshot?.votes == snapshot.votes) {
        voteSnapshot = snapshot
        publish()
        return
      }
      val next =
          snapshot.votes.sortedWith(compareByDescending<Vote> { it.creationTime }.thenBy { it.uid })
      val cancelled = removeObsoleteBallotListeners(next)
      votes = next
      voteSnapshot = snapshot
      updateLineage()
      publish()
      cancelled.forEach { it.cancel() }
      cancelled.joinAll()
      startMissingBallotListeners()
    }

    private fun removeObsoleteBallotListeners(next: List<Vote>): List<Job> {
      val byId = next.associateBy { it.uid }
      val previousById = votes.associateBy { it.uid }
      // Retain unchanged listeners. At closure, discard the live snapshot and wait for a fresh
      // ballot observation rather than announcing its potentially stale leader as the winner.
      val obsolete =
          listeners.keys.filter { id ->
            val previous = previousById.getValue(id)
            val current = byId[id]
            current == null ||
                previous.status != current.status ||
                previous.options != current.options
          }
      return obsolete.map { id ->
        results.remove(id)
        ballotSources.remove(id)
        listeners.getValue(id).also { listeners.remove(id) }
      }
    }

    private fun startMissingBallotListeners() {
      votes
          .filter { it.uid !in listeners }
          .forEach { vote ->
            listeners[vote.uid] = scope.launch {
              observeVoteBallots(vote) { result, source ->
                results.storeOrRemove(vote.uid, result)
                ballotSources.storeOrRemove(vote.uid, source)
                publish()
              }
            }
          }
    }

    private fun updateLineage() {
      lineage = sharedActivities?.let {
        resolveSuggestionVoteLineages(tripId, activities.snapshot?.activities.orEmpty(), votes)
      }
    }

    private fun updateActivities(next: TripActivityState) {
      val payloadChanged = activities.snapshot?.activities != next.snapshot?.activities
      activities = next
      if (payloadChanged) updateLineage()
      if (voteSnapshot == null && next is TripActivityState.Invalidated) {
        _uiState.update { state ->
          if (state is VotesUiState.Ready) {
            state.copy(
                activityState = next,
                suggestionVoting = state.suggestionVoting.copy(suggestions = emptyList()),
            )
          } else state
        }
      }
      publish()
    }

    private fun publish() {
      val source = voteSnapshot?.source ?: VoteSnapshotSource.UNKNOWN
      if (voteSnapshot == null && activityObservation == null) return
      val open = votes.filter { it.status == VoteStatus.OPEN }
      val closed = votes.filter { it.status == VoteStatus.CLOSED }
      val finalSummaries =
          closed.mapNotNull { vote -> results[vote.uid]?.let { vote.uid to it } }.toMap()
      val suggestionVoting =
          lineage?.let { deriveSuggestionVoting(activities, source, it, finalSummaries) }
              ?: SuggestionVotingState()
      if (
          voteSnapshot == null &&
              (suggestionVoting.suggestions.isEmpty() ||
                  (_uiState.value as? VotesUiState.Ready)?.hasVotes == true)
      )
          return
      val ready =
          VotesUiState.Ready(
              open,
              closed,
              liveSummaries =
                  open
                      .mapNotNull { vote ->
                        results[vote.uid]?.let { result ->
                          vote.uid to
                              LiveVoteSummary(
                                  result.counts,
                                  result.currentUserOptionId != null,
                                  vote.createdByUserId == userId,
                                  result.optionByVoter.takeIf {
                                    ballotSources[vote.uid] == VoteSnapshotSource.SERVER_CONFIRMED
                                  },
                              )
                        }
                      }
                      .toMap(),
              finalSummaries = finalSummaries,
              finalBallotSources =
                  closed
                      .mapNotNull { vote -> ballotSources[vote.uid]?.let { vote.uid to it } }
                      .toMap(),
              suggestionVoting = suggestionVoting,
              activityState = activities.takeIf { activityObservation != null },
              voteSource = source,
          )
      _uiState.value =
          ready.takeIf {
            it.hasVotes ||
                suggestionVoting.suggestions.isNotEmpty() ||
                source == VoteSnapshotSource.CACHED ||
                // A missing suggestion in unconfirmed data is not evidence of an empty trip.
                (activityObservation != null && !suggestionVoting.linksConfirmed)
          } ?: VotesUiState.Empty
    }
  }

  private suspend fun observeVoteBallots(
      vote: Vote,
      publish: (VoteResult?, VoteSnapshotSource?) -> Unit,
  ) {
    if (vote.status == VoteStatus.CLOSED) {
      voteRepository
          .observeFinalBallotSnapshots(tripId, vote.uid)
          .onCompletion { publish(null, null) }
          .collect { snapshot ->
            publish(snapshot.confirmedResult(vote.options, userId), snapshot.source)
          }
    } else {
      voteRepository
          .observeBallotSnapshots(tripId, vote.uid)
          .onCompletion { if (it == null) error("Ballot listener ended") }
          .collect { snapshot ->
            publish(calculateVoteResult(vote.options, snapshot.ballots, userId), snapshot.source)
          }
    }
  }

  companion object {
    internal fun factory(
        repository: VoteRepository,
        tripId: String,
        userId: String,
        hintStore: VotesHintStore,
        activityObservation: TripActivityObservation?,
    ) = viewModelFactory {
      initializer { VotesViewModel(repository, tripId, userId, hintStore, activityObservation) }
    }
  }
}

private fun <T> MutableMap<String, T>.storeOrRemove(id: String, value: T?) {
  if (value == null) remove(id) else put(id, value)
}
