// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.reflect.getDeclaredComposableMethod
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.trip.voting.calculateVoteResult
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.voting.components.VoteCard
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
class VoteScreenTest {
  @get:Rule val composeRule = createComposeRule()

  private fun loaded() = VoteUiState.Ready(vote = interactionVote())

  @Test
  fun everyClosedDetailHasOnlyBackRegardlessOfOutcomeOrReadOnlyFlag() {
    val vote = interactionVote().copy(status = VoteStatus.CLOSED)
    val tied =
        calculateVoteResult(
            vote.options,
            listOf(VoteBallot("1", "a", Timestamp(1, 0)), VoteBallot("2", "b", Timestamp(1, 0))),
        )
    val winner = calculateVoteResult(vote.options, listOf(VoteBallot("1", "a", Timestamp(1, 0))))
    var state by mutableStateOf(VoteUiState.Closed(vote, tied))
    var readOnly by mutableStateOf(false)
    var backs = 0
    composeRule.setContent {
      RoamigoTheme { VoteScreen(state, {}, {}, {}, { backs++ }, readOnly = readOnly) }
    }
    for (closed in
        listOf(
            VoteUiState.Closed(vote, tied),
            VoteUiState.Closed(vote, winner),
            VoteUiState.Closed(vote.copy(resolvedOptionId = "a"), tied),
            VoteUiState.Closed(vote.copy(parentVoteId = "parent", round = 2), winner),
            VoteUiState.Closed(vote.copy(nextRoundVoteId = "round2"), tied),
        )) {
      for (onlyRead in listOf(false, true)) {
        composeRule.runOnIdle {
          state = closed
          readOnly = onlyRead
        }
        for (label in
            listOf(
                "Revote",
                "Owner decides",
                "Open next round",
                "Submit vote",
                "Update vote",
                "Close vote",
            )) {
          composeRule.onNodeWithText(label).assertDoesNotExist()
        }
        composeRule.onAllNodes(isSelectable()).assertCountEquals(0)
        composeRule.onNodeWithText("Back").assertIsEnabled().performClick()
      }
    }
    composeRule.runOnIdle { assertEquals(10, backs) }
  }

  @Test
  fun finalLabelsDistinguishUnanimityMajorityPluralityAndSuppressTiesAndZero() {
    val vote =
        interactionVote()
            .copy(
                status = VoteStatus.CLOSED,
                options = interactionVote().options + VoteOption("c", "Pizza"),
            )
    fun closed(vararg choices: String) =
        VoteUiState.Closed(
            vote,
            calculateVoteResult(
                vote.options,
                choices.mapIndexed { i, id -> VoteBallot("$i", id, Timestamp(1, 0)) },
            ),
        )
    var state by mutableStateOf(closed("a", "a", "a"))
    composeRule.setContent { RoamigoTheme { VoteScreen(state, {}, {}, {}, {}) } }
    composeRule.onNodeWithText("3/3 agreed").assertIsDisplayed()
    composeRule.runOnIdle { state = closed("a", "a", "b") }
    composeRule.onNodeWithText("2/3 majority").assertIsDisplayed()
    composeRule.runOnIdle { state = closed("a", "a", "b", "c") }
    composeRule.onNodeWithText("2/4 most votes").assertIsDisplayed()
    composeRule.runOnIdle { state = closed("a", "b") }
    composeRule.onNodeWithText("Tie · no final decision").assertIsDisplayed()
    composeRule.onNodeWithText("most votes", substring = true).assertDoesNotExist()
    composeRule.runOnIdle { state = closed() }
    composeRule.onNodeWithText("majority", substring = true).assertDoesNotExist()
    composeRule.onNodeWithText("agreed", substring = true).assertDoesNotExist()
  }

  @Test
  fun ownerOutcomeIsSeparateFromOriginalTieAndRevoteHasExplicitLabel() {
    val vote =
        interactionVote()
            .copy(status = VoteStatus.CLOSED, resolvedOptionId = "a", resolvedByUserId = "owner")
    val result =
        calculateVoteResult(
            vote.options,
            listOf(VoteBallot("1", "a", Timestamp(1, 0)), VoteBallot("2", "b", Timestamp(1, 0))),
        )
    var state by mutableStateOf(VoteUiState.Closed(vote, result))
    composeRule.setContent { RoamigoTheme { VoteScreen(state, {}, {}, {}, {}) } }
    composeRule.onNodeWithText("Owner decided").assertIsDisplayed()
    composeRule.onNodeWithText("Owner selected: Market").assertIsDisplayed()
    composeRule.onAllNodesWithText("1 vote").assertCountEquals(2)
    composeRule.onNodeWithText("Winner").assertDoesNotExist()
    composeRule.runOnIdle {
      state =
          VoteUiState.Closed(
              vote.copy(
                  resolvedOptionId = null,
                  resolvedByUserId = null,
                  parentVoteId = "previous",
                  round = 2,
              ),
              calculateVoteResult(vote.options, listOf(VoteBallot("1", "a", Timestamp(1, 0)))),
          )
    }
    composeRule.onNodeWithText("Decided after revote").assertIsDisplayed()
    composeRule.onNodeWithText("Revote · Round 2").assertIsDisplayed()
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun narrowCreatorCardWrapsSecondaryActionBelowPrimaryAtLargeFont() {
    composeRule.setContent {
      RoamigoTheme {
        CompositionLocalProvider(
            LocalDensity provides Density(LocalDensity.current.density, 1.5f)
        ) {
          Box(Modifier.width(260.dp)) {
            VoteCard(
                interactionVote(),
                {},
                summary = LiveVoteSummary(emptyMap(), true, true),
                onCloseVote = {},
            )
          }
        }
      }
    }
    val primary =
        composeRule
            .onNodeWithTag("vote_action_vote")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
    val secondary =
        composeRule
            .onNodeWithTag("close_vote_vote")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
    org.junit.Assert.assertTrue(
        "Primary: $primary; secondary: $secondary; density: ${composeRule.density}",
        secondary.top >= primary.bottom,
    )
    composeRule.onNodeWithTag("vote_action_vote").assertHeightIsAtLeast(48.dp)
    composeRule.onNodeWithTag("close_vote_vote").assertHeightIsAtLeast(48.dp)
  }

  @Test
  fun liveCardCloseActionIsCreatorOnlyAndDisappearsWhenClosed() {
    var creator by mutableStateOf(true)
    var vote by mutableStateOf(interactionVote())
    var requests = 0
    composeRule.setContent {
      RoamigoTheme {
        VoteCard(
            vote,
            {},
            summary = LiveVoteSummary(emptyMap(), false, isCreator = creator),
            onCloseVote = { requests++ },
        )
      }
    }
    composeRule.onNodeWithText("Close vote").assertIsDisplayed().performClick()
    composeRule.runOnIdle {
      assertEquals(1, requests)
      creator = false
    }
    composeRule.onNodeWithText("Close vote").assertDoesNotExist()
    composeRule.runOnIdle {
      creator = true
      vote = vote.copy(status = VoteStatus.CLOSED)
    }
    composeRule.onNodeWithText("Close vote").assertDoesNotExist()
    composeRule.onNodeWithText("Cast vote").assertDoesNotExist()
  }

  @Test
  fun creatorVotingDialogHasOnlyBallotActions() {
    composeRule.setContent {
      RoamigoTheme { VoteDialogContent(loaded().copy(isCreator = true), {}, {}, {}, {}) }
    }
    composeRule.onNodeWithText("Close vote").assertDoesNotExist()
    composeRule.onNodeWithText("Submit vote").assertIsDisplayed()
    composeRule.onNodeWithText("Back").assertIsDisplayed()
  }

  @Test
  fun displaysQuestionOptionsAndSelectionEnablesSubmit() {
    var state by mutableStateOf(loaded())
    var submissions = 0
    composeRule.setContent {
      RoamigoTheme {
        VoteScreen(
            state,
            { state = state.copy(selectedOptionId = it) },
            { submissions++ },
            {},
            {},
        )
      }
    }
    composeRule.onNodeWithText("Dinner?").assertIsDisplayed()
    composeRule.onNodeWithText("Market").assertIsDisplayed().assertIsNotSelected()
    composeRule.onNodeWithText("Restaurant").assertIsDisplayed().assertIsNotSelected()
    composeRule.onNodeWithText("Submit vote").assertIsNotEnabled()
    composeRule.onNodeWithText("Market").performClick().assertIsSelected()
    composeRule.onNodeWithText("Submit vote").assertIsEnabled()
    composeRule.onNodeWithText("Restaurant").performClick().assertIsSelected()
    composeRule.onNodeWithText("Market").assertIsNotSelected()
    composeRule.onNodeWithText("Submit vote").performClick()
    composeRule.runOnIdle { assertEquals(1, submissions) }
  }

  @Test
  fun existingBallotAppearsSelectedAndOffersUpdate() {
    content(
        loaded()
            .copy(
                selectedOptionId = "b",
                persistedOptionId = "b",
            )
    )
    composeRule.onNodeWithText("Restaurant").assertIsSelected()
    composeRule.onNodeWithText("Market").assertIsNotSelected()
    composeRule.onNodeWithText("Update vote").assertIsNotEnabled()
  }

  @Test
  fun routeRestoresRepositoryBallotAndSubmitsChangedChoice() {
    val repository = InteractionVoteRepository()
    repository.ballots.value = listOf(VoteBallot("member", "a", Timestamp(1, 0)))
    composeRule.setContent {
      RoamigoTheme {
        VoteRoute(
            userRepository = FakeUserRepository(User("member", "Mia", null)),
            voteRepository = repository,
            tripId = "trip",
            voteId = "vote",
            currentUserId = "member",
            onBack = {},
        )
      }
    }
    composeRule.onNodeWithText("Update vote").assertIsNotEnabled()
    composeRule.onNodeWithText("Restaurant").performClick()
    composeRule.onNodeWithText("Update vote").assertIsEnabled()
    composeRule.onNodeWithText("Market").performClick()
    composeRule.onNodeWithText("Update vote").assertIsNotEnabled()
    composeRule.onNodeWithText("Market").assertIsSelected()
    assertCount("Market", "1 vote")
    assertCount("Restaurant", "0 votes")
    composeRule.runOnIdle {
      repository.ballots.value =
          repository.ballots.value + VoteBallot("other", "b", Timestamp(1, 0))
    }
    assertCount("Restaurant", "1 vote")
    composeRule.onNodeWithText("Restaurant").performClick().assertIsSelected()
    composeRule.onNodeWithText("Update vote").performClick()
    composeRule.runOnIdle {
      assertEquals("member", repository.calls.single().third.userId)
      assertEquals("b", repository.calls.single().third.optionId)
    }
    assertCount("Market", "0 votes")
    assertCount("Restaurant", "2 votes")
  }

  @Test
  fun submittingDisablesOptionsAndActionAndShowsProgress() {
    content(loaded().copy(selectedOptionId = "a", submissionState = VoteSubmissionState.Submitting))
    composeRule.onNodeWithText("Market").assertIsSelected().assertIsNotEnabled()
    composeRule.onNodeWithText("Restaurant").assertIsNotEnabled()
    composeRule.onNodeWithText("Submitting vote…").assertIsNotEnabled()
    composeRule.onNodeWithText("Back").assertIsNotEnabled()
    composeRule
        .onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
        .assertIsDisplayed()
  }

  @Test
  fun loadingBlocksSubmissionAndShowsProgress() {
    content(VoteUiState.Loading)
    composeRule.onNodeWithText("Loading vote…").assertIsDisplayed()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule
        .onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
        .assertIsDisplayed()
  }

  @Test
  fun submissionErrorKeepsChoiceAndEnabledRetrySubmission() {
    content(
        loaded()
            .copy(
                selectedOptionId = "a",
                submissionState = VoteSubmissionState.Failed,
                voteCounts = mapOf("a" to 2, "b" to 1),
            )
    )
    assertCount("Market", "2 votes")
    assertCount("Restaurant", "1 vote")
    composeRule.onNodeWithText("Unable to submit your vote. Please try again.").assertIsDisplayed()
    composeRule.onNodeWithText("Market").assertIsSelected()
    composeRule.onNodeWithText("Submit vote").assertIsEnabled()
  }

  @Test
  fun loadingErrorOffersRetry() {
    var retries = 0
    composeRule.setContent {
      RoamigoTheme {
        VoteScreen(
            VoteUiState.LoadError(VoteLoadError.BALLOTS_FAILED),
            {},
            {},
            { retries++ },
            {},
        )
      }
    }
    composeRule.onNodeWithText("Unable to load the vote. Please try again.").assertIsDisplayed()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun voteLookupErrorUsesSameInitialErrorContent() {
    content(VoteUiState.LoadError(VoteLoadError.VOTE_FAILED))
    composeRule.onNodeWithText("Unable to load the vote. Please try again.").assertIsDisplayed()
    composeRule.onNodeWithText("Retry").assertIsEnabled()
    composeRule.onNodeWithText("Dinner?").assertDoesNotExist()
  }

  @Test
  fun listenerFailureKeepsQuestionAndDraftVisibleButDisablesInteraction() {
    content(
        loaded()
            .copy(
                persistedOptionId = "a",
                selectedOptionId = "b",
                syncState = VoteSyncState.Failed,
                voteCounts = mapOf("a" to 2, "b" to 1),
            )
    )
    composeRule.onNodeWithText("Dinner?").assertIsDisplayed()
    composeRule.onNodeWithText("Loading vote…").assertDoesNotExist()
    composeRule.onNodeWithText("Restaurant").assertIsSelected().assertIsNotEnabled()
    composeRule.onNodeWithText("Market").assertIsNotEnabled()
    composeRule.onNodeWithText("Update vote").assertIsNotEnabled()
    assertCount("Market", "2 votes")
    assertCount("Restaurant", "1 vote")
    composeRule.onNodeWithText("Retry").assertIsEnabled()
    composeRule
        .onNodeWithText("Unable to load your vote selection. Please try again.")
        .assertIsDisplayed()
  }

  @Test
  fun listenerRetryRetainsSelectionWithoutInitialLoading() {
    content(
        loaded()
            .copy(
                persistedOptionId = "a",
                selectedOptionId = "b",
                syncState = VoteSyncState.Retrying,
            )
    )
    composeRule.onNodeWithText("Dinner?").assertIsDisplayed()
    composeRule.onNodeWithText("Restaurant").assertIsSelected().assertIsNotEnabled()
    composeRule.onNodeWithText("Update vote").assertIsNotEnabled()
    composeRule.onNodeWithText("Loading vote…").assertDoesNotExist()
    composeRule.onNodeWithText("Reconnecting…").assertIsDisplayed()
  }

  @Test
  fun closedVoteShowsOnlyTerminalContentAndBack() {
    content(closedState(emptyList()))
    composeRule.onNodeWithText("No votes cast · no winner").assertIsDisplayed()
    composeRule.onNodeWithText("Dinner?").assertIsDisplayed()
    assertCount("Market", "0 votes")
    assertCount("Restaurant", "0 votes")
    composeRule.onNodeWithText("Update vote").assertDoesNotExist()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.onNodeWithText("Back").assertIsEnabled()
  }

  @Test
  fun notFoundHasNoRetryOrVotingControls() {
    content(VoteUiState.LoadError(VoteLoadError.NOT_FOUND))
    composeRule.onNodeWithText("This vote could not be found.").assertIsDisplayed()
    composeRule.onNodeWithText("Retry").assertDoesNotExist()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.onNodeWithText("Back").assertIsEnabled()
  }

  @Test
  fun everyOptionShowsItsCountWithCorrectPluralsAndKeepsSelection() {
    content(
        loaded()
            .copy(
                vote =
                    interactionVote()
                        .copy(options = interactionVote().options + VoteOption("c", "Cafe")),
                persistedOptionId = "b",
                selectedOptionId = "b",
                voteCounts = mapOf("a" to 0, "b" to 1, "c" to 3),
            )
    )
    assertCount("Market", "0 votes")
    assertCount("Restaurant", "1 vote")
    assertCount("Cafe", "3 votes")
    composeRule.onNodeWithText("Restaurant").assertIsSelected()
    composeRule.onNodeWithText("Update vote").assertIsNotEnabled()
  }

  @Test
  fun optionWithMissingCountDisplaysZeroVotes() {
    content(loaded().copy(voteCounts = mapOf("a" to 2)))

    assertCount("Market", "2 votes")
    assertCount("Restaurant", "0 votes")
  }

  @Test
  fun resultStateUpdateChangesCountsWithoutDiscardingLocalSelection() {
    var state by
        mutableStateOf(
            loaded().copy(selectedOptionId = "b", voteCounts = mapOf("a" to 1, "b" to 0))
        )
    composeRule.setContent { RoamigoTheme { VoteScreen(state, {}, {}, {}, {}) } }
    assertCount("Market", "1 vote")
    assertCount("Restaurant", "0 votes")
    composeRule.runOnIdle { state = state.copy(voteCounts = mapOf("a" to 0, "b" to 2)) }
    assertCount("Market", "0 votes")
    assertCount("Restaurant", "2 votes")
    composeRule.onNodeWithText("Restaurant").assertIsSelected()
    composeRule.onNodeWithText("Submit vote").assertIsEnabled()
    composeRule.onNodeWithText("Loading vote…").assertDoesNotExist()
  }

  @Test
  fun noVotePreviewShowsLiveCountsWithoutSelectingAnOption() {
    previewContent("NoVotePreview")

    composeRule.onNodeWithText("Where should we have dinner?").assertIsDisplayed()
    assertCount("Local market", "0 votes")
    assertCount("Restaurant", "1 vote")
    assertCount("Pizza place", "5 votes")
    composeRule.onNodeWithText("Local market").assertIsNotSelected()
    composeRule.onNodeWithText("Restaurant").assertIsNotSelected()
    composeRule.onNodeWithText("Pizza place").assertIsNotSelected()
    composeRule.onNodeWithText("Submit vote").assertIsNotEnabled()
    composeRule.onNodeWithText("Back").assertIsEnabled()
  }

  @Test
  fun existingVotePreviewShowsPersistedChoiceWithLiveCountsAndUpdateAction() {
    previewContent("ExistingVotePreview")

    composeRule.onNodeWithText("Where should we have dinner?").assertIsDisplayed()
    assertCount("Local market", "0 votes")
    assertCount("Restaurant", "1 vote")
    assertCount("Pizza place", "5 votes")
    composeRule.onNodeWithText("Local market").assertIsNotSelected()
    composeRule.onNodeWithText("Restaurant").assertIsSelected()
    composeRule.onNodeWithText("Pizza place").assertIsNotSelected()
    composeRule.onNodeWithText("Update vote").assertIsNotEnabled()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.onNodeWithText("Back").assertIsEnabled()
  }

  @OptIn(InternalComposeApi::class)
  private fun previewContent(name: String) {
    // Render the actual private @Preview entry points without exposing test-only production APIs.
    val preview =
        Class.forName("com.swent.roamigo.ui.trip.voting.VoteScreenPreviewsKt")
            .getDeclaredComposableMethod(name)
    preview.asMethod().isAccessible = true
    composeRule.setContent { preview(currentComposer, null) }
  }

  private fun assertCount(option: String, count: String) {
    composeRule.onNode(hasText(option) and hasText(count)).assertIsDisplayed()
  }

  private fun closedState(ballots: List<VoteBallot>): VoteUiState.Closed {
    val vote = interactionVote().copy(status = VoteStatus.CLOSED)
    return VoteUiState.Closed(
        vote,
        calculateVoteResult(vote.options, ballots),
    )
  }

  @Test
  fun closedWinnerShowsAllCountsWithoutRadioOrSubmitControlsAndBackWorks() {
    var backs = 0
    val state = closedState(listOf(VoteBallot("member", "a", Timestamp(1, 0))))
    composeRule.setContent { RoamigoTheme { VoteScreen(state, {}, {}, {}, { backs++ }) } }
    assertCount("Market", "1 vote")
    assertCount("Restaurant", "0 votes")
    composeRule.onNode(hasText("Market") and hasText("Winner")).assertIsDisplayed()
    composeRule.onAllNodes(isSelectable()).assertCountEquals(0)
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.onNodeWithText("Update vote").assertDoesNotExist()
    composeRule.onNodeWithText("Change vote").assertDoesNotExist()
    composeRule.onNodeWithText("Back").performClick()
    composeRule.runOnIdle { assertEquals(1, backs) }
  }

  @Test
  fun closedTieLabelsBothOptionsAndCounts() {
    content(
        closedState(
            listOf(
                VoteBallot("member", "a", Timestamp(1, 0)),
                VoteBallot("other", "b", Timestamp(1, 0)),
            )
        )
    )
    composeRule.onNodeWithText("Tie · no final decision").assertIsDisplayed()
    composeRule
        .onNode(hasText("Market") and hasText("Tied for first") and hasText("1 vote"))
        .assertIsDisplayed()
    composeRule
        .onNode(hasText("Restaurant") and hasText("Tied for first") and hasText("1 vote"))
        .assertIsDisplayed()
    composeRule.onNodeWithText("Winner").assertDoesNotExist()
  }

  @Test
  fun detailsSuppressAnOwnerDecisionThatConflictsWithConfirmedBallots() {
    val vote = interactionVote().copy(status = VoteStatus.CLOSED, resolvedOptionId = "a")
    val ballots = listOf(VoteBallot("other", "b", Timestamp(1, 0)))
    content(VoteUiState.Closed(vote, calculateVoteResult(vote.options, ballots, "member")))
    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
    composeRule.onNodeWithText("Vote result is inconsistent").assertIsDisplayed()
    composeRule.onNodeWithText("Winner").assertDoesNotExist()
    composeRule.onNodeWithText("Owner decided", substring = true).assertDoesNotExist()
  }

  @Test
  fun detailedResultMarksOnlyCurrentUsersPersistedOption() {
    val vote = interactionVote().copy(status = VoteStatus.CLOSED)
    content(
        VoteUiState.Closed(
            vote,
            calculateVoteResult(
                vote.options,
                listOf(
                    VoteBallot("member", "a", Timestamp(1, 0)),
                    VoteBallot("other", "b", Timestamp(1, 0)),
                ),
                "member",
            ),
        )
    )
    composeRule.onNodeWithText("Market · your vote").assertIsDisplayed()
    composeRule.onNodeWithText("Restaurant · your vote").assertDoesNotExist()
    composeRule.onNodeWithText("Restaurant").assertIsDisplayed()
  }

  @Test
  fun detailedResultHasNoMarkerWhenCurrentUserDidNotVote() {
    val vote = interactionVote().copy(status = VoteStatus.CLOSED)
    content(
        VoteUiState.Closed(
            vote,
            calculateVoteResult(
                vote.options,
                listOf(VoteBallot("other", "b", Timestamp(1, 0))),
                "member",
            ),
        )
    )
    composeRule.onNodeWithText("your vote", substring = true).assertDoesNotExist()
  }

  @Test
  fun routeTransitionsToFinalResultsIncludingLateBallots() {
    val repository = InteractionVoteRepository()
    repository.finalSource.value = VoteSnapshotSource.SERVER_CONFIRMED
    composeRule.setContent {
      RoamigoTheme {
        VoteRoute(
            repository,
            "trip",
            "vote",
            "member",
            {},
            userRepository = FakeUserRepository(User("member", "Mia", null)),
        )
      }
    }
    composeRule.onNodeWithText("Submit vote").assertIsDisplayed()
    composeRule.runOnIdle { repository.vote = repository.vote!!.copy(status = VoteStatus.CLOSED) }
    composeRule.onNodeWithText("No votes cast · no winner").assertIsDisplayed()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.runOnIdle {
      repository.ballots.value = listOf(VoteBallot("other", "b", Timestamp(1, 0)))
    }
    composeRule
        .onNode(hasText("Restaurant") and hasText("Winner") and hasText("1 vote"))
        .assertIsDisplayed()
    assertCount("Market", "0 votes")
    composeRule.runOnIdle { repository.finalSource.value = VoteSnapshotSource.CACHED }
    composeRule.onNodeWithText("Final results need a server connection.").assertIsDisplayed()
    composeRule.onNodeWithText("Winner").assertDoesNotExist()
    composeRule.onNodeWithText("No votes cast · no winner").assertDoesNotExist()
    composeRule.runOnIdle { repository.finalSource.value = VoteSnapshotSource.PENDING_WRITES }
    composeRule
        .onNodeWithText("Final results are awaiting server confirmation.")
        .assertIsDisplayed()
    composeRule.onNodeWithText("Final results need a server connection.").assertDoesNotExist()
    composeRule.runOnIdle { repository.finalSource.value = VoteSnapshotSource.SERVER_CONFIRMED }
    composeRule
        .onNode(hasText("Restaurant") and hasText("Winner") and hasText("1 vote"))
        .assertIsDisplayed()
  }

  private fun content(state: VoteUiState) {
    composeRule.setContent { RoamigoTheme { VoteScreen(state, {}, {}, {}, {}) } }
  }
}
