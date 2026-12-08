package com.smartiptv.multiplayer.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.core.Http
import com.smartiptv.multiplayer.core.Settings
import com.smartiptv.multiplayer.model.DrmScheme
import com.smartiptv.multiplayer.model.StreamType
import java.util.concurrent.CopyOnWriteArraySet

/** Everything the player needs to start one item. URL is already resolved. */
data class PlayItem(
    val key: String,
    /** CHANNEL | MOVIE | EPISODE | RADIO | CATCHUP */
    val itemType: String,
    val title: String,
    val url: String,
    val type: StreamType = StreamType.UNKNOWN,
    val userAgent: String = "",
    val headers: Map<String, String> = emptyMap(),
    val drmScheme: DrmScheme = DrmScheme.NONE,
    val licenseUrl: String = "",
    val licenseHeaders: Map<String, String> = emptyMap(),
    val isLive: Boolean = true,
    val startPositionMs: Long = 0,
    val artworkUrl: String = "",
    val subtitle: String = "",
)

/** Playback state exposed to the UI. */
sealed class PlaybackState {
    object Idle : PlaybackState()
    object Preparing : PlaybackState()
    object Buffering : PlaybackState()
    object Playing : PlaybackState()
    object Paused : PlaybackState()
    data class Retrying(val attempt: Int, val max: Int, val reason: String) : PlaybackState()
    /** [health]: HealthStatus name to record for the stream, or "" when the failure is the device's (codec). */
    data class Failed(val message: String, val code: Int, val health: String = "OFFLINE") : PlaybackState()
    object Ended : PlaybackState()
}

data class PlaybackStats(
    var startupMs: Long = 0,
    var rebuffers: Int = 0,
    var droppedFrames: Int = 0,
    var bitrateKbps: Int = 0,
    var videoFormat: String = "",
    var errors: Int = 0,
)

/**
 * Single reusable ExoPlayer for the whole app (spec §6). The Live TV preview,
 * the full-screen player and background radio all attach to this instance,
 * so there is never more than one decoder pipeline.
 */
@OptIn(UnstableApi::class)
class PlayerManager(
    private val context: Context,
    private val settings: Settings,
    /** Pass-through processor that feeds live captions; never alters the sound. */
    private val audioTap: AudioProcessor? = null,
) {

    interface Listener {
        fun onState(state: PlaybackState) {}
        fun onTracksChanged(tracks: Tracks) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private var _player: ExoPlayer? = null
    var current: PlayItem? = null
        private set
    var state: PlaybackState = PlaybackState.Idle
        private set
    val stats = PlaybackStats()
    private var retryAttempt = 0
    private val maxRetries = 5
    private var prepareStartedAt = 0L
    private var pendingRetry: Runnable? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    val player: ExoPlayer get() = _player ?: build().also { _player = it }
    val isCreated get() = _player != null

    fun addListener(l: Listener) { listeners += l; l.onState(state) }
    fun removeListener(l: Listener) { listeners -= l }

    private fun emit(s: PlaybackState) {
        state = s
        main.post { listeners.forEach { it.onState(s) } }
    }

    private fun loadControl(): DefaultLoadControl {
        // Conservative buffers for 2 GB TV boxes; "high" for unstable networks.
        val (min, max, play, rebuf) = when (settings.bufferProfile) {
            "low" -> listOf(5_000, 15_000, 1_000, 2_000)
            "high" -> listOf(20_000, 60_000, 2_500, 5_000)
            else -> listOf(10_000, 30_000, 1_500, 3_000)
        }
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(min, max, play, rebuf)
            .setTargetBufferBytes(if (settings.bufferProfile == "high") 48 * 1024 * 1024 else 24 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
    }

    private fun build(): ExoPlayer {
        val tap = audioTap
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(ctx: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? =
                if (tap == null) super.buildAudioSink(ctx, enableFloatOutput, enableAudioTrackPlaybackParams)
                else DefaultAudioSink.Builder(ctx)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(tap))
                    .build()
        }
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        if (settings.decoderMode == "prefer_software") {
            renderers.setMediaCodecSelector { mime, secure, tunneling ->
                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                    .sortedBy { info -> if (info.softwareOnly || info.name.startsWith("OMX.google.") || info.name.startsWith("c2.android.")) 0 else 1 }
            }
        }
        val selector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setPreferredAudioLanguage(settings.audioLanguage.ifEmpty { null })
                .setPreferredTextLanguage(settings.subtitleLanguage.ifEmpty { null })
                .setExceedRendererCapabilitiesIfNecessary(true)
                .build()
        }
        val p = ExoPlayer.Builder(context, renderers)
            .setLoadControl(loadControl())
            .setTrackSelector(selector)
            .setHandleAudioBecomingNoisy(true)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                when (s) {
                    Player.STATE_BUFFERING -> if (state is PlaybackState.Playing) { stats.rebuffers++; emit(PlaybackState.Buffering) }
                        else if (state !is PlaybackState.Retrying) emit(PlaybackState.Buffering)
                    Player.STATE_READY -> {
                        if (prepareStartedAt > 0) { stats.startupMs = System.currentTimeMillis() - prepareStartedAt; prepareStartedAt = 0 }
                        retryAttempt = 0
                        emit(if (p.playWhenReady) PlaybackState.Playing else PlaybackState.Paused)
                    }
                    Player.STATE_ENDED -> if (current?.isLive == true) scheduleRetry("Live stream ended") else emit(PlaybackState.Ended)
                    Player.STATE_IDLE -> Unit
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (p.playbackState == Player.STATE_READY) emit(if (isPlaying) PlaybackState.Playing else PlaybackState.Paused)
            }
            override fun onPlayerError(error: PlaybackException) = handleError(error)
            override fun onTracksChanged(tracks: Tracks) { main.post { listeners.forEach { it.onTracksChanged(tracks) } } }
        })
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onDroppedVideoFrames(t: AnalyticsListener.EventTime, count: Int, elapsed: Long) { stats.droppedFrames += count }
            override fun onBandwidthEstimate(t: AnalyticsListener.EventTime, loadMs: Int, bytes: Long, bitrate: Long) {
                stats.bitrateKbps = (bitrate / 1000).toInt()
            }
            override fun onVideoInputFormatChanged(t: AnalyticsListener.EventTime, f: androidx.media3.common.Format,
                                                   r: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                stats.videoFormat = "${f.width}x${f.height} ${f.sampleMimeType.orEmpty().substringAfter('/')} ${f.bitrate / 1000}kbps"
            }
        })
        registerNetworkCallback()
        return p
    }

    private fun mimeFor(t: StreamType): String? = when (t) {
        StreamType.HLS -> MimeTypes.APPLICATION_M3U8
        StreamType.DASH -> MimeTypes.APPLICATION_MPD
        StreamType.MPEG_TS -> MimeTypes.VIDEO_MP2T
        StreamType.MP4 -> MimeTypes.VIDEO_MP4
        StreamType.MKV -> MimeTypes.VIDEO_MATROSKA
        else -> null
    }

    private fun drmUuid(s: DrmScheme) = when (s) {
        DrmScheme.WIDEVINE -> C.WIDEVINE_UUID
        DrmScheme.PLAYREADY -> C.PLAYREADY_UUID
        DrmScheme.CLEARKEY -> C.CLEARKEY_UUID
        else -> null
    }

    /** Starts [item] on the shared player. Stream type should already be probed. */
    fun play(item: PlayItem) {
        cancelRetry()
        if (current?.key != item.key) { retryAttempt = 0; stats.apply { rebuffers = 0; droppedFrames = 0; errors = 0; startupMs = 0 } }
        current = item
        val p = player
        val dataSource = OkHttpDataSource.Factory(Http.client())
            .setUserAgent(item.userAgent.ifBlank { Http.DEFAULT_UA })
            .setDefaultRequestProperties(item.headers)
        val drmProvider = DefaultDrmSessionManagerProvider().apply {
            setDrmHttpDataSourceFactory(OkHttpDataSource.Factory(Http.client()).setUserAgent(item.userAgent.ifBlank { Http.DEFAULT_UA }))
        }
        val mediaItem = MediaItem.Builder()
            .setUri(item.url)
            .setMediaId(item.key)
            .setMimeType(mimeFor(item.type))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).setArtist(item.subtitle)
                .setArtworkUri(item.artworkUrl.takeIf { it.isNotBlank() }?.let(android.net.Uri::parse)).build())
            .apply {
                val uuid = drmUuid(item.drmScheme)
                // Official Media3 / MediaDrm licence acquisition only. Raw keys are never used.
                if (uuid != null && item.licenseUrl.isNotBlank()) {
                    setDrmConfiguration(MediaItem.DrmConfiguration.Builder(uuid)
                        .setLicenseUri(item.licenseUrl)
                        .setLicenseRequestHeaders(item.licenseHeaders)
                        .setMultiSession(false)
                        .build())
                }
                if (item.isLive) setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMaxPlaybackSpeed(1.02f).build())
            }
            .build()
        val factory = DefaultMediaSourceFactory(dataSource)
            .setDrmSessionManagerProvider(drmProvider)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(3))
        p.setMediaSource(factory.createMediaSource(mediaItem), if (item.isLive) C.TIME_UNSET else item.startPositionMs)
        prepareStartedAt = System.currentTimeMillis()
        emit(PlaybackState.Preparing)
        p.prepare()
        p.playWhenReady = true
        DiagLog.i("player", "play ${item.itemType} ${item.type} \"${item.title}\" ${item.url}")
    }

    fun retryNow() { current?.let { retryAttempt = 0; play(it) } }

    /** Jumps back to the live edge (spec: live edge handling). */
    fun goLive() { _player?.let { it.seekToDefaultPosition(); it.prepare(); it.play() } }

    private fun handleError(e: PlaybackException) {
        stats.errors++
        val p = _player ?: return
        val cause = e.cause
        val http = (cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0
        DiagLog.w("player", "error ${e.errorCodeName} http=$http")
        when {
            e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                p.seekToDefaultPosition(); p.prepare(); return
            }
            e.errorCode in DRM_ERRORS -> {
                emit(PlaybackState.Failed(drmMessage(e), e.errorCode, "DRM")); return
            }
            e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                e.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> {
                emit(PlaybackState.Failed("Video codec not supported by this device.", e.errorCode, "")); return
            }
            http == 401 || http == 403 -> {
                emit(PlaybackState.Failed("Access denied by the provider (HTTP $http). Check your subscription or credentials.", e.errorCode,
                    if (http == 401) "AUTH" else "BLOCKED")); return
            }
            http == 404 || http == 410 -> {
                emit(PlaybackState.Failed("Stream not found (HTTP $http). It may be offline.", e.errorCode)); return
            }
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> {
                emit(PlaybackState.Failed("Unsupported or damaged stream format.", e.errorCode, "")); return
            }
        }
        scheduleRetry(e.errorCodeName)
    }

    /** Bounded exponential back-off; never retries forever. */
    private fun scheduleRetry(reason: String) {
        val item = current ?: return
        if (retryAttempt >= maxRetries) {
            emit(PlaybackState.Failed("Playback failed after $maxRetries attempts ($reason).", -1)); return
        }
        retryAttempt++
        val delay = (1000L shl (retryAttempt - 1)).coerceAtMost(15_000L)
        emit(PlaybackState.Retrying(retryAttempt, maxRetries, reason))
        cancelRetry()
        pendingRetry = Runnable { if (current?.key == item.key) play(item) }.also { main.postDelayed(it, delay) }
    }

    private fun cancelRetry() { pendingRetry?.let { main.removeCallbacks(it) }; pendingRetry = null }

    /** Network came back: restart a failed/retrying stream immediately. */
    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post {
                    val s = state
                    if ((s is PlaybackState.Retrying || s is PlaybackState.Failed) && current != null) {
                        DiagLog.i("player", "network back - resuming")
                        retryNow()
                    }
                }
            }
        }
        // registerDefaultNetworkCallback needs API 24; this form works on API 23.
        val req = android.net.NetworkRequest.Builder().addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        try { cm.registerNetworkCallback(req, cb); networkCallback = cb } catch (t: Throwable) { DiagLog.w("player", "no network callback") }
    }

    private fun drmMessage(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED -> "DRM scheme not supported by this device."
        PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED -> "DRM provisioning failed on this device."
        PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED -> "License server unavailable or refused the request."
        PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION -> "Required Widevine security level unavailable."
        PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED -> "This device's DRM certificate has been revoked."
        PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED -> "The DRM licence has expired."
        PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR -> "Unsupported encryption scheme."
        else -> "DRM error: ${e.errorCodeName}"
    }

    // ---- Tracks (audio / subtitles) ---------------------------------------------------

    data class TrackOption(val label: String, val group: Tracks.Group?, val index: Int, val selected: Boolean)

    fun trackOptions(type: Int): List<TrackOption> {
        val p = _player ?: return emptyList()
        val out = mutableListOf<TrackOption>()
        if (type == C.TRACK_TYPE_TEXT) {
            out += TrackOption("Off", null, -1, p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))
        }
        for (g in p.currentTracks.groups) {
            if (g.type != type) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val label = listOfNotNull(f.label, f.language?.let { java.util.Locale(it).displayLanguage },
                    if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 0) "${f.channelCount}ch" else null,
                    if (type == C.TRACK_TYPE_VIDEO && f.height > 0) "${f.height}p" else null).distinct().joinToString(" · ")
                out += TrackOption(label.ifEmpty { "Track ${i + 1}" }, g, i, g.isTrackSelected(i))
            }
        }
        return out
    }

    fun selectTrack(type: Int, option: TrackOption) {
        val p = _player ?: return
        val b = p.trackSelectionParameters.buildUpon()
        if (option.group == null) b.setTrackTypeDisabled(type, true)
        else b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(option.group.mediaTrackGroup, option.index))
        p.trackSelectionParameters = b.build()
    }

    fun stop() { cancelRetry(); _player?.stop(); current = null; emit(PlaybackState.Idle) }

    /** Called on low memory or when the app is finishing. */
    fun release() {
        cancelRetry()
        networkCallback?.let {
            try { (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it) } catch (_: Exception) {}
        }
        networkCallback = null
        _player?.release(); _player = null; current = null
        emit(PlaybackState.Idle)
    }

    companion object {
        private val DRM_ERRORS = setOf(
            PlaybackException.ERROR_CODE_DRM_UNSPECIFIED, PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED, PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
            PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR, PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED,
            PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED,
        )
    }
}
