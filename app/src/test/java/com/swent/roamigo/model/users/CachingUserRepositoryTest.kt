// AI assistance was used for implementation support.
package com.swent.roamigo.model.users

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CachingUserRepositoryTest {
  private val me = User("me", "Me", null)
  private val ann = User("ann", "Ann", null)
  private val bob = User("bob", "Bob", null)
  private var now = Instant.parse("2026-11-05T10:00:00Z")
  private val clock =
      object : Clock() {
        override fun getZone() = ZoneOffset.UTC

        override fun withZone(zone: java.time.ZoneId?) = this

        override fun instant(): Instant = now
      }

  /** Records which IDs reached the backend, and who is signed in. */
  private class Backend(var current: User, val profiles: List<User>) :
      UserRepository by FakeUserRepository(current, profiles) {
    val requests = mutableListOf<Set<String>>()
    var failure: Exception? = null
    var whileFetching: suspend () -> Unit = {}

    override suspend fun getCurrentUser(): User = current

    override suspend fun getUsers(userIds: Set<String>): List<User> {
      requests += userIds
      failure?.let { throw it }
      whileFetching()
      return profiles.filter { it.uid in userIds } +
          listOfNotNull(current.takeIf { it.uid in userIds })
    }
  }

  private fun cache(
      backend: Backend,
      ttl: Duration = Duration.ofMinutes(10),
      maxEntries: Int = 1_000,
  ) = CachingUserRepository(backend, clock, ttl, maxEntries)

  @Test
  fun aProfileAlreadyReadIsNotReadAgainUntilItExpires() = runTest {
    val backend = Backend(me, listOf(ann, bob))
    val users = cache(backend)

    assertEquals(setOf(ann, bob), users.getUsers(setOf("ann", "bob")).toSet())
    assertEquals(setOf(ann, bob), users.getUsers(setOf("ann", "bob")).toSet())
    assertEquals(listOf(setOf("ann", "bob")), backend.requests)

    now = now.plus(Duration.ofMinutes(11))
    users.getUsers(setOf("ann"))
    assertEquals(listOf(setOf("ann", "bob"), setOf("ann")), backend.requests)
  }

  @Test
  fun onlyTheProfilesNotKeptAreRead() = runTest {
    val backend = Backend(me, listOf(ann, bob))
    val users = cache(backend)
    users.getUsers(setOf("ann"))

    val result = users.getUsers(setOf("ann", "bob"))

    assertEquals(setOf(ann, bob), result.toSet())
    assertEquals(listOf(setOf("ann"), setOf("bob")), backend.requests)
  }

  @Test
  fun theSignedInUsersOwnProfileIsNeverKept() = runTest {
    val backend = Backend(me, listOf(ann))
    val users = cache(backend)

    users.getUsers(setOf("me"))
    backend.current = me.copy(displayName = "Renamed")

    assertEquals("Renamed", users.getUsers(setOf("me")).single().displayName)
    assertEquals(2, backend.requests.size)
  }

  @Test
  fun anotherAccountStartsWithAnEmptyCache() = runTest {
    val backend = Backend(me, listOf(ann))
    val users = cache(backend)
    users.getUsers(setOf("ann"))

    backend.current = User("you", "You", null)
    users.getUsers(setOf("ann"))

    assertEquals(2, backend.requests.size)
  }

  @Test
  fun theOldestEntriesAreDroppedPastTheLimit() = runTest {
    val backend = Backend(me, listOf(ann, bob))
    val users = cache(backend, maxEntries = 1)
    users.getUsers(setOf("ann"))
    users.getUsers(setOf("bob"))

    users.getUsers(setOf("ann"))

    assertEquals(listOf(setOf("ann"), setOf("bob"), setOf("ann")), backend.requests)
  }

  @Test
  fun aFailedReadIsNotKeptAndAMissingProfileIsAskedForAgain() = runTest {
    val backend = Backend(me, listOf(ann))
    val users = cache(backend)
    backend.failure = IllegalStateException("offline")
    assertThrows(IllegalStateException::class.java) { runBlockingGet(users, setOf("ann")) }
    backend.failure = null

    assertEquals(listOf(ann), users.getUsers(setOf("ann")))
    assertEquals(emptyList<User>(), users.getUsers(setOf("ghost")))
    users.getUsers(setOf("ghost"))

    assertEquals(
        listOf(setOf("ann"), setOf("ann"), setOf("ghost"), setOf("ghost")),
        backend.requests,
    )
  }

  @Test
  fun aFetchDuringWhichTheSessionChangedIsDiscardedAndRepeatedForTheNewSession() = runTest {
    val backend = Backend(me, listOf(ann, bob))
    val users = cache(backend)
    // The account changes while the read is suspended, with no other lookup in between.
    backend.whileFetching = {
      backend.whileFetching = {}
      backend.current = User("you", "You", null)
    }

    val result = users.getUsers(setOf("ann"))
    users.getUsers(setOf("ann"))

    assertEquals(listOf(ann), result)
    // Read for the old session, discarded, read again for the new one, then served from cache.
    assertEquals(listOf(setOf("ann"), setOf("ann")), backend.requests)
  }

  @Test
  fun aSessionThatKeepsChangingWhileProfilesAreReadFailsInsteadOfReturningStaleProfiles() =
      runTest {
        val backend = Backend(me, listOf(ann))
        val users = cache(backend)
        var flips = 0
        backend.whileFetching = { backend.current = User("account-${flips++}", "Other", null) }

        assertThrows(IllegalStateException::class.java) { runBlockingGet(users, setOf("ann")) }
        backend.whileFetching = {}

        // Nothing from those reads was kept.
        users.getUsers(setOf("ann"))
        assertEquals(4, backend.requests.size)
      }

  @Test
  fun clearForgetsEveryProfile() = runTest {
    val backend = Backend(me, listOf(ann))
    val users = cache(backend)
    users.getUsers(setOf("ann"))

    users.clear()
    users.getUsers(setOf("ann"))

    assertEquals(2, backend.requests.size)
  }

  @Test
  fun withTheDefaultsAProfileIsKeptForTheNextRead() = runTest {
    val backend = Backend(me, listOf(ann))
    val users = CachingUserRepository(backend)

    users.getUsers(setOf("ann"))
    users.getUsers(setOf("ann"))

    assertEquals(1, backend.requests.size)
  }

  private fun runBlockingGet(users: UserRepository, ids: Set<String>) =
      kotlinx.coroutines.runBlocking { users.getUsers(ids) }
}
