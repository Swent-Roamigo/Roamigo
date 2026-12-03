package com.swent.roamigo.model.place

import com.swent.roamigo.model.network.ROAMIGO_USER_AGENT
import com.swent.roamigo.model.network.await
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

/** A photo of a place, and the page that shows who took it and under which license. */
data class PlacePhoto(val imageUrl: String, val sourceUrl: String)

/** Finds a photo for the place of an activity. */
interface PlacePhotoRepository {
  /**
   * The photo of the place at [latitude], [longitude] called [placeName] (the activity is called
   * [activityName]), or `null` when none matches with confidence or the lookup fails. It never
   * throws, apart from cancellation.
   */
  suspend fun findPhoto(
      placeName: String,
      activityName: String,
      latitude: Double,
      longitude: Double,
  ): PlacePhoto?
}

/**
 * Finds a photo among the English Wikipedia articles within a few hundred metres of the place. An
 * article is only used when [titleMatches] the place or the activity name, so that a long street
 * does not get the photo of a neighbouring square.
 *
 * Lookups run one at a time and are remembered, a miss included, until the process ends. After
 * Wikipedia throttles or fails with a server error, nothing is asked for ten minutes.
 */
class WikipediaPlacePhotoRepository(
    private val client: OkHttpClient = defaultClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PlacePhotoRepository {
  private val lock = Mutex()
  private val answers = HashMap<String, PlacePhoto?>()
  private var blockedUntil = 0L

  override suspend fun findPhoto(
      placeName: String,
      activityName: String,
      latitude: Double,
      longitude: Double,
  ): PlacePhoto? {
    val names = words(placeName, activityName)
    if (names.isEmpty()) return null
    // The activity's name takes part in the match, so two activities at one place can differ.
    val key = String.format(Locale.ROOT, "%s|%.4f|%.4f", names.sorted(), latitude, longitude)
    return lock.withLock {
      if (key in answers) return@withLock answers[key]
      if (now() < blockedUntil) return@withLock null
      try {
        withContext(ioDispatcher) { lookUp(names, latitude, longitude) }.also { answers[key] = it }
      } catch (_: Throttled) {
        blockedUntil = now() + PAUSE_MILLIS
        null
      } catch (_: IOException) {
        null
      } catch (_: JSONException) {
        null
      }
    }
  }

  private suspend fun lookUp(names: Set<String>, latitude: Double, longitude: Double): PlacePhoto? {
    val url =
        API_URL.toHttpUrl()
            .newBuilder()
            .addQueryParameter("action", "query")
            .addQueryParameter("generator", "geosearch")
            .addQueryParameter("ggscoord", "$latitude|$longitude")
            .addQueryParameter("ggsradius", SEARCH_RADIUS_METERS.toString())
            .addQueryParameter("ggslimit", MAX_ARTICLES.toString())
            .addQueryParameter("prop", "pageimages")
            .addQueryParameter("piprop", "thumbnail|name")
            .addQueryParameter("pithumbsize", THUMBNAIL_SIZE_PIXELS.toString())
            .addQueryParameter("format", "json")
            .build()
    val request = Request.Builder().url(url).header("User-Agent", ROAMIGO_USER_AGENT).build()
    val body =
        client.newCall(request).await().use { response ->
          if (response.code == 429 || response.code >= 500) throw Throttled()
          if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
          response.body?.string() ?: throw IOException("Empty answer")
        }
    val pages = JSONObject(body).optJSONObject("query")?.optJSONObject("pages") ?: return null
    return pages
        .keys()
        .asSequence()
        .mapNotNull { pages.optJSONObject(it) }
        .mapNotNull { page ->
          val photo =
              page.optJSONObject("thumbnail")?.optString("source")?.takeIf(String::isNotBlank)
          val file = page.optString("pageimage").takeIf(String::isNotBlank)
          val share = matchedShare(page.optString("title"), names)
          if (photo == null || file == null || share < MIN_SHARE) null
          else Triple(share, page.optInt("index", Int.MAX_VALUE), PlacePhoto(photo, fileUrl(file)))
        }
        .sortedWith(
            compareByDescending<Triple<Double, Int, PlacePhoto>> { it.first }.thenBy { it.second }
        )
        .firstOrNull()
        ?.third
  }

  private fun fileUrl(file: String) =
      "https://en.wikipedia.org/wiki/"
          .toHttpUrl()
          .newBuilder()
          .addPathSegment("File:$file")
          .build()
          .toString()

  /** Wikipedia refused for now: too many requests, or a server error. */
  private class Throttled : IOException()

  private companion object {
    const val API_URL = "https://en.wikipedia.org/w/api.php"
    const val PAUSE_MILLIS = 10 * 60_000L
    const val SEARCH_RADIUS_METERS = 300
    const val MAX_ARTICLES = 8
    const val THUMBNAIL_SIZE_PIXELS = 300
    const val REQUEST_TIMEOUT_SECONDS = 12L
    val defaultClient: OkHttpClient =
        OkHttpClient.Builder().callTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
  }
}

private const val MIN_SHARE = 0.5

/** Short words that say nothing about which place is meant. */
private val ARTICLES = setOf("the", "del", "les", "los", "las", "der", "die", "das")

/**
 * Whether an article called [title] is about a place called any of [names]: at least half of the
 * title's words are among theirs, ignoring case, accents, punctuation and words of one or two
 * letters ("of", "de", "la").
 */
internal fun titleMatches(title: String, vararg names: String): Boolean =
    matchedShare(title, words(*names)) >= MIN_SHARE

/**
 * The share of the title's words found in [names]; zero when too few match for the article to be
 * about the place. A title of several words needs two of them: one shared word ("Casa", "Plaça")
 * only says that two places are named alike, and a bar next door must not get a famous house's
 * photo.
 */
private fun matchedShare(title: String, names: Set<String>): Double {
  val titleWords = words(title)
  val matched = titleWords.count { it in names }
  return if (matched == 0 || matched < minOf(2, titleWords.size)) 0.0
  else matched.toDouble() / titleWords.size
}

private fun words(vararg texts: String): Set<String> =
    texts
        .flatMap {
          Normalizer.normalize(it, Normalizer.Form.NFD)
              .replace(Regex("\\p{M}+"), "")
              .lowercase()
              .split(Regex("[^\\p{L}\\p{N}]+"))
        }
        .filter { it.length > 2 && it !in ARTICLES }
        .toSet()
