// AI assistance was used for implementation support.
package com.swent.roamigo.model.users

import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Remembers the profiles [getUsers] fetched, so a screen that is opened again, or reloaded after
 * one friendship changed, does not read every profile again.
 *
 * Entries expire after [ttl] and the oldest are dropped past [maxEntries], so a changed name shows
 * up soon and the cache stays small (about 300 bytes a profile). The signed-in user's own profile
 * is never kept, since it comes from the session. A profile that was not found, or a failed read,
 * is not remembered.
 *
 * The cache belongs to the account that is signed in *now*: the session is read again before
 * anything is served and after every fetch, never taken from the previous lookup. Entries of
 * another account are dropped, and a fetch during which the session changed is discarded and
 * repeated for the new session, so it can neither fill the cache nor be returned.
 */
class CachingUserRepository(
    private val delegate: UserRepository,
    private val clock: Clock = Clock.systemUTC(),
    private val ttl: Duration = DEFAULT_TTL,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : UserRepository by delegate {
  private class Entry(val user: User, val storedAt: Instant, val account: String)

  private val lock = Any()

  // Access order, so the entry that was used least recently is the one dropped.
  private val entries =
      object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) =
            size > maxEntries
      }

  /** Forgets every profile, for example when the app knows the session ended. */
  fun clear() = synchronized(lock) { entries.clear() }

  override suspend fun getUsers(userIds: Set<String>): List<User> {
    repeat(MAX_ATTEMPTS) {
      val account = delegate.getCurrentUser().uid
      val now = clock.instant()
      val cached = mutableListOf<User>()
      val missing = mutableSetOf<String>()
      synchronized(lock) {
        entries.values.removeAll { it.account != account }
        for (id in userIds) {
          val entry = entries[id]
          if (entry != null && Duration.between(entry.storedAt, now) < ttl) cached += entry.user
          else missing += id
        }
      }
      if (missing.isEmpty()) return cached
      val fetched = delegate.getUsers(missing)
      // The session can change while the fetch is suspended, without any other lookup noticing.
      if (delegate.getCurrentUser().uid != account) return@repeat
      // Entries carry their account, so one stored just as the session switched is never served.
      synchronized(lock) {
        fetched.filter { it.uid != account }.forEach { entries[it.uid] = Entry(it, now, account) }
      }
      return cached + fetched
    }
    throw IllegalStateException("The signed-in account kept changing while profiles were read")
  }

  companion object {
    val DEFAULT_TTL: Duration = Duration.ofMinutes(10)
    const val DEFAULT_MAX_ENTRIES = 1_000
    private const val MAX_ATTEMPTS = 3
  }
}
