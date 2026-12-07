package com.swent.roamigo.model.place

import com.swent.roamigo.model.network.ROAMIGO_USER_AGENT
import com.swent.roamigo.model.network.await
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** What the repositories that read English Wikipedia share: its address, limits and manners. */
internal const val WIKIPEDIA_API_URL = "https://en.wikipedia.org/w/api.php"

/** The width of the thumbnails asked for with a page's image. */
internal const val WIKIPEDIA_THUMBNAIL_PIXELS = 300

private const val WIKIPEDIA_TIMEOUT_SECONDS = 12L

/** The client of the Wikipedia repositories: it gives up on a request after a few seconds. */
internal val wikipediaClient: OkHttpClient =
    OkHttpClient.Builder().callTimeout(WIKIPEDIA_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()

/** How long to leave Wikipedia alone when it gives no `Retry-After`. */
internal const val DEFAULT_PAUSE_MILLIS = 60_000L

/**
 * The longest pause that a `Retry-After` can ask for, so that one answer cannot silence a lookup.
 */
internal const val MAX_PAUSE_MILLIS = 5 * 60_000L

/** Wikipedia refused a request, asking not to be bothered for [pauseMillis]. */
internal class WikipediaThrottled(val pauseMillis: Long) : IOException()

/**
 * The wait Wikipedia asked for in a `Retry-After` of seconds, within one second and
 * [MAX_PAUSE_MILLIS]; [DEFAULT_PAUSE_MILLIS] when it is missing or not a number of seconds.
 */
internal fun pauseMillisOf(retryAfter: String?): Long =
    // Bounded before the multiplication, so that a huge value cannot wrap around.
    retryAfter?.trim()?.toLongOrNull()?.coerceIn(1L, MAX_PAUSE_MILLIS / 1000)?.times(1000)
        ?: DEFAULT_PAUSE_MILLIS

/**
 * The body of Wikipedia's answer to [url], asked with the app's user agent. It throws
 * [WikipediaThrottled] when Wikipedia asks to be left alone for a while (too many requests or a
 * server error), and an [IOException] for any other failure.
 */
internal suspend fun OkHttpClient.fetchWikipedia(url: HttpUrl): String {
  val request = Request.Builder().url(url).header("User-Agent", ROAMIGO_USER_AGENT).build()
  return newCall(request).await().use { response ->
    if (response.code == 429 || response.code >= 500) {
      throw WikipediaThrottled(pauseMillisOf(response.header("Retry-After")))
    }
    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
    response.body?.string() ?: throw IOException("Empty answer")
  }
}

/** The page on Wikipedia that shows who took a file and under which license. */
internal fun wikipediaFileUrl(file: String): String =
    "https://en.wikipedia.org/wiki/"
        .toHttpUrl()
        .newBuilder()
        .addPathSegment("File:$file")
        .build()
        .toString()
