// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.destination.sampleDestinationRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.location.FakeLocationRepository
import com.swent.roamigo.model.notification.FakeNotificationRepository
import com.swent.roamigo.model.notification.Notification
import com.swent.roamigo.model.notification.NotificationEvent
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.TripPlanRead
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.ActivitySnapshot
import com.swent.roamigo.model.trip.activity.ActivitySnapshotSource
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.model.trip.activity.newSuggestionPair
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.trip.voting.Vote
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteSnapshot
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.navigation.HIGHLIGHTED_VOTE_ID_ARG
import com.swent.roamigo.ui.navigation.Route
import com.swent.roamigo.ui.navigation.isReadOnly
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.place
import com.swent.roamigo.ui.trip.activity.ActivityFormTestTags
import com.swent.roamigo.ui.trip.itinerary.ItineraryViewModel
import com.swent.roamigo.ui.trip.suggestion.SuggestionFields
import com.swent.roamigo.ui.trip.suggestion.SuggestionFormViewModel
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class VotesNavigationTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
  private val tripId = "trip #1"
  private val tripName = "Lisbon & Porto / 2026?"
  private val voteNotificationId = "vote-entry"
  private val vote =
      Vote(
          "vote #1",
          tripId,
          "Dinner?",
          listOf(VoteOption("a", "Market"), VoteOption("b", "Restaurant")),
          "owner",
          VoteStatus.OPEN,
          Timestamp(1, 0),
          null,
          null,
      )
  private val repository =
      InMemoryVoteRepository(
          listOf(vote, vote.copy(tripId = "other", question = "Other trip vote?"))
      )
  private val activityReadFailure = MutableStateFlow<TripReadResult<Nothing>?>(null)
  private val activityPayload = MutableStateFlow<List<Activity>>(emptyList())
  private val activities = FakeActivityRepository(currentUserId = "member")
  private val activitySource =
      object : ActivityRepository by activities {
        override fun observeActivitySnapshots(tripId: String) =
            activityPayload.combine(activityReadFailure) { items, failure ->
              failure
                  ?: TripReadResult.ServerConfirmed(
                      ActivitySnapshot(
                          items.filter { it.tripId == tripId },
                          ActivitySnapshotSource.SERVER_CONFIRMED,
                      )
                  )
            }
      }
  private val voteProvenance = MutableStateFlow(VoteSnapshotSource.SERVER_CONFIRMED)
  private val confirmedMembers = MutableStateFlow<Set<String>?>(null)
  private val voteSource =
      object : VoteRepository by repository {
        override fun observeConfirmedMemberIds(tripId: String) = confirmedMembers

        override fun observeVoteSnapshots(tripId: String) =
            repository.observeVotes(tripId).map { VoteSnapshot(it, voteProvenance.value) }
      }
  private val auth =
      FakeAuthRepository(
          AuthenticatedUser("member", "Member", null, null),
          initiallySignedIn = true,
      )
  private lateinit var navController: NavHostController
  private val inboxRepository = FakeNotificationRepository()
  private var navigationLifecycleOwner: LifecycleOwner? = null

  private fun showApp(tripRepository: TripRepository, authRepository: AuthRepository = auth) {
    composeRule.setContent {
      navController = rememberNavController()
      CompositionLocalProvider(
          LocalLifecycleOwner provides (navigationLifecycleOwner ?: LocalLifecycleOwner.current)
      ) {
        RoamigoTheme {
          TestRoamigoApp(
              friendRepository = FakeFriendRepository("member"),
              userRepository = FakeUserRepository(User("member", "Member", null)),
              voteRepository = voteSource,
              destinationRepository = sampleDestinationRepository(),
              tripRepository = tripRepository,
              activityRepository = activitySource,
              suggestionVoteRepository = activities,
              notificationRepository = inboxRepository,
              authRepository = authRepository,
              navController = navController,
              locationRepository = FakeLocationRepository(),
          )
        }
      }
    }
  }

  private fun openVotes(
      historical: Boolean = false,
      authRepository: AuthRepository = auth,
      expectedTitle: String = vote.question,
  ) {
    val now = Instant.now().epochSecond
    val trip = navigationTestTrip(tripId, tripName, ended = historical)
    val otherTrip =
        trip.copy(
            uid = "other",
            name = "Other trip",
            startDate = Timestamp(now + 86400, 0),
            endDate = Timestamp(now + 172800, 0),
            status = TripStatus.PLANNED,
        )
    showApp(FakeTripRepository(trips = listOf(trip, otherTrip)), authRepository)
    if (historical) {
      composeRule.onNodeWithTag(C.Tag.trips_history_button).performClick()
      val cardTag = C.Tag.trip_history_card_prefix + tripId
      composeRule.waitUntil {
        composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isNotEmpty()
      }
      composeRule.onNodeWithTag(cardTag).performClick()
      composeRule.onNodeWithText("Votes").performClick()
      composeRule.onNodeWithText(expectedTitle).assertIsDisplayed()
      return
    }
    composeRule.waitUntil {
      composeRule.onAllNodesWithTag(C.Tag.trips_main_trip_card).fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag(C.Tag.trips_main_trip_card).performClick()
    composeRule.onNodeWithText("Votes").performClick()
    composeRule.onNodeWithText(expectedTitle).assertIsDisplayed()
  }

  @Test
  fun notificationHighlightsTheExactOlderVoteAndMarksOnlyThatEntryRead() {
    val newer = vote.copy(uid = "newer", question = "Lunch?", creationTime = Timestamp(2, 0))
    runBlocking { repository.createVote(newer) }
    val trips = FakeTripRepository(trips = listOf(navigationTestTrip(tripId, tripName)))
    openInboxWithVote(vote.uid, trips)
    composeRule.runOnIdle {
      val entry = inboxRepository.entries.value.single()
      inboxRepository.entries.value = listOf(entry, entry.copy(uid = "other-entry"))
    }
    openInboxEntry()

    composeRule.onNodeWithText(label(R.string.trip_details_votes)).assertIsSelected()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS_FOR_VOTE, navController.currentDestination?.route)
      assertEquals(tripId, navController.currentBackStackEntry?.arguments?.getString("tripId"))
      assertEquals(
          vote.uid,
          navController.currentBackStackEntry?.arguments?.getString(HIGHLIGHTED_VOTE_ID_ARG),
      )
    }
    val highlightedQuestion =
        composeRule.onNode(hasText(vote.question) and hasAnyAncestor(highlightedVote()))
    highlightedQuestion.assertIsDisplayed()
    val newerQuestion = composeRule.onNodeWithText(newer.question).assertIsDisplayed()
    assertTrue(
        highlightedQuestion.fetchSemanticsNode().boundsInRoot.top <
            newerQuestion.fetchSemanticsNode().boundsInRoot.top
    )
    composeRule.onNodeWithTag(C.Tag.voteAction(vote.uid)).assertHasClickAction()
    assertVoteNotificationRead()
    assertFalse(inboxRepository.entries.value.single { it.uid == "other-entry" }.isRead)

    composeRule.onNodeWithContentDescription(label(R.string.trip_details_back)).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
  }

  @Test
  fun voteRouteWithoutNotificationContextStillOpensTheHighlightedVote() {
    showApp(FakeTripRepository(trips = listOf(navigationTestTrip(tripId, tripName))))
    composeRule.runOnIdle { navController.navigate(Route.tripDetailsForVote(tripId, vote.uid)) }

    composeRule
        .onNode(hasText(vote.question) and hasAnyAncestor(highlightedVote()))
        .assertIsDisplayed()
    assertTrue(inboxRepository.writes.isEmpty())
  }

  @Test
  fun suggestionReturnsToNotificationTripWithoutMarkingTheHighlightedVoteRead() {
    repository.snapshots.value = Result.success(emptyList())
    openVoteFromInbox(vote.uid)
    composeRule.onNodeWithText(label(R.string.vote_not_found)).assertIsDisplayed()
    assertVoteNotificationUnread()
    val origin = composeRule.runOnIdle { navController.currentBackStackEntry }
    composeRule.onNodeWithText(label(R.string.trip_details_tab)).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_add_button).performClick()
    composeRule.onNodeWithText(label(R.string.trip_add_suggestion)).performClick()
    composeRule.runOnIdle {
      val form =
          ViewModelProvider(checkNotNull(navController.currentBackStackEntry))[
              SuggestionFormViewModel::class.java]
      form.edit { SuggestionFields("See the market", place) }
      repository.snapshots.value = Result.success(listOf(vote))
    }
    composeRule.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()

    composeRule.onNodeWithText(label(R.string.trip_details_votes)).assertIsSelected()
    composeRule
        .onNode(hasText(vote.question) and hasAnyAncestor(highlightedVote()))
        .assertIsDisplayed()
    composeRule.runOnIdle { assertSame(origin, navController.currentBackStackEntry) }
    assertVoteNotificationUnread()

    composeRule.onNodeWithText(label(R.string.trip_details_votes)).performClick()
    assertVoteNotificationRead()
  }

  @Test
  fun queuedVoteVisibilityReportDoesNotMarkReadAfterSuggestionReturnSuppressesIt() {
    val host =
        object : LifecycleOwner {
          override val lifecycle = LifecycleRegistry(this)
        }
    composeRule.runOnUiThread { host.lifecycle.currentState = Lifecycle.State.RESUMED }
    navigationLifecycleOwner = host
    repository.snapshots.value = Result.success(emptyList())
    openVoteFromInbox(vote.uid)
    composeRule.onNodeWithText(label(R.string.vote_not_found)).assertIsDisplayed()
    val origin = composeRule.runOnIdle { checkNotNull(navController.currentBackStackEntry) }

    composeRule.runOnIdle {
      host.lifecycle.currentState = Lifecycle.State.STARTED
      repository.snapshots.value = Result.success(listOf(vote))
    }
    composeRule
        .onNode(hasText(vote.question) and hasAnyAncestor(highlightedVote()))
        .assertIsDisplayed()
    assertVoteNotificationUnread()

    // Apply the return marker before the existing observer sees RESUMED, with no new UI frame.
    composeRule.mainClock.autoAdvance = false
    try {
      composeRule.runOnUiThread {
        origin.savedStateHandle[SUGGESTION_RETURN_KEY] = true
        host.lifecycle.currentState = Lifecycle.State.RESUMED
      }
    } finally {
      composeRule.mainClock.autoAdvance = true
    }

    composeRule.runOnIdle { assertVoteNotificationUnread() }
    composeRule.onNodeWithText(label(R.string.trip_details_votes)).performClick()
    assertVoteNotificationRead()
  }

  @Test
  fun notificationTapIsIgnoredAfterAccountSwitchBeforeAuthObserverCatchesUp() {
    val observedAccount = MutableStateFlow(auth.getCurrentUser())
    val delayedAuth =
        object : AuthRepository by auth {
          override fun observeCurrentUser() = observedAccount
        }
    val trips = FakeTripRepository(trips = listOf(navigationTestTrip(tripId, tripName)))
    openInboxWithVote(vote.uid, trips, authRepository = delayedAuth)

    val nextAccount = AuthenticatedUser("other", "Other", null, null)
    composeRule.runOnIdle { auth.setCurrentAccount(nextAccount) }
    openInboxEntry()

    composeRule.runOnIdle {
      assertEquals(Route.NOTIFICATIONS, navController.currentDestination?.route)
      observedAccount.value = nextAccount
    }
    composeRule.onNodeWithTag(C.Tag.notifications_screen).assertDoesNotExist()
    assertVoteNotificationUnread()
  }

  @Test
  fun missingNotifiedVoteShowsFeedbackAndKeepsOtherVotesAccessible() {
    openVoteFromInbox("deleted")

    composeRule.onNodeWithText(label(R.string.vote_not_found)).assertIsDisplayed()
    composeRule.onNode(highlightedVote()).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.voteAction(vote.uid)).assertHasClickAction()
    assertVoteNotificationUnread()
  }

  @Test
  fun cachedMissingNotificationRetriesAndFindsTheExactVote() {
    val target = vote.copy(uid = "uncached-target", question = "Found after retry?")
    voteProvenance.value = VoteSnapshotSource.CACHED
    openVoteFromInbox(target.uid)
    composeRule.onNodeWithText(label(R.string.vote_notification_unconfirmed)).assertIsDisplayed()
    composeRule.onNodeWithText(label(R.string.vote_not_found)).assertDoesNotExist()
    assertVoteNotificationUnread()
    val previousObservations = repository.observedTrips.size
    composeRule.onNodeWithText(label(R.string.vote_retry)).performClick()
    composeRule.runOnIdle {
      assertTrue(repository.observedTrips.size > previousObservations)
      voteProvenance.value = VoteSnapshotSource.SERVER_CONFIRMED
      repository.snapshots.value = Result.success(listOf(vote, target))
    }
    composeRule.onNodeWithTag(C.Tag.voteAction(target.uid)).performClick()
    dialogText(target.question).assertIsDisplayed()
    assertVoteNotificationRead()
  }

  @Test
  fun unavailableNotifiedTripOffersRetryAndBack() {
    openVoteFromInbox(vote.uid, tripAvailable = false)

    composeRule.onNodeWithText(label(R.string.itinerary_trip_not_found)).assertIsDisplayed()
    composeRule.onNodeWithText(label(R.string.vote_retry)).assertHasClickAction()
    composeRule.onNodeWithText(vote.question).assertDoesNotExist()
    assertVoteNotificationUnread()
    composeRule.onNodeWithContentDescription(label(R.string.trip_details_back)).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
  }

  @Test
  fun notificationTripLoadFailureShowsRetryAndRecoversToTheHighlightedVote() {
    val trips = listOf(navigationTestTrip(tripId, tripName))
    val tripLookupFails = MutableStateFlow(false)
    val delegate = FakeTripRepository(trips = trips)
    val tripRepository =
        object : TripRepository by delegate {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            if (tripLookupFails.value) throw IOException("Trip lookup unavailable")
            return delegate.readTripPlan(tripId)
          }
        }
    openInboxWithVote(vote.uid, tripRepository)
    composeRule.runOnIdle { tripLookupFails.value = true }
    openInboxEntry()

    val error = composeRule.onNodeWithText(label(R.string.trip_map_trip_load_error))
    error.assertIsDisplayed()
    composeRule.onNodeWithText(label(R.string.itinerary_trip_not_found)).assertDoesNotExist()
    composeRule.onNodeWithText(vote.question).assertDoesNotExist()
    assertVoteNotificationUnread()

    composeRule.runOnIdle { tripLookupFails.value = false }
    composeRule.onNodeWithText(label(R.string.vote_retry)).performClick()

    error.assertDoesNotExist()
    composeRule
        .onNode(hasText(vote.question) and hasAnyAncestor(highlightedVote()))
        .assertIsDisplayed()
    assertVoteNotificationRead()
  }

  @Test
  fun notificationShowsTripLoadingUntilTheVoteCanBeOpened() {
    val trips = listOf(navigationTestTrip(tripId, tripName))
    val allowTripLookup = CompletableDeferred<Unit>()
    val holdTripLookup = MutableStateFlow(false)
    val delegate = FakeTripRepository(trips = trips)
    val tripRepository =
        object : TripRepository by delegate {
          override suspend fun readTripPlan(tripId: String): TripPlanRead {
            if (holdTripLookup.value) allowTripLookup.await()
            return delegate.readTripPlan(tripId)
          }
        }
    openInboxWithVote(vote.uid, tripRepository)
    composeRule.runOnIdle { holdTripLookup.value = true }
    openInboxEntry()

    composeRule.onNodeWithText(label(R.string.trip_map_trip_loading)).assertIsDisplayed()
    composeRule.onNodeWithText(vote.question).assertDoesNotExist()
    assertVoteNotificationUnread()

    allowTripLookup.complete(Unit)
    composeRule
        .onNode(hasText(vote.question) and hasAnyAncestor(highlightedVote()))
        .assertIsDisplayed()
    assertVoteNotificationRead()
  }

  private fun openVoteFromInbox(voteId: String, tripAvailable: Boolean = true) {
    val trips = if (tripAvailable) listOf(navigationTestTrip(tripId, tripName)) else emptyList()
    openInboxWithVote(voteId, FakeTripRepository(trips = trips, currentUserId = "member"))
    openInboxEntry()
  }

  private fun openInboxWithVote(
      voteId: String,
      tripRepository: TripRepository,
      authRepository: AuthRepository = auth,
  ) {
    inboxRepository.entries.value =
        listOf(
            Notification(
                voteNotificationId,
                "member",
                NotificationEvent.TripVoteCreated(tripId, voteId),
                Instant.EPOCH,
                false,
            )
        )
    showApp(tripRepository, authRepository)
    composeRule.onNodeWithTag(C.Tag.trips_profile_avatar).performClick()
    composeRule.onNodeWithTag(C.Tag.profile_notifications_row).performScrollTo().performClick()
  }

  private fun openInboxEntry() {
    composeRule.onNodeWithTag(C.Tag.notifications_row_prefix + voteNotificationId).performClick()
  }

  private fun assertVoteNotificationRead() {
    composeRule.waitUntil {
      inboxRepository.entries.value.any { it.uid == voteNotificationId && it.isRead }
    }
    assertEquals(listOf(voteNotificationId), inboxRepository.writes)
  }

  private fun assertVoteNotificationUnread() {
    assertFalse(inboxRepository.entries.value.single { it.uid == voteNotificationId }.isRead)
    assertTrue(inboxRepository.writes.isEmpty())
  }

  private fun highlightedVote() =
      SemanticsMatcher.expectValue(
          SemanticsProperties.StateDescription,
          label(R.string.vote_from_notification),
      )

  private fun label(id: Int) = composeRule.activity.getString(id)

  @Test
  fun historicalTripLetsMembersReadAnOpenVoteWithoutSubmitting() {
    openVotes(historical = true)

    composeRule.onNodeWithText("New vote").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.voteAction(vote.uid)).performScrollTo().performClick()

    composeRule.runOnIdle {
      val entry = navController.currentBackStackEntry
      assertEquals(Route.VOTE, entry?.destination?.route)
      assertEquals(tripId, entry?.arguments?.getString("tripId"))
    }
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithText("Market").fetchSemanticsNodes().size == 1
    }
    composeRule.onNodeWithText("Market").assertIsNotEnabled()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.onNodeWithText("Back").performClick()
    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
  }

  @Test
  fun backFromHistoricalTripVotesReturnsToHistory() {
    openVotes(historical = true)

    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }

    composeRule.onNodeWithTag(C.Tag.trip_history_screen).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_history_card_prefix + tripId).assertIsDisplayed()
    composeRule.onNodeWithText(vote.question).assertDoesNotExist()
  }

  private fun dialogText(text: String) =
      composeRule.onNode(hasText(text) and hasAnyAncestor(hasTestTag(C.Tag.vote_dialog)))

  private fun assertCounts(a: Int, b: Int) {
    composeRule
        .onNodeWithTag(C.Tag.voteCount(vote.uid, "a"), useUnmergedTree = true)
        .assertTextEquals(
            composeRule.activity.resources.getQuantityString(R.plurals.vote_count, a, a)
        )
    composeRule
        .onNodeWithTag(C.Tag.voteCount(vote.uid, "b"), useUnmergedTree = true)
        .assertTextEquals(
            composeRule.activity.resources.getQuantityString(R.plurals.vote_count, b, b)
        )
  }

  @Test
  fun cancellingCardCloseReturnsToListAndVoteStillOpensNormalDialog() {
    repository.snapshots.value = Result.success(listOf(vote.copy(createdByUserId = "member")))
    openVotes()
    composeRule.onNodeWithText("Close vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertExists()
    composeRule.onNodeWithText("Keep it open").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertDoesNotExist()
    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
    composeRule.onNodeWithText("Vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertIsDisplayed()
    dialogText("Close vote").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertDoesNotExist()
    dialogText("Market").performClick()
    composeRule.onNodeWithText("Submit vote").performClick()
    composeRule.onNodeWithText("Change vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(
          VoteStatus.OPEN,
          repository.snapshots.value.getOrThrow().single { it.tripId == tripId }.status,
      )
    }
  }

  @Test
  fun creatorClosesFromCardAndListUpdatesWithoutRefresh() {
    val finalSource = repository.finalBallotSource(tripId, vote.uid)
    finalSource.value = Result.success(VoteSnapshotSource.CACHED)
    repository.snapshots.value = Result.success(listOf(vote.copy(createdByUserId = "member")))
    openVotes()
    composeRule.onNodeWithText("Close vote").assertIsDisplayed().performClick()
    composeRule.onNodeWithText("Close “${vote.question}” now?").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.vote_close_confirm).performClick()
    composeRule.onNodeWithText("Close vote").assertDoesNotExist()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertDoesNotExist()
    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
    composeRule.onNodeWithText("Vote closed · loading results…").assertIsDisplayed()
    composeRule.onNodeWithText("Vote closed · no votes").assertDoesNotExist()
    composeRule.runOnIdle {
      finalSource.value = Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
    }
    composeRule.onNodeWithText("Vote closed · no votes").assertIsDisplayed()
    composeRule.onNodeWithText("Vote").assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(
          VoteStatus.CLOSED,
          repository.snapshots.value.getOrThrow().single { it.tripId == tripId }.status,
      )
      assertEquals(1, repository.activeBallotObservers[vote.uid])
    }
  }

  @Test
  fun detailTabFromVotesReturnsToSelectedTripAndBackReturnsToTrips() {
    openVotes()

    composeRule.onNodeWithText("Plan").performClick()

    composeRule.onNodeWithTag("itinerary_screen").assertIsDisplayed()
    composeRule.onNodeWithText(tripName).assertIsDisplayed()
    composeRule.onNodeWithText("Plan").assertIsSelected()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, navController.currentBackStackEntry?.destination?.route)
      assertEquals(tripId, navController.currentBackStackEntry?.arguments?.getString("tripId"))
      // The Votes listener is released; the remaining one counts the Plan's waiting suggestions.
      assertEquals(listOf(tripId, tripId), repository.observedTrips)
      assertEquals(1, repository.activeObservers)
    }

    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
  }

  @Test
  fun globalFriendsFromTripVotesReturnsToTripsOnBack() {
    openVotes()

    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()
    composeRule.onNodeWithTag(C.Tag.friends_screen).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).assertIsSelected()

    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.onNodeWithText(vote.question).assertDoesNotExist()
  }

  @Test
  fun globalTripsFromTripVotesReturnsToTrips() {
    openVotes()

    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.onNodeWithText(vote.question).assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(Route.TRIPS, navController.currentBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun expiredSessionOpeningTripDetailsRedirectsToAuthentication() {
    openVotes()

    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.runOnIdle { auth.signOut() }
    composeRule.onNodeWithTag(C.Tag.trips_main_trip_card).performClick()

    composeRule
        .onNodeWithTag(com.swent.roamigo.ui.authentication.AuthenticationScreenTestTags.heading)
        .assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.AUTHENTICATION, navController.currentBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun membersOpensFromTheHeaderAndBackReturnsToThePlan() {
    openVotes()

    composeRule.onNodeWithText("Plan").performClick()
    composeRule.onNodeWithTag(C.Tag.trip_member_avatars).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_members_screen).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_members_back).performClick()
    composeRule.onNodeWithTag("itinerary_screen").assertIsDisplayed()
  }

  @Test
  fun backTappedTwiceDuringTheExitOnlyLeavesTheMembersScreen() {
    openVotes()
    composeRule.onNodeWithText("Plan").performClick()
    composeRule.onNodeWithTag(C.Tag.trip_member_avatars).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_members_screen).assertIsDisplayed()

    // Hold the exit animation so the second tap reaches the screen that is already leaving.
    composeRule.mainClock.autoAdvance = false
    repeat(2) { composeRule.onNodeWithTag(C.Tag.trip_members_back).performClick() }
    composeRule.mainClock.autoAdvance = true

    composeRule.onNodeWithTag("itinerary_screen").assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, navController.currentBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun backTappedTwiceDuringTheExitOnlyLeavesTheHistory() {
    openVotes()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_history_button).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_history_back).assertIsDisplayed()

    composeRule.mainClock.autoAdvance = false
    repeat(2) { composeRule.onNodeWithTag(C.Tag.trip_history_back).performClick() }
    composeRule.mainClock.autoAdvance = true

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.TRIPS, navController.currentBackStackEntry?.destination?.route)
    }
  }

  /** The system Back gesture or button, pressed [times] times while the exit is still running. */
  private fun systemBackDuringTheExit(times: Int = 2) {
    composeRule.mainClock.autoAdvance = false
    repeat(times) {
      composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
    }
    composeRule.mainClock.autoAdvance = true
  }

  @Test
  fun systemBackPressedTwiceDuringTheExitOnlyLeavesTheMembersScreen() {
    openVotes()
    composeRule.onNodeWithText("Plan").performClick()
    composeRule.onNodeWithTag(C.Tag.trip_member_avatars).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_members_screen).assertIsDisplayed()

    systemBackDuringTheExit()

    composeRule.onNodeWithTag("itinerary_screen").assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, navController.currentBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun systemBackPressedTwiceDuringTheExitOnlyLeavesTheHistory() {
    openVotes()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_history_button).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_history_back).assertIsDisplayed()

    systemBackDuringTheExit()

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.TRIPS, navController.currentBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun systemBackPressedTwiceDuringTheExitOnlyLeavesTheNewVote() {
    openVotes()
    composeRule.onNodeWithText("New vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_question).assertIsDisplayed()

    systemBackDuringTheExit()

    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, navController.currentBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun cancelTappedTwiceDuringTheExitOnlyLeavesTheNewVote() {
    openVotes()
    composeRule.onNodeWithText("New vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_question).assertIsDisplayed()

    composeRule.mainClock.autoAdvance = false
    repeat(2) { composeRule.onNodeWithContentDescription("Close").performClick() }
    composeRule.mainClock.autoAdvance = true

    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, navController.currentBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun systemBackStillLeavesOneScreenAtATimeOnceEachHasArrived() {
    openVotes()
    composeRule.onNodeWithText("Plan").performClick()
    composeRule.onNodeWithTag(C.Tag.trip_member_avatars).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_members_screen).assertIsDisplayed()

    // Not held back for good: each press works once the screen before it has settled.
    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("itinerary_screen").assertIsDisplayed()
    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
    composeRule.waitForIdle()

    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.TRIPS, navController.currentBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun backFromTheExploredWorldReturnsToTheHistory() {
    openVotes()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).performClick()
    composeRule.onNodeWithTag(C.Tag.trips_history_button).performClick()
    composeRule.onNodeWithTag(C.Tag.trip_history_world_map).performClick()
    composeRule.onNodeWithTag(C.Tag.heatmap_back).performClick()

    composeRule.onNodeWithTag(C.Tag.trip_history_screen).assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_HISTORY, navController.currentBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun backFromAPastTripReturnsToTheHistory() {
    openVotes(historical = true)

    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }

    composeRule.onNodeWithTag(C.Tag.trip_history_screen).assertIsDisplayed()
  }

  @Test
  fun inlineVoteUpdatesCardAndReopeningRestoresChoiceWithoutRefresh() {
    openVotes()
    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
    composeRule.onNodeWithText("Other trip vote?").assertDoesNotExist()
    assertCounts(0, 0)
    composeRule.onNodeWithText("Vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertIsDisplayed()
    dialogText("Market").performClick()
    composeRule.onNodeWithText("Submit vote").performClick()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, navController.currentBackStackEntry?.destination?.route)
      assertEquals(listOf(tripId to vote.uid, tripId to vote.uid), repository.lookups)
      val submission = repository.submissions.single()
      assertEquals(tripId, submission.first)
      assertEquals(vote.uid, submission.second)
      assertEquals("member", submission.third.userId)
      assertEquals("a", submission.third.optionId)
    }
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithText("Vote saved").assertIsDisplayed()
    val snackbarBottom =
        composeRule.onNodeWithTag(C.Tag.votes_snackbar).getUnclippedBoundsInRoot().bottom
    val newVoteTop = composeRule.onNodeWithText("New vote").getUnclippedBoundsInRoot().top
    assertTrue(snackbarBottom <= newVoteTop)
    composeRule.onNodeWithContentDescription("Dismiss").performClick()
    composeRule.onNodeWithText("Vote saved").assertDoesNotExist()
    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
    composeRule.onNodeWithText("Change vote").assertIsDisplayed().performClick()
    dialogText("Market").assertIsSelected()
    dialogText("Restaurant").performClick()
    composeRule.onNodeWithText("Update vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    assertCounts(0, 1)
    composeRule.onNodeWithText("Change vote").assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(1, repository.activeBallotObservers[vote.uid]) }
    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
    composeRule.onNodeWithTag(C.Tag.trips_screen).assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(0, repository.activeObservers) }
  }

  @Test
  fun dismissingDraftDoesNotPersistAndReopeningStartsFromPersistedBallot() {
    openVotes()
    composeRule.onNodeWithText("Vote").performClick()
    dialogText("Restaurant").performClick()
    dialogText("Back").performClick()
    composeRule.runOnIdle {
      assertTrue(repository.submissions.isEmpty())
      assertEquals(1, repository.activeBallotObservers[vote.uid])
    }
    assertCounts(0, 0)
    composeRule.onNodeWithText("Vote").performClick()
    dialogText("Market").performClick()
    composeRule.onNodeWithText("Submit vote").performClick()
    assertCounts(1, 0)
    composeRule.onNodeWithText("Change vote").performClick()
    dialogText("Market").assertIsSelected()
    dialogText("Restaurant").performClick()
    dialogText("Back").performClick()
    assertCounts(1, 0)
    composeRule.onNodeWithText("Change vote").performClick()
    dialogText("Market").assertIsSelected()
    composeRule.runOnIdle { assertEquals(1, repository.submissions.size) }
  }

  @Test
  fun failedVoteKeepsDialogOpenWithErrorAndRetryClosesIt() {
    openVotes()
    repository.submitFailure = IllegalStateException("offline")
    composeRule.onNodeWithText("Vote").performClick()
    dialogText("Market").performClick()
    composeRule.onNodeWithText("Submit vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertIsDisplayed()
    dialogText("Unable to submit your vote. Please try again.").assertIsDisplayed()
    dialogText("Market").assertIsSelected()
    composeRule.onNodeWithText("Vote saved").assertDoesNotExist()
    assertCounts(0, 0)

    repository.submitFailure = null
    composeRule.onNodeWithText("Submit vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithText("Vote saved").assertIsDisplayed()
    assertCounts(1, 0)
  }

  @Test
  fun newVoteReturnsToListAndAppearsThroughTheRepositoryStream() {
    openVotes()
    composeRule.onNodeWithText("New vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_question).performTextInput("Where tomorrow?")
    composeRule.onNodeWithTag(C.Tag.voteOption(0)).performTextInput("Park")
    composeRule.onNodeWithTag(C.Tag.voteOption(1)).performTextInput("Beach")
    composeRule.onNodeWithText("Start vote").performClick()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, navController.currentBackStackEntry?.destination?.route)
    }
    val votesList = composeRule.onNode(hasScrollAction())
    votesList.performScrollToNode(hasText("Where tomorrow?"))
    composeRule.onNodeWithText("Where tomorrow?").assertIsDisplayed()
    votesList.performScrollToNode(hasText(vote.question))
    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
    releasePlanListener()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, navController.currentBackStackEntry?.destination?.route)
      assertEquals(tripId, repository.snapshots.value.getOrThrow().last().tripId)
      // The Plan tab opened first observes votes for its suggestion count, then the Votes tab
      // observes the trip again after returning.
      assertEquals(listOf(tripId, tripId, tripId), repository.observedTrips)
      assertEquals(1, repository.activeObservers)
      assertEquals(PLAN_AND_VOTES_OBSERVERS, repository.maximumObservers)
    }
    votesList.performScrollToNode(hasText("Where tomorrow?"))
    composeRule.onNode(hasText("Vote") and hasAnySibling(hasText("Where tomorrow?"))).performClick()
    dialogText("Park").assertIsDisplayed()
    dialogText("Beach").assertIsDisplayed()
  }

  private fun marketSuggestion() =
      ActivityDraft(
              "Time Out Market",
              "Lunch near the river",
              TripLocation(38.71, -9.14, "Lisbon"),
              null,
              null,
          )
          .newSuggestionPair(
              tripId,
              "market",
              initialSuggestionVoteId("market"),
              "member",
              Timestamp(2, 0),
          )

  @Test
  fun notificationForCurrentSuggestionShowsLiveCountsAndVotingActions() {
    val pair = marketSuggestion()
    activityPayload.value = listOf(pair.activity)
    repository.snapshots.value = Result.success(listOf(pair.vote))
    openVoteFromInbox(pair.vote.uid)
    composeRule.onNodeWithTag(C.Tag.voteCount(pair.vote.uid, "YES")).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.closeVote(pair.vote.uid)).assertHasClickAction()
    composeRule.onNodeWithTag(C.Tag.unavailableSuggestionVote(pair.vote.uid)).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.voteAction(pair.vote.uid)).performClick()
    dialogText("Yes").assertIsDisplayed()
  }

  @Test
  fun notificationForAnEarlierSuggestionRoundOpensItReadOnlyAndAcknowledgesTheExactRow() {
    val pair = marketSuggestion()
    val current =
        pair.vote.copy(
            uid = "market-revote",
            suggestionId = null,
            parentVoteId = pair.vote.uid,
            round = 2,
        )
    val historical = pair.vote.copy(status = VoteStatus.CLOSED, nextRoundVoteId = current.uid)
    activityPayload.value = listOf(pair.activity)
    repository.snapshots.value = Result.success(listOf(current, historical))
    openVoteFromInbox(historical.uid)
    val highlightedRound =
        composeRule
            .onNodeWithTag(C.Tag.unavailableSuggestionVote(historical.uid))
            .assertIsDisplayed()
    composeRule.onNodeWithText("Earlier round").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.voteAction(current.uid)).assertHasClickAction()
    composeRule.onNodeWithTag(C.Tag.voteAction(historical.uid)).assertDoesNotExist()
    assertVoteNotificationRead()
    highlightedRound.performClick()
    composeRule.runOnIdle {
      assertEquals(Route.VOTE, navController.currentDestination?.route)
      val arguments = navController.currentBackStackEntry?.arguments
      assertEquals(historical.uid, arguments?.getString("voteId"))
      assertTrue(navController.currentBackStackEntry?.isReadOnly() == true)
    }
  }

  @Test
  fun suggestionReusesVotingDialogAndClosesItWhenTheLinkedActivityBecomesConverted() {
    val pair = marketSuggestion()
    activityPayload.value = listOf(pair.activity)
    repository.snapshots.value = Result.success(listOf(pair.vote))
    openVotes(expectedTitle = pair.activity.name)
    composeRule.onNodeWithTag(C.Tag.votes_suggestions_heading).assertIsDisplayed()
    composeRule.onNodeWithText("Suggested by Member").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.voteAction(pair.vote.uid)).performClick()
    dialogText("Yes").performClick()
    dialogText("Submit vote").performClick()
    composeRule.onNodeWithText("Change vote").assertIsDisplayed().performClick()
    dialogText("No").performClick()
    dialogText("Update vote").performClick()
    composeRule.onNodeWithText("Change vote").assertIsDisplayed().performClick()
    composeRule.runOnIdle {
      assertEquals(listOf("YES", "NO"), repository.submissions.map { it.third.optionId })
      activityPayload.value =
          listOf(
              pair.activity.copy(
                  activityType = ActivityType.ACCEPTED,
                  startTime = Timestamp(3, 0),
              )
          )
    }
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithText("Added to the itinerary").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.voteAction(pair.vote.uid)).assertDoesNotExist()
    composeRule.runOnIdle { activityPayload.value = listOf(pair.activity) }
    composeRule.onNodeWithText("Change vote").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(1, activityPayload.subscriptionCount.value) }
  }

  @Test
  fun suggestionCloseRequiresTheLinkAndDoesNotReviveAnInvalidatedDialog() {
    val pair = marketSuggestion()
    activityPayload.value = listOf(pair.activity)
    repository.snapshots.value = Result.success(listOf(pair.vote))
    openVotes(expectedTitle = pair.activity.name)
    composeRule.onNodeWithText("Close vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_close_confirm).assertIsDisplayed()

    composeRule.runOnIdle { activityPayload.value = emptyList() }
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertDoesNotExist()
    composeRule.onNodeWithText("Close vote").assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(VoteStatus.OPEN, repository.snapshots.value.getOrThrow().single().status)
      activityPayload.value = listOf(pair.activity)
    }
    composeRule.onNodeWithTag(C.Tag.vote_close_dialog).assertDoesNotExist()
    composeRule.onNodeWithText("Close vote").performClick()
    composeRule.onNodeWithTag(C.Tag.vote_close_confirm).performClick()
    composeRule.runOnIdle {
      assertEquals(VoteStatus.CLOSED, repository.snapshots.value.getOrThrow().single().status)
    }
  }

  @Test
  fun suggestionDraftSurvivesTemporaryActivityLossAndSubmitsAfterRecovery() {
    val pair = marketSuggestion()
    activityPayload.value = listOf(pair.activity)
    repository.snapshots.value = Result.success(listOf(pair.vote))
    openVotes(expectedTitle = pair.activity.name)
    composeRule.onNodeWithTag(C.Tag.voteAction(pair.vote.uid)).performClick()
    dialogText("Yes").performClick()
    composeRule.runOnIdle { activityReadFailure.value = TripReadResult.UnavailableOffline }
    dialogText("Yes").assertIsSelected()
    dialogText("Submit vote").performClick()
    dialogText(label(R.string.vote_ballot_submission_error)).assertIsDisplayed()
    composeRule.runOnIdle {
      assertTrue(repository.submissions.isEmpty())
      activityReadFailure.value = null
    }
    dialogText("Yes").assertIsSelected()
    dialogText("Submit vote").performClick()
    composeRule.runOnIdle { assertEquals("YES", repository.submissions.single().third.optionId) }
  }

  @Test
  fun temporarilyUnavailableSuggestionCanBeReadAndThenVotedOn() {
    val pair = marketSuggestion()
    activityPayload.value = listOf(pair.activity)
    repository.snapshots.value = Result.success(listOf(pair.vote))
    openVotes(expectedTitle = pair.activity.name)
    val action = composeRule.onNodeWithTag(C.Tag.voteAction(pair.vote.uid))
    action.assertHasClickAction()
    composeRule.runOnIdle { activityReadFailure.value = TripReadResult.UnavailableOffline }
    action.performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithText(label(R.string.vote_view)).assertIsDisplayed()
    action.performClick()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(Route.VOTE, navController.currentDestination?.route)
      assertTrue(navController.currentBackStackEntry?.isReadOnly() == true)
      activityReadFailure.value = null
    }
    composeRule.onNodeWithText("Back").performClick()
    action.performScrollTo().performClick()
    dialogText("Yes").assertIsDisplayed()
  }

  @Test
  fun permissionDeniedDiscardsTheSuggestionDraftEvenAfterRecovery() {
    val pair = marketSuggestion()
    activityPayload.value = listOf(pair.activity)
    repository.snapshots.value = Result.success(listOf(pair.vote))
    openVotes(expectedTitle = pair.activity.name)
    composeRule.onNodeWithTag(C.Tag.voteAction(pair.vote.uid)).performClick()
    dialogText("Yes").performClick()
    composeRule.runOnIdle { activityReadFailure.value = TripReadResult.PermissionDenied }
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.runOnIdle { activityReadFailure.value = null }
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.voteAction(pair.vote.uid)).performClick()
    dialogText("Submit vote").assertIsNotEnabled()
    composeRule.runOnIdle { assertTrue(repository.submissions.isEmpty()) }
  }

  @Test
  fun replacingTheAccountBeforeSessionDeliveryCannotSubmitTheOpenSuggestionDraft() {
    val pair = marketSuggestion()
    val account = auth.getCurrentUser()
    activityPayload.value = listOf(pair.activity)
    repository.snapshots.value = Result.success(listOf(pair.vote))
    openVotes(authRepository = authBeforeObserverUpdate(), expectedTitle = pair.activity.name)
    composeRule.onNodeWithTag(C.Tag.voteAction(pair.vote.uid)).performClick()
    dialogText("Yes").performClick()
    composeRule.runOnIdle {
      auth.setCurrentAccount(AuthenticatedUser("replacement", "Replacement", null, null))
    }
    dialogText("Submit vote").performClick()
    composeRule.runOnIdle {
      assertTrue(repository.submissions.isEmpty())
      auth.setCurrentAccount(account)
    }
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.voteAction(pair.vote.uid)).performClick()
    dialogText("Submit vote").assertIsNotEnabled()
    dialogText("Yes").performClick()
    dialogText("Submit vote").performClick()
    composeRule.runOnIdle {
      assertEquals(listOf("member"), repository.submissions.map { it.third.userId })
    }
  }

  @Test
  fun realtimeUpdatesAndRemovalsReachTheVisibleTab() {
    openVotes()
    composeRule.runOnIdle {
      repository.snapshots.value = Result.success(listOf(vote.copy(question = "Updated question?")))
    }
    composeRule.onNodeWithText("Updated question?").assertIsDisplayed()
    composeRule.onNodeWithText(vote.question).assertDoesNotExist()
    composeRule.runOnIdle { repository.snapshots.value = Result.success(emptyList()) }
    composeRule.onNodeWithText("No votes yet").assertIsDisplayed()
  }

  @Test
  fun permissionDenialRemovesVotersFromRetainedTieAndClosesList() {
    confirmedMembers.value = setOf("member", "other")
    repository.snapshots.value = Result.success(listOf(vote.copy(status = VoteStatus.CLOSED)))
    repository.finalBallotSource(tripId, vote.uid).value =
        Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
    repository.emitBallots(
        tripId,
        vote.uid,
        listOf(
            VoteBallot("member", "a", Timestamp(1, 0)),
            VoteBallot("other", "b", Timestamp(1, 0)),
        ),
    )
    openVotes()
    val group = C.Tag.voters(vote.uid, "a")
    composeRule.onNodeWithTag(group).performScrollTo().performClick()
    composeRule.onNodeWithTag(C.Tag.voter_list).assertIsDisplayed()
    composeRule.runOnIdle { activityReadFailure.value = TripReadResult.PermissionDenied }
    composeRule.onNodeWithTag(C.Tag.voter_list).assertDoesNotExist()
    composeRule.onNodeWithTag(group).assertDoesNotExist()
    composeRule.onNodeWithText(vote.question).assertHasNoClickAction()
  }

  @Test
  fun retainedVoteCardLosesItsClickActionUntilPermissionRecovers() {
    val closed = vote.copy(status = VoteStatus.CLOSED)
    repository.snapshots.value = Result.success(listOf(closed))
    openVotes()
    val card = composeRule.onNodeWithText(closed.question).assertHasClickAction()
    composeRule.runOnIdle { activityReadFailure.value = TripReadResult.PermissionDenied }
    card.assertHasNoClickAction()
    composeRule.runOnIdle {
      assertEquals(Route.TRIP_DETAILS, navController.currentDestination?.route)
      activityReadFailure.value = null
    }
    card.performClick()
    composeRule.runOnIdle { assertEquals(Route.VOTE, navController.currentDestination?.route) }
  }

  @Test
  fun signOutWhileViewingClosedVoteRemovesThePreviousMembersResults() {
    repository.snapshots.value = Result.success(listOf(vote.copy(status = VoteStatus.CLOSED)))
    repository.finalBallotSource(tripId, vote.uid).value =
        Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
    openVotes()
    composeRule.onNodeWithText(vote.question).performClick()
    composeRule.onNodeWithText("No votes cast · no winner").assertIsDisplayed()

    composeRule.runOnIdle { auth.signOut() }

    composeRule.onNodeWithText("No votes cast · no winner").assertDoesNotExist()
    composeRule.onNodeWithText(vote.question).assertDoesNotExist()
  }

  @Test
  fun closedVoteNavigatesToItsDetailScreenWithoutOpeningDialog() {
    openVotes()
    composeRule.runOnIdle {
      repository.finalBallotSource(tripId, vote.uid).value =
          Result.success(VoteSnapshotSource.CACHED)
      repository.snapshots.value = Result.success(listOf(vote.copy(status = VoteStatus.CLOSED)))
    }
    composeRule.onNodeWithText("Decided").assertDoesNotExist()
    composeRule.onNodeWithText(vote.question).performClick()
    composeRule.onNodeWithText("Final results need a server connection.").assertIsDisplayed()
    composeRule.onNodeWithText("No votes cast · no winner").assertDoesNotExist()
    composeRule.runOnIdle {
      repository.finalBallotSource(tripId, vote.uid).value =
          Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
    }
    composeRule.onNodeWithText("No votes cast · no winner").assertIsDisplayed()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.vote_dialog).assertDoesNotExist()
    composeRule.runOnIdle {
      assertEquals(Route.VOTE, navController.currentBackStackEntry?.destination?.route)
      assertEquals(tripId, navController.currentBackStackEntry?.arguments?.getString("tripId"))
      assertEquals(vote.uid, navController.currentBackStackEntry?.arguments?.getString("voteId"))
    }
    composeRule.onNodeWithText("Back").performClick()
    composeRule.onNodeWithText("Decided").assertDoesNotExist()
    composeRule.onNodeWithText(vote.question).performClick()
    composeRule.onNodeWithText("No votes cast · no winner").assertIsDisplayed()
  }

  @Test
  fun historicalDecidedVoteShowsVotersOnlyInDetailAndDismissesThemOnSignOut() {
    confirmedMembers.value = setOf("member")
    repository.finalBallotSource(tripId, vote.uid).value =
        Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
    repository.snapshots.value = Result.success(listOf(vote.copy(status = VoteStatus.CLOSED)))
    repository.emitBallots(tripId, vote.uid, listOf(VoteBallot("member", "a", Timestamp(1, 0))))
    openVotes(historical = true)
    val group = C.Tag.voters(vote.uid, "a")
    composeRule.onNodeWithTag(group).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.decidedVote(vote.uid)).performClick()
    composeRule.onNodeWithTag(group).performScrollTo().performClick()
    composeRule.onNodeWithTag(C.Tag.voter_list).assertIsDisplayed()
    composeRule.onNodeWithText("Member").assertIsDisplayed()
    composeRule.runOnIdle { auth.signOut() }
    composeRule.onNodeWithTag(C.Tag.voter_list).assertDoesNotExist()
    composeRule.onNodeWithTag(group).assertDoesNotExist()
  }

  @Test
  fun closedResultCardAndDetailedScreenShowTheSameBallotDerivedWinner() {
    repository.finalBallotSource(tripId, vote.uid).value =
        Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
    repository.snapshots.value = Result.success(listOf(vote.copy(status = VoteStatus.CLOSED)))
    repository.emitBallots(
        tripId,
        vote.uid,
        listOf(
            VoteBallot("member", "a", Timestamp(1, 0)),
            VoteBallot("other", "a", Timestamp(1, 0)),
        ),
    )
    openVotes()
    composeRule.onNodeWithText("Decided").assertIsDisplayed()
    composeRule.onNodeWithText("Decided · Market · your vote").assertIsDisplayed()
    composeRule
        .onNodeWithTag(C.Tag.decidedCheck(vote.uid), useUnmergedTree = true)
        .assertIsDisplayed()
    composeRule
        .onNodeWithTag(C.Tag.decidedVoteCount(vote.uid), useUnmergedTree = true)
        .assertTextEquals("2/2 agreed")
    composeRule.onNodeWithTag(C.Tag.closedVote(vote.uid)).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.decidedVote(vote.uid)).performClick()
    composeRule.onNodeWithText("Final results").assertIsDisplayed()
    composeRule.onNodeWithText("2/2 agreed").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.voteResult("a")).assertIsDisplayed()
    composeRule
        .onNode(hasText("Market · your vote") and hasText("Winner") and hasText("2 votes"))
        .assertIsDisplayed()
    composeRule.onNode(hasText("Restaurant") and hasText("0 votes")).assertIsDisplayed()
    composeRule.onNodeWithText("Submit vote").assertDoesNotExist()
    composeRule.onNodeWithText("Back").performClick()
    composeRule.onNodeWithText("Decided · Market · your vote").assertIsDisplayed()
  }

  @Test
  fun selectingAnotherTripObservesItsVotesAndReleasesPreviousListener() {
    openVotes()
    assertTripAcrossDetailAndPhotos(tripId, tripName)
    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
    composeRule.onNodeWithText("Other trip").performScrollTo().performClick()
    composeRule.onNodeWithText("Votes").performClick()
    composeRule.onNodeWithText("Other trip vote?").assertIsDisplayed()
    composeRule.onNodeWithText(vote.question).assertDoesNotExist()
    releasePlanListener()
    composeRule.runOnIdle {
      // The new trip's Plan and Votes tabs both observed it; only the Votes listener remains.
      assertEquals(listOf("other", "other"), repository.observedTrips.takeLast(2))
      assertEquals(1, repository.activeObservers)
    }
    assertTripAcrossDetailAndPhotos("other", "Other trip")
  }

  private fun assertTripAcrossDetailAndPhotos(expectedId: String, expectedName: String) {
    for (label in listOf("Plan", "Photos")) {
      composeRule.onNodeWithText(label).performClick()
      composeRule.onNodeWithText(expectedName).assertIsDisplayed()
      composeRule.runOnIdle {
        assertEquals(
            expectedId,
            navController.currentBackStackEntry?.arguments?.getString("tripId"),
        )
      }
    }
  }

  @Test
  fun signOutWhileViewingTripRedirectsToAuthenticationWithoutAnAction() {
    openVotes()
    composeRule.runOnIdle { auth.signOut() }

    composeRule
        .onNodeWithTag(com.swent.roamigo.ui.authentication.AuthenticationScreenTestTags.heading)
        .assertIsDisplayed()
    composeRule.onNodeWithText(vote.question).assertDoesNotExist()
  }

  // Keep the observed session unchanged to exercise authorization at click time.
  private fun authBeforeObserverUpdate(): AuthRepository {
    val account = auth.getCurrentUser()
    return object : AuthRepository by auth {
      override fun observeCurrentUser() = flowOf(account)
    }
  }

  @Test
  fun expiredSessionRedirectsOpeningVoteToAuthentication() {
    openVotes(authRepository = authBeforeObserverUpdate())
    composeRule.runOnIdle { auth.signOut() }
    composeRule.onNodeWithText("Vote").performClick()
    composeRule
        .onNodeWithTag(com.swent.roamigo.ui.authentication.AuthenticationScreenTestTags.heading)
        .assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.AUTHENTICATION, navController.currentBackStackEntry?.destination?.route)
      assertTrue(repository.lookups.isEmpty())
    }
  }

  @Test
  fun historicalVoteCannotOpenAfterSessionExpires() {
    openVotes(historical = true, authRepository = authBeforeObserverUpdate())
    val historicalCard =
        composeRule.onNodeWithTag(C.Tag.voteAction(vote.uid)).performScrollTo().assertIsDisplayed()
    composeRule.runOnIdle { auth.signOut() }
    historicalCard.performClick()
    composeRule
        .onNodeWithTag(com.swent.roamigo.ui.authentication.AuthenticationScreenTestTags.heading)
        .assertIsDisplayed()
    composeRule.runOnIdle { assertTrue(repository.lookups.isEmpty()) }
  }

  @Test
  fun expiredSessionRedirectsSwitchingTripTabsToAuthentication() {
    openVotes(authRepository = authBeforeObserverUpdate())
    composeRule.runOnIdle { auth.signOut() }
    composeRule.onNodeWithText("Photos").performClick()

    composeRule
        .onNodeWithTag(com.swent.roamigo.ui.authentication.AuthenticationScreenTestTags.heading)
        .assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_screen).assertDoesNotExist()
  }

  @Test
  fun expiredSessionRedirectsCreatingVoteToAuthentication() {
    openVotes(authRepository = authBeforeObserverUpdate())
    composeRule.runOnIdle { auth.signOut() }
    composeRule.onNodeWithText("New vote").performClick()
    composeRule
        .onNodeWithTag(com.swent.roamigo.ui.authentication.AuthenticationScreenTestTags.heading)
        .assertIsDisplayed()
    composeRule.runOnIdle {
      assertEquals(Route.AUTHENTICATION, navController.currentBackStackEntry?.destination?.route)
    }
  }

  @Test
  fun cancellingCreationReturnsToTheSameObservedTrip() {
    openVotes()
    composeRule.onNodeWithText("New vote").performClick()
    composeRule
        .onNodeWithTag(C.Tag.vote_question)
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    composeRule.onNodeWithContentDescription("Close").performClick()
    composeRule.onNodeWithText(vote.question).assertIsDisplayed()
    releasePlanListener()
    composeRule.runOnIdle {
      // The Plan tab opened first observes votes for its suggestion count, then the Votes tab
      // observes the trip again after returning.
      assertEquals(listOf(tripId, tripId, tripId), repository.observedTrips)
      assertEquals(1, repository.activeObservers)
      assertEquals(PLAN_AND_VOTES_OBSERVERS, repository.maximumObservers)
    }
  }

  /** Lets the Plan's vote listener reach its stop timeout after the Votes tab replaced it. */
  private fun releasePlanListener() {
    shadowOf(Looper.getMainLooper())
        .idleFor(Duration.ofMillis(ItineraryViewModel.STOP_TIMEOUT_MILLIS + 1))
    composeRule.waitForIdle()
  }

  private companion object {
    /** The Plan's and the Votes tab's listeners overlap only while switching tabs. */
    const val PLAN_AND_VOTES_OBSERVERS = 2
  }
}
