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
 * is never kept, since it comes from the session, and the cache is emptied when the account
 * changes. A profile that was not found, or a failed read, is not remembered.
 */
class CachingUserRepository(
    private val delegate: UserRepository,
    private val clock: Clock = Clock.systemUTC(),
    private val ttl: Duration = DEFAULT_TTL,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : UserRepository by delegate {
  private class Entry(val user: User, val storedAt: Instant)

  private val lock = Any()
  private var accountId: String? = null

  // Access order, so the entry that was used least recently is the one dropped.
  private val entries =
      object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) =
            size > maxEntries
      }

  override suspend fun getUsers(userIds: Set<String>): List<User> {
    val account = delegate.getCurrentUser().uid
    val now = clock.instant()
    val cached = mutableListOf<User>()
    val missing = mutableSetOf<String>()
    synchronized(lock) {
      if (accountId != account) {
        entries.clear()
        accountId = account
      }
      for (id in userIds) {
        val entry = entries[id]
        if (entry != null && Duration.between(entry.storedAt, now) < ttl) cached += entry.user
        else missing += id
      }
    }
    if (missing.isEmpty()) return cached
    val fetched = delegate.getUsers(missing)
    synchronized(lock) {
      if (accountId == account) {
        fetched.filter { it.uid != account }.forEach { entries[it.uid] = Entry(it, now) }
      }
    }
    return cached + fetched
  }

  companion object {
    val DEFAULT_TTL: Duration = Duration.ofMinutes(10)
    const val DEFAULT_MAX_ENTRIES = 1_000
  }
}
