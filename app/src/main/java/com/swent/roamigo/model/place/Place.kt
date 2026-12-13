// AI assistance was used for implementation support.
package com.swent.roamigo.model.place

import com.swent.roamigo.model.TripLocation

/**
 * A possible match for a search query that is not yet resolved: the provider only gives its
 * coordinates when the candidate is resolved into a [Place]. [attribution] is the provider notice
 * to display alongside its results. [distanceMeters] is the distance from the search's proximity
 * point, or null when the search had none. [category] says what the place is, such as "museum",
 * when the provider knows.
 */
data class PlaceCandidate(
    val id: String,
    val name: String,
    val address: String?,
    val attribution: String? = null,
    val distanceMeters: Int? = null,
    val category: String? = null,
)

/** A place with validated coordinates, as returned by a [PlaceRepository]. */
data class Place(
    val name: String,
    val address: String?,
    val latitude: Double,
    val longitude: Double,
    val countryCode: String? = null,
    val attribution: String? = null,
) {
  /** The same place as a trip location, which keeps the name, the coordinates and the country. */
  fun toTripLocation(): TripLocation =
      TripLocation(
          latitude = latitude,
          longitude = longitude,
          name = name,
          countryCode = countryCode,
      )
}

/** A point used to rank candidates near the user or the trip. */
data class PlaceProximity(val latitude: Double, val longitude: Double)

/**
 * Where a place search for a trip should look: results near [proximity] rank first, and only places
 * in [countryCodes] are returned, when it is not empty. [city] is the city of [proximity], when it
 * is known, and [cityCountryCode] is its country, which [countryCodes] only holds as one of several
 * on a trip through many countries.
 */
data class PlaceSearchArea(
    val proximity: PlaceProximity,
    val countryCodes: Set<String> = emptySet(),
    val city: String? = null,
    val cityCountryCode: String? = null,
)

/** Where the place picker of an activity form searches. */
sealed interface PlaceSearchAreaState {
  /** The trip's destinations are still being read. */
  data object Loading : PlaceSearchAreaState

  /** Read; a null [area] searches everywhere (no destination, or the trip could not be read). */
  data class Ready(val area: PlaceSearchArea?) : PlaceSearchAreaState
}

/**
 * The area to search for a place of a trip with these [destinations], or null when it has none.
 *
 * The first destination ranks results, because a search can only be centred on one point. The
 * countries are only used when every destination has one: a destination without a country code
 * could be anywhere, so restricting the search would hide places the user is looking for.
 */
fun placeSearchAreaOf(destinations: List<TripLocation>): PlaceSearchArea? {
  val first = destinations.firstOrNull() ?: return null
  val countries = destinations.map { it.countryCode }
  return PlaceSearchArea(
      proximity = PlaceProximity(first.latitude, first.longitude),
      countryCodes =
          if (countries.all { it != null }) countries.filterNotNull().toSet() else emptySet(),
      city = first.name.substringBefore(',').trim().takeIf { it.isNotEmpty() },
      cityCountryCode = first.countryCode,
  )
}
