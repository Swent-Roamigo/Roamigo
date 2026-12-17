// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.json.JSONObject

private val OUTCOME_RETENTION = Duration.ofDays(7)

/** Identifies an activity operation within a trip. Creations use a separate key space. */
data class ActivityOperationId(val id: String, val isCreation: Boolean)

/**
 * Where a queued creation or change stands. Only [Waiting] is sent; every other status is final.
 */
internal enum class ActivityCreationStatus {
  Waiting,
  Confirmed,
  AccessRejected,
  DraftRejected,
  Conflict,
  ReplayFailed,
  NotFound,
}

/**
 * Why the server rejected an operation in this status, or `null` if it did not. The refusals shown
 * and the ones [ActivityCreationQueue.forgetRejected] deletes both come from here, without an
 * `else`, so a new status must be classified to compile.
 */
internal fun ActivityCreationStatus.failure(): ActivitySyncFailure? =
    when (this) {
      ActivityCreationStatus.Waiting,
      ActivityCreationStatus.Confirmed -> null
      ActivityCreationStatus.AccessRejected -> ActivitySyncFailure.PermissionDenied
      ActivityCreationStatus.DraftRejected -> ActivitySyncFailure.InvalidDetails
      ActivityCreationStatus.NotFound -> ActivitySyncFailure.NotFound
      ActivityCreationStatus.Conflict -> ActivitySyncFailure.Conflict
      ActivityCreationStatus.ReplayFailed -> ActivitySyncFailure.Unknown
    }

/** Identifies a queued activity: the account that made it, its trip and the activity's own ID. */
internal data class QueuedActivityKey(
    val userId: String,
    val tripId: String,
    val activityId: String,
)

/**
 * An activity created offline, kept until the server confirms or rejects it. [createdAt] is the
 * device's clock and only orders the entries.
 *
 * @property finishedAt when outcome retention starts, at confirmation or when a refusal can be
 *   shown.
 * @property failureSuperseded whether a later success keeps this refusal hidden after cleanup.
 */
internal data class QueuedActivityCreation(
    val key: QueuedActivityKey,
    val draft: ActivityDraft,
    val createdAt: Instant,
    val status: ActivityCreationStatus = ActivityCreationStatus.Waiting,
    val finishedAt: Instant? = null,
    val failureSuperseded: Boolean = false,
) {
  /** The activity as the plan shows it while it waits, so a creation appears at once. */
  fun toActivity(): Activity =
      draft.toActivity(
          key.activityId,
          key.tripId,
          key.userId,
          Timestamp(Date.from(createdAt)),
          ActivityType.ACCEPTED,
      )
}

/** An edit or a removal of an accepted activity, saved until the server confirms or rejects it. */
internal sealed interface ActivityChange {
  /** Sends the fields of [draft] that differ from [original], the details the user started from. */
  data class Edit(val draft: ActivityDraft, val original: ActivityDraft) : ActivityChange

  /** Removes the activity [name] once [deadline] has passed, unless the user undoes it first. */
  data class Removal(val name: String, val deadline: Instant) : ActivityChange
}

/**
 * A saved [change] of the activity [key], sent after the earlier changes of that activity.
 *
 * @property operationId stays the same across retries, so the server applies the change once.
 * @property sequence orders the account's changes as they were saved.
 * @property failures counts the unexpected failures of earlier attempts.
 * @property finishedAt when outcome retention starts, at confirmation or when a refusal can be
 *   shown.
 * @property outcomeShown whether the user has acknowledged the sync feedback.
 * @property serverObserved whether a server snapshot can replace the local change in the plan.
 * @property failureSuperseded whether a later success keeps this refusal hidden after cleanup.
 */
internal data class QueuedActivityChange(
    val key: QueuedActivityKey,
    val operationId: String,
    val sequence: Long,
    val change: ActivityChange,
    val status: ActivityCreationStatus = ActivityCreationStatus.Waiting,
    val failures: Int = 0,
    val finishedAt: Instant? = null,
    val outcomeShown: Boolean = false,
    val serverObserved: Boolean = false,
    val failureSuperseded: Boolean = false,
)

internal val QueuedActivityChange.needsServerCopy: Boolean
  get() = status == ActivityCreationStatus.Confirmed && !serverObserved

/**
 * Durable activity creations, edits and removals are stored independently of the download cache
 * reset on sign-out.
 */
internal class ActivityCreationQueue(
    private val store: DataStore<Preferences>,
    private val clock: Clock = Clock.systemUTC(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
  constructor(
      context: Context
  ) : this(
      PreferenceDataStoreFactory.create {
        context.noBackupFilesDir.resolve("activity_creations.preferences_pb")
      }
  )

  /** The creations of [userId] in the order they were saved, emitted again on every change. */
  fun observe(userId: String): Flow<List<QueuedActivityCreation>> =
      store.data.map { creationsOf(it, userId) }.distinctUntilChanged().flowOn(dispatcher)

  private fun creationsOf(preferences: Preferences, userId: String): List<QueuedActivityCreation> =
      preferences
          .asMap()
          .mapNotNull { (key, value) ->
            val name = key.name
            if (name.startsWith(accountPrefix(userId)) && !name.startsWith(changePrefix(userId)))
                decode(value as String, userId)
            else null
          }
          .sortedBy { it.createdAt }

  /** The account's saved edits and removals, in the order they were saved. */
  fun observeChanges(userId: String): Flow<List<QueuedActivityChange>> =
      store.data.map { changesOf(it, userId) }.distinctUntilChanged().flowOn(dispatcher)

  /** Reads outcomes from one store version so cleanup cannot expose a superseded refusal. */
  fun observeEntries(
      userId: String
  ): Flow<Pair<List<QueuedActivityCreation>, List<QueuedActivityChange>>> =
      store.data
          .map { creationsOf(it, userId) to changesOf(it, userId) }
          .distinctUntilChanged()
          .flowOn(dispatcher)

  /**
   * The first change saved with an operation ID wins, so saving it again keeps its place in the
   * order and any outcome it already received.
   */
  suspend fun enqueueChange(
      key: QueuedActivityKey,
      operationId: String,
      change: ActivityChange,
  ): QueuedActivityChange {
    val preferenceKey = changeKey(key.userId, key.tripId, operationId)
    val saved = store.edit { preferences ->
      // A record that can no longer be read is replaced rather than kept forever.
      if (decodeChange(preferences[preferenceKey], key.userId) == null) {
        val counter = sequenceKey(key.userId)
        val sequence = lastSequence(preferences, key.userId) + 1
        preferences[counter] = sequence
        preferences[preferenceKey] =
            encodeChange(QueuedActivityChange(key, operationId, sequence, change))
      }
    }
    return checkNotNull(decodeChange(saved[preferenceKey], key.userId))
  }

  /** Records the outcome of [change], unless it was already settled. */
  suspend fun setChangeStatus(change: QueuedActivityChange, status: ActivityCreationStatus) {
    val preferenceKey = changeKey(change.key.userId, change.key.tripId, change.operationId)
    store.edit { preferences ->
      val saved = decodeChange(preferences[preferenceKey], change.key.userId)
      if (saved?.status == ActivityCreationStatus.Waiting) {
        preferences[preferenceKey] =
            encodeChange(saved.copy(status = status, finishedAt = finishTime(status)))
      }
    }
  }

  /**
   * Counts an unexpected failure of a waiting [change], which fails for good after [limit] of them.
   * Returns whether the change still waits for another attempt.
   */
  suspend fun countChangeFailure(change: QueuedActivityChange, limit: Int): Boolean {
    val preferenceKey = changeKey(change.key.userId, change.key.tripId, change.operationId)
    val saved = store.edit { preferences ->
      val saved = decodeChange(preferences[preferenceKey], change.key.userId)
      if (saved?.status == ActivityCreationStatus.Waiting) {
        val failures = saved.failures + 1
        val status =
            if (failures < limit) ActivityCreationStatus.Waiting
            else ActivityCreationStatus.ReplayFailed
        preferences[preferenceKey] =
            encodeChange(
                saved.copy(status = status, failures = failures, finishedAt = finishTime(status))
            )
      }
    }
    return decodeChange(saved[preferenceKey], change.key.userId)?.status ==
        ActivityCreationStatus.Waiting
  }

  /**
   * Forgets the waiting removal of [key] if its deadline is after [now]; returns whether it did.
   *
   * [now] is read while no other edit runs, so a removal [isStillWaiting] found past its deadline
   * cannot be undone afterwards.
   */
  suspend fun undoRemoval(key: QueuedActivityKey, now: () -> Instant): Boolean {
    var undone = false
    store.edit { preferences ->
      changesOf(preferences, key.userId)
          .filter { it.key == key && it.status == ActivityCreationStatus.Waiting }
          .forEach {
            val removal = it.change as? ActivityChange.Removal ?: return@forEach
            if (now() < removal.deadline) {
              preserveSequence(preferences, key.userId)
              preferences.remove(changeKey(key.userId, key.tripId, it.operationId))
              undone = true
            }
          }
    }
    return undone
  }

  /**
   * Forgets the creations and changes of [tripId] whose operation IDs are in [operationIds], when
   * the server refused them. A creation's operation ID is its activity ID. Waiting and confirmed
   * entries are kept, since the sync still needs them.
   */
  suspend fun forgetRejected(
      userId: String,
      tripId: String,
      operationIds: Set<String>,
      stillOwned: () -> Boolean,
  ) {
    store.edit { preferences ->
      if (!stillOwned()) return@edit
      for (id in operationIds) {
        val creationKey = entryKey(QueuedActivityKey(userId, tripId, id))
        val creation = decode(preferences[creationKey], userId)
        if (creation?.status?.failure() != null) preferences.remove(creationKey)
        val changeKey = changeKey(userId, tripId, id)
        val change = decodeChange(preferences[changeKey], userId)
        if (change?.status?.failure() != null) {
          preserveSequence(preferences, userId)
          preferences.remove(changeKey)
        }
      }
    }
  }

  /** A completed snackbar acknowledges only the confirmed activity operations it counted. */
  suspend fun acknowledgeConfirmed(
      userId: String,
      tripId: String,
      operations: Set<ActivityOperationId>,
      stillOwned: () -> Boolean,
  ) {
    if (operations.isEmpty()) return
    store.edit { preferences ->
      if (!stillOwned()) return@edit
      val removable = mutableListOf<QueuedActivityChange>()
      for (operation in operations) {
        if (operation.isCreation) {
          val key = entryKey(QueuedActivityKey(userId, tripId, operation.id))
          if (decode(preferences[key], userId)?.status == ActivityCreationStatus.Confirmed) {
            preferences.remove(key)
          }
        } else {
          val key = changeKey(userId, tripId, operation.id)
          val change = decodeChange(preferences[key], userId) ?: continue
          if (change.status != ActivityCreationStatus.Confirmed) continue
          if (change.needsServerCopy) {
            preferences[key] = encodeChange(change.copy(outcomeShown = true))
          } else {
            removable += change
          }
        }
      }
      removeFinishedChanges(preferences, userId, removable)
    }
  }

  /** Lets acknowledged changes be removed once a server snapshot can replace their overlay. */
  suspend fun markServerObserved(
      userId: String,
      changes: List<QueuedActivityChange>,
      stillOwned: () -> Boolean,
  ) {
    if (changes.isEmpty()) return
    store.edit { preferences ->
      if (!stillOwned()) return@edit
      val removable = mutableListOf<QueuedActivityChange>()
      for (change in changes) {
        val key = changeKey(userId, change.key.tripId, change.operationId)
        val saved = decodeChange(preferences[key], userId) ?: continue
        if (saved.sequence != change.sequence || !saved.needsServerCopy) continue
        if (saved.outcomeShown || isExpired(saved.finishedAt, clock.instant())) {
          removable += saved
        } else {
          preferences[key] = encodeChange(saved.copy(serverObserved = true))
        }
      }
      removeFinishedChanges(preferences, userId, removable)
    }
  }

  /** Expires outcomes and starts retention for refusals when their trip opens. */
  suspend fun pruneExpired(userId: String, tripId: String, stillOwned: () -> Boolean) {
    store.edit { preferences ->
      if (!stillOwned()) return@edit
      val now = clock.instant()
      for (creation in creationsOf(preferences, userId)) {
        if (creation.status == ActivityCreationStatus.Waiting) continue
        val key = entryKey(creation.key)
        if (isExpired(creation.finishedAt, now)) preferences.remove(key)
        else if (
            shouldStartRetention(
                creation.finishedAt,
                creation.status,
                creation.failureSuperseded,
                creation.key.tripId == tripId,
            )
        ) {
          preferences[key] = encode(creation.copy(finishedAt = now))
        }
      }
      val removable = mutableListOf<QueuedActivityChange>()
      for (change in changesOf(preferences, userId)) {
        if (change.status == ActivityCreationStatus.Waiting) continue
        val key = changeKey(userId, change.key.tripId, change.operationId)
        if (isExpired(change.finishedAt, now)) {
          removable += change
        } else if (
            shouldStartRetention(
                change.finishedAt,
                change.status,
                change.failureSuperseded,
                change.key.tripId == tripId,
            )
        ) {
          preferences[key] = encodeChange(change.copy(finishedAt = now))
        }
      }
      removeFinishedChanges(preferences, userId, removable)
    }
  }

  private fun removeFinishedChanges(
      preferences: MutablePreferences,
      userId: String,
      changes: List<QueuedActivityChange>,
  ) {
    if (changes.isEmpty()) return
    preserveSequence(preferences, userId)
    for (change in changes) {
      preferences.remove(changeKey(userId, change.key.tripId, change.operationId))
    }
    // A success was hiding earlier refusals. Removing it must not make those notices reappear.
    val removedSuccesses =
        changes
            .filter { it.status == ActivityCreationStatus.Confirmed }
            .groupingBy { it.key }
            .fold(0L) { sequence, change -> maxOf(sequence, change.sequence) }
    if (removedSuccesses.isEmpty()) return
    for (key in removedSuccesses.keys) {
      val creationKey = entryKey(key)
      val creation = decode(preferences[creationKey], userId)
      if (creation != null && creation.status.failure() != null && !creation.failureSuperseded) {
        preferences[creationKey] = encode(creation.copy(failureSuperseded = true))
      }
    }
    for (earlier in changesOf(preferences, userId)) {
      val latestSuccess = removedSuccesses[earlier.key] ?: continue
      if (
          earlier.sequence < latestSuccess &&
              earlier.status.failure() != null &&
              !earlier.failureSuperseded
      ) {
        preferences[changeKey(userId, earlier.key.tripId, earlier.operationId)] =
            encodeChange(earlier.copy(failureSuperseded = true))
      }
    }
  }

  private fun finishTime(status: ActivityCreationStatus): Instant? =
      if (status == ActivityCreationStatus.Confirmed) clock.instant() else null

  private fun shouldStartRetention(
      finishedAt: Instant?,
      status: ActivityCreationStatus,
      failureSuperseded: Boolean,
      tripIsOpen: Boolean,
  ): Boolean =
      finishedAt == null &&
          (status == ActivityCreationStatus.Confirmed || failureSuperseded || tripIsOpen)

  private fun isExpired(finishedAt: Instant?, now: Instant): Boolean =
      finishedAt != null && Duration.between(finishedAt, now) >= OUTCOME_RETENTION

  private fun lastSequence(preferences: Preferences, userId: String): Long =
      preferences[sequenceKey(userId)] ?: changesOf(preferences, userId).lastOrNull()?.sequence ?: 0

  private fun preserveSequence(preferences: MutablePreferences, userId: String) {
    val key = sequenceKey(userId)
    if (preferences[key] == null) preferences[key] = lastSequence(preferences, userId)
  }

  /** Whether [change] is still waiting, read after every edit already started has finished. */
  suspend fun isStillWaiting(change: QueuedActivityChange): Boolean {
    var waiting = false
    store.edit { preferences ->
      val preferenceKey = changeKey(change.key.userId, change.key.tripId, change.operationId)
      waiting =
          decodeChange(preferences[preferenceKey], change.key.userId)?.status ==
              ActivityCreationStatus.Waiting
    }
    return waiting
  }

  private fun changesOf(preferences: Preferences, userId: String): List<QueuedActivityChange> {
    val prefix = changePrefix(userId)
    return preferences
        .asMap()
        .mapNotNull { (key, value) ->
          if (key.name.startsWith(prefix)) decodeChange(value as String, userId) else null
        }
        .sortedBy { it.sequence }
  }

  /** The first draft with this identity wins, including when two submissions overlap. */
  suspend fun enqueue(creation: QueuedActivityCreation): QueuedActivityCreation {
    val key = entryKey(creation.key)
    val saved = store.edit { preferences ->
      if (preferences[key] == null) preferences[key] = encode(creation)
    }
    return checkNotNull(decode(saved[key], creation.key.userId))
  }

  /** Records the outcome of the creation [key], unless it was already settled. */
  suspend fun setStatus(key: QueuedActivityKey, status: ActivityCreationStatus) {
    val preferenceKey = entryKey(key)
    store.edit { preferences ->
      val saved = decode(preferences[preferenceKey], key.userId)
      if (saved?.status == ActivityCreationStatus.Waiting) {
        preferences[preferenceKey] =
            encode(saved.copy(status = status, finishedAt = finishTime(status)))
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
            put("finishedAt", entry.finishedAt?.toString())
            if (entry.failureSuperseded) put("failureSuperseded", true)
            putDraft(entry.draft)
          }
          .toString()

  private fun decode(value: String?, userId: String): QueuedActivityCreation? = value?.let {
    runCatching {
      val record = JSONObject(it)
      QueuedActivityCreation(
          key =
              QueuedActivityKey(userId, record.getString("tripId"), record.getString("activityId")),
          draft = record.getDraft(),
          createdAt = Instant.parse(record.getString("createdAt")),
          status = ActivityCreationStatus.valueOf(record.getString("status")),
          finishedAt = record.stringOrNull("finishedAt")?.let(Instant::parse),
          failureSuperseded = record.optBoolean("failureSuperseded"),
      )
    }
        .getOrNull()
  }

  private fun encodeChange(entry: QueuedActivityChange): String =
      JSONObject()
          .apply {
            put("tripId", entry.key.tripId)
            put("activityId", entry.key.activityId)
            put("operationId", entry.operationId)
            put("sequence", entry.sequence)
            put("status", entry.status.name)
            put("failures", entry.failures)
            put("finishedAt", entry.finishedAt?.toString())
            if (entry.outcomeShown) put("outcomeShown", true)
            if (entry.serverObserved) put("serverObserved", true)
            if (entry.failureSuperseded) put("failureSuperseded", true)
            when (val change = entry.change) {
              is ActivityChange.Edit -> {
                put("draft", JSONObject().putDraft(change.draft))
                put("original", JSONObject().putDraft(change.original))
              }
              is ActivityChange.Removal -> {
                put("name", change.name)
                put("deadline", change.deadline.toString())
              }
            }
          }
          .toString()

  private fun decodeChange(value: String?, userId: String): QueuedActivityChange? = value?.let {
    runCatching {
      val record = JSONObject(it)
      QueuedActivityChange(
          key =
              QueuedActivityKey(userId, record.getString("tripId"), record.getString("activityId")),
          operationId = record.getString("operationId"),
          sequence = record.getLong("sequence"),
          change =
              if (record.has("draft")) {
                ActivityChange.Edit(
                    record.getJSONObject("draft").getDraft(),
                    record.getJSONObject("original").getDraft(),
                )
              } else {
                ActivityChange.Removal(
                    record.getString("name"),
                    Instant.parse(record.getString("deadline")),
                )
              },
          status = ActivityCreationStatus.valueOf(record.getString("status")),
          failures = record.optInt("failures"),
          finishedAt = record.stringOrNull("finishedAt")?.let(Instant::parse),
          outcomeShown = record.optBoolean("outcomeShown"),
          serverObserved = record.optBoolean("serverObserved"),
          failureSuperseded = record.optBoolean("failureSuperseded"),
      )
    }
        .getOrNull()
  }

  private fun JSONObject.putDraft(draft: ActivityDraft): JSONObject = apply {
    put("name", draft.name)
    put("description", draft.description)
    put("place", draft.location.name)
    put("latitude", draft.location.latitude)
    put("longitude", draft.location.longitude)
    put("country", draft.location.countryCode)
    put("start", draft.startTime?.toString())
    put("end", draft.endTime?.toString())
  }

  private fun JSONObject.getDraft(): ActivityDraft =
      ActivityDraft(
          name = getString("name"),
          description = stringOrNull("description"),
          location =
              TripLocation(
                  name = getString("place"),
                  latitude = getDouble("latitude"),
                  longitude = getDouble("longitude"),
                  countryCode = stringOrNull("country"),
              ),
          startTime = stringOrNull("start")?.let(Instant::parse),
          endTime = stringOrNull("end")?.let(Instant::parse),
      )

  private fun JSONObject.stringOrNull(name: String): String? =
      if (isNull(name)) null else getString(name)

  private fun accountPrefix(userId: String): String = "${userId.length}:$userId"

  private fun sequenceKey(userId: String) = longPreferencesKey("sequence:${accountPrefix(userId)}")

  // Creation keys continue the account prefix with a digit, so they never start with this one.
  private fun changePrefix(userId: String): String = "${accountPrefix(userId)}~"

  private fun changeKey(userId: String, tripId: String, operationId: String) =
      stringPreferencesKey("${changePrefix(userId)}${tripId.length}:$tripId$operationId")

  private fun entryKey(key: QueuedActivityKey): Preferences.Key<String> =
      stringPreferencesKey(
          "${accountPrefix(key.userId)}${key.tripId.length}:${key.tripId}${key.activityId}"
      )
}
