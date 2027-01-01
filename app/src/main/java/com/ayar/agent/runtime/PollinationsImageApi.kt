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

    data class ImageModel(val id: String, val name: String, val description: String = "")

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

    /** The model endpoint is public; free=true excludes every model with a non-zero price. */
    fun fetchFreeImageModels(): ModelsResult {
        val response = request("$apiBase/image/models?free=true")
        if (response.status !in 200..299) return ModelsResult.Failed(response.status)
        val models = parseImageModels(response.text)
        return if (models.isEmpty()) ModelsResult.Failed(response.status) else ModelsResult.Ready(models)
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
                val name = o.optString("name").ifBlank { o.optString("title") }.ifBlank { id }
                if (!unique.containsKey(id)) unique[id] = ImageModel(id, name, o.optString("description"))
            }
            unique.values.toList()
        }.getOrDefault(emptyList())

        fun urlAllowed(url: String): Boolean = runCatching {
            val u = URL(url)
            u.protocol.equals("https", true) && u.host.lowercase() in ALLOWED_HOSTS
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
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.instanceFollowRedirects = true
        c.requestMethod = method
        c.setRequestProperty("Accept", accept)
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", contentType ?: "application/json")
        }
        return try {
            if (body != null) c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = c.responseCode
            if (!urlAllowed(c.url.toString())) return Response(0, "", ByteArray(0), "")
            val stream = if (status in 200..299) c.inputStream else c.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            val mime = c.contentType.orEmpty()
            val text = if (accept == "application/json" || status !in 200..299) String(bytes, Charsets.UTF_8) else ""
            Response(status, text, bytes, mime)
        } catch (_: Exception) {
            Response(0, "", ByteArray(0), "")
        } finally {
            c.disconnect()
        }
    }
}
