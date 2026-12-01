// AI assistance was used for implementation support.
package com.swent.roamigo.model.network

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JsonGetTest {
  private val url = "https://example.test/json".toHttpUrl()

  @Test
  fun sendsGetWithUserAgentAndCallsBackBeforeReading() = runTest {
    var request: Request? = null
    var callbackCalled = false
    val body = RecordingBody("""{"countryCode":"CH"}""") { assertTrue(callbackCalled) }
    val json =
        client(body, onRequest = { request = it }).getJson(url) {
          assertFalse(body.read)
          callbackCalled = true
        }

    assertEquals("CH", json.getString("countryCode"))
    assertEquals(url, request?.url)
    assertEquals("GET", request?.method)
    assertEquals(
        "Roamigo/1.0 (https://github.com/Swent-Roamigo/Roamigo)",
        request?.header("User-Agent"),
    )
    assertTrue(body.closed)
  }

  @Test
  fun unsuccessfulStatusClosesBodyWithoutReadingOrCallingBack() = runTest {
    val body = RecordingBody("{}")
    val error = runCatching {
      client(body, code = 503).getJson(url) { error("Unexpected success callback") }
    }
        .exceptionOrNull()

    assertTrue(error is HttpStatusException)
    assertEquals(503, (error as HttpStatusException).code)
    assertFalse(body.read)
    assertTrue(body.closed)
  }

  @Test
  fun emptyAndMalformedJsonCloseTheBody() = runTest {
    for (content in listOf("", "{")) {
      val body = RecordingBody(content)
      val error = runCatching { client(body).getJson(url) }.exceptionOrNull()

      assertTrue(error is JSONException)
      assertTrue(body.closed)
    }
  }

  @Test
  fun readFailureClosesTheBody() = runTest {
    val failure = IOException("Read failed")
    val body = RecordingBody("") { throw failure }

    val error = runCatching { client(body).getJson(url) }.exceptionOrNull()

    assertTrue(error is IOException)
    assertEquals(failure.message, error?.message)
    assertTrue(body.closed)
  }

  @Test
  fun callbackFailureClosesBodyWithoutReading() = runTest {
    val failure = IllegalStateException("Callback failed")
    val body = RecordingBody("{}")

    val error = runCatching { client(body).getJson(url) { throw failure } }.exceptionOrNull()

    assertTrue(error is IllegalStateException)
    assertEquals(failure.message, error?.message)
    assertFalse(body.read)
    assertTrue(body.closed)
  }

  private fun client(
      body: ResponseBody,
      code: Int = 200,
      onRequest: (Request) -> Unit = {},
  ): OkHttpClient =
      OkHttpClient.Builder()
          .addInterceptor { chain ->
            val request = chain.request()
            onRequest(request)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Test response")
                .body(body)
                .build()
          }
          .build()

  private class RecordingBody(content: String, onRead: () -> Unit = {}) : ResponseBody() {
    var read = false
      private set

    var closed = false
      private set

    private val bufferedSource =
        object : ForwardingSource(Buffer().writeUtf8(content)) {
              override fun read(sink: Buffer, byteCount: Long): Long {
                read = true
                onRead()
                return super.read(sink, byteCount)
              }

              override fun close() {
                closed = true
                super.close()
              }
            }
            .buffer()

    override fun contentType() = null

    override fun contentLength() = -1L

    override fun source() = bufferedSource
  }
}
