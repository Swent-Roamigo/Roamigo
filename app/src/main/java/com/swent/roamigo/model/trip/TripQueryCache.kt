// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.flow.first

/**
 * Stores offline query metadata and the last server-confirmed plan refresh.
 *
 * @param canRecord returns whether an account is still active before its metadata is written,
 *   preventing late reads from saving data after sign-out.
 */
class TripQueryCache(
    private val store: DataStore<Preferences>,
    private val canRecord: (String) -> Boolean = { true },
) {
  constructor(
      context: Context,
      canRecord: (String) -> Boolean = { true },
  ) : this(context.applicationContext.tripQueryDataStore, canRecord)

  /** Whether the server confirmed that [query] has no results for [userId]. */
  internal suspend fun wasConfirmedEmpty(userId: String, query: TripReadQuery): Boolean =
      try {
        store.data.first()[emptyQueriesKey(userId)]?.contains(query.cacheKey) == true
      } catch (error: IOException) {
        Log.w(TAG, "Could not read offline trip query metadata", error)
        false
      }

  /**
   * Records whether the server's answer to [query] was [empty], unless the account has changed
   * meanwhile.
   */
  internal suspend fun recordServerResult(
      userId: String,
      query: TripReadQuery,
      empty: Boolean,
      isCurrentAccount: () -> Boolean = { true },
  ) {
    try {
      store.edit { preferences ->
        if (isCurrentAccount() && canRecord(userId)) {
          preferences.recordEmptyResult(userId, query, empty)
        }
      }
    } catch (error: IOException) {
      Log.w(TAG, "Could not save offline trip query metadata", error)
    }
  }

  /**
   * When the plan of [tripId] was last confirmed by the server for [userId], or `null` if never.
   */
  internal suspend fun lastConfirmedPlanRefresh(userId: String, tripId: String): Instant? =
      try {
        store.data.first()[planRefreshKey(userId, tripId)]?.let(Instant::ofEpochMilli)
      } catch (error: IOException) {
        Log.w(TAG, "Could not read the last confirmed plan refresh", error)
        null
      }

  /**
   * Records that the server confirmed the plan of [tripId] at [confirmedAt], with whether the
   * itinerary was empty. Returns the stored time, or `null` if the account changed meanwhile.
   */
  internal suspend fun recordPlanRefresh(
      userId: String,
      tripId: String,
      confirmedAt: Instant,
      itineraryEmpty: Boolean,
      isCurrentAccount: () -> Boolean = { true },
  ): Instant? {
    val key = planRefreshKey(userId, tripId)
    val confirmedMillis = confirmedAt.toEpochMilli()
    return try {
      val updated = store.edit { preferences ->
        if (!isCurrentAccount() || !canRecord(userId)) return@edit
        // Use the store's serialized write order so clock corrections can move the time back.
        preferences[key] = confirmedMillis
        preferences.recordEmptyResult(userId, TripReadQuery.Activities(tripId), itineraryEmpty)
      }
      updated[key]?.let(Instant::ofEpochMilli)
    } catch (error: IOException) {
      Log.w(TAG, "Could not save the last confirmed plan refresh", error)
      lastConfirmedPlanRefresh(userId, tripId)
    }
  }

  /** Clears downloaded trip metadata, leaving account-scoped upload queues in their own stores. */
  internal suspend fun clear() {
    store.edit { it.clear() }
  }

  private fun MutablePreferences.recordEmptyResult(
      userId: String,
      query: TripReadQuery,
      empty: Boolean,
  ) {
    val key = emptyQueriesKey(userId)
    val previous = this[key].orEmpty()
    val next = if (empty) previous + query.cacheKey else previous - query.cacheKey
    if (next.isEmpty()) remove(key) else this[key] = next
  }

  private fun emptyQueriesKey(userId: String) = stringSetPreferencesKey("empty_$userId")

  // The length prefix prevents ambiguous userId/tripId pairs from sharing a key.
  private fun planRefreshKey(userId: String, tripId: String) =
      longPreferencesKey("plan_refresh_${userId.length}:$userId/$tripId")

  private companion object {
    const val TAG = "TripQueryCache"
  }
}

/**
 * The reads whose empty answers [TripQueryCache] remembers. [cacheKey] identifies the query within
 * an account.
 */
internal sealed class TripReadQuery(val cacheKey: String, val tripId: String?) {
  /** The trips of the account. */
  data object Trips : TripReadQuery("trips", null)

  /** The members of the trip [tripId]. */
  class Members(tripId: String) : TripReadQuery("members/$tripId", tripId)

  /** The activities of the trip [tripId]. */
  class Activities(tripId: String) : TripReadQuery("activities/$tripId", tripId)
}

private val Context.tripQueryDataStore by preferencesDataStore(name = "trip_query_cache")
