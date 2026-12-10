// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import com.google.firebase.Timestamp
import com.swent.roamigo.model.toDomainInstant
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.validDocumentId
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteStatus
import java.time.temporal.ChronoUnit

/**
 * A persisted suggestion and its initial vote, which may already have advanced to a later round.
 */
data class SuggestionWithVote(val activity: Activity, val vote: Vote)

/** Creates a suggestion together with the vote on it. */
fun interface SuggestionVoteRepository {
  /**
   * Creates both documents atomically for the signed-in trip member. Generate [suggestionId] once
   * per submission. A retry by the same author returns the stored pair regardless of [draft]. Begin
   * at the returned vote and follow [Vote.nextRoundVoteId] for the current round.
   *
   * The signed-in author must match [expectedAuthorId]. Implementations reject a missing or
   * mismatched account before dispatching the write and verify the account across asynchronous
   * transaction and result boundaries.
   *
   * @throws IllegalArgumentException for invalid Firestore IDs, including a suggestion ID too long
   *   to fit the reserved vote prefix.
   * @throws ActivityCreationException for validation, permission, persistence or pair conflicts.
   */
  suspend fun createSuggestionWithVote(
      tripId: String,
      suggestionId: String,
      draft: ActivityDraft,
      expectedAuthorId: String,
  ): SuggestionWithVote
}

/** Whether the user who sent the request, [currentUserId], is the one who wrote the suggestion. */
internal fun String.matchesSuggestionAuthor(currentUserId: String?): Boolean = this == currentUserId

internal const val SUGGESTION_VOTE_PREFIX = "suggestion-"
internal const val SUGGESTION_YES_OPTION_ID = "YES"
internal const val SUGGESTION_NO_OPTION_ID = "NO"
internal val suggestionOptions =
    listOf(VoteOption(SUGGESTION_YES_OPTION_ID, "Yes"), VoteOption(SUGGESTION_NO_OPTION_ID, "No"))

/** The initial vote ID is the literal prefix `suggestion-` followed by the activity document ID. */
fun initialSuggestionVoteId(suggestionId: String): String =
    validateFirestoreDocumentId(SUGGESTION_VOTE_PREFIX + validateFirestoreDocumentId(suggestionId))

/** Returns [id] if it is a valid Firestore document ID and throws otherwise. */
internal fun validateFirestoreDocumentId(id: String): String {
  validDocumentId(id)
  require(
      id.toByteArray(Charsets.UTF_8).size <= 1500 && !(id.startsWith("__") && id.endsWith("__"))
  ) {
    "Invalid Firestore document ID"
  }
  require(Charsets.UTF_8.newEncoder().canEncode(id)) { "Document ID must be valid UTF-8" }
  return id
}

/**
 * The suggestion and its initial vote, both created by [authorId], with the IDs [suggestionId] and
 * [voteId].
 */
internal fun ActivityDraft.newSuggestionPair(
    tripId: String,
    suggestionId: String,
    voteId: String,
    authorId: String,
    now: Timestamp = Timestamp.now(),
): SuggestionWithVote {
  val errors = validate(startRequired = false)
  if (errors.isNotEmpty()) throw ActivityCreationException.Validation(errors)
  // The Firestore repository stores the server's time instead, and returns this one only as an
  // estimate when it cannot read that back. Firestore keeps microseconds, so the estimate and the
  // in-memory values stay ones it could store. Both documents share it, as the rules require.
  val createdAt = Timestamp(now.seconds, now.nanoseconds / 1_000 * 1_000)
  val activity =
      copy(
              startTime = startTime?.truncatedTo(ChronoUnit.MICROS),
              endTime = endTime?.truncatedTo(ChronoUnit.MICROS),
          )
          .toActivity(suggestionId, tripId, authorId, createdAt, ActivityType.SUGGESTION)
          .copy(linkedVoteId = voteId)
  val vote =
      Vote(
          uid = voteId,
          tripId = tripId,
          question = activity.name,
          options = suggestionOptions,
          createdByUserId = authorId,
          status = VoteStatus.OPEN,
          creationTime = createdAt,
          closingTime = null,
          winningOptionId = null,
          suggestionId = suggestionId,
      )
  return SuggestionWithVote(activity, vote)
}

/**
 * Validates the identity, authorship, linkage and stored details of an existing suggestion and vote
 * pair, so an authorized retry returns the original pair without creating or overwriting either
 * document.
 */
internal fun storedSuggestionPair(
    activity: Activity?,
    vote: Vote?,
    tripId: String,
    suggestionId: String,
    voteId: String,
    authorId: String,
): SuggestionWithVote {
  if (
      (activity != null && activity.createdByUserId != authorId) ||
          (vote != null && vote.createdByUserId != authorId)
  ) {
    throw ActivityCreationException.PermissionDenied()
  }
  activity?.requireCreationMatch(authorId, ActivityType.SUGGESTION)
  if (activity == null || vote == null) throw ActivityCreationException.PairConflict()

  val linksMatch =
      activity.uid == suggestionId &&
          activity.tripId == tripId &&
          activity.linkedVoteId == voteId &&
          vote.uid == voteId &&
          vote.tripId == tripId &&
          vote.suggestionId == suggestionId
  val initialVoteMatches =
      vote.parentVoteId == null &&
          vote.round == 1 &&
          vote.question == activity.name &&
          vote.options == suggestionOptions &&
          vote.creationTime == activity.creationTime
  val openVoteHasNoOutcome =
      vote.status != VoteStatus.OPEN ||
          (vote.closingTime == null &&
              vote.winningOptionId == null &&
              vote.nextRoundVoteId == null &&
              vote.resolvedOptionId == null &&
              vote.resolvedByUserId == null)
  if (!linksMatch || !initialVoteMatches || !openVoteHasNoOutcome) {
    throw ActivityCreationException.PairConflict()
  }
  val storedDraft =
      ActivityDraft(
          name = activity.name,
          description = activity.description,
          location = activity.location,
          startTime = activity.startTime?.toDomainInstant(),
          endTime = activity.endTime?.toDomainInstant(),
      )
  if (storedDraft.validate(startRequired = false).isNotEmpty()) {
    throw ActivityCreationException.PairConflict()
  }
  return SuggestionWithVote(activity, vote)
}
