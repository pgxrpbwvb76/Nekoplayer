package com.nekoplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class SavedServer(
    val id: String,
    val name: String,
    val serverUrl: String,
    val username: String = "",
    val accessToken: String = "",
    val userId: String = "",
    val customIconUrl: String = "",
    val sampleStreamUrl: String = "",
    val sampleItemId: String = "",
    val lastUsedText: String = "刚刚"
)

class ServerStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("neko_servers_v1", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_SERVERS = "servers_json"
        private const val KEY_ACTIVE_ID = "active_server_id"
        private const val KEY_DEFAULT_MPV = "default_use_mpv"
    }

    fun getServers(): List<SavedServer> {
        val raw = prefs.getString(KEY_SERVERS, null) ?: return emptyList()
        val out = mutableListOf<SavedServer>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    SavedServer(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        serverUrl = o.optString("serverUrl"),
                        username = o.optString("username"),
                        accessToken = o.optString("accessToken"),
                        userId = o.optString("userId"),
                        customIconUrl = o.optString("customIconUrl"),
                        sampleStreamUrl = o.optString("sampleStreamUrl"),
                        sampleItemId = o.optString("sampleItemId"),
                        lastUsedText = o.optString("lastUsedText", "已添加")
                    )
                )
            }
        }
        return out
    }

    fun saveServers(list: List<SavedServer>) {
        val arr = JSONArray()
        for (s in list) {
            arr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("name", s.name)
                    put("serverUrl", s.serverUrl)
                    put("username", s.username)
                    put("accessToken", s.accessToken)
                    put("userId", s.userId)
                    put("customIconUrl", s.customIconUrl)
                    put("sampleStreamUrl", s.sampleStreamUrl)
                    put("sampleItemId", s.sampleItemId)
                    put("lastUsedText", s.lastUsedText)
                }
            )
        }
        prefs.edit().putString(KEY_SERVERS, arr.toString()).apply()
    }

    fun upsertServer(server: SavedServer) {
        val current = getServers().toMutableList()
        val idx = current.indexOfFirst { it.id == server.id }
        if (idx >= 0) {
            current[idx] = server
        } else {
            current.add(0, server)
        }
        saveServers(current)
        setActiveServerId(server.id)
    }

    fun deleteServer(serverId: String) {
        val remaining = getServers().filterNot { it.id == serverId }
        saveServers(remaining)
        val activeId = prefs.getString(KEY_ACTIVE_ID, null)
        if (activeId == serverId) {
            val nextId = remaining.firstOrNull()?.id
            if (nextId != null) {
                prefs.edit().putString(KEY_ACTIVE_ID, nextId).apply()
            } else {
                prefs.edit().remove(KEY_ACTIVE_ID).apply()
            }
        }
    }

    fun getActiveServer(): SavedServer? {
        val activeId = prefs.getString(KEY_ACTIVE_ID, null)
        val list = getServers()
        return list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
    }

    fun setActiveServerId(id: String) {
        prefs.edit().putString(KEY_ACTIVE_ID, id).apply()
    }

    fun isDefaultMpv(): Boolean = prefs.getBoolean(KEY_DEFAULT_MPV, false)

    fun setDefaultMpv(useMpv: Boolean) {
        prefs.edit().putBoolean(KEY_DEFAULT_MPV, useMpv).apply()
    }
}
