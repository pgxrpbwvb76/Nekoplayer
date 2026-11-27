package com.nekoplayer

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import `is`.xyz.mpv.MPV
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private data class BrowseStackEntry(
    val title: String,
    val parentId: String?,
    val isViewsRoot: Boolean
)

class MainActivity : AppCompatActivity() {

    private lateinit var playerStage: FrameLayout
    private lateinit var mainShell: LinearLayout
    private lateinit var exoPlayerView: PlayerView
    private lateinit var mpvSurfaceView: SurfaceView
    private lateinit var gestureOverlay: View
    private lateinit var tvGestureHint: TextView
    private lateinit var btnUnlock: Button

    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var ivPoster: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnExitPlayer: Button
    private lateinit var btnLock: Button

    private lateinit var tvCurrentTime: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var tvDuration: TextView
    private lateinit var btnPlayPause: Button
    private lateinit var btnSpeed: Button
    private lateinit var btnSwitchEngine: Button

    private lateinit var tvPageTitle: TextView
    private lateinit var btnSyncIcons: Button

    private lateinit var tabServers: ScrollView
    private lateinit var serverCardContainer: LinearLayout
    private lateinit var tabAggregate: ScrollView
    private lateinit var aggregateContainer: LinearLayout
    private lateinit var tabSettings: ScrollView
    private lateinit var etIconJsonUrl: EditText
    private lateinit var btnSaveIconJson: Button
    private lateinit var tvIconStats: TextView
    private lateinit var btnToggleDefaultEngine: Button

    private lateinit var navServers: Button
    private lateinit var navAggregate: Button
    private lateinit var navSettings: Button
    private lateinit var btnAddServer: Button

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val audioManager: AudioManager by lazy {
        getSystemService(AUDIO_SERVICE) as AudioManager
    }

    private val iconLibrary by lazy { IconLibraryManager(this) }
    private val embyClient by lazy { EmbyClient(httpClient) }
    private val serverStore by lazy { ServerStore(this) }

    private val uiHandler = Handler(Looper.getMainLooper())
    private val speeds = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f)
    private var speedIndex = 0

    private var exoPlayer: ExoPlayer? = null
    private var mpv: MPV? = null
    private var surfaceCallbackAdded = false
    private var useMpv = false
    private var mpvInitialized = false
    private var isPausedByUser = false
    private var isLocked = false
    private var isControlsVisible = true
    private var isSeekingByUser = false
    private var inPlayerMode = false
    private var currentTabIndex = 0

    private var currentUrl = ""
    private var currentItemId = ""
    private var currentPosterUrl = ""
    private var currentServer: SavedServer? = null
    private var pendingStartSec: Double? = null
    private var lastProgressReportElapsedMs = 0L

    private var browsedServer: SavedServer? = null
    private val browseStack = ArrayDeque<BrowseStackEntry>()

    private val hideControlsRunnable = Runnable {
        if (!isLocked && inPlayerMode) setControlsVisible(false)
    }

    private val progressTickRunnable = object : Runnable {
        override fun run() {
            refreshProgressUi()
            if (inPlayerMode && currentItemId.isNotBlank()) {
                val now = System.currentTimeMillis()
                if (now - lastProgressReportElapsedMs >= 10_000L) {
                    lastProgressReportElapsedMs = now
                    reportCurrentProgress(stopped = false)
                }
            }
            uiHandler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        useMpv = serverStore.isDefaultMpv()
        bindViews()
        setupListeners()
        setupGestures()
        switchTab(0)
        refreshIconStats()
        renderServerCards()
        renderAggregateView()
        uiHandler.post(progressTickRunnable)
    }

    private fun bindViews() {
        playerStage = findViewById(R.id.playerStage)
        mainShell = findViewById(R.id.mainShell)
        exoPlayerView = findViewById(R.id.exoPlayerView)
        mpvSurfaceView = findViewById(R.id.mpvSurfaceView)
        gestureOverlay = findViewById(R.id.gestureOverlay)
        tvGestureHint = findViewById(R.id.tvGestureHint)
        btnUnlock = findViewById(R.id.btnUnlock)

        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        ivPoster = findViewById(R.id.ivPoster)
        tvTitle = findViewById(R.id.tvTitle)
        tvStatus = findViewById(R.id.tvStatus)
        btnExitPlayer = findViewById(R.id.btnExitPlayer)
        btnLock = findViewById(R.id.btnLock)

        tvCurrentTime = findViewById(R.id.tvCurrentTime)
        seekBar = findViewById(R.id.seekBar)
        tvDuration = findViewById(R.id.tvDuration)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnSpeed = findViewById(R.id.btnSpeed)
        btnSwitchEngine = findViewById(R.id.btnSwitchEngine)

        tvPageTitle = findViewById(R.id.tvPageTitle)
        btnSyncIcons = findViewById(R.id.btnSyncIcons)

        tabServers = findViewById(R.id.tabServers)
        serverCardContainer = findViewById(R.id.serverCardContainer)
        tabAggregate = findViewById(R.id.tabAggregate)
        aggregateContainer = findViewById(R.id.aggregateContainer)
        tabSettings = findViewById(R.id.tabSettings)
        etIconJsonUrl = findViewById(R.id.etIconJsonUrl)
        btnSaveIconJson = findViewById(R.id.btnSaveIconJson)
        tvIconStats = findViewById(R.id.tvIconStats)
        btnToggleDefaultEngine = findViewById(R.id.btnToggleDefaultEngine)

        navServers = findViewById(R.id.navServers)
        navAggregate = findViewById(R.id.navAggregate)
        navSettings = findViewById(R.id.navSettings)
        btnAddServer = findViewById(R.id.btnAddServer)

        etIconJsonUrl.setText(iconLibrary.getIconJsonUrl())
        updateDefaultEngineButtonText()
    }

    private fun setupListeners() {
        navServers.setOnClickListener {
            if (browsedServer != null && currentTabIndex == 0) {
                stepBackBrowse()
            } else {
                switchTab(0)
            }
        }
        navAggregate.setOnClickListener { switchTab(1) }
        navSettings.setOnClickListener { switchTab(2) }

        btnSyncIcons.setOnClickListener {
            importIconLibrary(iconLibrary.getIconJsonUrl())
        }

        btnSaveIconJson.setOnClickListener {
            val url = etIconJsonUrl.text.toString().trim()
            if (url.isNotEmpty()) {
                iconLibrary.setIconJsonUrl(url)
                importIconLibrary(url)
            }
        }

        btnToggleDefaultEngine.setOnClickListener {
            val next = !serverStore.isDefaultMpv()
            serverStore.setDefaultMpv(next)
            useMpv = next
            updateDefaultEngineButtonText()
            Toast.makeText(this, "默认内核已切换", Toast.LENGTH_SHORT).show()
        }

        btnAddServer.setOnClickListener {
            showAddServerDialog()
        }

        btnExitPlayer.setOnClickListener {
            reportCurrentProgress(stopped = true)
            exitPlayerToMain()
        }

        btnLock.setOnClickListener {
            isLocked = true
            setControlsVisible(false)
            btnUnlock.visibility = View.VISIBLE
            showCenterHint("已锁定屏幕")
        }

        btnUnlock.setOnClickListener {
            isLocked = false
            btnUnlock.visibility = View.GONE
            setControlsVisible(true)
            showCenterHint("已解锁")
        }

        btnPlayPause.setOnClickListener {
            resetHideTimer()
            if (currentUrl.isEmpty()) return@setOnClickListener
            if (isPausedByUser) resumePlayback() else pausePlayback()
        }

        btnSpeed.setOnClickListener {
            resetHideTimer()
            speedIndex = (speedIndex + 1) % speeds.size
            val targetSpeed = speeds[speedIndex]
            btnSpeed.text = String.format(Locale.US, "%.2gx", targetSpeed)
            applySpeed(targetSpeed)
            showCenterHint("播放倍速 ${btnSpeed.text}")
        }

        btnSwitchEngine.setOnClickListener {
            resetHideTimer()
            if (!useMpv) {
                val posMs = getCurrentPositionMs()
                releaseExo()
                useMpv = true
                updateEngineBadge()
                if (currentUrl.isNotEmpty()) startMpv(posMs / 1000.0)
            } else {
                val posMs = getCurrentPositionMs()
                stopMpvPlayback()
                useMpv = false
                updateEngineBadge()
                if (currentUrl.isNotEmpty()) startExo(posMs)
            }
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    resetHideTimer()
                    val duration = getDurationMs()
                    if (duration > 0L) {
                        val targetMs = (duration * progress) / 1000L
                        tvCurrentTime.text = formatTime(targetMs)
                        showCenterHint("定位至 ${formatTime(targetMs)}")
                    }
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                isSeekingByUser = true
                uiHandler.removeCallbacks(hideControlsRunnable)
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                val duration = getDurationMs()
                val progress = sb?.progress ?: 0
                if (duration > 0L) {
                    val targetMs = (duration * progress) / 1000L
                    seekToMs(targetMs)
                    reportCurrentProgress(stopped = false)
                }
                isSeekingByUser = false
                resetHideTimer()
            }
        })
    }

    private fun switchTab(index: Int) {
        currentTabIndex = index
        tabServers.visibility = if (index == 0) View.VISIBLE else View.GONE
        tabAggregate.visibility = if (index == 1) View.VISIBLE else View.GONE
        tabSettings.visibility = if (index == 2) View.VISIBLE else View.GONE
        btnAddServer.visibility = if (index == 0 && browsedServer == null && !inPlayerMode) View.VISIBLE else View.GONE

        val activeBg = Color.parseColor("#1E1B4B")
        val idleBg = Color.parseColor("#111114")
        val activeText = Color.WHITE
        val idleText = Color.parseColor("#A1A1AA")

        navServers.setBackgroundColor(if (index == 0) activeBg else idleBg)
        navAggregate.setBackgroundColor(if (index == 1) activeBg else idleBg)
        navSettings.setBackgroundColor(if (index == 2) activeBg else idleBg)

        navServers.setTextColor(if (index == 0) activeText else idleText)
        navAggregate.setTextColor(if (index == 1) activeText else idleText)
        navSettings.setTextColor(if (index == 2) activeText else idleText)

        if (index == 0) {
            if (browsedServer != null) {
                tvPageTitle.text = browseStack.lastOrNull()?.title ?: browsedServer!!.name
                renderBrowseCurrentLevel()
            } else {
                tvPageTitle.text = "服务器"
                renderServerCards()
            }
        } else if (index == 1) {
            tvPageTitle.text = "聚合视界"
            renderAggregateView()
        } else {
            tvPageTitle.text = "设置"
            refreshIconStats()
        }
    }

    private fun updateDefaultEngineButtonText() {
        btnToggleDefaultEngine.text = if (serverStore.isDefaultMpv()) "默认内核: mpv" else "默认内核: ExoPlayer"
    }

    private fun refreshIconStats() {
        val count = iconLibrary.getIcons().size
        tvIconStats.text = "已导入图标数: $count"
    }

    private fun importIconLibrary(jsonUrl: String) {
        Toast.makeText(this, "正在导入图标库...", Toast.LENGTH_SHORT).show()
        Thread {
            runCatching {
                val req = Request.Builder().url(jsonUrl).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val raw = resp.body?.string().orEmpty()
                    iconLibrary.saveRawJson(raw)
                    val icons = iconLibrary.getIcons()
                    runOnUiThread {
                        refreshIconStats()
                        if (browsedServer == null) renderServerCards()
                        Toast.makeText(this, "图标库导入完成（${icons.size} 个图标）", Toast.LENGTH_SHORT).show()
                    }
                }
            }.onFailure { err ->
                runOnUiThread {
                    Toast.makeText(this, "图标库导入失败: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showAddServerDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etName = EditText(this).apply { hint = "服务器名称（如：风月阁 / 乐蛙）" }
        val etUrl = EditText(this).apply { hint = "服务器地址（如：http://1.2.3.4:8096）" }
        val etUser = EditText(this).apply { hint = "Emby 用户名" }
        val etPass = EditText(this).apply { hint = "Emby 密码（可留空）" }
        val etCustomIcon = EditText(this).apply { hint = "自定义图标 URL（留空自动匹配图标库）" }

        layout.addView(etName)
        layout.addView(etUrl)
        layout.addView(etUser)
        layout.addView(etPass)
        layout.addView(etCustomIcon)

        AlertDialog.Builder(this)
            .setTitle("添加 Emby 服务器")
            .setView(layout)
            .setPositiveButton("保存/登录") { _, _ ->
                val rawName = etName.text.toString().trim()
                val rawUrl = etUrl.text.toString().trim()
                val user = etUser.text.toString().trim()
                val pass = etPass.text.toString()
                val customIcon = etCustomIcon.text.toString().trim()

                if (rawUrl.isEmpty()) {
                    Toast.makeText(this, "请先填写服务器地址", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                val id = UUID.randomUUID().toString().take(8)
                val normalizedBase = embyClient.normalizeBaseUrl(rawUrl)

                if (user.isNotEmpty()) {
                    Toast.makeText(this, "正在登录 Emby...", Toast.LENGTH_SHORT).show()
                    Thread {
                        val auth = embyClient.authenticateByName(normalizedBase, user, pass)
                        val finalName = rawName.ifBlank { auth.serverName }.ifBlank { normalizedBase }
                        val saved = SavedServer(
                            id = id,
                            name = finalName,
                            serverUrl = normalizedBase,
                            username = user,
                            accessToken = auth.accessToken,
                            userId = auth.userId,
                            customIconUrl = customIcon,
                            lastUsedText = if (auth.success) "已登录" else "登录失败"
                        )
                        serverStore.upsertServer(saved)
                        runOnUiThread {
                            renderServerCards()
                            renderAggregateView()
                            if (auth.success) {
                                Toast.makeText(this, "登录成功：${saved.name}", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(this, "已保存，但登录提示: ${auth.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    }.start()
                } else {
                    val finalName = rawName.ifBlank { normalizedBase }
                    val saved = SavedServer(
                        id = id,
                        name = finalName,
                        serverUrl = normalizedBase,
                        customIconUrl = customIcon,
                        lastUsedText = "已保存"
                    )
                    serverStore.upsertServer(saved)
                    renderServerCards()
                    renderAggregateView()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showServerLongPressMenu(server: SavedServer) {
        val options = arrayOf(
            "删除",
            "编辑",
            "图标添加"
        )
        AlertDialog.Builder(this)
            .setTitle(server.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> confirmDeleteServer(server)
                    1 -> showEditServerDialog(server)
                    2 -> showAddIconDialog(server)
                }
            }
            .show()
    }

    private fun showEditServerDialog(server: SavedServer) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etName = EditText(this).apply {
            hint = "服务器名称"
            setText(server.name)
        }
        val etUrl = EditText(this).apply {
            hint = "服务器地址"
            setText(server.serverUrl)
        }
        val etUser = EditText(this).apply {
            hint = "Emby 用户名（填写后重新认证）"
            setText(server.username)
        }
        val etPass = EditText(this).apply {
            hint = "Emby 密码（可留空）"
        }

        layout.addView(etName)
        layout.addView(etUrl)
        layout.addView(etUser)
        layout.addView(etPass)

        AlertDialog.Builder(this)
            .setTitle("编辑服务器 · ${server.name}")
            .setView(layout)
            .setPositiveButton("保存") { _, _ ->
                val newName = etName.text.toString().trim()
                val rawUrl = etUrl.text.toString().trim()
                val newUser = etUser.text.toString().trim()
                val newPass = etPass.text.toString()

                if (rawUrl.isEmpty()) {
                    Toast.makeText(this, "服务器地址不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val normalizedBase = embyClient.normalizeBaseUrl(rawUrl)

                if (newUser.isNotEmpty()) {
                    Toast.makeText(this, "正在更新并验证账号...", Toast.LENGTH_SHORT).show()
                    Thread {
                        val auth = embyClient.authenticateByName(normalizedBase, newUser, newPass)
                        val updated = server.copy(
                            name = newName.ifBlank { auth.serverName }.ifBlank { normalizedBase },
                            serverUrl = normalizedBase,
                            username = newUser,
                            accessToken = if (auth.success) auth.accessToken else server.accessToken,
                            userId = if (auth.success) auth.userId else server.userId,
                            lastUsedText = if (auth.success) "已编辑并登录" else "已编辑"
                        )
                        serverStore.upsertServer(updated)
                        runOnUiThread {
                            if (browsedServer?.id == updated.id) browsedServer = updated
                            if (currentServer?.id == updated.id) currentServer = updated
                            renderServerCards()
                            renderAggregateView()
                            Toast.makeText(
                                this,
                                if (auth.success) "保存并认证成功" else "已保存（认证提示: ${auth.message}）",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }.start()
                } else {
                    val updated = server.copy(
                        name = newName.ifBlank { normalizedBase },
                        serverUrl = normalizedBase,
                        username = "",
                        lastUsedText = "已编辑"
                    )
                    serverStore.upsertServer(updated)
                    if (browsedServer?.id == updated.id) browsedServer = updated
                    if (currentServer?.id == updated.id) currentServer = updated
                    renderServerCards()
                    renderAggregateView()
                    Toast.makeText(this, "已保存修改", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAddIconDialog(server: SavedServer) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etIconUrl = EditText(this).apply {
            hint = "输入图标图片 URL（留空则走图标库自动匹配）"
            setText(server.customIconUrl)
        }
        val btnPickFromLib = Button(this).apply {
            text = "从已导入图标库选择"
            setOnClickListener {
                val entries = iconLibrary.getIcons()
                if (entries.isEmpty()) {
                    Toast.makeText(this@MainActivity, "图标库为空，请先在右上角或设置中导入图标库", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val labels = entries.map { "${it.name} (${it.url})" }.toTypedArray()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("选择图标")
                    .setItems(labels) { _, idx ->
                        etIconUrl.setText(entries[idx].url)
                    }
                    .show()
            }
        }
        layout.addView(etIconUrl)
        layout.addView(btnPickFromLib)

        AlertDialog.Builder(this)
            .setTitle("图标添加 · ${server.name}")
            .setView(layout)
            .setPositiveButton("确定") { _, _ ->
                val chosenUrl = etIconUrl.text.toString().trim()
                val updated = server.copy(customIconUrl = chosenUrl)
                serverStore.upsertServer(updated)
                if (browsedServer?.id == updated.id) browsedServer = updated
                if (currentServer?.id == updated.id) currentServer = updated
                renderServerCards()
                Toast.makeText(this, "已更新「${server.name}」图标设置", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDeleteServer(server: SavedServer) {
        AlertDialog.Builder(this)
            .setTitle("删除服务器")
            .setMessage("确定要删除「${server.name}」吗？")
            .setPositiveButton("删除") { _, _ ->
                serverStore.deleteServer(server.id)
                if (browsedServer?.id == server.id) {
                    browsedServer = null
                    browseStack.clear()
                    tvPageTitle.text = "服务器"
                    btnAddServer.visibility = if (currentTabIndex == 0 && !inPlayerMode) View.VISIBLE else View.GONE
                }
                if (currentServer?.id == server.id) {
                    currentServer = null
                }
                renderServerCards()
                renderAggregateView()
                Toast.makeText(this, "已删除「${server.name}」", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openServerBrowser(server: SavedServer) {
        if (server.accessToken.isBlank() || server.userId.isBlank()) {
            Toast.makeText(this, "该服务器尚未登录拿到 Token，请长按“编辑”登录后再浏览", Toast.LENGTH_SHORT).show()
            return
        }
        serverStore.setActiveServerId(server.id)
        browsedServer = server
        browseStack.clear()
        browseStack.addLast(BrowseStackEntry(title = server.name, parentId = null, isViewsRoot = true))
        btnAddServer.visibility = View.GONE
        tvPageTitle.text = server.name
        renderBrowseCurrentLevel()
    }

    private fun stepBackBrowse() {
        if (browseStack.size > 1) {
            browseStack.removeLast()
            tvPageTitle.text = browseStack.lastOrNull()?.title ?: browsedServer?.name ?: "服务器"
            renderBrowseCurrentLevel()
        } else {
            browsedServer = null
            browseStack.clear()
            tvPageTitle.text = "服务器"
            btnAddServer.visibility = if (currentTabIndex == 0 && !inPlayerMode) View.VISIBLE else View.GONE
            renderServerCards()
        }
    }

    private fun renderBrowseCurrentLevel() {
        val server = browsedServer ?: return
        val entry = browseStack.lastOrNull() ?: return
        serverCardContainer.removeAllViews()

        val backBtn = Button(this).apply {
            text = if (browseStack.size > 1) "← 返回上一级" else "← 返回服务器列表"
            setBackgroundColor(Color.parseColor("#27272A"))
            setTextColor(Color.WHITE)
            setOnClickListener { stepBackBrowse() }
        }
        serverCardContainer.addView(backBtn)

        val loadingTv = TextView(this).apply {
            text = "正在加载媒体内容..."
            setTextColor(Color.parseColor("#A1A1AA"))
            setPadding(12, 24, 12, 24)
        }
        serverCardContainer.addView(loadingTv)

        Thread {
            val items = if (entry.isViewsRoot) {
                embyClient.fetchViews(server.serverUrl, server.userId, server.accessToken)
            } else {
                embyClient.fetchItems(server.serverUrl, server.userId, server.accessToken, parentId = entry.parentId)
            }
            runOnUiThread {
                serverCardContainer.removeAllViews()
                serverCardContainer.addView(backBtn)

                if (items.isEmpty()) {
                    serverCardContainer.addView(
                        TextView(this).apply {
                            text = "该目录下暂无媒体条目"
                            setTextColor(Color.parseColor("#A1A1AA"))
                            setPadding(12, 24, 12, 24)
                        }
                    )
                    return@runOnUiThread
                }

                for (item in items) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setBackgroundColor(Color.parseColor("#18181B"))
                        setPadding(20, 18, 20, 18)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { setMargins(0, 14, 0, 0) }
                    }

                    val thumb = ImageView(this).apply {
                        layoutParams = LinearLayout.LayoutParams(96, 132)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(Color.parseColor("#27272A"))
                    }
                    val thumbUrl = embyClient.buildPrimaryImageUrl(
                        rawServerUrl = server.serverUrl,
                        itemId = item.id,
                        token = server.accessToken,
                        imageTag = item.primaryImageTag,
                        maxWidth = 240
                    )
                    loadImageIntoView(thumb, thumbUrl)

                    val infoCol = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = 20
                        }
                    }

                    val epPrefix = if (item.seasonNumber != null && item.episodeNumber != null && item.type.equals("Episode", true)) {
                        "S${item.seasonNumber}E${item.episodeNumber} · "
                    } else ""
                    val displayTitle = if (item.seriesName.isNotBlank() && item.type.equals("Episode", true)) {
                        "${item.seriesName} · $epPrefix${item.name}"
                    } else {
                        "$epPrefix${item.name}"
                    }

                    infoCol.addView(TextView(this).apply {
                        text = displayTitle
                        setTextColor(Color.WHITE)
                        textSize = 15f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                    })
                    infoCol.addView(TextView(this).apply {
                        val extra = if (item.yearText.isNotBlank()) " · ${item.yearText}" else ""
                        text = if (item.isPlayable) "点击播放 · ${item.type}$extra" else "展开 · ${item.type}$extra"
                        setTextColor(Color.parseColor("#A1A1AA"))
                        textSize = 12f
                    })

                    row.addView(thumb)
                    row.addView(infoCol)

                    row.setOnClickListener {
                        if (item.isPlayable) {
                            val streamUrl = buildStreamUrlForItem(server, item.id) ?: return@setOnClickListener
                            launchMedia(
                                url = streamUrl,
                                title = displayTitle,
                                itemId = item.id,
                                posterUrl = thumbUrl,
                                server = server
                            )
                        } else {
                            browseStack.addLast(
                                BrowseStackEntry(title = item.name, parentId = item.id, isViewsRoot = false)
                            )
                            tvPageTitle.text = item.name
                            renderBrowseCurrentLevel()
                        }
                    }

                    serverCardContainer.addView(row)
                }
            }
        }.start()
    }

    private fun buildStreamUrlForItem(server: SavedServer, itemId: String): String? {
        if (server.serverUrl.isBlank() || itemId.isBlank()) return null
        val base = embyClient.normalizeBaseUrl(server.serverUrl)
        val tokenQuery = if (server.accessToken.isNotBlank()) "&api_key=${android.net.Uri.encode(server.accessToken)}" else ""
        return "$base/emby/Videos/$itemId/stream?Static=true$tokenQuery"
    }

    private fun renderServerCards() {
        serverCardContainer.removeAllViews()
        val servers = serverStore.getServers()
        if (servers.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "还没有添加服务器，点右下角 + 添加一个吧"
                setTextColor(Color.parseColor("#A1A1AA"))
                setPadding(16, 32, 16, 32)
            }
            serverCardContainer.addView(emptyTv)
            return
        }

        for (server in servers) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor("#18181B"))
                setPadding(24, 24, 24, 24)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, 18) }
                layoutParams = lp
            }

            val iconView = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(96, 96)
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#27272A"))
            }
            bindServerIcon(iconView, server)

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = 24
                }
            }

            val nameTv = TextView(this).apply {
                text = server.name
                setTextColor(Color.WHITE)
                textSize = 16f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }

            val metaTv = TextView(this).apply {
                val authTag = if (server.accessToken.isNotBlank()) "Token已就绪" else "未登录Token"
                text = "${server.username.ifBlank { "Emby" }} · $authTag · ${server.lastUsedText}"
                setTextColor(Color.parseColor("#A1A1AA"))
                textSize = 12f
            }

            textCol.addView(nameTv)
            textCol.addView(metaTv)
            card.addView(iconView)
            card.addView(textCol)

            card.setOnClickListener {
                openServerBrowser(server)
            }

            card.setOnLongClickListener {
                showServerLongPressMenu(server)
                true
            }

            serverCardContainer.addView(card)
        }
    }

    private fun renderAggregateView() {
        aggregateContainer.removeAllViews()
        val servers = serverStore.getServers().filter {
            it.serverUrl.isNotBlank() && it.accessToken.isNotBlank() && it.userId.isNotBlank()
        }

        val header = TextView(this).apply {
            text = "聚合视界 · 正在汇总 ${servers.size} 个已登录服务器片单..."
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 8, 0, 12)
        }
        aggregateContainer.addView(header)

        if (servers.isEmpty()) {
            aggregateContainer.addView(
                TextView(this).apply {
                    text = "暂无已登录服务器，先在“服务器”页添加并登录 Emby 账号"
                    setTextColor(Color.parseColor("#A1A1AA"))
                }
            )
            return
        }

        Thread {
            val aggregated = mutableListOf<Pair<SavedServer, EmbyMediaItem>>()
            for (s in servers) {
                val items = embyClient.fetchItems(s.serverUrl, s.userId, s.accessToken, parentId = null, limit = 25)
                for (m in items.filter { it.isPlayable }) {
                    aggregated.add(s to m)
                }
            }
            runOnUiThread {
                if (currentTabIndex != 1) return@runOnUiThread
                aggregateContainer.removeAllViews()
                aggregateContainer.addView(TextView(this).apply {
                    text = "聚合视界 · 共 ${aggregated.size} 部可播放影片/剧集"
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, 8, 0, 12)
                })

                if (aggregated.isEmpty()) {
                    aggregateContainer.addView(TextView(this).apply {
                        text = "未拉取到可播放影片或剧集"
                        setTextColor(Color.parseColor("#A1A1AA"))
                    })
                    return@runOnUiThread
                }

                for ((srv, media) in aggregated) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setBackgroundColor(Color.parseColor("#18181B"))
                        setPadding(20, 16, 20, 16)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { setMargins(0, 0, 0, 14) }
                    }
                    val posterUrl = embyClient.buildPrimaryImageUrl(
                        rawServerUrl = srv.serverUrl,
                        itemId = media.id,
                        token = srv.accessToken,
                        imageTag = media.primaryImageTag,
                        maxWidth = 240
                    )
                    val thumb = ImageView(this).apply {
                        layoutParams = LinearLayout.LayoutParams(88, 124)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(Color.parseColor("#27272A"))
                    }
                    loadImageIntoView(thumb, posterUrl)

                    val titleText = if (media.seriesName.isNotBlank() && media.type.equals("Episode", true)) {
                        "${media.seriesName} · ${media.name}"
                    } else {
                        media.name
                    }

                    val col = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = 18
                        }
                    }
                    col.addView(TextView(this).apply {
                        text = titleText
                        setTextColor(Color.WHITE)
                        textSize = 14f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                    })
                    col.addView(TextView(this).apply {
                        text = "来源: ${srv.name} · ${media.type}"
                        setTextColor(Color.parseColor("#A1A1AA"))
                        textSize = 12f
                    })

                    row.addView(thumb)
                    row.addView(col)

                    row.setOnClickListener {
                        val streamUrl = buildStreamUrlForItem(srv, media.id) ?: return@setOnClickListener
                        launchMedia(streamUrl, titleText, media.id, posterUrl, srv)
                    }
                    aggregateContainer.addView(row)
                }
            }
        }.start()
    }

    private fun loadImageIntoView(targetView: ImageView, imageUrl: String) {
        if (imageUrl.isBlank()) return
        val cached = iconLibrary.loadCachedBitmap(imageUrl)
        if (cached != null) {
            targetView.setImageBitmap(cached)
            return
        }
        Thread {
            runCatching {
                val req = Request.Builder().url(imageUrl).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val bytes = resp.body?.bytes() ?: return@use
                    val bmp = iconLibrary.saveBitmapToCache(imageUrl, bytes) ?: return@use
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) targetView.setImageBitmap(bmp)
                    }
                }
            }
        }.start()
    }

    private fun bindServerIcon(targetView: ImageView, server: SavedServer) {
        val iconUrl = iconLibrary.findIconUrlForServer(server.name, server.customIconUrl) ?: return
        loadImageIntoView(targetView, iconUrl)
    }

    private fun launchMedia(
        url: String,
        title: String,
        itemId: String,
        posterUrl: String = "",
        server: SavedServer?
    ) {
        currentUrl = url
        currentItemId = itemId
        currentPosterUrl = posterUrl
        currentServer = server
        isPausedByUser = false
        btnPlayPause.text = "暂停"
        tvTitle.text = title
        tvStatus.text = "正在加载..."
        enterPlayerMode()
        if (posterUrl.isNotBlank()) {
            loadImageIntoView(ivPoster, posterUrl)
        }

        Thread {
            var resumeMs = 0L
            if (server != null && server.accessToken.isNotBlank() && server.userId.isNotBlank() && itemId.isNotBlank()) {
                resumeMs = embyClient.fetchResumePositionMs(
                    rawServerUrl = server.serverUrl,
                    userId = server.userId,
                    token = server.accessToken,
                    itemId = itemId
                )
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (useMpv) {
                    startMpv(resumeMs / 1000.0)
                } else {
                    releaseExo()
                    startExo(resumeMs)
                }
            }
        }.start()
    }

    private fun reportCurrentProgress(stopped: Boolean) {
        val srv = currentServer ?: return
        if (srv.accessToken.isBlank() || currentItemId.isBlank()) return
        val posMs = getCurrentPositionMs()
        val paused = isPausedByUser
        Thread {
            embyClient.reportProgress(
                rawServerUrl = srv.serverUrl,
                token = srv.accessToken,
                itemId = currentItemId,
                positionMs = posMs,
                isPaused = paused,
                stopped = stopped
            )
        }.start()
    }

    private fun enterPlayerMode() {
        inPlayerMode = true
        mainShell.visibility = View.GONE
        btnAddServer.visibility = View.GONE
        playerStage.visibility = View.VISIBLE
        isLocked = false
        btnUnlock.visibility = View.GONE
        setControlsVisible(true)
        updateEngineBadge()
        resetHideTimer()
    }

    private fun exitPlayerToMain() {
        inPlayerMode = false
        releaseExo()
        stopMpvPlayback()
        playerStage.visibility = View.GONE
        mainShell.visibility = View.VISIBLE
        switchTab(currentTabIndex)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        var startX = 0f
        var startY = 0f
        var mode = 0
        var startBrightness = 0.5f
        var startVolume = 0
        var startPosMs = 0L
        var pendingSeekMs = 0L

        gestureOverlay.setOnTouchListener { _, event ->
            if (isLocked) {
                if (event.action == MotionEvent.ACTION_UP) {
                    btnUnlock.visibility =
                        if (btnUnlock.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }
                return@setOnTouchListener true
            }

            val width = gestureOverlay.width.coerceAtLeast(1)
            val height = gestureOverlay.height.coerceAtLeast(1)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    mode = 0
                    startBrightness = window.attributes.screenBrightness.let { if (it < 0f) 0.5f else it }
                    startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    startPosMs = getCurrentPositionMs()
                    pendingSeekMs = startPosMs
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - startX
                    val dy = event.y - startY

                    if (mode == 0 && (abs(dx) > 28f || abs(dy) > 28f)) {
                        mode = if (abs(dx) > abs(dy)) 3 else if (startX < width * 0.5f) 1 else 2
                    }

                    when (mode) {
                        1 -> {
                            val delta = (-dy / (height * 0.6f))
                            val nextBrightness = (startBrightness + delta).coerceIn(0.05f, 1.0f)
                            val attrs = window.attributes
                            attrs.screenBrightness = nextBrightness
                            window.attributes = attrs
                            showCenterHint("亮度 ${(nextBrightness * 100).toInt()}%")
                        }

                        2 -> {
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val deltaVol = ((-dy / (height * 0.6f)) * maxVol).toInt()
                            val nextVol = (startVolume + deltaVol).coerceIn(0, maxVol)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                            showCenterHint("音量 ${(nextVol * 100) / maxVol}%")
                        }

                        3 -> {
                            val duration = getDurationMs().coerceAtLeast(10_000L)
                            val deltaMs = ((dx / width) * 90_000L).toLong()
                            pendingSeekMs = (startPosMs + deltaMs).coerceIn(0L, duration)
                            val sign = if (deltaMs >= 0) "+" else ""
                            showCenterHint("${formatTime(pendingSeekMs)} (${sign}${deltaMs / 1000}s)")
                        }
                    }
                }

                MotionEvent.ACTION_UP -> {
                    if (mode == 3) {
                        seekToMs(pendingSeekMs)
                        reportCurrentProgress(stopped = false)
                    } else if (mode == 0) {
                        setControlsVisible(!isControlsVisible)
                        if (isControlsVisible) resetHideTimer()
                    }
                    tvGestureHint.visibility = View.GONE
                    mode = 0
                }
            }
            true
        }
    }

    private fun setControlsVisible(visible: Boolean) {
        isControlsVisible = visible
        val vis = if (visible) View.VISIBLE else View.GONE
        topBar.visibility = vis
        bottomBar.visibility = vis
        if (!visible) uiHandler.removeCallbacks(hideControlsRunnable)
    }

    private fun resetHideTimer() {
        uiHandler.removeCallbacks(hideControlsRunnable)
        if (isControlsVisible && !isLocked && inPlayerMode) {
            uiHandler.postDelayed(hideControlsRunnable, 4000L)
        }
    }

    private fun showCenterHint(text: String) {
        tvGestureHint.text = text
        tvGestureHint.visibility = View.VISIBLE
    }

    private fun updateEngineBadge() {
        btnSwitchEngine.text = if (useMpv) "mpv" else "Exo"
        tvStatus.text = if (useMpv) "内核: mpv" else "内核: ExoPlayer"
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
                    playbackParameters = PlaybackParameters(speeds[speedIndex])
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) {
                            tvStatus.text = "Exo 播放失败"
                            Toast.makeText(
                                this@MainActivity,
                                "Exo 播放失败: ${error.errorCodeName}",
                                Toast.LENGTH_LONG
                            ).show()
                        }

                        override fun onPlaybackStateChanged(playbackState: Int) {
                            when (playbackState) {
                                Player.STATE_BUFFERING -> tvStatus.text = "Exo 缓冲中..."
                                Player.STATE_READY -> tvStatus.text = "播放中 · ExoPlayer"
                                Player.STATE_ENDED -> {
                                    tvStatus.text = "播放结束 · ExoPlayer"
                                    btnPlayPause.text = "重播"
                                    isPausedByUser = true
                                    reportCurrentProgress(stopped = true)
                                }
                            }
                        }
                    })
                    setMediaItem(MediaItem.fromUri(currentUrl))
                    prepare()
                    if (startPosMs > 0L) seekTo(startPosMs)
                    playWhenReady = !isPausedByUser
                }
            exoPlayerView.player = exoPlayer
        } catch (e: Exception) {
            tvStatus.text = "Exo 启动异常"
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
                    runCatching { mpv?.setPropertyString("android-surface-size", "${width}x${height}") }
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
        runCatching {
            instance.setPropertyString("speed", speeds[speedIndex].toString())
            if (isPausedByUser) instance.setPropertyString("pause", "yes")
        }
        if (startSec > 0.5) {
            instance.command("seek", startSec.toString(), "absolute")
        }
        tvStatus.text = "播放中 · mpv"
    }

    private fun pausePlayback() {
        isPausedByUser = true
        btnPlayPause.text = "继续"
        if (useMpv) {
            runCatching { mpv?.setPropertyString("pause", "yes") }
            tvStatus.text = "已暂停 · mpv"
        } else {
            exoPlayer?.pause()
            tvStatus.text = "已暂停 · ExoPlayer"
        }
        reportCurrentProgress(stopped = false)
    }

    private fun resumePlayback() {
        isPausedByUser = false
        btnPlayPause.text = "暂停"
        if (useMpv) {
            runCatching { mpv?.setPropertyString("pause", "no") }
            tvStatus.text = "播放中 · mpv"
        } else {
            exoPlayer?.play()
            tvStatus.text = "播放中 · ExoPlayer"
        }
        reportCurrentProgress(stopped = false)
    }

    private fun applySpeed(speed: Float) {
        if (useMpv) {
            runCatching { mpv?.setPropertyString("speed", speed.toString()) }
        } else {
            exoPlayer?.playbackParameters = PlaybackParameters(speed)
        }
    }

    private fun seekToMs(targetMs: Long) {
        val safeMs = targetMs.coerceAtLeast(0L)
        if (useMpv) {
            runCatching { mpv?.command("seek", (safeMs / 1000.0).toString(), "absolute") }
        } else {
            exoPlayer?.seekTo(safeMs)
        }
        refreshProgressUi()
    }

    private fun getCurrentPositionMs(): Long {
        return if (useMpv) {
            if (!mpvInitialized) 0L
            else {
                val sec = runCatching {
                    val raw: Any? = mpv?.prop?.get<Any>("time-pos")
                    when (raw) {
                        is Double -> raw
                        is Number -> raw.toDouble()
                        is String -> raw.toDoubleOrNull() ?: 0.0
                        else -> 0.0
                    }
                }.getOrDefault(0.0)
                (sec * 1000).toLong()
            }
        } else {
            exoPlayer?.currentPosition ?: 0L
        }
    }

    private fun getDurationMs(): Long {
        return if (useMpv) {
            if (!mpvInitialized) 0L
            else {
                val sec = runCatching {
                    val raw: Any? = mpv?.prop?.get<Any>("duration")
                    when (raw) {
                        is Double -> raw
                        is Number -> raw.toDouble()
                        is String -> raw.toDoubleOrNull() ?: 0.0
                        else -> 0.0
                    }
                }.getOrDefault(0.0)
                (sec * 1000).toLong()
            }
        } else {
            val dur = exoPlayer?.duration ?: 0L
            if (dur > 0L) dur else 0L
        }
    }

    private fun refreshProgressUi() {
        if (isSeekingByUser) return
        val cur = getCurrentPositionMs()
        val dur = getDurationMs()
        tvCurrentTime.text = formatTime(cur)
        tvDuration.text = formatTime(dur)
        if (dur > 0L) {
            seekBar.progress = ((cur * 1000L) / dur).toInt().coerceIn(0, 1000)
        } else {
            seekBar.progress = 0
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    private fun stopMpvPlayback() {
        if (mpvInitialized) {
            runCatching { mpv?.command("stop") }
        }
    }

    override fun onDestroy() {
        reportCurrentProgress(stopped = true)
        uiHandler.removeCallbacks(progressTickRunnable)
        uiHandler.removeCallbacks(hideControlsRunnable)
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
