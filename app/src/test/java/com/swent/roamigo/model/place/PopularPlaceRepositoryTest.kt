package com.swent.roamigo.model.place

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.network.ROAMIGO_USER_AGENT
import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PopularPlaceRepositoryTest {
  private val requests = mutableListOf<Request>()
  private var now = 0L

  private fun repository(respond: (Request) -> Pair<Int, String>): WikipediaPopularPlaceRepository {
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
    return WikipediaPopularPlaceRepository(client, now = { now })
  }

  private fun page(
      title: String,
      views: Int?,
      photo: Boolean = true,
      latitude: Double? = 41.4,
  ): String {
    val pageViews = views?.let {
      ""","pageviews":{"2026-11-01":$it,"2026-11-02":null,"2026-11-03":1}"""
    }
    val image =
        if (photo) {
          ""","thumbnail":{"source":"https://upload.wikimedia.org/$title.jpg"},"pageimage":"$title.jpg""""
        } else ""
    val point = latitude?.let { ""","coordinates":[{"lat":$it,"lon":2.17}]""" }
    return """"$title":{"title":"$title"${pageViews.orEmpty()}$image${point.orEmpty()}}"""
  }

  private fun pages(vararg pages: String) = """{"query":{"pages":{${pages.joinToString(",")}}}}"""

  @Test
  fun placesComeMostViewedFirstWithTheirPhotoAndCoordinates() = runTest {
    val repository = repository {
      200 to pages(page("Park Güell", 8000), page("Sagrada Família", 100000))
    }

    val places = repository.popularPlaces("Barcelona", "ES")

    assertEquals(listOf("Sagrada Família", "Park Güell"), places.map { it.place.name })
    val first = places.first()
    assertEquals(41.4, first.place.latitude, 0.0)
    assertEquals(2.17, first.place.longitude, 0.0)
    assertEquals(null, first.place.countryCode)
    assertEquals("https://upload.wikimedia.org/Sagrada Família.jpg", first.photo.imageUrl)
    assertEquals(
        "https://en.wikipedia.org/wiki/File:Sagrada%20Fam%C3%ADlia.jpg",
        first.photo.sourceUrl,
    )
  }

  @Test
  fun anArticleWithoutAPhotoOrValidCoordinatesIsLeftOut() = runTest {
    val repository = repository {
      200 to
          pages(
              page("Casa Batlló", 50),
              page("No photo", 999, photo = false),
              page("No point", 999, latitude = null),
              page("Nowhere", 999, latitude = 123.0),
          )
    }

    assertEquals(
        listOf("Casa Batlló"),
        repository.popularPlaces("Barcelona", null).map { it.place.name },
    )
  }

  @Test
  fun anArticleWithoutViewsComesLast() = runTest {
    val repository = repository { 200 to pages(page("Unseen", null), page("Seen", 5)) }

    assertEquals(
        listOf("Seen", "Unseen"),
        repository.popularPlaces("Lausanne", null).map { it.place.name },
    )
  }

  @Test
  fun onlyTheTenMostViewedAreKept() = runTest {
    val all = (1..15).map { page("Place $it", it) }.toTypedArray()
    val repository = repository { 200 to pages(*all) }

    val places = repository.popularPlaces("Paris", null)

    assertEquals(MAX_POPULAR_PLACES, places.size)
    assertEquals("Place 15", places.first().place.name)
    assertEquals("Place 6", places.last().place.name)
  }

  @Test
  fun theRequestAsksForTheTouristAttractionsOfTheCityAndNamesItself() = runTest {
    repository { 200 to pages() }.popularPlaces(" Paris ", null)

    val request = requests.single()
    assertEquals("Category:Tourist attractions in Paris", request.url.queryParameter("gcmtitle"))
    assertEquals("categorymembers", request.url.queryParameter("generator"))
    assertEquals("pageviews|pageimages|coordinates", request.url.queryParameter("prop"))
    assertEquals(ROAMIGO_USER_AGENT, request.header("User-Agent"))
  }

  @Test
  fun aCityIsAskedForOnceAndABlankCityNotAtAll() = runTest {
    val repository = repository { 200 to pages(page("Louvre", 10)) }

    repository.popularPlaces("Paris", null)
    repository.popularPlaces("paris", null)
    assertTrue(repository.popularPlaces("  ", null).isEmpty())

    assertEquals(1, requests.size)
  }

  @Test
  fun aCityWithoutACategoryHasNoPopularPlaces() = runTest {
    val repository = repository { 200 to """{"batchcomplete":""}""" }

    assertTrue(repository.popularPlaces("Smalltown", null).isEmpty())
  }

  @Test
  fun aFailedOrUnreadableAnswerGivesNothingAndIsAskedAgainNextTime() = runTest {
    var answer: () -> Pair<Int, String> = { throw IOException("offline") }
    val repository = repository { answer() }

    assertTrue(repository.popularPlaces("Paris", null).isEmpty())
    answer = { 500 to "{}" }
    assertTrue(repository.popularPlaces("Paris", null).isEmpty())
    now = 61_000L
    answer = { 200 to "not json" }
    assertTrue(repository.popularPlaces("Paris", null).isEmpty())
    answer = { 200 to pages(page("Louvre", 10)) }

    assertEquals(listOf("Louvre"), repository.popularPlaces("Paris", null).map { it.place.name })
    assertEquals(4, requests.size)
  }

  @Test
  fun thePhotoThatComesInALaterBatchIsMergedIntoItsPlace() = runTest {
    val first =
        """{"continue":{"picontinue":"5","continue":"||"},"query":{"pages":{""" +
            """"Sagrada":{"title":"Sagrada","pageviews":{"d":900},"coordinates":[{"lat":41.4,"lon":2.17}]}}}}"""
    val second = pages(page("Sagrada", null))
    val repository = repository { request ->
      200 to if (request.url.queryParameter("picontinue") == null) first else second
    }

    val places = repository.popularPlaces("Barcelona", null)

    assertEquals(listOf("Sagrada"), places.map { it.place.name })
    assertEquals(2, requests.size)
    assertEquals("5", requests.last().url.queryParameter("picontinue"))
  }

  @Test
  fun aCategoryThatNeverStopsContinuingIsReadForTenBatchesOnly() = runTest {
    val endless = """{"continue":{"picontinue":"5"},"query":{"pages":{}}}"""
    val repository = repository { 200 to endless }

    assertTrue(repository.popularPlaces("Paris", null).isEmpty())

    assertEquals(10, requests.size)
  }

  private val newYork = PlaceProximity(40.7128, -74.0060)
  private val barcelona = PlaceProximity(41.39, 2.17)

  private fun isNearbySearch(request: Request) = request.url.queryParameter("generator") == "search"

  @Test
  fun aCityWithoutACategoryIsFilledWithTheLandmarksAroundIt() = runTest {
    val repository = repository { request ->
      200 to
          if (isNearbySearch(request)) {
            pages(
                page("New York City", 900000),
                page("Brooklyn Bridge", 40000),
                page("Empire State Building", 70000),
            )
          } else pages()
    }

    val places = repository.popularPlaces("New York", "US", newYork)

    // The city's own article is not a place to go to.
    assertEquals(listOf("Empire State Building", "Brooklyn Bridge"), places.map { it.place.name })
    val search = requests.single(::isNearbySearch)
    assertEquals(
        "nearcoord:10km,40.7128,-74.006",
        search.url.queryParameter("gsrsearch")?.substringAfter("tower "),
    )
  }

  @Test
  fun theCategoryComesFirstAndTheLandmarksAroundItCompleteTheTen() = runTest {
    val repository = repository { request ->
      200 to
          if (isNearbySearch(request)) {
            pages(
                page("Park Güell", 5),
                *Array(12) { page("Nearby $it", 1000 - it) },
            )
          } else pages(page("Park Güell", 1), page("Casa Milà", 2))
    }

    val places = repository.popularPlaces("Barcelona", "ES", barcelona).map { it.place.name }

    assertEquals(MAX_POPULAR_PLACES, places.size)
    // Casa Milà has fewer views than the nearby places but comes from the category, so it leads.
    assertEquals(listOf("Casa Milà", "Park Güell", "Nearby 0"), places.take(3))
  }

  @Test
  fun aFullCategoryOrAnUnknownPositionDoesNotSearchAround() = runTest {
    val full = repository { 200 to pages(*Array(10) { page("Place $it", 10 - it) }) }
    full.popularPlaces("Paris", null, barcelona)
    assertTrue(requests.none(::isNearbySearch))

    requests.clear()
    repository { 200 to pages() }.popularPlaces("Smalltown", null, null)
    assertTrue(requests.none(::isNearbySearch))
  }

  @Test
  fun theSameNameAtAnotherPositionIsAskedAgain() = runTest {
    val repository = repository { 200 to pages() }

    repository.popularPlaces("Paris", null, PlaceProximity(48.85, 2.35))
    repository.popularPlaces("Paris", null, PlaceProximity(33.66, -95.55))

    assertEquals(4, requests.size)
  }

  @Test
  fun aCategoryOfAnotherCityWithTheSameNameIsNotTakenAndTheLandmarksAroundTheCityAre() = runTest {
    val parisTexas = PlaceProximity(33.66, -95.55)
    val repository = repository { request ->
      200 to
          if (isNearbySearch(request)) pages(page("Love Civic Center", 5, latitude = 33.66))
          // The category is the one of Paris, France.
          else
              pages(
                  page("Eiffel Tower", 900, latitude = 48.86),
                  page("Louvre", 800, latitude = 48.86),
              )
    }

    val places = repository.popularPlaces("Paris", "US", parisTexas)

    assertEquals(listOf("Love Civic Center"), places.map { it.place.name })
  }

  @Test
  fun theCategoryPlacesAreKeptWhenTheSearchAroundFailsButTheListIsNotRemembered() = runTest {
    var broken = true
    val repository = repository { request ->
      if (isNearbySearch(request) && broken) throw IOException("offline")
      200 to
          if (isNearbySearch(request)) pages(page("Nearby", 1, latitude = 41.4))
          else pages(page("Casa Milà", 2, latitude = 41.4))
    }

    val first = repository.popularPlaces("Barcelona", "ES", barcelona).map { it.place.name }
    broken = false
    val second = repository.popularPlaces("Barcelona", "ES", barcelona).map { it.place.name }

    assertEquals(listOf("Casa Milà"), first)
    // The incomplete list was not remembered, so the next opening completes it.
    assertEquals(listOf("Casa Milà", "Nearby"), second)
  }

  @Test
  fun answersWithOtherStatusesGiveNothingAndAreAskedAgain() = runTest {
    val repository = repository { 404 to "" }

    assertTrue(repository.popularPlaces("Barcelona", "ES").isEmpty())
    assertTrue(repository.popularPlaces("Barcelona", "ES").isEmpty())

    assertEquals(2, requests.size)
  }

  @Test
  fun pagesThatCannotBeUsedAreLeftOutWhateverIsWrongWithThem() = runTest {
    val photo =
        """"thumbnail":{"source":"https://upload.wikimedia.org/a.jpg"},"pageimage":"a.jpg""""
    fun odd(key: String, title: String, thumbnail: String, point: String) =
        """"$key":{"title":"$title",$thumbnail,"coordinates":[$point]}"""
    val repository = repository {
      200 to
          pages(
              """"1":5""",
              odd("2", "", photo, """{"lat":41.4,"lon":2.1}"""),
              odd(
                  "3",
                  "No source",
                  """"thumbnail":{"source":""},"pageimage":"a.jpg"""",
                  """{"lat":41.4,"lon":2.1}""",
              ),
              odd("4", "Too far north", photo, """{"lat":95.0,"lon":2.1}"""),
              odd("5", "Too far east", photo, """{"lat":41.4,"lon":200.0}"""),
              page("Casa Milà", 2, latitude = 41.4),
          )
    }

    val places = repository.popularPlaces("Barcelona", "ES").map { it.place.name }

    assertEquals(listOf("Casa Milà"), places)
  }

  @Test
  fun onlyTheLatestAnswersAreRemembered() = runTest {
    val repository = repository { 200 to pages(page("Casa Milà", 2)) }
    for (index in 1..21) repository.popularPlaces("City $index", "ES")
    val asked = requests.size

    // The newest is still remembered, the oldest has been dropped and is asked for again.
    repository.popularPlaces("City 21", "ES")
    assertEquals(asked, requests.size)
    repository.popularPlaces("City 1", "ES")
    assertEquals(asked + 1, requests.size)
  }

  @Test
  fun anUnreadableSearchAroundKeepsTheCategoryPlacesToo() = runTest {
    val repository = repository { request ->
      if (isNearbySearch(request)) 200 to "not json"
      else 200 to pages(page("Casa Milà", 2, latitude = 41.4))
    }

    val places = repository.popularPlaces("Barcelona", "ES", barcelona).map { it.place.name }

    assertEquals(listOf("Casa Milà"), places)
  }

  @Test
  fun aRefusedSearchAroundKeepsTheCategoryPlacesAndPausesTheLookups() = runTest {
    val repository = repository { request ->
      if (isNearbySearch(request)) 429 to ""
      else 200 to pages(page("Casa Milà", 2, latitude = 41.4))
    }

    val places = repository.popularPlaces("Barcelona", "ES", barcelona).map { it.place.name }
    val asked = requests.size
    // Paused: the same city is not asked for again, and nothing else is either.
    repository.popularPlaces("Barcelona", "ES", barcelona)
    repository.popularPlaces("Madrid", "ES", barcelona)

    assertEquals(listOf("Casa Milà"), places)
    assertEquals(asked, requests.size)
  }

  @Test
  fun aRefusalPausesTheLookupsForAsLongAsWikipediaAsksAndAnUnreadableDelayGivesTheDefault() =
      runTest {
        var retryAfter: String? = "30"
        val client =
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                  requests += chain.request()
                  Response.Builder()
                      .request(chain.request())
                      .protocol(Protocol.HTTP_1_1)
                      .code(429)
                      .message("slow down")
                      .apply { retryAfter?.let { header("Retry-After", it) } }
                      .body("".toResponseBody("application/json".toMediaType()))
                      .build()
                }
                .build()
        val repository = WikipediaPopularPlaceRepository(client, now = { now })

        assertTrue(repository.popularPlaces("Paris", null).isEmpty())
        now = 29_000L
        assertTrue(repository.popularPlaces("Paris", null).isEmpty())
        assertEquals(1, requests.size)
        now = 31_000L
        assertTrue(repository.popularPlaces("Paris", null).isEmpty())
        assertEquals(2, requests.size)

        retryAfter = "Wed, 21 Oct 2026 07:28:00 GMT"
        now = 100_000L
        repository.popularPlaces("Paris", null)
        now = 159_000L
        repository.popularPlaces("Paris", null)
        assertEquals(3, requests.size)
        now = 161_000L
        repository.popularPlaces("Paris", null)
        assertEquals(4, requests.size)
      }

  @Test
  fun aHugeDelayIsCutToFiveMinutesAndDoesNotWrapAround() {
    assertEquals(300_000L, pauseMillisOf("9223372036854775807"))
    assertEquals(300_000L, pauseMillisOf("86400"))
    assertEquals(1_000L, pauseMillisOf("0"))
    assertEquals(1_000L, pauseMillisOf("-5"))
    assertEquals(DEFAULT_PAUSE_MILLIS, pauseMillisOf(null))
    assertEquals(DEFAULT_PAUSE_MILLIS, pauseMillisOf("soon"))
  }

  @Test
  fun theSameNameOfAnotherCountryIsAskedAgainAndThePlacesCarryNoCountry() = runTest {
    val repository = repository { 200 to pages(page("Louvre", 10)) }

    val french = repository.popularPlaces("Paris", "FR", barcelona).single()
    val asked = requests.size
    val american = repository.popularPlaces("Paris", "US", barcelona).single()

    // Both were asked for, and neither place claims the city's country: one across a border would
    // be saved with the wrong one.
    assertEquals(asked * 2, requests.size)
    assertEquals(null, french.place.countryCode)
    assertEquals(null, american.place.countryCode)
  }

  @Test
  fun aLongCategoryIsReadToItsEndSoALateLetterCanStillBeTheMostVisited() = runTest {
    val repository = repository { request ->
      val batch = request.url.queryParameter("picontinue")?.toInt() ?: 0
      val next = if (batch < 8) """"continue":{"picontinue":"${batch + 1}"},""" else ""
      200 to
          "{" +
              next +
              """"query":{"pages":{${page(if (batch == 8) "Westminster Abbey" else "Batch $batch", if (batch == 8) 999 else 1)}}}}"""
    }

    val places = repository.popularPlaces("London", null).map { it.place.name }

    assertEquals("Westminster Abbey", places.first())
    assertEquals(9, requests.size)
  }
}
