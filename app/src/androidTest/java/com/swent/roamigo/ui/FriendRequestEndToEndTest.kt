// AI assistance was used for implementation support.
package com.swent.roamigo.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.firestore.Source
import com.swent.roamigo.EmulatorMember
import com.swent.roamigo.emulatorCall
import com.swent.roamigo.model.authentication.AuthRepositoryFirebase
import com.swent.roamigo.model.destination.FakeDestinationRepository
import com.swent.roamigo.model.friends.FriendRequest
import com.swent.roamigo.model.friends.friendshipDocumentId
import com.swent.roamigo.model.friends.otherUserId
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.waitFor
import com.swent.roamigo.waitUntilGone
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Someone sends a friend request and the person who receives it answers from the Friends screen.
 * Only the recipient is driven through the UI; the sender is a second account on the same
 * emulators. The profile of the sender, the request and the friendship all go through the real
 * repositories and the Firestore rules, and each answer is checked from the sender's side too.
 *
 * Requires the Auth and Firestore emulators for demo-roamigo.
 */
@RunWith(AndroidJUnit4::class)
class FriendRequestEndToEndTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
  private lateinit var sender: EmulatorMember
  private lateinit var recipient: EmulatorMember
  private lateinit var request: FriendRequest

  @Before
  fun setUp(): Unit = runBlocking {
    withTimeout(60_000.milliseconds) {
      sender = EmulatorMember.signIn(composeRule.activity, "sender", "Maya")
      recipient = EmulatorMember.signIn(composeRule.activity, "recipient", "Alex")
      request = sender.friends.sendFriendRequest(recipient.uid)
    }
  }

  @After
  fun tearDown() {
    if (::recipient.isInitialized) recipient.close()
    if (::sender.isInitialized) sender.close()
  }

  @Test
  fun acceptingARequestMakesBothPeopleFriends() {
    openFriendsAsRecipient()
    composeRule.onNodeWithTag(C.Tag.friends_accept_prefix + request.uid).performClick()

    // The request becomes a friend in the list, with the name the sender published.
    composeRule.waitUntilGone(hasTestTag(C.Tag.friends_incoming_request_prefix + request.uid))
    composeRule.waitFor(sender.displayName.shownIn(C.Tag.friends_friend_row))

    assertEquals("ACCEPTED", friendshipStatus())
    assertEquals(listOf(recipient.uid), friendIdsAsSender())
    assertTrue(pendingRequestIdsForRecipient().isEmpty())
  }

  @Test
  fun decliningARequestLeavesNoFriendshipForEitherPerson() {
    openFriendsAsRecipient()
    composeRule.onNodeWithTag(C.Tag.friends_decline_prefix + request.uid).performClick()

    composeRule.waitUntilGone(hasTestTag(C.Tag.friends_incoming_request_prefix + request.uid))
    composeRule.onAllNodes(hasTestTag(C.Tag.friends_friend_row)).assertCountEquals(0)

    assertEquals("DECLINED", friendshipStatus())
    assertTrue(friendIdsAsSender().isEmpty())
    assertTrue(emulatorCall { recipient.friends.getFriends() }.isEmpty())
    assertTrue(pendingRequestIdsForRecipient().isEmpty())
  }

  private fun openFriendsAsRecipient() {
    composeRule.setContent {
      RoamigoTheme {
        TestRoamigoApp(
            friendRepository = recipient.friends,
            voteRepository = VoteRepositoryFirestore(recipient.db),
            destinationRepository = FakeDestinationRepository(),
            tripRepository = recipient.trips,
            authRepository = AuthRepositoryFirebase(recipient.auth),
            userRepository = recipient.users,
        )
      }
    }
    composeRule.waitFor(hasTestTag(C.Tag.trips_navigation_friends))
    composeRule.onNodeWithTag(C.Tag.trips_navigation_friends).performClick()
    // The request shows who sent it, by the name they published.
    composeRule.waitFor(
        sender.displayName.shownIn(C.Tag.friends_incoming_request_prefix + request.uid)
    )
  }

  /** Matches the [name] on screen inside the row tagged [rowTag]. */
  private fun String.shownIn(rowTag: String) = hasText(this) and hasAnyAncestor(hasTestTag(rowTag))

  /** The status of the one friendship document the two accounts share, as the server holds it. */
  private fun friendshipStatus(): String? = emulatorCall {
    sender.db
        .collection("friendships")
        .document(friendshipDocumentId(sender.uid, recipient.uid))
        .get(Source.SERVER)
        .await()
        .getString("status")
  }

  // Reads the server, not the Friends screen's listener that shares this client's cache.
  private fun pendingRequestIdsForRecipient(): List<String> = emulatorCall {
    recipient.db
        .collection("friendships")
        .whereArrayContains("participantIds", recipient.uid)
        .whereEqualTo("status", "PENDING")
        .whereEqualTo("recipientUserId", recipient.uid)
        .get(Source.SERVER)
        .await()
        .documents
        .map { it.id }
  }

  private fun friendIdsAsSender(): List<String> = emulatorCall {
    sender.friends.getFriends().mapNotNull { it.otherUserId(sender.uid) }
  }
}
