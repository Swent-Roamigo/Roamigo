// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.voting

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.model.trip.activity.newSuggestionPair
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.time.Instant
import java.time.ZoneId

private val market =
    ActivityDraft(
            "Time Out Market",
            "Lunch near the river",
            TripLocation(38.708, -9.145, "Lisbon"),
            Instant.ofEpochSecond(1797163200),
            null,
        )
        .newSuggestionPair(
            "lisbon",
            "market",
            initialSuggestionVoteId("market"),
            "sam",
            Timestamp(1, 0),
        )

@Preview(widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun MixedSuggestionsPreview() {
  val ordinary =
      market.vote.copy(
          uid = "ordinary",
          question = "How should we explore Porto?",
          suggestionId = null,
          options = listOf(VoteOption("walk", "Walk"), VoteOption("tram", "Tram")),
      )
  SuggestionsPreview(
      VotesUiState.Ready(
          listOf(ordinary, market.vote),
          emptyList(),
          liveSummaries =
              mapOf(market.vote.uid to LiveVoteSummary(mapOf("YES" to 2, "NO" to 1), true)),
          suggestionVoting =
              SuggestionVotingState(
                  listOf(SuggestionVoting(market.activity, market.vote, SuggestionOutcome.OPEN)),
                  setOf(market.vote.uid),
              ),
      )
  )
}

@Preview(widthDp = 390, heightDp = 844, showBackground = true)
@Preview(name = "Narrow", widthDp = 320, heightDp = 550, fontScale = 1.4f)
@Composable
private fun ClosedSuggestionsPreview() {
  val approved = market.vote.copy(status = VoteStatus.CLOSED)
  val museum =
      market.activity.copy(
          uid = "museum",
          name = "National Tile Museum",
          description = null,
          startTime = null,
          createdByUserId = "unavailable",
      )
  SuggestionsPreview(
      VotesUiState.Ready(
          emptyList(),
          listOf(approved),
          finalSummaries =
              mapOf(approved.uid to VoteResult(mapOf("YES" to 3, "NO" to 1), setOf("YES"))),
          suggestionVoting =
              SuggestionVotingState(
                  listOf(
                      SuggestionVoting(market.activity, approved, SuggestionOutcome.APPROVED),
                      SuggestionVoting(museum, null, SuggestionOutcome.AWAITING_DATA),
                  ),
                  setOf(approved.uid),
              ),
      )
  )
}

@Composable
private fun SuggestionsPreview(state: VotesUiState.Ready) {
  RoamigoTheme {
    VotesScreen(
        state,
        "Lisbon & Porto",
        {},
        {},
        {},
        authorNames = mapOf("sam" to "Sam"),
        zone = ZoneId.of("Europe/Lisbon"),
    )
  }
}
