// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.first

/** Remembers which queries most recently returned an empty result from the server. */
class TripQueryCache(private val store: DataStore<Preferences>) {
  constructor(context: Context) : this(context.applicationContext.tripQueryDataStore)

  internal suspend fun wasConfirmedEmpty(userId: String, query: TripReadQuery): Boolean =
      try {
        store.data.first()[emptyQueriesKey(userId)]?.contains(query.cacheKey) == true
      } catch (error: IOException) {
        Log.w(TAG, "Could not read offline trip query metadata", error)
        false
      }

  internal suspend fun recordServerResult(
      userId: String,
      query: TripReadQuery,
      empty: Boolean,
      isCurrentAccount: () -> Boolean = { true },
  ) {
    val key = emptyQueriesKey(userId)
    try {
      store.edit { preferences ->
        if (!isCurrentAccount()) return@edit
        val previous = preferences[key].orEmpty()
        val next = if (empty) previous + query.cacheKey else previous - query.cacheKey
        if (next.isEmpty()) preferences.remove(key) else preferences[key] = next
      }
    } catch (error: IOException) {
      Log.w(TAG, "Could not save offline trip query metadata", error)
    }
  }

  private fun emptyQueriesKey(userId: String) = stringSetPreferencesKey("empty_$userId")

  private companion object {
    const val TAG = "TripQueryCache"
  }
}

internal sealed class TripReadQuery(val cacheKey: String, val tripId: String?) {
  data object Trips : TripReadQuery("trips", null)

  class Members(tripId: String) : TripReadQuery("members/$tripId", tripId)

  class Activities(tripId: String) : TripReadQuery("activities/$tripId", tripId)
}

private val Context.tripQueryDataStore by preferencesDataStore(name = "trip_query_cache")
