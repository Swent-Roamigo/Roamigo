// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.voting

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.voting.InMemoryVoteRepository
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.users.User
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.map.TripMemberProfiles
import com.swent.roamigo.ui.map.memberDisplayInfo
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.TripActivityObservation
import com.swent.roamigo.ui.trip.TripActivityState
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@RunWith(AndroidJUnit4::class)
class VotesRouteTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
  private val live = interactionVote()
  private val closed =
      live.copy(uid = "closed", question = "Breakfast?", status = VoteStatus.CLOSED)
  private val repository = InMemoryVoteRepository(listOf(live, closed))
  private val trips =
      mock(TripRepository::class.java).also {
        runBlocking {
          `when`(it.getTrip(live.tripId))
              .thenReturn(
                  votingTestTrip()
                      .copy(
                          endDate = Timestamp(4102444800L, 0),
                          memberIds = listOf(live.createdByUserId),
                      )
              )
        }
      }
  private val openedVotes = mutableListOf<String>()
  private val openedDialogs = mutableListOf<String>()
  private val closeRequests = mutableListOf<String>()

  private fun show(
      readOnly: Boolean = false,
      hintStore: VotesHintStore = NoVotesHint,
      source: VoteRepository = repository,
  ) {
    composeRule.setContent {
      RoamigoTheme {
        VotesRoute(
            voteRepository = source,
            tripRepository = trips,
            tripId = live.tripId,
            currentUserId = live.createdByUserId,
            onOpenVote = { openedVotes += it },
            onOpenLiveVote = { openedDialogs += it },
            onCreateVote = {},
            onCloseVote = { closeRequests += it },
            readOnly = readOnly,
            hintStore = hintStore,
            members = TripMemberProfiles(emptyMap()),
        )
      }
    }
  }

  private fun confirmedBallotSource(
      ids: MutableStateFlow<Set<String>>,
      voter: String,
  ): VoteRepository {
    repository.emitBallots(live.tripId, live.uid, listOf(VoteBallot(voter, "a", Timestamp(1, 0))))
    repository.finalBallotSource(live.tripId, live.uid).value =
        Result.success(VoteSnapshotSource.SERVER_CONFIRMED)
    return object : VoteRepository by repository {
      override fun observeConfirmedMemberIds(tripId: String) = ids

      override fun observeBallotSnapshots(tripId: String, voteId: String) =
          repository.observeFinalBallotSnapshots(tripId, voteId)
    }
  }

  @Test
  fun openVoterListFiltersStaleProfilesAndClosesOnPermissionLoss() {
    val viewer = live.createdByUserId
    val member = User("member", "Mia", null)
    val ids = MutableStateFlow(setOf(viewer, member.uid))
    val source = confirmedBallotSource(ids, member.uid)
    val profiles = mapOf(member.uid to memberDisplayInfo(member.uid, member))
    val members = mutableStateOf(TripMemberProfiles(profiles, null))
    val activities =
        object : TripActivityObservation {
          override val activityState =
              MutableStateFlow<TripActivityState>(TripActivityState.Loading)

          override fun retryActivities() = Unit
        }
    repository.snapshots.value = Result.success(listOf(live))
    composeRule.setContent {
      RoamigoTheme {
        VotesRoute(
            voteRepository = source,
            tripRepository = trips,
            tripId = live.tripId,
            currentUserId = viewer,
            onOpenVote = {},
            onOpenLiveVote = {},
            onCreateVote = {},
            activityObservation = activities,
            members = members.value,
        )
      }
    }

    val group = composeRule.onNodeWithTag(C.Tag.voters(live.uid, "a"))
    group.assertDoesNotExist()
    composeRule.runOnIdle { members.value = TripMemberProfiles(profiles, emptySet()) }
    group.performScrollTo().performClick()
    composeRule.onNodeWithText("Unknown traveler").assertIsDisplayed()
    composeRule.runOnIdle { members.value = TripMemberProfiles(profiles) }
    composeRule.onNodeWithText("Mia").assertIsDisplayed()
    composeRule.runOnIdle { ids.value = setOf(viewer) }
    composeRule.onNodeWithText("Mia").assertDoesNotExist()
    composeRule.onNodeWithText("Unknown traveler").assertIsDisplayed()

    composeRule.runOnIdle {
      activities.activityState.value = TripActivityState.Invalidated.PERMISSION_DENIED
    }
    composeRule.onNodeWithTag(C.Tag.voter_list).assertDoesNotExist()
    group.assertDoesNotExist()
  }

  @Test
  fun confirmedMembershipAloneCannotExposeVotersDuringVoteStreamFailures() {
    val viewer = live.createdByUserId
    val source = confirmedBallotSource(MutableStateFlow(setOf(viewer)), viewer)
    repository.snapshots.value = Result.failure(IOException("Offline"))
    show(source = source)
    val group = composeRule.onNodeWithTag(C.Tag.voters(live.uid, "a"))
    group.assertDoesNotExist()
    composeRule.runOnIdle { repository.snapshots.value = Result.success(listOf(live)) }
    composeRule.onNodeWithText("Retry").performClick()
    group.performScrollTo().performClick()
    composeRule.onNodeWithTag(C.Tag.voter_list).assertIsDisplayed()

    composeRule.runOnIdle { repository.snapshots.value = Result.failure(IOException("Offline")) }
    composeRule.onNodeWithTag(C.Tag.voter_list).assertDoesNotExist()
    group.assertDoesNotExist()
    composeRule.onNodeWithText(live.question).assertExists()
  }

  @Test
  fun routesLiveAndClosedVotesToTheirRespectiveActions() {
    show()

    composeRule.onNodeWithTag(C.Tag.voteAction(live.uid)).performScrollTo().performClick()
    composeRule.onNodeWithText(closed.question).performScrollTo().performClick()

    composeRule.runOnIdle {
      assertEquals(listOf(live.uid), openedDialogs)
      assertEquals(listOf(closed.uid), openedVotes)
      assertEquals(listOf(live.tripId), repository.observedTrips)
    }
  }

  @Test
  fun theHintStaysGoneOnceItIsDismissed() {
    var seen = false
    val hints =
        object : VotesHintStore {
          override fun isSeen() = seen

          override fun markSeen() {
            seen = true
          }
        }
    show(hintStore = hints)
    composeRule.onNodeWithText("How the group decides").assertIsDisplayed()

    composeRule.onNodeWithTag(C.Tag.votes_hint_dismiss).performClick()

    composeRule.onNodeWithText("How the group decides").assertDoesNotExist()
    composeRule.runOnIdle { assertTrue(seen) }
  }

  @Test
  fun readOnlyLiveVoteOpensDetailsWithoutExposingMutations() {
    show(readOnly = true)

    composeRule.onNodeWithText("New vote").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.closeVote(live.uid)).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.voteAction(live.uid)).performScrollTo().performClick()

    composeRule.runOnIdle {
      assertEquals(listOf(live.uid), openedVotes)
      assertTrue(openedDialogs.isEmpty())
      assertTrue(closeRequests.isEmpty())
      assertTrue(repository.submissions.isEmpty())
    }
  }

  @Test
  fun retriesTheInjectedRepositoryAfterAnInitialFailure() {
    repository.snapshots.value = Result.failure(IOException("Backend unavailable"))
    show()
    composeRule.onNodeWithText("Retry").assertIsDisplayed()

    composeRule.runOnIdle { repository.snapshots.value = Result.success(listOf(live)) }
    composeRule.onNodeWithText("Retry").performClick()

    composeRule.onNodeWithText(live.question).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.voteAction(live.uid)).performScrollTo().performClick()
    composeRule.runOnIdle {
      assertEquals(listOf(live.tripId, live.tripId), repository.observedTrips)
      assertEquals(listOf(live.uid), openedDialogs)
    }
  }
}
