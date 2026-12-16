// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.voting

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.trip.voting.calculateVoteResult
import com.swent.roamigo.ui.map.MemberDisplayInfo
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.theme.Spacing
import com.swent.roamigo.ui.trip.voting.components.VotesList

private val dinnerVote =
    Vote(
        uid = "dinner",
        tripId = "lisbon",
        question = "Where should we have dinner?",
        options =
            listOf(
                VoteOption("market", "Time Out Market"),
                VoteOption("restaurant", "Riverside restaurant"),
                VoteOption("pizza", "Pizza with a view"),
            ),
        createdByUserId = "mia",
        status = VoteStatus.CLOSED,
        creationTime = Timestamp(0, 0),
        closingTime = null,
        winningOptionId = null,
    )

private val dinnerWinnerResult =
    calculateVoteResult(
        dinnerVote.options,
        listOf("market", "market", "restaurant", "pizza", "market", "restaurant", "market")
            .mapIndexed { index, choice ->
              VoteBallot("member-$index", choice, dinnerVote.creationTime)
            },
    )

@Preview(showBackground = true, widthDp = 390, heightDp = 600)
@Composable
private fun ClosedWinnerPreview() {
  RoamigoTheme {
    val voters =
        listOf("Mia", "Leo", "Ana", "Sam", "Kim", "Ray", "Eli")
            .mapIndexed { index, name ->
              "member-$index" to MemberDisplayInfo(name, name.take(1), null)
            }
            .toMap()
    CompositionLocalProvider(LocalVoterProfiles provides voters) {
      VoteScreen(
          VoteUiState.Closed(dinnerVote, dinnerWinnerResult),
          {},
          {},
          {},
          {},
      )
    }
  }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 600)
@Composable
private fun UnresolvedTieOwnerPreview() {
  RoamigoTheme {
    Box(Modifier.padding(Spacing.screenPadding)) {
      VotesList(
          VotesUiState.Ready(
              liveVotes = emptyList(),
              closedVotes = listOf(dinnerVote),
              finalSummaries =
                  mapOf(
                      dinnerVote.uid to
                          VoteResult(
                              mapOf("market" to 1, "restaurant" to 1, "pizza" to 0),
                              setOf("market", "restaurant"),
                          )
                  ),
          ),
          onOpenVote = {},
          onRetry = {},
          onRevote = {},
          onOwnerDecides = {},
      )
    }
  }
}
