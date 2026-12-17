// AI assistance was used for implementation support.
package com.swent.roamigo.ui.friends

import androidx.lifecycle.ViewModelStore
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.friends.FriendRepository
import com.swent.roamigo.model.friends.FriendRequest
import com.swent.roamigo.model.friends.Friendship
import com.swent.roamigo.model.users.CachingUserRepository
import com.swent.roamigo.model.users.FakeUserRepository
import com.swent.roamigo.model.users.User
import com.swent.roamigo.model.users.UserRepository
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Counts the Firestore documents the Friends screen reads, so a change to how it loads friends can
 * be compared with a number. A document is billed once each time the server sends it: a listener
 * sends every matching document when it starts, then only the changed ones. A profile is one
 * document read each time it is fetched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FriendsReadCountTest {
  private val dispatcher = StandardTestDispatcher()
  private val store = ViewModelStore()

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  /** Friendship documents as the server would send them to one listener. */
  private class CountingFriends(count: Int) : FriendRepository {
    val all = MutableStateFlow(List(count) { friendship(it) })
    var documentsRead = 0
    var countFailure: Exception? = null
    var countGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    override fun observeFriends(): Flow<List<Friendship>> = billed(Int.MAX_VALUE)

    override fun observeFriends(limit: Int): Flow<List<Friendship>> = billed(limit)

    // An aggregate count is billed one read for every 1,000 entries it counts, at least one.
    override suspend fun countFriends(): Int {
      countFailure?.let { throw it }
      // The answer is what the server held when asked, so a slow one is out of date on arrival.
      val total = all.value.size
      countGate?.await()
      documentsRead += maxOf(1, (total + 999) / 1000)
      return total
    }

    private fun billed(limit: Int): Flow<List<Friendship>> {
      var previous: List<Friendship>? = null
      // Like a Firestore listener, it stays quiet while the page itself does not change.
      return all.map { everyone -> everyone.sortedByDescending { it.acceptedAt }.take(limit) }
          .distinctUntilChanged()
          .map { now ->
            documentsRead += previous?.let { before -> (now - before.toSet()).size } ?: now.size
            previous = now
            now
          }
    }

    override fun observeIncomingRequests(): Flow<List<FriendRequest>> =
        MutableStateFlow(emptyList())

    override fun observeOutgoingRequests(): Flow<List<FriendRequest>> =
        MutableStateFlow(emptyList())

    override suspend fun getFriends() = all.value

    override suspend fun sendFriendRequest(otherUserId: String) = error("unused")

    override suspend fun acceptFriendRequest(otherUserId: String, requestId: String) =
        error("unused")

    override suspend fun declineFriendRequest(otherUserId: String, requestId: String) = Unit

    override suspend fun cancelFriendRequest(otherUserId: String, requestId: String) = Unit

    override suspend fun removeFriend(otherUserId: String, friendshipId: String) {
      all.value = all.value.filterNot { it.uid == friendshipId }
    }
  }

  private class CountingUsers(private val delegate: UserRepository) : UserRepository by delegate {
    var documentsRead = 0

    override suspend fun getUsers(userIds: Set<String>): List<User> {
      documentsRead += userIds.count { it != "me" }
      return delegate.getUsers(userIds)
    }
  }

  private fun scenario(friendCount: Int): String {
    val friends = CountingFriends(friendCount)
    val me = User("me", "Me", null)
    val counting =
        CountingUsers(
            FakeUserRepository(me, List(friendCount + 1) { User("f$it", "Friend $it", null) })
        )
    val users = CachingUserRepository(counting)
    val auth =
        FakeAuthRepository(AuthenticatedUser("me", "Me", null, null), initiallySignedIn = true)
    fun open() =
        FriendsViewModel(
                friends,
                users,
                auth,
                "me",
                com.swent.roamigo.model.trip.FakeTripRepository(),
            )
            .also { store.put("friends${store.keys().size}", it) }

    var firstOpen = 0
    var firstOpenProfiles = 0
    var secondOpen = 0
    var oneNewFriend = 0
    var showMore = 0
    runTest(dispatcher) {
      open()
      advanceUntilIdle()
      firstOpen = friends.documentsRead + counting.documentsRead
      firstOpenProfiles = counting.documentsRead

      // Leaving the screen and coming back: a new ViewModel reads everything again.
      store.clear()
      advanceUntilIdle()
      val beforeReopen = friends.documentsRead + counting.documentsRead
      val model = open()
      advanceUntilIdle()
      secondOpen = friends.documentsRead + counting.documentsRead - beforeReopen

      val beforeNewFriend = friends.documentsRead + counting.documentsRead
      friends.all.value = friends.all.value + friendship(friendCount)
      advanceUntilIdle()
      oneNewFriend = friends.documentsRead + counting.documentsRead - beforeNewFriend

      val beforeMore = friends.documentsRead + counting.documentsRead
      model.showMoreFriends()
      advanceUntilIdle()
      showMore = friends.documentsRead + counting.documentsRead - beforeMore
    }

    // Before this change the same scenarios read 2 x friends on every open and 2 x friends + 2
    // after every new friend: 4,000 and 2,002 for 2,000 friends.
    assertTrue("first open read $firstOpen documents", firstOpen <= 70)
    assertTrue("reopening read $secondOpen documents", secondOpen <= 40)
    assertTrue("a new friend read $oneNewFriend documents", oneNewFriend <= 10)
    return "FRIENDS=$friendCount firstOpen=$firstOpen (profiles $firstOpenProfiles) " +
        "reopen=$secondOpen oneNewFriendWhileOpen=$oneNewFriend showMore=$showMore"
  }

  @Test
  fun documentsReadByTheFriendsScreen() {
    // The first screen and a reopened one stay small however many friends there are.
    listOf(50, 500, 2000).forEach { println("READS " + scenario(it)) }
  }

  private fun model(
      friends: FriendRepository,
      users: UserRepository = FakeUserRepository(me, people()),
  ) =
      FriendsViewModel(
              friends,
              users,
              FakeAuthRepository(
                  AuthenticatedUser("me", "Me", null, null),
                  initiallySignedIn = true,
              ),
              "me",
              com.swent.roamigo.model.trip.FakeTripRepository(),
          )
          .also { store.put("model${store.keys().size}", it) }

  private val me = User("me", "Me", null)

  private fun people() = List(100) { User("f$it", "Friend $it", null) }

  @Test
  fun theFirstScreenShowsTheNewestThirtyFriendsAndHowManyThereAre() =
      runTest(dispatcher) {
        val model = model(CountingFriends(45))
        advanceUntilIdle()

        val state = model.uiState.value
        assertEquals(30, state.friends.size)
        assertEquals((15..44).map { "f$it" }.toSet(), state.friends.map { it.secondUserId }.toSet())
        assertEquals(45, state.friendCount)
        assertTrue(state.hasMoreFriends)
      }

  @Test
  fun showingMoreDoublesThePageUntilEveryFriendIsShown() =
      runTest(dispatcher) {
        val model = model(CountingFriends(70))
        advanceUntilIdle()

        model.showMoreFriends()
        advanceUntilIdle()
        assertEquals(60, model.uiState.value.friends.size)
        assertTrue(model.uiState.value.hasMoreFriends)

        model.showMoreFriends()
        advanceUntilIdle()
        assertEquals(70, model.uiState.value.friends.size)
        assertFalse(model.uiState.value.hasMoreFriends)

        // Nothing is left to show, so asking again changes nothing.
        model.showMoreFriends()
        advanceUntilIdle()
        assertEquals(70, model.uiState.value.friends.size)
      }

  @Test
  fun aPageThatIsNotFullIsStillCountedBecauseItCouldBeStale() =
      runTest(dispatcher) {
        val friends = CountingFriends(10)
        val model = model(friends)
        advanceUntilIdle()

        assertEquals(10, model.uiState.value.friends.size)
        assertEquals(10, model.uiState.value.friendCount)
        assertFalse(model.uiState.value.hasMoreFriends)
        assertEquals(11, friends.documentsRead)
      }

  @Test
  fun moreFriendsAreStillOfferedWhenTheCountCannotBeRead() =
      runTest(dispatcher) {
        val friends = CountingFriends(45).apply { countFailure = IllegalStateException("offline") }
        val model = model(friends)
        advanceUntilIdle()

        assertEquals(30, model.uiState.value.friends.size)
        assertNull(model.uiState.value.friendCount)
        assertTrue(model.uiState.value.friendCountUnavailable)
        assertTrue(model.uiState.value.hasMoreFriends)
      }

  @Test
  fun anUnfilledPageWithoutACountOffersNothingMore() =
      runTest(dispatcher) {
        val friends = CountingFriends(10).apply { countFailure = IllegalStateException("offline") }
        val model = model(friends)
        advanceUntilIdle()

        assertTrue(model.uiState.value.friendCountUnavailable)
        assertFalse(model.uiState.value.hasMoreFriends)
      }

  @Test
  fun theTotalIsReadAgainOnRequestWhenAFriendWasRemovedOutsideThePage() =
      runTest(dispatcher) {
        val friends = CountingFriends(45)
        val model = model(friends)
        advanceUntilIdle()
        assertEquals(45, model.uiState.value.friendCount)

        // The oldest friend is not on the page, so no snapshot arrives for it.
        friends.removeFriend("f0", "req0")
        advanceUntilIdle()
        assertEquals(45, model.uiState.value.friendCount)

        model.refreshFriendCount()
        advanceUntilIdle()
        assertEquals(44, model.uiState.value.friendCount)
        assertTrue(model.uiState.value.hasMoreFriends)
      }

  @Test
  fun anOlderCountThatArrivesLateNeverOverwritesANewerOne() =
      runTest(dispatcher) {
        val friends = CountingFriends(45)
        val firstGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        friends.countGate = firstGate
        val model = model(friends)
        advanceUntilIdle()
        assertNull(model.uiState.value.friendCount)

        // A friend leaves outside the page and the screen asks again while the first count waits.
        friends.countGate = null
        friends.removeFriend("f0", "req0")
        model.refreshFriendCount()
        advanceUntilIdle()
        assertEquals(44, model.uiState.value.friendCount)

        firstGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(44, model.uiState.value.friendCount)
      }

  @Test
  fun aCountStillRunningWhenTheSessionEndsIsDropped() =
      runTest(dispatcher) {
        val friends = CountingFriends(45)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        friends.countGate = gate
        val auth =
            FakeAuthRepository(AuthenticatedUser("me", "Me", null, null), initiallySignedIn = true)
        val model =
            FriendsViewModel(
                    friends,
                    FakeUserRepository(me, people()),
                    auth,
                    "me",
                    com.swent.roamigo.model.trip.FakeTripRepository(),
                )
                .also { store.put("ended", it) }
        advanceUntilIdle()

        auth.signOut()
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()
        // Asking again after the session ended reads nothing.
        model.refreshFriendCount()
        advanceUntilIdle()

        assertEquals(FriendsLoadError.SESSION, model.uiState.value.loadError)
        assertNull(model.uiState.value.friendCount)
      }

  @Test
  fun theTotalIsNotReadAgainWhileTheScreenIsStillLoading() =
      runTest(dispatcher) {
        val friends = CountingFriends(45)
        val model = model(friends)

        model.refreshFriendCount()
        advanceUntilIdle()

        assertEquals(30 + 1, friends.documentsRead)
      }

  @Test
  fun showingMoreIsIgnoredWhileTheLargerPageIsStillLoading() =
      runTest(dispatcher) {
        val model = model(CountingFriends(200))
        advanceUntilIdle()

        model.showMoreFriends()
        assertTrue(model.uiState.value.isLoadingMoreFriends)
        model.showMoreFriends()
        model.showMoreFriends()
        advanceUntilIdle()

        assertEquals(60, model.uiState.value.friends.size)
        assertFalse(model.uiState.value.isLoadingMoreFriends)
      }

  private companion object {
    fun friendship(index: Int) =
        Friendship("req$index", "me", "f$index", Instant.ofEpochSecond(index.toLong()))
  }
}
