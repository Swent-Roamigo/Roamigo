// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.inviting

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthRepository
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.trip.inviting.DirectInvitationKey
import com.swent.roamigo.model.trip.inviting.FakeTripInvitationService
import com.swent.roamigo.model.trip.inviting.IncomingTripInvitation
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS-w400dp-h840dp")
class IncomingInvitationsScreenTest {
  @get:Rule val rule = createComposeRule()

  private val first =
      IncomingTripInvitation(
          key = DirectInvitationKey("first", "generation-1"),
          tripId = "lisbon",
          tripName = "Lisbon",
          inviterUserId = "alice",
          inviterName = "Alice",
          expiresAt = Instant.parse("2100-01-02T12:00:00Z"),
      )

  private val second =
      first.copy(
          key = DirectInvitationKey("second", "generation-2"),
          tripId = "paris",
          tripName = "Paris",
          inviterUserId = "sarah",
          inviterName = null,
      )

  private val state = mutableStateOf(IncomingInvitationsUiState())
  private val accepted = mutableListOf<DirectInvitationKey>()
  private val declined = mutableListOf<DirectInvitationKey>()
  private val retried = mutableListOf<UnconfirmedInvitationResponse>()
  private val dismissed = mutableListOf<UnconfirmedInvitationResponse>()
  private var refreshes = 0
  private var backs = 0

  private fun show() {
    rule.setContent {
      RoamigoTheme {
        IncomingInvitationsScreen(
            state = state.value,
            onBack = { backs++ },
            onRefresh = { refreshes++ },
            onAccept = { accepted += it },
            onDecline = { declined += it },
            onRetryResponse = { retried += it },
            onDismissResponse = { dismissed += it },
            zoneId = ZoneOffset.UTC,
        )
      }
    }
  }

  private fun ready(vararg invitations: IncomingTripInvitation) =
      IncomingInvitationsUiState(
          loadState = InvitationLoadState.READY,
          invitations = invitations.toList(),
      )

  private fun scrollTo(tag: String) =
      rule.onNodeWithTag(C.Tag.incoming_invites_list).performScrollToNode(hasTestTag(tag))

  private fun acceptTag(invitation: IncomingTripInvitation) =
      C.Tag.incoming_invites_accept_prefix + invitation.key.invitationId

  private fun declineTag(invitation: IncomingTripInvitation) =
      C.Tag.incoming_invites_decline_prefix + invitation.key.invitationId

  @Test
  fun loadingTransitionsToEmptyAndRefreshIsAvailable() {
    show()

    rule.onNodeWithTag(C.Tag.direct_invite_loading).assertIsDisplayed()
    rule.onNodeWithTag(C.Tag.direct_invite_refresh).assertIsNotEnabled()

    rule.runOnIdle { state.value = ready() }

    rule.onNodeWithTag(C.Tag.direct_invite_loading).assertDoesNotExist()
    rule.onNodeWithText("You have no pending trip invitations.").assertIsDisplayed()
    rule.onNodeWithTag(C.Tag.direct_invite_refresh).performClick()

    assertEquals(1, refreshes)
    assertEquals(emptyList<DirectInvitationKey>(), accepted)
    assertEquals(emptyList<DirectInvitationKey>(), declined)
  }

  @Test
  fun rowsDisplayTripAndInviterInformationAndForwardExactKeys() {
    state.value = ready(first, second)
    show()

    rule.onNodeWithText("Lisbon").assertIsDisplayed()
    rule.onNodeWithText("Invited by Alice").assertIsDisplayed()

    rule
        .onNode(
            hasText("Expires Jan 2, 2100", substring = true) and
                hasAnyAncestor(
                    hasTestTag(C.Tag.incoming_invites_row_prefix + first.key.invitationId)
                )
        )
        .assertIsDisplayed()

    scrollTo(acceptTag(first))
    rule.onNodeWithTag(acceptTag(first)).performClick()

    scrollTo(declineTag(second))
    rule.onNodeWithTag(declineTag(second)).performClick()

    assertEquals(listOf(first.key), accepted)
    assertEquals(listOf(second.key), declined)
  }

  @Test
  fun missingAndBlankInviterNamesUseFallback() {
    state.value =
        ready(
            second,
            first.copy(inviterName = "   "),
        )

    show()

    val fallback =
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .targetContext
            .getString(R.string.notifications_trip_inviter_unknown)

    for (invitation in listOf(first, second)) {
      val tag = C.Tag.incoming_invites_row_prefix + invitation.key.invitationId

      scrollTo(tag)

      rule.onNode(hasText(fallback) and hasAnyAncestor(hasTestTag(tag))).assertIsDisplayed()
    }
  }

  @Test
  fun aReplacementGenerationUsesItsNewKey() {
    state.value = ready(first)
    show()

    val replacement = first.copy(key = first.key.copy(requestId = "generation-3"))

    rule.runOnIdle { state.value = ready(replacement) }

    scrollTo(acceptTag(replacement))
    rule.onNodeWithTag(acceptTag(replacement)).performClick()

    assertEquals(listOf(replacement.key), accepted)
  }

  @Test
  fun failedAndNotAllowedStatesPreventResponses() {
    state.value =
        ready(first)
            .copy(
                loadState = InvitationLoadState.FAILED,
                actionError = R.string.direct_invite_full,
            )

    show()

    rule.onNodeWithTag(C.Tag.direct_invite_error).assertIsDisplayed()
    rule.onNodeWithTag(C.Tag.direct_invite_action_error).assertIsDisplayed()

    scrollTo(acceptTag(first))
    rule.onNodeWithTag(acceptTag(first)).assertIsNotEnabled()

    scrollTo(declineTag(first))
    rule.onNodeWithTag(declineTag(first)).assertIsNotEnabled()

    rule.runOnIdle {
      state.value =
          IncomingInvitationsUiState(
              loadState = InvitationLoadState.NOT_ALLOWED,
          )
    }

    scrollTo(C.Tag.direct_invite_refresh)
    rule.onNodeWithTag(C.Tag.direct_invite_refresh).performClick()

    rule.onNodeWithTag(acceptTag(first)).assertDoesNotExist()
    assertEquals(1, refreshes)
  }

  @Test
  fun processingDisablesAllResponsesAndRefresh() {
    state.value = ready(first, second).copy(processingKey = first.key)
    show()

    scrollTo(C.Tag.direct_invite_refresh)

    rule.onNodeWithTag(C.Tag.direct_invite_refresh).assertIsNotEnabled().performTouchInput {
      click()
    }

    scrollTo(acceptTag(first))

    rule.onNodeWithTag(acceptTag(first)).assertIsNotEnabled().performTouchInput { click() }

    scrollTo(declineTag(second))

    rule.onNodeWithTag(declineTag(second)).assertIsNotEnabled().performTouchInput { click() }

    rule.runOnIdle {
      assertEquals(0, refreshes)
      assertEquals(emptyList<DirectInvitationKey>(), accepted)
      assertEquals(emptyList<DirectInvitationKey>(), declined)
    }
  }

  @Test
  fun responseRecoveryIsSeparateFromOrdinaryRefresh() {
    val request = UnconfirmedInvitationResponse(first.key, IncomingInvitationAction.ACCEPT)

    state.value =
        ready(second)
            .copy(
                unconfirmedResponse = request,
                actionError = R.string.direct_invite_action_failed,
            )
    show()

    scrollTo(C.Tag.incoming_invites_retry)
    rule.onNodeWithTag(C.Tag.incoming_invites_retry).performClick()

    scrollTo(C.Tag.direct_invite_refresh)
    rule.onNodeWithTag(C.Tag.direct_invite_refresh).performClick()

    scrollTo(C.Tag.incoming_invites_dismiss)
    rule.onNodeWithTag(C.Tag.incoming_invites_dismiss).performClick()

    assertEquals(listOf(request), retried)
    assertEquals(listOf(request), dismissed)
    assertEquals(1, refreshes)
    assertEquals(emptyList<DirectInvitationKey>(), accepted)
    assertEquals(emptyList<DirectInvitationKey>(), declined)

    scrollTo(acceptTag(second))
    rule.onNodeWithTag(acceptTag(second)).assertIsNotEnabled()

    rule.runOnIdle { state.value = state.value.copy(processingKey = first.key) }

    scrollTo(C.Tag.incoming_invites_retry)
    rule.onNodeWithTag(C.Tag.incoming_invites_retry).assertIsNotEnabled()

    scrollTo(C.Tag.incoming_invites_dismiss)
    rule.onNodeWithTag(C.Tag.incoming_invites_dismiss).assertIsNotEnabled()
  }

  @Test
  fun endedSessionHidesInvitationAndRecoveryData() {
    val request =
        UnconfirmedInvitationResponse(
            first.key,
            IncomingInvitationAction.ACCEPT,
        )

    state.value =
        ready(first)
            .copy(
                actionError = R.string.direct_invite_action_failed,
                unconfirmedResponse = request,
            )

    show()

    rule.onNodeWithTag(C.Tag.direct_invite_action_error).assertIsDisplayed()

    scrollTo(C.Tag.incoming_invites_recovery)

    rule.onNodeWithTag(C.Tag.incoming_invites_recovery).assertIsDisplayed()

    rule.runOnIdle {
      // Deliberately retain stale data to verify the screen's session guard.
      state.value =
          state.value.copy(
              loadState = InvitationLoadState.SESSION_ENDED,
          )
    }

    rule.onNodeWithText("Lisbon").assertDoesNotExist()
    rule.onNodeWithTag(acceptTag(first)).assertDoesNotExist()
    rule.onNodeWithTag(declineTag(first)).assertDoesNotExist()

    rule.onNodeWithTag(C.Tag.incoming_invites_recovery).assertDoesNotExist()

    rule.onNodeWithTag(C.Tag.direct_invite_action_error).assertDoesNotExist()

    rule.onNodeWithTag(C.Tag.direct_invite_refresh).assertDoesNotExist()

    rule.onNodeWithTag(C.Tag.direct_invite_loading).assertDoesNotExist()

    rule.runOnIdle {
      assertEquals(0, refreshes)
      assertEquals(emptyList<DirectInvitationKey>(), accepted)
      assertEquals(emptyList<DirectInvitationKey>(), declined)
      assertEquals(emptyList<UnconfirmedInvitationResponse>(), retried)
      assertEquals(emptyList<UnconfirmedInvitationResponse>(), dismissed)
    }
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h320dp-land")
  fun actionsRemainReachableInLandscape() {
    state.value = ready(first, second)
    show()

    scrollTo(acceptTag(second))
    rule.onNodeWithTag(acceptTag(second)).performClick()

    scrollTo(declineTag(second))
    rule.onNodeWithTag(declineTag(second)).performClick()

    assertEquals(listOf(second.key), accepted)
    assertEquals(listOf(second.key), declined)
  }

  @Test
  fun routeRejectsAnExpiredSessionBeforeLoadingInvitations() {
    val user = AuthenticatedUser("alex", "Alex", null, null)

    val auth =
        FakeAuthRepository(
            user,
            initiallySignedIn = false,
        )

    val service = FakeTripInvitationService().apply { incomingInvitations += first }

    var sessionEnds = 0
    val joinedTrips = mutableListOf<String>()

    rule.setContent {
      RoamigoTheme {
        IncomingInvitationsRoute(
            service = service,
            authRepository = auth,
            currentUserId = user.uid,
            onBack = {},
            onSessionEnded = { sessionEnds++ },
            onAccepted = { joinedTrips += it },
        )
      }
    }

    rule.waitUntil(5_000) { rule.runOnUiThread { sessionEnds == 1 } }

    rule.onNodeWithTag(C.Tag.incoming_invites_screen).assertDoesNotExist()

    rule.onNodeWithText("Lisbon").assertDoesNotExist()

    rule.runOnIdle {
      assertEquals(1, sessionEnds)
      assertEquals(0, service.incomingInvitationsRequested)
      assertEquals(emptyList<DirectInvitationKey>(), service.directAccepted)
      assertEquals(emptyList<DirectInvitationKey>(), service.directDeclined)
      assertEquals(emptyList<String>(), joinedTrips)
    }
  }

  @Test
  fun routeClosesWhenTheObservedSessionEnds() {
    val user = AuthenticatedUser("alex", "Alex", null, null)

    val auth =
        FakeAuthRepository(
            user,
            initiallySignedIn = true,
        )

    val observedAccount = MutableStateFlow<AuthenticatedUser?>(user)

    val observedAuth =
        object : AuthRepository by auth {
          override fun observeCurrentUser() = observedAccount
        }

    val service = FakeTripInvitationService().apply { incomingInvitations += first }

    var sessionEnds = 0
    val joinedTrips = mutableListOf<String>()

    rule.setContent {
      RoamigoTheme {
        IncomingInvitationsRoute(
            service = service,
            authRepository = observedAuth,
            currentUserId = user.uid,
            onBack = {},
            onSessionEnded = { sessionEnds++ },
            onAccepted = { joinedTrips += it },
        )
      }
    }

    rule.onNodeWithText("Lisbon").assertIsDisplayed()

    rule.runOnIdle {
      assertEquals(0, sessionEnds)
      observedAccount.value = null
    }

    rule.waitUntil(5_000) { rule.runOnUiThread { sessionEnds == 1 } }

    rule.onNodeWithText("Lisbon").assertDoesNotExist()

    rule.onNodeWithTag(acceptTag(first)).assertDoesNotExist()

    rule.onNodeWithTag(declineTag(first)).assertDoesNotExist()

    rule.onNodeWithTag(C.Tag.direct_invite_refresh).assertDoesNotExist()

    rule.runOnIdle {
      assertEquals(user, observedAuth.getCurrentUser())
      assertEquals(1, sessionEnds)
      assertEquals(emptyList<DirectInvitationKey>(), service.directAccepted)
      assertEquals(emptyList<DirectInvitationKey>(), service.directDeclined)
      assertEquals(emptyList<String>(), joinedTrips)
    }
  }

  @Test
  fun screenPreservesCallerModifierAndBackInvokesCallback() {
    state.value = ready(first)

    val backLabel =
        InstrumentationRegistry.getInstrumentation()
            .targetContext
            .getString(R.string.notifications_back)

    rule.setContent {
      RoamigoTheme {
        IncomingInvitationsScreen(
            state = state.value,
            onBack = { backs++ },
            onRefresh = { refreshes++ },
            onAccept = { accepted += it },
            onDecline = { declined += it },
            onRetryResponse = { retried += it },
            onDismissResponse = { dismissed += it },
            modifier =
                Modifier.semantics { contentDescription = "Incoming invitations destination" },
            zoneId = ZoneOffset.UTC,
        )
      }
    }

    rule.onNodeWithContentDescription("Incoming invitations destination").assertIsDisplayed()

    rule.onNodeWithContentDescription(backLabel).assertIsDisplayed().performClick()

    rule.runOnIdle {
      assertEquals(1, backs)
      assertEquals(0, refreshes)
      assertEquals(emptyList<DirectInvitationKey>(), accepted)
      assertEquals(emptyList<DirectInvitationKey>(), declined)
      assertEquals(emptyList<UnconfirmedInvitationResponse>(), retried)
      assertEquals(emptyList<UnconfirmedInvitationResponse>(), dismissed)
    }
  }

  @Test
  fun sharedAccountGuardDoesNotRebindToAnotherAccount() {
    val alex = AuthenticatedUser("alex", "Alex", null, null)
    val bob = AuthenticatedUser("bob", "Bob", null, null)
    val auth = FakeAuthRepository(alex, initiallySignedIn = true)
    val presentedAccount = mutableStateOf(alex.uid)
    var sessionEnds = 0

    rule.setContent {
      RoamigoTheme {
        Column {
          val currentUserId = presentedAccount.value

          Text("Parent account: $currentUserId")

          val account =
              rememberInvitationAccount(
                  authRepository = auth,
                  currentUserId = currentUserId,
                  onEnded = { sessionEnds++ },
              )

          if (account != null) {
            Text("Bound account: $account")
          }
        }
      }
    }

    rule.onNodeWithText("Parent account: alex").assertIsDisplayed()
    rule.onNodeWithText("Bound account: alex").assertIsDisplayed()

    rule.runOnIdle {
      assertEquals(0, sessionEnds)
      auth.setCurrentAccount(bob)
      presentedAccount.value = bob.uid
    }

    rule.waitForIdle()

    rule.onNodeWithText("Parent account: bob").assertIsDisplayed()
    rule.onNodeWithText("Bound account: alex").assertDoesNotExist()
    rule.onNodeWithText("Bound account: bob").assertDoesNotExist()

    rule.runOnIdle {
      assertEquals(bob, auth.getCurrentUser())
      assertEquals(1, sessionEnds)
    }
  }
}
