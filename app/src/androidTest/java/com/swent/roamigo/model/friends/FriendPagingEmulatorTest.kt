// AI assistance was used for implementation support.
package com.swent.roamigo.model.friends

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.EmulatorMember
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The limited friends stream and the friend count against the Firestore emulator: the newest
 * friends come first, only a page is sent, and the count does not load the friends.
 *
 * Requires the Auth and Firestore emulators for demo-roamigo.
 */
@RunWith(AndroidJUnit4::class)
class FriendPagingEmulatorTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
  private lateinit var owner: EmulatorMember
  private val friends = mutableListOf<EmulatorMember>()

  @Before
  fun setUp(): Unit = runBlocking {
    withTimeout(120_000.milliseconds) {
      owner = EmulatorMember.signIn(composeRule.activity, "owner", "Owner")
      repeat(4) { index ->
        val friend = EmulatorMember.signIn(composeRule.activity, "friend$index", "Friend $index")
        friends += friend
        val request = owner.friends.sendFriendRequest(friend.uid)
        friend.friends.acceptFriendRequest(owner.uid, request.uid)
      }
    }
  }

  @After
  fun tearDown() {
    friends.forEach { it.close() }
    if (::owner.isInitialized) owner.close()
  }

  @Test
  fun aPageHoldsTheNewestFriendsAndTheCountIsTheirTotal(): Unit = runBlocking {
    withTimeout(60_000.milliseconds) {
      val page = owner.friends.observeFriends(2).first()

      assertEquals(2, page.size)
      assertEquals(
          setOf(friends[3].uid, friends[2].uid),
          page.map { requireNotNull(it.otherUserId(owner.uid)) }.toSet(),
      )
      assertEquals(4, owner.friends.countFriends())
      assertEquals(4, owner.friends.observeFriends().first().size)
    }
  }

  @Test
  fun aPageNeedsAtLeastOneFriend() {
    assertThrows(IllegalArgumentException::class.java) { owner.friends.observeFriends(0) }
  }
}
