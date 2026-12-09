// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip

import kotlinx.coroutines.CompletableDeferred

/**
 * In-memory trip deletion for tests and previews: records the deleted trips and fails on demand.
 *
 * Does not reproduce the backend's owner check or what it removes; the Firebase emulator tests
 * cover those.
 *
 * @param onDeleted called with each deleted trip, e.g. [FakeTripRepository.removeTrip], so reads
 *   stop returning it.
 */
class FakeTripDeletionService(
    var failure: Exception? = null,
    private val onDeleted: (tripId: String) -> Unit = {},
) : TripDeletionService {
  val deleted = mutableListOf<String>()

  /** Suspends every call until it is completed, to observe the state while a call is running. */
  var gate: CompletableDeferred<Unit>? = null

  override suspend fun deleteTrip(tripId: String) {
    gate?.await()
    failure?.let { throw it }
    deleted += tripId
    onDeleted(tripId)
  }
}
