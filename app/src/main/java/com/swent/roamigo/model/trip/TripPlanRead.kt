// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip

import java.time.Instant

/**
 * Results of refreshing one trip and its itinerary together.
 *
 * [activities] is absent when the trip itself could not be opened. [lastConfirmedAt] is the time
 * this account last received server-confirmed trip details and itinerary data for this trip.
 */
data class TripPlanRead(
    val trip: TripReadResult<Trip?>,
    val activities: TripReadResult<List<Activity>>? = null,
    val lastConfirmedAt: Instant? = null,
)

/** Whether the read holds a trip, confirmed or cached. */
internal fun TripReadResult<Trip?>.hasTrip(): Boolean =
    when (this) {
      is TripReadResult.ServerConfirmed -> value != null
      is TripReadResult.Cached -> value != null
      else -> false
    }
