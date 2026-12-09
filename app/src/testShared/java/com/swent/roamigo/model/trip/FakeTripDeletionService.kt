// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip

import kotlinx.coroutines.CompletableDeferred

/**
 * In-memory trip deletion for tests: records the deleted trips and fails on demand.
 *
 * Does not reproduce the backend's owner check or what it removes; the Firebase emulator tests
 * cover those.
 */
class FakeTripDeletionService(var failure: Exception? = null) : TripDeletionService {
  val deleted = mutableListOf<String>()

  /** Suspends every call until it is completed, to observe the state while a call is running. */
  var gate: CompletableDeferred<Unit>? = null

  override suspend fun deleteTrip(tripId: String) {
    gate?.await()
    failure?.let { throw it }
    deleted += tripId
  }
}
