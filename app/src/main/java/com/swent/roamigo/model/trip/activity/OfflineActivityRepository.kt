// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripReadResult
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.map
import com.swent.roamigo.model.trip.validDocumentId
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform

/**
 * Saves activity creations, edits and removals in the offline [queue] when the server cannot be
 * reached, and passes everything else to [remote]. See `docs/offline.md`.
 */
internal class OfflineActivityRepository(
    private val remote: ActivityRepository,
    private val trips: TripRepository,
    private val queue: ActivityCreationQueue,
    private val connectivity: ConnectivityRepository,
    private val currentUserId: () -> String?,
    private val scheduleSync: suspend (String) -> Unit,
    private val clock: Clock = Clock.systemUTC(),
) : ActivityRepository by remote {

  override suspend fun createActivity(
      tripId: String,
      activityId: String,
      draft: ActivityDraft,
  ): Activity {
    val userId = currentUserId() ?: throw ActivityCreationException.NotAuthenticated()
    val key = QueuedActivityKey(userId, validDocumentId(tripId), validDocumentId(activityId))
    val existing = queue.observe(userId).first().find { it.key == key }
    if (existing == null && connectivity.isOnline.first()) {
      requireOwner(userId)
      try {
        val created = remote.createActivity(tripId, activityId, draft)
        requireOwner(userId)
        return created
      } catch (_: ActivityCreationException.Network) {
        // The server may have committed just before losing the response. Replay keeps the same ID.
      }
    }
    requireTripMember(key)
    val saved =
        existing
            ?: run {
              val errors = draft.validate(startRequired = true)
              if (errors.isNotEmpty()) throw ActivityCreationException.Validation(errors)
              queue.enqueue(QueuedActivityCreation(key, draft, clock.instant()))
            }
    requireOwner(userId)
    when (saved.status) {
      ActivityCreationStatus.Waiting -> scheduleSync(userId)
      ActivityCreationStatus.Confirmed -> Unit
      ActivityCreationStatus.AccessRejected -> throw ActivityCreationException.PermissionDenied()
      ActivityCreationStatus.ReplayFailed,
      ActivityCreationStatus.DraftRejected,
      ActivityCreationStatus.Conflict,
      ActivityCreationStatus.NotFound -> throw ActivityCreationException.Unknown(null)
    }
    return saved.toActivity()
  }

  override suspend fun updateActivity(
      tripId: String,
      activityId: String,
      draft: ActivityDraft,
      original: ActivityDraft?,
      operationId: String?,
  ): Activity {
    val key = changeKey(tripId, activityId)
    val userId = key.userId
    val operation = operationId ?: UUID.randomUUID().toString()
    if (!hasWaitingWork(key) && connectivity.isOnline.first()) {
      try {
        // Once committed, the edit is returned even if the account changed: the caller checks it.
        return remote.updateActivity(tripId, activityId, draft, original, operation)
      } catch (_: ActivityChangeException.Network) {
        // The edit may have committed: replaying it with the same operation ID changes nothing.
      }
    }
    requireCachedMember(userId, tripId)
    val current = localActivity(tripId, activityId) ?: throw ActivityChangeException.NotFound()
    val from = original ?: current.toDraft()
    val updated = current.withDetailsOf(patch(current.toDraft(), draft, from))
    requireChangeOwner(userId)
    queue.enqueueChange(key, operation, ActivityChange.Edit(draft, from))
    scheduleSync(userId)
    return updated
  }

  /**
   * Completes the held removal of [activityId] once its deadline has passed, or removes it at once.
   * Offline, the removal is saved and sent on reconnect after the activity's earlier changes.
   */
  override suspend fun deleteActivity(tripId: String, activityId: String) {
    val key = changeKey(tripId, activityId)
    val userId = key.userId
    val changes = waitingChanges(key)
    val held = changes.lastOrNull { it.change is ActivityChange.Removal }
    val deadline = (held?.change as? ActivityChange.Removal)?.deadline
    if (deadline != null && clock.instant() < deadline) return scheduleSync(userId)
    val earlierWork = changes.any { it != held } || waitingCreation(key)
    if (!earlierWork && connectivity.isOnline.first()) {
      try {
        remote.deleteActivity(tripId, activityId)
        // Once committed, the removal is done even if the account changed: the caller checks it.
        held?.let { queue.setChangeStatus(it, ActivityCreationStatus.Confirmed) }
        return
      } catch (failure: ActivityChangeException) {
        if (failure is ActivityChangeException.NotAuthenticated) throw failure
        val rejection = failure.rejection()
        if (rejection != null) {
          held?.let { queue.setChangeStatus(it, rejection) }
          throw failure
        }
        // Removing again an activity already removed succeeds, so the sync can retry it.
      }
    }
    if (held == null) {
      requireCachedMember(userId, tripId)
      val local = localActivity(tripId, activityId)
      val name = local?.takeIf { it.activityType == ActivityType.ACCEPTED }?.name ?: return
      queue.enqueueChange(
          key,
          UUID.randomUUID().toString(),
          ActivityChange.Removal(name, clock.instant()),
      )
    }
    scheduleSync(userId)
  }

  /** Reads the server version, or the local one while offline or while changes of it wait. */
  override suspend fun getAcceptedActivity(tripId: String, activityId: String): Activity? {
    val key = changeKey(tripId, activityId)
    if (!hasWaitingWork(key) && connectivity.isOnline.first()) {
      try {
        return remote.getAcceptedActivity(tripId, activityId)
      } catch (_: ActivityChangeException.Network) {
        // The connection may be lost although the device reports it: the local version is shown.
      } catch (_: ActivityChangeException.Unknown) {
        // An unexpected server failure shows it too, but a refusal of the user is rethrown.
      }
    }
    return localActivity(tripId, activityId)?.takeIf { it.activityType == ActivityType.ACCEPTED }
  }

  override suspend fun holdRemoval(
      tripId: String,
      activityId: String,
      name: String,
      deadline: Instant,
  ) {
    val key = changeKey(tripId, activityId)
    requireCachedMember(key.userId, tripId)
    if (waitingChanges(key).none { it.change is ActivityChange.Removal }) {
      queue.enqueueChange(key, UUID.randomUUID().toString(), ActivityChange.Removal(name, deadline))
    }
    requireChangeOwner(key.userId)
    // The sync completes the removal after its deadline if the app is closed before then.
    scheduleSync(key.userId)
  }

  override suspend fun undoRemoval(tripId: String, activityId: String): Boolean {
    val userId = currentUserId() ?: return false
    val key = QueuedActivityKey(userId, validDocumentId(tripId), validDocumentId(activityId))
    return queue.undoRemoval(key, clock::instant)
  }

  override fun observeHeldRemovals(): Flow<List<HeldActivityRemoval>> =
      ownedFlow(emptyList()) { userId ->
        queue.observeChanges(userId).map { changes ->
          changes.mapNotNull { entry ->
            val removal = entry.change as? ActivityChange.Removal
            if (removal == null || entry.status != ActivityCreationStatus.Waiting) null
            else
                HeldActivityRemoval(
                    entry.key.tripId,
                    entry.key.activityId,
                    removal.name,
                    removal.deadline,
                )
          }
        }
      }

  override suspend fun dismissSyncFailures(tripId: String, operationIds: Set<String>) {
    val userId = currentUserId() ?: return
    queue.forgetRejected(userId, tripId, operationIds) { currentUserId() == userId }
  }

  override fun observeSyncState(tripId: String): Flow<ActivitySyncState> =
      ownedFlow(ActivitySyncState()) { userId ->
        queue.observeEntries(userId).map { (creations, changes) ->
          val operations =
              creations
                  .filter { it.key.tripId == tripId && !it.failureSuperseded }
                  .map {
                    val id = it.key.activityId
                    it.status to
                        ActivitySyncOutcome(id, id, ActivityChangeKind.Create, it.status.failure())
                  } +
                  changes
                      .filter { it.key.tripId == tripId && !it.failureSuperseded }
                      .map {
                        val kind =
                            if (it.change is ActivityChange.Edit) ActivityChangeKind.Edit
                            else ActivityChangeKind.Remove
                        it.status to
                            ActivitySyncOutcome(
                                it.operationId,
                                it.key.activityId,
                                kind,
                                it.status.failure(),
                            )
                      }
          val (waiting, done) = operations.partition { it.first == ActivityCreationStatus.Waiting }
          ActivitySyncState(waiting.size, done.map { it.second })
        }
      }

  /** Used by the itinerary and map while the server acknowledgement is pending. */
  override fun observeActivities(tripId: String): Flow<List<Activity>> =
      observeActivityReads(tripId).transform { result ->
        when (result) {
          is TripReadResult.ServerConfirmed -> emit(result.value)
          is TripReadResult.Cached -> emit(result.value)
          TripReadResult.UnavailableOffline -> Unit
          TripReadResult.PermissionDenied -> throw ActivityCreationException.PermissionDenied()
          TripReadResult.SignedOut -> throw ActivityCreationException.NotAuthenticated()
        }
      }

  override fun observeActivityReads(tripId: String): Flow<TripReadResult<List<Activity>>> =
      observeActivitySnapshots(tripId).map { result -> result.map { it.activities } }

  override fun observeActivitySnapshots(tripId: String): Flow<TripReadResult<ActivitySnapshot>> =
      ownedFlow(TripReadResult.SignedOut) { userId ->
        flow<TripReadResult<ActivitySnapshot>> {
          // A server snapshot from a listener opened after these writes reflects them or newer
          // work.
          val confirmedBeforeListening =
              queue
                  .observeChanges(userId)
                  .first()
                  .filter { it.key.tripId == tripId && it.needsServerCopy }
                  .mapTo(mutableSetOf()) { it.sequence }
          val confirmed = ConfirmedEditTracker()
          emitAll(
              combine(remote.observeActivitySnapshots(tripId), queue.observeEntries(userId)) {
                  read,
                  (creations, changes) ->
                if (currentUserId() != userId) return@combine TripReadResult.SignedOut
                val tripChanges = changes.filter { it.key.tripId == tripId }
                val pending = confirmed.pendingFrom(tripChanges, read.activitiesOrNull())
                val observed =
                    if (read is TripReadResult.ServerConfirmed) {
                      confirmed.observedServerEdits(
                          tripChanges,
                          read.value.activities,
                          confirmedBeforeListening,
                      )
                    } else emptyList()
                try {
                  queue.markServerObserved(userId, observed) { currentUserId() == userId }
                } catch (_: IOException) {
                  // A later snapshot can retry cleanup without interrupting the plan.
                }
                if (currentUserId() != userId) return@combine TripReadResult.SignedOut
                val observedSequences = observed.mapTo(mutableSetOf()) { it.sequence }
                read.withLocalWork(
                    tripId,
                    creations,
                    pending.filterNot { it.serverObserved || it.sequence in observedSequences },
                )
              }
          )
        }
      }

  /** Adds the waiting creations and applies the [pending] changes to an available snapshot. */
  private fun TripReadResult<ActivitySnapshot>.withLocalWork(
      tripId: String,
      creations: List<QueuedActivityCreation>,
      pending: List<QueuedActivityChange>,
  ): TripReadResult<ActivitySnapshot> {
    val snapshot =
        when (this) {
          is TripReadResult.ServerConfirmed -> value
          is TripReadResult.Cached -> value
          TripReadResult.UnavailableOffline,
          TripReadResult.PermissionDenied,
          TripReadResult.SignedOut -> return this
        }
    val storedIds = snapshot.activities.map { it.uid }.toSet()
    val additions =
        creations
            .filter {
              it.key.tripId == tripId &&
                  it.status == ActivityCreationStatus.Waiting &&
                  it.key.activityId !in storedIds
            }
            .map { it.toActivity() }
    val projected = (snapshot.activities + additions).withChanges(pending)
    return if (projected == snapshot.activities) this
    else TripReadResult.Cached(ActivitySnapshot(projected, ActivitySnapshotSource.PENDING_WRITES))
  }

  private suspend fun requireTripMember(key: QueuedActivityKey) {
    val trip =
        when (val result = trips.readTrip(key.tripId)) {
          is TripReadResult.Cached -> result.value
          is TripReadResult.ServerConfirmed -> result.value
          TripReadResult.UnavailableOffline -> throw ActivityCreationException.Network()
          TripReadResult.PermissionDenied -> throw ActivityCreationException.PermissionDenied()
          TripReadResult.SignedOut -> throw ActivityCreationException.NotAuthenticated()
        }
    requireOwner(key.userId)
    if (!trip.hasMember(key.userId)) {
      throw ActivityCreationException.PermissionDenied()
    }
  }

  /** Emits [signedOut] without a user, else the flow [owned] builds for the current user. */
  private fun <T> ownedFlow(signedOut: T, owned: (String) -> Flow<T>): Flow<T> = flow {
    val userId = currentUserId()
    if (userId == null) emit(signedOut) else emitAll(owned(userId))
  }

  private fun changeKey(tripId: String, activityId: String): QueuedActivityKey {
    val userId = currentUserId() ?: throw ActivityChangeException.NotAuthenticated()
    return QueuedActivityKey(userId, validDocumentId(tripId), validDocumentId(activityId))
  }

  private suspend fun waitingChanges(key: QueuedActivityKey): List<QueuedActivityChange> =
      queue.observeChanges(key.userId).first().filter {
        it.key == key && it.status == ActivityCreationStatus.Waiting
      }

  private suspend fun waitingCreation(key: QueuedActivityKey): Boolean =
      queue.observe(key.userId).first().any {
        it.key == key && it.status == ActivityCreationStatus.Waiting
      }

  private suspend fun hasWaitingWork(key: QueuedActivityKey): Boolean =
      waitingCreation(key) || waitingChanges(key).isNotEmpty()

  /** The activity as this device shows it, with the changes still waiting applied. */
  private suspend fun localActivity(tripId: String, activityId: String): Activity? {
    val activities =
        when (val read = observeActivityReads(tripId).first()) {
          is TripReadResult.ServerConfirmed -> read.value
          is TripReadResult.Cached -> read.value
          TripReadResult.UnavailableOffline -> throw ActivityChangeException.Network()
          TripReadResult.PermissionDenied -> throw ActivityChangeException.PermissionDenied()
          TripReadResult.SignedOut -> throw ActivityChangeException.NotAuthenticated()
        }
    return activities.find { it.uid == activityId }
  }

  private suspend fun requireCachedMember(userId: String, tripId: String) {
    val trip =
        when (val result = trips.readTrip(tripId)) {
          is TripReadResult.Cached -> result.value
          is TripReadResult.ServerConfirmed -> result.value
          TripReadResult.UnavailableOffline -> throw ActivityChangeException.Network()
          TripReadResult.PermissionDenied -> throw ActivityChangeException.PermissionDenied()
          TripReadResult.SignedOut -> throw ActivityChangeException.NotAuthenticated()
        }
    requireChangeOwner(userId)
    if (!trip.hasMember(userId)) throw ActivityChangeException.PermissionDenied()
  }

  /** A missing trip has no members. */
  private fun Trip?.hasMember(userId: String): Boolean = this != null && userId in memberIds

  private fun requireOwner(userId: String) {
    if (currentUserId() != userId) throw ActivityCreationException.NotAuthenticated()
  }

  private fun requireChangeOwner(userId: String) {
    if (currentUserId() != userId) throw ActivityChangeException.NotAuthenticated()
  }
}

/** Keeps an edit seen waiting applied once confirmed, until the read shows its server copy. */
internal class ConfirmedEditTracker {
  private val seenWaiting = mutableSetOf<String>()
  // The edited activity as the read showed it when the edit was confirmed, by operation ID.
  private val confirmedOn = mutableMapOf<String, Activity?>()
  private val serverAtConfirmation = mutableMapOf<Long, Activity?>()

  /** The [changes] to apply to the read [shown]: those waiting and those not yet in the read. */
  fun pendingFrom(
      changes: List<QueuedActivityChange>,
      shown: List<Activity>?,
  ): List<QueuedActivityChange> {
    val queued = changes.mapTo(mutableSetOf()) { it.operationId }
    seenWaiting.retainAll(queued)
    confirmedOn.keys.retainAll(queued)
    return changes.filter { change ->
      val id = change.operationId
      val activity = shown?.find { it.uid == change.key.activityId }
      if (change.status == ActivityCreationStatus.Waiting) seenWaiting += id
      if (change.status == ActivityCreationStatus.Confirmed && seenWaiting.remove(id)) {
        confirmedOn[id] = activity
      }
      // Once the activity changes in a read, the server copy has arrived and the edit is in it.
      if (shown != null && id in confirmedOn && confirmedOn[id] != activity) confirmedOn -= id
      change.status == ActivityCreationStatus.Waiting || id in confirmedOn
    }
  }

  /**
   * Finds edits the server read can replace. Compare successive server versions of the same
   * activity, or check whether applying the confirmed edits in order leaves its details unchanged.
   */
  fun observedServerEdits(
      changes: List<QueuedActivityChange>,
      activities: List<Activity>,
      confirmedBeforeListening: Set<Long>,
  ): List<QueuedActivityChange> {
    val edits = changes.filter { it.needsServerCopy }
    serverAtConfirmation.keys.retainAll(edits.mapTo(mutableSetOf()) { it.sequence })
    val byId = activities.associateBy { it.uid }
    return edits
        .groupBy { it.key.activityId }
        .flatMap { (id, activityEdits) ->
          val activity = byId[id]
          val alreadyApplied =
              activity?.toDraft()?.let { current ->
                activityEdits.fold(current) { projection, entry ->
                  val edit = entry.change as ActivityChange.Edit
                  patch(projection, edit.draft, edit.original)
                } == current
              } ?: false
          activityEdits.filter { edit ->
            val sequence = edit.sequence
            val advanced =
                sequence in serverAtConfirmation && serverAtConfirmation[sequence] != activity
            if (sequence !in serverAtConfirmation) serverAtConfirmation[sequence] = activity
            sequence in confirmedBeforeListening || alreadyApplied || advanced
          }
        }
  }
}

/** Applies the waiting [changes] in their saved order, as the server will once they are sent. */
private fun List<Activity>.withChanges(changes: List<QueuedActivityChange>): List<Activity> =
    changes.fold(this) { activities, entry ->
      activities.mapNotNull { activity ->
        if (activity.uid != entry.key.activityId) activity
        else
            when (val change = entry.change) {
              is ActivityChange.Removal -> null
              is ActivityChange.Edit ->
                  runCatching {
                        activity.withDetailsOf(
                            patch(activity.toDraft(), change.draft, change.original)
                        )
                      }
                      // The server rejects an edit it cannot apply, so the current version stays.
                      .getOrDefault(activity)
            }
      }
    }

private fun TripReadResult<ActivitySnapshot>.activitiesOrNull(): List<Activity>? =
    when (this) {
      is TripReadResult.ServerConfirmed -> value.activities
      is TripReadResult.Cached -> value.activities
      else -> null
    }
