package com.swent.roamigo.model.place

import com.swent.roamigo.model.MAX_LATITUDE
import com.swent.roamigo.model.MAX_LONGITUDE
import com.swent.roamigo.model.MIN_LATITUDE
import com.swent.roamigo.model.MIN_LONGITUDE
import java.io.IOException
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.json.JSONException
import org.json.JSONObject

/** A well-known place of a destination, with the photo that goes with it. */
data class PopularPlace(val place: Place, val photo: PlacePhoto)

/** The best-known places of a city, to suggest before the user has typed anything. */
interface PopularPlaceRepository {
  /**
   * Up to [MAX_POPULAR_PLACES] places of [city], most visited first; empty when none are known or
   * the lookup fails. When [near] is known, places around it complete a list that the city alone
   * leaves short. [countryCode] only tells apart cities of one name (Paris, France and Paris,
   * Texas); the places carry none, since some lie across a border. It never throws, apart from
   * cancellation.
   */
  suspend fun popularPlaces(
      city: String,
      countryCode: String?,
      near: PlaceProximity? = null,
  ): List<PopularPlace>
}

/** The most places suggested for a city. */
const val MAX_POPULAR_PLACES = 10

/**
 * Takes the places of the English Wikipedia category "Tourist attractions in <city>" that have a
 * photo and coordinates, ordered by the page views of the last 30 days. Many cities, such as New
 * York, have no such category or keep their places in sub-categories, so when it gives fewer than
 * [MAX_POPULAR_PLACES] places the landmark-like articles around the city's coordinates fill the
 * rest, again by page views. A city shares its name with others (Paris, France and Paris, Texas),
 * so when the position is known the places of the category that lie far from it are not taken.
 *
 * An answer is remembered for a while; a failed or incomplete lookup is not, so that the next
 * opening of the picker tries again. After a refusal Wikipedia is left alone for as long as it
 * asked.
 */
class WikipediaPopularPlaceRepository(
    private val client: OkHttpClient = wikipediaClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PopularPlaceRepository {
  private val lock = Mutex()
  // Every destination asks once, so only the latest answers are kept.
  private val answers =
      object : LinkedHashMap<String, List<PopularPlace>>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<PopularPlace>>
        ) = size > MAX_ANSWERS
      }
  private var blockedUntil = 0L

  /** What was found, and whether it is all that Wikipedia has: a partial one is not remembered. */
  private class Lookup(val places: List<PopularPlace>, val complete: Boolean)

  override suspend fun popularPlaces(
      city: String,
      countryCode: String?,
      near: PlaceProximity?,
  ): List<PopularPlace> {
    val name = city.trim().takeIf { it.isNotEmpty() } ?: return emptyList()
    // The same name at another position is another city, and the country is part of the places.
    val position = near?.let {
      "%.${CACHE_POSITION_DECIMALS}f,%.${CACHE_POSITION_DECIMALS}f"
          .format(Locale.ROOT, it.latitude, it.longitude)
    }
    val key = "${name.lowercase()}|$position|$countryCode"
    return lock.withLock {
      answers[key]?.let {
        return@withLock it
      }
      if (now() < blockedUntil) return@withLock emptyList()
      try {
        val lookup =
            withContext(ioDispatcher) { lookUp(name, near) } // NOSONAR: parses and ranks off main
        if (lookup.complete) answers[key] = lookup.places
        lookup.places
      } catch (throttled: WikipediaThrottled) {
        blockedUntil = now() + throttled.pauseMillis
        emptyList()
      } catch (_: IOException) {
        emptyList()
      } catch (_: JSONException) {
        emptyList()
      }
    }
  }

  private suspend fun lookUp(city: String, near: PlaceProximity?): Lookup {
    val category =
        rank(
                readAllBatches(
                    query()
                        .addQueryParameter("generator", "categorymembers")
                        .addQueryParameter("gcmtitle", "Category:Tourist attractions in $city")
                        .addQueryParameter("gcmnamespace", "0")
                        .addQueryParameter("gcmlimit", "max")
                        .build(),
                    MAX_CATEGORY_BATCHES,
                ),
            )
            // The category of another city of the same name is not the places of this one.
            .filter { near == null || it.place.isWithin(CITY_RADIUS_KILOMETERS, near) }
    if (category.size >= MAX_POPULAR_PLACES || near == null) {
      return Lookup(category.take(MAX_POPULAR_PLACES), complete = true)
    }
    val nearby =
        try {
          rank(
              readAllBatches(
                  query()
                      .addQueryParameter("generator", "search")
                      .addQueryParameter(
                          "gsrsearch",
                          "$LANDMARK_WORDS nearcoord:${NEARBY_KILOMETERS}km,${near.latitude},${near.longitude}",
                      )
                      .addQueryParameter("gsrnamespace", "0")
                      .addQueryParameter("gsrlimit", NEARBY_LIMIT.toString())
                      .build(),
                  MAX_NEARBY_BATCHES,
              ),
          )
        } catch (throttled: WikipediaThrottled) {
          // What the category gave is still worth showing, but not worth remembering as the list.
          blockedUntil = now() + throttled.pauseMillis
          return Lookup(category, complete = false)
        } catch (_: IOException) {
          return Lookup(category, complete = false)
        } catch (_: JSONException) {
          return Lookup(category, complete = false)
        }
    // The article of the city itself is nearby too, but it is not a place to go to.
    val skipped =
        category.map { it.place.name.lowercase() }.toSet() +
            setOf(city.lowercase(), "${city.lowercase()} city")
    val extra = nearby.filter { it.place.name.lowercase() !in skipped }
    return Lookup((category + extra).take(MAX_POPULAR_PLACES), complete = true)
  }

  /** The request that every lookup shares: the views, the photo and the coordinates of pages. */
  private fun query(): HttpUrl.Builder =
      WIKIPEDIA_API_URL.toHttpUrl()
          .newBuilder()
          .addQueryParameter("action", "query")
          .addQueryParameter("prop", "pageviews|pageimages|coordinates")
          .addQueryParameter("pvipdays", PAGE_VIEW_DAYS.toString())
          .addQueryParameter("piprop", "thumbnail|name")
          .addQueryParameter("pithumbsize", WIKIPEDIA_THUMBNAIL_PIXELS.toString())
          .addQueryParameter("pilimit", "max")
          .addQueryParameter("colimit", "max")
          .addQueryParameter("format", "json")

  private suspend fun readAllBatches(first: HttpUrl, maxBatches: Int): Map<String, JSONObject> {
    // Wikipedia answers a long list in batches that each carry some of the properties of a
    // page: the photo of the most visited place can be in a later one.
    val pages = LinkedHashMap<String, JSONObject>()
    var next: JSONObject? = null
    var batches = 0
    do {
      val url =
          first
              .newBuilder()
              .apply {
                next?.let { more ->
                  more.keys().forEach { addQueryParameter(it, more.optString(it)) }
                }
              }
              .build()
      val answer = JSONObject(client.fetchWikipedia(url))
      val batch = answer.optJSONObject("query")?.optJSONObject("pages")
      batch?.keys()?.forEach { id ->
        val page = batch.optJSONObject(id) ?: return@forEach
        val merged = pages.getOrPut(id) { JSONObject() }
        page.keys().forEach { key -> if (!merged.has(key)) merged.put(key, page.get(key)) }
      }
      next = answer.optJSONObject("continue")
    } while (next != null && ++batches < maxBatches)
    return pages
  }

  private fun rank(pages: Map<String, JSONObject>): List<PopularPlace> =
      pages.values
          .mapNotNull { popularPlaceOf(it) }
          .sortedByDescending { it.first }
          .map { it.second }

  /** The views and the place of [page], or `null` when it lacks a photo or valid coordinates. */
  private fun popularPlaceOf(page: JSONObject): Pair<Long, PopularPlace>? {
    val title = page.optString("title").takeIf(String::isNotBlank) ?: return null
    val photo = page.optJSONObject("thumbnail")?.optString("source")?.takeIf(String::isNotBlank)
    val file = page.optString("pageimage").takeIf(String::isNotBlank)
    val point = page.optJSONArray("coordinates")?.optJSONObject(0)
    val latitude = point?.optDouble("lat", Double.NaN) ?: Double.NaN
    val longitude = point?.optDouble("lon", Double.NaN) ?: Double.NaN
    if (photo == null || file == null) return null
    if (latitude !in MIN_LATITUDE..MAX_LATITUDE || longitude !in MIN_LONGITUDE..MAX_LONGITUDE) {
      return null
    }
    val views = page.optJSONObject("pageviews")
    val total = views?.keys()?.asSequence()?.sumOf { views.optLong(it, 0L) } ?: 0L
    // No country code: places up to 60 km from the city can lie across a border, and a wrong code
    // would be saved with the activity.
    val place =
        Place(
            name = title,
            address = null,
            latitude = latitude,
            longitude = longitude,
            countryCode = null,
            attribution = WIKIPEDIA_ATTRIBUTION,
        )
    return total to PopularPlace(place, PlacePhoto(photo, wikipediaFileUrl(file)))
  }

  private companion object {
    // A category of 500 pages comes in batches of 50, and a page that was not read cannot be
    // ranked by its views, so a long one is read to the end.
    const val MAX_CATEGORY_BATCHES = 10
    const val MAX_NEARBY_BATCHES = 4
    const val MAX_ANSWERS = 20
    const val PAGE_VIEW_DAYS = 30
    // About a kilometre: two destinations that close share their answer.
    const val CACHE_POSITION_DECIMALS = 2
    const val CITY_RADIUS_KILOMETERS = 60.0
    // The search ranks by relevance, so asking for landmark words keeps the streets, the schools
    // and the news items of a big city out of the first hundred results.
    const val LANDMARK_WORDS = "landmark OR museum OR park OR attraction OR bridge OR tower"
    const val NEARBY_KILOMETERS = 10
    const val NEARBY_LIMIT = 50
    const val WIKIPEDIA_ATTRIBUTION = "Wikipedia"
  }
}

private const val EARTH_RADIUS_KILOMETERS = 6371.0

/** Whether this place is at most [kilometers] from [point], by the great-circle distance. */
private fun Place.isWithin(kilometers: Double, point: PlaceProximity): Boolean {
  val latitudeDelta = Math.toRadians(point.latitude - latitude)
  val longitudeDelta = Math.toRadians(point.longitude - longitude)
  val haversine =
      sin(latitudeDelta / 2).pow(2) +
          cos(Math.toRadians(latitude)) *
              cos(Math.toRadians(point.latitude)) *
              sin(longitudeDelta / 2).pow(2)
  return 2 * EARTH_RADIUS_KILOMETERS * asin(sqrt(haversine)) <= kilometers
}
