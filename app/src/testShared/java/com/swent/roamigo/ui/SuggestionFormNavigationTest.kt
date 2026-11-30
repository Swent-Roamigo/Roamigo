// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.model.trip.activity.SuggestionWithVote
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.navigation.Route
import com.swent.roamigo.ui.placepicker.PlacePickerTestTags
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.selectPlaceInPicker
import com.swent.roamigo.ui.trip.suggestion.SuggestionFormTags
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the production navigation graph on Robolectric and on CI devices. */
@RunWith(AndroidJUnit4::class)
class SuggestionFormNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val tripId = "trip #1"
  private val place = PlaceCandidate("market", "Time Out Market", "Lisbon")
  private val activities = FakeActivityRepository(currentUserId = "member")
  private val votes = InMemoryVoteRepository()
  private val results = mutableListOf<SuggestionWithVote>()
  private lateinit var nav: NavHostController

  private fun showTrip(ended: Boolean = false, readOnly: Boolean = false, fail: Boolean = false) {
    val trip = navigationTestTrip(tripId, "Lisbon & Porto", ended = ended)
    val auth =
        FakeAuthRepository(
            AuthenticatedUser("member", "Member", null, null),
            initiallySignedIn = true,
        )
    val places = FakePlaceRepository(search = { _, _ -> listOf(place) })
    val suggestions = SuggestionVoteRepository { id, suggestionId, draft ->
      if (fail) throw ActivityCreationException.Network()
      activities.createSuggestionWithVote(id, suggestionId, draft).also {
        results += it
        // Both Firestore readers see the documents from the same atomic write.
        votes.snapshots.value = Result.success(listOf(it.vote))
      }
    }
    compose.setContent {
      nav = rememberNavController()
      RoamigoTheme {
        TestRoamigoApp(
            authRepository = auth,
            friendRepository = FakeFriendRepository("member"),
            voteRepository = votes,
            destinationRepository = sampleDestinationRepository(),
            tripRepository = FakeTripRepository(trips = listOf(trip)),
            activities = activities,
            suggestionVoteRepository = suggestions,
            placeRepository = places,
            navController = nav,
        )
      }
    }
    compose.runOnIdle { nav.navigate(Route.tripDetails(tripId, readOnly = readOnly)) }
    compose.onNodeWithText(trip.name).assertIsDisplayed()
  }

  private fun text(id: Int) = compose.activity.getString(id)

  private fun openSuggestion() {
    compose.onNodeWithTag(C.Tag.trip_add_button).performClick()
    compose.onNodeWithText(text(R.string.trip_add_suggestion)).performClick()
    compose.onNodeWithTag(SuggestionFormTags.SCREEN).assertIsDisplayed()
  }

  private fun openPlacePicker() =
      compose.onNodeWithTag(SuggestionFormTags.PLACE).performScrollTo().performClick()

  private fun choosePlace() {
    openPlacePicker()
    compose.selectPlaceInPicker(place)
  }

  private fun submitMarketSuggestion() {
    openSuggestion()
    compose.onNodeWithTag(SuggestionFormTags.NAME).performTextInput("Visit the market")
    choosePlace()
    compose.onNodeWithTag(SuggestionFormTags.SUBMIT).performClick()
  }

  @Test
  fun successfulUnscheduledSubmissionReturnsToTheSamePlanAndShowsConfirmationOnce() {
    showTrip()
    val origin = compose.runOnIdle { nav.currentBackStackEntry }
    submitMarketSuggestion()

    val notice = text(R.string.suggestion_added)
    compose.waitUntil(5_000) {
      compose.onAllNodes(hasText(notice)).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithText(notice).assertIsDisplayed()
    compose.onNodeWithText(text(R.string.trip_details_tab)).assertIsSelected()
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
    assertEquals(listOf("YES", "NO"), pair.vote.options.map { it.uid })
    assertEquals(
        listOf(pair.activity),
        runBlocking { activities.observeActivities(tripId).first() },
    )

    // Opening and closing a fresh form re-enters the same trip without replaying the result.
    openSuggestion()
    compose.onNodeWithContentDescription(text(R.string.activity_form_close)).performClick()
    compose.onNodeWithText(text(R.string.trip_details_tab)).assertIsSelected()
    compose.onNodeWithText(notice).assertDoesNotExist()
    compose.runOnIdle { assertSame(origin, nav.currentBackStackEntry) }
  }

  @Test
  fun linkedVoteAcceptsAYesBallotThroughTheExistingVotesTab() {
    showTrip()
    submitMarketSuggestion()
    compose.onNodeWithText(text(R.string.trip_details_votes)).performClick()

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
    showTrip(fail = true)
    openSuggestion()
    compose.onNodeWithTag(SuggestionFormTags.NAME).performTextInput("Visit the market")
    compose
        .onNodeWithTag(SuggestionFormTags.DESCRIPTION)
        .performScrollTo()
        .performTextInput("Try the pastries")
    openPlacePicker()
    compose.onNodeWithTag(PlacePickerTestTags.CANCEL).performClick()
    compose.onNodeWithText("Visit the market").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Try the pastries").performScrollTo().assertIsDisplayed()
    choosePlace()
    compose.onNodeWithTag(SuggestionFormTags.SUBMIT).performClick()

    compose.onNodeWithText(text(R.string.suggestion_network)).assertIsDisplayed()
    compose.onNodeWithText(text(R.string.suggestion_retry)).assertIsDisplayed()
    compose.onNodeWithText(text(R.string.suggestion_added)).assertDoesNotExist()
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
}
