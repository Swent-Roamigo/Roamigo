// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.trip

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.connectivity.FakeConnectivityRepository
import com.swent.roamigo.model.photo.FakePhotoRepository
import com.swent.roamigo.model.sync.ConnectivityTripSyncRepository
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.ui.map.TripMapUiState
import com.swent.roamigo.ui.map.TripMapViewModel
import com.swent.roamigo.ui.map.TripMapViewport
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripSectionsTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

  private val owner = TripScopeOwner("trip", "trip:me:0", CreationExtras.Empty)
  private val clock = Clock.fixed(Instant.parse("2026-12-15T12:00:00Z"), ZoneId.of("Europe/Zurich"))

  private fun showHost(waitingForTrip: Boolean, error: TripMapUiState.Error?, onRetry: () -> Unit) {
    composeRule.setContent {
      TripSectionHost(
          owner = owner,
          selected = TripSection.Votes,
          waitingForTrip = waitingForTrip,
          tripError = error,
          onRetryTrip = onRetry,
          modifier = Modifier.testTag(HOST_TAG),
      ) { section ->
        Text("Section ${section.name}")
      }
    }
  }

  @Test
  fun aHostWaitingForTheTripShowsItsLoadingStateInsteadOfTheSection() {
    showHost(waitingForTrip = true, error = null, onRetry = {})

    composeRule
        .onNode(hasText("Loading trip…") and hasAnyAncestor(hasTestTag(HOST_TAG)))
        .assertIsDisplayed()
    composeRule.onNodeWithText("Section Votes").assertDoesNotExist()
  }

  @Test
  fun aHostWaitingForATripThatFailedToLoadOffersARetry() {
    var retries = 0
    showHost(waitingForTrip = true, error = TripMapUiState.Error("failed")) { retries++ }

    composeRule.onNodeWithText("Unable to load this trip. Please try again.").assertIsDisplayed()
    composeRule.onNodeWithText("Retry").performClick()

    composeRule.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun aHostThatIsNotWaitingShowsTheSelectedSection() {
    showHost(waitingForTrip = false, error = null, onRetry = {})

    composeRule.onNodeWithText("Section Votes").assertIsDisplayed()
    composeRule.onNodeWithTag(HOST_TAG).assertDoesNotExist()
  }

  @Test
  fun theVotesSectionAppliesItsModifier() {
    composeRule.setContent {
      TripVotes(
          tripId = "trip",
          userId = "me",
          readOnly = false,
          repository = InMemoryVoteRepository(),
          tripRepository = FakeTripRepository(),
          activityObservation = NoActivities,
          authorNames = emptyMap(),
          members = emptyMap(),
          isCurrentAccount = { true },
          canWrite = { true },
          onOpenVote = { _, _ -> },
          onCreateVote = {},
          highlightedVoteId = null,
          onHighlightedVoteVisible = null,
          clock = clock,
          modifier = Modifier.testTag(VOTES_TAG),
      )
    }

    composeRule.onNodeWithTag(VOTES_TAG).assertExists()
  }

  @Test
  fun thePlanSectionAppliesItsModifier() {
    val factory =
        TripMapViewModel.factory(
            tripId = "trip",
            tripRepository = FakeTripRepository(),
            activityRepository = FakeActivityRepository(),
            userRepository = FakeUserRepository(User("me", "Me", null)),
            photoRepository = FakePhotoRepository(composeRule.activity.cacheDir),
        )
    val connectivity = FakeConnectivityRepository()
    val shared =
        TripSharedState(
            model = ViewModelProvider(owner, factory)[TripMapViewModel::class.java],
            state = TripMapUiState.Loading,
            lastConfirmedAt = null,
            syncState = null,
            sync = TripSyncViewModel("trip", ConnectivityTripSyncRepository(connectivity)),
            sentConfirmation = null,
            connectivity = connectivity,
            today = LocalDate.now(clock),
            zone = clock.zone,
            readOnly = true,
            votesReadOnly = true,
        )
    composeRule.setContent {
      TripDetailSection(
          tripId = "trip",
          shared = shared,
          voteRepository = InMemoryVoteRepository(),
          weatherRepository = null,
          placePhotoRepository = null,
          onAddActivity = null,
          onSelectedDayChange = {},
          onOpenActivity = null,
          activityRemovals = null,
          onOpenVotes = {},
          activityRepository = FakeActivityRepository(),
          modifier = Modifier.testTag(PLAN_TAG),
      )
    }

    composeRule.onNodeWithTag(PLAN_TAG).assertExists()
  }

  @Test
  fun votesCanOnlyChangeForTheSignedInMemberOfALoadedOngoingTrip() {
    val auth =
        FakeAuthRepository(AuthenticatedUser("me", "Me", null, null), initiallySignedIn = true)
    val loaded = TripMapUiState.Loaded(sharedStateTrip(), TripMapViewport.None, emptyMap())

    assertTrue(hasVoteWriteAccess(loaded, auth, "me", fromHistory = false, clock))
    assertFalse(hasVoteWriteAccess(loaded, auth, "me", fromHistory = true, clock))
    assertFalse(hasVoteWriteAccess(loaded, auth, "friend", fromHistory = false, clock))
    val stranger =
        FakeAuthRepository(
            AuthenticatedUser("stranger", "Stranger", null, null),
            initiallySignedIn = true,
        )
    assertFalse(hasVoteWriteAccess(loaded, stranger, "stranger", fromHistory = false, clock))
    assertFalse(hasVoteWriteAccess(TripMapUiState.Loading, auth, "me", fromHistory = false, clock))
    assertFalse(
        hasVoteWriteAccess(TripMapUiState.Error("failed"), auth, "me", fromHistory = false, clock)
    )
  }

  @Test
  fun votesCannotChangeOnceTheTripHasEnded() {
    val auth =
        FakeAuthRepository(AuthenticatedUser("me", "Me", null, null), initiallySignedIn = true)
    val ended =
        TripMapUiState.Loaded(
            sharedStateTrip(end = Instant.parse("2026-12-01T12:00:00Z")),
            TripMapViewport.None,
            emptyMap(),
        )

    assertFalse(hasVoteWriteAccess(ended, auth, "me", fromHistory = false, clock))
  }

  private object NoActivities : TripActivityObservation {
    override val activityState = MutableStateFlow<TripActivityState>(TripActivityState.Loading)

    override fun retryActivities() = Unit
  }

  private companion object {
    const val HOST_TAG = "trip_section_host"
    const val VOTES_TAG = "trip_votes_section"
    const val PLAN_TAG = "trip_plan_section"
  }
}
