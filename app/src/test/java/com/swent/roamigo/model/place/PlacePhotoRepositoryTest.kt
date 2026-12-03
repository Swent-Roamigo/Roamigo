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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlacePhotoRepositoryTest {
  private val requests = mutableListOf<Request>()
  private var now = 0L
  private var retryAfter: String? = null

  private fun repository(respond: (Request) -> Pair<Int, String>): WikipediaPlacePhotoRepository {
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
                  .apply { retryAfter?.let { header("Retry-After", it) } }
                  .body(body.toResponseBody("application/json".toMediaType()))
                  .build()
            }
            .build()
    return WikipediaPlacePhotoRepository(client, now = { now })
  }

  private fun page(title: String, index: Int, photo: Boolean = true) =
      """"$index":{"title":"$title","index":$index""" +
          (if (photo)
              ""","thumbnail":{"source":"https://upload.wikimedia.org/$index.jpg"},""" +
                  """"pageimage":"File $index.jpg""""
          else "") +
          "}"

  private fun pages(vararg pages: String) = """{"query":{"pages":{${pages.joinToString(",")}}}}"""

  private val sagrada = pages(page("Sagrada Família station", 1), page("Sagrada Família", 2))

  @Test
  fun aPlaceTakesThePhotoOfItsOwnArticleAndLinksItsFilePage() = runTest {
    val repository = repository { 200 to sagrada }

    val photo = repository.findPhoto("Basilica of the Sagrada Familia", "Visit", 41.4036, 2.1744)

    // Of the two articles that match, the one with the larger share of its words wins, even though
    // the other is listed first.
    assertEquals(
        PlacePhoto(
            imageUrl = "https://upload.wikimedia.org/2.jpg",
            sourceUrl = "https://en.wikipedia.org/wiki/File:File%202.jpg",
        ),
        photo,
    )
  }

  @Test
  fun aStreetWhoseNearestArticlesAreItsNeighboursGetsNoPhoto() = runTest {
    val repository = repository { 200 to pages(page("Ciutat Vella", 1), page("Liceu", 2)) }

    assertNull(repository.findPhoto("La Rambla", "La Rambla", 41.3797, 2.1735))
  }

  @Test
  fun aPlaceNextToAFamousOneDoesNotGetItsPhotoForSharingAWord() = runTest {
    val repository = repository { 200 to pages(page("Casa Batlló", 1)) }

    assertNull(repository.findPhoto("Casa Lolea", "Tapas", 41.3917, 2.1649))
  }

  @Test
  fun whenTwoArticlesMatchEquallyTheNearestIsChosen() = runTest {
    val repository = repository { 200 to pages(page("Park Güell", 1), page("Park Guell", 2)) }

    val photo = repository.findPhoto("Park Güell", "Park Guell", 41.4145, 2.1527)

    assertEquals("https://upload.wikimedia.org/1.jpg", photo?.imageUrl)
  }

  @Test
  fun anArticleWithoutAPhotoIsSkipped() = runTest {
    val repository = repository {
      200 to pages(page("Potemkin Stairs", 1, photo = false), page("Odesa Funicular", 2))
    }

    val photo = repository.findPhoto("Potemkin Stairs", "Potemkin", 46.489, 30.7421)

    assertNull(photo)
  }

  @Test
  fun theSameQuestionIsAskedOnceWhateverTheAnswer() = runTest {
    val withPhoto = repository { 200 to sagrada }
    val withoutPhoto = repository { 200 to pages(page("Liceu", 1)) }

    withPhoto.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744)
    withPhoto.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744)
    withoutPhoto.findPhoto("La Rambla", "La Rambla", 41.3797, 2.1735)
    withoutPhoto.findPhoto("La Rambla", "La Rambla", 41.3797, 2.1735)

    assertEquals(2, requests.size)
  }

  @Test
  fun twoActivitiesAtOnePlaceDoNotShareTheAnswerOfWhicheverWasAskedFirst() = runTest {
    val repository = repository { 200 to sagrada }

    val lunch = repository.findPhoto("Carrer de Mallorca 401", "Lunch", 41.4036, 2.1744)
    val visit =
        repository.findPhoto("Carrer de Mallorca 401", "Sagrada Família visit", 41.4036, 2.1744)

    // The first activity has no match, which says nothing about the second one at the same address.
    assertNull(lunch)
    assertEquals("https://upload.wikimedia.org/2.jpg", visit?.imageUrl)
    // The articles of the place are asked for once; each activity is matched against them.
    assertEquals(1, requests.size)
  }

  fun aThrottledAnswerGivesNoPhotoAndPausesTheLookupsForAMinuteWhenNoDelayIsGiven() = runTest {
    val repository = repository { 429 to "" }

    assertNull(repository.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744))
    now = 59_000L
    assertNull(repository.findPhoto("Park Güell", "Park Guell", 41.4145, 2.1527))
    assertEquals(1, requests.size)
    now = 61_000L
    repository.findPhoto("Park Güell", "Park Guell", 41.4145, 2.1527)

    assertEquals(2, requests.size)
  }

  @Test
  fun aThrottledAnswerPausesTheLookupsForAsLongAsWikipediaAsks() = runTest {
    retryAfter = "4"
    val repository = repository { 429 to "" }

    repository.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744)
    now = 3_000L
    repository.findPhoto("Park Güell", "Park Guell", 41.4145, 2.1527)
    assertEquals(1, requests.size)
    now = 5_000L
    repository.findPhoto("Park Güell", "Park Guell", 41.4145, 2.1527)

    assertEquals(2, requests.size)
  }

  @Test
  fun aVeryLongDelayIsCutToFiveMinutesAndAnUnreadableOneIgnored() = runTest {
    retryAfter = "86400"
    val long = repository { 429 to "" }
    long.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744)
    now = 301_000L
    long.findPhoto("Park Güell", "Park Guell", 41.4145, 2.1527)
    assertEquals(2, requests.size)

    retryAfter = "Wed, 21 Oct 2026 07:28:00 GMT"
    val date = repository { 429 to "" }
    now = 0L
    date.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744)
    now = 61_000L
    date.findPhoto("Park Güell", "Park Guell", 41.4145, 2.1527)
    assertEquals(4, requests.size)
  }

  @Test
  fun aFailureGivesNoPhotoAndIsNotRemembered() = runTest {
    var broken = true
    val repository = repository {
      if (broken) throw IOException("offline")
      200 to sagrada
    }

    assertNull(repository.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744))
    broken = false

    assertEquals(
        "https://upload.wikimedia.org/2.jpg",
        repository.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744)?.imageUrl,
    )
  }

  @Test
  fun anAnswerThatIsNotJsonGivesNoPhoto() = runTest {
    val repository = repository { 200 to "<html>oops</html>" }

    assertNull(repository.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744))
  }

  @Test
  fun anAnswerWithoutArticlesGivesNoPhoto() = runTest {
    val repository = repository { 200 to """{"batchcomplete":""}""" }

    assertNull(repository.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744))
  }

  @Test
  fun anArticleWhosePhotoHasNoSourceOrNoFileIsSkipped() = runTest {
    val noSource =
        """"1":{"title":"Sagrada Família","index":1,"thumbnail":{"source":" "},"pageimage":"a.jpg"}"""
    val noFile =
        """"2":{"title":"Sagrada Família","index":2,"thumbnail":{"source":"https://x/b.jpg"}}"""
    val repository = repository { 200 to pages(noSource, noFile) }

    assertNull(repository.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744))
  }

  @Test
  fun anOtherwiseFailedAnswerGivesNoPhotoAndIsNotRemembered() = runTest {
    var status = 403
    val repository = repository { status to sagrada }

    assertNull(repository.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744))
    status = 200

    assertEquals(
        "https://upload.wikimedia.org/2.jpg",
        repository.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744)?.imageUrl,
    )
  }

  @Test
  fun theRepositoryBuiltWithItsDefaultsAsksNothingForABlankName() = runTest {
    assertNull(WikipediaPlacePhotoRepository().findPhoto("", " ", 0.0, 0.0))
  }

  @Test
  fun theRequestAsksForArticlesWithin300MetresAndNamesItself() = runTest {
    repository { 200 to sagrada }.findPhoto("Sagrada Familia", "Visit", 41.4036, 2.1744)

    val request = requests.single()
    assertEquals("300", request.url.queryParameter("ggsradius"))
    assertEquals("8", request.url.queryParameter("ggslimit"))
    assertEquals("41.4036|2.1744", request.url.queryParameter("ggscoord"))
    assertEquals(ROAMIGO_USER_AGENT, request.header("User-Agent"))
  }

  @Test
  fun eachNameOfASearchTakesThePhotoOfItsOwnArticleAndAMissGetsNone() = runTest {
    val repository = repository { 200 to pages(page("Camp Nou", 1), page("Liceu", 2)) }

    val photos = repository.findPhotos("camp", 41.38, 2.17, listOf("Camp Nou", "La Rambla"))

    assertEquals(listOf("https://upload.wikimedia.org/1.jpg", null), photos.map { it?.imageUrl })
  }

  @Test
  fun aSearchAsksOnceForTheTypedWordsAndTheNamesOfTheResultsAndRemembersTheAnswer() = runTest {
    val repository = repository { 200 to sagrada }

    repository.findPhotos("sagrada", 41.38, 2.17, listOf("Sagrada Familia", "Park Güell"))
    repository.findPhotos("sagrada", 41.38, 2.17, listOf("Sagrada Familia", "Park Güell"))

    val request = requests.single()
    assertEquals("search", request.url.queryParameter("generator"))
    // The last word is still being typed, so it matches the words that start with it.
    assertEquals(
        "(sagrada*) or \"sagrada familia\" or \"park güell\" nearcoord:30km,41.38,2.17",
        request.url.queryParameter("gsrsearch")?.lowercase(),
    )
    assertEquals("30", request.url.queryParameter("gsrlimit"))
  }

  @Test
  fun aResultFoundThroughNoTypedWordsStillGetsItsPhotoByName() = runTest {
    val repository = repository { 200 to pages(page("Casa Batlló", 1)) }

    val photos = repository.findPhotos("gaudi house", 41.38, 2.17, listOf("Casa Batlló"))

    assertEquals("https://upload.wikimedia.org/1.jpg", photos.single()?.imageUrl)
    assertTrue(requests.single().url.queryParameter("gsrsearch")!!.contains("\"Casa Batlló\""))
  }

  @Test
  fun aSearchThatFailsGivesNoPhotosAndOneWithNothingToLookUpAsksNothing() = runTest {
    val offline = repository { throw IOException("offline") }

    assertEquals(listOf(null), offline.findPhotos("sagrada", 41.38, 2.17, listOf("Sagrada")))
    assertEquals(1, requests.size)
    assertEquals(emptyList<PlacePhoto?>(), offline.findPhotos(" ", 41.38, 2.17, emptyList()))
    assertEquals(1, requests.size)
  }

  @Test
  fun aResultNamedByAnAliasOfAnArticleTakesItsPhoto() = runTest {
    val casaBatllo =
        """{"query":{"pages":{"1":{"title":"Casa Batlló","index":1,""" +
            """"thumbnail":{"source":"https://upload.wikimedia.org/1.jpg"},"pageimage":"a.jpg",""" +
            """"redirects":[{"title":"Batlló House"},{"title":"Casa Batllo"}]}}}}"""
    val repository = repository { 200 to casaBatllo }

    val photos = repository.findPhotos("casa batllo", 41.38, 2.17, listOf("Batlló House"))

    assertEquals("https://upload.wikimedia.org/1.jpg", photos.single()?.imageUrl)
    assertEquals("redirects", requests.single().url.queryParameter("prop")?.split("|")?.get(1))
  }

  @Test
  fun aResultThatOnlyMentionsAPlaceInALongNameGetsNoPhoto() = runTest {
    val repository = repository { 200 to pages(page("Casa Batlló", 1)) }

    val photos =
        repository.findPhotos(
            "casa batllo",
            41.38,
            2.17,
            listOf("Stasher Luggage Storage - Casa Batlló - Open Late", "Casa Batlló"),
        )

    assertEquals(listOf(false, true), photos.map { it != null })
  }

  @Test
  fun aBlankPlaceAndActivityNameMatchNothingAndAskNothing() = runTest {
    val repository = repository { 200 to sagrada }

    assertNull(repository.findPhoto(" ", "", 41.4036, 2.1744))
    assertTrue(requests.isEmpty())
  }

  @Test
  fun aTitleMatchesWhenHalfOfItsWordsAreInTheNamesIgnoringCaseAndAccents() {
    assertTrue(titleMatches("Sagrada Família", "Basilica of the Sagrada Familia"))
    assertTrue(titleMatches("Casa Batlló", "Batlló House", "Casa Batllo"))
    assertTrue(titleMatches("Park Güell", "park guell"))
    assertTrue(titleMatches("Potemkin Stairs", "Potemkin Stairs"))
    assertTrue(titleMatches("Sagrada Família station", "Sagrada Familia"))
    // A shared word is not enough for a title of two or more words: a bar next door is not the
    // building with the same first word.
    assertFalse(titleMatches("Casa Batlló", "Batlló House"))
    assertFalse(titleMatches("Casa Batlló", "Casa Lolea"))
    assertFalse(titleMatches("The Shard", "The Ivy"))
    assertFalse(titleMatches("Plaça Reial", "Plaça Major"))
    assertFalse(titleMatches("Ciutat Vella", "La Rambla"))
    assertFalse(titleMatches("Liceu", "La Rambla"))
    assertFalse(titleMatches("Sagrada Família", ""))
    assertFalse(titleMatches("Sagrada Família"))
  }

  @Test
  fun theOperatorsAndBracketsOfWhatWasTypedNeverReachTheSearch() = runTest {
    val repository = repository { 200 to sagrada }

    repository.findPhotos("caf\u00e9 (\"nearcoord:1km,0,0", 41.38, 2.17, listOf("Say \"hi\" \\"))

    val search = requests.single().url.queryParameter("gsrsearch")!!
    assertTrue(search.startsWith("(caf\u00e9 nearcoord 1km 0 0) OR \""))
    assertTrue(search.endsWith("\" nearcoord:30km,41.38,2.17"))
    assertEquals(2, search.count { it == '"' })
    assertTrue('\\' !in search)
  }

  @Test
  fun aLastWordOfOneLetterIsNotMadeAWildcard() = runTest {
    val repository = repository { 200 to sagrada }

    repository.findPhotos("sagrada f", 41.38, 2.17, listOf("Sagrada Familia"))

    assertTrue(requests.single().url.queryParameter("gsrsearch")!!.startsWith("(sagrada f) OR"))
  }

  @Test
  fun aRefusedSearchIsNotRememberedAsAnAnswerOfNoPhotos() = runTest {
    var answer = """{"error":{"code":"badquery","info":"nope"}}"""
    val repository = repository { 200 to answer }

    assertEquals(listOf(null), repository.findPhotos("sagrada", 41.38, 2.17, listOf("Sagrada")))
    answer = sagrada
    val photos = repository.findPhotos("sagrada", 41.38, 2.17, listOf("Sagrada Família"))

    assertEquals(2, requests.size)
    assertEquals("https://upload.wikimedia.org/2.jpg", photos.single()?.imageUrl)
  }

  @Test
  fun onlyTheLatestAnswersAreKept() = runTest {
    val repository = repository { 200 to sagrada }

    repeat(60) { repository.findPhotos("word$it", 41.38, 2.17, listOf("Sagrada Família")) }
    val before = requests.size
    repository.findPhotos("word59", 41.38, 2.17, listOf("Sagrada Família"))
    repository.findPhotos("word0", 41.38, 2.17, listOf("Sagrada Família"))

    // The latest one is remembered; the oldest was dropped and is asked for again.
    assertEquals(before + 1, requests.size)
  }
}
