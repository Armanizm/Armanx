package com.ayar.agent.api

import com.ayar.agent.api.Json.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Finds out which OpenCode generation is listening and returns a matching client.
 *  1. `GET /api/info` → JSON with `version` and `urls` ⇒ OpenCode 2.
 *  2. `GET /global/health` → JSON `{healthy, version}` ⇒ OpenCode 1.
 *  3. 401 on either ⇒ wrong/missing password. JSON from neither ⇒ not an OpenCode server (or unsupported version).
 * Content type matters: OpenCode 1 proxies unknown paths to its web app (HTML), so a 200 alone proves nothing.
 */
object Detector {
    suspend fun detect(config: ConnectionConfig, client: OkHttpClient = HttpCore.defaultClient): OpenCodeApi {
        val core = HttpCore(config, client)
        var unauthorized = false

        val r2 = core.raw("GET", core.url("api/info"))
        if (r2.code in 200..299 && r2.isJson) {
            val o = Json.obj(r2.body)
            if (o?.str("version") != null) return V2Client(core)
        }
        if (r2.code == 401 || r2.code == 403) unauthorized = true

        val r1 = core.raw("GET", core.url("global/health"))
        if (r1.code in 200..299 && r1.isJson && Json.obj(r1.body)?.has("healthy") == true) return V1Client(core)
        if (r1.code == 401 || r1.code == 403) unauthorized = true

        if (unauthorized) throw ApiException(FailureKind.UNAUTHORIZED, Json.errorMessage(r2.body) ?: Json.errorMessage(r1.body), 401)
        // Something answers, but it speaks neither API: maybe a newer/older OpenCode with a different layout.
        val looksLikeOpencode = r2.body.contains("opencode", true) || r1.body.contains("opencode", true)
        throw ApiException(if (looksLikeOpencode) FailureKind.VERSION_MISMATCH else FailureKind.NOT_OPENCODE, null, r2.code)
    }

    data class PairLink(val host: String, val port: Int, val code: String, val url: HttpUrl)

    /** Parses `http://127.0.0.1:4096/auth/connect/<code>` (also without scheme). */
    fun parsePairLink(text: String): PairLink? {
        val t = text.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it" }
        val url = t.toHttpUrlOrNull() ?: return null
        val seg = url.pathSegments
        val i = seg.indexOf("connect")
        if (i < 1 || seg[i - 1] != "auth" || i + 1 >= seg.size || seg[i + 1].isBlank()) return null
        return PairLink(url.host, url.port, seg[i + 1], url)
    }

    /**
     * Redeems a pairing code. Per the API reference, requests that accept JSON get `{token}` to use as the password;
     * browsers get a cookie + redirect. We ask for JSON and, as a fallback, keep any session cookie the server sets.
     * Returns the token (or cookie value) to store as the password.
     */
    suspend fun redeemPair(link: PairLink, client: OkHttpClient = HttpCore.defaultClient): String = withContext(Dispatchers.IO) {
        val jar = MemoryCookieJar()
        val c = client.newBuilder().cookieJar(jar).followRedirects(false).build()
        val req = Request.Builder().url(link.url).header("Accept", "application/json").get().build()
        try {
            c.newCall(req).execute().use { r ->
                val body = r.body?.string() ?: ""
                if (r.code in 200..299) {
                    Json.obj(body)?.str("token")?.let { return@withContext it }
                }
                if (r.code in 300..399 || r.code in 200..299) {
                    jar.all().firstOrNull()?.let { return@withContext it.value }
                }
                throw ErrorClassifier.fromHttp(r.code, body).let {
                    if (it.kind == FailureKind.NOT_FOUND) ApiException(FailureKind.UNAUTHORIZED, it.serverMessage, r.code) else it
                }
            }
        } catch (e: IOException) {
            throw ApiException(FailureKind.UNREACHABLE, e.message, cause = e)
        }
    }

    private class MemoryCookieJar : CookieJar {
        private val store = ArrayList<Cookie>()
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { store.addAll(cookies) }
        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> = store.filter { it.matches(url) }
        @Synchronized fun all(): List<Cookie> = store.toList()
    }
}
