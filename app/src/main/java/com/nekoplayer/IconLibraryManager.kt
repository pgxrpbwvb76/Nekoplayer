package com.nekoplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class IconEntry(
    val name: String,
    val url: String
)

class IconLibraryManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("neko_icon_lib", Context.MODE_PRIVATE)
    private val cacheDir = File(appContext.cacheDir, "emby_icon_cache").apply { mkdirs() }

    companion object {
        const val DEFAULT_ICON_JSON_URL =
            "https://raw.githubusercontent.com/sooyaaabo/IconLibrary/main/Emby-Icon.json"
        private const val KEY_JSON_URL = "icon_json_url"
        private const val KEY_CACHED_JSON = "icon_cached_json"
    }

    fun getIconJsonUrl(): String =
        prefs.getString(KEY_JSON_URL, DEFAULT_ICON_JSON_URL) ?: DEFAULT_ICON_JSON_URL

    fun setIconJsonUrl(url: String) {
        prefs.edit().putString(KEY_JSON_URL, url.trim()).apply()
    }

    fun saveRawJson(rawJson: String) {
        prefs.edit().putString(KEY_CACHED_JSON, rawJson).apply()
    }

    fun getIcons(): List<IconEntry> {
        val raw = prefs.getString(KEY_CACHED_JSON, null) ?: return emptyList()
        return parseIconsJson(raw)
    }

    fun findIconUrlForServer(serverName: String, customUrl: String? = null): String? {
        if (!customUrl.isNullOrBlank()) return customUrl.trim()
        val list = getIcons()
        if (list.isEmpty()) return null
        val target = serverName.trim().lowercase()
        if (target.isEmpty()) return list.firstOrNull()?.url

        list.firstOrNull { it.name.lowercase() == target }?.let { return it.url }
        list.firstOrNull {
            val n = it.name.lowercase()
            n.contains(target) || target.contains(n)
        }?.let { return it.url }
        return null
    }

    fun loadCachedBitmap(url: String): Bitmap? {
        val file = cacheFileForUrl(url)
        if (!file.exists() || file.length() == 0L) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    fun saveBitmapToCache(url: String, bytes: ByteArray): Bitmap? {
        val file = cacheFileForUrl(url)
        return runCatching {
            file.writeBytes(bytes)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    private fun cacheFileForUrl(url: String): File {
        val md5 = MessageDigest.getInstance("MD5")
            .digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(cacheDir, "$md5.img")
    }

    private fun parseIconsJson(raw: String): List<IconEntry> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val result = mutableListOf<IconEntry>()

        runCatching {
            if (trimmed.startsWith("{")) {
                val obj = JSONObject(trimmed)
                val iconsArr = obj.optJSONArray("icons")
                if (iconsArr != null) {
                    parseArray(iconsArr, result)
                } else {
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = obj.optString(k, "")
                        if (v.startsWith("http://") || v.startsWith("https://")) {
                            result.add(IconEntry(name = k, url = v))
                        }
                    }
                }
            } else if (trimmed.startsWith("[")) {
                parseArray(JSONArray(trimmed), result)
            }
        }
        return result
    }

    private fun parseArray(arr: JSONArray, out: MutableList<IconEntry>) {
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val name = item.optString("name")
                .ifBlank { item.optString("title") }
                .ifBlank { "Icon_${i + 1}" }
            val url = item.optString("url")
                .ifBlank { item.optString("icon") }
                .ifBlank { item.optString("image") }
            if (url.startsWith("http://") || url.startsWith("https://")) {
                out.add(IconEntry(name = name, url = url))
            }
        }
    }
}
