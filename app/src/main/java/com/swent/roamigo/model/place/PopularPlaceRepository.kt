package com.swent.roamigo.model.place

import com.swent.roamigo.model.MAX_LATITUDE
import com.swent.roamigo.model.MAX_LONGITUDE
import com.swent.roamigo.model.MIN_LATITUDE
import com.swent.roamigo.model.MIN_LONGITUDE
import com.swent.roamigo.model.destination.DESTINATION_USER_AGENT
import com.swent.roamigo.model.network.await
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

/** A well-known place of a destination, with the photo that goes with it. */
data class PopularPlace(val place: Place, val photo: PlacePhoto)

/** The best-known places of a city, to suggest before the user has typed anything. */
interface PopularPlaceRepository {
  /**
   * Up to [MAX_POPULAR_PLACES] places of [city], most visited first; empty when none are known or
   * the lookup fails. It never throws, apart from cancellation.
   */
  suspend fun popularPlaces(city: String, countryCode: String?): List<PopularPlace>
}

const val MAX_POPULAR_PLACES = 10

/**
 * Takes the places of the English Wikipedia category "Tourist attractions in <city>" that have a
 * photo and coordinates, ordered by the page views of the last 30 days.
 *
 * An answer is remembered until the process ends; a failed lookup is not, so that the next opening
 * of the picker tries again.
 */
class WikipediaPopularPlaceRepository(
    private val client: OkHttpClient = defaultClient,
) : PopularPlaceRepository {
  private val lock = Mutex()
  private val answers = HashMap<String, List<PopularPlace>>()

  override suspend fun popularPlaces(city: String, countryCode: String?): List<PopularPlace> {
    val name = city.trim().takeIf { it.isNotEmpty() } ?: return emptyList()
    return lock.withLock {
      answers[name.lowercase()]
          ?: try {
            withContext(Dispatchers.IO) { lookUp(name, countryCode) }
                .also { answers[name.lowercase()] = it }
          } catch (_: IOException) {
            emptyList()
          } catch (_: JSONException) {
            emptyList()
          }
    }
  }

  private suspend fun lookUp(city: String, countryCode: String?): List<PopularPlace> {
    val url =
        API_URL.toHttpUrl()
            .newBuilder()
            .addQueryParameter("action", "query")
            .addQueryParameter("generator", "categorymembers")
            .addQueryParameter("gcmtitle", "Category:Tourist attractions in $city")
            .addQueryParameter("gcmnamespace", "0")
            .addQueryParameter("gcmlimit", "max")
            .addQueryParameter("prop", "pageviews|pageimages|coordinates")
            .addQueryParameter("pvipdays", "30")
            .addQueryParameter("piprop", "thumbnail|name")
            .addQueryParameter("pithumbsize", "300")
            .addQueryParameter("pilimit", "max")
            .addQueryParameter("colimit", "max")
            .addQueryParameter("format", "json")
            .build()
    val request = Request.Builder().url(url).header("User-Agent", DESTINATION_USER_AGENT).build()
    val body =
        client.newCall(request).await().use { response ->
          if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
          response.body?.string() ?: throw IOException("Empty answer")
        }
    val pages =
        JSONObject(body).optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
    return pages
        .keys()
        .asSequence()
        .mapNotNull { pages.optJSONObject(it)?.let { page -> popularPlaceOf(page, countryCode) } }
        .sortedByDescending { it.first }
        .take(MAX_POPULAR_PLACES)
        .map { it.second }
        .toList()
  }

  /** The views and the place of [page], or `null` when it lacks a photo or valid coordinates. */
  private fun popularPlaceOf(page: JSONObject, countryCode: String?): Pair<Long, PopularPlace>? {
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
    val place = Place(title, null, latitude, longitude, countryCode, WIKIPEDIA_ATTRIBUTION)
    return total to PopularPlace(place, PlacePhoto(photo, fileUrl(file)))
  }

  private fun fileUrl(file: String) =
      "https://en.wikipedia.org/wiki/"
          .toHttpUrl()
          .newBuilder()
          .addPathSegment("File:$file")
          .build()
          .toString()

  private companion object {
    const val API_URL = "https://en.wikipedia.org/w/api.php"
    const val WIKIPEDIA_ATTRIBUTION = "Wikipedia"
    val defaultClient: OkHttpClient =
        OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build()
  }
}
