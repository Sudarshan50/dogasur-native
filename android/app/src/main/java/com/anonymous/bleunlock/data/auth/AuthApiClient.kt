package com.anonymous.bleunlock.data.auth

import com.anonymous.bleunlock.domain.interfaces.Logger
import com.anonymous.bleunlock.domain.models.AuthRejected
import com.anonymous.bleunlock.domain.models.AuthUnavailable
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * JSON calls to the Dogasur API. Request bodies are not written to the log,
 * because they contain passwords.
 */
class AuthApiClient(
    private val baseUrl: String,
    private val tokens: TokenStore,
    private val logger: Logger,
    private val clientVersion: String,
) {
    private val http = OkHttpClient.Builder()
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun requireToken(): String {
        val stored = tokens.read()
            ?: throw AuthRejected("That sign-in expired. Sign in again.", false, signedOut = true)
        return stored.token
    }

    suspend fun <T> authorized(method: String, path: String, body: JSONObject?, decode: suspend (JSONObject?) -> T): T {
        return send(method, path, body, decode, requireToken())
    }

    suspend fun <T> send(
        method: String,
        path: String,
        body: JSONObject?,
        decode: suspend (JSONObject?) -> T,
        token: String? = null,
    ): T {
        val builder = Request.Builder()
            .url("$baseUrl$path")
            .header("Accept", "application/json")
            .header("X-Dogasur-Version", clientVersion)
        if (token != null) {
            builder.header("Authorization", "Bearer $token")
        }
        if (body == null) {
            builder.method(method, if (method == "GET") null else "".toRequestBody(null))
        } else {
            builder.method(method, body.toString().toRequestBody("application/json".toMediaType()))
        }
        logger.cmd("$method $path")
        val text: String
        val status: Int
        try {
            http.newCall(builder.build()).execute().use { response ->
                status = response.code
                text = response.body?.string().orEmpty()
            }
        } catch (error: Exception) {
            logger.error("auth: $method $path ${if (error is java.net.SocketTimeoutException || error is java.io.InterruptedIOException) "timed out" else "unreachable"}")
            throw AuthUnavailable()
        }
        val parsed: JSONObject? = if (text.isEmpty()) {
            null
        } else {
            try {
                JSONObject(text)
            } catch (error: Exception) {
                logger.error("auth: $method $path $status was not JSON")
                throw AuthUnavailable()
            }
        }
        if (status !in 200..299) {
            val message = parsed?.optString("message")?.takeIf { it.isNotEmpty() } ?: "That did not finish. Try again."
            logger.warn("auth: $method $path $status")
            if (status >= 500) throw AuthUnavailable(message)
            val signedOut = status == 401 && token != null
            if (signedOut) tokens.clear()
            throw AuthRejected(message, parsed?.optBoolean("signupsOpen", false) ?: false, signedOut)
        }
        return decode(parsed)
    }
}
