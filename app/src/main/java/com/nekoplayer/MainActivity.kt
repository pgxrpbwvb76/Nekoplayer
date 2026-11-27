package com.nekoplayer

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import `is`.xyz.mpv.MPV
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var exoPlayerView: PlayerView
    private lateinit var mpvSurfaceView: SurfaceView
    private lateinit var etStreamUrl: EditText
    private lateinit var btnPlay: Button
    private lateinit var btnSwitchEngine: Button
    private lateinit var ivPoster: ImageView

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private var exoPlayer: ExoPlayer? = null
    private var mpv: MPV? = null
    private var surfaceCallbackAdded = false
    private var useMpv = false
    private var mpvInitialized = false
    private var currentUrl = ""
    private var pendingStartSec: Double? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        exoPlayerView = findViewById(R.id.exoPlayerView)
        mpvSurfaceView = findViewById(R.id.mpvSurfaceView)
        etStreamUrl = findViewById(R.id.etStreamUrl)
        btnPlay = findViewById(R.id.btnPlay)
        btnSwitchEngine = findViewById(R.id.btnSwitchEngine)
        ivPoster = findViewById(R.id.ivPoster)

        btnSwitchEngine.text = if (useMpv) "mpv" else "Exo"

        btnPlay.setOnClickListener {
            hideKeyboard()
            val url = etStreamUrl.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this, "请先粘贴播放链接", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!url.startsWith("http://") && !url.startsWith("https://") && !url.startsWith("content://") && !url.startsWith("file://")) {
                Toast.makeText(this, "链接格式异常，请检查是否以 http(s):// 开头", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            currentUrl = url
            loadPosterForUrl(url)

            val engineName = if (useMpv) "mpv" else "ExoPlayer"
            Toast.makeText(this, "正在使用 $engineName 加载...", Toast.LENGTH_SHORT).show()

            if (useMpv) {
                startMpv(0.0)
            } else {
                releaseExo()
                startExo(0L)
            }
        }

        btnSwitchEngine.setOnClickListener {
            if (!useMpv) {
                val posMs = exoPlayer?.currentPosition ?: 0L
                releaseExo()
                useMpv = true
                btnSwitchEngine.text = "mpv"
                Toast.makeText(this, "已切换为 mpv 内核", Toast.LENGTH_SHORT).show()
                if (currentUrl.isNotEmpty()) startMpv(posMs / 1000.0)
            } else {
                val posMs = getMpvPositionMs()
                stopMpvPlayback()
                useMpv = false
                btnSwitchEngine.text = "Exo"
                Toast.makeText(this, "已切换为 ExoPlayer 内核", Toast.LENGTH_SHORT).show()
                if (currentUrl.isNotEmpty()) startExo(posMs)
            }
        }
    }

    private fun resolvePosterUrl(rawUrl: String): String? {
        if (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://")) return null

        val uri = Uri.parse(rawUrl)
        val scheme = uri.scheme ?: return null
        val authority = uri.encodedAuthority ?: return null

        val lower = rawUrl.lowercase()
        if (lower.contains("/images/") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")) {
            return rawUrl
        }

        val queryItemId = uri.getQueryParameter("ItemId") ?: uri.getQueryParameter("itemId")
        val segments = uri.pathSegments
        val itemsIdx = segments.indexOfFirst { it.equals("Items", ignoreCase = true) }
        val pathItemId = if (itemsIdx >= 0 && itemsIdx + 1 < segments.size) segments[itemsIdx + 1] else null

        val itemId = queryItemId ?: pathItemId ?: return null
        val hasEmbyPrefix = segments.any { it.equals("emby", ignoreCase = true) }
        val basePrefix = if (hasEmbyPrefix) "/emby" else ""
        val apiKey = uri.getQueryParameter("api_key") ?: uri.getQueryParameter("ApiKey")
        val keyParam = if (!apiKey.isNullOrBlank()) "&api_key=${Uri.encode(apiKey)}" else ""

        return "$scheme://$authority$basePrefix/Items/$itemId/Images/Primary?maxWidth=600&quality=90$keyParam"
    }

    private fun loadPosterForUrl(rawUrl: String) {
        val posterUrl = resolvePosterUrl(rawUrl) ?: return
        Thread {
            runCatching {
                val request = Request.Builder().url(posterUrl).build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val bytes = response.body?.bytes() ?: return@use
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@use
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            ivPoster.setImageBitmap(bitmap)
                        }
                    }
                }
            }
        }.start()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        currentFocus?.let { imm?.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    private fun startExo(startPosMs: Long) {
        exoPlayerView.visibility = View.VISIBLE
        mpvSurfaceView.visibility = View.GONE

        try {
            val httpFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(15000)

            exoPlayer = ExoPlayer.Builder(this)
                .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(httpFactory))
                .build()
                .apply {
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) {
                            Toast.makeText(
                                this@MainActivity,
                                "Exo 播放失败: ${error.errorCodeName} (${error.message})",
                                Toast.LENGTH_LONG
                            ).show()
                        }

                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_READY) {
                                Toast.makeText(this@MainActivity, "Exo 已就绪，开始播放", Toast.LENGTH_SHORT).show()
                            }
                        }
                    })
                    setMediaItem(MediaItem.fromUri(currentUrl))
                    prepare()
                    if (startPosMs > 0L) seekTo(startPosMs)
                    playWhenReady = true
                }
            exoPlayerView.player = exoPlayer
        } catch (e: Exception) {
            Toast.makeText(this, "Exo 启动异常: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun releaseExo() {
        exoPlayerView.player = null
        exoPlayer?.release()
        exoPlayer = null
    }

    private fun ensureMpv(): MPV? {
        if (mpvInitialized && mpv != null) return mpv
        return try {
            val instance = MPV().apply {
                create(applicationContext)
                setOptionString("vo", "gpu")
                setOptionString("gpu-context", "android")
                setOptionString("hwdec", "mediacodec")
                setOptionString("ao", "audiotrack")
                init()
            }
            mpv = instance
            mpvInitialized = true
            instance
        } catch (e: Exception) {
            Toast.makeText(this, "mpv 初始化失败: ${e.message}", Toast.LENGTH_LONG).show()
            null
        }
    }

    private fun startMpv(startSec: Double) {
        exoPlayerView.visibility = View.GONE
        mpvSurfaceView.visibility = View.VISIBLE

        val instance = ensureMpv() ?: return
        pendingStartSec = startSec

        val holder = mpvSurfaceView.holder
        if (!surfaceCallbackAdded) {
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) {
                    val activeMpv = mpv ?: return
                    runCatching {
                        activeMpv.attachSurface(h.surface)
                        activeMpv.setOptionString("force-window", "yes")
                        val targetSec = pendingStartSec ?: 0.0
                        pendingStartSec = null
                        loadMpvUrl(activeMpv, targetSec)
                    }.onFailure {
                        Toast.makeText(this@MainActivity, "mpv 绑定画面失败: ${it.message}", Toast.LENGTH_LONG).show()
                    }
                }

                override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {
                    runCatching {
                        mpv?.setPropertyString("android-surface-size", "${width}x${height}")
                    }
                }

                override fun surfaceDestroyed(h: SurfaceHolder) {
                    runCatching { mpv?.detachSurface() }
                }
            })
            surfaceCallbackAdded = true
        }

        if (holder.surface != null && holder.surface.isValid) {
            runCatching {
                instance.attachSurface(holder.surface)
                instance.setOptionString("force-window", "yes")
                val targetSec = pendingStartSec ?: 0.0
                pendingStartSec = null
                loadMpvUrl(instance, targetSec)
            }.onFailure {
                Toast.makeText(this, "mpv 加载失败: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun loadMpvUrl(instance: MPV, startSec: Double) {
        if (currentUrl.isEmpty()) return
        instance.command("loadfile", currentUrl, "replace")
        if (startSec > 0.5) {
            instance.command("seek", startSec.toString(), "absolute")
        }
    }

    private fun getMpvPositionMs(): Long {
        if (!mpvInitialized) return 0L
        val sec = runCatching {
            val raw: Any? = mpv?.prop?.get<Any>("time-pos")
            when (raw) {
                is Double -> raw
                is Number -> raw.toDouble()
                is String -> raw.toDoubleOrNull() ?: 0.0
                else -> 0.0
            }
        }.getOrDefault(0.0)
        return (sec * 1000).toLong()
    }

    private fun stopMpvPlayback() {
        if (mpvInitialized) {
            runCatching { mpv?.command("stop") }
        }
    }

    override fun onDestroy() {
        releaseExo()
        if (mpvInitialized) {
            runCatching {
                mpv?.detachSurface()
                mpv?.destroy()
            }
            mpv = null
            mpvInitialized = false
        }
        super.onDestroy()
    }
}
