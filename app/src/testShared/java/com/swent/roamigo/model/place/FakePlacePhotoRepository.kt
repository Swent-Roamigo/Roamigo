package com.swent.roamigo.model.place

/**
 * A [PlacePhotoRepository] for tests: [photoFor] answers by place name, and every question is
 * recorded, so tests can check what was asked and that nothing was asked.
 */
class FakePlacePhotoRepository(private val photoFor: (String) -> PlacePhoto? = { null }) :
    PlacePhotoRepository {
  /** The photo lookups of one place, as "place|activity|latitude|longitude". */
  val lookups = mutableListOf<String>()

  /** The photo searches for a list of results, as "query|latitude|longitude". */
  val searches = mutableListOf<String>()

  override suspend fun findPhoto(
      placeName: String,
      activityName: String,
      latitude: Double,
      longitude: Double,
  ): PlacePhoto? {
    lookups += "$placeName|$activityName|$latitude|$longitude"
    return photoFor(placeName)
  }

  override suspend fun findPhotos(
      query: String,
      latitude: Double,
      longitude: Double,
      placeNames: List<String>,
  ): List<PlacePhoto?> {
    searches += "$query|$latitude|$longitude"
    return placeNames.map(photoFor)
  }
}
