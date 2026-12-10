// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip

import com.google.firebase.Timestamp
import com.swent.roamigo.model.toLocalDate
import java.time.LocalDate
import java.time.ZoneId

/**
 * Whether the trip's last day is before [today] in [zone]. A completed trip is read-only in the
 * app.
 */
internal fun Trip.isCompletedOn(
    today: LocalDate,
    zone: ZoneId,
): Boolean = endDate.isBeforeLocalDate(today, zone)

/** Whether a member can write through the trip's final local calendar day, inclusive. */
internal fun Trip.isWritableBy(userId: String, today: LocalDate, zone: ZoneId): Boolean =
    userId in memberIds && !isCompletedOn(today, zone)

/** The final local calendar day is inclusive, independently of the stored trip status. */
internal fun Timestamp.isBeforeLocalDate(today: LocalDate, zone: ZoneId): Boolean =
    toLocalDate(zone).isBefore(today)
