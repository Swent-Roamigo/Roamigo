package com.swent.roamigo.model.place

import com.swent.roamigo.BuildConfig
import com.swent.roamigo.model.destination.DESTINATION_USER_AGENT
import com.swent.roamigo.model.network.await
import com.swent.roamigo.model.validCountryCodeOrNull
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

/**
 * Place search through the Mapbox Search Box REST API.
 *
 * Mapbox bills a search as one session: the "suggest" calls typed so far plus the "retrieve" that
 * ends it must share a session token. The token is therefore kept here. It is renewed as soon as
 * [resolvePlace] gets a successful status, before the body is read, because that is the evidence
 * that Mapbox completed the retrieve. It is also renewed when Mapbox refuses a request (HTTP 400 or
 * 422), so that a bad session cannot fail every retry. Failures after which it is unknown whether
 * Mapbox completed the retrieve (network errors, 5xx) keep the token, so that a retry stays in the
 * same session. There is one session for the whole repository, so two searches that overlap in time
 * would share it. This repository does not track abandoned sessions, the 180-second expiry, or the
 * 50-suggest limit. HTTP 400/422 recovery is reactive, not proactive expiry handling. A future
 * session API should scope tokens to a search interaction and invalidate its candidates on expiry;
 * rotating a token independently before retrieve would detach it from the original suggestions.
 * Mapbox limits Search Box results to temporary use; the team accepted storing the chosen place
 * anyway because the app is a course project that is not distributed.
 */
class MapboxPlaceRepository(
    private val accessToken: String = BuildConfig.MAPBOX_ACCESS_TOKEN,
    private val client: OkHttpClient = defaultClient,
    private val newSessionToken: () -> String = { UUID.randomUUID().toString() },
    private val language: () -> String = { Locale.getDefault().language },
) : PlaceRepository {
  private val sessionLock = Any()
  private var sessionToken: String = newSessionToken()

  override suspend fun searchPlaces(
      query: String,
      proximity: PlaceProximity?,
      countryCodes: Set<String>,
  ): List<PlaceCandidate> {
    val normalized = query.trim()
    // Checked before the configuration, as documented: such a query never needs the provider.
    if (normalized.length < MIN_PLACE_QUERY_LENGTH) return emptyList()
    requireConfigured()
    val url =
        baseUrl()
            .addPathSegments("suggest")
            .addQueryParameter("q", normalized)
            .addQueryParameter("limit", MAX_SUGGESTIONS.toString())
            .apply {
              supportedLanguage(language())?.let { addQueryParameter("language", it) }
              if (proximity != null) {
                addQueryParameter("proximity", "${proximity.longitude},${proximity.latitude}")
              }
              // Proximity only ranks, so a name that exists elsewhere can still come first.
              val countries = countryCodes.mapNotNull { it.validCountryCodeOrNull() }
              if (countries.isNotEmpty()) {
                addQueryParameter("country", countries.sorted().joinToString(",").lowercase())
              }
            }
            .build()
    val answer = getJson(url)
    val attribution = answer.optString("attribution").takeIf(String::isNotBlank)
    val suggestions = answer.optJSONArray("suggestions") ?: return emptyList()
    val found =
        (0 until suggestions.length()).mapNotNull { index ->
          val suggestion = suggestions.optJSONObject(index) ?: return@mapNotNull null
          // Without a proximity Mapbox measures from the device's IP, which says nothing about the
          // place being searched for, so the distance is only kept when it is from the proximity.
          val candidate =
              suggestion
                  .toCandidate(withDistance = proximity != null)
                  ?.copy(attribution = attribution)
          candidate?.let { it to suggestion.isUncategorizedListing(normalized) }
        }
    // Mapbox lists rental apartments and other user listings as places, and ranks them high when
    // their title contains the query ("Charming duplex, Louvre Museum steps away"). They are not
    // places to visit, so they come after real places; the provider's order is otherwise kept.
    return found.distinctBy { it.first.id }.sortedBy { it.second }.map { it.first }
  }

  override suspend fun resolvePlace(candidate: PlaceCandidate): Place {
    requireConfigured()
    // A blank id would request the retrieve root and fail as if the provider were down.
    if (candidate.id.isBlank()) throw PlaceSearchException.InvalidPlace()
    val url = baseUrl().addPathSegments("retrieve").addPathSegment(candidate.id).build()
    // A successful status means Mapbox completed the retrieve, so the session is over whatever the
    // body turns out to be (unreadable, empty, or an unusable place): the next search starts a new
    // one. Renewing before the body is read keeps it so even if reading or parsing throws.
    val answer = getJson(url, onSuccessStatus = ::renewSession)
    val feature = answer.optJSONArray("features")?.optJSONObject(0)
    return (feature ?: throw PlaceSearchException.InvalidPlace())
        .toPlace(candidate.name)
        .copy(
            attribution =
                answer.optString("attribution").takeIf(String::isNotBlank) ?: candidate.attribution,
        )
  }

  private fun renewSession() {
    synchronized(sessionLock) { sessionToken = newSessionToken() }
  }

  private fun requireConfigured() {
    if (accessToken.isBlank()) throw PlaceSearchException.Configuration()
  }

  private fun baseUrl(): HttpUrl.Builder =
      SEARCH_BOX_URL.toHttpUrl()
          .newBuilder()
          .addQueryParameter("access_token", accessToken)
          .addQueryParameter("session_token", synchronized(sessionLock) { sessionToken })

  private fun JSONObject.toCandidate(withDistance: Boolean): PlaceCandidate? {
    val id = optString("mapbox_id").takeIf(String::isNotBlank) ?: return null
    val name = optString("name").takeIf(String::isNotBlank) ?: return null
    // optDouble would also accept numeric strings, which the provider does not promise.
    val meters = (opt("distance") as? Number)?.toDouble()
    return PlaceCandidate(
        id = id,
        name = name,
        address = address(),
        distanceMeters = meters?.takeIf { withDistance && it.isFinite() && it >= 0 }?.roundToInt(),
    )
  }

  /**
   * True for a point of interest with no category and the generic marker icon. Landmarks, shops and
   * stations carry a category and their own icon; user listings (rentals) carry neither. A name
   * that starts with the query is kept in place, because a listing's title buries the place it
   * advertises after its own words, while a small landmark the user named exactly has no category
   * either.
   */
  private fun JSONObject.isUncategorizedListing(query: String): Boolean =
      optString("feature_type") == "poi" &&
          !optString("name").startsWith(query, ignoreCase = true) &&
          (optJSONArray("poi_category_ids")?.length() ?: 0) == 0 &&
          optString("maki").let { it.isBlank() || it == GENERIC_MARKER }

  /** The full address, or the locality when the provider has no street address. */
  private fun JSONObject.address(): String? =
      optString("full_address").ifBlank { optString("place_formatted") }.takeIf(String::isNotBlank)

  private fun JSONObject.toPlace(fallbackName: String): Place {
    val properties = optJSONObject("properties") ?: throw PlaceSearchException.InvalidPlace()
    // GeoJSON order is [longitude, latitude].
    val coordinates = optJSONObject("geometry")?.optJSONArray("coordinates")
    // optDouble would also accept numeric strings, which the provider does not promise.
    val longitude = (coordinates?.opt(0) as? Number)?.toDouble() ?: Double.NaN
    val latitude = (coordinates?.opt(1) as? Number)?.toDouble() ?: Double.NaN
    if (
        !latitude.isFinite() ||
            latitude !in -90.0..90.0 ||
            !longitude.isFinite() ||
            longitude !in -180.0..180.0
    )
        throw PlaceSearchException.InvalidPlace()
    val name = properties.optString("name").ifBlank { fallbackName }.takeIf(String::isNotBlank)
    if (name == null) throw PlaceSearchException.InvalidPlace()
    // TripLocation rejects anything but two letters A-Z, so normalize with its own rule or drop it.
    val countryCode =
        properties
            .optJSONObject("context")
            ?.optJSONObject("country")
            ?.optString("country_code")
            ?.uppercase()
            .validCountryCodeOrNull()
    return Place(name, properties.address(), latitude, longitude, countryCode)
  }

  private suspend fun getJson(
      url: HttpUrl,
      onSuccessStatus: () -> Unit = {},
  ): JSONObject =
      withContext(Dispatchers.IO) {
        val request =
            Request.Builder().url(url).header("User-Agent", DESTINATION_USER_AGENT).build()
        try {
          client.newCall(request).await().use { response ->
            when {
              response.code == HTTP_UNAUTHORIZED || response.code == HTTP_FORBIDDEN ->
                  throw PlaceSearchException.InvalidToken()
              response.code == HTTP_TOO_MANY_REQUESTS -> throw PlaceSearchException.QuotaExceeded()
              // A request Mapbox cannot use, for example because of its session: start a new
              // session, or every retry would fail the same way.
              response.code == HTTP_BAD_REQUEST || response.code == HTTP_UNPROCESSABLE -> {
                renewSession()
                throw PlaceSearchException.Unavailable(
                    "Place search was refused: HTTP ${response.code}"
                )
              }
              !response.isSuccessful ->
                  throw PlaceSearchException.Unavailable(
                      "Place search failed: HTTP ${response.code}"
                  )
            }
            onSuccessStatus()
            JSONObject(response.body?.string() ?: throw IOException("Empty response"))
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: PlaceSearchException) {
          throw error
        } catch (error: IOException) {
          throw PlaceSearchException.Unavailable("Place search is unreachable", error)
        } catch (error: JSONException) {
          throw PlaceSearchException.Unavailable("Place search sent an unreadable answer", error)
        }
      }

  companion object {
    private const val SEARCH_BOX_URL = "https://api.mapbox.com/search/searchbox/v1/"
    // The most Mapbox allows, so that demoting listings still leaves real places to choose from.
    private const val MAX_SUGGESTIONS = 10
    private const val GENERIC_MARKER = "marker"
    private const val HTTP_BAD_REQUEST = 400
    private const val HTTP_UNAUTHORIZED = 401
    private const val HTTP_FORBIDDEN = 403
    private const val HTTP_UNPROCESSABLE = 422
    private const val HTTP_TOO_MANY_REQUESTS = 429
    private const val REQUEST_TIMEOUT_SECONDS = 12L
    private val defaultClient =
        OkHttpClient.Builder().callTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
  }
}

/**
 * The two-letter ISO 639-1 form of a device language, or null when there is none. Java still
 * reports a few languages with their old codes, and some have only a three-letter code; sending
 * either could make the provider refuse every search, so the parameter is left out instead.
 */
internal fun supportedLanguage(deviceLanguage: String): String? {
  val code =
      when (deviceLanguage.lowercase()) {
        "in" -> "id"
        "iw" -> "he"
        "ji" -> "yi"
        else -> deviceLanguage.lowercase()
      }
  return code.takeIf { it.length == 2 && it.all(Char::isLetter) }
}
