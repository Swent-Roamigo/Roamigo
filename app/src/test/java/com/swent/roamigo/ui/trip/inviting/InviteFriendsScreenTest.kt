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
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.FakeTripInvitationService
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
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
  fun unidentifiedFriendCannotBeInvitedUntilRefreshResolvesProfile() {
    val state =
        mutableStateOf(
            InviteFriendsUiState(InvitationLoadState.READY, listOf(eligible.copy(name = null)))
        )
    var refreshes = 0
    val sends = mutableListOf<String>()
    rule.setContent {
      RoamigoTheme {
        InviteFriendsScreen(state.value, { refreshes++ }, { sends += it }, { _, _ -> })
      }
    }
    val tag = C.Tag.invite_friend_send_prefix + eligible.userId
    rule
        .onNodeWithText("Friend profiles are unavailable. Refresh before sending new invitations.")
        .assertIsDisplayed()
    rule.onNodeWithTag(tag).assertIsNotEnabled()
    rule.onNodeWithTag(C.Tag.direct_invite_refresh).performClick()
    assertEquals(1, refreshes)
    rule.runOnIdle { state.value = state.value.copy(friends = listOf(eligible)) }
    rule.onNodeWithTag(tag).performClick()
    assertEquals(listOf(eligible.userId), sends)
  }

  @Test
  fun partialProfilesWarnOnlyWhileAnUnidentifiedRecipientRemains() {
    val unknown = eligible.copy(userId = "unknown", name = null)
    val state =
        mutableStateOf(InviteFriendsUiState(InvitationLoadState.READY, listOf(eligible, unknown)))
    val sends = mutableListOf<String>()
    rule.setContent {
      RoamigoTheme { InviteFriendsScreen(state.value, {}, { sends += it }, { _, _ -> }) }
    }
    rule
        .onNodeWithText(
            "Some friend profiles are unavailable. Refresh to identify them before inviting."
        )
        .assertIsDisplayed()
    rule.onNodeWithTag(C.Tag.direct_invite_profile_feedback).assertIsDisplayed()
    rule.onNodeWithTag(C.Tag.invite_friend_send_prefix + unknown.userId).assertIsNotEnabled()
    rule.onNodeWithTag(C.Tag.invite_friend_send_prefix + eligible.userId).performClick()
    assertEquals(listOf(eligible.userId), sends)
    rule.runOnIdle {
      state.value = state.value.copy(friends = listOf(eligible, unknown.copy(isMember = true)))
    }
    rule.onNodeWithTag(C.Tag.direct_invite_profile_feedback).assertDoesNotExist()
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
    rule.runOnIdle {
      state.value =
          InviteFriendsUiState(
              loadState = InvitationLoadState.NOT_ALLOWED,
              actionError = R.string.direct_invite_invalid,
          )
    }
    rule.onNodeWithTag(C.Tag.direct_invite_error).assertIsDisplayed()
    rule.onNodeWithTag(C.Tag.direct_invite_action_error).assertIsDisplayed()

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

  @Test
  fun signedOutAccountCannotOpenInvitationSheet() {
    val service = FakeTripInvitationService()
    var dismissed = false

    rule.setContent {
      RoamigoTheme {
        DirectInvitationSheetRoute(
            tripId = "trip",
            service = service,
            friendRepository = FakeFriendRepository("alice"),
            tripRepository = FakeTripRepository(),
            userRepository = FakeUserRepository(User("alice", "Alice", null)),
            authRepository =
                FakeAuthRepository(
                    AuthenticatedUser("alice", "Alice", null, null),
                    initiallySignedIn = false,
                ),
            onDismiss = { dismissed = true },
        )
      }
    }

    rule.runOnIdle {
      assertEquals(true, dismissed)
      assertEquals(emptyList<String>(), service.createdFor)
      assertEquals(emptyList<String>(), service.sentInvitationsRequestedFor)
    }

    rule.onNodeWithTag(C.Tag.invite_friends_tab).assertDoesNotExist()
  }

  @Test
  fun endedSessionHidesStaleFriendRowsAndActions() {
    val state =
        mutableStateOf(
            InviteFriendsUiState(
                loadState = InvitationLoadState.READY,
                friends = listOf(eligible, pending),
                isFull = true,
                actionError = R.string.direct_invite_invalid,
            )
        )

    rule.setContent {
      RoamigoTheme {
        InviteFriendsScreen(
            state = state.value,
            onRefresh = {},
            onSend = {},
            onRevoke = { _, _ -> },
        )
      }
    }

    rule.onNodeWithTag(C.Tag.direct_invite_action_error).assertIsDisplayed()

    val revokeTag = C.Tag.invite_friend_revoke_prefix + pending.userId

    rule.onNodeWithTag(C.Tag.invite_friends_list).performScrollToNode(hasTestTag(revokeTag))

    rule.onNodeWithTag(revokeTag).assertIsDisplayed()

    rule.runOnIdle {
      state.value =
          state.value.copy(
              loadState = InvitationLoadState.SESSION_ENDED,
          )
    }

    rule.onNodeWithTag(C.Tag.invite_friend_row_prefix + eligible.userId).assertDoesNotExist()

    rule.onNodeWithTag(C.Tag.invite_friend_row_prefix + pending.userId).assertDoesNotExist()

    rule.onNodeWithTag(C.Tag.invite_friend_send_prefix + eligible.userId).assertDoesNotExist()

    rule.onNodeWithTag(revokeTag).assertDoesNotExist()

    rule.onNodeWithTag(C.Tag.direct_invite_action_error).assertDoesNotExist()

    rule.onNodeWithTag(C.Tag.direct_invite_refresh).assertDoesNotExist()

    rule.onNodeWithText("Same name").assertDoesNotExist()
  }
}
