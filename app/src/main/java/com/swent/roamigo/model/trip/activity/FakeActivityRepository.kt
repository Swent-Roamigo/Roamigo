// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.validDocumentId
import com.swent.roamigo.model.trip.voting.Vote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * Configurable in-memory implementation of [ActivityRepository] and [SuggestionVoteRepository].
 *
 * Tests and previews can start from existing activities and make writes fail, without depending on
 * Firebase. Created, edited and removed activities are kept in memory and emitted to observers. It
 * does not check trip membership.
 *
 * @param activities the activities that already exist.
 * @param failure thrown by every operation when set. Creation wraps unexpected failures as
 *   [ActivityCreationException.Unknown], edits and removals as [ActivityChangeException.Unknown],
 *   and every operation propagates cancellation.
 * @param currentUserId the signed-in user who authors created activities, or `null` when signed
 *   out.
 * @param votes existing votes, including fixtures for valid and conflicting pairs.
 */
class FakeActivityRepository(
    activities: List<Activity> = emptyList(),
    private val failure: Exception? = null,
    private val currentUserId: String? = "fake-user",
    votes: List<Vote> = emptyList(),
) : ActivityRepository, SuggestionVoteRepository {

  private data class State(val activities: List<Activity>, val votes: List<Vote>)

  private val stored = MutableStateFlow(State(activities, votes))

  override suspend fun createActivity(
      tripId: String,
      activityId: String,
      draft: ActivityDraft,
  ): Activity {
    val authorId = author()
    validDocumentId(tripId)
    validDocumentId(activityId)
    val type = ActivityType.ACCEPTED

    synchronized(stored) {
      stored.value.activities
          .find { it.tripId == tripId && it.uid == activityId }
          ?.let {
            return it.requireCreationMatch(authorId, type)
          }
      val errors = draft.validate(startRequired = true)
      if (errors.isNotEmpty()) throw ActivityCreationException.Validation(errors)
      val created = draft.toActivity(activityId, tripId, authorId, Timestamp.now(), type)
      stored.value = stored.value.copy(activities = stored.value.activities + created)
      return created
    }
  }

  override suspend fun updateActivity(
      tripId: String,
      activityId: String,
      draft: ActivityDraft,
  ): Activity {
    requireChangeAllowed(tripId, activityId)
    synchronized(stored) {
      val activities = stored.value.activities
      val index = activities.indexOfFirst { it.tripId == tripId && it.uid == activityId }
      if (index < 0) throw ActivityChangeException.NotFound()
      val updated = activities[index].withDetailsOf(draft)
      stored.value =
          stored.value.copy(activities = activities.toMutableList().apply { set(index, updated) })
      return updated
    }
  }

  override suspend fun deleteActivity(tripId: String, activityId: String) {
    requireChangeAllowed(tripId, activityId)
    synchronized(stored) {
      val activities = stored.value.activities
      val existing = activities.find { it.tripId == tripId && it.uid == activityId } ?: return
      if (existing.activityType != ActivityType.ACCEPTED) {
        throw ActivityChangeException.NotAccepted(existing.activityType)
      }
      stored.value = stored.value.copy(activities = activities - existing)
    }
  }

  override suspend fun getAcceptedActivity(tripId: String, activityId: String): Activity? {
    failure?.let { throw it }
    validDocumentId(tripId)
    validDocumentId(activityId)
    return stored.value.activities.find {
      it.tripId == tripId && it.uid == activityId && it.activityType == ActivityType.ACCEPTED
    }
  }

  private fun requireChangeAllowed(tripId: String, activityId: String) {
    throwConfiguredFailure<ActivityChangeException> { ActivityChangeException.Unknown(it) }
    currentUserId ?: throw ActivityChangeException.NotAuthenticated()
    validDocumentId(tripId)
    validDocumentId(activityId)
  }

  override suspend fun createSuggestionWithVote(
      tripId: String,
      suggestionId: String,
      draft: ActivityDraft,
  ): SuggestionWithVote = createSuggestionPair(tripId, suggestionId, draft, expectedAuthorId = null)

  override suspend fun createSuggestionWithVote(
      tripId: String,
      suggestionId: String,
      draft: ActivityDraft,
      expectedAuthorId: String,
  ): SuggestionWithVote = createSuggestionPair(tripId, suggestionId, draft, expectedAuthorId)

  private suspend fun createSuggestionPair(
      tripId: String,
      suggestionId: String,
      draft: ActivityDraft,
      expectedAuthorId: String?,
  ): SuggestionWithVote {
    val authorId = author()
    if (expectedAuthorId != null && authorId != expectedAuthorId) {
      throw ActivityCreationException.PermissionDenied()
    }
    validateFirestoreDocumentId(tripId)
    val voteId = initialSuggestionVoteId(suggestionId)
    currentCoroutineContext().ensureActive()
    synchronized(stored) {
      val state = stored.value
      val activity = state.activities.find { it.tripId == tripId && it.uid == suggestionId }
      val vote = state.votes.find { it.tripId == tripId && it.uid == voteId }
      if (activity != null || vote != null) {
        return storedSuggestionPair(activity, vote, tripId, suggestionId, voteId, authorId)
      }
      val pair = draft.newSuggestionPair(tripId, suggestionId, voteId, authorId)
      stored.value = State(state.activities + pair.activity, state.votes + pair.vote)
      return pair
    }
  }

  private fun author(): String {
    throwConfiguredFailure<ActivityCreationException> { ActivityCreationException.Unknown(it) }
    return currentUserId ?: throw ActivityCreationException.NotAuthenticated()
  }

  /**
   * Throws the configured [failure], if any. A cancellation or a failure of type [E] is thrown as
   * is, and any other failure is wrapped with [wrap]. Callers pass [E] explicitly: inferred from
   * [wrap], it would be the wrapper's own subtype, and the other failures of [E] would be wrapped.
   */
  private inline fun <reified E : Exception> throwConfiguredFailure(wrap: (Exception) -> E) {
    when (val configured = failure) {
      null -> Unit
      is CancellationException,
      is E -> throw configured
      else -> throw wrap(configured)
    }
  }

  override fun observeActivities(tripId: String): Flow<List<Activity>> = stored.map { state ->
    failure?.let { throw it }
    state.activities.filter { it.tripId == tripId }
  }
}
