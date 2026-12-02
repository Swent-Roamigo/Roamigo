// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.FakeTripInvitationService
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS-w400dp-h840dp")
class InviteFriendsScreenTest {
  @get:Rule val rule = createComposeRule()

  private val key = DirectInvitationKey("invitation", "generation")

  private val eligible = InviteFriendRow("bob", "Same name", null, false, null)

  private val pending = InviteFriendRow("carol", "Same name", null, false, key)

  private val member = InviteFriendRow("dana", null, null, true, null)

  @Test
  fun friendRowsUseIdsAndOnlyExposeEligibleActions() {
    val sends = mutableListOf<String>()
    val revokes = mutableListOf<Pair<String, DirectInvitationKey>>()

    rule.setContent {
      RoamigoTheme {
        InviteFriendsScreen(
            InviteFriendsUiState(
                InvitationLoadState.READY,
                listOf(eligible, pending, member),
            ),
            {},
            { sends += it },
            { user, generation -> revokes += user to generation },
        )
      }
    }

    rule.onNodeWithTag(C.Tag.invite_friend_send_prefix + "bob").performClick()

    rule.onNodeWithTag(C.Tag.invite_friend_revoke_prefix + "carol").performClick()

    rule.onNodeWithTag(C.Tag.invite_friend_send_prefix + "dana").assertDoesNotExist()

    rule.onNodeWithText("Invitation pending").assertIsDisplayed()
    rule.onNodeWithText("Already a member").assertIsDisplayed()
    rule.onNodeWithText("Unknown traveler").assertIsDisplayed()

    assertEquals(listOf("bob"), sends)
    assertEquals(listOf("carol" to key), revokes)
  }

  @Test
  fun fullAndFailedStatesDisableSendingAndAllowRefresh() {
    val state =
        mutableStateOf(
            InviteFriendsUiState(
                InvitationLoadState.READY,
                listOf(eligible),
                isFull = true,
            )
        )

    var retries = 0

    rule.setContent {
      RoamigoTheme {
        InviteFriendsScreen(
            state.value,
            { retries++ },
            {},
            { _, _ -> },
        )
      }
    }

    rule.onNodeWithTag(C.Tag.invite_friend_send_prefix + "bob").assertIsNotEnabled()

    rule.runOnIdle {
      state.value =
          state.value.copy(
              loadState = InvitationLoadState.FAILED,
              isFull = false,
          )
    }

    rule.onNodeWithTag(C.Tag.direct_invite_error).assertIsDisplayed()

    rule.onNodeWithTag(C.Tag.invite_friend_send_prefix + "bob").assertIsNotEnabled()

    rule.onNodeWithTag(C.Tag.direct_invite_refresh).performClick()

    assertEquals(1, retries)
  }

  @Test
  fun loadingEmptyAndSignedOutAreDistinct() {
    val state = mutableStateOf(InviteFriendsUiState())

    rule.setContent { RoamigoTheme { InviteFriendsScreen(state.value, {}, {}, { _, _ -> }) } }

    rule.onNodeWithTag(C.Tag.direct_invite_loading).assertIsDisplayed()

    rule.runOnIdle { state.value = InviteFriendsUiState(InvitationLoadState.READY) }

    rule.onNodeWithText("You have no friends to invite yet.").assertIsDisplayed()

    rule.runOnIdle { state.value = InviteFriendsUiState(InvitationLoadState.SESSION_ENDED) }

    rule.onNodeWithTag(C.Tag.direct_invite_refresh).assertDoesNotExist()
  }

  @Test
  fun activeMutationDisablesOtherInvitationActions() {
    rule.setContent {
      RoamigoTheme {
        InviteFriendsScreen(
            InviteFriendsUiState(
                loadState = InvitationLoadState.READY,
                friends = listOf(eligible, pending),
                processingUserId = "bob",
            ),
            {},
            {},
            { _, _ -> },
        )
      }
    }

    rule.onNodeWithTag(C.Tag.invite_friend_send_prefix + "bob").assertIsNotEnabled()

    rule.onNodeWithTag(C.Tag.invite_friend_revoke_prefix + "carol").assertIsNotEnabled()

    rule.onNodeWithTag(C.Tag.direct_invite_refresh).assertIsNotEnabled()
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h320dp-land")
  fun lastFriendRemainsReachableInLandscape() {
    val service = FakeTripInvitationService()

    val rows =
        List(30) {
          eligible.copy(
              userId = "friend$it",
              name = "Friend $it",
          )
        }

    rule.setContent {
      RoamigoTheme {
        InviteRoute(
            tripId = "trip",
            service = service,
            friendsContent = {
              InviteFriendsScreen(
                  InviteFriendsUiState(
                      InvitationLoadState.READY,
                      rows,
                  ),
                  {},
                  {},
                  { _, _ -> },
              )
            },
            onDismiss = {},
        )
      }
    }

    rule.onNodeWithTag(C.Tag.invite_friends_tab).performClick()

    val tag = C.Tag.invite_friend_send_prefix + "friend29"

    rule.onNodeWithTag(C.Tag.invite_friends_list).performScrollToNode(hasTestTag(tag))

    rule.onNodeWithTag(tag).assertIsDisplayed()
    rule.onNodeWithTag(C.Tag.invite_link_tab).assertIsDisplayed()
  }
}
