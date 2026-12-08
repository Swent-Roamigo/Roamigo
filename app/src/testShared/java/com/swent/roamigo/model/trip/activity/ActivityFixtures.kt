// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import java.time.Instant

/**
 * A complete [Activity] for tests, in the package of [FakeActivityRepository], so each test states
 * only what it depends on. [name] defaults to [id]; the activity has no end and was created at the
 * epoch. [tripId] is required so that an activity never lands in a trip by accident.
 */
fun sampleActivity(
    id: String,
    tripId: String,
    name: String = id,
    startTime: Instant? = null,
    type: ActivityType = ActivityType.ACCEPTED,
    location: TripLocation = TripLocation(38.7, -9.1, "Lisbon"),
    createdByUserId: String = "alex",
) =
    Activity(
        uid = id,
        tripId = tripId,
        activityType = type,
        name = name,
        description = null,
        location = location,
        startTime = startTime?.let { Timestamp(it.epochSecond, it.nano) },
        endTime = null,
        createdByUserId = createdByUserId,
        creationTime = Timestamp(0, 0),
    )
