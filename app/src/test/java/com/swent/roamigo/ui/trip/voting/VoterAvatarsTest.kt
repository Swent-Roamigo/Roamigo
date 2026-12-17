// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.voting

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.voting.VoteBallot
import com.swent.roamigo.model.trip.voting.VoteOption
import com.swent.roamigo.model.trip.voting.VoteResult
import com.swent.roamigo.model.trip.voting.VoteSnapshotSource
import com.swent.roamigo.model.trip.voting.VoteStatus
import com.swent.roamigo.model.trip.voting.calculateVoteResult
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.map.memberDisplayInfo
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.voting.components.VoteCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class VoterAvatarsTest {
  @get:Rule val rule = createComposeRule()
  private val vote = interactionVote()
  private val member = User("member", "Mia", null)
  private val users = FakeUserRepository(member, listOf(User("other", "Noah", null)))

  private fun ballot(id: String, option: String = "a") = VoteBallot(id, option, Timestamp(1, 0))

  private fun group(option: String = "a") = rule.onNodeWithTag(C.Tag.voters(vote.uid, option))

  private fun list() = rule.onNodeWithTag(C.Tag.voter_list)

  private val repository =
      InteractionVoteRepository().apply {
        ballots.value = listOf(ballot("member"))
        members.value = Result.success(setOf("member", "other"))
        liveSource.value = VoteSnapshotSource.SERVER_CONFIRMED
      }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h480dp-land-mdpi")
  fun wideLayoutKeepsVotersBesideTheOptionAndBackPreservesTheDraft() {
    rule.setContent {
      RoamigoTheme {
        VoteRoute(repository, "trip", vote.uid, member.uid, {}, userRepository = users)
      }
    }
    rule.onNodeWithText("Restaurant").performScrollTo().performClick()
    val voters = group().performScrollTo().fetchSemanticsNode().boundsInRoot
    val market = rule.onNodeWithText("Market").fetchSemanticsNode().boundsInRoot
    assertTrue(voters.left >= market.right)
    group().performClick()
    list().assertIsDisplayed()
    pressBack()
    list().assertDoesNotExist()
    rule.onNodeWithText("Restaurant").assertIsSelected()
    rule.runOnIdle { assertTrue(repository.calls.isEmpty()) }
  }

  @Test
  fun draftAndVoterActionsAreIndependentAndOpenListFollowsBallots() {
    rule.setContent {
      RoamigoTheme {
        VoteRoute(repository, "trip", vote.uid, member.uid, {}, userRepository = users)
      }
    }
    rule.onNodeWithText("Your vote is visible to other trip members.").assertExists()
    rule.onNodeWithText("Restaurant").performClick().assertIsSelected()
    group("b").assertDoesNotExist()
    group().assertContentDescriptionEquals("Show 1 voter for Market").performClick()
    rule.onNodeWithText("Mia").assertIsDisplayed()
    rule.runOnIdle { repository.ballots.value = listOf(ballot("other"), ballot("member", "b")) }
    rule.onNodeWithText("Noah").assertIsDisplayed()
    rule.onNodeWithText("Mia").assertDoesNotExist()
    rule.onNodeWithText("Close").performClick()
    list().assertDoesNotExist()
    group("b").assertExists()
    group().performClick()
    rule.runOnIdle { repository.ballots.value = listOf(ballot("member", "b")) }
    list().assertDoesNotExist()
    group().assertDoesNotExist()
    rule.onNodeWithText("Restaurant").assertIsSelected()
    rule.onNodeWithText("Market").assertIsNotSelected()
    rule.runOnIdle { assertTrue(repository.calls.isEmpty()) }
  }

  @Test
  fun accountChangeRevocationAndListenerErrorRemoveOpenList() {
    var viewer by mutableStateOf("member")
    rule.setContent {
      RoamigoTheme { VoteRoute(repository, "trip", vote.uid, viewer, {}, userRepository = users) }
    }
    group().performClick()
    rule.onNodeWithText("Mia").assertIsDisplayed()
    rule.runOnIdle { viewer = "outsider" }
    list().assertDoesNotExist()
    group().assertDoesNotExist()
    rule.runOnIdle { viewer = "member" }
    list().assertDoesNotExist()
    group().performClick()
    rule.runOnIdle { repository.members.value = Result.success(setOf("other")) }
    list().assertDoesNotExist()
    group().assertDoesNotExist()
    rule.runOnIdle { repository.members.value = Result.success(setOf("member")) }
    group().performClick()
    rule.runOnIdle {
      repository.members.value = Result.failure(IllegalStateException("permission denied"))
    }
    list().assertDoesNotExist()
    group().assertDoesNotExist()
    rule.onNodeWithText("Restaurant").performClick().assertIsSelected()
  }

  @Test
  fun readOnlyLiveDetailShowsOnlyConfirmedVotersWithoutBallotActions() {
    var readOnly by mutableStateOf(false)
    rule.setContent {
      RoamigoTheme {
        VoteRoute(
            repository,
            "trip",
            vote.uid,
            member.uid,
            {},
            modifier = Modifier.width(320.dp),
            readOnly = readOnly,
            userRepository = FakeUserRepository(member, failure = IllegalStateException()),
        )
      }
    }
    val notice = rule.onNodeWithText("Your vote is visible to other trip members.")
    notice.assertExists()
    rule.onNodeWithText("Update vote").assertExists()
    rule.runOnIdle { readOnly = true }
    notice.assertDoesNotExist()
    rule.onNodeWithText("Market").assertIsSelected().assertIsNotEnabled()
    rule.onNodeWithText("Update vote").assertDoesNotExist()
    group().performScrollTo().performClick()
    rule.onNodeWithText("Unknown traveler").assertIsDisplayed()

    rule.runOnIdle { repository.liveSource.value = VoteSnapshotSource.CACHED }
    list().assertDoesNotExist()
    group().assertDoesNotExist()
    rule.onNodeWithText("Market").assertIsSelected().assertIsNotEnabled()
  }

  @Test
  fun historicalDetailRequiresConfirmedFinalBallotsEvenWithProfiles() {
    repository.vote = vote.copy(status = VoteStatus.CLOSED)
    rule.setContent {
      RoamigoTheme {
        VoteRoute(
            repository,
            "trip",
            vote.uid,
            member.uid,
            {},
            readOnly = true,
            userRepository = users,
        )
      }
    }
    group().assertDoesNotExist()
    rule.runOnIdle { repository.finalSource.value = VoteSnapshotSource.SERVER_CONFIRMED }
    group().performScrollTo().performClick()
    rule.onNodeWithText("Mia").assertIsDisplayed()
    rule.runOnIdle { repository.finalSource.value = VoteSnapshotSource.CACHED }
    list().assertDoesNotExist()
    group().assertDoesNotExist()
    rule.onNodeWithText("Submit vote").assertDoesNotExist()
  }

  @Test
  fun failedProfileLookupLeavesCountAndUnknownTraveler() {
    val unavailable = FakeUserRepository(member, failure = IllegalStateException())
    rule.setContent {
      RoamigoTheme {
        VoteRoute(repository, "trip", vote.uid, member.uid, {}, userRepository = unavailable)
      }
    }
    group().performClick()
    rule.onNodeWithText("Unknown traveler").assertIsDisplayed()
    rule.onNodeWithText("Close").performClick()
    rule.onNodeWithText("1 vote", substring = true).assertExists()
  }

  @Test
  fun narrowCardShowsTwoInitialsAndAccurateOverflowWithScrollableFullList() {
    val voters =
        (0..9).map {
          if (it == 1) User("id1", "Bea", "file:///missing-photo")
          else User("id$it", "Traveler $it", null)
        }
    val profiles = voters.associate { it.uid to memberDisplayInfo(it.uid, it) }
    val long =
        vote.copy(
            options =
                listOf(
                    VoteOption("a", "A long walk along the river and lunch at the market"),
                    vote.options.last(),
                )
        )
    var size by mutableStateOf(3)
    var opened = 0
    rule.setContent {
      CompositionLocalProvider(
          LocalVoterProfiles provides profiles,
          LocalDensity provides Density(LocalDensity.current.density, 1.5f),
      ) {
        val result =
            calculateVoteResult(long.options, voters.take(size).reversed().map { ballot(it.uid) })
        RoamigoTheme {
          Box(Modifier.width(280.dp)) {
            VoteCard(
                long,
                { opened++ },
                summary =
                    LiveVoteSummary(result.counts, false, optionByVoter = result.optionByVoter),
            )
          }
        }
      }
    }
    rule.onNodeWithTag(C.Tag.friends_avatar_prefix + "id2", true).assertExists()
    rule.runOnIdle { size = 10 }
    rule.onNodeWithTag(C.Tag.friends_photo_prefix + "id1", true).assertExists()
    rule.onNodeWithText("B", useUnmergedTree = true).assertIsDisplayed()
    rule.onNodeWithText("T", useUnmergedTree = true).assertIsDisplayed()
    rule.onNodeWithText("+8", useUnmergedTree = true).assertIsDisplayed()
    rule.onNodeWithTag(C.Tag.friends_avatar_prefix + "id2", true).assertDoesNotExist()
    group().performClick()
    list().performScrollToNode(hasText("Traveler 0"))
    rule.onNodeWithText("Traveler 0").assertIsDisplayed()
    list().performScrollToNode(hasText("Traveler 9"))
    rule.onNodeWithText("Traveler 9").assertIsDisplayed()
    rule.onNodeWithText("Close").performClick()
    rule.runOnIdle { assertEquals(0, opened) }
  }

  @Test
  fun tiedCardListDoesNotOpenParentAndAggregateResultsHideVoters() {
    val closed = vote.copy(status = VoteStatus.CLOSED)
    var result by
        mutableStateOf(
            calculateVoteResult(vote.options, listOf(ballot("member"), ballot("other", "b")))
        )
    var opened = 0
    rule.setContent {
      CompositionLocalProvider(
          LocalVoterProfiles provides mapOf("member" to memberDisplayInfo("member", member))
      ) {
        RoamigoTheme { VoteCard(closed, { opened++ }, finalResult = result) }
      }
    }
    group().performClick()
    rule.onNodeWithText("Mia").assertIsDisplayed()
    rule.runOnIdle {
      assertEquals(0, opened)
      result = VoteResult(result.counts, result.winningOptionIds)
    }
    group().assertDoesNotExist()
    list().assertDoesNotExist()
  }
}
