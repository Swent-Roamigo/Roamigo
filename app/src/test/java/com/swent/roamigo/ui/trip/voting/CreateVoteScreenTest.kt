// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.voting

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel as composeViewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

@RunWith(AndroidJUnit4::class)
class CreateVoteScreenTest {
  @get:Rule val composeRule = createComposeRule()

  @Test
  fun newVoteLeavesThroughTheCloseButtonOnly() {
    var closed = 0
    composeRule.setContent {
      RoamigoTheme {
        CreateVoteScreen(
            state = CreateVoteUiState(),
            onQuestionChange = {},
            onAddOption = {},
            onOptionChange = { _, _ -> },
            onRemoveOption = {},
            onSubmit = {},
            onBack = { closed++ },
        )
      }
    }

    composeRule.onNodeWithText("Cancel").assertDoesNotExist()
    composeRule.onNodeWithContentDescription("Close").performClick()
    composeRule.runOnIdle { assertEquals(1, closed) }
  }

  @Test
  fun invalidInputShowsTheValidationError() {
    content(CreateVoteUiState(error = CreateVoteError.INVALID_INPUT))
    composeRule.onNodeWithText("Enter a question and 2–10 non-empty options.").assertIsDisplayed()
  }

  @Test
  fun enteringQuestionAndOptionsEnablesSubmissionAndEmptyAddedOptionDisablesIt() {
    setRouteContent()
    composeRule.onNodeWithTag(C.Tag.vote_submit).assertIsNotEnabled()
    composeRule.onNodeWithTag(C.Tag.vote_question).performTextInput("Dinner?")
    composeRule.onNodeWithTag(C.Tag.voteOption(0)).performTextInput("Market")
    composeRule.onNodeWithTag(C.Tag.voteOption(1)).performTextInput("Restaurant")
    composeRule.onNodeWithTag(C.Tag.vote_submit).assertIsEnabled()
    composeRule.onNodeWithText("+ Add option").performScrollTo().performClick()
    composeRule.onNodeWithTag(C.Tag.vote_submit).assertIsNotEnabled()
    composeRule.onNodeWithContentDescription("Remove option 3").performScrollTo().performClick()
    composeRule.onNodeWithTag(C.Tag.vote_submit).assertIsEnabled()
    composeRule.onNodeWithTag(C.Tag.vote_question).performScrollTo().performTextClearance()
    composeRule.onNodeWithTag(C.Tag.vote_submit).assertIsNotEnabled()
  }

  @Test
  fun newVoteShowsTheQuestionAndOptionLimitsAndUpdatesTheCounts() {
    setRouteContent()
    composeRule.onNodeWithText("0 / 500").assertIsDisplayed()

    composeRule.onNodeWithTag(C.Tag.voteOption(0)).performScrollTo().performTextInput("Market")
    composeRule.onNodeWithText("6 / 256").performScrollTo().assertIsDisplayed()

    composeRule
        .onNodeWithTag(C.Tag.vote_question)
        .performScrollTo()
        .performTextInput("q".repeat(501))
    composeRule.onNodeWithText("500 / 500").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun revoteOmitsCountersForItsPrefilledText() {
    content(
        CreateVoteUiState(isRevote = true, question = "Dinner?", options = listOf("Market", "A"))
    )

    composeRule.onNodeWithText("7 / 500").assertDoesNotExist()
    composeRule.onNodeWithText("6 / 256").assertDoesNotExist()
  }

  @Test
  fun startCallsRepositoryAndSuccessCallbackOnceAndCancelCallsBack() {
    val repository = FakeVoteRepository()
    val viewModel = CreateVoteViewModel(repository, "trip", "member", savedStateHandle = null)
    viewModel.updateQuestion("Dinner?")
    viewModel.updateOption(0, "Market")
    viewModel.updateOption(1, "Restaurant")
    val successes = mutableListOf<String>()
    var cancelled = false
    var showScreen by mutableStateOf(true)
    setRouteContent(
        repository = repository,
        viewModel = viewModel,
        isShown = { showScreen },
        onBack = { cancelled = true },
        onVoteCreated = { successes += it },
    )
    composeRule.onNodeWithTag(C.Tag.vote_submit).performClick()
    composeRule.waitForIdle()
    composeRule.runOnIdle { assertEquals(listOf(repository.created.single().uid), successes) }
    composeRule.runOnIdle { showScreen = false }
    composeRule.waitForIdle()
    composeRule.runOnIdle { showScreen = true }
    composeRule.waitForIdle()
    composeRule.runOnIdle { assertEquals(listOf(repository.created.single().uid), successes) }
    composeRule.onNodeWithTag(C.Tag.vote_question).assertIsNotEnabled()
    composeRule.onNodeWithTag(C.Tag.vote_submit).assertIsNotEnabled()
    composeRule.onNodeWithContentDescription("Close").performClick()
    composeRule.runOnIdle { assertTrue(cancelled) }
  }

  @Test
  fun systemBackWaitsForPendingSubmissionAndIsReleasedAfterSuccess() {
    val pendingSubmission = CompletableDeferred<Unit>()
    val repository = FakeVoteRepository().apply { gate = pendingSubmission }
    val successes = mutableListOf<String>()
    var backRequests = 0
    val backDispatcher =
        setRouteContent(
            repository = repository,
            onUnhandledBack = { backRequests++ },
            onBack = { backRequests++ },
            onVoteCreated = { successes += it },
        )
    composeRule.onNodeWithTag(C.Tag.vote_question).performTextInput("Dinner?")
    composeRule.onNodeWithTag(C.Tag.voteOption(0)).performTextInput("Market")
    composeRule.onNodeWithTag(C.Tag.voteOption(1)).performTextInput("Restaurant")
    composeRule.onNodeWithTag(C.Tag.vote_submit).performClick()
    composeRule.onNodeWithText("Creating vote…").assertIsDisplayed()

    composeRule.runOnUiThread { backDispatcher.onBackPressed() }
    // Let the back press and any recomposition finish before checking that nothing happened.
    composeRule.waitForIdle()

    composeRule.runOnIdle {
      assertEquals(0, backRequests)
      assertEquals(1, repository.createCalls.size)
      assertTrue(successes.isEmpty())
      pendingSubmission.complete(Unit)
    }
    composeRule.waitForIdle()
    composeRule.runOnIdle { assertEquals(listOf(repository.created.single().uid), successes) }

    composeRule.runOnUiThread { backDispatcher.onBackPressed() }

    composeRule.runOnIdle {
      assertEquals(1, backRequests)
      assertEquals(1, repository.createCalls.size)
    }
  }

  @Test
  fun restoredCompletionWaitsForTheRouteToResume() {
    val repository = FakeVoteRepository()
    val successes = mutableListOf<String>()
    val owner =
        object : LifecycleOwner {
          val registry = LifecycleRegistry(this)
          override val lifecycle: Lifecycle
            get() = registry
        }
    composeRule.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
    composeRule.setContent {
      composeViewModel(key = CreateVoteViewModel.newVoteKey("trip", "member")) {
        CreateVoteViewModel(
            repository,
            "trip",
            "member",
            savedStateHandle = SavedStateHandle(mapOf("vote.createdId" to "created-vote")),
        )
      }
      CompositionLocalProvider(LocalLifecycleOwner provides owner) {
        RoamigoTheme {
          CreateVoteRoute(
              voteRepository = repository,
              tripId = "trip",
              currentUserId = "member",
              onBack = {},
              onVoteCreated = { successes += it },
          )
        }
      }
    }

    composeRule.runOnIdle { assertTrue(successes.isEmpty()) }
    composeRule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
    composeRule.runOnIdle {
      assertEquals(listOf("created-vote"), successes)
      assertTrue(repository.createCalls.isEmpty())
    }
  }

  @Test
  fun loadingDisablesEditingAndShowsProgress() {
    content(
        CreateVoteUiState(question = "Dinner?", options = listOf("A", "B"), isSubmitting = true)
    )
    composeRule.onNodeWithTag(C.Tag.vote_submit).assertIsNotEnabled()
    composeRule.onNodeWithTag(C.Tag.vote_question).assertIsNotEnabled()
    composeRule.onNodeWithContentDescription("Remove option 1").assertIsNotEnabled()
    composeRule.onNodeWithText("+ Add option").assertIsNotEnabled()
    composeRule.onNodeWithContentDescription("Close").assertIsNotEnabled()
    composeRule.onNodeWithText("Creating vote…").assertIsDisplayed()
    composeRule
        .onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
        .assertIsDisplayed()
  }

  @Test
  fun submissionFailureDisplaysErrorAndRetryAction() {
    content(
        CreateVoteUiState(
            question = "Dinner?",
            options = listOf("A", "B"),
            error = CreateVoteError.SUBMISSION_FAILED,
        )
    )
    composeRule.onNodeWithText("Unable to create the vote. Please try again.").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.vote_submit).assertIsEnabled()
  }

  @Test
  fun addingUpToTenDisablesAddAndAllowsCreatingTenValidOptions() {
    val repository = FakeVoteRepository()
    val viewModel = CreateVoteViewModel(repository, "trip", "member", savedStateHandle = null)
    viewModel.updateQuestion("Where next?")
    viewModel.updateOption(0, "First")
    viewModel.updateOption(1, "Second")
    setRouteContent(repository = repository, viewModel = viewModel)
    for (index in 2..9) {
      composeRule.onNodeWithText("+ Add option").performScrollTo().assertIsEnabled().performClick()
      composeRule
          .onNodeWithTag(C.Tag.voteOption(index))
          .performScrollTo()
          .performTextInput("Option $index")
      composeRule.onNodeWithTag(C.Tag.vote_submit).assertIsEnabled()
    }
    composeRule.onNodeWithText("+ Add option").performScrollTo().assertIsNotEnabled().performClick()
    composeRule.runOnIdle { assertEquals(10, viewModel.uiState.value.options.size) }
    composeRule.onNodeWithContentDescription("Remove option 10").performScrollTo().performClick()
    composeRule.onNodeWithText("+ Add option").performScrollTo().assertIsEnabled().performClick()
    composeRule.onNodeWithTag(C.Tag.voteOption(9)).performScrollTo().performTextInput("Last")
    composeRule.onNodeWithTag(C.Tag.vote_submit).performClick()
    composeRule.waitForIdle()
    composeRule.runOnIdle { assertEquals(10, repository.created.single().options.size) }
  }

  private fun content(state: CreateVoteUiState) {
    composeRule.setContent {
      RoamigoTheme { CreateVoteScreen(state, {}, {}, { _, _ -> }, {}, {}, {}) }
    }
  }

  /**
   * Shows [CreateVoteRoute] and returns the dispatcher that delivers system Back to it.
   *
   * A [viewModel] is put in the test owner's store first, so the Route retrieves it prefilled.
   * [onUnhandledBack] receives the Back presses the Route lets through.
   */
  private fun setRouteContent(
      repository: FakeVoteRepository = FakeVoteRepository(),
      viewModel: CreateVoteViewModel? = null,
      isShown: () -> Boolean = { true },
      onUnhandledBack: (() -> Unit)? = null,
      onBack: () -> Unit = {},
      onVoteCreated: (String) -> Unit = {},
  ): OnBackPressedDispatcher {
    lateinit var backDispatcher: OnBackPressedDispatcher
    composeRule.setContent {
      backDispatcher =
          requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
      viewModel?.let {
        composeViewModel(key = CreateVoteViewModel.newVoteKey("trip", "member")) { it }
      }
      onUnhandledBack?.let { BackHandler(onBack = it) }
      RoamigoTheme {
        if (isShown()) {
          CreateVoteRoute(
              voteRepository = repository,
              tripId = "trip",
              currentUserId = "member",
              onBack = onBack,
              onVoteCreated = onVoteCreated,
          )
        }
      }
    }
    return backDispatcher
  }

  @Test
  fun closingAnEmptyFormLeavesWithoutAsking() {
    var closed = 0
    setRouteContent(onBack = { closed++ })

    composeRule.onNodeWithContentDescription("Close").performClick()

    composeRule.onNodeWithText("Discard this vote?").assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(1, closed) }
  }

  @Test
  fun closingAfterTypingAQuestionAsksBeforeDiscarding() {
    var closed = 0
    setRouteContent(onBack = { closed++ })
    composeRule.onNodeWithTag(C.Tag.vote_question).performTextInput("Dinner?")

    composeRule.onNodeWithContentDescription("Close").performClick()

    composeRule.onNodeWithText("Discard this vote?").assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(0, closed) }
  }

  @Test
  fun closingAfterTypingAnOptionAsksBeforeDiscarding() {
    var closed = 0
    setRouteContent(onBack = { closed++ })
    composeRule.onNodeWithTag(C.Tag.voteOption(0)).performTextInput("Market")

    composeRule.onNodeWithContentDescription("Close").performClick()

    composeRule.onNodeWithText("Discard this vote?").assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(0, closed) }
  }

  @Test
  fun aFreshViewModelStoreRestoresTheDraftAndOpenDiscardPrompt() {
    val restoration = StateRestorationTester(composeRule)
    val repository = FakeVoteRepository()
    var owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    var closed = 0
    restoration.setContent {
      CompositionLocalProvider(LocalViewModelStoreOwner provides owner.get()) {
        RoamigoTheme {
          CreateVoteRoute(
              voteRepository = repository,
              tripId = "trip",
              currentUserId = "member",
              onBack = { closed++ },
              onVoteCreated = {},
          )
        }
      }
    }
    composeRule.onNodeWithTag(C.Tag.vote_question).performTextInput("Dinner?")
    composeRule.onNodeWithTag(C.Tag.voteOption(0)).performTextInput("Market")
    composeRule.onNodeWithContentDescription("Close").performClick()

    composeRule.runOnIdle {
      val saved = Bundle()
      owner.saveInstanceState(saved).pause().stop().destroy()
      owner = Robolectric.buildActivity(ComponentActivity::class.java).setup(saved)
    }
    try {
      restoration.emulateSavedInstanceStateRestore()

      composeRule.onNodeWithText("Discard this vote?").assertIsDisplayed()
      composeRule.onNodeWithText("Keep editing").performClick()
      composeRule.onNodeWithTag(C.Tag.vote_question).assertTextContains("Dinner?")
      composeRule.onNodeWithTag(C.Tag.voteOption(0)).assertTextContains("Market")
      composeRule.runOnIdle { assertEquals(0, closed) }
    } finally {
      composeRule.runOnUiThread { owner.pause().stop().destroy() }
    }
  }

  @Test
  fun keepEditingKeepsTheDraftAndDiscardLeaves() {
    var closed = 0
    setRouteContent(onBack = { closed++ })
    composeRule.onNodeWithTag(C.Tag.vote_question).performTextInput("Dinner?")
    composeRule.onNodeWithContentDescription("Close").performClick()

    composeRule.onNodeWithText("Keep editing").performClick()

    composeRule.onNodeWithText("Discard this vote?").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.vote_question).assertTextContains("Dinner?")
    composeRule.runOnIdle { assertEquals(0, closed) }

    composeRule.onNodeWithContentDescription("Close").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_discard_confirm).performClick()

    composeRule.runOnIdle { assertEquals(1, closed) }
  }

  @Test
  fun systemBackAfterTypingAsksBeforeDiscarding() {
    var closed = 0
    val backDispatcher = setRouteContent(onBack = { closed++ })
    composeRule.onNodeWithTag(C.Tag.vote_question).performTextInput("Dinner?")

    composeRule.waitForIdle()
    composeRule.runOnUiThread { backDispatcher.onBackPressed() }

    composeRule.onNodeWithText("Discard this vote?").assertExists()
    composeRule.runOnIdle { assertEquals(0, closed) }
  }
}
