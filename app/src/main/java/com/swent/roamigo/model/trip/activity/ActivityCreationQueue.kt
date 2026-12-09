// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject

internal enum class ActivityCreationStatus {
  Waiting,
  Confirmed,
  AccessRejected,
  DraftRejected,
  Conflict,
  ReplayFailed,
}

internal data class QueuedActivityKey(
    val userId: String,
    val tripId: String,
    val activityId: String,
)

internal data class QueuedActivityCreation(
    val key: QueuedActivityKey,
    val draft: ActivityDraft,
    val createdAt: Instant,
    val status: ActivityCreationStatus = ActivityCreationStatus.Waiting,
) {
  fun toActivity(): Activity =
      draft.toActivity(
          key.activityId,
          key.tripId,
          key.userId,
          Timestamp(Date.from(createdAt)),
          ActivityType.ACCEPTED,
      )
}

/** Durable activity creations are stored independently of the download cache reset on sign-out. */
internal class ActivityCreationQueue(private val store: DataStore<Preferences>) {
  constructor(
      context: Context
  ) : this(
      PreferenceDataStoreFactory.create {
        context.noBackupFilesDir.resolve("activity_creations.preferences_pb")
      }
  )

  fun observe(userId: String): Flow<List<QueuedActivityCreation>> =
      store.data
          .map { preferences ->
            preferences
                .asMap()
                .mapNotNull { (key, value) ->
                  if (key.name.startsWith(accountPrefix(userId))) decode(value as String, userId)
                  else null
                }
                .sortedBy { it.createdAt }
          }
          .distinctUntilChanged()

  /** The first draft with this identity wins, including when two submissions overlap. */
  suspend fun enqueue(creation: QueuedActivityCreation): QueuedActivityCreation {
    val key = entryKey(creation.key)
    val saved = store.edit { preferences ->
      if (preferences[key] == null) preferences[key] = encode(creation)
    }
    return checkNotNull(decode(saved[key], creation.key.userId))
  }

  suspend fun setStatus(key: QueuedActivityKey, status: ActivityCreationStatus) {
    val preferenceKey = entryKey(key)
    store.edit { preferences ->
      val saved = decode(preferences[preferenceKey], key.userId)
      if (saved?.status == ActivityCreationStatus.Waiting) {
        preferences[preferenceKey] = encode(saved.copy(status = status))
      }
    }
  }

  private fun encode(entry: QueuedActivityCreation): String =
      JSONObject()
          .apply {
            put("tripId", entry.key.tripId)
            put("activityId", entry.key.activityId)
            put("createdAt", entry.createdAt.toString())
            put("status", entry.status.name)
            put("name", entry.draft.name)
            put("description", entry.draft.description)
            put("place", entry.draft.location.name)
            put("latitude", entry.draft.location.latitude)
            put("longitude", entry.draft.location.longitude)
            put("country", entry.draft.location.countryCode)
            put("start", entry.draft.startTime?.toString())
            put("end", entry.draft.endTime?.toString())
          }
          .toString()

  private fun decode(value: String?, userId: String): QueuedActivityCreation? = value?.let {
    runCatching {
      val record = JSONObject(it)
      QueuedActivityCreation(
          key =
              QueuedActivityKey(userId, record.getString("tripId"), record.getString("activityId")),
          draft =
              ActivityDraft(
                  name = record.getString("name"),
                  description = record.stringOrNull("description"),
                  location =
                      TripLocation(
                          name = record.getString("place"),
                          latitude = record.getDouble("latitude"),
                          longitude = record.getDouble("longitude"),
                          countryCode = record.stringOrNull("country"),
                      ),
                  startTime = record.stringOrNull("start")?.let(Instant::parse),
                  endTime = record.stringOrNull("end")?.let(Instant::parse),
              ),
          createdAt = Instant.parse(record.getString("createdAt")),
          status = ActivityCreationStatus.valueOf(record.getString("status")),
      )
    }
        .getOrNull()
  }

  private fun JSONObject.stringOrNull(name: String): String? =
      if (isNull(name)) null else getString(name)

  private fun accountPrefix(userId: String): String = "${userId.length}:$userId"

  private fun entryKey(key: QueuedActivityKey): Preferences.Key<String> =
      stringPreferencesKey(
          "${accountPrefix(key.userId)}${key.tripId.length}:${key.tripId}${key.activityId}"
      )
}
