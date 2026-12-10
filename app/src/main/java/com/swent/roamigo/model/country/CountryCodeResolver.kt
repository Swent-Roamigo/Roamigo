// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.country

import com.swent.roamigo.model.TripLocation

/** Resolves the country of a trip destination, or null when it cannot be identified. */
fun interface CountryCodeResolver {
  /** Returns the ISO country code of [location], or `null` when it cannot be found. */
  suspend fun resolve(location: TripLocation): String?
}

/** Looks up the country containing a geographical point. */
fun interface CountryCodeLookup {
  /** Returns the ISO country code of the point, or `null` when no country contains it. */
  suspend fun lookup(latitude: Double, longitude: Double): String?
}

/** Persists geographical point-to-country results independently from trip documents. */
interface CountryCodeCache {
  /** Returns the stored country code of the point, or `null` when it was never stored. */
  suspend fun get(latitude: Double, longitude: Double): String?

  /** Stores the [countryCode] found for the point. */
  suspend fun put(latitude: Double, longitude: Double, countryCode: String)
}
