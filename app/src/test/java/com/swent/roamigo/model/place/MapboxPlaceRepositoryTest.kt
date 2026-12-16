package com.swent.roamigo.model.place

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MapboxPlaceRepositoryTest {
  private val requests = mutableListOf<Request>()

  private fun repository(
      token: String = "pk.test",
      sessions: Iterator<String> = listOf("s1", "s2", "s3").iterator(),
      language: () -> String = { "en" },
      respond: (Request) -> Pair<Int, String>,
  ): MapboxPlaceRepository {
    val client =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
              requests += chain.request()
              val (code, body) = respond(chain.request())
              Response.Builder()
                  .request(chain.request())
                  .protocol(Protocol.HTTP_1_1)
                  .code(code)
                  .message("test")
                  .body(body.toResponseBody("application/json".toMediaType()))
                  .build()
            }
            .build()
    return MapboxPlaceRepository(token, client, { sessions.next() }, language)
  }

  private fun feature(coordinates: String = "[6.63, 46.52]", properties: String = PROPERTIES) =
      """{"features":[{"geometry":{"coordinates":$coordinates},"properties":$properties}]}"""

  private val candidate = PlaceCandidate("id-1", "Cafe Romand", "Lausanne")

  @Test
  fun attributionIsPreservedFromSearchAndRetrieveWithCandidateFallback() = runTest {
    val repository = repository { request ->
      200 to
          if (request.url.encodedPath.endsWith("suggest"))
              """{"attribution":"Search notice","suggestions":[{"name":"Cafe","mapbox_id":"id-1"}]}"""
          else feature().dropLast(1) + ",\"attribution\":\"Retrieve notice\"}"
    }
    val found = repository.searchPlaces("cafe").single()
    assertEquals("Search notice", found.attribution)
    assertEquals("Retrieve notice", repository.resolvePlace(found).attribution)
    val fallback = repository { 200 to feature() }
    assertEquals("Search notice", fallback.resolvePlace(found).attribution)
  }

  @Test
  fun suggestAsksForResultsInTheLanguageOfTheDevice() = runTest {
    val french = repository(language = { "fr" }) { 200 to """{"suggestions":[]}""" }
    val unknown = repository(language = { "" }) { 200 to """{"suggestions":[]}""" }

    french.searchPlaces("louvre")
    unknown.searchPlaces("louvre")

    assertEquals("fr", requests[0].url.queryParameter("language"))
    assertNull(requests[1].url.queryParameter("language"))
  }

  @Test
  fun theDistanceIsKeptOnlyWhenTheSearchWasMeasuredFromAProximity() = runTest {
    val body =
        """{"suggestions":[
          {"name":"Near","mapbox_id":"a","distance":350.4},
          {"name":"Far","mapbox_id":"b","distance":3570},
          {"name":"Negative","mapbox_id":"c","distance":-5},
          {"name":"Text","mapbox_id":"d","distance":"12"},
          {"name":"None","mapbox_id":"e"}]}"""
    val repository = repository { 200 to body }

    val withProximity = repository.searchPlaces("x place", PlaceProximity(48.86, 2.35))
    val without = repository.searchPlaces("x place")

    assertEquals(listOf(350, 3570, null, null, null), withProximity.map { it.distanceMeters })
    // Without a proximity Mapbox measures from the device's IP address, which means nothing here.
    assertEquals(listOf(null, null, null, null, null), without.map { it.distanceMeters })
  }

  @Test
  fun anUncategorisedPlaceNamedLikeTheQueryIsNotTakenForARentalListing() = runTest {
    val body =
        """{"suggestions":[
          {"name":"Parc Rivoli","mapbox_id":"a","feature_type":"poi","poi_category_ids":[]},
          {"name":"Louvre Museum","mapbox_id":"b","feature_type":"poi",
           "poi_category_ids":["museum"]}]}"""

    val found = repository { 200 to body }.searchPlaces("parc rivoli")

    assertEquals(listOf("Parc Rivoli", "Louvre Museum"), found.map { it.name })
  }

  @Test
  fun aResultCarriesTheProvidersFirstCategoryWhenThereIsOne() = runTest {
    val body =
        """{"suggestions":[
          {"name":"Camp Nou","mapbox_id":"a","feature_type":"poi",
           "poi_category":["stadium","sports"],"poi_category_ids":["stadium"]},
          {"name":"La Rambla","mapbox_id":"b","feature_type":"street"}]}"""

    val found = repository { 200 to body }.searchPlaces("camp nou")

    assertEquals(listOf("stadium", null), found.map { it.category })
  }

  @Test
  fun aNullCategoryIsNotShownAsText() = runTest {
    val body =
        """{"suggestions":[
          {"name":"Camp Nou","mapbox_id":"a","feature_type":"poi","poi_category":[null]}]}"""

    val found = repository { 200 to body }.searchPlaces("camp nou")

    assertNull(found.single().category)
  }

  @Test
  fun anEmptyOrBlankCategoryListGivesNoCategory() = runTest {
    val body =
        """{"suggestions":[
          {"name":"Camp Nou","mapbox_id":"a","feature_type":"poi","poi_category":[],"poi_category_ids":["x"]},
          {"name":"Camp Nou Museum","mapbox_id":"b","feature_type":"poi","poi_category":["  "],"poi_category_ids":["x"]}]}"""

    val found = repository { 200 to body }.searchPlaces("camp nou")

    assertEquals(listOf(null, null), found.map { it.category })
  }

  @Test
  fun deviceLanguagesAreSentAsTwoLetterCodesOrLeftOut() {
    assertEquals("id", supportedLanguage("in"))
    assertEquals("he", supportedLanguage("iw"))
    assertEquals("yi", supportedLanguage("ji"))
    assertEquals("fr", supportedLanguage("FR"))
    assertNull(supportedLanguage("fil"))
    assertNull(supportedLanguage(""))
  }

  @Test
  fun rentalListingsComeAfterRealPlacesAndTheRestKeepsTheProvidersOrder() = runTest {
    fun poi(name: String, id: String, categories: String, maki: String) =
        """{"name":"$name","mapbox_id":"$id","feature_type":"poi",""" +
            """"poi_category_ids":$categories,"maki":"$maki"}"""
    val body =
        """{"suggestions":[
          ${poi("Charming duplex steps away", "listing-1", "[]", "marker")},
          ${poi("Louvre Museum", "louvre", """["museum","tourist_attraction"]""", "museum")},
          ${poi("Cosy studio near the Louvre", "listing-2", "[]", "marker")},
          {"name":"Rue de Rivoli","mapbox_id":"street","feature_type":"street"},
          ${poi("Hotel Regina", "hotel", """["hotel","lodging"]""", "lodging")}]}"""

    val found = repository { 200 to body }.searchPlaces("louvre")

    assertEquals(
        listOf("Louvre Museum", "Rue de Rivoli", "Hotel Regina", "Charming duplex steps away"),
        found.map { it.name }.take(4),
    )
    assertEquals(
        listOf("Charming duplex steps away", "Cosy studio near the Louvre"),
        found.map { it.name }.takeLast(2),
    )
  }

  @Test
  fun suggestLimitsTheSearchToTheCountriesInLowerCaseAndOrder() = runTest {
    val repository = repository { 200 to """{"suggestions":[]}""" }

    repository.searchPlaces("big ben", londonProximity, setOf("GB", "FR"))

    assertEquals("fr,gb", requests.single().url.queryParameter("country"))
  }

  @Test
  fun everyOptionOfASearchCanBeLeftOutWhenCallingThroughTheInterface() = runTest {
    val places: PlaceRepository = repository { 200 to """{"suggestions":[]}""" }

    places.searchPlaces("big ben")
    places.searchPlaces("big ben", londonProximity)
    places.searchPlaces("big ben", countryCodes = setOf("GB"))

    assertEquals(null, requests[0].url.queryParameter("proximity"))
    assertEquals(null, requests[0].url.queryParameter("country"))
    assertEquals("-0.12,51.5", requests[1].url.queryParameter("proximity"))
    assertEquals(null, requests[1].url.queryParameter("country"))
    assertEquals(null, requests[2].url.queryParameter("proximity"))
    assertEquals("gb", requests[2].url.queryParameter("country"))
  }

  @Test
  fun aSuggestionThatIsNotAnObjectIsSkipped() = runTest {
    val repository = repository {
      200 to """{"suggestions":[1,null,{"name":"Cafe","mapbox_id":"id-1"}]}"""
    }

    assertEquals(listOf("Cafe"), repository.searchPlaces("cafe").map { it.name })
  }

  @Test
  fun aPlaceWithAnIconOrACategoryIsNotTakenForAListing() = runTest {
    val body =
        """{"suggestions":[
          {"name":"Rental","mapbox_id":"a","feature_type":"poi"},
          {"name":"Museum by icon","mapbox_id":"b","feature_type":"poi","maki":"museum"},
          {"name":"Cafe by category","mapbox_id":"c","feature_type":"poi","maki":"marker",
           "poi_category_ids":["cafe"]}]}"""

    val found = repository { 200 to body }.searchPlaces("place")

    // Only the one with neither an icon nor a category is moved to the end.
    assertEquals(listOf("Museum by icon", "Cafe by category", "Rental"), found.map { it.name })
  }

  @Test
  fun suggestSendsNoCountryWithoutOneAndIgnoresMalformedCodes() = runTest {
    val repository = repository { 200 to """{"suggestions":[]}""" }

    repository.searchPlaces("big ben")
    repository.searchPlaces("big ben", countryCodes = setOf("gb", "GBR", ""))

    assertEquals(null, requests[0].url.queryParameter("country"))
    assertEquals(null, requests[1].url.queryParameter("country"))
  }

  @Test
  fun suggestMapsResultsAndSendsQueryProximityAndSession() = runTest {
    val repository = repository {
      200 to
          """{"suggestions":[
            {"name":"Cafe Romand","mapbox_id":"id-1","full_address":"Place St-Francois, Lausanne"},
            {"name":"Cafe Romand","mapbox_id":"id-1"},
            {"name":"Pizzeria","mapbox_id":"id-2","place_formatted":"Geneva, Switzerland"},
            {"name":"","mapbox_id":"id-3"},
            {"name":"No id"}
          ]}"""
    }

    val result = repository.searchPlaces("  cafe ", PlaceProximity(46.5, 6.6))

    assertEquals(
        listOf(
            PlaceCandidate("id-1", "Cafe Romand", "Place St-Francois, Lausanne"),
            PlaceCandidate("id-2", "Pizzeria", "Geneva, Switzerland"),
        ),
        result,
    )
    val url = requests.single().url
    assertEquals("/search/searchbox/v1/suggest", url.encodedPath)
    assertEquals("cafe", url.queryParameter("q"))
    // The most Mapbox allows: listings are demoted, so real places still fill the list.
    assertEquals("10", url.queryParameter("limit"))
    assertEquals("6.6,46.5", url.queryParameter("proximity"))
    assertEquals("pk.test", url.queryParameter("access_token"))
    assertEquals("s1", url.queryParameter("session_token"))
  }

  @Test
  fun suggestReturnsEmptyListWithoutCallingForShortQuery() = runTest {
    val repository = repository { error("must not be called") }

    assertTrue(repository.searchPlaces("   ").isEmpty())
    assertTrue(repository.searchPlaces("a").isEmpty())
    assertTrue(requests.isEmpty())
  }

  @Test
  fun suggestReturnsEmptyListWhenProviderFindsNothing() = runTest {
    assertTrue(repository { 200 to """{"suggestions":[]}""" }.searchPlaces("zzzz").isEmpty())
    assertTrue(repository { 200 to "{}" }.searchPlaces("zzzz").isEmpty())
  }

  @Test
  fun retrieveMapsGeoJsonCoordinatesAndCountry() = runTest {
    val repository = repository { 200 to feature() }

    val place = repository.resolvePlace(candidate)

    assertEquals(Place("Cafe Romand", "Lausanne, Switzerland", 46.52, 6.63, "CH"), place)
    assertEquals("CH", place.toTripLocation().countryCode)
    val url = requests.single().url
    assertEquals("/search/searchbox/v1/retrieve/id-1", url.encodedPath)
    assertEquals("s1", url.queryParameter("session_token"))
  }

  @Test
  fun retrieveFallsBackToSuggestionNameAndDropsMalformedCountry() = runTest {
    val repository = repository {
      200 to feature(properties = """{"context":{"country":{"country_code":"CHE"}}}""")
    }

    val place = repository.resolvePlace(candidate)

    assertEquals("Cafe Romand", place.name)
    assertNull(place.countryCode)
    assertNull(place.address)
  }

  @Test
  fun retrieveRejectsInvalidCoordinates() = runTest {
    val invalid = listOf("[6.63, 91]", "[181, 46.5]", "[6.63]", "[]", "[\"a\", \"b\"]", "null")
    for (coordinates in invalid) {
      val repository = repository { 200 to feature(coordinates) }
      try {
        repository.resolvePlace(candidate)
        fail("Expected invalid place for $coordinates")
      } catch (_: PlaceSearchException.InvalidPlace) {}
    }
    try {
      repository { 200 to """{"features":[]}""" }.resolvePlace(candidate)
      fail("Expected invalid place")
    } catch (_: PlaceSearchException.InvalidPlace) {}
  }

  @Test
  fun searchSessionIsSharedUntilRetrieveThenRenewed() = runTest {
    val repository = repository {
      if (it.url.encodedPath.endsWith("suggest")) 200 to """{"suggestions":[]}"""
      else 200 to feature()
    }

    repository.searchPlaces("caf")
    repository.searchPlaces("cafe")
    repository.resolvePlace(candidate)
    repository.searchPlaces("pizza")

    assertEquals(
        listOf("s1", "s1", "s1", "s2"),
        requests.map { it.url.queryParameter("session_token") },
    )
  }

  @Test
  fun failedRetrieveKeepsTheSession() = runTest {
    val repository = repository { 500 to "" }

    try {
      repository.resolvePlace(candidate)
      fail("Expected failure")
    } catch (_: PlaceSearchException.Unavailable) {}
    try {
      repository.searchPlaces("cafe")
    } catch (_: PlaceSearchException.Unavailable) {}

    assertEquals(
        listOf("s1", "s1"),
        requests.map { it.url.queryParameter("session_token") },
    )
  }

  @Test
  fun providerErrorsAreTyped() = runTest {
    suspend fun failure(code: Int) =
        try {
          repository { code to "{}" }.searchPlaces("cafe")
          null
        } catch (error: PlaceSearchException) {
          error
        }

    assertTrue(failure(401) is PlaceSearchException.InvalidToken)
    assertTrue(failure(403) is PlaceSearchException.InvalidToken)
    assertTrue(failure(429) is PlaceSearchException.QuotaExceeded)
    assertTrue(failure(500) is PlaceSearchException.Unavailable)
  }

  @Test
  fun networkAndParsingFailuresAreUnavailable() = runTest {
    val offline =
        MapboxPlaceRepository(
            "pk.test",
            OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build(),
        )
    try {
      offline.searchPlaces("cafe")
      fail("Expected failure")
    } catch (error: PlaceSearchException.Unavailable) {
      assertEquals("Place search is unreachable", error.message)
    }
    try {
      repository { 200 to "not json" }.searchPlaces("cafe")
      fail("Expected failure")
    } catch (_: PlaceSearchException.Unavailable) {}
  }

  @Test
  fun missingTokenIsAConfigurationError() = runTest {
    val repository = repository(token = " ") { error("must not be called") }

    try {
      repository.searchPlaces("cafe")
      fail("Expected configuration error")
    } catch (_: PlaceSearchException.Configuration) {}
    try {
      repository.resolvePlace(candidate)
      fail("Expected configuration error")
    } catch (_: PlaceSearchException.Configuration) {}
    assertTrue(requests.isEmpty())
  }

  @Test
  fun cancellingASuggestCancelsTheHttpCall() = runTest {
    val started = CountDownLatch(1)
    val cancelled = CountDownLatch(1)
    val client =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
              started.countDown()
              // Waits for the cancellation, but gives up so a regression fails instead of hanging.
              val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
              while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(10)
              if (chain.call().isCanceled()) cancelled.countDown()
              throw IOException("Canceled")
            }
            .build()
    val repository = MapboxPlaceRepository("pk.test", client)

    val job = async(start = CoroutineStart.UNDISPATCHED) { repository.searchPlaces("cafe") }
    assertTrue(started.await(5, TimeUnit.SECONDS))
    job.cancel()

    assertTrue(cancelled.await(5, TimeUnit.SECONDS))
  }

  @Test
  fun shortQueryReturnsEmptyListEvenWithoutToken() = runTest {
    val repository = repository(token = "") { error("must not be called") }

    assertTrue(repository.searchPlaces("a").isEmpty())
    assertTrue(repository.searchPlaces("ca").isEmpty())
    assertTrue(repository.searchPlaces("  ").isEmpty())
    assertTrue(requests.isEmpty())
  }

  @Test
  fun resolvePlaceRejectsBlankIdWithoutCallingTheProvider() = runTest {
    val repository = repository { error("must not be called") }

    try {
      repository.resolvePlace(PlaceCandidate(" ", "Cafe Romand", null))
      fail("Expected invalid place")
    } catch (_: PlaceSearchException.InvalidPlace) {}
    assertTrue(requests.isEmpty())
  }

  @Test
  fun resolvePlaceRejectsCoordinatesThatAreNotNumbers() = runTest {
    val repository = repository { 200 to feature("[\"6.63\", \"46.52\"]") }

    try {
      repository.resolvePlace(candidate)
      fail("Expected invalid place")
    } catch (_: PlaceSearchException.InvalidPlace) {}
  }

  @Test
  fun candidateAndPlaceShareTheSameAddressFallback() = runTest {
    val repository = repository {
      if (it.url.encodedPath.endsWith("suggest"))
          200 to
              """{"suggestions":[{"name":"Park","mapbox_id":"p","place_formatted":"Lausanne"}]}"""
      else 200 to feature(properties = """{"name":"Park","place_formatted":"Lausanne"}""")
    }

    val found = repository.searchPlaces("park").single()
    val place = repository.resolvePlace(found)

    assertEquals("Lausanne", found.address)
    assertEquals(found.address, place.address)
  }

  @Test
  fun unusablePlaceStillEndsTheSession() = runTest {
    val answers =
        listOf(
            feature("[6.63, 91]"), // Out of range: Mapbox still completed the retrieve.
            """{"features":[]}""",
        )
    for (answer in answers) {
      requests.clear()
      val repository = repository { 200 to answer }

      try {
        repository.resolvePlace(candidate)
        fail("Expected invalid place")
      } catch (_: PlaceSearchException.InvalidPlace) {}
      try {
        repository.searchPlaces("cafe")
      } catch (_: PlaceSearchException) {}

      assertEquals(listOf("s1", "s2"), requests.map { it.url.queryParameter("session_token") })
    }
  }

  @Test
  fun refusedRequestStartsANewSession() = runTest {
    for (code in listOf(400, 422)) {
      requests.clear()
      val repository = repository { code to "{}" }

      for (call in 1..2) {
        try {
          repository.searchPlaces("cafe")
          fail("Expected failure")
        } catch (_: PlaceSearchException.Unavailable) {}
      }

      assertEquals(listOf("s1", "s2"), requests.map { it.url.queryParameter("session_token") })
    }
  }

  @Test
  fun refusedRetrieveStartsANewSession() = runTest {
    val repository = repository { 400 to "{}" }

    try {
      repository.resolvePlace(candidate)
      fail("Expected failure")
    } catch (_: PlaceSearchException.Unavailable) {}
    try {
      repository.searchPlaces("cafe")
    } catch (_: PlaceSearchException.Unavailable) {}

    assertEquals(listOf("s1", "s2"), requests.map { it.url.queryParameter("session_token") })
  }

  @Test
  fun countryCodeWithNonAsciiLettersIsDropped() = runTest {
    val repository = repository {
      200 to
          feature(
              properties = """{"name":"Cafe","context":{"country":{"country_code":"\u00e9a"}}}"""
          )
    }

    // A code that TripLocation would reject must not make the place fail.
    val place = repository.resolvePlace(candidate)

    assertNull(place.countryCode)
    place.toTripLocation()
  }

  @Test
  fun unreadableSuccessfulRetrieveStillEndsTheSession() = runTest {
    // Mapbox answered with a success status, so the retrieve is complete whatever the body is.
    for (body in listOf("not json", "", "{")) {
      requests.clear()
      val repository = repository { 200 to body }

      try {
        repository.resolvePlace(candidate)
        fail("Expected failure for body \"$body\"")
      } catch (_: PlaceSearchException.Unavailable) {}
      try {
        repository.searchPlaces("cafe")
      } catch (_: PlaceSearchException) {}

      assertEquals(listOf("s1", "s2"), requests.map { it.url.queryParameter("session_token") })
    }
  }

  @Test
  fun unreadableSearchAnswerKeepsTheSession() = runTest {
    // Only a retrieve ends the session; a broken suggest answer is just retried.
    val repository = repository { 200 to "not json" }

    repeat(2) {
      try {
        repository.searchPlaces("cafe")
      } catch (_: PlaceSearchException.Unavailable) {}
    }

    assertEquals(listOf("s1", "s1"), requests.map { it.url.queryParameter("session_token") })
  }

  private companion object {
    const val PROPERTIES =
        """{"name":"Cafe Romand","full_address":"Lausanne, Switzerland",
          "context":{"country":{"country_code":"ch"}}}"""
  }
}
