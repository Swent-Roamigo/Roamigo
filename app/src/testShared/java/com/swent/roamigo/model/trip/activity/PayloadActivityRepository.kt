// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.model.trip.activity

import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.TripReadResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** A delegated fixture with a controllable list observer and unknown provenance. */
abstract class PayloadActivityRepository(delegate: ActivityRepository = FakeActivityRepository()) :
    ActivityRepository by delegate {
  abstract override fun observeActivities(tripId: String): Flow<List<Activity>>

  override fun observeActivityReads(tripId: String): Flow<TripReadResult<List<Activity>>> =
      observeActivities(tripId).map { TripReadResult.Cached(it) }

  override fun observeActivitySnapshots(tripId: String): Flow<TripReadResult<ActivitySnapshot>> =
      observeActivities(tripId).map {
        TripReadResult.Cached(ActivitySnapshot(it, ActivitySnapshotSource.UNKNOWN))
      }
}
