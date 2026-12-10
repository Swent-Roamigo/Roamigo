// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.model.trip.voting

import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.model.trip.activity.newSuggestionPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestionVoteLineageTest {
  private val tripId = "trip"
  private val pair =
      ActivityDraft("Visit EPFL", null, TripLocation(46.52, 6.57, "EPFL"), null, null)
          .newSuggestionPair(
              tripId,
              "epfl",
              initialSuggestionVoteId("epfl"),
              "author",
              Timestamp(10, 0),
          )
  private val suggestion = pair.activity
  private val root = pair.vote
  private val second = revote(root, "round-2")
  private val third = revote(second, "round-3")
  private val firstClosed = root.copy(status = VoteStatus.CLOSED, nextRoundVoteId = second.uid)
  private val secondClosed = second.copy(status = VoteStatus.CLOSED, nextRoundVoteId = third.uid)

  @Test
  fun resolvesInitialAndMultipleRevoteRoundsInLinkOrder() {
    assertEquals(mapOf(suggestion.uid to root), resolve(root).currentRoundsByActivityId)

    val result = resolve(third, firstClosed, secondClosed)
    assertEquals(mapOf(suggestion.uid to third), result.currentRoundsByActivityId)
    assertEquals(setOf(root.uid, second.uid, third.uid), result.suggestionVoteIds)
  }

  @Test
  fun acceptsClosedOwnerResolvedTerminalAndConvertedHistory() {
    val decided =
        second.copy(
            status = VoteStatus.CLOSED,
            resolvedOptionId = "YES",
            resolvedByUserId = "owner",
        )
    val converted =
        suggestion.copy(activityType = ActivityType.ACCEPTED, startTime = Timestamp(100, 0))
    val result = resolve(firstClosed, decided, activities = listOf(converted))
    assertEquals(mapOf(suggestion.uid to decided), result.currentRoundsByActivityId)
    assertEquals(setOf(root.uid, decided.uid), result.suggestionVoteIds)
  }

  @Test
  fun leavesOrdinaryRevotesAndUnknownOrphansUnclassified() {
    val ordinaryRoot =
        root.copy(
            uid = "ordinary",
            suggestionId = null,
            status = VoteStatus.CLOSED,
            nextRoundVoteId = "ordinary-revote",
        )
    val ordinaryChild = revote(ordinaryRoot, "ordinary-revote")
    val orphan = ordinaryChild.copy(uid = "orphan", parentVoteId = "missing")
    val result = resolve(root, ordinaryRoot, ordinaryChild, orphan)
    assertEquals(setOf(root.uid), result.suggestionVoteIds)
    assertEquals(mapOf(suggestion.uid to root), result.currentRoundsByActivityId)
  }

  @Test
  fun recognizesDamagedVoteMembershipWithoutResolvingALineage() {
    val orphanFromReservedRoot = second.copy(parentVoteId = root.uid)
    val result = resolve(orphanFromReservedRoot, third, activities = emptyList())
    assertEquals(setOf(second.uid, third.uid), result.suggestionVoteIds)
    assertTrue(result.currentRoundsByActivityId.isEmpty())

    val oneSided = resolve(root.copy(suggestionId = null))
    assertEquals(setOf(root.uid), oneSided.suggestionVoteIds)
    assertTrue(oneSided.currentRoundsByActivityId.isEmpty())
  }

  @Test
  fun rejectsInvalidRootRelationships() {
    val cases =
        mapOf(
            "legacy suggestion" to (listOf(suggestion.copy(linkedVoteId = null)) to listOf(root)),
            "missing root" to (listOf(suggestion) to emptyList()),
            "wrong trip activity" to (listOf(suggestion.copy(tripId = "other")) to listOf(root)),
            "wrong trip vote" to (listOf(suggestion) to listOf(root.copy(tripId = "other"))),
            "wrong creator" to (listOf(suggestion) to listOf(root.copy(createdByUserId = "other"))),
            "wrong backlink" to (listOf(suggestion) to listOf(root.copy(suggestionId = "other"))),
            "wrong reserved ID" to
                (listOf(suggestion.copy(linkedVoteId = "ordinary")) to
                    listOf(root.copy(uid = "ordinary"))),
            "root has parent" to (listOf(suggestion) to listOf(root.copy(parentVoteId = "other"))),
            "root has wrong number" to (listOf(suggestion) to listOf(root.copy(round = 2))),
            "duplicate vote ID" to (listOf(suggestion) to listOf(root, root)),
            "duplicate activity ID" to (listOf(suggestion, suggestion) to listOf(root)),
            "two activities claim same vote" to
                (listOf(suggestion, suggestion.copy(uid = "other")) to listOf(root)),
            "two roots claim same activity" to
                (listOf(suggestion) to listOf(root, root.copy(uid = "conflicting-root"))),
        )
    cases.forEach { (name, data) ->
      val (activities, votes) = data
      assertTrue(
          name,
          resolve(*votes.toTypedArray(), activities = activities)
              .currentRoundsByActivityId
              .isEmpty(),
      )
    }
  }

  @Test
  fun rejectsBrokenOrAmbiguousRoundChains() {
    val cases =
        mapOf(
            "missing successor" to listOf(firstClosed),
            "child names wrong parent" to listOf(firstClosed, second.copy(parentVoteId = "other")),
            "child claims terminal parent" to listOf(root, second),
            "fork" to listOf(firstClosed, second, second.copy(uid = "other-child")),
            "second forward reference" to
                listOf(firstClosed, second, root.copy(uid = "other", nextRoundVoteId = second.uid)),
            "cycle" to listOf(firstClosed, secondClosed, third.copy(nextRoundVoteId = root.uid)),
            "wrong trip child" to listOf(firstClosed, second.copy(tripId = "other")),
            "skipped round" to listOf(firstClosed, second.copy(round = 3)),
            "open predecessor" to listOf(firstClosed.copy(status = VoteStatus.OPEN), second),
            "invalid root options" to listOf(root.copy(options = listOf(root.options.first()))),
            "invalid child options" to
                listOf(
                    firstClosed,
                    second.copy(options = listOf(root.options.first(), root.options.first())),
                ),
            "changed proposition" to listOf(firstClosed, second.copy(question = "Something else?")),
            "child claims suggestion" to listOf(firstClosed, second.copy(suggestionId = "other")),
            "reserved child identity" to
                listOf(
                    firstClosed.copy(nextRoundVoteId = "suggestion-other"),
                    second.copy(uid = "suggestion-other"),
                ),
            "resolved predecessor" to
                listOf(
                    firstClosed.copy(resolvedOptionId = "YES", resolvedByUserId = "owner"),
                    second,
                ),
            "partial predecessor metadata" to
                listOf(firstClosed.copy(resolvedByUserId = "owner"), second),
            "terminal missing owner" to
                listOf(
                    firstClosed,
                    second.copy(status = VoteStatus.CLOSED, resolvedOptionId = "YES"),
                ),
            "terminal invalid choice" to
                listOf(
                    firstClosed,
                    second.copy(
                        status = VoteStatus.CLOSED,
                        resolvedOptionId = "MAYBE",
                        resolvedByUserId = "owner",
                    ),
                ),
            "open terminal with owner decision" to
                listOf(
                    firstClosed,
                    second.copy(resolvedOptionId = "YES", resolvedByUserId = "owner"),
                ),
        )
    cases.forEach { (name, votes) ->
      assertTrue(name, resolve(*votes.toTypedArray()).currentRoundsByActivityId.isEmpty())
    }
  }

  @Test
  fun rejectsARoundClaimedAsAnotherActivityRoot() {
    val other = suggestion.copy(uid = "other", linkedVoteId = second.uid)
    val result = resolve(firstClosed, second, activities = listOf(suggestion, other))
    assertTrue(result.currentRoundsByActivityId.isEmpty())
  }

  private fun resolve(vararg votes: Vote, activities: List<Activity> = listOf(suggestion)) =
      resolveSuggestionVoteLineages(tripId, activities, votes.toList())

  private fun revote(parent: Vote, id: String): Vote =
      parent.copy(
          uid = id,
          parentVoteId = parent.uid,
          nextRoundVoteId = null,
          suggestionId = null,
          round = parent.round + 1,
          status = VoteStatus.OPEN,
          createdByUserId = "member",
          creationTime = Timestamp(parent.creationTime.seconds + 1, 0),
      )
}
