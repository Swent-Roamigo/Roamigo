// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.credentials.exceptions.ClearCredentialUnknownException
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.authentication.FakeCredentialManager
import com.swent.roamigo.model.destination.sampleDestination
import com.swent.roamigo.model.destination.sampleDestinationRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.authentication.AuthenticationScreenTestTags
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.creation.DatesScreenTestTags
import com.swent.roamigo.ui.trip.creation.components.CreateTripScaffoldTestTags
import com.swent.roamigo.ui.trip.creation.components.DateSummaryTestTags
import com.swent.roamigo.ui.trip.creation.components.DestinationCardTestTags
import com.swent.roamigo.ui.trip.creation.components.TripCalendarTestTags
import com.swent.roamigo.ui.trip.creation.searchSampleDestinations
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Checks that the screens are connected as intended and that Back returns to the right one. */
@RunWith(AndroidJUnit4::class)
class RoamigoAppTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
  private val repository = FakeTripRepository(currentUserId = "alex")
  private val friendStore = FakeFriendRepository.Store()
  private val friends = FakeFriendRepository("alex", friendStore)
  private val authRepository =
      FakeAuthRepository(AuthenticatedUser("alex", "Alex", null, null), initiallySignedIn = true)
  private val locations = FakeLocationRepository()
  private lateinit var credentialManager: FakeCredentialManager

  @Before
  fun setUp() {
    credentialManager = FakeCredentialManager(composeRule.activity)
    composeRule.setContent {
      RoamigoTheme {
        TestRoamigoApp(
            friendRepository = friends,
            userRepository =
                FakeUserRepository(User("alex", "Alex", null), listOf(User("bob", "Bob", null))),
            voteRepository = InMemoryVoteRepository(),
            destinationRepository = sampleDestinationRepository(),
            authRepository = authRepository,
            tripRepository = repository,
            credentialManager = credentialManager,
            locationRepository = locations,
        )
      }
    }
  }

  private fun waitForTag(tag: String) {
    composeRule.waitUntil { composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
  }

  private fun waitForTrips() {
    waitForTag(C.Tag.trips_screen)
  }

  private fun pressBack() {
    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
  }

  @Test
  fun profileBackArrowReturnsToTrips() {
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    waitForTag(C.Tag.profile_title)

    composeRule.onNodeWithTag(C.Tag.profile_back).performClick()

    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.onAllNodesWithTag(C.Tag.profile_title).assertCountEquals(0)
  }

  @Test
  fun signOutOpensAuthenticationAndBackDoesNotRestoreTrips() {
    waitForTrips()
    waitForTag(C.Tag.trips_profile_avatar)
    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    waitForTag(AuthenticationScreenTestTags.heading)
    composeRule.onNodeWithTag(AuthenticationScreenTestTags.heading).assertIsDisplayed()
    composeRule.onAllNodesWithTag(C.Tag.profile_title).assertCountEquals(0)
    composeRule.onAllNodesWithTag(C.Tag.trips_screen).assertCountEquals(0)
    assertNull(authRepository.getCurrentUser())
    pressBack()
    assertTrue(composeRule.activity.isFinishing)
  }

  @Test
  fun signOutOpensAuthenticationEvenWhenCredentialsCannotBeCleared() {
    credentialManager.clearFailure = ClearCredentialUnknownException("No provider")
    waitForTrips()
    waitForTag(C.Tag.trips_profile_avatar)
    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    waitForTag(AuthenticationScreenTestTags.heading)
    composeRule.runOnIdle {
      assertNull(authRepository.getCurrentUser())
      assertEquals(1, credentialManager.clearRequests)
    }
  }

  @Test
  fun signOutWhileSharingStopsEverySharingBeforeOpeningAuthentication() {
    locations.hasPermission = true
    runBlocking {
      locations.startSharing("lisbon")
      locations.startSharing("kyoto")
    }
    waitForTrips()
    waitForTag(C.Tag.trips_profile_avatar)
    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    waitForTag(AuthenticationScreenTestTags.heading)
    composeRule.onNodeWithTag(AuthenticationScreenTestTags.heading).assertIsDisplayed()
    composeRule.runOnIdle {
      assertNull(authRepository.getCurrentUser())
      assertTrue(locations.sharedTripIds.isEmpty())
      assertEquals(1, locations.stopAllSharingCalls)
      assertEquals(1, authRepository.signOutCalls)
    }
  }

  @Test
  fun signOutFailureStaysOnProfileAndAllowsRetry() {
    authRepository.signOutFailure = IllegalStateException("Technical details")
    waitForTrips()
    waitForTag(C.Tag.trips_profile_avatar)
    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_title).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.profile_log_out).assertIsEnabled()
    composeRule
        .onNodeWithText(
            composeRule.activity.getString(com.swent.roamigo.R.string.profile_sign_out_failed)
        )
        .assertIsDisplayed()
    composeRule.onAllNodesWithTag(AuthenticationScreenTestTags.heading).assertCountEquals(0)
    assertEquals("alex", authRepository.getCurrentUser()?.uid)
    composeRule.runOnIdle { authRepository.signOutFailure = null }
    composeRule.onNodeWithTag(C.Tag.profile_log_out).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_log_out_confirm).performClick()
    waitForTag(AuthenticationScreenTestTags.heading)
    assertNull(authRepository.getCurrentUser())
  }

  @Test
  fun profileOffersNoUnfinishedActions() {
    waitForTrips()
    waitForTag(C.Tag.trips_profile_avatar)
    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_title).assertIsDisplayed()
    composeRule.onAllNodes(isNotImplemented).assertCountEquals(0)
  }

  @Test
  fun existingSessionStartsOnTrips() {
    waitForTrips()

    composeRule.onAllNodesWithTag(C.Tag.permissions_title).assertCountEquals(0)
  }

  @Test
  fun avatarOpensProfileAndBackReturnsToTrips() {
    waitForTrips()
    waitForTag(C.Tag.trips_profile_avatar)

    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_title).assertIsDisplayed()

    pressBack()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
  }

  @Test
  fun tripsTabOnTheProfileReturnsToTrips() {
    waitForTrips()
    waitForTag(C.Tag.trips_profile_avatar)
    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()

    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.onAllNodesWithTag(C.Tag.profile_title).assertCountEquals(0)
  }

  @Test
  fun newTripOpensDestinationStepAndBackReturnsToTrips() {
    waitForTrips()

    composeRule.onNodeWithTag(C.Tag.trips_new_trip_button).performClick()
    composeRule.searchSampleDestinations()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsDisplayed()

    pressBack()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
  }

  @Test
  fun backButtonOnTheDestinationStepReturnsToTrips() {
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_new_trip_button).performClick()
    composeRule.searchSampleDestinations()

    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.BACK).performClick()

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.onAllNodesWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertCountEquals(0)
  }

  @Test
  fun closeButtonOnTheDestinationStepReturnsToTrips() {
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_new_trip_button).performClick()
    composeRule.searchSampleDestinations()

    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.CLOSE).performClick()

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.onAllNodesWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertCountEquals(0)
  }

  @Test
  fun leavingTheNewTripFormWithAChosenDestinationAsksBeforeDiscarding() {
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_new_trip_button).performClick()
    composeRule.searchSampleDestinations()
    composeRule
        .onNodeWithTag(DestinationCardTestTags.forDestination(sampleDestination("Lisbon").stableId))
        .performClick()

    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.CLOSE).performClick()
    composeRule.onNodeWithText("Discard this trip?").assertIsDisplayed()
    composeRule.onNodeWithText("Keep editing").performClick()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsDisplayed()

    pressBack()
    composeRule.onNodeWithTag(C.Tag.create_trip_discard_confirm).performClick()
    waitForTrips()
    composeRule.onAllNodesWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertCountEquals(0)
  }

  @Test
  fun leavingTheNewTripFormWithoutADestinationClosesWithoutAsking() {
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_new_trip_button).performClick()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsNotEnabled()

    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.CLOSE).performClick()

    // Nothing was chosen, so there is no draft to lose and no dialog.
    composeRule.onAllNodesWithTag(C.Tag.create_trip_discard_confirm).assertCountEquals(0)
    waitForTrips()
    composeRule.onAllNodesWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertCountEquals(0)
  }

  @Test
  fun datesBackPreservesDestinationsAndDatesAndCloseDiscardsDraft() {
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_new_trip_button).performClick()
    composeRule.searchSampleDestinations()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsNotEnabled()
    composeRule
        .onNodeWithTag(DestinationCardTestTags.forDestination(sampleDestination("Lisbon").stableId))
        .performClick()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).performClick()
    composeRule.onNodeWithTag(DatesScreenTestTags.SCREEN).assertIsDisplayed()
    // Picking a start date leaves the range waiting for its end date.
    composeRule
        .onNodeWithTag(TripCalendarTestTags.dayFor(LocalDate.now()))
        .performScrollTo()
        .performClick()
    composeRule.onAllNodesWithTag(DateSummaryTestTags.DATE_RANGE).assertCountEquals(0)

    pressBack()
    composeRule
        .onNodeWithTag(DestinationCardTestTags.forDestination(sampleDestination("Lisbon").stableId))
        .assertIsSelected()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).performClick()
    composeRule.onAllNodesWithTag(DateSummaryTestTags.DATE_RANGE).assertCountEquals(0)
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.CLOSE).performClick()
    composeRule.onNodeWithTag(C.Tag.create_trip_discard_confirm).performClick()
    waitForTrips()

    composeRule.onNodeWithTag(C.Tag.trips_new_trip_button).performClick()
    composeRule.searchSampleDestinations()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsNotEnabled()
  }

  @Test
  fun creationReturnsToRefreshedTripsAndNextDraftStartsEmpty() {
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_new_trip_button).performClick()
    composeRule.searchSampleDestinations()
    composeRule
        .onNodeWithTag(DestinationCardTestTags.forDestination(sampleDestination("Lisbon").stableId))
        .performClick()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).performClick()
    composeRule
        .onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION)
        .assertIsEnabled()
        .performClick()
    waitForTag("trip_ready")
    composeRule.onNodeWithText("Open trip detail").performScrollTo().performClick()
    waitForTag("itinerary_screen")
    composeRule.onAllNodesWithTag(DatesScreenTestTags.SCREEN).assertCountEquals(0)
    pressBack()
    waitForTag(C.Tag.trips_main_trip_card)

    // Returning through another screen must not replay the completed creation navigation.
    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    waitForTag(C.Tag.profile_title)
    pressBack()
    composeRule.waitUntil { composeRule.onNodeWithTag(C.Tag.trips_main_trip_card).isDisplayed() }
    composeRule.onNodeWithTag(C.Tag.trips_main_trip_card).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trips_new_trip_button).performClick()
    composeRule.searchSampleDestinations()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).assertIsNotEnabled()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.CLOSE).performClick()
    composeRule.waitUntil {
      composeRule.onNodeWithTag(C.Tag.trips_screen).isDisplayed() &&
          composeRule
              .onAllNodesWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION)
              .fetchSemanticsNodes()
              .isEmpty()
    }
    composeRule.waitForIdle()
    pressBack()
    composeRule.waitUntil { composeRule.activity.isFinishing }
    assertTrue(composeRule.activity.isFinishing)
  }

  @Test
  fun backToMyTripsAfterCreatingATripShowsTheNewTripOnTripsHome() {
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_new_trip_button).performClick()
    composeRule.searchSampleDestinations()
    composeRule
        .onNodeWithTag(DestinationCardTestTags.forDestination(sampleDestination("Lisbon").stableId))
        .performClick()
    composeRule.onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION).performClick()
    composeRule
        .onNodeWithTag(CreateTripScaffoldTestTags.PRIMARY_ACTION)
        .assertIsEnabled()
        .performClick()
    waitForTag("trip_ready")

    composeRule.onNodeWithText("Back to my trips").performScrollTo().performClick()

    waitForTag(C.Tag.trips_main_trip_card)
    composeRule.onAllNodesWithTag("trip_ready").assertCountEquals(0)
    // The card is the trip that was just created, not a stale or other trip.
    composeRule
        .onNodeWithTag(C.Tag.trips_main_trip_card)
        .assertTextContains("Lisbon", substring = true)
  }

  @Test
  fun backFromTripsLeavesTheAppInsteadOfShowingPermissionsAgain() {
    waitForTrips()

    pressBack()

    assertTrue(composeRule.activity.isFinishing)
  }

  @Test
  fun historyOpensFromTripsAndBackReturnsToTrips() {
    waitForTrips()
    waitForTag(C.Tag.trips_history_button)

    composeRule.onNodeWithTag(C.Tag.trips_history_button).performClick()

    waitForTag(C.Tag.trip_history_screen)

    composeRule.onNodeWithTag(C.Tag.trip_history_empty).assertIsDisplayed()

    // Back button in the screen.
    composeRule.onNodeWithTag(C.Tag.trip_history_back).performClick()

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()

    // Open history again and test Android system Back.
    composeRule.onNodeWithTag(C.Tag.trips_history_button).performClick()

    waitForTag(C.Tag.trip_history_screen)

    pressBack()

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
  }

  @Test
  fun completedTripOpensDetailsAndBackReturnsToHistory() {
    runBlocking {
      repository.createTrip(
          "past-trip",
          TripDraft(
              name = "Summer in Italy",
              destinations = listOf(TripLocation(41.9, 12.5, "Rome")),
              startDate = Instant.parse("2020-06-05T00:00:00Z"),
              endDate = Instant.parse("2020-06-12T00:00:00Z"),
              flexibleDates = false,
              travelMode = TravelMode.SOLO,
              travelerCount = 1,
          ),
      )
    }

    waitForTrips()
    waitForTag(C.Tag.trips_history_button)

    composeRule.onNodeWithTag(C.Tag.trips_history_button).performClick()

    val cardTag = C.Tag.trip_history_card_prefix + "past-trip"
    waitForTag(cardTag)

    composeRule.onNodeWithTag(cardTag).performClick()

    waitForTag("itinerary_screen")
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithText("Summer in Italy").fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.onNodeWithText("Summer in Italy").assertIsDisplayed()

    pressBack()

    waitForTag(C.Tag.trip_history_screen)
    composeRule.onNodeWithTag(cardTag).assertIsDisplayed()
  }

  @Test
  fun tripsTabOnTripHistoryReturnsToTripsAndBackLeavesTheApp() {
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_history_button).performClick()
    waitForTag(C.Tag.trip_history_screen)

    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()

    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).assertIsSelected()
    composeRule.onAllNodesWithTag(C.Tag.trip_history_screen).assertCountEquals(0)

    pressBack()

    composeRule.waitUntil { composeRule.activity.isFinishing }
    assertTrue(composeRule.activity.isFinishing)
  }

  @Test
  fun friendsTabOnTripsOpensFriendsAndBackReturnsToTrips() {
    waitForTrips()

    // Open Friends using the bottom navigation bar.
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()

    // Verify that Friends is displayed and selected.
    waitForTag(C.Tag.friends_screen)
    composeRule.onNodeWithTag(C.Tag.friends_screen).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).assertIsSelected()

    // Verify that Android Back returns to Trips.
    pressBack()
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
  }

  @Test
  fun friendsTabOnProfileOpensFriendsAndBackReturnsToTrips() {
    waitForTrips()

    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    waitForTag(C.Tag.profile_title)

    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()

    waitForTag(C.Tag.friends_screen)
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).assertIsSelected()

    pressBack()

    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
  }

  @Test
  fun friendsTabOnTripHistoryOpensFriendsAndBackReturnsToTrips() {
    waitForTrips()

    composeRule.onNodeWithTag(C.Tag.trips_history_button).performClick()
    waitForTag(C.Tag.trip_history_screen)

    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()

    waitForTag(C.Tag.friends_screen)
    composeRule.onNodeWithTag(C.Tag.friends_screen).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).assertIsSelected()

    pressBack()

    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
  }

  @Test
  fun tripsTabOnFriendsReturnsToTrips() {
    waitForTrips()

    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()
    waitForTag(C.Tag.friends_screen)

    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()

    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.onAllNodesWithTag(C.Tag.friends_screen).assertCountEquals(0)
  }

  @Test
  fun friendsTabDisplaysInjectedRepositoryDataAndLiveRemoval() {
    val bob = FakeFriendRepository("bob", friendStore)
    val request = runBlocking {
      val request = bob.sendFriendRequest("alex")
      friends.acceptFriendRequest("bob", request.uid)
      request
    }
    waitForTrips()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()
    composeRule.onNodeWithText("Bob").assertIsDisplayed()

    composeRule.runOnIdle { runBlocking { bob.removeFriend("alex", request.uid) } }
    composeRule.onNodeWithTag(C.Tag.friends_empty_state).assertIsDisplayed()
    composeRule.onNodeWithText("Bob").assertDoesNotExist()
  }

  @Test
  fun friendsDoesNotExposeGlobalPhotos() {
    waitForTrips()

    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()
    waitForTag(C.Tag.friends_screen)
    composeRule.onNodeWithTag(C.Tag.trips_navigation_map).assert(isNotImplemented.not())

    composeRule.onNodeWithTag(C.Tag.trips_navigation_photos).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.friends_screen).assertIsDisplayed()
  }
}
