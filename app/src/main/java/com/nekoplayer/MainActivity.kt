package com.nekoplayer

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import `is`.xyz.mpv.MPVLib

class MainActivity : AppCompatActivity() {

    private lateinit var exoPlayerView: PlayerView
    private lateinit var mpvSurfaceView: SurfaceView
    private lateinit var etStreamUrl: EditText
    private lateinit var btnPlay: Button
    private lateinit var btnSwitchEngine: Button

    private var exoPlayer: ExoPlayer? = null
    private var useMpv = false
    private var mpvInitialized = false
    private var currentUrl = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        exoPlayerView = findViewById(R.id.exoPlayerView)
        mpvSurfaceView = findViewById(R.id.mpvSurfaceView)
        etStreamUrl = findViewById(R.id.etStreamUrl)
        btnPlay = findViewById(R.id.btnPlay)
        btnSwitchEngine = findViewById(R.id.btnSwitchEngine)

        btnPlay.setOnClickListener {
            val url = etStreamUrl.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this, "请先粘贴播放链接", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            currentUrl = url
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
                if (currentUrl.isNotEmpty()) startMpv(posMs / 1000.0)
            } else {
                val posMs = getMpvPositionMs()
                stopMpvPlayback()
                useMpv = false
                btnSwitchEngine.text = "Exo"
                if (currentUrl.isNotEmpty()) startExo(posMs)
            }
        }
    }

    private fun startExo(startPosMs: Long) {
        exoPlayerView.visibility = View.VISIBLE
        mpvSurfaceView.visibility = View.GONE

        exoPlayer = ExoPlayer.Builder(this).build().apply {
            setMediaItem(MediaItem.fromUri(currentUrl))
            prepare()
            if (startPosMs > 0L) seekTo(startPosMs)
            playWhenReady = true
        }
        exoPlayerView.player = exoPlayer
    }

    private fun releaseExo() {
        exoPlayerView.player = null
        exoPlayer?.release()
        exoPlayer = null
    }

    private fun startMpv(startSec: Double) {
        exoPlayerView.visibility = View.GONE
        mpvSurfaceView.visibility = View.VISIBLE

        if (!mpvInitialized) {
            try {
                MPVLib.create(applicationContext)
                MPVLib.setOptionString("vo", "gpu")
                MPVLib.setOptionString("gpu-context", "android")
                MPVLib.setOptionString("hwdec", "mediacodec")
                MPVLib.setOptionString("ao", "audiotrack")
                MPVLib.init()
                mpvInitialized = true
            } catch (e: Exception) {
                Toast.makeText(this, "mpv 初始化失败: ${e.message}", Toast.LENGTH_LONG).show()
                return
            }
        }

        val holder = mpvSurfaceView.holder
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {
                MPVLib.attachSurface(h.surface)
                MPVLib.setOptionString("force-window", "yes")
                loadMpvUrl(startSec)
            }

            override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {
                MPVLib.setPropertyString("android-surface-size", "${width}x${height}")
            }

            override fun surfaceDestroyed(h: SurfaceHolder) {
                MPVLib.detachSurface()
            }
        })

        if (holder.surface != null && holder.surface.isValid) {
            MPVLib.attachSurface(holder.surface)
            loadMpvUrl(startSec)
        }
    }

    private fun loadMpvUrl(startSec: Double) {
        if (currentUrl.isEmpty()) return
        MPVLib.command(arrayOf("loadfile", currentUrl, "replace"))
        if (startSec > 0.5) {
            MPVLib.command(arrayOf("seek", startSec.toString(), "absolute"))
        }
    }

    private fun getMpvPositionMs(): Long {
        if (!mpvInitialized) return 0L
        val sec = MPVLib.getPropertyDouble("time-pos") ?: 0.0
        return (sec * 1000).toLong()
    }

    private fun stopMpvPlayback() {
        if (mpvInitialized) {
            MPVLib.command(arrayOf("stop"))
        }
    }

    override fun onDestroy() {
        releaseExo()
        if (mpvInitialized) {
            MPVLib.destroy()
        }
        super.onDestroy()
    }
}
