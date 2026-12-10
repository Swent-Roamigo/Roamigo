// AI assistance was used for implementation support.
// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
package com.swent.roamigo.model.destination

const val MIN_DESTINATION_QUERY_LENGTH = 2
const val MAX_DESTINATION_RESULTS = 20

/** Finds destinations to travel to and the photos that illustrate them. */
interface DestinationRepository {
  /** Returns the destinations matching [query], best match first. */
  suspend fun searchDestinations(query: String): List<Destination>

  /** Returns a photo of [destination], or `null` when there is none. */
  suspend fun findPhoto(destination: Destination): DestinationPhoto?

  /**
   * The photo already kept for the destination with [destinationId], or null when there is none. It
   * never searches or asks the network, so it is fast and works offline.
   */
  suspend fun findCachedPhoto(destinationId: String): DestinationPhoto? = null
}

/**
 * Thrown when the GeoNames username is not set in this build, so destinations and countries cannot
 * be looked up.
 */
class DestinationConfigurationException : IllegalStateException()
