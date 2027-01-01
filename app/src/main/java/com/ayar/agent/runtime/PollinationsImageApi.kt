package com.ayar.agent.runtime

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Pollinations image API. Uses BYOP device authorization so the user approves their own bounded balance.
 * Tokens are owned by Settings and must be stored encrypted; this class never logs credentials or response bodies.
 */
class PollinationsImageApi(
    private val authBase: String = AUTH_BASE,
    private val apiBase: String = API_BASE,
    private val timeoutMs: Int = 20_000,
) {
    data class DeviceCode(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val expiresInSeconds: Long,
        val intervalSeconds: Long,
    )

    data class ImageModel(
        val id: String,
        val name: String,
        val description: String = "",
        val source: String = "",
        val health: String = "",
        val supportsImageEndpoint: Boolean = true,
    )

    sealed class DeviceStart {
        data class Ready(val value: DeviceCode) : DeviceStart()
        data class Failed(val status: Int) : DeviceStart()
    }

    sealed class DevicePoll {
        data class Authorized(val token: String, val expiresInSeconds: Long) : DevicePoll()
        object Pending : DevicePoll()
        data class SlowDown(val intervalSeconds: Long = 10L) : DevicePoll()
        object Expired : DevicePoll()
        object Denied : DevicePoll()
        data class Failed(val status: Int) : DevicePoll()
    }

    sealed class ModelsResult {
        data class Ready(val models: List<ImageModel>) : ModelsResult()
        data class Failed(val status: Int) : ModelsResult()
    }

    sealed class GenerateResult {
        data class Ready(val bytes: ByteArray, val mimeType: String) : GenerateResult()
        data class Failed(val status: Int, val reason: String) : GenerateResult()
    }

    fun requestDeviceCode(): DeviceStart = requestDeviceCode(authBase)

    internal fun requestDeviceCode(base: String): DeviceStart {
        val response = request(
            "$base/api/device/code",
            method = "POST",
            body = "{}",
            contentType = "application/json",
        )
        if (response.status !in 200..299) return DeviceStart.Failed(response.status)
        return runCatching {
            val o = JSONObject(response.text)
            val code = o.optString("device_code").takeIf { it.isNotBlank() } ?: return DeviceStart.Failed(response.status)
            val user = o.optString("user_code").takeIf { it.isNotBlank() } ?: return DeviceStart.Failed(response.status)
            val uri = o.optString("verification_uri_complete").takeIf { it.isNotBlank() }
                ?: o.optString("verification_uri").takeIf { it.isNotBlank() }
                ?: return DeviceStart.Failed(response.status)
            DeviceStart.Ready(DeviceCode(code, user, uri, o.optLong("expires_in", 1800L), o.optLong("interval", 5L).coerceAtLeast(1L)))
        }.getOrElse { DeviceStart.Failed(response.status) }
    }

    fun pollDeviceToken(deviceCode: String): DevicePoll {
        if (deviceCode.isBlank()) return DevicePoll.Failed(400)
        val response = request(
            "$authBase/api/device/token",
            method = "POST",
            body = JSONObject().put("device_code", deviceCode).toString(),
            contentType = "application/json",
        )
        val body = runCatching { JSONObject(response.text) }.getOrNull()
        if (response.status in 200..299) {
            val token = body?.optString("access_token").orEmpty()
            return if (token.startsWith("sk_")) DevicePoll.Authorized(token, body?.optLong("expires_in", 604800L) ?: 604800L)
            else DevicePoll.Failed(response.status)
        }
        return when (body?.optString("error")) {
            "authorization_pending" -> DevicePoll.Pending
            "slow_down" -> DevicePoll.SlowDown()
            "expired_token", "device_code_expired" -> DevicePoll.Expired
            "access_denied" -> DevicePoll.Denied
            else -> DevicePoll.Failed(response.status)
        }
    }

    /** Public live catalogue. free=true means zero-price models eligible for Quest balance; reliability=all avoids hiding newly listed community models. */
    fun fetchFreeImageModels(): ModelsResult {
        val response = request("$apiBase/image/models?free=true&reliability=all")
        if (response.status !in 200..299) return ModelsResult.Failed(response.status)
        val models = parseImageModels(response.text)
        return if (models.isEmpty()) ModelsResult.Failed(response.status) else ModelsResult.Ready(models)
    }

    /**
     * Anonymous Classic route: no key/account/payment. Pollinations currently limits it to one image per 45s/IP,
     * scales within 768x768 and serves the Sana model with a visible wordmark.
     */
    fun generateClassic(prompt: String, width: Int = 768, height: Int = 768): GenerateResult {
        if (prompt.isBlank()) return GenerateResult.Failed(400, "invalid_request")
        val path = URLEncoder.encode(prompt.trim(), "UTF-8").replace("+", "%20")
        val w = width.coerceIn(256, 768)
        val h = height.coerceIn(256, 768)
        val response = request("https://image.pollinations.ai/prompt/$path?width=$w&height=$h", accept = "image/*")
        if (response.status !in 200..299) {
            return GenerateResult.Failed(response.status, if (response.status == 402) "free_limit" else "http_error")
        }
        val mime = response.mimeType.substringBefore(';').trim().lowercase()
        if (!mime.startsWith("image/") || response.bytes.isEmpty()) return GenerateResult.Failed(response.status, "invalid_image_response")
        return GenerateResult.Ready(response.bytes, mime)
    }

    /** Generates one image and accepts only image bytes from Pollinations-owned HTTPS hosts after redirects. */
    fun generate(token: String, prompt: String, model: String, width: Int = 1024, height: Int = 1024): GenerateResult {
        if (!token.startsWith("sk_") || prompt.isBlank() || model.isBlank()) return GenerateResult.Failed(400, "invalid_request")
        val path = URLEncoder.encode(prompt.trim(), "UTF-8").replace("+", "%20")
        val url = "$apiBase/image/$path?model=${URLEncoder.encode(model, "UTF-8")}&width=${width.coerceIn(256, 1536)}&height=${height.coerceIn(256, 1536)}"
        val response = request(url, token = token, accept = "image/*")
        if (response.status !in 200..299) return GenerateResult.Failed(response.status, "http_error")
        val mime = response.mimeType.substringBefore(';').trim().lowercase()
        if (!mime.startsWith("image/") || response.bytes.isEmpty()) return GenerateResult.Failed(response.status, "invalid_image_response")
        return GenerateResult.Ready(response.bytes, mime)
    }

    companion object {
        const val AUTH_BASE = "https://enter.pollinations.ai"
        const val API_BASE = "https://gen.pollinations.ai"
        private val ALLOWED_HOSTS = setOf("enter.pollinations.ai", "gen.pollinations.ai", "media.pollinations.ai", "image.pollinations.ai")
        private const val MAX_IMAGE_BYTES = 24 * 1024 * 1024
        private const val MAX_ERROR_BYTES = 64 * 1024

        fun parseImageModels(body: String): List<ImageModel> = runCatching {
            val trimmed = body.trim()
            val arr = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> JSONObject(trimmed).let { it.optJSONArray("data") ?: it.optJSONArray("models") ?: JSONArray() }
            }
            val unique = LinkedHashMap<String, ImageModel>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").ifBlank { o.optString("model") }.trim()
                if (id.isBlank() || o.optBoolean("paid_only", false)) continue
                val endpoints = o.optJSONArray("supported_endpoints")
                val supportsImage = endpoints == null || (0 until endpoints.length()).any { index ->
                    endpoints.optString(index).let { it == "/image/{prompt}" || it == "/image/*" || it == "/image" }
                }
                if (!supportsImage) continue
                val name = o.optString("name").ifBlank { o.optString("title") }.ifBlank { id }
                val source = o.optString("source").ifBlank {
                    if (id.startsWith("community/")) "community" else "official"
                }
                val health = o.optJSONObject("health")?.optString("status").orEmpty()
                if (!unique.containsKey(id)) unique[id] = ImageModel(
                    id = id,
                    name = name,
                    description = o.optString("description"),
                    source = source,
                    health = health,
                    supportsImageEndpoint = supportsImage,
                )
            }
            unique.values.toList()
        }.getOrDefault(emptyList())

        fun urlAllowed(url: String): Boolean = runCatching {
            val u = URL(url)
            u.protocol.equals("https", true) && u.userInfo == null && (u.port == -1 || u.port == 443) &&
                u.host.lowercase() in ALLOWED_HOSTS
        }.getOrDefault(false)
    }

    private data class Response(val status: Int, val text: String, val bytes: ByteArray, val mimeType: String)

    private fun request(
        url: String,
        method: String = "GET",
        body: String? = null,
        contentType: String? = null,
        token: String? = null,
        accept: String = "application/json",
    ): Response {
        var current = runCatching { URL(url) }.getOrNull() ?: return Response(0, "", ByteArray(0), "")
        var currentMethod = method
        var currentBody = body
        for (hop in 0..5) {
            if (!urlAllowed(current.toString())) return Response(0, "", ByteArray(0), "")
            val c = current.openConnection() as? HttpURLConnection ?: return Response(0, "", ByteArray(0), "")
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            c.requestMethod = currentMethod
            c.setRequestProperty("Accept", accept)
            token?.takeIf { current.host.equals(URL(url).host, ignoreCase = true) }
                ?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (currentBody != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", contentType ?: "application/json")
            }
            try {
                if (currentBody != null) c.outputStream.use { it.write(currentBody.toByteArray(Charsets.UTF_8)) }
                val status = c.responseCode
                if (status in 300..399) {
                    val location = c.getHeaderField("Location")
                    c.disconnect()
                    if (currentMethod != "GET" || location.isNullOrBlank() || hop == 5) return Response(status, "", ByteArray(0), "")
                    val next = runCatching { URL(current, location) }.getOrNull() ?: return Response(0, "", ByteArray(0), "")
                    if (!urlAllowed(next.toString())) return Response(0, "", ByteArray(0), "")
                    current = next
                    currentMethod = "GET"
                    currentBody = null
                    continue
                }
                val stream = if (status in 200..299) c.inputStream else c.errorStream
                val maxBytes = if (status in 200..299 && accept.startsWith("image/")) MAX_IMAGE_BYTES else MAX_ERROR_BYTES
                val bytes = stream?.use { readBounded(it, maxBytes) } ?: ByteArray(0)
                val mime = c.contentType.orEmpty()
                val text = if (accept == "application/json" || status !in 200..299) String(bytes, Charsets.UTF_8) else ""
                return Response(status, text, bytes, mime)
            } catch (_: Exception) {
                return Response(0, "", ByteArray(0), "")
            } finally {
                c.disconnect()
            }
        }
        return Response(0, "", ByteArray(0), "")
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > maxBytes) throw java.io.IOException("response_too_large")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

}
