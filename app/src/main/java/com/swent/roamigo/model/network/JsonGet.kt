// AI assistance was used for implementation support.
package com.swent.roamigo.model.network

import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal const val ROAMIGO_USER_AGENT = "Roamigo/1.0 (https://github.com/Swent-Roamigo/Roamigo)"

/** Thrown when a server answers with an unsuccessful HTTP status; [code] is that status. */
internal class HttpStatusException(val code: Int) : IOException("HTTP $code")

/** Calls [onSuccessStatus] on the I/O dispatcher after a successful status, before body reading. */
internal suspend fun OkHttpClient.getJson(
    url: HttpUrl,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    onSuccessStatus: () -> Unit = {},
): JSONObject =
    withContext(ioDispatcher) {
      val request =
          Request.Builder().url(url).header("User-Agent", ROAMIGO_USER_AGENT).get().build()
      newCall(request).await().use { response ->
        if (!response.isSuccessful) throw HttpStatusException(response.code)
        onSuccessStatus()
        // OkHttp guarantees a body on responses delivered to Callback.onResponse.
        JSONObject(checkNotNull(response.body).string())
      }
    }
