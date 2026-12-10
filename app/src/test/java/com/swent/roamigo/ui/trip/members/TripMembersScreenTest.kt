// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.members

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class TripMembersScreenTest {
  @get:Rule val composeRule = createComposeRule()
  private var backs = 0
  private var retries = 0
  private var invites = 0
  private var deleteRequests = 0
  private var deleteConfirms = 0
  private var deleteDismissals = 0

  private val removed = mutableListOf<String>()
  private var failureShown = 0

  private fun show(
      state: TripMembersUiState,
      deletion: TripDeletionUiState = TripDeletionUiState.Idle,
  ) {
    composeRule.setContent {
      RoamigoTheme {
        TripMembersScreen(
            state,
            currentUserId = "alex",
            onBack = { backs++ },
            onRetry = { retries++ },
            onInviteClick = { invites++ },
            onRemoveMember = { removed += it },
            onRemovalFailureShown = { failureShown++ },
            deletion = deletion,
            onDeleteClick = { deleteRequests++ },
            onConfirmDelete = { deleteConfirms++ },
            onDismissDelete = { deleteDismissals++ },
        )
      }
    }
  }

  private val owned =
      TripMembersUiState.Loaded(
          listOf(TripMemberUiModel("alex", "Alex", true)),
          canInvite = true,
          canDelete = true,
      )

  @Test
  fun loadedMembersCanBeRefreshedManually() {
    show(owned)
    composeRule.onNodeWithTag(C.Tag.trip_members_refresh).performClick()
    composeRule.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun refreshIsDisabledWhileAMemberIsBeingRemoved() {
    show(
        owned.copy(
            members = owned.members + TripMemberUiModel("sam", "Sam", isOrganiser = false),
            canRemove = true,
            removingUserId = "sam",
        )
    )

    composeRule.onNodeWithTag(C.Tag.trip_members_refresh).assertIsDisplayed().assertIsNotEnabled()

    composeRule.runOnIdle { assertEquals(0, retries) }
  }

  @Test
  fun anEmojiAtTheStartOfANameIsShownWholeAsTheInitial() {
    show(
        TripMembersUiState.Loaded(
            listOf(TripMemberUiModel("sam", "\uD83D\uDE00 Sam", isOrganiser = false))
        )
    )

    // The initial is the whole emoji, not half of its surrogate pair.
    composeRule.onNodeWithText("\uD83D\uDE00", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun listsMembersWithRolesAndMarksTheCurrentUser() {
    show(
        TripMembersUiState.Loaded(
            listOf(
                TripMemberUiModel("alex", "Alex", isOrganiser = true),
                TripMemberUiModel("sam", "Sam", isOrganiser = false),
                TripMemberUiModel("ghost", "", isOrganiser = false),
            ),
            canInvite = true,
        )
    )

    composeRule.onNodeWithText("Alex (you)").assertIsDisplayed()
    composeRule.onNodeWithText("Organiser").assertIsDisplayed()
    composeRule.onNodeWithText("Sam").assertIsDisplayed()
    composeRule.onNodeWithText("Unknown traveler").assertIsDisplayed()
    composeRule.onNodeWithText("3 members").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_members_invite).assertIsDisplayed()
  }

  @Test
  fun onlyBuildsTheRowsNearTheVisibleOnes() {
    val members = List(300) { TripMemberUiModel("m$it", "Member $it", isOrganiser = it == 0) }
    show(TripMembersUiState.Loaded(members))

    composeRule.onNodeWithTag(C.Tag.trip_members_row_prefix + "m0").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_members_row_prefix + "m299").assertDoesNotExist()

    composeRule
        .onNodeWithTag(C.Tag.trip_members_list)
        .performScrollToNode(hasTestTag(C.Tag.trip_members_row_prefix + "m299"))
    composeRule.onNodeWithTag(C.Tag.trip_members_row_prefix + "m299").assertIsDisplayed()
  }

  @Test
  fun showsAProgressIndicatorWhileTheMembersLoad() {
    show(TripMembersUiState.Loading)

    composeRule
        .onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
        .assertIsDisplayed()
    composeRule.onNodeWithText("Retry").assertDoesNotExist()
  }

  @Test
  fun backAndRetryAreForwardedToTheCaller() {
    show(TripMembersUiState.Error)

    composeRule.onNodeWithText("Unable to load members. Please try again.").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_members_invite).assertDoesNotExist()
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.onNodeWithTag(C.Tag.trip_members_back).performClick()

    composeRule.runOnIdle {
      assertEquals(1, retries)
      assertEquals(1, backs)
    }
  }

  @Test
  fun inviteIsHiddenUntilOwnershipIsKnown() {
    show(TripMembersUiState.Loading)

    composeRule.onNodeWithTag(C.Tag.trip_members_invite).assertDoesNotExist()
  }

  @Test
  fun nonOwnerCannotInvite() {
    show(
        TripMembersUiState.Loaded(
            listOf(
                TripMemberUiModel("sam", "Sam", true),
                TripMemberUiModel("alex", "Alex", false),
            )
        )
    )

    composeRule.onNodeWithTag(C.Tag.trip_members_invite).assertDoesNotExist()
  }

  @Test
  fun displayedOrganizerRoleDoesNotOverrideInvitationPermission() {
    show(
        TripMembersUiState.Loaded(
            listOf(TripMemberUiModel("alex", "Alex", true)),
            canInvite = false,
        )
    )

    composeRule.onNodeWithText("Organiser").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_members_invite).assertDoesNotExist()
  }

  @Test
  fun ownerCanInvite() {
    show(
        TripMembersUiState.Loaded(
            listOf(TripMemberUiModel("alex", "Alex", true)),
            canInvite = true,
        )
    )

    composeRule.onNodeWithTag(C.Tag.trip_members_invite).assertTextEquals("Invite").performClick()

    composeRule.runOnIdle { assertEquals(1, invites) }
  }

  @Test
  @Config(qualifiers = "en-rUS-w796dp-h340dp-land-xhdpi")
  fun landscapeKeepsInviteVisibleAndTheLastMemberReachable() {
    assertInviteVisibleAndLastMemberReachable()
  }

  @Test
  @Config(qualifiers = "en-rUS-w320dp-h480dp-xhdpi")
  fun smallDisplayKeepsInviteVisibleAndTheLastMemberReachable() {
    assertInviteVisibleAndLastMemberReachable()
  }

  private fun assertInviteVisibleAndLastMemberReachable() {
    val members =
        List(30) {
          TripMemberUiModel(
              if (it == 0) "alex" else "m$it",
              "Member $it",
              isOrganiser = it == 0,
          )
        }
    show(TripMembersUiState.Loaded(members, canInvite = true))

    composeRule.onNodeWithTag(C.Tag.trip_members_invite).assertIsDisplayed()
    composeRule
        .onNodeWithTag(C.Tag.trip_members_list)
        .performScrollToNode(hasTestTag(C.Tag.trip_members_row_prefix + "m29"))
    composeRule.onNodeWithTag(C.Tag.trip_members_row_prefix + "m29").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_members_invite).assertIsDisplayed()
  }

  private val team =
      listOf(
          TripMemberUiModel("alex", "Alex", isOrganiser = true),
          TripMemberUiModel("sam", "Sam", isOrganiser = false),
      )

  @Test
  fun theOrganiserSeesRemoveOnOtherMembersButNotOnThemselves() {
    show(TripMembersUiState.Loaded(team, canRemove = true))

    composeRule.onNodeWithTag(C.Tag.trip_members_remove_prefix + "sam").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_members_remove_prefix + "alex").assertDoesNotExist()
  }

  @Test
  fun otherMembersSeeNoRemoveButtons() {
    show(TripMembersUiState.Loaded(team, canRemove = false))

    composeRule.onNodeWithTag(C.Tag.trip_members_remove_prefix + "sam").assertDoesNotExist()
  }

  @Test
  fun removingAsksFirstAndOnlyConfirmingRemoves() {
    show(TripMembersUiState.Loaded(team, canRemove = true))

    composeRule.onNodeWithTag(C.Tag.trip_members_remove_prefix + "sam").performClick()
    composeRule.onNodeWithText("Remove Sam?").assertIsDisplayed()
    composeRule.onNodeWithText("Keep").performClick()
    assertEquals(emptyList<String>(), removed)

    composeRule.onNodeWithTag(C.Tag.trip_members_remove_prefix + "sam").performClick()
    composeRule.onNodeWithTag(C.Tag.trip_members_remove_confirm).performClick()
    assertEquals(listOf("sam"), removed)
  }

  @Test
  fun aRemovalInProgressShowsProgressAndDisablesTheOtherButtons() {
    val third = TripMemberUiModel("kim", "Kim", isOrganiser = false)
    show(TripMembersUiState.Loaded(team + third, canRemove = true, removingUserId = "sam"))

    composeRule.onNodeWithTag(C.Tag.trip_members_removing).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_members_remove_prefix + "kim").assertIsNotEnabled()
  }

  @Test
  fun eachRemoveButtonNamesTheMemberItRemoves() {
    show(TripMembersUiState.Loaded(team, canRemove = true))

    composeRule.onNodeWithContentDescription("Remove Sam").assertIsDisplayed()
  }

  @Test
  fun aFailedRemovalIsExplainedAndCanBeDismissed() {
    show(TripMembersUiState.Loaded(team, canRemove = true, removalFailed = true))

    composeRule
        .onNodeWithText("Could not remove that person. Please try again.")
        .assertIsDisplayed()
    composeRule.onNodeWithText("Dismiss").performClick()
    assertEquals(1, failureShown)
  }

  @Test
  fun aMemberWithoutANameIsAskedAboutAsAnUnknownTraveler() {
    val unnamed = TripMemberUiModel("kim", "", isOrganiser = false)
    show(TripMembersUiState.Loaded(listOf(unnamed), canRemove = true))

    composeRule.onNodeWithTag(C.Tag.trip_members_remove_prefix + "kim").performClick()
    composeRule.onNodeWithText("Remove Unknown traveler?").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_members_remove_confirm).performClick()
    assertEquals(listOf("kim"), removed)
  }

  @Test
  fun theQuestionSurvivesUpdatesAndFollowsAMemberWhoIsRenamedWhileItIsOpen() {
    val state =
        mutableStateOf<TripMembersUiState>(TripMembersUiState.Loaded(team, canRemove = true))
    composeRule.setContent {
      RoamigoTheme {
        TripMembersScreen(
            state.value,
            currentUserId = "alex",
            onBack = {},
            onRetry = {},
            onInviteClick = {},
            onRemoveMember = { removed += it },
            onRemovalFailureShown = {},
        )
      }
    }
    composeRule.onNodeWithTag(C.Tag.trip_members_remove_prefix + "sam").performClick()
    composeRule.onNodeWithText("Remove Sam?").assertIsDisplayed()

    // Another removal fails while the question is open: the question stays and still names Sam.
    composeRule.runOnIdle {
      state.value = TripMembersUiState.Loaded(team, canRemove = true, removalFailed = true)
    }
    composeRule.onNodeWithText("Remove Sam?").assertIsDisplayed()

    // The profile loads a fuller name while the question is open; confirming still removes Sam.
    composeRule.runOnIdle {
      state.value =
          TripMembersUiState.Loaded(
              team.map { if (it.userId == "sam") it.copy(name = "Samuel") else it },
              canRemove = true,
          )
    }
    composeRule.onNodeWithText("Remove Samuel?").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_members_remove_confirm).performClick()
    assertEquals(listOf("sam"), removed)
  }

  @Test
  fun theOwnerCanAskToDeleteTheTrip() {
    show(owned)

    composeRule
        .onNodeWithTag(C.Tag.trip_members_delete)
        .assertTextEquals("Delete trip")
        .performClick()

    composeRule.runOnIdle { assertEquals(1, deleteRequests) }
  }

  @Test
  fun aMemberDoesNotSeeTheDeleteAction() {
    show(owned.copy(canDelete = false))

    composeRule.onNodeWithTag(C.Tag.trip_members_delete).assertDoesNotExist()
  }

  @Test
  fun theConfirmationStatesTheConsequenceAndForwardsBothChoices() {
    show(owned, TripDeletionUiState.Confirming)

    composeRule
        .onNodeWithText("votes, suggestions and photos are removed", substring = true)
        .assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_delete_confirm).assertIsEnabled().performClick()
    composeRule.onNodeWithText("Cancel").performClick()

    composeRule.runOnIdle {
      assertEquals(1, deleteConfirms)
      assertEquals(1, deleteDismissals)
    }
  }

  @Test
  fun bothButtonsAreDisabledWhileTheDeletionRuns() {
    show(owned, TripDeletionUiState.Deleting)

    composeRule.onNodeWithTag(C.Tag.trip_delete_confirm).assertIsNotEnabled()
    composeRule.onNodeWithText("Deleting…").assertIsDisplayed()
    composeRule.onNodeWithText("Cancel").assertIsNotEnabled().performClick()

    composeRule.runOnIdle { assertEquals(0, deleteDismissals) }
  }

  @Test
  fun aFailureIsExplainedAndCanBeRetried() {
    show(owned, TripDeletionUiState.Failed(notAllowed = false))

    composeRule.onNodeWithText("Check your connection", substring = true).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_delete_confirm).performClick()

    composeRule.runOnIdle { assertEquals(1, deleteConfirms) }
  }

  @Test
  fun aRefusalSaysOnlyTheOrganiserCanDeleteAndOffersNoRetry() {
    show(owned, TripDeletionUiState.Failed(notAllowed = true))

    composeRule
        .onNodeWithText("Only the organiser can delete this trip.", substring = true)
        .assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_delete_confirm).assertDoesNotExist()
    composeRule.onNodeWithText("Cancel").performClick()

    composeRule.runOnIdle { assertEquals(1, deleteDismissals) }
  }

  @Test
  @Config(qualifiers = "en-rUS-w796dp-h340dp-land-xhdpi")
  fun landscapeKeepsTheDeleteActionReachable() {
    val members = List(30) { TripMemberUiModel(if (it == 0) "alex" else "m$it", "M $it", it == 0) }
    show(owned.copy(members = members))

    composeRule
        .onNodeWithTag(C.Tag.trip_members_list)
        .performScrollToNode(hasTestTag(C.Tag.trip_members_delete))
    composeRule.onNodeWithTag(C.Tag.trip_members_delete).assertIsDisplayed()
  }
}
