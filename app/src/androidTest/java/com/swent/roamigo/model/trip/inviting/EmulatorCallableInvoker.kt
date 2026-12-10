// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.inviting

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.functions.FirebaseFunctionsException
import com.swent.roamigo.EMULATOR_CALL_TIMEOUT
import com.swent.roamigo.FirebaseEmulators
import com.swent.roamigo.model.FUNCTIONS_REGION
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Calls the real Functions emulator as the user signed in to [auth], using the callable HTTP
 * protocol. It avoids the Firebase Functions SDK's Instance ID initialization, which requires
 * production-style Firebase configuration.
 *
 * A failed call throws the same [InvitationException] the app maps the SDK's error code to, so a
 * test sees what a screen would see.
 */
internal class EmulatorCallableInvoker(private val auth: FirebaseAuth) : CallableInvoker {

  override suspend fun call(name: String, arguments: Map<String, String>): Any? =
      withContext(Dispatchers.IO) {
        val user = requireNotNull(auth.currentUser)
        val token =
            requireNotNull(
                withTimeout(EMULATOR_CALL_TIMEOUT) { user.getIdToken(true).await() }.token
            )
        val endpoint =
            "http://${FirebaseEmulators.HOST}:${FirebaseEmulators.FUNCTIONS_PORT}" +
                "/${FirebaseEmulators.PROJECT_ID}/$FUNCTIONS_REGION/$name"
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
          connection.requestMethod = "POST"
          connection.instanceFollowRedirects = false
          connection.connectTimeout = 10_000
          connection.readTimeout = 10_000
          connection.doOutput = true
          connection.setRequestProperty("Content-Type", "application/json")
          connection.setRequestProperty("Authorization", "Bearer $token")
          val payload = JSONObject().put("data", JSONObject(arguments))
          connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

          val status = connection.responseCode
          val response =
              (if (status in 200..299) connection.inputStream else connection.errorStream)
                  ?.bufferedReader()
                  ?.use { it.readText() }
                  .orEmpty()
          // An empty or non-JSON answer (a missing function, a stopped emulator) must report its
          // HTTP status, not a parse error.
          val envelope = runCatching {
            JSONObject(response)
          }
              .getOrElse { JSONObject().put("httpStatus", status).put("body", response) }
          if (status !in 200..299) throw failure(name, envelope)
          check(envelope.has("result") && !envelope.has("error")) {
            "$name returned an invalid callable response: $response"
          }
          decodeJson(envelope.get("result"))
        } finally {
          connection.disconnect()
        }
      }

  /** The exception for a callable error envelope, such as `{"error":{"status":"NOT_FOUND"}}`. */
  private fun failure(name: String, envelope: JSONObject): Exception {
    val error = envelope.optJSONObject("error")
    val code =
        error?.optString("status")?.let { status ->
          FirebaseFunctionsException.Code.entries.firstOrNull { it.name == status }
        } ?: FirebaseFunctionsException.Code.UNKNOWN
    return invitationExceptionFor(code, IllegalStateException("$name failed: $envelope"))
  }

  private fun decodeJson(value: Any?): Any? =
      when (value) {
        null,
        JSONObject.NULL -> null
        is JSONObject ->
            value.keys().asSequence().associateWith { key -> decodeJson(value.get(key)) }
        is JSONArray -> List(value.length()) { index -> decodeJson(value.get(index)) }
        else -> value
      }
}
