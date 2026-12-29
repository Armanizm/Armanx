package com.ayar.agent.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Where and how to reach the server. Password may be the `opencode serve` password or a pairing token. */
data class ConnectionConfig(
    val host: String,
    val port: Int,
    val password: String,
    val username: String = "opencode",
    val directory: String? = null,
    /** 5.25: this is the remote server (https tunnel); failure falls back to the built-in server. */
    val remote: Boolean = false,
    /** 5.25: path prefix of a remote URL (usually empty; a tunnel serves at its root). */
    val pathPrefix: String = "",
) {
    fun baseUrl(): HttpUrl? {
        val t = host.trim()
        // 4.7: keep https:// when the user typed it; plain http only when no scheme was given
        val scheme = if (t.startsWith("https://", ignoreCase = true)) "https" else "http"
        val h = t.replace(Regex("^https?://", RegexOption.IGNORE_CASE), "").trimEnd('/')
        if (h.isEmpty() || port !in 1..65535) return null
        val prefix = pathPrefix.trim().trimEnd('/').let { if (it.isEmpty() || it.startsWith("/")) it else "/$it" }
        return "$scheme://$h:$port$prefix/".toHttpUrlOrNull()
    }

    /** 4.7: plain http to a host other than this phone (LAN / internet): still allowed, but the user is warned. */
    val cleartextRemote: Boolean get() {
        val u = baseUrl() ?: return false
        return !u.isHttps && u.host !in setOf("127.0.0.1", "localhost", "::1", "[::1]") && !u.host.startsWith("127.")
    }
}

/** Shared HTTP plumbing: base URL, Basic auth, JSON bodies, error mapping. */
class HttpCore(val config: ConnectionConfig, baseClient: OkHttpClient = defaultClient) {
    val base: HttpUrl = config.baseUrl() ?: throw ApiException(FailureKind.UNREACHABLE, "bad host/port")

    val client: OkHttpClient = baseClient.newBuilder()
        .addInterceptor { chain ->
            val b = chain.request().newBuilder()
            if (config.password.isNotEmpty()) b.header("Authorization", Credentials.basic(config.username, config.password, Charsets.UTF_8))
            chain.proceed(b.build())
        }
        .build()

    /** Long-lived client for SSE: no read timeout. */
    val streamClient: OkHttpClient = client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()

    fun url(path: String, query: Map<String, String?> = emptyMap()): HttpUrl {
        val b = base.newBuilder()
        path.trim('/').split('/').filter { it.isNotEmpty() }.forEach { b.addPathSegment(it) }
        query.forEach { (k, v) -> if (v != null) b.addQueryParameter(k, v) }
        return b.build()
    }

    data class Resp(val code: Int, val body: String, val contentType: String?) {
        val isJson: Boolean get() = contentType?.contains("json") == true || body.trimStart().let { it.startsWith("{") || it.startsWith("[") }
    }

    /** Raw call; never throws on HTTP status, only on network failure (mapped to UNREACHABLE). */
    suspend fun raw(method: String, url: HttpUrl, json: String? = null, accept: String = "application/json"): Resp =
        withContext(Dispatchers.IO) {
            val body = when {
                json != null -> json.toRequestBody(JSON)
                method == "POST" || method == "PATCH" || method == "PUT" -> "{}".toRequestBody(JSON)
                else -> null
            }
            val req = Request.Builder().url(url).method(method, body).header("Accept", accept).build()
            try {
                client.newCall(req).execute().use { r ->
                    Resp(r.code, r.body?.string() ?: "", r.header("Content-Type"))
                }
            } catch (e: IOException) {
                throw ApiException(FailureKind.UNREACHABLE, e.message, cause = e)
            }
        }

    /** Call that throws [ApiException] on non-2xx. */
    suspend fun call(method: String, path: String, json: String? = null, query: Map<String, String?> = emptyMap()): String {
        val r = raw(method, url(path, query), json)
        if (r.code !in 200..299) throw ErrorClassifier.fromHttp(r.code, r.body)
        return r.body
    }

    /** Like [call] but without a read timeout, for routes that answer only when the agent finishes (v1 command). */
    suspend fun callLong(method: String, path: String, json: String?, query: Map<String, String?> = emptyMap()): String =
        withContext(Dispatchers.IO) {
            val body = (json ?: "{}").toRequestBody(JSON)
            val req = Request.Builder().url(url(path, query)).method(method, body).header("Accept", "application/json").build()
            try {
                streamClient.newCall(req).execute().use { r ->
                    val text = r.body?.string() ?: ""
                    if (r.code !in 200..299) throw ErrorClassifier.fromHttp(r.code, text)
                    text
                }
            } catch (e: IOException) {
                throw ApiException(FailureKind.UNREACHABLE, e.message, cause = e)
            }
        }

    companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val defaultClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
