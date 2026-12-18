package dev.player.tv.ui

import dev.player.tv.CatalogStream
import dev.player.tv.NotInCatalog
import android.widget.Toast
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.player.tv.AppModel
import dev.player.tv.PlayRequest
import dev.player.tv.data.MediaSource
import kotlinx.coroutines.CancellationException
import dev.player.tv.data.CatalogEntry
import dev.player.tv.data.TorrServerLink
import dev.player.tv.data.NextEpisode
import dev.player.tv.data.PlaybackProgress
import dev.player.tv.data.TitleInfo
import dev.player.tv.data.TrackPick
import dev.player.tv.data.Torrent
import dev.player.tv.data.TorrentFile
import dev.player.tv.data.TorrServerClient
import dev.player.tv.data.formatBytes
import dev.player.tv.data.formatTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Full-screen playback with Media3. ExoPlayer reads MKV/MP4 directly (no remux needed on Android)
 * and hands HDR10 / HLG / Dolby Vision video and Dolby/DTS audio to the TV's decoders, with
 * passthrough to a receiver when one is connected.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    companion object {
        private const val SAVE_INTERVAL_MS = 10_000L
        private const val NEXT_COUNTDOWN = 10
        /** "Up Next" is in the overlay for an episode's last 15 minutes. */
        private const val UP_NEXT_WINDOW_MS = 15 * 60_000L
        /** A tap of Left or Right. */
        private const val JUMP_MS = 10_000L
        /** After the last tap the jump is made (OK makes it at once). */
        private const val TAP_SETTLE_MS = 650L
        /** The bar alone, after a jump; the whole overlay, untouched while playing. */
        private const val MINI_HIDE_MS = 2_000L
        private const val FULL_HIDE_MS = 6_000L

        fun intent(context: Context, request: PlayRequest): Intent =
            Intent(context, PlayerActivity::class.java).apply {
                when (val s = request.source) {
                    is MediaSource.TorrentItem -> {
                        putExtra("hash", s.hash)
                        putExtra("index", s.fileIndex)
                    }
                    is MediaSource.Url -> putExtra("url", s.url)
                }
                putExtra("fileName", request.fileName)
                putExtra("collectionTitle", request.collectionTitle)
                request.next?.let {
                    putExtra("nextIndex", it.fileIndex)
                    putExtra("nextTitle", it.title)
                }
            }

    }

    private fun requestFrom(intent: Intent): PlayRequest? {
        // Another app's video (Lampa): an address to play. The TV home screen's cards open this
        // with the same action but no address, and our own extras instead.
        if (intent.action == Intent.ACTION_VIEW && intent.data != null) return externalRequest(intent.dataString!!, intent)
        val source = intent.getStringExtra("hash")?.let { MediaSource.TorrentItem(it, intent.getIntExtra("index", 1)) }
            ?: intent.getStringExtra("url")?.let { MediaSource.Url(it) }
            ?: return null
        val next = intent.getStringExtra("nextTitle")?.let { NextEpisode(intent.getIntExtra("nextIndex", 0), it) }
        return PlayRequest(source, intent.getStringExtra("fileName") ?: "", intent.getStringExtra("collectionTitle"), next)
    }

    /**
     * A video another app (Lampa) asked us to play. A stream from our own TorrServer plays as that
     * torrent's file, so its progress syncs and it shows up in Continue Watching like any other;
     * anything else just plays.
     */
    private fun externalRequest(url: String, intent: Intent): PlayRequest {
        externalLaunch = true
        externalStartMs = intent.extras?.get("position")?.let { (it as? Number)?.toLong() } ?: 0L
        val title = intent.getStringExtra("title")?.takeIf { it.isNotBlank() }
        val link = TorrServerLink.parse(url)
        val ours = model.config?.baseUrl
        val torrent = link?.let { l -> model.torrents.firstOrNull { it.hash.equals(l.hash, ignoreCase = true) } }
        // Our server, or another one (a TorrServer on the TV itself) with a torrent our library has too.
        if (link != null && ours != null && (link.isOn(ours) || torrent != null)) {
            return PlayRequest(
                MediaSource.TorrentItem(link.hash, link.fileIndex),
                link.fileName.ifEmpty { title ?: "" },
                torrent?.info?.title ?: title,
            )
        }
        val name = title ?: link?.fileName?.takeIf { it.isNotEmpty() } ?: Uri.parse(url).lastPathSegment ?: "Video"
        return PlayRequest(MediaSource.Url(url), name)
    }

    /** Opened by another app: it gets the position back when we close, the way other players report it. */
    private var externalLaunch = false
    /** Where the other app asked to start (ms), used when we have no saved progress of our own. */
    private var externalStartMs = 0L

    private fun reportResult(completed: Boolean = false) {
        if (!externalLaunch) return
        val p = player ?: return
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        setResult(RESULT_OK, Intent()
            .putExtra("position", (if (completed) duration else p.currentPosition).toInt())
            .putExtra("duration", duration.toInt())
            .putExtra("end_by", if (completed) "playback_completion" else "user"))
    }

    override fun finish() {
        reportResult(completed = player?.playbackState == Player.STATE_ENDED)
        super.finish()
    }

    private sealed interface Phase {
        data object Connecting : Phase
        data object Playing : Phase
        data class Failed(val message: String) : Phase
    }

    private val model by lazy { AppModel.get(this) }
    private lateinit var request: PlayRequest

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null

    private var phase by mutableStateOf<Phase>(Phase.Connecting)
    /** The torrent has had its one second chance after the server turned a request down. */
    private var rewoken = false
    private var serverStatus by mutableStateOf<String?>(null)
    /** How much of the start-up buffer the server has, 0..1; null until it reports. */
    private var loadFraction by mutableStateOf<Float?>(null)
    private var resumeNotice by mutableStateOf<String?>(null)
    private var mediaInfo by mutableStateOf<String?>(null)
    /** Our controls (Media3's own are off): nothing, the bar alone, or the whole overlay. */
    private enum class Overlay { Hidden, Mini, Full }
    private var overlay by mutableStateOf(Overlay.Hidden)
    private val controlsVisible get() = overlay != Overlay.Hidden
    /** Where the remote is in the whole overlay, and on which tab or button. */
    private var overlayRow by mutableStateOf(OverlayRow.Bar)
    private var overlayIndex by mutableStateOf(0)
    private var transport by mutableStateOf(Transport())
    /** Where Left and Right have moved to, before playback jumps there; null when not seeking. */
    private var seekTarget by mutableStateOf<Long?>(null)
    /** Where playback was when seeking started, for the "+1:30" by the time. */
    private var seekFrom by mutableStateOf<Long?>(null)
    private var seekJob: Job? = null
    private var hideJob: Job? = null
    /** Scanning (Left or Right held): its direction and speed; null when not. */
    private var scan by mutableStateOf<BarState.Scanning?>(null)
    private var scanJob: Job? = null
    /** Whether it was playing when scanning started, to carry on after. */
    private var scanResume = false
    /** A Left/Right press held long enough to repeat: it scans, so letting go doesn't jump. */
    private var arrowHeld = false

    /** What's open over the overlay. */
    private enum class Popup { Info, Episodes, Audio, Subtitles, Speed }
    private var popup by mutableStateOf<Popup?>(null)
    private val episodesOpen get() = popup == Popup.Episodes
    private var streamUrl: String? = null
    private var renderers: PlayerRenderersFactory? = null

    private var pendingResume: PlaybackProgress? = null
    /** The episode after this one, saved with the progress. Looked up once playing if the request didn't know it. */
    private var next: NextEpisode? = null
    private var statusJob: Job? = null
    private var lastSave = 0L

    /** Seconds left before the next episode plays; the card shows while this is set. */
    private var nextCountdown by mutableStateOf<Int?>(null)
    /** For a local or shared file: the next video in its folder. */
    private var folderNext: dev.player.tv.data.FileEntry? = null
    /** At the end, after "Watch Credits": the card waits for OK instead of counting down. */
    private var nextWaiting by mutableStateOf(false)
    private var nextDismissed = false

    /** Tracks chosen in this show (now or in an earlier episode); saved with the progress. */
    private var audioPick: TrackPick? = null
    private var subtitlePick: TrackPick? = null
    private var picksApplied = false

    /** A touch screen, not a remote: the phone's interface asks for it, and so does any device that isn't a TV. */
    private val touchMode by lazy {
        intent.getBooleanExtra("touch", false) || !packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        request = requestFrom(intent) ?: run { finish(); return }
        ImageLoader.shrinkForPlayback()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (touchMode) {
            // Landscape, with the system bars out of the way until swiped in.
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
            androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        setContent { PlayerTheme { PlayerScreen() } }
        // Back through the dispatcher: since Android 16 (target 36) it no longer arrives as a key.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!handleBack()) finish()
            }
        })
        lifecycleScope.launch { start() }
    }

    override fun onStop() {
        super.onStop()
        // Leaving the player (Home button, another app) ends the session; position is kept.
        saveProgress(force = true)
        reportResult(completed = player?.playbackState == Player.STATE_ENDED)
        release()
        if (!isFinishing) finish()
    }

    // Playback

    private suspend fun start() {
        // From another app, with a link to a TorrServer we don't use: if the torrent is in our
        // library too, play it from there so it counts as that title. (Lampa may have started us
        // cold, before the library was loaded.)
        val external = request.source as? MediaSource.Url
        if (externalLaunch && external != null) {
            TorrServerLink.parse(external.url)?.let { link ->
                if (model.torrents.isEmpty()) model.refresh()
                if (isFinishing) return
                externalRequest(external.url, intent).takeIf { it.source is MediaSource.TorrentItem }?.let { request = it }
            }
        }
        val url: String
        var headers: Map<String, String> = emptyMap()
        // The catalog's streams: HLS through the catalog server at an address with no extension, or a provider's file.
        var hls = false
        val source = request.source
        when {
            source is MediaSource.TorrentItem && CatalogEntry.isCatalogHash(source.hash) -> {
                try {
                    val stream = model.catalogStream(source.hash, source.fileIndex)
                    url = stream.url
                    headers = stream.headers
                    hls = stream.hls
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    phase = Phase.Failed(e.message ?: "Couldn't reach the catalog.")
                    return
                }
                if (isFinishing) return
                next = request.next
                if (next == null) lifecycleScope.launch { next = model.nextEpisode(source.hash, source.fileIndex) }
            }
            source is MediaSource.TorrentItem && dev.player.tv.data.LibraryTitle.isHash(source.hash) -> {
                // A file from a library folder: its own address, if the folder can be reached.
                url = model.libraryFileUrl(source.hash, source.fileIndex) ?: run {
                    phase = Phase.Failed("This file isn't available now. Is the drive or network share connected?")
                    return
                }
                next = request.next
                if (next == null) lifecycleScope.launch { next = model.nextEpisode(source.hash, source.fileIndex) }
            }
            source is MediaSource.TorrentItem -> {
                // A torrent set to play online plays the same episode from its online version; where that
                // hasn't got it (a source a few episodes behind), the torrent does.
                var online: CatalogStream? = null
                val torrent = model.torrent(source.hash)
                if (torrent != null && model.usesOnline(torrent)) {
                    try {
                        online = model.onlineStream(torrent, request.fileName, source.fileIndex)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (e !is NotInCatalog || model.client == null) {
                            phase = Phase.Failed(e.message ?: "Couldn't reach the catalog.")
                            return
                        }
                        Toast.makeText(this, "Not online yet. Playing the torrent.", Toast.LENGTH_LONG).show()
                    }
                    if (isFinishing) return
                }
                if (online != null) {
                    url = online.url
                    headers = online.headers
                    hls = online.hls
                } else {
                    val client = model.client ?: run {
                        phase = Phase.Failed("No TorrServer configured. Set the server address in Settings.")
                        return
                    }
                    url = client.streamUrl(source.hash, source.fileIndex, request.fileName)
                    headers = client.streamHeaders
                    pollServerStatus(client, source.hash)
                }
                next = request.next
                if (next == null) lifecycleScope.launch { next = model.nextEpisode(source.hash, source.fileIndex) }
            }
            source is MediaSource.Url -> {
                url = source.url
                // A local or shared file: the next one in its folder.
                lifecycleScope.launch {
                    folderNext = model.folderNext(source.url)
                    folderNext?.let { next = NextEpisode(0, it.name) }
                }
            }
            else -> return
        }
        streamUrl = url

        model.syncBeforePlay()
        pendingResume = model.store.progress(request.source.key)?.takeIf { it.isResumable }
        if (isFinishing) return

        val http = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(headers)
            .setUserAgent("Player/0.1 (Android TV)")
            .setConnectTimeoutMs(30_000)
            // Torrent streams can pause while the server waits for pieces.
            .setReadTimeoutMs(60_000)
            .setAllowCrossProtocolRedirects(true)
        // Shared files through SMB; local ones (content://) and streams through Android's own.
        val dataSource = if (url.startsWith("smb://", ignoreCase = true)) dev.player.tv.data.SmbDataSource.Factory()
            else androidx.media3.datasource.DefaultDataSource.Factory(this, http)
        val loadControl = DefaultLoadControl.Builder()
            // Buffer further ahead than for a CDN, but cap memory: 4K remuxes run 60+ Mbit/s.
            .setBufferDurationsMs(30_000, 90_000, 2_500, 5_000)
            // ExoPlayer's buffer lives on the Java heap. A fixed 192 MB filled the whole heap on a
            // Mi TV (192 MB limit) during 4K playback and crashed with OutOfMemoryError, so take a
            // third of what this process may use: ~170 MB with largeHeap's 512 MB.
            .setTargetBufferBytes(minOf(192L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 3).toInt())
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        NightMode.load(this)
        val renderers = PlayerRenderersFactory(this)
        renderers.setEnableDecoderFallback(true)
        this.renderers = renderers

        val p = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource, BaseLayerExtractorsFactory()))
            .setLoadControl(loadControl)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .build()
        // Audio: the chosen language, else the TV's, else English, else the file's default track.
        val languages = listOfNotNull(model.audioLanguage, Locale.getDefault().language, "en").distinct()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages(*languages.toTypedArray())
            .apply {
                val (audio, subtitles) = TrackPick.remembered(request.source, model.progressRecords)
                audioPick = audio
                subtitlePick = subtitles
                if (subtitles?.off == true) setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            }
            .apply {
                val subtitles = model.subtitleLanguage
                if (subtitles != null) setPreferredTextLanguage(subtitles)
                // Off: don't turn on subtitles just because the file flags them as default.
                else setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            }
            .build()
        p.addListener(listener)

        val item = MediaItem.Builder()
            .setUri(url)
            .apply { if (hls) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(request.fileName).setSubtitle(request.collectionTitle).build()
            )
            .build()
        val startMs = pendingResume?.let { (it.resumePosition * 1000).toLong() } ?: externalStartMs
        p.setMediaItem(item, startMs)
        p.prepare()
        p.playWhenReady = true
        player = p
        playerView?.player = p

        lifecycleScope.launch {
            while (isActive) {
                delay(SAVE_INTERVAL_MS)
                saveProgress(force = false)
            }
        }
        lifecycleScope.launch {
            while (isActive) {
                delay(1_000)
                tickNextEpisode()
            }
        }
        lifecycleScope.launch {
            while (isActive) {
                refreshTransport()
                delay(if (controlsVisible) 250 else 1_000)
            }
        }
    }

    // Our controls

    private fun refreshTransport() {
        val p = player ?: return
        transport = Transport(
            position = p.currentPosition,
            duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0,
            buffered = p.bufferedPosition,
            paused = !p.playWhenReady,
            loading = p.playbackState == Player.STATE_BUFFERING,
        )
    }

    private val isSeries get() = request.source is MediaSource.TorrentItem &&
        (TitleInfo.episodeLabel(request.fileName) != null || model.torrent((request.source as MediaSource.TorrentItem).hash)?.info?.isSeries == true)

    private val tabs: List<String>
        get() {
            val t = transport
            val nearEnd = next != null && t.duration > 0 && t.duration - t.position in 1..UP_NEXT_WINDOW_MS
            return listOf("Info") + (if (isSeries) listOf("Episodes") else emptyList()) + (if (nearEnd) listOf("Up Next") else emptyList())
        }
    private val buttons = listOf(
        OverlayButton(Glyphs.Subtitles, "Subtitles"), OverlayButton(Glyphs.Audio, "Audio"), OverlayButton(Glyphs.Speed, "Speed"),
    )

    /** The whole overlay, the remote on [row]; it hides itself while playing and left alone. */
    private fun showFull(row: OverlayRow = OverlayRow.Bar, index: Int = 0) {
        overlay = Overlay.Full
        overlayRow = row
        overlayIndex = index
        refreshTransport()
        touchOverlay()
    }

    /** Keeps the overlay up a while longer; the bar alone goes soon after a jump. */
    private fun touchOverlay() {
        hideJob?.cancel()
        val after = if (overlay == Overlay.Mini) MINI_HIDE_MS else FULL_HIDE_MS
        hideJob = lifecycleScope.launch {
            delay(after)
            if (seekTarget != null || scan != null || popup != null) return@launch
            // The whole overlay stays while paused: it was asked for.
            if (overlay == Overlay.Full && player?.playWhenReady != true) return@launch
            overlay = Overlay.Hidden
        }
    }

    private fun hideControls() {
        hideJob?.cancel()
        overlay = Overlay.Hidden
    }

    /** Moves where playback will jump by [deltaMs]; the jump is made once the taps stop. */
    private fun nudge(deltaMs: Long) {
        val p = player ?: return
        val start = seekTarget ?: p.currentPosition
        if (seekFrom == null) seekFrom = p.currentPosition
        seekTarget = clampSeek(start + deltaMs)
        if (overlay == Overlay.Hidden) overlay = Overlay.Mini
        touchOverlay()
        seekJob?.cancel()
        seekJob = lifecycleScope.launch {
            delay(TAP_SETTLE_MS)
            commitSeek()
        }
    }

    private fun clampSeek(ms: Long): Long {
        val end = transport.duration.takeIf { it > 0 }?.minus(1_000) ?: Long.MAX_VALUE
        return ms.coerceIn(0, maxOf(0, end))
    }

    /** Jumps to where taps or scanning got to, and plays on if it was playing. */
    private fun commitSeek() {
        val target = seekTarget ?: return
        seekJob?.cancel()
        scanJob?.cancel()
        val resume = scan != null && scanResume
        scan = null
        player?.seekTo(target)
        if (resume) player?.play()
        seekTarget = null
        seekFrom = null
        transport = transport.copy(position = target)
        touchOverlay()
    }

    /** A finger on the touch bar: where playback will jump to, made by [commitSeek] when it lifts. */
    private fun scrub(fraction: Float) {
        val duration = transport.duration
        if (duration <= 0) return
        if (seekFrom == null) seekFrom = player?.currentPosition
        seekTarget = clampSeek((duration * fraction).toLong())
        seekJob?.cancel()
        hideJob?.cancel()
    }

    private fun cancelSeek() {
        seekJob?.cancel()
        scanJob?.cancel()
        if (scan != null && scanResume) player?.play()
        scan = null
        seekTarget = null
        seekFrom = null
        touchOverlay()
    }

    /** Starts scanning (a held Left or Right), or changes its speed (each press after). */
    private fun scanPress(forward: Boolean) {
        val p = player ?: return
        val now = scan
        scan = when {
            now == null -> {
                scanResume = p.playWhenReady
                p.pause()
                seekJob?.cancel()
                if (seekTarget == null) seekTarget = p.currentPosition
                if (seekFrom == null) seekFrom = p.currentPosition
                BarState.Scanning(forward, 0)
            }
            // The same way: faster. The other way: slower, then the other way round.
            now.forward == forward -> now.copy(level = minOf(now.level + 1, Scan.top))
            now.level > 0 -> now.copy(level = now.level - 1)
            else -> BarState.Scanning(forward, 0)
        }
        if (overlay == Overlay.Hidden) overlay = Overlay.Mini
        touchOverlay()
        if (scanJob?.isActive != true) {
            scanJob = lifecycleScope.launch {
                var last = android.os.SystemClock.uptimeMillis()
                while (isActive) {
                    delay(50)
                    val t = android.os.SystemClock.uptimeMillis()
                    val s = scan ?: break
                    val step = Scan.rate(s.level).toLong() * (t - last)
                    last = t
                    seekTarget = clampSeek((seekTarget ?: 0) + if (s.forward) step else -step)
                }
            }
        }
    }

    /** Left or Right with no menu up: a tap jumps 10 s, holding scans, presses while scanning change speed. */
    private fun onArrow(event: KeyEvent, forward: Boolean) {
        when (event.action) {
            KeyEvent.ACTION_DOWN -> when {
                event.repeatCount == 0 -> {
                    arrowHeld = false
                    if (scan != null) { scanPress(forward); arrowHeld = true }
                }
                // Held: it scans (once; the repeats after that change nothing).
                !arrowHeld -> { arrowHeld = true; scanPress(forward) }
            }
            KeyEvent.ACTION_UP -> if (!arrowHeld) nudge(if (forward) JUMP_MS else -JUMP_MS)
        }
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
        p.playWhenReady = !p.playWhenReady
        refreshTransport()
        if (overlay == Overlay.Full) touchOverlay()
    }

    /** What the bar's time is doing. */
    private val barState: BarState
        get() = scan
            ?: seekTarget?.let { t -> BarState.Jump(t - (seekFrom ?: t)) }
            ?: if (transport.paused) BarState.Paused else BarState.Playing

    private fun openTab(i: Int) {
        when (tabs.getOrNull(i)) {
            "Info" -> { popup = Popup.Info; loadEpisodeInfo() }
            "Episodes" -> { popup = Popup.Episodes; hideControls() }
            "Up Next" -> playNext()
        }
    }

    private fun openButton(i: Int) {
        popup = when (i) { 0 -> Popup.Subtitles; 1 -> Popup.Audio; else -> Popup.Speed }
        hideJob?.cancel()
    }

    /** The episode's TMDB details (name, picture, overview), for the overlay and Info. */
    private fun loadEpisodeInfo() {
        val src = request.source as? MediaSource.TorrentItem ?: return
        val info = model.torrent(src.hash)?.info ?: return
        val n = episodeNumber() ?: return
        lifecycleScope.launch { model.loadSeason(info, n.season) }
    }

    private fun episodeNumber(): dev.player.tv.data.EpisodeNumber? {
        val src = request.source as? MediaSource.TorrentItem
        val path = src?.let { model.torrent(it.hash) }?.let { model.files(it) }?.firstOrNull { it.id == src.fileIndex }?.path
        return dev.player.tv.data.Release.episodeNumber(path ?: request.fileName)
    }

    /** The Audio menu's first row (a remux can list dozens of tracks under it). */
    private fun nightModeChoice() = TrackChoice("Night mode", "Clearer speech, softer loud scenes", NightMode.on) {
        val turnOn = !NightMode.on
        val passing = renderers?.nightSink?.passingThrough == true
        NightMode.set(this, turnOn)
        // Undecoded sound has to be set up again to be decoded (or passed on again).
        val p = player
        if (p != null && (turnOn == passing)) {
            p.stop()
            p.prepare()
        }
    }

    private val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

    private fun speedChoices(): List<TrackChoice> {
        val p = player ?: return emptyList()
        val now = p.playbackParameters.speed
        return speeds.map { v ->
            val label = if (v == 1f) "Normal" else "${v.toString().trimEnd('0').trimEnd('.')}×"
            TrackChoice(label, null, kotlin.math.abs(now - v) < 0.01f) { p.setPlaybackSpeed(v) }
        }
    }

    /** The menu's choices, from the tracks the file has. */
    private fun trackChoices(type: Int): List<TrackChoice> {
        val p = player ?: return emptyList()
        val groups = p.currentTracks.groups.filter { it.type == type }
        val choices = groups.flatMap { g ->
            (0 until g.length).filter { g.isTrackSupported(it) }.map { i ->
                val f = g.getTrackFormat(i)
                val language = f.language?.takeIf { it.isNotBlank() && it != "und" }
                    ?.let { Locale(it.substringBefore('-')).getDisplayLanguage(Locale.US) }?.takeIf { it.isNotBlank() }
                val name = f.label?.takeIf { it.isNotBlank() } ?: language ?: "Track ${i + 1}"
                val detail = listOfNotNull(
                    language?.takeIf { it != name },
                    if (type == C.TRACK_TYPE_AUDIO) audioName(f) else null,
                ).joinToString(" · ").ifEmpty { null }
                TrackChoice(name, detail, g.isTrackSelected(i)) {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        .setTrackTypeDisabled(type, false)
                        .build()
                }
            }
        }
        if (type != C.TRACK_TYPE_TEXT) return choices
        val off = TrackChoice("Off", null, choices.none { it.selected }) {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        }
        return listOf(off) + choices
    }

    private fun audioName(a: androidx.media3.common.Format): String? {
        val name = when (a.sampleMimeType) {
            MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Atmos"
            MimeTypes.AUDIO_E_AC3 -> "Dolby Digital+"
            MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
            MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS"
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_OPUS -> "Opus"
            else -> a.sampleMimeType?.substringAfter('/')?.uppercase()
        }
        val channels = when (a.channelCount) {
            8 -> "7.1"; 6 -> "5.1"; 2 -> "Stereo"; 1 -> "Mono"; Format_NO_VALUE -> null; else -> "${a.channelCount} ch"
        }
        return listOfNotNull(name, channels).joinToString(" ").ifEmpty { null }
    }

    // Audio and subtitle tracks

    /** The release's audio and subtitle languages, for its page's Languages column. */
    private fun noteLanguages(tracks: Tracks) {
        val src = request.source as? MediaSource.TorrentItem ?: return
        fun names(type: Int) = tracks.groups.filter { it.type == type }
            .flatMap { g -> (0 until g.length).map { g.getTrackFormat(it).language } }
            .mapNotNull { code ->
                code?.takeIf { it.isNotBlank() && it != "und" }
                    ?.let { Locale(it.substringBefore('-')).getDisplayLanguage(Locale.US) }
                    ?.takeIf { it.isNotBlank() && it.length > 3 }
            }
            .distinct()
        model.noteLanguages(src.hash, names(C.TRACK_TYPE_AUDIO), names(C.TRACK_TYPE_TEXT))
    }

    /** The show's remembered tracks, by name then language; the language setting covers the rest. */
    private fun applyPicks(tracks: Tracks) {
        val p = player ?: return
        val builder = p.trackSelectionParameters.buildUpon()
        fun choose(type: Int, pick: TrackPick?) {
            if (pick == null || pick.off) return
            val candidates = tracks.groups.filter { it.type == type }
                .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { g to it } }
            val i = pick.bestMatch(candidates.map { (g, t) -> g.getTrackFormat(t).let { it.label to it.language } }) ?: return
            val (group, track) = candidates[i]
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, track)).setTrackTypeDisabled(type, false)
        }
        choose(C.TRACK_TYPE_AUDIO, audioPick)
        choose(C.TRACK_TYPE_TEXT, subtitlePick)
        p.trackSelectionParameters = builder.build()
    }

    /** Choices made in the player's Audio and Subtitles menus are remembered for the show. */
    private fun notePicks(params: TrackSelectionParameters) {
        for (o in params.overrides.values) {
            val format = o.trackIndices.firstOrNull()?.let { o.mediaTrackGroup.getFormat(it) } ?: continue
            when (o.type) {
                C.TRACK_TYPE_AUDIO -> audioPick = TrackPick.of(format.label, format.language)
                C.TRACK_TYPE_TEXT -> subtitlePick = TrackPick.of(format.label, format.language)
            }
        }
        val textOverride = params.overrides.values.any { it.type == C.TRACK_TYPE_TEXT }
        if (C.TRACK_TYPE_TEXT in params.disabledTrackTypes) {
            subtitlePick = TrackPick.SUBTITLES_OFF
        } else if (!textOverride && params.ignoredTextSelectionFlags == C.SELECTION_FLAG_FORCED.inv()) {
            // The menu's "None" keeps forced subtitles and a preferred language's; make it really off.
            subtitlePick = TrackPick.SUBTITLES_OFF
            player?.trackSelectionParameters = params.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        }
    }

    // Next episode

    /** The card shows for the last 2% of an episode: 30 s for a short one, at most a minute. */
    private fun tickNextEpisode() {
        val p = player ?: return
        if (next == null || phase != Phase.Playing || nextWaiting) return
        // The file can run out before the countdown does (a jump near the end, short credits):
        // Up Next stays and counts down all the same, as the Apple TV's does.
        val ended = p.playbackState == Player.STATE_ENDED
        if (ended && nextDismissed) return
        if (!ended) {
            val duration = p.duration.takeIf { it != C.TIME_UNSET }?.div(1000.0) ?: return
            if (duration <= 120) return
            val lead = (duration * 0.02).coerceIn(30.0, 60.0)
            val remaining = duration - p.currentPosition / 1000.0
            if (remaining > lead + 5) { nextCountdown = null; nextDismissed = false; return } // seeked back
            if (remaining > lead || nextDismissed) return
        }
        val countdown = nextCountdown
        when {
            countdown == null -> nextCountdown = NEXT_COUNTDOWN
            !p.isPlaying && !ended -> {} // paused: so is the countdown
            countdown <= 1 -> playNext()
            else -> nextCountdown = countdown - 1
        }
    }

    /** Plays another of this title's files (from the episodes panel). */
    private fun playFile(file: TorrentFile) {
        val source = request.source as? MediaSource.TorrentItem ?: return
        popup = null
        if (file.id == source.fileIndex) return
        saveProgress(force = true)
        release()
        val files = model.torrent(source.hash)?.let { model.files(it) }.orEmpty()
        startActivity(intent(this, PlayRequest(MediaSource.TorrentItem(source.hash, file.id), file.name, request.collectionTitle,
            NextEpisode.after(file, files))))
        finish()
    }

    private fun playNext() {
        val next = next ?: return
        folderNext?.let { file ->
            val url = file.url ?: return
            saveProgress(force = true)
            release()
            startActivity(intent(this, PlayRequest(MediaSource.Url(url), file.name, request.collectionTitle)))
            finish()
            return
        }
        val source = request.source as? MediaSource.TorrentItem ?: return
        saveProgress(force = true)
        // Free this player's buffer before the next one fills its own: two 4K buffers don't fit.
        release()
        startActivity(intent(this, PlayRequest(MediaSource.TorrentItem(source.hash, next.fileIndex), next.title, request.collectionTitle)))
        finish()
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            when (state) {
                Player.STATE_READY -> if (phase == Phase.Connecting) onFirstReady()
                Player.STATE_ENDED -> when {
                    next == null -> { saveProgress(force = true); finish() }
                    nextDismissed -> { saveProgress(force = true); nextCountdown = null; nextWaiting = true }
                    // Up Next counts down to it (tickNextEpisode); started now if it wasn't showing yet.
                    else -> if (nextCountdown == null) nextCountdown = NEXT_COUNTDOWN
                }
                else -> {}
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            noteLanguages(tracks)
            if (!picksApplied && !tracks.groups.isEmpty()) {
                picksApplied = true
                applyPicks(tracks)
            }
        }

        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
            if (picksApplied) notePicks(parameters)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) saveProgress(force = true)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            refreshTransport()
            // Playing again: an overlay left up while paused hides in a while.
            if (playWhenReady && controlsVisible) touchOverlay()
        }

        override fun onPlayerError(error: PlaybackException) {
            statusJob?.cancel()
            if (wakeAndRetry(error)) return
            // The error panel takes over; the transport bar would only sit behind it.
            hideControls()
            phase = Phase.Failed(describe(error))
        }
    }

    /**
     * TorrServer can refuse a stream while it's still opening the torrent: wake it, wait for its file list and ask
     * once more before giving up.
     */
    private fun wakeAndRetry(error: PlaybackException): Boolean {
        val torrent = request.source as? MediaSource.TorrentItem ?: return false
        val client = model.client ?: return false
        if (rewoken || error.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) return false
        rewoken = true
        hideControls()
        phase = Phase.Connecting
        pollServerStatus(client, torrent.hash)
        lifecycleScope.launch {
            try {
                client.activate(torrent.hash)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // The second try reports what's wrong.
            }
            delay(2_000)
            // Carries on from where it was.
            player?.prepare()
        }
        return true
    }

    private fun onFirstReady() {
        phase = Phase.Playing
        statusJob?.cancel()
        serverStatus = null
        loadFraction = null
        val p = player ?: return
        mediaInfo = describeMedia(p)
        pendingResume?.let { resume ->
            val from = if (resume.deviceID == model.deviceID) "" else " (watched on ${resume.deviceName})"
            resumeNotice = "Resumed at ${formatTime(resume.position)}$from" + if (touchMode) "" else "  ·  ▼ Info to start from the beginning"
            pendingResume = null
        }
        lifecycleScope.launch {
            delay(6_000)
            mediaInfo = null
        }
        lifecycleScope.launch {
            delay(8_000)
            resumeNotice = null
        }
    }

    private fun startOver() {
        resumeNotice = null
        popup = null
        hideControls()
        player?.seekTo(0)
        player?.play()
    }

    private fun release() {
        statusJob?.cancel()
        player?.removeListener(listener)
        player?.release()
        player = null
        playerView?.player = null
    }

    // Progress

    private fun saveProgress(force: Boolean) {
        val p = player ?: return
        if (phase != Phase.Playing) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastSave < SAVE_INTERVAL_MS || !p.isPlaying)) return
        val position = p.currentPosition / 1000.0
        val duration = p.duration.takeIf { it != C.TIME_UNSET }?.div(1000.0) ?: return
        if (position <= 0 || duration <= 0) return
        lastSave = now
        model.saveProgress(
            PlaybackProgress(
                source = request.source, title = request.fileName, collectionTitle = request.collectionTitle,
                position = position, duration = duration,
                deviceID = model.deviceID, deviceName = model.deviceName,
                // Continue Watching offers a torrent's next episode; a folder's isn't one it can find.
                next = next.takeIf { request.source is MediaSource.TorrentItem },
                audio = audioPick, subtitles = subtitlePick,
            ),
            refreshRows = force,
        )
    }

    // Server status while buffering

    private fun pollServerStatus(client: TorrServerClient, hash: String) {
        statusJob = lifecycleScope.launch {
            while (isActive) {
                runCatching { client.get(hash) }.getOrNull()?.let { t ->
                    serverStatus = describe(t)
                    val pre = t.preloadedBytes
                    val size = t.preloadSize
                    if (pre != null && size != null && size > 0) loadFraction = (pre.toFloat() / size).coerceIn(0f, 1f)
                }
                delay(1_500)
            }
        }
    }

    private fun describe(t: Torrent): String = listOfNotNull(
        t.statString?.takeIf { it.isNotEmpty() },
        t.preloadedBytes?.let { pre -> t.preloadSize?.takeIf { it > 0 }?.let { "buffered ${formatBytes(pre)} of ${formatBytes(it)}" } },
        t.downloadSpeed?.takeIf { it > 0 }?.let { "${formatBytes(it.toLong())}/s" },
        t.activePeers?.let { peers -> "$peers peers" + (t.connectedSeeders?.let { ", $it seeds" } ?: "") },
    ).joinToString("  ·  ")

    private fun describe(error: PlaybackException): String {
        val causes = generateSequence(error.cause) { it.cause }
        val refused = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        val cause = if (refused == null) causes.lastOrNull()?.message else listOf(
            "The server answered HTTP ${refused.responseCode}",
            refused.responseBody.decodeToString().trim().take(120),
        ).filter { it.isNotEmpty() }.joinToString(": ")
        return "Playback failed: ${error.errorCodeName}${cause?.let { "\n$it" } ?: ""}"
    }

    private fun describeMedia(p: ExoPlayer): String? {
        val v = p.videoFormat ?: return null
        val isDV = v.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
        val codec = when {
            isDV || v.sampleMimeType == MimeTypes.VIDEO_H265 -> "HEVC"
            v.sampleMimeType == MimeTypes.VIDEO_H264 -> "H.264"
            v.sampleMimeType == MimeTypes.VIDEO_AV1 -> "AV1"
            v.sampleMimeType == MimeTypes.VIDEO_VP9 -> "VP9"
            else -> v.sampleMimeType?.substringAfter('/')?.uppercase() ?: "Video"
        }
        val resolution = when {
            v.width >= 3800 || v.height >= 2100 -> "4K"
            v.width >= 1900 || v.height >= 1000 -> "1080p"
            v.width >= 1260 || v.height >= 700 -> "720p"
            else -> "${v.height}p"
        }
        val range = when {
            isDV -> "Dolby Vision"
            v.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10"
            v.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
            else -> "SDR"
        }
        val audio = p.audioFormat?.let(::audioName)
        val groups = p.currentTracks.groups
        val audioTracks = groups.count { it.type == C.TRACK_TYPE_AUDIO }
        val textTracks = groups.count { it.type == C.TRACK_TYPE_TEXT }
        val first = listOf(codec, resolution, range).joinToString(" · ")
        val second = listOfNotNull(
            audio,
            "$audioTracks audio track${if (audioTracks == 1) "" else "s"}",
            textTracks.takeIf { it > 0 }?.let { "$it subtitle${if (it == 1) "" else "s"}" },
        ).joinToString(" · ")
        return "$first\n$second"
    }

    // Remote control

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (phase != Phase.Playing || player == null) return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0
        val key = event.keyCode

        // Back goes to handleBack, through the dispatcher.
        if (key == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)

        // A menu over the video has focus: keys move around it.
        if (popup != null) return super.dispatchKeyEvent(event)

        val ok = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER

        // Jumping or scanning: OK goes there now.
        if ((seekTarget != null || scan != null) && ok) {
            if (first) commitSeek()
            return true
        }

        // Next-episode card: OK plays it now.
        if ((nextCountdown != null || nextWaiting) && !controlsVisible && ok) {
            if (first) playNext()
            return true
        }

        // On the overlay's tabs or round buttons: the arrows move between them, OK opens one.
        if (overlay == Overlay.Full && overlayRow != OverlayRow.Bar) {
            val count = if (overlayRow == OverlayRow.Tabs) tabs.size else buttons.size
            if (down) touchOverlay()
            when (key) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (down) overlayIndex = (overlayIndex - 1).coerceAtLeast(0)
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) overlayIndex = (overlayIndex + 1).coerceAtMost(count - 1)
                KeyEvent.KEYCODE_DPAD_UP -> if (first && overlayRow == OverlayRow.Tabs) overlayRow = OverlayRow.Bar
                KeyEvent.KEYCODE_DPAD_DOWN -> if (first && overlayRow == OverlayRow.Buttons) overlayRow = OverlayRow.Bar
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    if (first) { if (overlayRow == OverlayRow.Tabs) openTab(overlayIndex) else openButton(overlayIndex) }
                else -> return super.dispatchKeyEvent(event)
            }
            return true
        }

        when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { onArrow(event, forward = false); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { onArrow(event, forward = true); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { if (first) scanPress(forward = false); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (first) scanPress(forward = true); return true }
            // Pause and play: nothing over the picture (Up shows the overlay).
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { if (first) togglePlay(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (first) { player?.play(); refreshTransport() }; return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (first) { player?.pause(); refreshTransport() }; return true }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (first) {
                    when {
                        overlay != Overlay.Full -> { showFull(OverlayRow.Bar); loadEpisodeInfo() }
                        else -> { overlayRow = OverlayRow.Buttons; overlayIndex = 0; touchOverlay() }
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (first) {
                    if (overlay != Overlay.Full) loadEpisodeInfo()
                    showFull(OverlayRow.Tabs, 0)
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Back, one layer at a time; false when there's nothing left but to leave the player. */
    private fun handleBack(): Boolean {
        if (phase != Phase.Playing) return false
        when {
            popup != null -> {
                val was = popup
                popup = null
                // Back to where it was opened from.
                if (was == Popup.Episodes) showFull(OverlayRow.Tabs, tabs.indexOf("Episodes").coerceAtLeast(0))
                else if (overlay == Overlay.Full) touchOverlay()
            }
            // Jumping or scanning: stay where playback was.
            seekTarget != null || scan != null -> cancelSeek()
            // Next-episode card: keep watching the credits.
            nextCountdown != null && !controlsVisible -> { nextCountdown = null; nextDismissed = true }
            controlsVisible -> hideControls()
            else -> return false
        }
        return true
    }

    // UI

    private val torrentSource get() = request.source as? MediaSource.TorrentItem
    private val titleInfo get() = torrentSource?.let { model.torrent(it.hash) }?.info
        ?: model.fileInfo(request.source, request.fileName, request.collectionTitle)

    /** A file of this title's path (some releases number the season only in a folder). */
    private fun filePath(id: Int): String? {
        val src = torrentSource ?: return null
        return model.torrent(src.hash)?.let { model.files(it) }?.firstOrNull { it.id == id }?.path
    }

    /** "S2 · E5" for the next episode, from its path. */
    private fun nextLabel(n: NextEpisode): String? =
        filePath(n.fileIndex)?.let(dev.player.tv.data.Release::episodeLabel) ?: TitleInfo.episodeLabel(n.title)

    /** "S2, E3 · “Its name”", or null for a film. */
    private fun episodeLine(number: dev.player.tv.data.EpisodeNumber?, name: String?): String? {
        number ?: return null
        val n = "S${number.season}, E${number.episode}"
        return if (name.isNullOrBlank()) n else "$n · \u201C$name\u201D"
    }

    /** "4K", "HD", "HDR", "5.1" for the Info panel, from what's playing. */
    private fun badges(): List<String> {
        val p = player ?: return emptyList()
        val v = p.videoFormat
        val out = mutableListOf<String>()
        when {
            v == null -> {}
            v.height >= 2000 || v.width >= 3800 -> out += "4K"
            v.height >= 700 -> out += "HD"
        }
        val transfer = v?.colorInfo?.colorTransfer
        if (transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG) out += "HDR"
        when (p.audioFormat?.channelCount) { 6 -> out += "5.1"; 8 -> out += "7.1" }
        return out
    }

    @Composable
    private fun PlayerScreen() {
        val info = titleInfo
        val number = remember(request) { episodeNumber() }
        val episode = info?.let { i -> number?.let { model.tmdbEpisode(i, it.season, it.episode) } }
        val title = info?.title ?: request.collectionTitle ?: request.fileName
        val line = episodeLine(number, episode?.name) ?: if (info == null && request.collectionTitle != null) request.fileName else null
        LaunchedEffect(request) { model.loadFileInfo(request.source, request.fileName, request.collectionTitle) }
        LaunchedEffect(info) {
            val found = info ?: return@LaunchedEffect
            model.loadExtras(found)
            // A file's show is known only once its name has been looked up.
            number?.let { model.loadSeason(found, it.season) }
        }

        val nextUp = next
        val upNext = (nextCountdown != null || nextWaiting) && nextUp != null && !controlsVisible && popup == null

        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            if (upNext && nextUp != null) UpNext(nextUp, info)

            // The picture: the whole screen, or a small window over Up Next while the credits roll.
            val smallW = maxWidth * 0.34f
            val w by animateDpAsState(if (upNext) smallW else maxWidth, tween(500), label = "w")
            val h by animateDpAsState(if (upNext) smallW * 9f / 16f else maxHeight, tween(500), label = "h")
            val x by animateDpAsState(if (upNext) maxWidth - smallW - 56.dp else 0.dp, tween(500), label = "x")
            val y by animateDpAsState(if (upNext) 44.dp else 0.dp, tween(500), label = "y")
            AndroidView(
                modifier = Modifier.offset(x, y).size(w, h),
                factory = { ctx ->
                    // Just the picture and subtitles: the controls are ours (PlayerControls.kt).
                    PlayerView(ctx).apply {
                        useController = false
                        setKeepContentOnPlayerReset(true)
                        player = this@PlayerActivity.player
                        playerView = this
                    }
                },
            )

            if (touchMode && phase == Phase.Playing) {
                // Over the picture: a tap shows or hides the controls; a double tap on a side jumps 10 s.
                val widthPx = with(androidx.compose.ui.platform.LocalDensity.current) { maxWidth.toPx() }
                Box(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { if (controlsVisible) hideControls() else showFull() },
                            onDoubleTap = { o -> nudge(if (o.x < widthPx / 2) -JUMP_MS else JUMP_MS) },
                        )
                    },
                )
            }

            val bar = barState
            AnimatedVisibility(overlay == Overlay.Mini && phase == Phase.Playing, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.fillMaxSize()) {
                MiniOverlay(transport, seekTarget, bar)
            }
            AnimatedVisibility(overlay == Overlay.Full && phase == Phase.Playing && popup != Popup.Info,
                enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                if (touchMode) {
                    TouchOverlay(
                        episodeLine = line, title = title, t = transport, target = seekTarget,
                        buttons = buttons, episodesLabel = if ("Episodes" in tabs) "Episodes" else null,
                        onBack = { finish() }, onPlayPause = ::togglePlay,
                        onSkip = { nudge(it) }, onScrub = ::scrub, onScrubEnd = ::commitSeek,
                        onButton = ::openButton, onEpisodes = { openTab(tabs.indexOf("Episodes")) },
                    )
                } else {
                    FullOverlay(
                        episodeLine = line, title = title, ageRating = info?.let { model.extras(it)?.ageRating },
                        t = transport, target = seekTarget, state = bar, tabs = tabs, buttons = buttons,
                        row = overlayRow, index = overlayIndex, tabsDimmed = popup != null,
                    )
                }
            }

            // Waiting for data (a torrent fetching pieces after a jump).
            AnimatedVisibility(transport.loading && phase == Phase.Playing && popup == null && scan == null && !upNext,
                enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.Center)) {
                Spinner(Modifier.size(56.dp))
            }

            AnimatedVisibility(mediaInfo != null && !controlsVisible && !upNext, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 36.dp)) {
                Panel { Text(mediaInfo ?: "", style = MaterialTheme.typography.bodyMedium, color = Color.White) }
            }

            AnimatedVisibility(resumeNotice != null && !controlsVisible && !upNext, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp)) {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(resumeNotice ?: "", style = MaterialTheme.typography.bodyLarge, color = Color.White)
                        if (touchMode) Text(
                            "Start over", fontWeight = FontWeight.Bold, color = Color.White,
                            modifier = Modifier.padding(start = 16.dp).clip(RoundedCornerShape(50)).background(Color(0x33FFFFFF))
                                .clickable { startOver() }.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            // Touch: a tap outside a menu closes it. Under the panels, so their own buttons and rows still take their taps.
            if (touchMode && popup != null) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { if (!handleBack()) finish() } })
            }

            val src = torrentSource
            AnimatedVisibility(episodesOpen && src != null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                if (src != null) PlayerEpisodes(model, src.hash, src.fileIndex, ::playFile)
            }

            when (popup) {
                Popup.Info -> Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to Color(0xB3000000)))) {
                    val meta = listOfNotNull(
                        episode?.airDate?.take(4) ?: info?.year?.toString(),
                        (episode?.runtime?.takeIf { it > 0 }?.let { "$it min" })
                            ?: transport.duration.takeIf { it > 0 }?.let { "${it / 60_000} min" },
                        info?.let { model.extras(it)?.ageRating },
                    ).joinToString(" · ")
                    InfoPanel(
                        picture = episode?.stillUrl ?: info?.backdropUrl,
                        heading = episode?.name ?: line ?: title,
                        overview = episode?.overview?.takeIf { it.isNotBlank() } ?: info?.overview,
                        meta = meta, badges = badges(),
                        onFromBeginning = ::startOver,
                        onGoToShow = if (info != null) ({ finish() }) else null,
                    )
                }
                Popup.Subtitles -> if (touchMode) TouchChoiceSheet("Subtitles", null, trackChoices(C.TRACK_TYPE_TEXT)) { closeChoice() } else ChoicePopup("Subtitles", null, trackChoices(C.TRACK_TYPE_TEXT)) { closeChoice() }
                Popup.Audio -> if (touchMode) TouchChoiceSheet("Audio", player?.audioFormat?.let(::audioName), listOf(nightModeChoice()) + trackChoices(C.TRACK_TYPE_AUDIO)) { closeChoice() } else ChoicePopup("Audio", player?.audioFormat?.let(::audioName), listOf(nightModeChoice()) + trackChoices(C.TRACK_TYPE_AUDIO)) { closeChoice() }
                Popup.Speed -> if (touchMode) TouchChoiceSheet("Speed", null, speedChoices()) { closeChoice() } else ChoicePopup("Speed", null, speedChoices()) { closeChoice() }
                Popup.Episodes, null -> {}
            }

            when (val ph = phase) {
                Phase.Connecting -> if (touchMode) Column(
                    Modifier.align(Alignment.Center).widthIn(max = 420.dp).padding(24.dp)
                        .background(Color(0xE61C1F26), RoundedCornerShape(24.dp)).padding(horizontal = 28.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LoadingBar(loadFraction, Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    Text("Opening stream…", style = MaterialTheme.typography.titleLarge, color = Color.White, modifier = Modifier.padding(top = 8.dp))
                    Text(request.fileName, color = AppColors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                    serverStatus?.takeIf { it.isNotEmpty() }?.let { Text(it, color = AppColors.secondaryText, fontSize = 13.sp, textAlign = TextAlign.Center) }
                    Box(
                        Modifier.padding(top = 12.dp).clip(RoundedCornerShape(50)).background(Color(0x33FFFFFF))
                            .clickable { if (!handleBack()) finish() }.padding(horizontal = 28.dp, vertical = 10.dp),
                    ) { Text("Cancel", color = Color.White, fontWeight = FontWeight.SemiBold) }
                } else Panel(Modifier.align(Alignment.Center)) {
                    // A fixed width: the speed text changes every moment, and a panel sized to it kept twitching.
                    Column(Modifier.width(440.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        LoadingBar(loadFraction, Modifier.width(360.dp).padding(bottom = 6.dp))
                        Text("Opening stream…", style = MaterialTheme.typography.titleLarge, color = Color.White)
                        Text(request.fileName, color = AppColors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        serverStatus?.takeIf { it.isNotEmpty() }?.let { Text(it, color = AppColors.secondaryText, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        Text("Press Back to cancel", style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText)
                    }
                }
                is Phase.Failed -> FailurePanel(ph.message, Modifier.align(Alignment.Center))
                Phase.Playing -> {}
            }
        }
    }

    /** A choice made (or Back): the menu closes, the overlay stays a while. */
    private fun closeChoice() {
        popup = null
        if (overlay == Overlay.Full) touchOverlay()
    }

    /**
     * Up Next, as the Apple TV shows it: the next episode's picture fills the screen, the credits
     * carry on in a small window, and a Next Episode button counts down to it.
     */
    @Composable
    private fun UpNext(n: NextEpisode, info: TitleInfo?) {
        val number = remember(n) { dev.player.tv.data.Release.episodeNumber(filePath(n.fileIndex) ?: n.title) }
        LaunchedEffect(n, info) { if (info != null && number != null) model.loadSeason(info, number.season) }
        val episode = info?.let { i -> number?.let { model.tmdbEpisode(i, it.season, it.episode) } }
        val countdown = nextCountdown
        val progress by animateFloatAsState(
            if (countdown == null) 0f else 1f - (countdown - 1).coerceAtLeast(0) / NEXT_COUNTDOWN.toFloat(),
            tween(if (countdown == null) 0 else 1_000, easing = LinearEasing), label = "countdown",
        )
        Box(Modifier.fillMaxSize()) {
            RemoteImage(dev.player.tv.data.tmdbLarge(episode?.stillUrl ?: info?.backdropUrl), Modifier.fillMaxSize(), ContentScale.Crop, placeholder = Color(0xFF15171C))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x66000000), 0.35f to Color.Transparent,
                0.55f to Color.Transparent, 1f to Color(0xD9000000))))
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0x99000000), 0.55f to Color.Transparent)))
            Text("Up Next", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White,
                modifier = Modifier.align(Alignment.TopStart).padding(start = 56.dp, top = 52.dp))
            Column(Modifier.align(Alignment.BottomStart).padding(start = 56.dp, bottom = 52.dp, end = 56.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (info != null) TitleArt(info.title, model.extras(info)?.logo, maxWidth = 460.dp, maxHeight = 110.dp)
                else Text(request.collectionTitle ?: "", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(episodeLine(number, episode?.name) ?: nextLabel(n) ?: n.title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    color = Color(0xE6FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 720.dp))
                episode?.overview?.takeIf { it.isNotBlank() }?.let {
                    Text(it, fontSize = 15.sp, lineHeight = 20.sp, color = Color(0xB3FFFFFF), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 720.dp))
                }
                Row(
                    Modifier.padding(top = 10.dp).clip(RoundedCornerShape(50)).background(Color.White)
                        .padding(start = 10.dp, end = 22.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.fillMaxSize()) {
                            val stroke = 3.dp.toPx()
                            drawCircle(Color(0x33000000), radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
                            drawArc(Color.Black, -90f, 360f * progress, false, style = Stroke(stroke, cap = StrokeCap.Round),
                                topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
                                size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke))
                        }
                        Icon(Glyphs.Play, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                    }
                    Text("Next Episode", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.Black)
                }
            }
        }
    }

    @Composable
    private fun FailurePanel(message: String, modifier: Modifier) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        Panel(modifier.widthIn(max = 760.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("⚠", style = MaterialTheme.typography.displaySmall, color = Color.White)
                Text(message, textAlign = TextAlign.Center, color = Color.White)
                streamUrl?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText,
                        textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Row {
                    Button(onClick = { finish() }, modifier = Modifier.focusRequester(focus)) { Text("Close") }
                }
            }
        }
    }

    @Composable
    private fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
        Box(
            modifier
                .background(Color(0xD91C1F26), RoundedCornerShape(16.dp))
                .padding(horizontal = 24.dp, vertical = 16.dp)
        ) { content() }
    }
}

private const val Format_NO_VALUE = androidx.media3.common.Format.NO_VALUE
