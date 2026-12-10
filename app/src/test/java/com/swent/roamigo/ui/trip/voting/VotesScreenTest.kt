// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import com.swent.roamigo.model.trip.activity.ActivitySnapshotSource
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.TripActivityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * How far below the explanation the Start a vote button may sit: close, not pinned to the bottom.
 */
private val MAX_GAP_UNDER_TEXT = 48.dp

@RunWith(AndroidJUnit4::class)
class VotesScreenTest {
  @get:Rule val composeRule = createComposeRule()
  private val live = interactionVote()
  private val ready = VotesUiState.Ready(listOf(live), emptyList())
  private val other = live.copy(uid = "other", question = "Where next?")
  private val closed = live.copy(uid = "closed", question = "Museum?", status = VoteStatus.CLOSED)

  private fun content(
      state: VotesUiState,
      onOpenVote: (String) -> Unit = {},
      onRetry: () -> Unit = {},
      onCreateVote: () -> Unit = {},
      readOnly: Boolean = false,
      showHint: Boolean = false,
      onDismissHint: () -> Unit = {},
      onShowHint: () -> Unit = {},
      highlightedVoteId: String? = null,
  ) {
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state = state,
            onOpenVote = onOpenVote,
            onCreateVote = onCreateVote,
            onRetry = onRetry,
            readOnly = readOnly,
            showHint = showHint,
            onDismissHint = onDismissHint,
            onShowHint = onShowHint,
            highlightedVoteId = highlightedVoteId,
        )
      }
    }
  }

  @Test
  fun eligibilityFeedbackRequiresAConfirmedUnresolvedTieAndRetainsRetry() {
    val tie = VoteResult(mapOf("a" to 1, "b" to 1), setOf("a", "b"))
    val initial =
        VotesUiState.Ready(emptyList(), listOf(closed), finalSummaries = mapOf(closed.uid to tie))
    var state by mutableStateOf<VotesUiState>(initial)
    var eligibility by mutableStateOf<ResolutionEligibility>(ResolutionEligibility.Loading)
    var retries = 0
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state,
            {},
            {},
            {},
            eligibility = eligibility,
            onRetryEligibility = { retries++ },
        )
      }
    }
    val messages =
        listOf(
            ResolutionEligibility.Loading to "Checking vote-resolution permissions…",
            ResolutionEligibility.Failed() to
                "Unable to check vote-resolution permissions. Please retry.",
            ResolutionEligibility.Ready(false, ResolutionRestriction.ENDED) to
                "This trip has ended. Vote decisions are unavailable.",
        )
    for ((access, message) in messages) {
      composeRule.runOnIdle {
        state = initial
        eligibility = access
      }
      composeRule.onNodeWithText(message).assertIsDisplayed()
      if (access is ResolutionEligibility.Failed) composeRule.onNodeWithText("Retry").performClick()
      for (withoutTie in
          listOf(
              VotesUiState.Loading,
              VotesUiState.Empty,
              VotesUiState.Error,
              ready,
              initial.copy(finalSummaries = emptyMap()),
              initial.copy(
                  finalSummaries =
                      mapOf(closed.uid to VoteResult(mapOf("a" to 0, "b" to 0), emptySet()))
              ),
              initial.copy(
                  finalSummaries =
                      mapOf(closed.uid to VoteResult(mapOf("a" to 2, "b" to 1), setOf("a")))
              ),
              initial.copy(closedVotes = listOf(closed.copy(resolvedOptionId = "missing"))),
              initial.copy(closedVotes = listOf(closed.copy(nextRoundVoteId = "round2"))),
          )) {
        composeRule.runOnIdle { state = withoutTie }
        composeRule.onNodeWithText(message).assertDoesNotExist()
      }
    }
    composeRule.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun onlyConfirmedUnresolvedTiesExposeListActionsAndLinkedParentsStayHidden() {
    val tie = VoteResult(mapOf("a" to 1, "b" to 1), setOf("a", "b"))
    val initial =
        VotesUiState.Ready(emptyList(), listOf(closed), finalSummaries = mapOf(closed.uid to tie))
    var state by mutableStateOf(initial)
    val revotes = mutableListOf<VoteUiState.Closed>()
    val decisions = mutableListOf<VoteUiState.Closed>()
    val opened = mutableListOf<String>()
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state,
            opened::add,
            {},
            {},
            onRevote = revotes::add,
            onOwnerDecides = decisions::add,
        )
      }
    }
    composeRule.onNodeWithText("Revote").performScrollTo().performClick()
    composeRule.onNodeWithText("Owner decides").performScrollTo().performClick()
    composeRule.runOnIdle {
      assertEquals(listOf(VoteUiState.Closed(closed, tie)), revotes)
      assertEquals(revotes, decisions)
      assertEquals(emptyList<String>(), opened)
    }
    for (next in
        listOf(
            initial.copy(finalSummaries = emptyMap()),
            initial.copy(
                finalSummaries =
                    mapOf(closed.uid to VoteResult(mapOf("a" to 2, "b" to 1), setOf("a")))
            ),
            initial.copy(closedVotes = listOf(closed.copy(resolvedOptionId = "a"))),
            initial.copy(closedVotes = listOf(closed.copy(nextRoundVoteId = "round2"))),
        )) {
      composeRule.runOnIdle { state = next }
      composeRule.onNodeWithText("Revote").assertDoesNotExist()
      composeRule.onNodeWithText("Owner decides").assertDoesNotExist()
    }
    composeRule.onNodeWithText(closed.question).assertDoesNotExist()
    composeRule.onNodeWithText("Unresolved").assertDoesNotExist()
    composeRule.onNodeWithText("Decided").assertDoesNotExist()
  }

  @Test
  fun multipleCreatorCardsCloseOnlyTheirOwnVoteAndCancelLeavesListUnchanged() {
    var selected by mutableStateOf<String?>(null)
    val requested = mutableListOf<String>()
    val state =
        VotesUiState.Ready(
            listOf(live, other),
            emptyList(),
            liveSummaries =
                mapOf(
                    live.uid to LiveVoteSummary(emptyMap(), false, true),
                    other.uid to LiveVoteSummary(emptyMap(), true, true),
                ),
        )
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state,
            {},
            {},
            {},
            onCloseVote = {
              requested += it
              selected = it
            },
        )
        selected?.let {
          VoteCloseDialogContent(
              VoteUiState.Ready(if (it == live.uid) live else other, isCreator = true),
              {},
              {},
              { selected = null },
          )
        }
      }
    }
    composeRule.onNodeWithTag(C.Tag.closeVote(other.uid)).performScrollTo().performClick()
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithText("Keep it open").performClick()
    composeRule.onNodeWithTag(C.Tag.closeVote(live.uid)).performScrollTo().performClick()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithText("Keep it open").performClick()
    composeRule.runOnIdle { assertEquals(listOf(other.uid, live.uid), requested) }
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.closeVote(live.uid)).assertIsDisplayed()
  }

  @Test
  fun cardsRenderOwnCountsAndVoteOrChangeVoteActions() {
    val opened = mutableListOf<String>()
    content(
        VotesUiState.Ready(
            listOf(live, other),
            emptyList(),
            liveSummaries =
                mapOf(
                    live.uid to LiveVoteSummary(mapOf("a" to 0, "b" to 2), false),
                    other.uid to LiveVoteSummary(mapOf("a" to 1, "b" to 0), true),
                ),
        ),
        onOpenVote = opened::add,
    )
    composeRule
        .onNodeWithTag(C.Tag.voteCount(live.uid, "a"), useUnmergedTree = true)
        .assertTextEquals("0 votes")
    composeRule
        .onNodeWithTag(C.Tag.voteCount(live.uid, "b"), useUnmergedTree = true)
        .assertTextEquals("2 votes")
    composeRule
        .onNodeWithTag(C.Tag.voteCount(other.uid, "a"), useUnmergedTree = true)
        .assertTextEquals("1 vote")
    composeRule
        .onNodeWithTag(C.Tag.voteCount(other.uid, "b"), useUnmergedTree = true)
        .assertTextEquals("0 votes")
    for (vote in listOf(live, other)) {
      composeRule.onNodeWithText(vote.question).assertHasNoClickAction()
      composeRule.onNodeWithText(vote.question).onParent().assertHasNoClickAction()
    }
    composeRule.onNodeWithText("Vote").performClick()
    composeRule.onNodeWithText("Change vote").performClick()
    composeRule.runOnIdle { assertEquals(listOf(live.uid, other.uid), opened) }
  }

  @Test
  fun cachedEmptyListDoesNotClaimThereAreNoVotes() {
    content(VotesUiState.Ready(emptyList(), emptyList(), voteSource = VoteSnapshotSource.CACHED))
    composeRule.onNodeWithText("No votes yet").assertDoesNotExist()
    composeRule.onNodeWithText("Start a vote").assertDoesNotExist()
    composeRule.onNodeWithText("New vote").assertIsDisplayed()
  }

  @Test
  fun loadingShowsProgressAndCurrentTrip() {
    content(VotesUiState.Loading)
    composeRule.onNodeWithText("New vote").assertDoesNotExist()
    composeRule.onNodeWithText("Loading votes…").assertIsDisplayed()
    composeRule
        .onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
        .assertIsDisplayed()
    composeRule.onNodeWithText("No votes yet").assertDoesNotExist()
  }

  @Test
  @Config(qualifiers = "w640dp-h240dp")
  fun emptyStateStaysReadableOnAShortLandscapeDisplay() {
    content(VotesUiState.Empty)
    val description =
        "Can't agree on lunch or a day trip? Start a vote. Everyone picks, and the winner joins the plan."
    // The icon, title and text do not fit in 240 dp, so the column scrolls to reach them.
    composeRule.onNode(hasScrollAction()).assertExists()
    composeRule.onNodeWithText(description).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun emptyStateExplainsTheListAndOffersCreation() {
    var creations = 0
    content(VotesUiState.Empty, onCreateVote = { creations++ })
    composeRule.onNodeWithText("No votes yet").assertIsDisplayed()
    composeRule
        .onNodeWithText(
            "Can't agree on lunch or a day trip? Start a vote. Everyone picks, and the winner joins the plan."
        )
        .assertIsDisplayed()
    composeRule.onNodeWithText("Start a vote").performClick()
    composeRule.runOnIdle { assertEquals(1, creations) }
    composeRule.onNodeWithText("Live").assertDoesNotExist()
    composeRule.onNodeWithText("Decided").assertDoesNotExist()
  }

  private val suggestion =
      Activity(
          "place",
          "trip",
          ActivityType.SUGGESTION,
          "Time Out Market",
          "Lunch by the river",
          TripLocation(38.71, -9.14, "Lisbon"),
          null,
          null,
          "owner",
          Timestamp(0, 0),
          live.uid,
      )

  @Test
  @Config(qualifiers = "w480dp-h900dp")
  fun authorizationInvalidationRemovesOrdinaryBrowsingAndMutationActions() {
    val tie = VoteResult(mapOf("a" to 1, "b" to 1), setOf("a", "b"))
    var state by
        mutableStateOf(
            VotesUiState.Ready(
                listOf(live),
                listOf(closed),
                liveSummaries = mapOf(live.uid to LiveVoteSummary(emptyMap(), false, true)),
                finalSummaries = mapOf(closed.uid to tie),
            )
        )
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state,
            {},
            {},
            {},
            onCloseVote = {},
            onRevote = {},
            onOwnerDecides = {},
        )
      }
    }
    composeRule.onNodeWithTag(C.Tag.voteAction(live.uid)).assertHasClickAction()
    composeRule.onNodeWithTag(C.Tag.closeVote(live.uid)).assertHasClickAction()
    composeRule.onNodeWithText("Revote").assertHasClickAction()
    composeRule.onNodeWithText("Owner decides").assertHasClickAction()
    composeRule.onNodeWithTag(C.Tag.closedVote(closed.uid)).assertHasClickAction()
    composeRule.runOnIdle {
      state = state.copy(activityState = TripActivityState.Invalidated.PERMISSION_DENIED)
    }
    composeRule.onNodeWithTag(C.Tag.voteAction(live.uid)).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.closeVote(live.uid)).assertDoesNotExist()
    composeRule.onNodeWithText("Revote").assertDoesNotExist()
    composeRule.onNodeWithText("Owner decides").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.closedVote(closed.uid)).assertHasNoClickAction()
  }

  @Test
  @Config(qualifiers = "w480dp-h1200dp")
  fun suggestionsAreOrderedByNewestCreationThenActivityId() {
    val entries =
        listOf(
            suggestion.copy(uid = "a", name = "Older", creationTime = Timestamp(0, 0)),
            suggestion.copy(
                uid = "c",
                name = "Second at same time",
                creationTime = Timestamp(1, 0),
            ),
            suggestion.copy(uid = "b", name = "First at same time", creationTime = Timestamp(1, 0)),
        )
    content(
        VotesUiState.Ready(
            emptyList(),
            emptyList(),
            suggestionVoting =
                SuggestionVotingState(
                    suggestions =
                        entries.map { SuggestionVoting(it, null, SuggestionOutcome.AWAITING_DATA) },
                ),
        )
    )
    fun top(name: String) =
        composeRule.onNodeWithText(name, useUnmergedTree = true).getUnclippedBoundsInRoot().top
    assertTrue(top("First at same time") < top("Second at same time"))
    assertTrue(top("Second at same time") < top("Older"))
  }

  @Test
  fun derivedSuggestionStateWithNoVoteDocumentsKeepsTheSuggestionVisible() {
    content(
        VotesUiState.Ready(
            emptyList(),
            emptyList(),
            suggestionVoting =
                SuggestionVotingState(
                    listOf(SuggestionVoting(suggestion, null, SuggestionOutcome.AWAITING_DATA))
                ),
        )
    )
    composeRule.onNodeWithTag(C.Tag.votes_suggestions_heading).assertIsDisplayed()
    composeRule.onNodeWithText("Time Out Market").assertIsDisplayed()
    composeRule.onNodeWithText("Lisbon").assertIsDisplayed()
    composeRule.onNodeWithText("Lunch by the river").assertIsDisplayed()
    composeRule.onNodeWithText("Suggestion author unavailable").assertIsDisplayed()
    composeRule.onNodeWithText("No votes yet").assertDoesNotExist()
    composeRule.onNodeWithText("Start a vote").assertDoesNotExist()
    composeRule.onNodeWithText("New vote").assertIsDisplayed()
    composeRule.onNodeWithText("Proposed", substring = true).assertDoesNotExist()
  }

  @Test
  fun highlightedCurrentSuggestionAppearsOnceAndHistoricalRoundStaysOutOfVotingGroups() {
    val history = closed.copy(uid = "history", question = "First round")
    val linked = live.copy(question = "Should we go?")
    val state =
        VotesUiState.Ready(
            listOf(linked, other),
            listOf(history),
            liveSummaries = mapOf(linked.uid to LiveVoteSummary(mapOf("a" to 2), true)),
            suggestionVoting =
                SuggestionVotingState(
                    listOf(SuggestionVoting(suggestion, linked, SuggestionOutcome.OPEN)),
                    setOf(linked.uid, history.uid),
                ),
        )
    val opened = mutableListOf<String>()
    content(state, highlightedVoteId = linked.uid, onOpenVote = opened::add)
    composeRule.onAllNodesWithText("Time Out Market").assertCountEquals(1)
    composeRule.onNodeWithText("First round").assertDoesNotExist()
    composeRule.onNodeWithText("Should we go?").assertDoesNotExist()
    composeRule.onNodeWithText("Change vote").performClick()
    composeRule.runOnIdle { assertEquals(listOf(linked.uid), opened) }
  }

  @Test
  fun highlightedHistoricalSuggestionOpensOnlyTheRequestedRound() {
    val historical =
        closed.copy(uid = "history", question = "First round", nextRoundVoteId = live.uid)
    val current = live.copy(parentVoteId = historical.uid)
    val opened = mutableListOf<String>()
    content(
        VotesUiState.Ready(
            listOf(current),
            listOf(historical),
            suggestionVoting =
                SuggestionVotingState(
                    listOf(SuggestionVoting(suggestion, current, SuggestionOutcome.OPEN)),
                    setOf(current.uid, historical.uid),
                ),
        ),
        onOpenVote = opened::add,
        highlightedVoteId = historical.uid,
    )
    composeRule.onNodeWithText("First round").performClick()
    composeRule.onAllNodesWithText(suggestion.name).assertCountEquals(1)
    composeRule.onNodeWithTag(C.Tag.voteAction(historical.uid)).assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(listOf(historical.uid), opened) }
  }

  @Test
  fun unverifiedSuggestionDoesNotRenderTheOrdinaryWinnerFromRetainedBallots() {
    val vote = closed.copy(resolvedOptionId = "a")
    val opened = mutableListOf<String>()
    val initial =
        VotesUiState.Ready(
            emptyList(),
            listOf(vote),
            finalSummaries = mapOf(vote.uid to VoteResult(mapOf("a" to 1), setOf("a"))),
            suggestionVoting =
                SuggestionVotingState(
                    listOf(SuggestionVoting(suggestion, vote, SuggestionOutcome.AWAITING_DATA)),
                    setOf(vote.uid),
                ),
        )
    var state by mutableStateOf(initial)
    composeRule.setContent { RoamigoTheme { VotesScreen(state, opened::add, {}, {}) } }
    composeRule
        .onNodeWithText("Waiting for suggestion data or confirmed results.")
        .assertIsDisplayed()
    composeRule.onNodeWithText("Owner decided").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.decidedVote(vote.uid)).assertDoesNotExist()
    composeRule.onNodeWithText("Approved", substring = true).assertDoesNotExist()
    val details = composeRule.onNodeWithText(suggestion.name)
    details.performClick()
    fun display(round: SuggestionVoting, activityState: TripActivityState? = null) {
      composeRule.runOnIdle {
        state =
            initial.copy(
                activityState = activityState,
                suggestionVoting = initial.suggestionVoting.copy(suggestions = listOf(round)),
            )
      }
    }
    val invalid = SuggestionVoting(suggestion, vote, SuggestionOutcome.INVALID_RESULT)
    display(invalid)
    composeRule.onNodeWithText("Suggestion result is inconsistent").assertIsDisplayed()
    details.performClick()
    display(invalid, TripActivityState.Invalidated.PERMISSION_DENIED)
    details.assertHasNoClickAction()
    display(invalid.copy(currentRound = null, outcome = SuggestionOutcome.INVALID_LINEAGE))
    details.assertHasNoClickAction()
    composeRule.runOnIdle { assertEquals(listOf(vote.uid, vote.uid), opened) }
  }

  @Test
  fun closedSuggestionPresentsOnlyItsCurrentOutcomeAndOffersTieActions() {
    val tie = VoteResult(mapOf("a" to 1, "b" to 1), setOf("a", "b"))
    val noBallots = VoteResult(mapOf("a" to 0, "b" to 0), emptySet())
    var outcome by mutableStateOf(SuggestionOutcome.APPROVED)
    var result by mutableStateOf<VoteResult?>(VoteResult(mapOf("a" to 1), setOf("a")))
    var source by mutableStateOf(VoteSnapshotSource.SERVER_CONFIRMED)
    val revotes = mutableListOf<String>()
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state =
                VotesUiState.Ready(
                    emptyList(),
                    listOf(closed),
                    finalSummaries = result?.let { mapOf(closed.uid to it) }.orEmpty(),
                    finalBallotSources = mapOf(closed.uid to source),
                    suggestionVoting =
                        SuggestionVotingState(
                            listOf(SuggestionVoting(suggestion, closed, outcome)),
                            setOf(closed.uid),
                            linksConfirmed = true,
                        ),
                ),
            onOpenVote = {},
            onCreateVote = {},
            onRetry = {},
            onRevote = { revotes.add(it.vote.uid) },
            onOwnerDecides = {},
        )
      }
    }
    composeRule.onNodeWithText("Approved · Yes").assertIsDisplayed()
    composeRule.runOnIdle {
      outcome = SuggestionOutcome.REJECTED
      result = VoteResult(mapOf("b" to 1), setOf("b"))
    }
    composeRule.onNodeWithText("Rejected · No").assertIsDisplayed()
    composeRule.onNodeWithText("Approved · Yes").assertDoesNotExist()
    composeRule.runOnIdle {
      outcome = SuggestionOutcome.UNRESOLVED_TIE
      result = tie
    }
    composeRule.onNodeWithText("Revote").performScrollTo().performClick()
    composeRule.onNodeWithText("Owner decides").performScrollTo().assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(listOf(closed.uid), revotes)
      outcome = SuggestionOutcome.NO_BALLOTS
      result = noBallots
    }
    composeRule.onAllNodesWithText("Vote closed · no votes")[0].assertIsDisplayed()
    composeRule.onNodeWithText("Owner decides").assertDoesNotExist()
    composeRule.runOnIdle {
      outcome = SuggestionOutcome.AWAITING_DATA
      result = null
      source = VoteSnapshotSource.CACHED
    }
    composeRule.onNodeWithText("Final results need a server connection.").assertIsDisplayed()
    composeRule.onNodeWithText("Vote closed · no votes").assertDoesNotExist()
    composeRule.runOnIdle {
      outcome = SuggestionOutcome.INVALID_RESULT
      source = VoteSnapshotSource.SERVER_CONFIRMED
    }
    composeRule.onNodeWithText("Suggestion result is inconsistent").assertIsDisplayed()
  }

  @Test
  fun unconfirmedAbsenceWaitsAndSharedActivityFailureOffersRetry() {
    var activityState by mutableStateOf<TripActivityState>(TripActivityState.Loading)
    var voteSource by mutableStateOf(VoteSnapshotSource.CACHED)
    var retries = 0
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state =
                VotesUiState.Ready(
                    emptyList(),
                    emptyList(),
                    activityState = activityState,
                    voteSource = voteSource,
                ),
            onOpenVote = {},
            onCreateVote = {},
            onRetry = {},
            highlightedVoteId = "not-yet-observed",
            onRetryActivities = { retries++ },
        )
      }
    }
    composeRule.onNodeWithText("Loading suggestions…").assertIsDisplayed()
    composeRule.onNodeWithText("No votes yet").assertDoesNotExist()
    composeRule.onNodeWithText("New vote").assertIsDisplayed()
    val missingMessage = RuntimeEnvironment.getApplication().getString(R.string.vote_not_found)
    composeRule.onNodeWithText(missingMessage).assertDoesNotExist()
    composeRule.runOnIdle {
      voteSource = VoteSnapshotSource.SERVER_CONFIRMED
      activityState = TripActivityState.Failed(null)
    }
    composeRule.onNodeWithText(missingMessage).assertIsDisplayed()
    composeRule.onNodeWithText("Start a vote").assertIsDisplayed()
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.runOnIdle {
      assertEquals(1, retries)
      activityState = TripActivityState.Retrying(null)
    }
    composeRule.onNodeWithText("Loading suggestions…").assertIsDisplayed()
    composeRule.onNodeWithText("Retry").assertDoesNotExist()
  }

  @Test
  fun retainedVoteLessStateStillOffersVoteRetry() {
    var retries = 0
    content(
        VotesUiState.Ready(emptyList(), emptyList(), syncState = VotesSyncState.FAILED),
        onRetry = { retries++ },
    )
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun unavailableAndConvertedCardsKeepTheirStatusAndExactHistoricalLink() {
    val activity =
        suggestion.copy(
            description = " ",
            startTime = Timestamp(3600, 0),
            endTime = Timestamp(7200, 0),
        )
    val pending = SuggestionVoting(activity, closed, SuggestionOutcome.AWAITING_DATA)
    fun snapshot(row: SuggestionVoting) =
        VotesUiState.Ready(
            emptyList(),
            listOf(closed),
            finalBallotSources = mapOf(closed.uid to VoteSnapshotSource.PENDING_WRITES),
            suggestionVoting = SuggestionVotingState(listOf(row), setOf(closed.uid)),
        )
    var state by mutableStateOf(snapshot(pending))
    val opened = mutableListOf<String>()
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state = state,
            onOpenVote = opened::add,
            onCreateVote = {},
            onRetry = {},
            authorNames = mapOf(activity.createdByUserId to " "),
            highlightedVoteId = closed.uid,
        )
      }
    }
    val resources = RuntimeEnvironment.getApplication().resources
    composeRule
        .onNodeWithText(resources.getString(R.string.vote_final_results_unconfirmed))
        .assertIsDisplayed()
    composeRule.onNodeWithText("Suggestion author unavailable").assertIsDisplayed()
    composeRule.onNodeWithText("Proposed", substring = true).assertIsDisplayed()
    composeRule.runOnIdle {
      state =
          snapshot(pending.copy(currentRound = null, outcome = SuggestionOutcome.INVALID_LINEAGE))
    }
    composeRule.onNodeWithText("Suggestion vote link is invalid").assertIsDisplayed()
    composeRule.runOnIdle {
      state =
          snapshot(
              pending.copy(
                  activity = activity.copy(activityType = ActivityType.ACCEPTED),
                  outcome = SuggestionOutcome.CONVERTED,
              )
          )
    }
    composeRule.onNodeWithText("Added to the itinerary").performClick()
    composeRule.runOnIdle { assertEquals(listOf(closed.uid), opened) }
  }

  @Test
  fun orphanVoteShowsUnavailableLinkBeforeConfirmationAndRetryForUnavailableActivities() {
    val state =
        VotesUiState.Ready(
            emptyList(),
            listOf(closed),
            suggestionVoting =
                SuggestionVotingState(
                    suggestionVoteIds = setOf(closed.uid),
                    votesWithoutLinkedActivity = setOf(closed.uid),
                ),
            activityState = TripActivityState.Unavailable(null),
        )
    var shown by mutableStateOf(state)
    var retries = 0
    val opened = mutableListOf<String>()
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state = shown,
            onOpenVote = opened::add,
            onCreateVote = {},
            onRetry = {},
            onRetryActivities = { retries++ },
        )
      }
    }
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.onNodeWithText("Linked suggestion unavailable").assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(1, retries)
      shown =
          state.copy(
              suggestionVoting = state.suggestionVoting.copy(linksConfirmed = true),
              activityState =
                  TripActivityState.Current(
                      ActivitySnapshot(emptyList(), ActivitySnapshotSource.SERVER_CONFIRMED)
                  ),
              voteSource = VoteSnapshotSource.SERVER_CONFIRMED,
          )
    }
    composeRule.onNodeWithText("Suggestion vote link is invalid").performClick()
    composeRule.runOnIdle { assertEquals(listOf(closed.uid), opened) }
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h360dp-land-mdpi")
  fun landscapeKeepsLongSuggestionAndNewVoteActionsReachable() = checkConstrainedSuggestion()

  @Test
  @Config(qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
  fun narrowPortraitKeepsLongSuggestionAndNewVoteActionsReachable() = checkConstrainedSuggestion()

  private fun checkConstrainedSuggestion() {
    val opened = mutableListOf<String>()
    var newVotes = 0
    val name = "A long afternoon walking tour through the historic waterfront district"
    val location =
        suggestion.location.copy(name = "Northern entrance to the historic waterfront gardens")
    val row =
        SuggestionVoting(
            suggestion.copy(name = name, location = location),
            live,
            SuggestionOutcome.OPEN,
        )
    composeRule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
        RoamigoTheme {
          VotesScreen(
              state =
                  VotesUiState.Ready(
                      listOf(live),
                      emptyList(),
                      suggestionVoting = SuggestionVotingState(listOf(row), setOf(live.uid)),
                  ),
              onOpenVote = opened::add,
              onCreateVote = { newVotes++ },
              onRetry = {},
          )
        }
      }
    }
    val list = composeRule.onNode(hasScrollAction())
    list.performScrollToNode(hasText(name))
    composeRule.onNodeWithText(name).assertIsDisplayed()
    list.performScrollToNode(hasText(location.name))
    composeRule.onNodeWithText(location.name).assertIsDisplayed()
    list.performScrollToNode(hasTestTag(C.Tag.voteAction(live.uid)))
    composeRule.onNodeWithTag(C.Tag.voteAction(live.uid)).assertIsDisplayed().performClick()
    composeRule.onNodeWithText("New vote").assertIsDisplayed().performClick()
    composeRule.runOnIdle {
      assertEquals(listOf(live.uid), opened)
      assertEquals(1, newVotes)
    }
  }

  @Test
  fun notificationForAnEmptyVoteListShowsThatTheVoteIsMissing() {
    content(VotesUiState.Empty, highlightedVoteId = "deleted")

    composeRule
        .onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.vote_not_found))
        .assertIsDisplayed()
    composeRule.onNodeWithText("No votes yet").assertDoesNotExist()
  }

  @Test
  fun highlightedVoteWaitsForConfirmedAbsenceAndHidesHistoryAfterAuthorizationLoss() {
    val opened = mutableListOf<String>()
    val history =
        SuggestionVotingState(
            suggestionVoteIds = setOf(closed.uid),
            votesWithoutLinkedActivity = setOf(closed.uid),
        )
    val initial =
        VotesUiState.Ready(
            emptyList(),
            emptyList(),
            activityState = TripActivityState.Loading,
        )
    var current by mutableStateOf(initial)
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state = current,
            onOpenVote = opened::add,
            onCreateVote = {},
            onRetry = {},
            highlightedVoteId = closed.uid,
        )
      }
    }
    val resources = RuntimeEnvironment.getApplication().resources
    fun assertLabel(id: Int) =
        composeRule.onNodeWithText(resources.getString(id)).assertIsDisplayed()
    assertLabel(R.string.vote_notification_unconfirmed)
    composeRule.runOnIdle { current = initial.copy(voteSource = VoteSnapshotSource.CACHED) }
    assertLabel(R.string.vote_notification_unconfirmed)
    composeRule.runOnIdle {
      current = initial.copy(voteSource = VoteSnapshotSource.SERVER_CONFIRMED)
    }
    assertLabel(R.string.vote_not_found)
    composeRule.runOnIdle {
      current = initial.copy(closedVotes = listOf(closed), suggestionVoting = history)
    }
    assertLabel(R.string.suggestions_link_unavailable)
    composeRule.runOnIdle {
      current =
          current.copy(
              suggestionVoting =
                  history.copy(linksConfirmed = true, votesWithoutLinkedActivity = emptySet())
          )
    }
    assertLabel(R.string.suggestions_link_unavailable)
    composeRule.runOnIdle {
      current =
          current.copy(
              voteSource = VoteSnapshotSource.SERVER_CONFIRMED,
              suggestionVoting = history.copy(linksConfirmed = true),
          )
    }
    assertLabel(R.string.suggestions_link_invalid)
    composeRule.onNodeWithTag(C.Tag.unavailableSuggestionVote(closed.uid)).performClick()
    composeRule.runOnIdle {
      assertEquals(listOf(closed.uid), opened)
      current = current.copy(activityState = TripActivityState.Invalidated.PERMISSION_DENIED)
    }
    assertLabel(R.string.suggestions_link_unavailable).assertHasNoClickAction()
    composeRule.onNodeWithText(closed.question).assertDoesNotExist()
  }

  @Test
  fun notifiedClosedRoundIsHighlightedAndCanBeReadAfterARevoteStarts() {
    val revote = live.copy(uid = "round2", round = 2, parentVoteId = closed.uid)
    val firstRound = closed.copy(nextRoundVoteId = revote.uid)
    val tie = VoteResult(mapOf("a" to 1, "b" to 1), setOf("a", "b"))
    val opened = mutableListOf<String>()
    val resources = RuntimeEnvironment.getApplication().resources
    content(
        VotesUiState.Ready(
            listOf(revote),
            listOf(firstRound),
            finalSummaries = mapOf(firstRound.uid to tie),
        ),
        onOpenVote = opened::add,
        highlightedVoteId = firstRound.uid,
    )
    val highlighted =
        SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription,
            resources.getString(R.string.vote_from_notification),
        )

    composeRule
        .onNode(hasTestTag(C.Tag.closedVote(firstRound.uid)) and hasAnyAncestor(highlighted))
        .assertIsDisplayed()
        .performClick()
    composeRule.onNodeWithText("Owner decides").assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(listOf(firstRound.uid), opened) }
    val roundLabel = resources.getString(R.string.vote_revote_round, 2)
    composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(roundLabel))
    composeRule.onNodeWithText(roundLabel).assertIsDisplayed()
  }

  @Test
  fun firstVisitHintExplainsTheStepsAndIsDismissedWithGotIt() {
    var dismissals = 0
    content(
        ready,
        showHint = true,
        onDismissHint = { dismissals++ },
    )
    composeRule.onNodeWithText("How the group decides").assertIsDisplayed()
    composeRule
        .onNodeWithText(
            "1 Someone suggests a place · 2 Everyone votes · 3 The winner joins the plan"
        )
        .assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.votes_hint_dismiss).performClick()
    composeRule.runOnIdle { assertEquals(1, dismissals) }
  }

  @Test
  fun hintIsNotRepeatedOnTheEmptyScreenThatAlreadyExplainsVotes() {
    content(VotesUiState.Empty, showHint = true)
    composeRule.onNodeWithTag(C.Tag.votes_hint).assertDoesNotExist()
    composeRule.onNodeWithText("Start a vote").assertIsDisplayed()
  }

  @Test
  fun emptyStateButtonSitsRightUnderTheExplanation() {
    content(VotesUiState.Empty)

    val explanation =
        composeRule
            .onNodeWithText("Can't agree on lunch or a day trip", substring = true)
            .fetchSemanticsNode()
            .boundsInRoot
    val button = composeRule.onNodeWithText("Start a vote").fetchSemanticsNode().boundsInRoot
    // Right under the text, not pinned to the bottom of the screen.
    assertTrue(button.top >= explanation.bottom)
    val maxGap = with(composeRule.density) { MAX_GAP_UNDER_TEXT.toPx() }
    assertTrue(button.top - explanation.bottom < maxGap)
  }

  @Test
  fun emptyStateOffersNoButtonInReadOnlyTrips() {
    content(VotesUiState.Empty, readOnly = true)

    composeRule.onNodeWithText("Start a vote").assertDoesNotExist()
  }

  @Test
  fun aDismissedHintCanBeReopenedWithTheHelpButton() {
    var shown = 0
    content(
        ready,
        showHint = false,
        onShowHint = { shown++ },
    )

    composeRule.onNodeWithContentDescription("How voting works").performClick()

    assertEquals(1, shown)
  }

  @Test
  fun theHelpButtonIsHiddenWhileTheHintIsShown() {
    content(ready, showHint = true)
    composeRule.onNodeWithTag(C.Tag.votes_hint_show).assertDoesNotExist()
  }

  @Test
  fun theHintIsKeptAwayWhileAVoteFromANotificationIsHighlighted() {
    content(ready, showHint = true, highlightedVoteId = live.uid)
    composeRule.onNodeWithTag(C.Tag.votes_hint).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.votes_hint_show).assertDoesNotExist()
  }

  @Test
  fun theHelpButtonIsNotOfferedWhileAVoteFromANotificationIsHighlighted() {
    content(ready, highlightedVoteId = live.uid)
    composeRule.onNodeWithTag(C.Tag.votes_hint_show).assertDoesNotExist()
  }

  @Test
  fun theHelpButtonIsNotOfferedInReadOnlyTrips() {
    content(ready, readOnly = true)
    composeRule.onNodeWithTag(C.Tag.votes_hint_show).assertDoesNotExist()
  }

  @Test
  fun hintIsHiddenOnceSeen() {
    content(ready, showHint = false)
    composeRule.onNodeWithTag(C.Tag.votes_hint).assertDoesNotExist()
  }

  @Test
  fun hintIsNotShownInReadOnlyTrips() {
    content(ready, showHint = true, readOnly = true)
    composeRule.onNodeWithTag(C.Tag.votes_hint).assertDoesNotExist()
  }

  @Test
  fun errorShowsRetryAndInvokesCallback() {
    var retries = 0
    content(VotesUiState.Error, onRetry = { retries++ })
    composeRule.onNodeWithText("New vote").assertDoesNotExist()
    composeRule.onNodeWithText("Unable to load votes. Please try again.").assertIsDisplayed()
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.runOnIdle { assertEquals(1, retries) }
    composeRule.onNodeWithText("No votes yet").assertDoesNotExist()
  }

  @Test
  fun multipleVotesRenderLiveAndUnresolvedClosedCards() {
    content(
        VotesUiState.Ready(
            listOf(live, other),
            listOf(closed),
            finalSummaries =
                mapOf(
                    closed.uid to
                        com.swent.roamigo.model.trip.voting.calculateVoteResult(
                            closed.options,
                            emptyList(),
                        )
                ),
        )
    )
    composeRule.onNodeWithText("New vote").assertIsDisplayed()
    composeRule.onNodeWithText("Live").assertDoesNotExist()
    composeRule.onAllNodesWithText("Live vote").assertCountEquals(2)
    composeRule.onNodeWithText(live.question).assertIsDisplayed()
    composeRule.onNodeWithText(other.question).assertIsDisplayed()
    composeRule.onNodeWithText("Decided").assertDoesNotExist()
    composeRule.onNodeWithText(closed.question).performScrollTo().assertIsDisplayed()
    composeRule
        .onNode(hasText(closed.question) and hasText("Vote closed · no votes"))
        .assertIsDisplayed()
  }

  @Test
  fun openingEachVoteThroughItsActionOrClosedRowPassesItsOwnVoteId() {
    val opened = mutableListOf<String>()
    content(
        VotesUiState.Ready(
            listOf(live, other),
            listOf(closed),
            liveSummaries = mapOf(other.uid to LiveVoteSummary(emptyMap(), true)),
        ),
        onOpenVote = opened::add,
    )
    composeRule.onNodeWithText("Vote").performClick()
    composeRule.onNodeWithText("Change vote").performClick()
    composeRule.onNodeWithText(closed.question).performScrollTo().performClick()
    composeRule.runOnIdle { assertEquals(listOf(live.uid, other.uid, closed.uid), opened) }
  }

  @Test
  fun closedOnlySnapshotDoesNotShowLiveSectionOrInventResults() {
    content(VotesUiState.Ready(emptyList(), listOf(closed)))
    composeRule.onNodeWithText("Live").assertDoesNotExist()
    composeRule.onNodeWithText("Decided").assertDoesNotExist()
    composeRule.onNodeWithText("Vote closed · loading results…").assertIsDisplayed()
    composeRule.onNodeWithText(closed.question).assertIsDisplayed()
    composeRule.onNodeWithText("agreed", substring = true).assertDoesNotExist()
    composeRule.onNodeWithText("majority", substring = true).assertDoesNotExist()
  }

  @Test
  fun liveOnlySnapshotShowsOptionsAndOmitsDecidedSection() {
    content(ready)
    composeRule.onNodeWithText("Market").assertIsDisplayed()
    composeRule.onNodeWithText("Restaurant").assertIsDisplayed()
    composeRule.onNodeWithText("Decided").assertDoesNotExist()
  }

  @Test
  fun synchronizationFailureKeepsCardsVisibleAndOffersRetry() {
    var retries = 0
    var creations = 0
    content(
        VotesUiState.Ready(listOf(live), emptyList(), VotesSyncState.FAILED),
        onRetry = { retries++ },
        onCreateVote = { creations++ },
    )
    composeRule.onNodeWithText("New vote").performClick()
    composeRule.runOnIdle { assertEquals(1, creations) }
    composeRule
        .onNodeWithText("Unable to update votes. Showing the last available votes.")
        .assertIsDisplayed()
    composeRule.onNodeWithText(live.question).assertIsDisplayed()
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun reconnectingKeepsCardsWithoutShowingInitialLoadingOrAnotherRetry() {
    content(VotesUiState.Ready(listOf(live), emptyList(), VotesSyncState.RETRYING))
    composeRule.onNodeWithText(live.question).assertIsDisplayed()
    composeRule.onNodeWithText("Reconnecting…").assertIsDisplayed()
    composeRule.onNodeWithText("Loading votes…").assertDoesNotExist()
    composeRule.onNodeWithText("Retry").assertDoesNotExist()
  }

  @Test
  fun stateUpdatesReplaceTheList() {
    var state by mutableStateOf<VotesUiState>(VotesUiState.Empty)
    composeRule.setContent {
      RoamigoTheme {
        VotesScreen(
            state = state,
            onOpenVote = {},
            onCreateVote = {},
            onRetry = {},
        )
      }
    }
    composeRule.onNodeWithText("No votes yet").assertIsDisplayed()
    composeRule.runOnIdle { state = ready }
    composeRule.onNodeWithText(live.question).assertIsDisplayed()
    composeRule.onNodeWithText("No votes yet").assertDoesNotExist()
    composeRule.runOnIdle { state = VotesUiState.Ready(emptyList(), listOf(closed)) }
    composeRule.onNodeWithText(live.question).assertDoesNotExist()
    composeRule.onNodeWithText(closed.question).assertIsDisplayed()
  }

  @Test
  fun listScrollsItsLastVoteAboveAShownSnackbar() {
    val votes = (1..8).map { live.copy(uid = "vote$it", question = "Question $it?") }
    composeRule.setContent {
      RoamigoTheme {
        val snackbarHostState = remember { SnackbarHostState() }
        LaunchedEffect(Unit) {
          snackbarHostState.showSnackbar(
              "Vote saved",
              withDismissAction = true,
              duration = SnackbarDuration.Indefinite,
          )
        }
        VotesScreen(
            state = VotesUiState.Ready(votes, emptyList()),
            onOpenVote = {},
            onCreateVote = {},
            onRetry = {},
            snackbarHostState = snackbarHostState,
        )
      }
    }
    composeRule.onNodeWithText("Vote saved").assertIsDisplayed()
    // Swipe well past the end, so the list rests at its furthest position.
    repeat(10) { composeRule.onNode(hasScrollAction()).performTouchInput { swipeUp() } }

    val lastAction =
        composeRule.onNodeWithTag(C.Tag.voteAction(votes.last().uid)).getUnclippedBoundsInRoot()
    val snackbar = composeRule.onNodeWithTag(C.Tag.votes_snackbar).getUnclippedBoundsInRoot()
    assertTrue(lastAction.bottom <= snackbar.top)
  }
}
