package com.example.tvplayer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.Locale
import kotlin.math.abs

/** One line of the in-player settings menu. */
private class Setting(
    val label: () -> String,
    val onLeft: ((Boolean) -> Unit)? = null,
    val onRight: ((Boolean) -> Unit)? = null,
    val onOk: (() -> Unit)? = null,
    val multiline: Boolean = false
)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        private const val REQ_SUB = 21
        private val RESIZE_MODES = intArrayOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL
        )
        private val RESIZE_LABELS = arrayOf("Fit", "Zoom (crop)", "Stretch")

        private val HANDLED = setOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_CAPTIONS
        )

        fun intent(ctx: Context, paths: Array<String>, index: Int): Intent =
            Intent(ctx, PlayerActivity::class.java)
                .putExtra("paths", paths)
                .putExtra("index", index)
    }

    private lateinit var store: Store
    private lateinit var playerView: PlayerView
    private lateinit var subText: TextView
    private lateinit var bar: View
    private lateinit var barTitle: TextView
    private lateinit var barProgress: ProgressBar
    private lateinit var barTime: TextView
    private lateinit var barStatus: TextView
    private lateinit var msgView: TextView
    private lateinit var menuPanel: LinearLayout
    private lateinit var settings: List<Setting>

    private var player: ExoPlayer? = null
    private var paths: Array<String> = emptyArray()
    private var index = 0
    private val handler = Handler(Looper.getMainLooper())

    private var cues: List<Cue> = emptyList()
    private var subFile: File? = null
    private var subOn = true
    private var delayMs = 0L

    private var menuOpen = false
    private var menuSel = 0
    private var swallowBackUp = false
    private var tick = 0

    // fast, debounced seeking
    private var seekTarget = -1L
    private var seekAccum = 0L

    // start-up diagnostics (shown in the menu)
    private var loadStartMs = 0L
    private var firstFrameMs = -1L
    private var decoderName = ""
    private var decoderInitMs = -1L

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)

        store = Store(this)
        paths = intent.getStringArrayExtra("paths") ?: emptyArray()
        if (paths.isEmpty()) {
            finish()
            return
        }
        index = intent.getIntExtra("index", 0).coerceIn(0, paths.size - 1)

        playerView = findViewById(R.id.player_view)
        subText = findViewById(R.id.sub_text)
        bar = findViewById(R.id.bar)
        barTitle = findViewById(R.id.bar_title)
        barProgress = findViewById(R.id.bar_progress)
        barTime = findViewById(R.id.bar_time)
        barStatus = findViewById(R.id.bar_status)
        msgView = findViewById(R.id.msg)
        menuPanel = findViewById(R.id.menu_panel)

        playerView.resizeMode = RESIZE_MODES[store.resize.coerceIn(0, RESIZE_MODES.size - 1)]
        subOn = store.subOn
        applySubSize()
        settings = buildSettings()
    }

    override fun onStart() {
        super.onStart()
        if (paths.isEmpty()) return
        createPlayer()
        handler.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        if (paths.isEmpty()) return
        handler.removeCallbacksAndMessages(null)
        seekTarget = -1L
        savePos()
        player?.release()
        player = null
        playerView.player = null
        menuOpen = false
        menuPanel.visibility = View.GONE
    }

    private fun createPlayer() {
        // Small buffers = low memory use on a weak TV.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(8000, 15000, 500, 1500)
            .setTargetBufferBytes(24 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        // Decoder fallback: if the hardware decoder fails, try any other decoder on the TV.
        val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true)

        val p = ExoPlayer.Builder(this, renderers).setLoadControl(loadControl).build()
        // We draw subtitles ourselves, so switch off the built-in subtitle tracks.
        p.trackSelectionParameters = p.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        // Jump to the nearest key-frame instead of decoding every frame in between.
        // This is what makes +10 / -10 seconds feel instant on a weak processor.
        p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        p.addListener(listener)
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                this@PlayerActivity.decoderName = decoderName
                decoderInitMs = initializationDurationMs
                if (menuOpen) renderMenu()
            }
        })
        playerView.player = p
        player = p
        loadCurrent()
    }

    private fun loadCurrent() {
        val p = player ?: return
        val path = paths[index]
        val file = File(path)
        barTitle.text = file.nameWithoutExtension
        delayMs = store.delay(path)
        seekTarget = -1L
        seekAccum = 0L
        firstFrameMs = -1L
        decoderName = ""
        decoderInitMs = -1L
        subFile = null
        cues = emptyList()

        var start = C.TIME_UNSET
        if (store.canResume(path)) start = store.position(path)
        loadStartMs = SystemClock.elapsedRealtime()
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)), start)
        p.prepare()
        p.playWhenReady = true

        val resumeNote = if (start != C.TIME_UNSET) "Resuming from " + fmtTime(start) else null
        if (resumeNote != null) showMsg(resumeNote, 3500)
        showBar()
        findSubtitlesInBackground(file, path, resumeNote)
    }

    /** Looking through the folder can be slow on a USB drive, so it never blocks the video from starting. */
    private fun findSubtitlesInBackground(file: File, path: String, resumeNote: String?) {
        val enc = store.encoding
        Thread {
            val saved = store.subFile(path)?.let { File(it) }?.takeIf { it.exists() }
            val sub = saved ?: findSidecar(file)
            val parsed = if (sub == null) emptyList() else try {
                SubParser.parse(sub, enc)
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isFinishing || paths.getOrNull(index) != path) return@runOnUiThread
                subFile = sub
                cues = parsed
                if (sub == null) {
                    showMsg((if (resumeNote != null) resumeNote + "\n" else "") +
                        "No subtitle file found.  Press UP to add one.", 3500)
                } else if (parsed.isEmpty()) {
                    showMsg("Couldn't read this subtitle file.\nTry another text encoding in the menu.", 4000)
                }
            }
        }.start()
    }

    // ---------------------------------------------------------------- player events

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) onFinished()
        }

        override fun onPlayerError(error: PlaybackException) {
            showMsg(friendlyError(error), 9000)
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (menuOpen) renderMenu()
        }

        override fun onRenderedFirstFrame() {
            firstFrameMs = SystemClock.elapsedRealtime() - loadStartMs
            if (menuOpen) renderMenu()
        }
    }

    private fun friendlyError(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
            "This TV can't decode this video or audio format.\nTry a 1080p H.264 version of the file."
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
            "This file type isn't supported, or the file is damaged."
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            "File not found. Is the USB drive still plugged in?"
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
            "No permission to read this file."
        else -> "Can't play this file (" + e.errorCodeName + ")"
    }

    private fun onFinished() {
        val d = player?.duration ?: C.TIME_UNSET
        if (d != C.TIME_UNSET && d > 0) store.savePosition(paths[index], d, d)
        if (index + 1 < paths.size) {
            index++
            loadCurrent()
        } else {
            finish()
        }
    }

    private fun skip(dir: Int) {
        val n = index + dir
        if (n < 0 || n >= paths.size) {
            showMsg(if (dir > 0) "This is the last video" else "This is the first video")
            return
        }
        savePos()
        index = n
        loadCurrent()
    }

    private fun savePos() {
        val p = player ?: return
        if (index >= paths.size) return
        val d = p.duration
        if (d == C.TIME_UNSET || d <= 0) return
        val pos = p.currentPosition
        store.savePosition(paths[index], pos, d)
        if (pos > 10_000) store.lastVideo = paths[index]
    }

    // ---------------------------------------------------------------- ticker (subtitles + progress)

    private val ticker = object : Runnable {
        override fun run() {
            val p = player
            if (p != null) {
                updateSubtitle(p.currentPosition)
                if (bar.visibility == View.VISIBLE) updateBar()
                tick++
                if (tick % 40 == 0) savePos()
            }
            handler.postDelayed(this, 150)
        }
    }

    private fun updateSubtitle(pos: Long) {
        var t: String? = null
        if (subOn && cues.isNotEmpty()) t = SubParser.find(cues, pos - delayMs)
        if (t == null && menuOpen && subOn) t = "Sample subtitle text"
        if (t == null) {
            if (subText.visibility != View.GONE) subText.visibility = View.GONE
        } else {
            if (subText.text.toString() != t) subText.text = t
            if (subText.visibility != View.VISIBLE) subText.visibility = View.VISIBLE
        }
    }

    private fun applySubSize() {
        subText.setTextSize(TypedValue.COMPLEX_UNIT_SP, store.subSize)
    }

    // ---------------------------------------------------------------- small overlays

    private val hideMsg = Runnable { msgView.visibility = View.GONE }
    private val hideBar = Runnable { bar.visibility = View.GONE }

    private fun showMsg(text: String, ms: Long = 1500) {
        msgView.text = text
        msgView.visibility = View.VISIBLE
        handler.removeCallbacks(hideMsg)
        handler.postDelayed(hideMsg, ms)
    }

    private fun showBar() {
        if (menuOpen) return
        bar.visibility = View.VISIBLE
        updateBar()
        handler.removeCallbacks(hideBar)
        if (player?.playWhenReady == true) handler.postDelayed(hideBar, 3500)
    }

    private fun updateBar() {
        val p = player ?: return
        val d = if (p.duration == C.TIME_UNSET) 0L else p.duration
        val pos = if (seekTarget >= 0) seekTarget else p.currentPosition
        barProgress.progress = if (d > 0) (pos * 1000 / d).toInt().coerceIn(0, 1000) else 0
        barTime.text = fmtTime(pos) + " / " + fmtTime(d)
        barStatus.text = if (!p.playWhenReady) "PAUSED" else ""
    }

    // ---------------------------------------------------------------- remote control

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && menuOpen) {
                closeMenu()
                swallowBackUp = true
                return true
            }
            if (event.action == KeyEvent.ACTION_UP && swallowBackUp) {
                swallowBackUp = false
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (code in HANDLED) {
            if (event.action == KeyEvent.ACTION_DOWN) handleKey(code, event)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleKey(code: Int, e: KeyEvent) {
        if (menuOpen) {
            menuKey(code, e)
            return
        }
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> seekBy(-10_000L, e)
            KeyEvent.KEYCODE_DPAD_RIGHT -> seekBy(10_000L, e)
            KeyEvent.KEYCODE_MEDIA_REWIND -> seekBy(-30_000L, e)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seekBy(30_000L, e)
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU ->
                if (e.repeatCount == 0) openMenu()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                if (e.repeatCount == 0) togglePlay()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (player?.playWhenReady == false) togglePlay()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (player?.playWhenReady == true) togglePlay()
            KeyEvent.KEYCODE_MEDIA_NEXT -> if (e.repeatCount == 0) skip(1)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (e.repeatCount == 0) skip(-1)
            KeyEvent.KEYCODE_CAPTIONS -> if (e.repeatCount == 0) toggleSubs()
        }
    }

    private val doSeek = Runnable {
        val p = player
        if (p != null && seekTarget >= 0) p.seekTo(seekTarget)
        seekTarget = -1L
        seekAccum = 0L
    }

    /**
     * Presses are collected for a moment and then one single seek is made,
     * so tapping RIGHT three times is one fast +30 s jump instead of three slow ones.
     * The bar and message update instantly.
     */
    private fun seekBy(delta: Long, e: KeyEvent) {
        val rc = e.repeatCount
        val step = when {
            rc == 0 -> delta
            rc >= 8 && rc % 4 == 0 -> delta * 3   // holding the button jumps further
            else -> return
        }
        val p = player ?: return
        val dur = if (p.duration == C.TIME_UNSET) Long.MAX_VALUE else p.duration
        val base = if (seekTarget >= 0) seekTarget else p.currentPosition
        seekTarget = (base + step).coerceIn(0L, (dur - 1000).coerceAtLeast(0L))
        seekAccum += step
        handler.removeCallbacks(doSeek)
        handler.postDelayed(doSeek, 250)
        showMsg((if (seekAccum > 0) "+" else "-") + (abs(seekAccum) / 1000) + " s")
        showBar()
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_IDLE) {
            p.prepare()
            p.playWhenReady = true
            return
        }
        p.playWhenReady = !p.playWhenReady
        showBar()
        if (!p.playWhenReady) savePos()
    }

    // ---------------------------------------------------------------- subtitles

    private fun loadSubs(file: File?) {
        subFile = file
        cues = emptyList()
        if (file == null) return
        val enc = store.encoding
        Thread {
            val parsed = try {
                SubParser.parse(file, enc)
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (subFile == file) {
                    cues = parsed
                    if (parsed.isEmpty()) showMsg("Couldn't read this subtitle file.\nTry another text encoding in the menu.", 4000)
                }
            }
        }.start()
    }

    private fun toggleSubs() {
        subOn = !subOn
        store.subOn = subOn
        showMsg(if (subOn) "Subtitles ON" else "Subtitles OFF")
    }

    private fun changeSize(d: Float) {
        store.subSize = (store.subSize + d).coerceIn(16f, 100f)
        applySubSize()
    }

    private fun changeDelay(d: Long) {
        delayMs = (delayMs + d).coerceIn(-60_000L, 60_000L)
        store.saveDelay(paths[index], delayMs)
    }

    private fun delayText(): String {
        if (delayMs == 0L) return "0.0 s  (in sync)"
        val s = String.format(Locale.US, "%+.1f s", delayMs / 1000.0)
        return s + if (delayMs > 0) "  (later)" else "  (earlier)"
    }

    private fun openSubPicker() {
        closeMenu()
        val dir = File(paths[index]).parent
        startActivityForResult(FileBrowserActivity.subtitleIntent(this, dir), REQ_SUB)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SUB && resultCode == RESULT_OK) {
            val path = data?.getStringExtra("path") ?: return
            store.saveSubFile(paths[index], path)
            subOn = true
            store.subOn = true
            if (player != null) loadSubs(File(path))
        }
    }

    // ---------------------------------------------------------------- audio, picture

    private fun audioTracks(): List<Pair<Tracks.Group, Int>> {
        val out = ArrayList<Pair<Tracks.Group, Int>>()
        val tracks = player?.currentTracks ?: return out
        for (g in tracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) {
                if (g.isTrackSupported(i)) out.add(Pair(g, i))
            }
        }
        return out
    }

    private fun audioLabel(g: Tracks.Group, i: Int): String {
        val f = g.getTrackFormat(i)
        val lab = f.label
        val name: String = if (!lab.isNullOrBlank()) {
            lab
        } else {
            val lang = f.language
            if (lang != null && lang != "und") Locale(lang).displayLanguage.ifBlank { lang } else "Track " + (i + 1)
        }
        val ch = if (f.channelCount != Format.NO_VALUE) "  " + f.channelCount + "ch" else ""
        return name + ch
    }

    private fun audioText(): String {
        val list = audioTracks()
        if (list.isEmpty()) return "Audio:  (loading...)"
        val cur = list.indexOfFirst { it.first.isTrackSelected(it.second) }
        val shown = if (cur >= 0) cur else 0
        val label = audioLabel(list[shown].first, list[shown].second)
        return if (list.size > 1) "Audio:  <  " + label + "  (" + (shown + 1) + "/" + list.size + ")  >"
        else "Audio:  " + label
    }

    private fun cycleAudio(dir: Int) {
        val list = audioTracks()
        if (list.size < 2) {
            showMsg("Only one audio track")
            return
        }
        val cur = list.indexOfFirst { it.first.isTrackSelected(it.second) }.coerceAtLeast(0)
        val next = (cur + dir + list.size) % list.size
        val g = list[next].first
        val i = list[next].second
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters
            .buildUpon()
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
            .build()
    }

    private fun cycleResize(dir: Int) {
        val n = (store.resize + dir + RESIZE_MODES.size) % RESIZE_MODES.size
        store.resize = n
        playerView.resizeMode = RESIZE_MODES[n]
    }

    private fun cycleEncoding(dir: Int) {
        store.encoding = (store.encoding + dir + ENC_LABELS.size) % ENC_LABELS.size
        loadSubs(subFile)
    }

    // ---------------------------------------------------------------- settings menu

    private val menuCloser = Runnable { closeMenu() }

    private fun buildSettings(): List<Setting> = listOf(
        Setting(
            label = { "Subtitles:  " + if (subOn) "ON" else "OFF" },
            onLeft = { toggleSubs() },
            onRight = { toggleSubs() },
            onOk = { toggleSubs() }
        ),
        Setting(
            label = { "Subtitle file:  " + (subFile?.name ?: "none") + "   (OK = choose)" },
            onOk = { openSubPicker() }
        ),
        Setting(
            label = { "Subtitle size:  <  " + store.subSize.toInt() + "  >" },
            onLeft = { changeSize(-2f) },
            onRight = { changeSize(2f) }
        ),
        Setting(
            label = { "Subtitle timing:  <  " + delayText() + "  >" },
            onLeft = { fast -> changeDelay(if (fast) -200L else -100L) },
            onRight = { fast -> changeDelay(if (fast) 200L else 100L) },
            onOk = {
                delayMs = 0L
                store.saveDelay(paths[index], 0L)
            }
        ),
        Setting(
            label = { audioText() },
            onLeft = { cycleAudio(-1) },
            onRight = { cycleAudio(1) },
            onOk = { cycleAudio(1) }
        ),
        Setting(
            label = { "Picture:  <  " + RESIZE_LABELS[store.resize.coerceIn(0, RESIZE_LABELS.size - 1)] + "  >" },
            onLeft = { cycleResize(-1) },
            onRight = { cycleResize(1) },
            onOk = { cycleResize(1) }
        ),
        Setting(
            label = { "Subtitle text encoding:  <  " + ENC_LABELS[store.encoding.coerceIn(0, ENC_LABELS.size - 1)] + "  >" },
            onLeft = { cycleEncoding(-1) },
            onRight = { cycleEncoding(1) },
            onOk = { cycleEncoding(1) }
        ),
        Setting(label = { infoText() }, multiline = true)
    )

    private fun codecName(mime: String?): String {
        if (mime == null) return "?"
        return when (mime) {
            MimeTypes.VIDEO_H264 -> "H.264"
            MimeTypes.VIDEO_H265 -> "HEVC (H.265)"
            MimeTypes.VIDEO_VP9 -> "VP9"
            MimeTypes.VIDEO_AV1 -> "AV1"
            else -> mime.removePrefix("video/")
        }
    }

    private fun infoText(): String {
        val p = player ?: return "Video info:  -"
        var vf: Format? = null
        for (g in p.currentTracks.groups) {
            if (g.type == C.TRACK_TYPE_VIDEO && g.length > 0) {
                vf = g.getTrackFormat(0)
                if (g.isSelected) break
            }
        }
        val sb = StringBuilder("Video:  ")
        if (vf == null) sb.append("(loading...)")
        else sb.append(codecName(vf.sampleMimeType)).append("  ").append(vf.width).append("x").append(vf.height)
        if (decoderName.isNotEmpty()) {
            val n = decoderName.lowercase(Locale.ROOT)
            val soft = n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains("ffmpeg")
            sb.append("\nDecoder:  ").append(decoderName).append(if (soft) "   (SOFTWARE = slow)" else "   (hardware)")
            if (decoderInitMs >= 0) sb.append("\nDecoder start-up:  ").append(String.format(Locale.US, "%.1f s", decoderInitMs / 1000.0))
        }
        if (firstFrameMs >= 0) sb.append("\nFirst picture after:  ").append(String.format(Locale.US, "%.1f s", firstFrameMs / 1000.0))
        return sb.toString()
    }

    private fun openMenu() {
        menuOpen = true
        menuSel = 0
        bar.visibility = View.GONE
        handler.removeCallbacks(hideBar)
        menuPanel.visibility = View.VISIBLE
        renderMenu()
        scheduleMenuClose()
    }

    private fun closeMenu() {
        menuOpen = false
        menuPanel.visibility = View.GONE
        handler.removeCallbacks(menuCloser)
    }

    private fun scheduleMenuClose() {
        handler.removeCallbacks(menuCloser)
        handler.postDelayed(menuCloser, 12_000)
    }

    private fun menuKey(code: Int, e: KeyEvent) {
        val item = settings[menuSel]
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> menuSel = (menuSel - 1 + settings.size) % settings.size
            KeyEvent.KEYCODE_DPAD_DOWN -> menuSel = (menuSel + 1) % settings.size
            KeyEvent.KEYCODE_DPAD_LEFT -> item.onLeft?.invoke(e.repeatCount >= 10)
            KeyEvent.KEYCODE_DPAD_RIGHT -> item.onRight?.invoke(e.repeatCount >= 10)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (e.repeatCount == 0) item.onOk?.invoke()
            KeyEvent.KEYCODE_MENU -> {
                if (e.repeatCount == 0) closeMenu()
                return
            }
            KeyEvent.KEYCODE_CAPTIONS -> if (e.repeatCount == 0) toggleSubs()
        }
        if (menuOpen) {
            renderMenu()
            scheduleMenuClose()
        }
    }

    private fun renderMenu() {
        menuPanel.removeAllViews()
        val dp = resources.displayMetrics.density
        val padH = (16 * dp).toInt()
        val padV = (9 * dp).toInt()

        val header = TextView(this)
        header.text = "Settings"
        header.setTextColor(0xFFBFD4FF.toInt())
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        header.setPadding(padH, padV, padH, padV)
        menuPanel.addView(header)

        for (i in settings.indices) {
            val tv = TextView(this)
            tv.text = settings[i].label()
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            if (settings[i].multiline) {
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            } else {
                tv.setSingleLine(true)
                tv.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            }
            tv.setPadding(padH, padV, padH, padV)
            if (i == menuSel) {
                tv.setBackgroundResource(R.drawable.glass_selected)
                tv.setTextColor(0xFFFFFFFF.toInt())
            } else {
                tv.setTextColor(if (settings[i].multiline) 0xB3FFFFFF.toInt() else 0xE6FFFFFF.toInt())
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = (3 * dp).toInt()
            menuPanel.addView(tv, lp)
        }

        val footer = TextView(this)
        footer.text = "UP/DOWN = pick     LEFT/RIGHT = change     OK = choose / reset     BACK = close"
        footer.setTextColor(0xFF9E9E9E.toInt())
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        footer.setPadding(padH, padV, padH, padV)
        menuPanel.addView(footer)
    }
}
