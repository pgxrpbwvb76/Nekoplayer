package com.nekoplayer

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class EmbyAuthResult(
    val success: Boolean,
    val accessToken: String = "",
    val userId: String = "",
    val serverName: String = "",
    val message: String = ""
)

data class EmbyMediaItem(
    val id: String,
    val name: String,
    val type: String,
    val seriesName: String = "",
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val yearText: String = "",
    val overview: String = "",
    val isFavorite: Boolean = false,
    val unplayedCount: Int = 0,
    val resumePositionMs: Long = 0L,
    val primaryImageTag: String = "",
    val backdropImageTag: String = "",
    val isPlayable: Boolean = false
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
        val base = "MediaBrowser Client=\"NekoPlayer\", Device=\"Android\", DeviceId=\"nekoplayer_android\", Version=\"0.2.0\""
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

    fun fetchViews(
        rawServerUrl: String,
        userId: String,
        token: String
    ): List<EmbyMediaItem> {
        if (rawServerUrl.isBlank() || userId.isBlank() || token.isBlank()) return emptyList()
        val base = normalizeBaseUrl(rawServerUrl)
        val candidates = listOf(
            "$base/emby/Users/$userId/Views",
            "$base/Users/$userId/Views"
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
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("Items") ?: return@use
                    val list = mutableListOf<EmbyMediaItem>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("Id", "")
                        val name = obj.optString("Name", "未命名媒体库")
                        val type = obj.optString("CollectionType", obj.optString("Type", "Folder"))
                        val tags = obj.optJSONObject("ImageTags")
                        val primaryTag = tags?.optString("Primary", "").orEmpty()
                        if (id.isNotBlank()) {
                            list.add(
                                EmbyMediaItem(
                                    id = id,
                                    name = name,
                                    type = type,
                                    primaryImageTag = primaryTag,
                                    isPlayable = false
                                )
                            )
                        }
                    }
                    return list
                }
            }
        }
        return emptyList()
    }

    fun fetchResumeItems(
        rawServerUrl: String,
        userId: String,
        token: String,
        limit: Int = 12
    ): List<EmbyMediaItem> {
        if (rawServerUrl.isBlank() || userId.isBlank() || token.isBlank()) return emptyList()
        val base = normalizeBaseUrl(rawServerUrl)
        val query = "Limit=$limit&MediaTypes=Video&Fields=PrimaryImageAspectRatio,ProductionYear,EndDate,Overview"
        val candidates = listOf(
            "$base/emby/Users/$userId/Items/Resume?$query",
            "$base/Users/$userId/Items/Resume?$query"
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
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("Items") ?: return@use
                    return arrToMediaItems(arr)
                }
            }
        }
        return emptyList()
    }

    fun fetchItems(
        rawServerUrl: String,
        userId: String,
        token: String,
        parentId: String? = null,
        includeItemTypes: String? = null,
        searchTerm: String? = null,
        filters: String? = null,
        sortBy: String = "SortName",
        sortOrder: String = "Ascending",
        limit: Int = 60
    ): List<EmbyMediaItem> {
        if (rawServerUrl.isBlank() || userId.isBlank() || token.isBlank()) return emptyList()
        val base = normalizeBaseUrl(rawServerUrl)
        val parts = mutableListOf(
            "Limit=$limit",
            "Fields=PrimaryImageAspectRatio,ProductionYear,EndDate,Overview",
            "SortBy=$sortBy",
            "SortOrder=$sortOrder"
        )
        if (!parentId.isNullOrBlank()) {
            parts.add("ParentId=${URLEncoder.encode(parentId, "UTF-8")}")
            if (includeItemTypes.isNullOrBlank() && searchTerm.isNullOrBlank()) {
                parts.add("Recursive=true")
            }
        } else if (includeItemTypes.isNullOrBlank() && searchTerm.isNullOrBlank() && filters.isNullOrBlank()) {
            parts.add("Recursive=true")
            parts.add("IncludeItemTypes=Movie,Series")
        }
        if (!includeItemTypes.isNullOrBlank()) {
            parts.add("Recursive=true")
            parts.add("IncludeItemTypes=${URLEncoder.encode(includeItemTypes, "UTF-8")}")
        }
        if (!searchTerm.isNullOrBlank()) {
            parts.add("Recursive=true")
            parts.add("SearchTerm=${URLEncoder.encode(searchTerm.trim(), "UTF-8")}")
        }
        if (!filters.isNullOrBlank()) {
            parts.add("Recursive=true")
            parts.add("Filters=${URLEncoder.encode(filters, "UTF-8")}")
        }

        val query = parts.joinToString("&")
        val candidates = listOf(
            "$base/emby/Users/$userId/Items?$query",
            "$base/Users/$userId/Items?$query"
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
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("Items") ?: return@use
                    return arrToMediaItems(arr)
                }
            }
        }
        return emptyList()
    }

    fun fetchSeasons(rawServerUrl: String, userId: String, token: String, seriesId: String): List<EmbyMediaItem> {
        if (rawServerUrl.isBlank() || userId.isBlank() || token.isBlank() || seriesId.isBlank()) return emptyList()
        val base = normalizeBaseUrl(rawServerUrl)
        val candidates = listOf(
            "$base/emby/Shows/$seriesId/Seasons?UserId=$userId",
            "$base/Shows/$seriesId/Seasons?UserId=$userId"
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
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("Items") ?: return@use
                    return arrToMediaItems(arr)
                }
            }
        }
        return emptyList()
    }

    fun fetchEpisodes(rawServerUrl: String, userId: String, token: String, seriesId: String, seasonId: String? = null): List<EmbyMediaItem> {
        if (rawServerUrl.isBlank() || userId.isBlank() || token.isBlank() || seriesId.isBlank()) return emptyList()
        val base = normalizeBaseUrl(rawServerUrl)
        val seasonPart = if (!seasonId.isNullOrBlank()) "&SeasonId=${URLEncoder.encode(seasonId, "UTF-8")}" else ""
        val candidates = listOf(
            "$base/emby/Shows/$seriesId/Episodes?UserId=$userId$seasonPart&Fields=Overview",
            "$base/Shows/$seriesId/Episodes?UserId=$userId$seasonPart&Fields=Overview"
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
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("Items") ?: return@use
                    return arrToMediaItems(arr)
                }
            }
        }
        return emptyList()
    }

    fun fetchItemDetail(rawServerUrl: String, userId: String, token: String, itemId: String): EmbyMediaItem? {
        if (rawServerUrl.isBlank() || userId.isBlank() || token.isBlank() || itemId.isBlank()) return null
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
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    val arr = JSONArray().put(obj)
                    return arrToMediaItems(arr).firstOrNull()
                }
            }
        }
        return null
    }

    private fun arrToMediaItems(arr: JSONArray): List<EmbyMediaItem> {
        val list = mutableListOf<EmbyMediaItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("Id", "")
            if (id.isBlank()) continue
            val name = obj.optString("Name", "未命名条目")
            val type = obj.optString("Type", "")
            val seriesName = obj.optString("SeriesName", "")
            val seasonNum = if (obj.has("ParentIndexNumber") && !obj.isNull("ParentIndexNumber")) {
                obj.optInt("ParentIndexNumber")
            } else null
            val episodeNum = if (obj.has("IndexNumber") && !obj.isNull("IndexNumber")) {
                obj.optInt("IndexNumber")
            } else null

            val startYear = if (obj.has("ProductionYear") && !obj.isNull("ProductionYear")) {
                obj.optInt("ProductionYear").takeIf { it > 0 }
            } else null
            val endYear = obj.optString("EndDate", "").take(4).toIntOrNull()
            val statusStr = obj.optString("Status", "")
            val yearText = when {
                startYear != null && type.equals("Series", true) && statusStr.equals("Continuing", true) ->
                    "$startYear-现在"
                startYear != null && endYear != null && endYear != startYear ->
                    "$startYear-$endYear"
                startYear != null -> "$startYear"
                else -> ""
            }

            val overview = obj.optString("Overview", "")
            val userData = obj.optJSONObject("UserData")
            val isFav = userData?.optBoolean("IsFavorite", false) ?: false
            val unplayed = userData?.optInt("UnplayedItemCount", 0) ?: 0
            val resumeTicks = userData?.optLong("PlaybackPositionTicks", 0L) ?: 0L
            val resumeMs = if (resumeTicks > 0L) resumeTicks / 10_000L else 0L

            val tags = obj.optJSONObject("ImageTags")
            val primaryTag = tags?.optString("Primary", "").orEmpty()
            val backdropTags = obj.optJSONArray("BackdropImageTags")
            val backdropTag = backdropTags?.optString(0, "").orEmpty()
            val playable = type.equals("Movie", ignoreCase = true) ||
                type.equals("Episode", ignoreCase = true) ||
                type.equals("Video", ignoreCase = true)

            list.add(
                EmbyMediaItem(
                    id = id,
                    name = name,
                    type = type,
                    seriesName = seriesName,
                    seasonNumber = seasonNum,
                    episodeNumber = episodeNum,
                    yearText = yearText,
                    overview = overview,
                    isFavorite = isFav,
                    unplayedCount = unplayed,
                    resumePositionMs = resumeMs,
                    primaryImageTag = primaryTag,
                    backdropImageTag = backdropTag,
                    isPlayable = playable
                )
            )
        }
        return list
    }

    fun buildPrimaryImageUrl(
        rawServerUrl: String,
        itemId: String,
        token: String = "",
        imageTag: String = "",
        maxWidth: Int = 400
    ): String {
        val base = normalizeBaseUrl(rawServerUrl)
        val params = mutableListOf("maxWidth=$maxWidth", "quality=85")
        if (imageTag.isNotBlank()) params.add("tag=${URLEncoder.encode(imageTag, "UTF-8")}")
        if (token.isNotBlank()) params.add("api_key=${URLEncoder.encode(token, "UTF-8")}")
        return "$base/emby/Items/$itemId/Images/Primary?${params.joinToString("&")}"
    }

    fun buildBackdropImageUrl(
        rawServerUrl: String,
        itemId: String,
        token: String = "",
        imageTag: String = "",
        maxWidth: Int = 800
    ): String {
        val base = normalizeBaseUrl(rawServerUrl)
        val params = mutableListOf("maxWidth=$maxWidth", "quality=85")
        if (imageTag.isNotBlank()) params.add("tag=${URLEncoder.encode(imageTag, "UTF-8")}")
        if (token.isNotBlank()) params.add("api_key=${URLEncoder.encode(token, "UTF-8")}")
        return "$base/emby/Items/$itemId/Images/Backdrop/0?${params.joinToString("&")}"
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
