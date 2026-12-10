// Initial model and data backend structure designed with assistance from ChatGPT.
package com.swent.roamigo.model.trip

import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation

/** A trip a group plans together. */
data class Trip(
    val uid: String,
    val name: String,
    val description: String?,
    val destinations: List<TripLocation>,
    val startDate: Timestamp,
    val endDate: Timestamp,
    val flexibleDates: Boolean,
    val travelMode: TravelMode,
    val travelerCount: Int,
    val ownerId: String, // this is authoritative over TripMemberRole of TripMember
    val memberIds: List<String>,
    val status: TripStatus,
    val createdAt: Timestamp,
)

/** Whether the given user is the trip owner and still belongs to the trip. */
fun Trip.isOrganizer(userId: String?): Boolean =
    !userId.isNullOrBlank() && ownerId == userId && userId in memberIds

/**
 * Orders trips chronologically by start date, as the Trips home screen and the all-trips map list
 * them. Trips that start at the same time keep their relative order.
 */
fun Iterable<Trip>.sortedByStartDate(): List<Trip> = sortedBy { trip -> trip.startDate }

// Placeholder
/** Where a trip is in its life: not started, under way or over. */
enum class TripStatus {
  PLANNED,
  ACTIVE,
  COMPLETED,
}

/** Whether a trip is made alone or with a group. */
enum class TravelMode {
  SOLO,
  GROUP;

  /** The traveler counts allowed for a trip in this mode. */
  val allowedTravelerCounts: IntRange
    get() =
        when (this) {
          SOLO -> SOLO_TRAVELER_COUNT..SOLO_TRAVELER_COUNT
          GROUP -> MIN_GROUP_TRAVELER_COUNT..MAX_GROUP_TRAVELER_COUNT
        }
}

// firestore.rules cannot import these values, so its trip creation rule repeats them.

/** The number of travelers on a [TravelMode.SOLO] trip. */
const val SOLO_TRAVELER_COUNT = 1

/** The smallest number of travelers on a [TravelMode.GROUP] trip. */
const val MIN_GROUP_TRAVELER_COUNT = 2

/** The largest number of travelers on a [TravelMode.GROUP] trip. */
const val MAX_GROUP_TRAVELER_COUNT = 10

/**
 * The largest number of destinations on a trip.
 *
 * Security rules have no loops, so they can only validate a bounded number of entries.
 */
const val MAX_DESTINATIONS = 10

/**
 * The largest number of characters in the name of a trip destination or an activity location.
 *
 * It matches the longest name the place picker lets the user type, and `firestore.rules` repeats it
 * so that no member can store a larger name in a shared document.
 */
const val MAX_LOCATION_NAME_LENGTH = 256

/** The longest destination id stored with a location. */
const val MAX_DESTINATION_ID_LENGTH = 128
