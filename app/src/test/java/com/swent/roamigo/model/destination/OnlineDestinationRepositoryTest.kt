// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
package com.swent.roamigo.model.destination

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnlineDestinationRepositoryTest {
  @Test
  fun commonsAcceptsShareAlikePhotoWithAttribution() = runTest {
    val hosts = mutableListOf<String>()
    val client =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
              hosts += chain.request().url.host
              val json =
                  when (chain.request().url.host) {
                    "query.wikidata.org" ->
                        """{"results":{"bindings":[{"image":{"value":"https://commons.wikimedia.org/wiki/Special:FilePath/Paris.jpg"}}]}}"""
                    "commons.wikimedia.org" ->
                        """
                        {"query":{"pages":{"1":{"imageinfo":[{
                          "thumburl":"https://upload.wikimedia.org/paris-small.jpg",
                          "descriptionurl":"https://commons.wikimedia.org/wiki/File:Paris.jpg",
                          "extmetadata":{
                            "LicenseShortName":{"value":"CC BY-SA 2.0"},
                            "LicenseUrl":{"value":"https://creativecommons.org/licenses/by-sa/2.0/"},
                            "Artist":{"value":"<a href='https://example.org'>Photographer &amp; Co</a>"},
                            "ObjectName":{"value":"Paris skyline"},
                            "Credit":{"value":"© Photographer"}
                          }
                        }]}}}}
                        """
                            .trimIndent()
                    else -> error("Unexpected API request")
                  }
              Response.Builder()
                  .request(chain.request())
                  .protocol(Protocol.HTTP_1_1)
                  .code(200)
                  .message("OK")
                  .body(json.toResponseBody("application/json".toMediaType()))
                  .build()
            }
            .build()
    val repository = OnlineDestinationRepository(geonamesUsername = "test-user", client = client)

    val photo =
        repository.findPhoto(
            destinationFixture("geonames:2988507", "Paris", "France", "FR", 2988507)
        )

    assertEquals(listOf("query.wikidata.org", "commons.wikimedia.org"), hosts)
    assertEquals("CC BY-SA 2.0", photo?.license)
    assertEquals("Photographer & Co", photo?.creator)
    assertEquals("Paris skyline", photo?.title)
    assertEquals("© Photographer", photo?.credit)
  }

  @Test
  fun openverseAcceptsShareAlikePhoto() = runTest {
    val client =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
              val json =
                  when (chain.request().url.host) {
                    "query.wikidata.org" -> """{"results":{"bindings":[]}}"""
                    "api.openverse.org" -> {
                      assertEquals(
                          "cc0,pdm,by,by-sa",
                          chain.request().url.queryParameter("license"),
                      )
                      """
                      {"results":[{"url":"https://images.example.org/paris.jpg",
                      "foreign_landing_url":"https://example.org/photo", "title":"Paris",
                      "creator":"Photographer", "license":"by-sa", "license_version":"4.0",
                      "license_url":"https://creativecommons.org/licenses/by-sa/4.0/"}]}
                      """
                          .trimIndent()
                    }
                    else -> error("Unexpected API request")
                  }
              Response.Builder()
                  .request(chain.request())
                  .protocol(Protocol.HTTP_1_1)
                  .code(200)
                  .message("OK")
                  .body(json.toResponseBody("application/json".toMediaType()))
                  .build()
            }
            .build()
    val repository = OnlineDestinationRepository(geonamesUsername = "test-user", client = client)

    val photo =
        repository.findPhoto(
            destinationFixture("geonames:2988507", "Paris", "France", "FR", 2988507)
        )

    assertEquals("CC BY-SA 4.0", photo?.license)
    assertEquals("Paris", photo?.title)
  }

  @Test
  fun openverseUsesDirectImageInsteadOfThumbnailProxy() = runTest {
    val client =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
              val json =
                  when (chain.request().url.host) {
                    "query.wikidata.org" -> """{"results":{"bindings":[]}}"""
                    "api.openverse.org" ->
                        """
                        {"results":[{
                          "url":"https://images.example.org/lisbon.jpg",
                          "thumbnail":"https://api.openverse.org/v1/images/example/thumb/",
                          "foreign_landing_url":"https://example.org/photo",
                          "creator":"Photographer",
                          "license":"by",
                          "license_url":"https://creativecommons.org/licenses/by/4.0/"
                        }]}
                        """
                            .trimIndent()
                    else -> error("Unexpected API request")
                  }
              Response.Builder()
                  .request(chain.request())
                  .protocol(Protocol.HTTP_1_1)
                  .code(200)
                  .message("OK")
                  .body(json.toResponseBody("application/json".toMediaType()))
                  .build()
            }
            .build()
    val repository = OnlineDestinationRepository(geonamesUsername = "test-user", client = client)

    val photo =
        repository.findPhoto(
            destinationFixture("geonames:2267057", "Lisbon", "Portugal", "PT", 2267057)
        )

    assertEquals("https://images.example.org/lisbon.jpg", photo?.imageUrl)
    assertEquals("https://example.org/photo", photo?.sourceUrl)
    assertEquals("Photographer", photo?.creator)
  }

  @Test
  fun searchPutsTheExactNameFirstAndThenTheBiggestCities() = runTest {
    val client = jsonClient { _ ->
      """
      {"geonames":[
      {"geonameId":1,"name":"Warsaw","countryName":"United States","countryCode":"US",
      "lat":"41.2","lng":"-85.8","population":15000},
      {"geonameId":2,"name":"Warsaw Village","countryName":"Poland","countryCode":"PL",
      "lat":"52.0","lng":"21.0","population":10},
      {"geonameId":3,"name":"Warsaw","countryName":"Poland","countryCode":"PL",
      "lat":"52.23","lng":"21.01","population":1702139},
      {"geonameId":4,"name":"Warszawa Bis","countryName":"Poland","countryCode":"PL",
      "lat":"52.2","lng":"21.0","population":900000}]}
      """
          .trimIndent()
    }

    val result = OnlineDestinationRepository("test-user", client).searchDestinations("warsaw")

    // Exact name by size, then names starting with it, then the rest in GeoNames' order.
    assertEquals(listOf(3, 1, 2, 4), result.map { it.geonameId })
  }

  @Test
  fun searchDoesNotLiftBigUnrelatedCitiesAboveCloserOnes() = runTest {
    val client = jsonClient { _ ->
      """
      {"geonames":[
      {"geonameId":1,"name":"Paris","countryName":"France","countryCode":"FR",
      "lat":"48.85","lng":"2.35","population":2138551},
      {"geonameId":2,"name":"Kingston","countryName":"Jamaica","countryCode":"JM",
      "lat":"18.0","lng":"-76.8","population":580000},
      {"geonameId":3,"name":"Warsaw","countryName":"Poland","countryCode":"PL",
      "lat":"52.23","lng":"21.01","population":1702139},
      {"geonameId":4,"name":"Paris 14 Observatoire","countryName":"France","countryCode":"FR",
      "lat":"48.83","lng":"2.33","population":136000}]}
      """
          .trimIndent()
    }

    val result = OnlineDestinationRepository("test-user", client).searchDestinations("paris")

    assertEquals(listOf(1, 4, 2, 3), result.map { it.geonameId })
  }

  @Test
  fun searchIgnoresAccentsWhenLookingForTheExactName() = runTest {
    val client = jsonClient { _ ->
      """
      {"geonames":[
      {"geonameId":1,"name":"Zurich Hill","countryName":"X","countryCode":"XX",
      "lat":"1","lng":"1","population":5000000},
      {"geonameId":2,"name":"Zürich","countryName":"Switzerland","countryCode":"CH",
      "lat":"47.37","lng":"8.54","population":400000}]}
      """
          .trimIndent()
    }

    val result = OnlineDestinationRepository("test-user", client).searchDestinations("Zurich")

    assertEquals(listOf(2, 1), result.map { it.geonameId })
  }

  @Test
  fun citySearchMakesOneRequestWithCityFilter() = runTest {
    val requests = mutableListOf<HttpUrl>()
    val client =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
              requests += chain.request().url
              Response.Builder()
                  .request(chain.request())
                  .protocol(Protocol.HTTP_1_1)
                  .code(200)
                  .message("OK")
                  .body(
                      """
                      {"geonames":[{"geonameId":2988507,"name":"Paris",
                      "countryName":"France","countryCode":"FR","lat":"48.85","lng":"2.35"}]}
                      """
                          .trimIndent()
                          .toResponseBody("application/json".toMediaType())
                  )
                  .build()
            }
            .build()
    val repository = OnlineDestinationRepository(geonamesUsername = "test-user", client = client)

    val destinations = repository.searchDestinations("  Paris  ")

    assertEquals(1, requests.size)
    val url = requests.single()
    assertEquals("https", url.scheme)
    assertEquals("secure.geonames.org", url.host)
    assertEquals("P", url.queryParameter("featureClass"))
    assertNull(url.queryParameter("featureCode"))
    assertEquals("Paris", url.queryParameter("q"))
    assertEquals(DestinationKind.CITY, destinations.single().kind)
    assertEquals("geonames:2988507", destinations.single().stableId)
    assertEquals("Paris", destinations.single().name)
    assertEquals("France", destinations.single().countryName)
    assertEquals("FR", destinations.single().countryCode)
    assertEquals(48.85, destinations.single().latitude, 0.0)
    assertEquals(2.35, destinations.single().longitude, 0.0)
    assertEquals(2988507, destinations.single().geonameId)
  }

  @Test
  fun missingUsernameFailsAndShortQueryDoesNotCallTheProvider() = runTest {
    val repository = OnlineDestinationRepository(geonamesUsername = "")
    try {
      repository.searchDestinations("Paris")
      fail("Expected missing GeoNames username to be rejected")
    } catch (_: DestinationConfigurationException) {
      // Expected configuration failure.
    }

    val requests = mutableListOf<HttpUrl>()
    val client =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
              requests += chain.request().url
              error("A query shorter than two characters must not reach GeoNames")
            }
            .build()
    assertEquals(
        emptyList<Destination>(),
        OnlineDestinationRepository("test-user", client).searchDestinations(" P "),
    )
    assertEquals(emptyList<HttpUrl>(), requests)
  }

  @Test
  fun citySearchRejectsBadRowsAndDeduplicatesByStableId() = runTest {
    val client = jsonClient { _ ->
      """
      {"geonames":[null,{"geonameId":0,"name":"Nowhere"},
      {"geonameId":1,"name":" "},
      {"geonameId":3,"name":"Missing"}, {"geonameId":4,"name":"Broken","lat":"bad","lng":"3"},
      {"geonameId":5,"name":"Out of range","lat":"91","lng":"3"},
      {"geonameId":2,"name":"Valid","lat":"48","lng":"2"},{"geonameId":2,"name":"Duplicate","lat":"48","lng":"2"}]}
      """
          .trimIndent()
    }

    val result = OnlineDestinationRepository("test-user", client).searchDestinations("Va")

    assertEquals(listOf("Valid"), result.map { it.name })
  }

  @Test
  fun citySearchReturnsEmptyForResponseWithoutResults() = runTest {
    val result =
        OnlineDestinationRepository("test-user", jsonClient { "{}" }).searchDestinations("Paris")

    assertTrue(result.isEmpty())
  }

  @Test
  fun citySearchReportsGeoNamesProviderErrors() = runTest {
    val client = jsonClient { """{"status":{"message":"daily limit exceeded"}}""" }

    val error =
        try {
          OnlineDestinationRepository("test-user", client).searchDestinations("Paris")
          fail("Expected GeoNames provider error")
          return@runTest
        } catch (expected: IOException) {
          expected
        }

    assertEquals("daily limit exceeded", error.message)
  }

  @Test
  fun photoLookupFallsBackToOpenverseWhenCommonsLicenseIsUnsupported() = runTest {
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" ->
            """{"results":{"bindings":[{"image":{"value":"https://commons.wikimedia.org/wiki/Special:FilePath/City.jpg"}}]}}"""
        "commons.wikimedia.org" ->
            """{"query":{"pages":{"1":{"imageinfo":[{"thumburl":"https://img.test/city.jpg","descriptionurl":"https://commons.wikimedia.org/wiki/File:City.jpg","extmetadata":{"LicenseShortName":{"value":"All rights reserved"}}}]}}}}"""
        "api.openverse.org" ->
            """{"results":[{"url":"https://img.test/openverse.jpg","foreign_landing_url":"https://openverse.test/photo","license":"cc0","license_url":"https://creativecommons.org/publicdomain/zero/1.0/"}]}"""
        else -> error("Unexpected API request")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))

    assertEquals("https://img.test/openverse.jpg", photo?.imageUrl)
    assertEquals("CC0", photo?.license)
  }

  @Test
  fun commonsRequiresAttributionForCreativeCommonsByPhotos() = runTest {
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" ->
            """{"results":{"bindings":[{"image":{"value":"https://commons.wikimedia.org/wiki/Special:FilePath/City.jpg"}}]}}"""
        "commons.wikimedia.org" ->
            """{"query":{"pages":{"1":{"imageinfo":[{"url":"https://img.test/uncredited.jpg","descriptionurl":"https://commons.wikimedia.org/wiki/File:City.jpg","extmetadata":{"LicenseShortName":{"value":"CC BY 4.0"}}}]}}}}"""
        "api.openverse.org" ->
            """{"results":[{"url":"https://img.test/credited.jpg","foreign_landing_url":"https://openverse.test/photo","creator":"Photographer","license":"by","license_url":"https://creativecommons.org/licenses/by/4.0/"}]}"""
        else -> error("Unexpected API request")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))

    assertEquals("https://img.test/credited.jpg", photo?.imageUrl)
    assertEquals("Photographer", photo?.creator)
  }

  @Test
  fun openverseSkipsUncreditedByImagesAndUsesEligiblePublicDomainPhoto() = runTest {
    val client = jsonClient { request ->
      if (request.url.host == "query.wikidata.org") {
        """{"results":{"bindings":[]}}"""
      } else {
        """{"results":[
          {"url":"https://img.test/uncredited.jpg","foreign_landing_url":"https://openverse.test/uncredited","license":"by","license_url":"https://creativecommons.org/licenses/by/4.0/"},
          {"url":"https://img.test/public.jpg","foreign_landing_url":"https://openverse.test/public","license":"pdm","license_url":"https://creativecommons.org/publicdomain/mark/1.0/"}
        ]}"""
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))

    assertEquals("https://img.test/public.jpg", photo?.imageUrl)
    assertEquals("Public domain", photo?.license)
    assertNull(photo?.creator)
  }

  @Test
  fun commonsHttpFailureFallsBackToOpenverse() = runTest {
    val client =
        jsonClient(
            responseCode = { host -> if (host == "query.wikidata.org") 503 else 200 },
            body = { request ->
              if (request.url.host == "query.wikidata.org") "{}"
              else
                  """{"results":[{"url":"https://img.test/fallback.jpg","foreign_landing_url":"https://openverse.test/photo","license":"cc0","license_url":"https://creativecommons.org/publicdomain/zero/1.0/"}]}"""
            },
        )

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))

    assertEquals("https://img.test/fallback.jpg", photo?.imageUrl)
  }

  @Test
  fun photoLookupReturnsNullWhenNetworkConnectionsFail() = runTest {
    val hosts = mutableListOf<String>()
    val client =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
              hosts += chain.request().url.host
              throw IOException("offline")
            }
            .build()

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))

    assertNull(photo)
    // A failed article lookup ends the Wikipedia step, so Openverse follows at once.
    assertEquals(
        listOf("query.wikidata.org", "en.wikipedia.org", "api.openverse.org"),
        hosts,
    )
  }

  @Test
  fun cancellingPhotoLookupCancelsThePendingRequest() = runTest {
    val requestStarted = CountDownLatch(1)
    val releaseResponse = CountDownLatch(1)
    val client =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
              requestStarted.countDown()
              check(releaseResponse.await(5, TimeUnit.SECONDS))
              Response.Builder()
                  .request(chain.request())
                  .protocol(Protocol.HTTP_1_1)
                  .code(200)
                  .message("OK")
                  .body("{}".toResponseBody("application/json".toMediaType()))
                  .build()
            }
            .build()
    val lookup =
        async(start = CoroutineStart.UNDISPATCHED) {
          OnlineDestinationRepository("test-user", client)
              .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))
        }

    try {
      assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
    } finally {
      lookup.cancel()
      releaseResponse.countDown()
      client.dispatcher.executorService.shutdown()
    }
    lookup.join()

    assertTrue(lookup.isCancelled)
  }

  @Test
  fun commonsUsesOriginalAndMetadataFallbacksForPublicDomainPhoto() = runTest {
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" ->
            """{"results":{"bindings":[{"image":{"value":"https://commons.wikimedia.org/wiki/Special:FilePath/City%20view.jpg"}}]}}"""
        "commons.wikimedia.org" ->
            """{"query":{"pages":{"1":{"imageinfo":[{"url":"https://img.test/original.jpg","descriptionurl":"https://commons.wikimedia.org/wiki/File:City.jpg","extmetadata":{"LicenseShortName":{"value":"Public domain"},"Credit":{"value":"Archive"}}}]}}}}"""
        else -> error("Unexpected API request")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))

    assertNotNull(photo)
    assertEquals("https://img.test/original.jpg", photo?.imageUrl)
    assertEquals("City view", photo?.title)
    assertEquals("Archive", photo?.credit)
    assertNull(photo?.licenseUrl)
  }

  @Test
  fun photoLookupReturnsNullWhenProvidersFail() = runTest {
    val client = jsonClient { request ->
      if (request.url.host == "query.wikidata.org") "{}" else "not-json"
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))

    assertNull(photo)
  }

  @Test
  fun photoLookupReturnsNullWhenOpenverseHasNoResults() = runTest {
    val client = jsonClient { request ->
      if (request.url.host == "query.wikidata.org") "{}" else """{"results":[]}"""
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))

    assertNull(photo)
  }

  @Test
  fun commonsMissingMetadataFallsBackToEligibleOpenverseImage() = runTest {
    val commonsResponses =
        listOf(
            "{}",
            """{"query":{"pages":{}}}""",
            """{"query":{"pages":{"1":{}}}}""",
            """{"query":{"pages":{"1":{"imageinfo":[{}]}}}}""",
            """{"query":{"pages":{"1":{"imageinfo":[{"extmetadata":{}}]}}}}""",
        )

    commonsResponses.forEach { commonsResponse ->
      val client = jsonClient { request ->
        when (request.url.host) {
          "query.wikidata.org" ->
              """{"results":{"bindings":[{"image":{"value":"https://commons.wikimedia.org/wiki/Special:FilePath/City.jpg"}}]}}"""
          "commons.wikimedia.org" -> commonsResponse
          else ->
              """{"results":[{"url":"https://img.test/fallback.jpg","foreign_landing_url":"https://openverse.test/photo","creator":"Photographer","license":"by","license_url":"https://creativecommons.org/licenses/by/4.0/"}]}"""
        }
      }

      val photo =
          OnlineDestinationRepository("test-user", client)
              .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))

      assertEquals("https://img.test/fallback.jpg", photo?.imageUrl)
    }
  }

  @Test
  fun commonsRejectsMissingImageLinksAndUsesAttributionBeforeCredit() = runTest {
    val incompleteResponses =
        listOf(
            """{"query":{"pages":{"1":{"imageinfo":[{"extmetadata":{"LicenseShortName":{"value":"CC0"}}}]}}}}""",
            """{"query":{"pages":{"1":{"imageinfo":[{"url":"https://img.test/city.jpg","extmetadata":{"LicenseShortName":{"value":"CC0"}}}]}}}}""",
        )
    incompleteResponses.forEach { commonsResponse ->
      val client = jsonClient { request ->
        if (request.url.host == "query.wikidata.org") wikidataImageResponse()
        else if (request.url.host == "commons.wikimedia.org") commonsResponse
        else """{"results":[]}"""
      }
      assertNull(
          OnlineDestinationRepository("test-user", client)
              .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))
      )
    }

    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> wikidataImageResponse()
        "commons.wikimedia.org" ->
            """{"query":{"pages":{"1":{"imageinfo":[{"thumburl":"https://img.test/city.jpg","descriptionurl":"https://commons.test/file","extmetadata":{"LicenseShortName":{"value":"CC0"},"Attribution":{"value":"Preferred"},"Credit":{"value":"Fallback"}}}]}}}}"""
        else -> error("Unexpected API request")
      }
    }
    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))
    assertEquals("Preferred", photo?.credit)
  }

  @Test
  fun openverseSkipsMalformedAndUnlicensedRowsThenUsesImageAndSourceFallbacks() = runTest {
    val client = jsonClient { request ->
      if (request.url.host == "query.wikidata.org") {
        """{"results":{"bindings":[]}}"""
      } else {
        """{"results":[null,{"url":"https://img.test/rejected.jpg","license":"copyright"},{"thumbnail":"https://img.test/thumb.jpg","foreign_landing_url":"https://openverse.test/photo","license":"cc0","license_url":"https://creativecommons.org/publicdomain/zero/1.0/"},{"url":"https://img.test/usable.jpg","license":"pdm","license_url":"https://creativecommons.org/publicdomain/mark/1.0/"}]}"""
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))

    assertEquals("https://img.test/thumb.jpg", photo?.imageUrl)
    assertEquals("https://openverse.test/photo", photo?.sourceUrl)
    assertEquals("CC0", photo?.license)

    val sourceFallbackClient = jsonClient { request ->
      if (request.url.host == "query.wikidata.org") """{"results":{"bindings":[]}}"""
      else
          """{"results":[{"url":"https://img.test/direct.jpg","license":"pdm","license_url":"https://creativecommons.org/publicdomain/mark/1.0/"}]}"""
    }
    val sourceFallback =
        OnlineDestinationRepository("test-user", sourceFallbackClient)
            .findPhoto(destinationFixture("geonames:1", "City", "Country", "CC", 1))
    assertEquals("https://img.test/direct.jpg", sourceFallback?.sourceUrl)
  }

  private fun wikipediaPage(
      type: String = "standard",
      lat: Double = 10.1,
      lon: Double = 20.1,
      image: String = "https://upload.wikimedia.org/wikipedia/commons/a/af/Old_Town.jpg",
  ) =
      """{"type":"$type","coordinates":{"lat":$lat,"lon":$lon},"originalimage":{"source":"$image"}}"""

  private val commonsInfo =
      """{"query":{"pages":{"1":{"imageinfo":[{"thumburl":"https://img.test/thumb.jpg","descriptionurl":"https://commons.wikimedia.org/wiki/File:Old_Town.jpg","extmetadata":{"LicenseShortName":{"value":"CC0"}}}]}}}}"""

  @Test
  fun photoComesFromTheWikipediaArticleWhenWikidataHasNoImage() = runTest {
    val requested = mutableListOf<String>()
    val client = jsonClient { request ->
      requested += request.url.host + request.url.encodedPath
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" -> wikipediaPage()
        "commons.wikimedia.org" -> commonsInfo
        else -> error("Openverse must not be asked when Wikipedia has the photo")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Old Town", "Country", "CC", 1))

    assertEquals("https://img.test/thumb.jpg", photo?.imageUrl)
    assertEquals("CC0", photo?.license)
    assertTrue("en.wikipedia.org/api/rest_v1/page/summary/Old_Town" in requested)
  }

  @Test
  fun anAmbiguousTitleIsSkippedForTheOneWithCountry() = runTest {
    val titles = mutableListOf<String>()
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" -> {
          titles += request.url.pathSegments.last()
          if (titles.size == 1) """{"type":"disambiguation"}""" else wikipediaPage()
        }
        "commons.wikimedia.org" -> commonsInfo
        else -> error("Unexpected API request")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Sion", "Switzerland", "CH", 1))

    assertEquals(listOf("Sion", "Sion,_Switzerland"), titles)
    assertEquals("https://img.test/thumb.jpg", photo?.imageUrl)
  }

  @Test
  fun anArticleAboutAPlaceFarAwayIsNotUsed() = runTest {
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" -> wikipediaPage(lat = 45.0, lon = 3.0)
        "api.openverse.org" -> """{"results":[]}"""
        else -> error("Commons must not be asked for a photo of the wrong place")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Paris", "United States", "US", 1))

    assertNull(photo)
  }

  @Test
  fun aWikipediaImageThatIsNotOnCommonsIsNotUsed() = runTest {
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" ->
            wikipediaPage(image = "https://upload.wikimedia.org/wikipedia/en/a/ab/Logo.png")
        "api.openverse.org" -> """{"results":[]}"""
        else -> error("Commons must not be asked for a file it does not host")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Old Town", "Country", "CC", 1))

    assertNull(photo)
  }

  @Test
  fun aResizedWikipediaLinkGivesTheNameOfTheOriginalFile() = runTest {
    val files = mutableListOf<String>()
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" ->
            wikipediaPage(
                image =
                    "https://thumb.wikimedia.org/wikipedia/commons/thumb/a/af/Altstadt_Z%C3%BCrich.jpg/3840px-Altstadt_Z%C3%BCrich.jpg?utm_source=x"
            )
        "commons.wikimedia.org" -> {
          files += request.url.queryParameter("titles").orEmpty()
          commonsInfo
        }
        else -> error("Unexpected API request")
      }
    }

    OnlineDestinationRepository("test-user", client)
        .findPhoto(destinationFixture("geonames:1", "Zürich", "Switzerland", "CH", 1))

    assertEquals(listOf("File:Altstadt_Zürich.jpg"), files)
  }

  @Test
  fun aWikipediaArticleWithOnlyAThumbnailStillGivesAPhoto() = runTest {
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" ->
            """{"type":"standard","coordinates":{"lat":10.1,"lon":20.1},"thumbnail":{"source":"https://upload.wikimedia.org/wikipedia/commons/a/af/Old_Town.jpg"}}"""
        "commons.wikimedia.org" -> commonsInfo
        else -> error("Unexpected API request")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Old Town", "Country", "CC", 1))

    assertEquals("https://img.test/thumb.jpg", photo?.imageUrl)
  }

  @Test
  fun aWikipediaArticleWithoutAnImageIsNotUsed() = runTest {
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" -> """{"type":"standard","coordinates":{"lat":10.1,"lon":20.1}}"""
        "api.openverse.org" -> """{"results":[]}"""
        else -> error("Commons must not be asked when the article has no image")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Old Town", "Country", "CC", 1))

    assertNull(photo)
  }

  @Test
  fun aWikipediaArticleWithoutCoordinatesIsNotUsed() = runTest {
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" ->
            """{"type":"standard","originalimage":{"source":"https://upload.wikimedia.org/wikipedia/commons/a/af/Old_Town.jpg"}}"""
        "api.openverse.org" -> """{"results":[]}"""
        else -> error("Commons must not be asked for an article that cannot be placed")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Old Town", "Country", "CC", 1))

    assertNull(photo)
  }

  @Test
  fun anArticleTooFarAwayInLongitudeOnlyIsNotUsed() = runTest {
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" -> wikipediaPage(lat = 10.1, lon = 40.0)
        "api.openverse.org" -> """{"results":[]}"""
        else -> error("Commons must not be asked for a photo of the wrong place")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Old Town", "Country", "CC", 1))

    assertNull(photo)
  }

  @Test
  fun theSecondTitleIsTriedWhenTheFirstArticlesImageHasNoUsableLicence() = runTest {
    var commonsCalls = 0
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" -> wikipediaPage()
        "commons.wikimedia.org" ->
            if (++commonsCalls == 1) """{"query":{"pages":{}}}""" else commonsInfo
        else -> error("Unexpected API request")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Sion", "Switzerland", "CH", 1))

    assertEquals(2, commonsCalls)
    assertEquals("https://img.test/thumb.jpg", photo?.imageUrl)
  }

  @Test
  fun openverseAnswerWithoutResultsGivesNoPhoto() = runTest {
    val client = jsonClient { request ->
      if (request.url.host == "api.openverse.org") "{}" else "{}"
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Old Town", "Country", "CC", 1))

    assertNull(photo)
  }

  private fun statusClient(
      onCall: (Call) -> Unit = {},
      answer: (okhttp3.Request) -> Pair<Int, String>,
  ): OkHttpClient =
      OkHttpClient.Builder()
          .addInterceptor { chain ->
            val request = chain.request()
            onCall(chain.call())
            val (code, body) = answer(request)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("status")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
          }
          .build()

  @Test
  fun photoProvidersUseTheirOwnTimeoutsAndKeepTheInjectedInterceptor() = runTest {
    val timeouts = mutableMapOf<String, Long>()
    val client =
        statusClient(
                onCall = { call ->
                  timeouts[call.request().url.host] =
                      TimeUnit.NANOSECONDS.toMillis(call.timeout().timeoutNanos())
                }
            ) { request ->
              when (request.url.host) {
                "query.wikidata.org" -> 200 to "{}"
                "en.wikipedia.org" -> 503 to "{}"
                "api.openverse.org" -> 200 to """{"results":[]}"""
                else -> error("Unexpected API request")
              }
            }
            .newBuilder()
            .callTimeout(7, TimeUnit.SECONDS)
            .build()

    OnlineDestinationRepository("test-user", client)
        .findPhoto(destinationFixture("geonames:1", "Sion", "Switzerland", "CH", 1))

    assertEquals(
        mapOf(
            "query.wikidata.org" to 7000L,
            "en.wikipedia.org" to 4000L,
            "api.openverse.org" to 4000L,
        ),
        timeouts,
    )
  }

  @Test
  fun aMissingArticleTitleMovesOnToTheTitleWithTheCountry() = runTest {
    val titles = mutableListOf<String>()
    val client = statusClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> 200 to "{}"
        "en.wikipedia.org" -> {
          titles += request.url.pathSegments.last()
          if (titles.size == 1) 404 to "{}" else 200 to wikipediaPage()
        }
        "commons.wikimedia.org" -> 200 to commonsInfo
        else -> error("Unexpected API request")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Sion", "Switzerland", "CH", 1))

    assertEquals(listOf("Sion", "Sion,_Switzerland"), titles)
    assertEquals("https://img.test/thumb.jpg", photo?.imageUrl)
  }

  @Test
  fun aServerFailureOnTheFirstTitleSkipsStraightToOpenverse() = runTest {
    val hosts = mutableListOf<String>()
    val titles = mutableListOf<String>()
    val client = statusClient { request ->
      hosts += request.url.host
      when (request.url.host) {
        "query.wikidata.org" -> 200 to "{}"
        "en.wikipedia.org" -> {
          titles += request.url.pathSegments.last()
          503 to "{}"
        }
        "api.openverse.org" -> 200 to """{"results":[]}"""
        else -> error("Commons must not be asked after a failed article lookup")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Sion", "Switzerland", "CH", 1))

    assertNull(photo)
    assertEquals(listOf("Sion"), titles)
    assertTrue("api.openverse.org" in hosts)
  }

  @Test
  fun anArticleWithMalformedCoordinatesIsNotUsed() = runTest {
    val client = jsonClient { request ->
      when (request.url.host) {
        "query.wikidata.org" -> "{}"
        "en.wikipedia.org" ->
            """{"type":"standard","coordinates":{"lat":"n/a"},"originalimage":{"source":"https://upload.wikimedia.org/wikipedia/commons/a/af/Old_Town.jpg"}}"""
        "api.openverse.org" -> """{"results":[]}"""
        else -> error("Commons must not be asked for an article that cannot be placed")
      }
    }

    val photo =
        OnlineDestinationRepository("test-user", client)
            .findPhoto(destinationFixture("geonames:1", "Old Town", "Country", "CC", 1))

    assertNull(photo)
  }

  private fun wikidataImageResponse() =
      """{"results":{"bindings":[{"image":{"value":"https://commons.wikimedia.org/wiki/Special:FilePath/City.jpg"}}]}}"""

  private fun jsonClient(
      responseCode: (String) -> Int = { 200 },
      body: (okhttp3.Request) -> String,
  ): OkHttpClient =
      OkHttpClient.Builder()
          .addInterceptor { chain ->
            val request = chain.request()
            val json = body(request)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(responseCode(request.url.host))
                .message("OK")
                .body(json.toResponseBody("application/json".toMediaType()))
                .build()
          }
          .build()
}
