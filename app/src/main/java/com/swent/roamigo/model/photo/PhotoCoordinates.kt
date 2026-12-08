// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.model.photo

/**
 * A valid position where a photo was taken.
 *
 * @throws IllegalArgumentException if a value is not finite or is out of range. Use [orNull] or
 *   [fromStored] for values that are not known to be valid.
 */
data class PhotoCoordinates(val latitude: Double, val longitude: Double) {
  init {
    require(isValid(latitude, longitude)) { "Invalid photo coordinates: $latitude, $longitude" }
  }

  companion object {
    // Same bounds as isValidNewPhoto in firestore.rules, which rejects the whole photo otherwise.
    private const val MAX_LATITUDE = 90.0
    private const val MAX_LONGITUDE = 180.0

    /** The coordinates for this pair, or null if it is not a valid position. */
    fun orNull(latitude: Double, longitude: Double): PhotoCoordinates? =
        if (isValid(latitude, longitude)) PhotoCoordinates(latitude, longitude) else null

    /**
     * The coordinates for a stored pair, or null when either value is missing or the pair is not a
     * valid position: a position is both coordinates or none.
     */
    fun fromStored(latitude: Double?, longitude: Double?): PhotoCoordinates? =
        if (latitude != null && longitude != null) orNull(latitude, longitude) else null

    private fun isValid(latitude: Double, longitude: Double): Boolean =
        latitude.isFinite() &&
            longitude.isFinite() &&
            latitude in -MAX_LATITUDE..MAX_LATITUDE &&
            longitude in -MAX_LONGITUDE..MAX_LONGITUDE
  }
}
