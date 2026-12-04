package dev.player.tv.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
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
import dev.player.tv.data.TorrServerLink
import dev.player.tv.data.NextEpisode
import dev.player.tv.data.PlaybackProgress
import dev.player.tv.data.TitleInfo
import dev.player.tv.data.TrackPick
import dev.player.tv.data.Torrent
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
        if (intent.action == Intent.ACTION_VIEW) return intent.dataString?.let { externalRequest(it, intent) }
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
    private var serverStatus by mutableStateOf<String?>(null)
    private var resumeNotice by mutableStateOf<String?>(null)
    private var mediaInfo by mutableStateOf<String?>(null)
    private var controlsVisible by mutableStateOf(false)
    private var streamUrl: String? = null

    private var pendingResume: PlaybackProgress? = null
    /** The episode after this one, saved with the progress. Looked up once playing if the request didn't know it. */
    private var next: NextEpisode? = null
    private var statusJob: Job? = null
    private var lastSave = 0L

    /** Seconds left before the next episode plays; the card shows while this is set. */
    private var nextCountdown by mutableStateOf<Int?>(null)
    /** At the end, after "Watch Credits": the card waits for OK instead of counting down. */
    private var nextWaiting by mutableStateOf(false)
    private var nextDismissed = false

    /** Tracks chosen in this show (now or in an earlier episode); saved with the progress. */
    private var audioPick: TrackPick? = null
    private var subtitlePick: TrackPick? = null
    private var picksApplied = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        request = requestFrom(intent) ?: run { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { PlayerTheme { PlayerScreen() } }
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
        when (val source = request.source) {
            is MediaSource.TorrentItem -> {
                val client = model.client ?: run {
                    phase = Phase.Failed("No TorrServer configured. Set the server address in Settings.")
                    return
                }
                url = client.streamUrl(source.hash, source.fileIndex, request.fileName)
                headers = client.streamHeaders
                pollServerStatus(client, source.hash)
                next = request.next
                if (next == null) lifecycleScope.launch { next = model.nextEpisode(source.hash, source.fileIndex) }
            }
            is MediaSource.Url -> url = source.url
        }
        streamUrl = url

        model.syncBeforePlay()
        pendingResume = model.store.progress(request.source.key)?.takeIf { it.isResumable }
        if (isFinishing) return

        val dataSource = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(headers)
            .setUserAgent("Player/0.1 (Android TV)")
            .setConnectTimeoutMs(30_000)
            // Torrent streams can pause while the server waits for pieces.
            .setReadTimeoutMs(60_000)
            .setAllowCrossProtocolRedirects(true)
        val loadControl = DefaultLoadControl.Builder()
            // Buffer further ahead than for a CDN, but cap memory: 4K remuxes run 60+ Mbit/s.
            .setBufferDurationsMs(30_000, 90_000, 2_500, 5_000)
            // ExoPlayer's buffer lives on the Java heap. A fixed 192 MB filled the whole heap on a
            // Mi TV (192 MB limit) during 4K playback and crashed with OutOfMemoryError, so take a
            // third of what this process may use: ~170 MB with largeHeap's 512 MB.
            .setTargetBufferBytes(minOf(192L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 3).toInt())
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val renderers = PlayerRenderersFactory(this).setEnableDecoderFallback(true)

        val p = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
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
        val duration = p.duration.takeIf { it != C.TIME_UNSET }?.div(1000.0) ?: return
        if (duration <= 120) return
        val lead = (duration * 0.02).coerceIn(30.0, 60.0)
        val remaining = duration - p.currentPosition / 1000.0
        val countdown = nextCountdown
        when {
            remaining > lead + 5 -> { nextCountdown = null; nextDismissed = false } // seeked back
            remaining > lead || nextDismissed -> {}
            countdown == null -> nextCountdown = NEXT_COUNTDOWN
            !p.isPlaying -> {}
            countdown <= 1 -> playNext()
            else -> nextCountdown = countdown - 1
        }
    }

    private fun playNext() {
        val next = next ?: return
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
                    else -> playNext()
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

        override fun onPlayerError(error: PlaybackException) {
            statusJob?.cancel()
            // The error panel takes over; the transport controls would only sit behind it.
            playerView?.useController = false
            phase = Phase.Failed(describe(error))
        }
    }

    private fun onFirstReady() {
        phase = Phase.Playing
        statusJob?.cancel()
        serverStatus = null
        val p = player ?: return
        mediaInfo = describeMedia(p)
        pendingResume?.let { resume ->
            val from = if (resume.deviceID == model.deviceID) "" else " (watched on ${resume.deviceName})"
            resumeNotice = "Resumed at ${formatTime(resume.position)}$from  ·  Press ▲ to start over"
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
                deviceID = model.deviceID, deviceName = model.deviceName, next = next,
                audio = audioPick, subtitles = subtitlePick,
            )
        )
    }

    // Server status while buffering

    private fun pollServerStatus(client: TorrServerClient, hash: String) {
        statusJob = lifecycleScope.launch {
            while (isActive) {
                runCatching { client.get(hash) }.getOrNull()?.let { serverStatus = describe(it) }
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
        val cause = generateSequence(error.cause) { it.cause }.lastOrNull()?.message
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
        val audio = p.audioFormat?.let { a ->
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
            listOfNotNull(name, channels).joinToString(" ")
        }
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
        val view = playerView
        if (phase != Phase.Playing || view == null) return super.dispatchKeyEvent(event)

        // Next-episode card: OK plays it now; Back keeps watching the credits.
        if ((nextCountdown != null || nextWaiting) && !view.isControllerFullyVisible) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN) playNext()
                    return true
                }
                KeyEvent.KEYCODE_BACK -> if (nextCountdown != null) {
                    if (event.action == KeyEvent.ACTION_DOWN) { nextCountdown = null; nextDismissed = true }
                    return true
                }
            }
        }

        if (resumeNotice != null && event.keyCode == KeyEvent.KEYCODE_DPAD_UP && !view.isControllerFullyVisible) {
            if (event.action == KeyEvent.ACTION_DOWN) startOver()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && view.isControllerFullyVisible) {
            // First Back hides the controls; the next one leaves the player.
            if (event.action == KeyEvent.ACTION_DOWN) view.hideController()
            return true
        }
        return view.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    // UI

    @Composable
    private fun PlayerScreen() {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = true
                        controllerShowTimeoutMs = 4_000
                        setShowSubtitleButton(true)
                        setShowNextButton(false)
                        setShowPreviousButton(false)
                        setShowShuffleButton(false)
                        setKeepContentOnPlayerReset(true)
                        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                            controlsVisible = visibility == View.VISIBLE
                        })
                        player = this@PlayerActivity.player
                        playerView = this
                    }
                },
            )

            // Title above the controls.
            AnimatedVisibility(controlsVisible && phase == Phase.Playing, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopStart)) {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                        .padding(horizontal = 58.dp, vertical = 32.dp)
                ) {
                    Text(request.fileName, style = MaterialTheme.typography.titleLarge, color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    request.collectionTitle?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = AppColors.secondaryText,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            AnimatedVisibility(mediaInfo != null && !controlsVisible, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 36.dp)) {
                Panel { Text(mediaInfo ?: "", style = MaterialTheme.typography.bodyMedium, color = Color.White) }
            }

            AnimatedVisibility(resumeNotice != null && !controlsVisible, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp)) {
                Panel { Text(resumeNotice ?: "", style = MaterialTheme.typography.bodyLarge, color = Color.White) }
            }

            val nextUp = next
            AnimatedVisibility((nextCountdown != null || nextWaiting) && nextUp != null && !controlsVisible,
                enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 48.dp)) {
                Panel(Modifier.widthIn(max = 440.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(nextCountdown?.let { "NEXT EPISODE IN $it" } ?: "NEXT EPISODE",
                            style = MaterialTheme.typography.labelMedium, color = AppColors.secondaryText)
                        Text(nextUp?.let { TitleInfo.episodeLabel(it.title) } ?: "Next episode",
                            style = MaterialTheme.typography.titleLarge, color = Color.White)
                        Text(nextUp?.title ?: "", style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (nextCountdown != null) "OK  Play now   ·   Back  Watch credits" else "OK  Play now",
                            style = MaterialTheme.typography.bodyMedium, color = Color.White,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }

            when (val ph = phase) {
                Phase.Connecting -> Panel(Modifier.align(Alignment.Center)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Opening stream…", style = MaterialTheme.typography.titleLarge, color = Color.White)
                        Text(request.fileName, color = AppColors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        serverStatus?.takeIf { it.isNotEmpty() }?.let { Text(it, color = AppColors.secondaryText) }
                        Text("Press Back to cancel", style = MaterialTheme.typography.bodySmall, color = AppColors.secondaryText)
                    }
                }
                is Phase.Failed -> FailurePanel(ph.message, Modifier.align(Alignment.Center))
                Phase.Playing -> {}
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
