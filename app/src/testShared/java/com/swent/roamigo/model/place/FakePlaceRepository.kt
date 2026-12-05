// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.model.place

/** One call of [PlaceRepository.searchPlaces], kept whole so its three parts cannot drift apart. */
data class SearchRequest(
    val query: String,
    val proximity: PlaceProximity?,
    val countryCodes: Set<String>,
)

/** A position in London, shared by the tests that need somewhere to search around. */
val londonProximity = PlaceProximity(51.5, -0.12)

/** Configurable search/retrieve source; never performs a provider request. */
class FakePlaceRepository(
    var search: suspend (String, PlaceProximity?) -> List<PlaceCandidate> = { _, _ -> emptyList() },
    var resolve: suspend (PlaceCandidate) -> Place = { Place(it.name, it.address, 46.52, 6.63) },
) : PlaceRepository {
  val searchRequests = mutableListOf<SearchRequest>()
  val resolveRequests = mutableListOf<PlaceCandidate>()

  override suspend fun searchPlaces(
      query: String,
      proximity: PlaceProximity?,
      countryCodes: Set<String>,
  ): List<PlaceCandidate> {
    searchRequests += SearchRequest(query, proximity, countryCodes)
    return search(query, proximity)
  }
  override suspend fun resolvePlace(candidate: PlaceCandidate): Place {
    resolveRequests += candidate
    return resolve(candidate)
  }
}
