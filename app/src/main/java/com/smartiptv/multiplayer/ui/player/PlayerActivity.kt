package com.smartiptv.multiplayer.ui.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.data.db.ChannelEntity
import com.smartiptv.multiplayer.data.repo.ItemType
import com.smartiptv.multiplayer.databinding.ActivityPlayerBinding
import com.smartiptv.multiplayer.player.PlayItem
import com.smartiptv.multiplayer.player.PlaybackState
import com.smartiptv.multiplayer.player.PlayerManager
import com.smartiptv.multiplayer.ui.common.Fmt
import com.smartiptv.multiplayer.ui.common.Images
import com.smartiptv.multiplayer.ui.common.toast
import com.smartiptv.multiplayer.ui.common.visible
import com.smartiptv.multiplayer.ui.drm.DrmReportActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Full-screen player. Remote: ▲▼/CH± zap, digits = channel number,
 * OK = controls, MENU/Options = tracks, aspect, stats, DRM report, BACK = exit.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity(), PlayerManager.Listener {

    private lateinit var b: ActivityPlayerBinding
    private val pm get() = ServiceLocator.player
    private val content get() = ServiceLocator.content
    private val main = Handler(Looper.getMainLooper())
    private var zapList: List<ChannelEntity> = emptyList()
    private var channel: ChannelEntity? = null
    private var item: PlayItem? = null
    private var numberBuffer = ""
    private var progressJob: Job? = null
    private var aspectIndex = 0
    private val aspects = listOf("fit", "fill", "zoom", "16_9", "4_3")
    private lateinit var captions: CaptionController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()
        b.playerView.player = pm.player
        aspectIndex = aspects.indexOf(ServiceLocator.settings.aspectRatio).coerceAtLeast(0)
        applyAspect()
        b.btnOptions.setOnClickListener { showOptions() }
        captions = CaptionController(this, b).also { it.attach() }
        b.btnRetry.setOnClickListener { pm.retryNow() }
        b.btnDrm.setOnClickListener { openDrmReport() }
        b.playerView.setControllerVisibilityListener(androidx.media3.ui.PlayerView.ControllerVisibilityListener { v ->
            b.info.visible(v == View.VISIBLE || channel != null && infoPinned)
        })
        lifecycleScope.launch { start(intent) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        lifecycleScope.launch { start(intent) }
    }

    private suspend fun start(i: Intent) {
        val type = i.getStringExtra(EXTRA_TYPE) ?: return finish()
        val key = i.getStringExtra(EXTRA_KEY) ?: return finish()
        try {
            when (type) {
                ItemType.CHANNEL -> {
                    val ch = content.channel(key) ?: return finish()
                    zapList = content.channels(i.getStringExtra(EXTRA_GROUP).orEmpty(), i.getStringExtra(EXTRA_QUERY).orEmpty()).first()
                    playChannel(ch)
                }
                "CATCHUP" -> {
                    val ch = content.channel(key) ?: return finish()
                    channel = ch
                    val it = ServiceLocator.resolver.catchup(ch, i.getStringExtra(EXTRA_URL).orEmpty(), i.getStringExtra(EXTRA_TITLE).orEmpty())
                    startItem(it)
                }
                ItemType.MOVIE -> {
                    val m = content.movie(key) ?: return finish()
                    val resume = if (i.getBooleanExtra(EXTRA_FROM_START, false)) 0 else content.historyFor(ItemType.MOVIE, key)?.positionMs ?: 0
                    startItem(ServiceLocator.resolver.movie(m, resume))
                }
                ItemType.EPISODE -> {
                    val e = content.episode(key) ?: return finish()
                    val resume = if (i.getBooleanExtra(EXTRA_FROM_START, false)) 0 else content.historyFor(ItemType.EPISODE, key)?.positionMs ?: 0
                    startItem(ServiceLocator.resolver.episode(e, i.getStringExtra(EXTRA_TITLE).orEmpty(), resume))
                }
            }
        } catch (e: Exception) {
            showStatus(e.message ?: getString(R.string.error_prefix, e.javaClass.simpleName), error = true)
        }
    }

    private suspend fun playChannel(ch: ChannelEntity) {
        channel = ch
        b.number.text = ch.number.takeIf { it > 0 }?.toString().orEmpty()
        b.title.text = ch.name
        Images.load(b.logo, ch.logoUrl, ch.name)
        showInfo()
        loadNowNext(ch)
        val current = pm.current
        if (current?.key == ch.uid && pm.state !is PlaybackState.Failed && pm.state !is PlaybackState.Idle) {
            item = current // already playing in the preview: continue seamlessly
        } else {
            startItem(ServiceLocator.resolver.channel(ch))
        }
        content.recordHistory(ItemType.CHANNEL, ch.uid, ch.name, ch.logoUrl, 0, 0)
    }

    private fun startItem(it: PlayItem) {
        item = it
        captions.reset()
        if (channel == null || it.itemType != ItemType.CHANNEL) {
            b.number.text = ""
            b.title.text = it.title
            b.now.text = it.subtitle
            b.next.text = ""
            Images.load(b.logo, it.artworkUrl, it.title)
        }
        if (ServiceLocator.settings.playerChoice == "external") { openExternal(it); return }
        pm.play(it)
        trackProgress()
    }

    private suspend fun loadNowNext(ch: ChannelEntity) {
        val np = ServiceLocator.epg.nowNext(ch.playlistId, ch.epgChannelId)
        b.now.text = np.getOrNull(0)?.let { "${getString(R.string.now)}: ${it.title} (${Fmt.range(it.startMs, it.stopMs)})" } ?: getString(R.string.no_epg)
        b.next.text = np.getOrNull(1)?.let { "${getString(R.string.next)}: ${it.title} (${Fmt.time(it.startMs)})" }.orEmpty()
    }

    /** Saves VOD position every 10 s for "resume watching". */
    private fun trackProgress() {
        progressJob?.cancel()
        val it = item ?: return
        if (it.isLive) return
        progressJob = lifecycleScope.launch {
            while (isActive) { delay(10_000); savePosition() }
        }
    }

    private suspend fun savePosition() {
        val it = item ?: return
        if (it.isLive || it.itemType == "CATCHUP") return
        val p = pm.player
        val dur = p.duration.takeIf { d -> d > 0 } ?: 0
        val pos = p.currentPosition
        val finished = dur > 0 && pos > dur - 60_000
        content.recordHistory(it.itemType, it.key, it.title, it.artworkUrl, if (finished) 0 else pos, dur)
    }

    // ---- Remote control -----------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        val controllerVisible = b.playerView.isControllerFullyVisible
        when (event.keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { zap(+1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { zap(-1); return true }
            KeyEvent.KEYCODE_DPAD_UP -> if (!controllerVisible && channel != null) { zap(+1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (!controllerVisible && channel != null) { zap(-1); return true }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> { showOptions(); return true }
            KeyEvent.KEYCODE_LAST_CHANNEL -> { pm.goLive(); return true }
            KeyEvent.KEYCODE_CAPTIONS -> { captions.showMenu(); return true }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> if (channel != null && ServiceLocator.settings.zapNumberEntry) {
                numberDigit(event.keyCode - KeyEvent.KEYCODE_0); return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (!controllerVisible) {
                b.playerView.showController(); showInfo(); return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun zap(delta: Int) {
        val list = zapList.ifEmpty { return }
        val idx = list.indexOfFirst { it.uid == channel?.uid }
        var next = idx + delta
        if (next !in list.indices) {
            if (!ServiceLocator.settings.zapWrap) return
            next = (next + list.size) % list.size
        }
        lifecycleScope.launch { playChannel(list[next]) }
    }

    private fun numberDigit(d: Int) {
        numberBuffer = (numberBuffer + d).takeLast(4)
        b.numberEntry.text = numberBuffer
        b.numberEntry.visible(true)
        main.removeCallbacks(numberCommit)
        main.postDelayed(numberCommit, 1500)
    }

    private val numberCommit = Runnable {
        val n = numberBuffer.toIntOrNull()
        numberBuffer = ""
        b.numberEntry.visible(false)
        if (n != null) lifecycleScope.launch {
            val ch = zapList.firstOrNull { it.number == n } ?: content.channelByNumber(n)
            if (ch != null) playChannel(ch) else toast(getString(R.string.channel_number, n) + " ?")
        }
    }

    private var infoPinned = false
    private val hideInfo = Runnable { infoPinned = false; if (!b.playerView.isControllerFullyVisible) b.info.visible(false) }

    private fun showInfo() {
        infoPinned = true
        b.info.visible(true)
        main.removeCallbacks(hideInfo)
        main.postDelayed(hideInfo, 4500)
    }

    // ---- Options: tracks, aspect, stats, DRM ------------------------------------------

    private fun showOptions() {
        val fav = channel != null
        val labels = mutableListOf(getString(R.string.captions), getString(R.string.audio), getString(R.string.subtitles), getString(R.string.quality),
            getString(R.string.aspect) + " (" + aspects[aspectIndex] + ")", getString(R.string.stats), getString(R.string.drm_report))
        if (item?.isLive == true) labels += getString(R.string.go_live)
        if (fav) labels += getString(R.string.favorite)
        AlertDialog.Builder(this).setTitle(R.string.options).setItems(labels.toTypedArray()) { _, w ->
            when (labels[w]) {
                getString(R.string.captions) -> captions.showMenu()
                getString(R.string.audio) -> pickTrack(C.TRACK_TYPE_AUDIO, R.string.audio)
                getString(R.string.subtitles) -> pickTrack(C.TRACK_TYPE_TEXT, R.string.subtitles)
                getString(R.string.quality) -> pickTrack(C.TRACK_TYPE_VIDEO, R.string.quality)
                getString(R.string.stats) -> showStats()
                getString(R.string.drm_report) -> openDrmReport()
                getString(R.string.go_live) -> pm.goLive()
                getString(R.string.favorite) -> channel?.let { ch -> lifecycleScope.launch {
                    val on = content.toggleFavorite(ItemType.CHANNEL, ch.uid, ch.name, ch.logoUrl)
                    toast(getString(if (on) R.string.favorite else R.string.unfavorite))
                } }
                else -> { aspectIndex = (aspectIndex + 1) % aspects.size; applyAspect() }
            }
        }.show()
    }

    private fun pickTrack(type: Int, title: Int) {
        val opts = pm.trackOptions(type)
        if (opts.isEmpty()) { toast(getString(R.string.empty)); return }
        val labels = (if (type == C.TRACK_TYPE_VIDEO) listOf(getString(R.string.auto)) else emptyList()) + opts.map { it.label }
        AlertDialog.Builder(this).setTitle(title).setItems(labels.toTypedArray()) { _, w ->
            if (type == C.TRACK_TYPE_VIDEO && w == 0) {
                pm.player.trackSelectionParameters = pm.player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
            } else pm.selectTrack(type, opts[if (type == C.TRACK_TYPE_VIDEO) w - 1 else w])
        }.show()
    }

    private fun applyAspect() {
        val v = b.playerView
        when (aspects[aspectIndex]) {
            "fill" -> v.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            "zoom" -> v.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else -> v.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        val frame = v.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
        when (aspects[aspectIndex]) {
            "16_9" -> frame?.setAspectRatio(16f / 9f)
            "4_3" -> frame?.setAspectRatio(4f / 3f)
        }
    }

    private fun showStats() {
        val s = pm.stats
        val it = item
        val msg = buildString {
            appendLine("Type: ${it?.type}  Live: ${it?.isLive}")
            appendLine("Video: ${s.videoFormat.ifEmpty { "-" }}")
            appendLine("Bandwidth: ${s.bitrateKbps} kbps")
            appendLine("Startup: ${s.startupMs} ms")
            appendLine("Rebuffers: ${s.rebuffers}  Dropped frames: ${s.droppedFrames}  Errors: ${s.errors}")
            appendLine("DRM: ${it?.drmScheme}")
        }
        AlertDialog.Builder(this).setTitle(R.string.stats).setMessage(msg).setPositiveButton(R.string.ok, null).show()
    }

    private fun openDrmReport() {
        val it = item ?: return
        startActivity(Intent(this, DrmReportActivity::class.java)
            .putExtra(DrmReportActivity.EXTRA_URL, it.url).putExtra(DrmReportActivity.EXTRA_LICENSE, it.licenseUrl)
            .putExtra(DrmReportActivity.EXTRA_SCHEME, it.drmScheme.name))
    }

    private fun openExternal(it: PlayItem) {
        val mime = when (it.type) {
            com.smartiptv.multiplayer.model.StreamType.HLS -> "application/x-mpegURL"
            com.smartiptv.multiplayer.model.StreamType.DASH -> "application/dash+xml"
            else -> "video/*"
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse(it.url), mime).putExtra("title", it.title))
            finish()
        } catch (_: Exception) {
            toast("No external player installed; using the built-in player.")
            pm.play(it)
        }
    }

    // ---- State ---------------------------------------------------------------------

    override fun onState(state: PlaybackState) {
        when (state) {
            is PlaybackState.Failed -> showStatus(state.message, error = true)
            is PlaybackState.Retrying -> showStatus(getString(R.string.retrying, state.attempt, state.max), error = false)
            else -> b.statusBox.visible(false)
        }
    }

    private fun showStatus(msg: String, error: Boolean) {
        b.status.text = msg
        b.btnRetry.visible(error)
        b.btnDrm.visible(error && (item?.drmScheme?.name ?: "NONE") != "NONE" || msg.contains("DRM", true) || msg.contains("codec", true))
        b.statusBox.visible(true)
        if (error) b.btnRetry.requestFocus()
    }

    override fun onStart() {
        super.onStart()
        pm.addListener(this)
        b.playerView.player = pm.player
        captions.onStart()
    }

    override fun onStop() {
        super.onStop()
        pm.removeListener(this)
        captions.onStop()
        lifecycleScope.launch { savePosition() }
        progressJob?.cancel()
        // VOD is paused when leaving; live keeps the pipeline so the preview can continue.
        if (item?.isLive == false) pm.player.pause()
        b.playerView.player = null
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    }

    companion object {
        const val EXTRA_TYPE = "type"
        const val EXTRA_KEY = "key"
        const val EXTRA_GROUP = "group"
        const val EXTRA_QUERY = "query"
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_FROM_START = "from_start"

        fun channel(ctx: Context, uid: String, group: String = "", query: String = "") =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_TYPE, ItemType.CHANNEL)
                .putExtra(EXTRA_KEY, uid).putExtra(EXTRA_GROUP, group).putExtra(EXTRA_QUERY, query))

        fun movie(ctx: Context, uid: String, fromStart: Boolean = false) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_TYPE, ItemType.MOVIE).putExtra(EXTRA_KEY, uid)
                .putExtra(EXTRA_FROM_START, fromStart))

        fun episode(ctx: Context, uid: String, seriesName: String, fromStart: Boolean = false) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_TYPE, ItemType.EPISODE).putExtra(EXTRA_KEY, uid)
                .putExtra(EXTRA_TITLE, seriesName).putExtra(EXTRA_FROM_START, fromStart))

        fun catchup(ctx: Context, channelUid: String, url: String, title: String) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_TYPE, "CATCHUP").putExtra(EXTRA_KEY, channelUid)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, title))

        @Suppress("unused") fun finishAll(a: Activity) = a.finish()
    }
}
