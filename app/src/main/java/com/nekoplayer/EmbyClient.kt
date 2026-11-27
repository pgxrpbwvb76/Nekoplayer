package com.nekoplayer

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class EmbyAuthResult(
    val success: Boolean,
    val accessToken: String = "",
    val userId: String = "",
    val serverName: String = "",
    val message: String = ""
)

class EmbyClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun normalizeBaseUrl(rawUrl: String): String {
        var base = rawUrl.trim().removeSuffix("/")
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            base = "http://$base"
        }
        return base.removeSuffix("/web").removeSuffix("/emby").removeSuffix("/")
    }

    private fun authHeader(token: String? = null): String {
        val base = "MediaBrowser Client=\"NekoPlayer\", Device=\"Android\", DeviceId=\"nekoplayer_android\", Version=\"0.1.0\""
        return if (!token.isNullOrBlank()) "$base, Token=\"$token\"" else base
    }

    fun authenticateByName(
        rawServerUrl: String,
        username: String,
        password: String
    ): EmbyAuthResult {
        val base = normalizeBaseUrl(rawServerUrl)
        val payload = JSONObject().apply {
            put("Username", username.trim())
            put("Pw", password)
        }.toString().toRequestBody(jsonMediaType)

        val candidates = listOf(
            "$base/emby/Users/AuthenticateByName",
            "$base/Users/AuthenticateByName"
        )

        var lastError = "登录失败"
        for (endpoint in candidates) {
            runCatching {
                val req = Request.Builder()
                    .url(endpoint)
                    .addHeader("X-Emby-Authorization", authHeader())
                    .addHeader("Content-Type", "application/json")
                    .post(payload)
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        lastError = "HTTP ${resp.code}"
                        return@use
                    }
                    val json = JSONObject(bodyStr)
                    val token = json.optString("AccessToken", "")
                    val userObj = json.optJSONObject("User")
                    val userId = userObj?.optString("Id", "")
                        ?: json.optString("UserId", "")
                    val srvName = json.optString("ServerName", "")
                    if (token.isNotBlank() && userId.isNotBlank()) {
                        return EmbyAuthResult(
                            success = true,
                            accessToken = token,
                            userId = userId,
                            serverName = srvName
                        )
                    } else {
                        lastError = "响应缺少 Token 或 UserId"
                    }
                }
            }.onFailure {
                lastError = it.message ?: "网络异常"
            }
        }
        return EmbyAuthResult(success = false, message = lastError)
    }

    fun fetchResumePositionMs(
        rawServerUrl: String,
        userId: String,
        token: String,
        itemId: String
    ): Long {
        if (rawServerUrl.isBlank() || userId.isBlank() || token.isBlank() || itemId.isBlank()) return 0L
        val base = normalizeBaseUrl(rawServerUrl)
        val candidates = listOf(
            "$base/emby/Users/$userId/Items/$itemId",
            "$base/Users/$userId/Items/$itemId"
        )
        for (url in candidates) {
            runCatching {
                val req = Request.Builder()
                    .url(url)
                    .addHeader("X-Emby-Token", token)
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    val userData = JSONObject(body).optJSONObject("UserData") ?: return@use
                    val ticks = userData.optLong("PlaybackPositionTicks", 0L)
                    if (ticks > 0L) return ticks / 10_000L
                }
            }
        }
        return 0L
    }

    fun reportProgress(
        rawServerUrl: String,
        token: String,
        itemId: String,
        positionMs: Long,
        isPaused: Boolean,
        stopped: Boolean = false
    ) {
        if (rawServerUrl.isBlank() || token.isBlank() || itemId.isBlank()) return
        val base = normalizeBaseUrl(rawServerUrl)
        val ticks = positionMs.coerceAtLeast(0L) * 10_000L
        val bodyJson = JSONObject().apply {
            put("ItemId", itemId)
            put("PositionTicks", ticks)
            put("IsPaused", isPaused)
            put("CanSeek", true)
        }.toString().toRequestBody(jsonMediaType)

        val suffix = if (stopped) "/Sessions/Playing/Stopped" else "/Sessions/Playing/Progress"
        val candidates = listOf("$base/emby$suffix", "$base$suffix")

        for (url in candidates) {
            runCatching {
                val req = Request.Builder()
                    .url(url)
                    .addHeader("X-Emby-Token", token)
                    .addHeader("X-Emby-Authorization", authHeader(token))
                    .post(bodyJson)
                    .build()
                httpClient.newCall(req).execute().close()
                return
            }
        }
    }
}
