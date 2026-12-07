// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.destination.sampleDestinationRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.place.FakePlaceRepository
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.activity.ActivityCreationException
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.model.trip.activity.SuggestionWithVote
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.navigation.Route
import com.swent.roamigo.ui.navigation.activityFormTrip
import com.swent.roamigo.ui.navigation.tripIdOrNull
import com.swent.roamigo.ui.placepicker.PlacePickerTestTags
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormTestTags
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import com.swent.roamigo.ui.trip.activity.pickPlace
import com.swent.roamigo.ui.trip.activity.storeDraft
import com.swent.roamigo.ui.trip.suggestion.SuggestionFields
import com.swent.roamigo.ui.trip.suggestion.SuggestionFormResult
import com.swent.roamigo.ui.trip.suggestion.SuggestionFormSession
import com.swent.roamigo.ui.trip.suggestion.SuggestionFormViewModel
import com.swent.roamigo.ui.trip.suggestion.SuggestionSubmission
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** Exercises the production navigation graph on Robolectric. */
@RunWith(AndroidJUnit4::class)
class SuggestionFormNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val tripId = "trip #1"
  private val tripName = "Lisbon & Porto / 100%?"
  private val place = PlaceCandidate("market", "Time Out Market", "Lisbon")
  private val activities = FakeActivityRepository(currentUserId = "member")
  private val votes = InMemoryVoteRepository()
  private val results = mutableListOf<SuggestionWithVote>()
  private val submissionIds = mutableListOf<String>()
  private val submissions
    get() = submissionIds.size

  private lateinit var nav: NavHostController
  private lateinit var auth: FakeAuthRepository
  private lateinit var suggestions: SuggestionVoteRepository

  private fun showTrip(
      ended: Boolean = false,
      readOnly: Boolean = false,
      failure: Exception? = null,
      persistedName: String? = null,
      gate: CompletableDeferred<Unit>? = null,
      member: Boolean = true,
      restoration: StateRestorationTester? = null,
  ) {
    val trip =
        navigationTestTrip(
            tripId,
            tripName,
            memberIds = if (member) listOf("owner", "member", "other") else listOf("owner"),
            ended = ended,
        )
    ShadowToast.reset()
    auth =
        FakeAuthRepository(
            AuthenticatedUser("member", "Member", null, null),
            initiallySignedIn = true,
        )
    val places = FakePlaceRepository(search = { _, _ -> listOf(place) })
    suggestions =
        object : SuggestionVoteRepository by activities {
          override suspend fun createSuggestionWithVote(
              tripId: String,
              suggestionId: String,
              draft: ActivityDraft,
              expectedAuthorId: String,
          ): SuggestionWithVote {
            submissionIds += suggestionId
            gate?.await()
            if (failure != null) throw failure
            return activities
                .createSuggestionWithVote(
                    tripId,
                    suggestionId,
                    draft.copy(name = persistedName ?: draft.name),
                    expectedAuthorId,
                )
                .also {
                  results += it
                  // Both Firestore readers see the documents from the same atomic write.
                  votes.snapshots.value = Result.success(listOf(it.vote))
                }
          }
        }
    val content: @Composable () -> Unit = {
      nav = rememberNavController()
      RoamigoTheme {
        TestRoamigoApp(
            authRepository = auth,
            friendRepository = FakeFriendRepository("member"),
            voteRepository = votes,
            destinationRepository = sampleDestinationRepository(),
            tripRepository = FakeTripRepository(trips = listOf(trip), currentUserId = "member"),
            activityRepository = activities,
            suggestionVoteRepository = suggestions,
            placeRepository = places,
            navController = nav,
        )
      }
    }
    if (restoration == null) compose.setContent(content) else restoration.setContent(content)
    compose.runOnIdle { nav.navigate(Route.tripDetails(tripId, readOnly = readOnly)) }
    compose.onNodeWithText(trip.name).assertIsDisplayed()
  }

  private fun text(id: Int) = compose.activity.getString(id)

  private fun openSuggestion() {
    compose.onNodeWithTag(C.Tag.trip_add_button).performClick()
    compose.onNodeWithText(text(R.string.trip_add_suggestion)).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
    compose.runOnIdle { assertEquals(Route.NEW_SUGGESTION, nav.currentDestination?.route) }
    compose
        .onNodeWithText(compose.activity.getString(R.string.suggestion_trip_context, tripName))
        .assertIsDisplayed()
  }

  private fun openPlacePicker() =
      compose.onNodeWithTag(ActivityFormTestTags.PLACE).performScrollTo().performClick()

  private fun choosePlace() {
    compose.pickPlace(place)
  }

  private fun submitMarketSuggestion() {
    openSuggestion()
    fillSuggestion()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
  }

  private fun fillSuggestion() {
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Visit the market")
    choosePlace()
  }

  @Test
  fun successfulUnscheduledSubmissionFromPlanReturnsToTheSameTripsVotesAndConfirmsOnce() {
    showTrip()
    val origin = compose.runOnIdle { nav.currentBackStackEntry }
    submitMarketSuggestion()

    assertConfirmationShownOnce()
    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()
    val pair = compose.runOnIdle {
      assertSame(origin, nav.currentBackStackEntry)
      results.single()
    }
    assertEquals(tripId, pair.activity.tripId)
    assertEquals("Visit the market", pair.activity.name)
    assertEquals(place.name, pair.activity.location.name)
    assertNull(pair.activity.startTime)
    assertEquals(initialSuggestionVoteId(pair.activity.uid), pair.vote.uid)
    assertEquals(pair.vote.uid, pair.activity.linkedVoteId)
    assertEquals(pair.activity.uid, pair.vote.suggestionId)
    assertEquals(VoteStatus.OPEN, pair.vote.status)
    assertEquals(1, pair.vote.round)
    assertEquals("member", pair.vote.createdByUserId)
    assertEquals(listOf("YES", "NO"), pair.vote.options.map { it.uid })
    assertEquals(
        listOf(pair.activity),
        runBlocking { activities.observeActivities(tripId).first() },
    )

    compose.onNodeWithText(text(R.string.trip_details_tab)).performClick()
    val waiting =
        compose.activity.resources.getQuantityString(
            R.plurals.itinerary_waiting_suggestions,
            1,
            1,
        )
    compose.onNodeWithText(waiting).performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(C.Tag.itineraryActivity(pair.activity.uid)).assertDoesNotExist()
    compose.onNodeWithText(text(R.string.trip_details_votes)).performClick()

    // Opening and closing a fresh form re-enters the same trip without replaying the result.
    openSuggestion()
    compose.onNodeWithContentDescription(text(R.string.activity_form_close)).performClick()
    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()
    assertConfirmationShownOnce()
    compose.runOnIdle { assertSame(origin, nav.currentBackStackEntry) }
  }

  @Test
  fun linkedVoteAcceptsAYesBallotThroughTheExistingVotesTab() {
    showTrip()
    submitMarketSuggestion()
    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()

    val vote = compose.runOnIdle { results.single().vote }
    compose.onNodeWithTag(C.Tag.voteAction(vote.uid)).performScrollTo().performClick()
    val inVoteDialog = hasAnyAncestor(hasTestTag(C.Tag.vote_dialog))
    compose.onNode(hasText("Yes") and inVoteDialog).performClick()
    compose.onNode(hasText("Submit vote") and inVoteDialog).performClick()

    compose.runOnIdle {
      val (actualTrip, voteId, ballot) = votes.submissions.single()
      assertEquals(tripId, actualTrip)
      assertEquals(vote.uid, voteId)
      assertEquals("YES", ballot.optionId)
    }
  }

  @Test
  fun editSurvivesPickerCancellationAndARepositoryFailureStaysOnTheForm() {
    showTrip(failure = ActivityCreationException.Network())
    openSuggestion()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Visit the market")
    compose
        .onNodeWithTag(ActivityFormTestTags.DESCRIPTION)
        .performScrollTo()
        .performTextInput("Try the pastries")
    openPlacePicker()
    compose.onNodeWithTag(PlacePickerTestTags.CANCEL).performClick()
    compose.onNodeWithText("Visit the market").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Try the pastries").performScrollTo().assertIsDisplayed()
    choosePlace()
    compose.onNodeWithText("Visit the market").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Try the pastries").performScrollTo().assertIsDisplayed()
    openPlacePicker()
    compose.onNodeWithTag(PlacePickerTestTags.SELECTED).assertIsDisplayed()
    compose.onNodeWithTag(PlacePickerTestTags.candidate(place.id)).assertDoesNotExist()
    pressBack()
    compose.onNodeWithText(place.name).performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()

    compose.onNodeWithText(text(R.string.suggestion_network)).assertIsDisplayed()
    compose.onNodeWithText(text(R.string.suggestion_retry)).assertIsDisplayed()
    compose.runOnIdle { assertEquals(0, ShadowToast.shownToastCount()) }
    compose.onNodeWithText("Visit the market").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Try the pastries").performScrollTo().assertIsDisplayed()
    compose.runOnIdle { assertEquals(Route.NEW_SUGGESTION, nav.currentDestination?.route) }
    assertTrue(runBlocking { activities.observeActivities(tripId).first() }.isEmpty())
  }

  @Test
  fun completedTripHasNoAddAction() {
    showTrip(ended = true)
    compose.onNodeWithTag(C.Tag.trip_add_button).assertDoesNotExist()
    compose.onNodeWithText(text(R.string.trip_add_suggestion)).assertDoesNotExist()
  }

  @Test
  fun aTripOpenedReadOnlyHasNoAddActionEvenWhileActive() {
    showTrip(readOnly = true)
    compose.onNodeWithTag(C.Tag.trip_add_button).assertDoesNotExist()
    compose.onNodeWithText(text(R.string.trip_add_suggestion)).assertDoesNotExist()
  }

  @Test
  fun openPickerDraftAndSubmissionIdSurviveSavedInstanceStateRestoration() {
    val restoration = StateRestorationTester(compose)
    showTrip(failure = ActivityCreationException.Network(), restoration = restoration)
    submitMarketSuggestion()
    compose.onNodeWithText(text(R.string.suggestion_network)).assertIsDisplayed()
    val firstId = compose.runOnIdle { submissionIds.single() }
    openPlacePicker()

    restoration.emulateSavedInstanceStateRestore()

    compose.onNodeWithTag(PlacePickerTestTags.CANCEL).assertIsDisplayed().performClick()
    compose.onNodeWithText("Visit the market").assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).assertTextContains(place.name)
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
    compose.onNodeWithText(text(R.string.suggestion_network)).assertIsDisplayed()
    compose.runOnIdle { assertEquals(listOf(firstId, firstId), submissionIds) }
  }

  @Test
  fun restoredFormKeepsTheOpeningAccountWhenAnotherAccountReturnsToIt() {
    val restoration = StateRestorationTester(compose)
    showTrip(restoration = restoration)
    openSuggestion()
    fillSuggestion()
    compose.runOnIdle {
      val entry = checkNotNull(nav.currentBackStackEntry)
      assertEquals("member", entry.savedStateHandle.get<String>(SUGGESTION_AUTHOR_KEY))
      nav.navigate(Route.PROFILE)
      // Force the restored route to construct its ViewModel from the saved entry.
      entry.viewModelStore.clear()
      auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null))
    }

    restoration.emulateSavedInstanceStateRestore()
    compose.runOnIdle {
      assertEquals(Route.PROFILE, nav.currentDestination?.route)
      nav.popBackStack()
    }

    compose.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertDoesNotExist()
    compose.onNodeWithText("Visit the market").assertDoesNotExist()
    compose.runOnIdle { assertEquals(0, submissions) }
  }

  @Test
  @Config(qualifiers = "w320dp-h480dp")
  fun compactPlanCanOpenAndCloseTheSuggestionForm() {
    showTrip()
    openSuggestion()

    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()

    compose.onNodeWithText(text(R.string.trip_details_tab)).assertIsSelected()
    compose.onNodeWithTag(C.Tag.trip_add_sheet).assertDoesNotExist()
  }

  @Test
  @Config(qualifiers = "w640dp-h320dp-land")
  fun landscapeVotesCanOpenAndCloseTheSuggestionForm() {
    showTrip()
    compose.onNodeWithText(text(R.string.trip_details_votes)).performClick()
    openSuggestion()

    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()

    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()
    compose.onNodeWithTag(C.Tag.trip_add_sheet).assertDoesNotExist()
  }

  @Test
  fun nonMemberCannotOpenSuggestionCreation() {
    showTrip(member = false)
    compose.onNodeWithTag(C.Tag.trip_add_button).performClick()
    compose.onNodeWithText(text(R.string.trip_add_suggestion)).assertDoesNotExist()
  }

  @Test
  fun anAccountChangeBetweenOpeningTheSheetAndTappingCannotOpenSuggestionCreation() {
    showTrip()
    compose.onNodeWithTag(C.Tag.trip_add_button).performClick()
    val open =
        compose
            .onNodeWithText(text(R.string.trip_add_suggestion))
            .fetchSemanticsNode()
            .config[SemanticsActions.OnClick]
            .action!!
    compose.runOnIdle {
      auth.setCurrentAccount(null)
      open()
      assertEquals(Route.TRIP_DETAILS, nav.currentDestination?.route)
      auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null))
      open()
    }
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertDoesNotExist()
  }

  @Test
  fun accountSwitchRejectsQueuedSubmitAndHidesTheOriginalDraft() {
    showTrip()
    openSuggestion()
    fillSuggestion()
    val submit = compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).clickAction()
    val picker = compose.onNodeWithTag(ActivityFormTestTags.PLACE).clickAction()
    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()
    val discard = compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM).clickAction()

    compose.runOnIdle {
      auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null))
      submit()
      picker()
      discard()
    }

    compose.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertDoesNotExist()
    compose.onNodeWithTag(PlacePickerTestTags.CANCEL).assertDoesNotExist()
    compose.runOnIdle { assertEquals(0, submissions) }
  }

  @Test
  fun signingOutWhileTheFormIsOpenReturnsToAuthentication() {
    showTrip()
    openSuggestion()
    fillSuggestion()

    compose.runOnIdle { auth.signOut() }

    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(Route.AUTHENTICATION, nav.currentDestination?.route)
      assertEquals(0, submissions)
    }
  }

  @Test
  fun accountSwitchWhileSuccessIsPendingSuppressesConfirmation() {
    val gate = CompletableDeferred<Unit>()
    showTrip(gate = gate)
    openSuggestion()
    fillSuggestion()
    val form = compose.runOnIdle {
      ViewModelProvider(checkNotNull(nav.currentBackStackEntry))[
          SuggestionFormViewModel::class.java]
    }
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    gate.complete(Unit)
    compose.waitUntil(5_000) { form.uiState.value.pendingResult != null }
    compose.runOnUiThread {
      auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null))
    }

    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

    compose.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(1, submissions)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun accountSwitchAsTheTripResumesSuppressesItsSuggestionResult() {
    showTrip()
    openSuggestion()
    fillSuggestion()
    val switchOnReturn = NavController.OnDestinationChangedListener { _, destination, _ ->
      if (destination.route == Route.TRIP_DETAILS) {
        auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null))
      }
    }
    compose.runOnIdle { nav.addOnDestinationChangedListener(switchOnReturn) }

    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()

    compose.onNodeWithText(text(R.string.trip_details_tab)).assertIsSelected()
    compose.runOnIdle {
      nav.removeOnDestinationChangedListener(switchOnReturn)
      assertEquals(1, submissions)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun restoredSuggestionFromReadOnlyTripCannotSubmitToAnActiveTrip() {
    showTrip(readOnly = true)
    compose.runOnIdle {
      val origin = checkNotNull(nav.currentBackStackEntry)
      navigateToSuggestion().savedStateHandle.apply {
        this[SUGGESTION_AUTHOR_KEY] = "member"
        this[SUGGESTION_ORIGIN_KEY] = origin.id
      }
    }
    fillSuggestion()

    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()

    compose.onNodeWithText(text(R.string.suggestion_trip_unwritable)).assertIsDisplayed()
    compose.onNodeWithText("Visit the market").assertIsDisplayed()
    compose.runOnIdle { assertEquals(0, submissions) }
  }

  @Test
  fun rapidOpeningAndCloseActionsKeepTheOriginalTrip() {
    showTrip()
    val origin = compose.runOnIdle { nav.currentBackStackEntry }
    val openAdd = compose.onNodeWithTag(C.Tag.trip_add_button).clickAction()
    compose.runOnIdle {
      openAdd()
      openAdd()
    }
    compose.onAllNodes(hasTestTag(C.Tag.trip_add_sheet)).assertCountEquals(1)
    val open =
        compose
            .onNodeWithText(text(R.string.trip_add_suggestion))
            .fetchSemanticsNode()
            .config[SemanticsActions.OnClick]
            .action!!
    compose.runOnIdle {
      open()
      open()
    }
    val close =
        compose
            .onNodeWithTag(ActivityFormTestTags.CLOSE)
            .fetchSemanticsNode()
            .config[SemanticsActions.OnClick]
            .action!!
    compose.runOnIdle {
      close()
      close()
      compose.activity.onBackPressedDispatcher.onBackPressed()
    }
    compose.runOnIdle { assertSame(origin, nav.currentBackStackEntry) }
  }

  @Test
  fun queuedTripBackCannotRemoveTheSuggestionFormOpenedInTheSameFrame() {
    showTrip()
    val back = compose.onNodeWithContentDescription(text(R.string.trip_details_back)).clickAction()
    compose.onNodeWithTag(C.Tag.trip_add_button).performClick()
    val open = compose.onNodeWithText(text(R.string.trip_add_suggestion)).clickAction()

    compose.runOnIdle {
      open()
      back()
    }

    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(Route.NEW_SUGGESTION, nav.currentDestination?.route)
      assertEquals(Route.TRIP_DETAILS, nav.previousBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun queuedFormCloseCannotPopADestinationOpenedOverIt() {
    showTrip()
    openSuggestion()
    val close = compose.onNodeWithTag(ActivityFormTestTags.CLOSE).clickAction()
    val form = compose.runOnIdle { nav.currentBackStackEntry }

    compose.runOnIdle {
      nav.navigate(Route.PROFILE)
      close()
    }

    compose.runOnIdle {
      assertEquals(Route.PROFILE, nav.currentDestination?.route)
      assertSame(form, nav.previousBackStackEntry)
      nav.popBackStack()
    }
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
  }

  @Test
  fun clearingPendingTripFeedbackBeforeResumeDoesNotSelectVotesOrShowConfirmation() {
    showTrip()
    val origin = compose.runOnIdle { checkNotNull(nav.currentBackStackEntry) }
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    compose.runOnIdle { origin.savedStateHandle[SUGGESTION_CREATED_KEY] = "member" }

    resumeWithPendingFeedback { origin.savedStateHandle[SUGGESTION_CREATED_KEY] = null }

    compose.onNodeWithText(text(R.string.trip_details_tab)).assertIsSelected()
    compose.runOnIdle {
      assertSame(origin, nav.currentBackStackEntry)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun signingOutBeforeTripFeedbackResumesSuppressesConfirmation() {
    showTrip()
    val origin = compose.runOnIdle { checkNotNull(nav.currentBackStackEntry) }
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    compose.runOnIdle { origin.savedStateHandle[SUGGESTION_CREATED_KEY] = "member" }

    resumeWithPendingFeedback { auth.signOut() }

    compose.runOnIdle {
      assertEquals(Route.AUTHENTICATION, nav.currentDestination?.route)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  private fun resumeWithPendingFeedback(beforeResume: () -> Unit) {
    // Let the trip observe the pending result, then change its context before the next frame.
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    try {
      compose.runOnUiThread(beforeResume)
      compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    } finally {
      compose.mainClock.autoAdvance = true
    }
  }

  @Test
  fun cancellingDiscardKeepsTheDraftAndConfirmingCloses() {
    showTrip()
    val origin = compose.runOnIdle { nav.currentBackStackEntry }
    openSuggestion()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Visit the market")
    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()
    compose.onNodeWithText(text(R.string.discard_changes_keep_editing)).performClick()
    compose.onNodeWithText("Visit the market").assertIsDisplayed()

    pressBack()
    compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM).performClick()
    compose.onNodeWithText(text(R.string.trip_details_tab)).assertIsSelected()
    compose.runOnIdle { assertSame(origin, nav.currentBackStackEntry) }
  }

  @Test
  fun closingAnUntouchedFormDoesNotAskForConfirmation() {
    showTrip()
    val origin = compose.runOnIdle { nav.currentBackStackEntry }
    openSuggestion()
    pressBack()
    compose.onNodeWithText(text(R.string.suggestion_discard)).assertDoesNotExist()
    compose.runOnIdle {
      assertSame(origin, nav.currentBackStackEntry)
      assertEquals(0, submissions)
    }
  }

  @Test
  fun invalidRequestStillAsksBeforeDiscardingTheDraft() {
    showTrip(failure = IllegalArgumentException("Invalid suggestion ID"))
    submitMarketSuggestion()
    compose.onNodeWithText(text(R.string.suggestion_invalid_request)).assertIsDisplayed()
    pressBack()
    compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM).assertIsDisplayed()
  }

  @Test
  fun backgroundCompletionStaysPendingAndReturnsToTheSameVotesTabOnceResumed() {
    val gate = CompletableDeferred<Unit>()
    showTrip(gate = gate)
    val origin = compose.runOnIdle { nav.currentBackStackEntry }
    compose.onNodeWithText(text(R.string.trip_details_votes)).performClick()
    openSuggestion()
    fillSuggestion()
    val submit =
        compose
            .onNodeWithTag(ActivityFormTestTags.SUBMIT)
            .fetchSemanticsNode()
            .config[SemanticsActions.OnClick]
            .action!!
    compose.runOnIdle {
      submit()
      submit()
      assertEquals(1, submissions)
    }
    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).assertIsNotEnabled()
    pressBack()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
    val entry = compose.runOnIdle { checkNotNull(nav.currentBackStackEntry) }
    val form = compose.runOnIdle { ViewModelProvider(entry)[SuggestionFormViewModel::class.java] }

    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    gate.complete(Unit)
    compose.waitUntil(5_000) { form.uiState.value.pendingResult != null }
    compose.runOnIdle {
      assertSame(entry, nav.currentBackStackEntry)
      assertTrue(form.uiState.value.pendingResult is SuggestionFormResult.Saved)
      assertEquals(0, ShadowToast.shownToastCount())
    }
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()
    assertConfirmationShownOnce()
    compose.runOnIdle {
      assertSame(origin, nav.currentBackStackEntry)
      assertNull(form.uiState.value.pendingResult)
      assertEquals(1, submissions)
      assertEquals(results.single().vote, votes.snapshots.value.getOrThrow().single())
    }
  }

  @Test
  fun aPendingSaveReturnsToTheRestoredOriginAfterTheCoveringDestinationCloses() {
    val gate = CompletableDeferred<Unit>()
    val restoration = StateRestorationTester(compose)
    showTrip(gate = gate, restoration = restoration)
    val originId = compose.runOnIdle { nav.currentBackStackEntry?.id }
    submitMarketSuggestion()
    val form = compose.runOnIdle {
      ViewModelProvider(checkNotNull(nav.currentBackStackEntry))[
          SuggestionFormViewModel::class.java]
    }
    compose.runOnIdle { nav.navigate(Route.PROFILE) }
    gate.complete(Unit)
    compose.waitUntil(5_000) { form.uiState.value.pendingResult != null }

    restoration.emulateSavedInstanceStateRestore()

    compose.runOnIdle {
      assertEquals(Route.PROFILE, nav.currentDestination?.route)
      assertEquals(0, ShadowToast.shownToastCount())
      nav.popBackStack()
    }
    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()
    assertConfirmationShownOnce()
    compose.runOnIdle {
      assertEquals(originId, nav.currentBackStackEntry?.id)
      assertEquals(1, submissions)
    }
  }

  @Test
  fun aConfirmedSaveWithAStaleOriginLeavesForTripsWithoutNotifyingAnotherTrip() {
    val gate = CompletableDeferred<Unit>()
    showTrip(gate = gate)
    val origin = compose.runOnIdle { checkNotNull(nav.currentBackStackEntry) }
    submitMarketSuggestion()
    compose.runOnIdle {
      val form = checkNotNull(nav.currentBackStackEntry)
      assertSame(origin, nav.previousBackStackEntry)
      assertEquals(Route.TRIP_DETAILS, origin.destination.route)
      assertEquals(tripId, origin.tripIdOrNull())
      assertEquals(origin.id, form.savedStateHandle.get<String>(SUGGESTION_ORIGIN_KEY))
      form.savedStateHandle[SUGGESTION_ORIGIN_KEY] = "stale"
      assertEquals("stale", form.savedStateHandle.get<String>(SUGGESTION_ORIGIN_KEY))
    }
    gate.complete(Unit)

    compose.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(Route.TRIPS, nav.currentDestination?.route)
      assertEquals(1, submissions)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun aRestoredFinishedDraftCanCloseWithoutDiscardOrReplayingConfirmation() {
    showTrip()
    val origin = compose.runOnIdle { checkNotNull(nav.currentBackStackEntry) }
    compose.runOnIdle {
      restoreSuggestion(SuggestionSubmission.FINISHED) {
        it.savedStateHandle[SUGGESTION_ORIGIN_KEY] = origin.id
      }
    }
    compose.onNodeWithText("Persisted suggestion").assertIsDisplayed()
    pressBack()

    compose.onNodeWithText(text(R.string.suggestion_discard)).assertDoesNotExist()
    compose.onNodeWithText(text(R.string.trip_details_tab)).assertIsSelected()
    compose.runOnIdle {
      assertSame(origin, nav.currentBackStackEntry)
      assertEquals(0, submissions)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun repositorySignInFailureKeepsTheDraftEditableForRetry() {
    showTrip(failure = ActivityCreationException.NotAuthenticated())
    submitMarketSuggestion()
    compose.onNodeWithText(text(R.string.suggestion_sign_in)).assertIsDisplayed()
    compose.onNodeWithText(text(R.string.suggestion_retry)).assertIsDisplayed()
    compose
        .onNodeWithTag(ActivityFormTestTags.NAME)
        .performTextReplacement("Visit the market again")
    compose.onNodeWithText("Visit the market again").assertIsDisplayed()
    compose.runOnIdle { assertEquals(0, ShadowToast.shownToastCount()) }
  }

  @Test
  fun aRecoveredOlderWriteKeepsNewerEditsOnTheFormWithoutShowingSuccess() {
    showTrip(persistedName = "Earlier proposal")
    submitMarketSuggestion()

    compose.onNodeWithText(text(R.string.suggestion_already_saved)).assertIsDisplayed()
    compose.onNodeWithText("Visit the market").assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(Route.NEW_SUGGESTION, nav.currentDestination?.route)
      assertEquals("Earlier proposal", results.single().activity.name)
      assertEquals(0, ShadowToast.shownToastCount())
    }
    pressBack()
    compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM).assertIsDisplayed()
  }

  @Test
  fun restoredSaveReturnsToTheExactOriginAndConfirmsOnceWithoutResubmitting() {
    showTrip()
    compose.onNodeWithText(text(R.string.trip_details_tab)).assertIsSelected()
    val origin = compose.runOnIdle { checkNotNull(nav.currentBackStackEntry) }
    val form = compose.runOnIdle {
      restoreSuggestion(SuggestionSubmission.SAVED) { entry ->
        setRestoredOrigin(entry, origin)
        assertEquals("member", entry.savedStateHandle.get<String>(SUGGESTION_AUTHOR_KEY))
      }
    }

    compose.runOnIdle { assertSame(origin, nav.currentBackStackEntry) }
    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()
    assertConfirmationShownOnce()
    compose.runOnIdle {
      assertEquals(SuggestionSubmission.FINISHED, form.uiState.value.submission)
      assertNull(origin.savedStateHandle.get<String>(SUGGESTION_CREATED_KEY))
      assertEquals(0, submissions)
      nav.navigate(Route.PROFILE)
    }
    compose.runOnIdle {
      assertEquals(Route.PROFILE, nav.currentDestination?.route)
      nav.popBackStack()
    }
    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()
    assertConfirmationShownOnce()
    compose.runOnIdle {
      assertSame(origin, nav.currentBackStackEntry)
      assertEquals(0, submissions)
    }
  }

  @Test
  fun restoredSaveRejectsAnOriginEntryForADifferentTrip() {
    showTrip()
    compose.runOnIdle {
      nav.navigate(Route.tripDetails("another-trip"))
      val otherTrip = checkNotNull(nav.currentBackStackEntry)
      restoreSuggestion(SuggestionSubmission.SAVED) {
        assertEquals(Route.TRIP_DETAILS, otherTrip.destination.route)
        assertEquals("another-trip", otherTrip.tripIdOrNull())
        assertEquals(tripId, it.tripIdOrNull())
        setRestoredOrigin(it, otherTrip)
      }
    }

    compose.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(Route.TRIPS, nav.currentDestination?.route)
      assertEquals(0, submissions)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun restoredSaveRejectsAnOriginWithoutTripArguments() {
    showTrip()
    val root = compose.runOnIdle {
      nav.popBackStack(Route.TRIPS, inclusive = false)
      val candidate = checkNotNull(nav.currentBackStackEntry)
      restoreSuggestion(SuggestionSubmission.SAVED) {
        assertEquals(Route.TRIPS, candidate.destination.route)
        assertNull(candidate.tripIdOrNull())
        setRestoredOrigin(it, candidate)
      }
      candidate
    }

    compose.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(Route.TRIPS, nav.currentDestination?.route)
      assertNull(root.savedStateHandle.get<String>(SUGGESTION_CREATED_KEY))
      assertEquals(0, submissions)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun restoredSaveRejectsANonTripDestinationEvenWithTheSameTripId() {
    showTrip()
    compose.runOnIdle {
      nav.navigate(Route.newVote(tripId))
      val voteEntry = checkNotNull(nav.currentBackStackEntry)
      restoreSuggestion(SuggestionSubmission.SAVED) {
        assertEquals(Route.NEW_VOTE, voteEntry.destination.route)
        assertEquals(it.tripIdOrNull(), voteEntry.tripIdOrNull())
        setRestoredOrigin(it, voteEntry)
      }
    }

    compose.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(0, submissions)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun originalAccountCanSubmitWithoutAnOriginAndReturnsToTripsWithoutConfirmation() {
    showTrip()
    val origin = compose.runOnIdle { checkNotNull(nav.currentBackStackEntry) }
    compose.runOnIdle {
      val entry = navigateToSuggestion()
      entry.savedStateHandle[SUGGESTION_AUTHOR_KEY] = "member"
      assertSame(origin, nav.previousBackStackEntry)
      assertNull(entry.savedStateHandle.get<String>(SUGGESTION_ORIGIN_KEY))
    }
    fillSuggestion()

    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()

    compose.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(tripId, results.single().activity.tripId)
      assertEquals(1, submissions)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun restoredSaveWithoutAPreviousEntryReturnsToTripsWithoutConfirmation() {
    showTrip()
    val origin = compose.runOnIdle { checkNotNull(nav.currentBackStackEntry) }
    val form = compose.runOnIdle {
      restoreSuggestion(SuggestionSubmission.SAVED, replaceStack = true) {
        it.savedStateHandle[SUGGESTION_ORIGIN_KEY] = origin.id
        assertNull(nav.previousBackStackEntry)
      }
    }

    compose.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(Route.TRIPS, nav.currentDestination?.route)
      assertNull(nav.previousBackStackEntry)
      assertEquals(SuggestionSubmission.FINISHED, form.uiState.value.submission)
      assertEquals(0, submissions)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun closingARestoredFinishedFormWithoutAPreviousEntryReturnsToTrips() {
    showTrip()
    compose.runOnIdle {
      restoreSuggestion(SuggestionSubmission.FINISHED, replaceStack = true) {
        assertNull(nav.previousBackStackEntry)
      }
    }

    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()

    compose.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(Route.TRIPS, nav.currentDestination?.route)
      assertNull(nav.previousBackStackEntry)
      assertEquals(0, submissions)
      assertEquals(0, ShadowToast.shownToastCount())
    }
  }

  @Test
  fun queuedPickerAndDiscardActionsCannotInterruptAnInFlightSave() {
    val gate = CompletableDeferred<Unit>()
    showTrip(gate = gate)
    openSuggestion()
    fillSuggestion()
    val form = compose.runOnIdle {
      ViewModelProvider(checkNotNull(nav.currentBackStackEntry))[
          SuggestionFormViewModel::class.java]
    }
    val picker = compose.onNodeWithTag(ActivityFormTestTags.PLACE).clickAction()
    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()
    val confirmDiscard = compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM).clickAction()
    compose.runOnIdle {
      form.submit()
      confirmDiscard()
      picker()
    }

    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
    compose.onNodeWithTag(PlacePickerTestTags.CANCEL).assertDoesNotExist()
    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).assertIsNotEnabled()
    gate.complete(Unit)
    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()
    assertConfirmationShownOnce()
  }

  private fun SemanticsNodeInteraction.clickAction(): () -> Boolean =
      checkNotNull(fetchSemanticsNode().config[SemanticsActions.OnClick].action)

  private fun setRestoredOrigin(form: NavBackStackEntry, origin: NavBackStackEntry) {
    assertSame(origin, nav.previousBackStackEntry)
    form.savedStateHandle[SUGGESTION_ORIGIN_KEY] = origin.id
    assertEquals(origin.id, form.savedStateHandle.get<String>(SUGGESTION_ORIGIN_KEY))
  }

  private fun restoreSuggestion(
      completion: SuggestionSubmission,
      replaceStack: Boolean = false,
      configureEntry: (NavBackStackEntry) -> Unit = {},
  ): SuggestionFormViewModel {
    val entry = navigateToSuggestion(replaceStack)
    entry.savedStateHandle[SUGGESTION_AUTHOR_KEY] = "member"
    configureEntry(entry)
    val factory = viewModelFactory {
      initializer {
        val handle = createSavedStateHandle()
        handle["completion"] = completion.name
        handle.storeDraft(SuggestionFields(name = "Persisted suggestion"))
        val trips =
            FakeTripRepository(
                trips = listOf(navigationTestTrip(tripId, tripName)),
                currentUserId = "member",
            )
        val session =
            SuggestionFormSession(auth, trips, entry.savedStateHandle.get(SUGGESTION_AUTHOR_KEY))
        SuggestionFormViewModel(suggestions, tripId, entry.activityFormTrip(), handle, session)
      }
    }
    return ViewModelProvider(entry, factory)[SuggestionFormViewModel::class.java]
  }

  private fun navigateToSuggestion(replaceStack: Boolean = false): NavBackStackEntry {
    val trip = navigationTestTrip(tripId, tripName)
    val zone = ZoneId.systemDefault()
    val arguments =
        ActivityFormTrip(
            trip.name,
            trip.startDate.toDate().toInstant().atZone(zone).toLocalDate(),
            trip.endDate.toDate().toInstant().atZone(zone).toLocalDate(),
        )
    nav.navigate(Route.newSuggestion(tripId, arguments)) {
      if (replaceStack) popUpTo(Route.TRIPS) { inclusive = true }
    }
    return checkNotNull(nav.currentBackStackEntry)
  }

  private fun pressBack() {
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
  }

  private fun assertConfirmationShownOnce() {
    compose.runOnIdle {
      assertEquals(text(R.string.suggestion_added), ShadowToast.getTextOfLatestToast())
      assertEquals(1, ShadowToast.shownToastCount())
    }
  }
}
