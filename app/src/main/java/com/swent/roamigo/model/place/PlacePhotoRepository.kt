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
import okhttp3.HttpUrl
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

  /**
   * The photo of each of [placeNames], in order, which are the results of searching [query] around
   * [latitude], [longitude]; `null` for those without a confident match. It never throws, apart
   * from cancellation.
   */
  suspend fun findPhotos(
      query: String,
      latitude: Double,
      longitude: Double,
      placeNames: List<String>,
  ): List<PlacePhoto?>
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
  // Every keystroke can ask a new question, so only the latest answers are kept.
  private val answers =
      object : LinkedHashMap<String, List<Article>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Article>>) =
            size > MAX_ANSWERS
      }
  private var blockedUntil = 0L

  override suspend fun findPhoto(
      placeName: String,
      activityName: String,
      latitude: Double,
      longitude: Double,
  ): PlacePhoto? {
    val names = words(placeName, activityName)
    if (names.isEmpty()) return null
    val near =
        query(
            "geosearch",
            "ggscoord" to "$latitude|$longitude",
            "ggsradius" to SEARCH_RADIUS_METERS.toString(),
            "ggslimit" to MAX_ARTICLES.toString(),
        )
    return articles(String.format(Locale.ROOT, "%.4f|%.4f", latitude, longitude), near)
        ?.bestFor(names)
  }

  override suspend fun findPhotos(
      query: String,
      latitude: Double,
      longitude: Double,
      placeNames: List<String>,
  ): List<PlacePhoto?> {
    // Only words go into the search: its operators and brackets in what was typed would change
    // the question, or make Wikipedia refuse the whole of it.
    val typed = query.replace(NOT_A_WORD, " ").trim()
    // The results are asked for by name as well as by what was typed: a place found through its
    // address or a nickname ("gaudi house") has an article that the typed words do not reach.
    val terms =
        listOfNotNull(
            typed
                .takeIf { it.isNotEmpty() }
                ?.let { if (it.substringAfterLast(' ').length > 1) "($it*)" else "($it)" }
        ) +
            placeNames.distinct().take(MAX_PLACE_RESULTS).map {
              "\"${it.replace(QUOTE_OR_BACKSLASH, " ")}\""
            }
    val found =
        if (terms.isEmpty()) null
        else {
          val search =
              "${terms.joinToString(" OR ")} nearcoord:${SEARCH_NEAR_KM}km,$latitude,$longitude"
          articles(
              search.lowercase(),
              query("search", "gsrsearch" to search, "gsrlimit" to MAX_SEARCH_ARTICLES.toString()),
          )
        }
    // A result named after a place in a longer name ("Luggage storage - Casa Batlló") is not that
    // place, so unlike a Plan row it must also be mostly made of the article's words.
    return placeNames.map { found?.bestFor(words(it), strict = true) }
  }

  private fun query(generator: String, vararg parameters: Pair<String, String>): HttpUrl =
      API_URL.toHttpUrl()
          .newBuilder()
          .addQueryParameter("action", "query")
          .addQueryParameter("generator", generator)
          .apply { parameters.forEach { (name, value) -> addQueryParameter(name, value) } }
          .addQueryParameter("prop", "pageimages|redirects")
          .addQueryParameter("piprop", "thumbnail|name")
          .addQueryParameter("rdlimit", "max")
          .addQueryParameter("rdnamespace", "0")
          .addQueryParameter("pithumbsize", THUMBNAIL_SIZE_PIXELS.toString())
          .addQueryParameter("format", "json")
          .build()

  /** The articles of [url] with a photo, nearest first, or `null` when they could not be asked. */
  private suspend fun articles(key: String, url: HttpUrl): List<Article>? = lock.withLock {
    answers[key]?.let {
      return@withLock it
    }
    if (now() < blockedUntil) return@withLock null
    try {
      withContext(ioDispatcher) { lookUp(url) }.also { answers[key] = it }
    } catch (_: Throttled) {
      blockedUntil = now() + PAUSE_MILLIS
      null
    } catch (_: IOException) {
      null
    } catch (_: JSONException) {
      null
    }
  }

  private suspend fun lookUp(url: HttpUrl): List<Article> {
    val request = Request.Builder().url(url).header("User-Agent", ROAMIGO_USER_AGENT).build()
    val body =
        client.newCall(request).await().use { response ->
          if (response.code == 429 || response.code >= 500) throw Throttled()
          if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
          response.body?.string() ?: throw IOException("Empty answer")
        }
    val answer = JSONObject(body)
    // A refused question is not an answer of "no photos", so it is not remembered.
    if (answer.has("error")) throw IOException("Wikipedia refused the search")
    val pages = answer.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
    return pages
        .keys()
        .asSequence()
        .mapNotNull { pages.optJSONObject(it) }
        .mapNotNull { page ->
          val photo =
              page.optJSONObject("thumbnail")?.optString("source")?.takeIf(String::isNotBlank)
          val file = page.optString("pageimage").takeIf(String::isNotBlank)
          if (photo == null || file == null) null
          else
              Article(
                  listOf(page.optString("title")) + redirectTitles(page),
                  page.optInt("index", Int.MAX_VALUE),
                  PlacePhoto(photo, fileUrl(file)),
              )
        }
        .sortedBy { it.index }
        .toList()
  }

  /**
   * The photo of the article with the larger share of its words in [names]; the first in the
   * answer's order on a tie. An article is also known by the titles that redirect to it ("Batlló
   * House" for "Casa Batlló"). With [strict], [names] must be mostly made of those words too.
   */
  private fun List<Article>.bestFor(names: Set<String>, strict: Boolean = false): PlacePhoto? =
      mapNotNull { article ->
        article.titles
            // Swapped on purpose: how much of the alias's words the names cover, so that a result
            // named after a place in a longer name does not get that place's photo.
            .filter { !strict || matchedShare(title = names, names = words(it)) >= MIN_SHARE }
            .maxOfOrNull { matchedShare(it, names) }
            ?.takeIf { it >= MIN_SHARE }
            ?.let { article to it }
      }
      .maxByOrNull { it.second }
      ?.first
      ?.photo

  private fun redirectTitles(page: JSONObject): List<String> {
    val redirects = page.optJSONArray("redirects") ?: return emptyList()
    return (0 until redirects.length()).mapNotNull {
      redirects.optJSONObject(it)?.optString("title")
    }
  }

  private class Article(val titles: List<String>, val index: Int, val photo: PlacePhoto)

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
    const val MAX_ANSWERS = 50
    val NOT_A_WORD = Regex("[^\\p{L}\\p{N}]+")
    val QUOTE_OR_BACKSLASH = Regex("[\"\\\\]")
    const val SEARCH_NEAR_KM = 30
    const val MAX_SEARCH_ARTICLES = 30
    const val SEARCH_RADIUS_METERS = 300
    const val MAX_ARTICLES = 8
    const val THUMBNAIL_SIZE_PIXELS = 300
    const val REQUEST_TIMEOUT_SECONDS = 12L
    val defaultClient: OkHttpClient =
        OkHttpClient.Builder().callTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
  }
}

private const val MIN_SHARE = 0.5

/** The most results of one search, which is also the most the place search returns. */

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
private fun matchedShare(title: String, names: Set<String>): Double =
    matchedShare(words(title), names)

private fun matchedShare(title: Set<String>, names: Set<String>): Double {
  val matched = title.count { it in names }
  return if (matched == 0 || matched < minOf(2, title.size)) 0.0
  else matched.toDouble() / title.size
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
