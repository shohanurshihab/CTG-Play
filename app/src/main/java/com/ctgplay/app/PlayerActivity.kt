package com.ctgplay.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import kotlin.math.abs

/**
 * Plays a playlist (one movie, or all episodes of a season) and moves on to the next episode by itself.
 * Works from a remote (left/right seek) and from touch (double-tap to skip 10 s, swipe the left side for
 * brightness and the right side for volume).
 * Extras: urls, names (string lists), subs (JSON array of arrays), start (index), key (movie url).
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView
    private var urls: List<String> = emptyList()
    private var names: List<String> = emptyList()
    private var subs: List<List<String>> = emptyList()
    private var start = 0
    private var key = ""
    private var lastId: String? = null
    private var toast: Toast? = null
    private var locked = false
    private var volumeRow: LinearLayout? = null

    // touch gestures
    private var swiped = false
    private var volF = -1f

    private fun addPlayerOverlay() {
        val root = findViewById<FrameLayout>(android.R.id.content)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(24, 24, 24, 24)
        }

        fun button(label: String, onClick: () -> Unit): Button =
            Button(this).apply {
                text = label
                setOnClickListener { onClick() }
            }

        bar.addView(button("CC") { showSubtitlePicker() })
        var lockButton: Button? = null
        lockButton = button(if (locked) "Unlock" else "Lock") {
            locked = !locked
            lockButton?.text = if (locked) "Unlock" else "Lock"
            view.useController = !locked
            hint(if (locked) "Player locked" else "Player unlocked")
        }
        bar.addView(lockButton)
        bar.addView(button("External") { openExternal() })
        bar.addView(button("Share") { shareVideo() })
        volumeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val label = TextView(this@PlayerActivity).apply {
                text = "Volume "
                setTextColor(Color.WHITE)
                setPadding(24, 24, 8, 24)
            }
            addView(label)
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val slider = SeekBar(this@PlayerActivity).apply {
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) {
                        if (fromUser) am.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            slider.max = max
            slider.progress = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            addView(slider, LinearLayout.LayoutParams(500, ViewGroup.LayoutParams.WRAP_CONTENT))
            visibility = View.GONE
        }
        bar.addView(button("Volume") {
            volumeRow?.visibility = if (volumeRow?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP or android.view.Gravity.END,
        )
        root.addView(bar, params)
        val volumeParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP or android.view.Gravity.START,
        )
        volumeParams.topMargin = 180
        root.addView(volumeRow, volumeParams)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        urls = intent.getStringArrayListExtra("urls") ?: arrayListOf()
        names = intent.getStringArrayListExtra("names") ?: arrayListOf()
        start = intent.getIntExtra("start", 0)
        key = intent.getStringExtra("key") ?: ""
        val sj = try {
            JSONArray(intent.getStringExtra("subs") ?: "[]")
        } catch (e: Exception) {
            JSONArray()
        }
        subs = (0 until sj.length()).map { i ->
            val a = sj.optJSONArray(i)
            if (a == null) emptyList<String>() else (0 until a.length()).map { a.getString(it) }
        }

        if (urls.isEmpty()) {
            finish()
            return
        }

        view = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            controllerShowTimeoutMs = 4000
        }
        val root = FrameLayout(this)
        root.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        setContentView(root)
        addPlayerOverlay()

        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val p = player ?: return false
                if (e.x < view.width / 2f) {
                    p.seekBack()
                    hint("<<  10 s")
                } else {
                    p.seekForward()
                    hint("10 s  >>")
                }
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (locked) return true
                if (e1 == null) return false
                if (abs(distanceY) < abs(distanceX)) return false
                swiped = true
                adjust(e1.x < view.width / 2f, distanceY)
                return true
            }
        })
        view.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) volF = -1f
            gestures.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_UP && swiped) {
                swiped = false
                true // a swipe should not also toggle the controls
            } else {
                false
            }
        }
    }

    /** Left half: brightness, right half: volume. [dy] is positive when the finger moves up. */
    private fun adjust(left: Boolean, dy: Float) {
        val delta = dy / view.height.coerceAtLeast(1).toFloat() * 1.6f
        if (left) {
            val lp = window.attributes
            val cur = if (lp.screenBrightness < 0f) 0.5f else lp.screenBrightness
            lp.screenBrightness = (cur + delta).coerceIn(0.02f, 1f)
            window.attributes = lp
            hint("Brightness " + (lp.screenBrightness * 100f).toInt() + "%")
        } else {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (volF < 0f) volF = am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
            volF = (volF + delta * max).coerceIn(0f, max.toFloat())
            am.setStreamVolume(AudioManager.STREAM_MUSIC, volF.toInt(), 0)
            hint("Volume " + (volF / max.toFloat() * 100f).toInt() + "%")
        }
    }

    override fun onStart() {
        super.onStart()
        if (urls.isNotEmpty()) startPlayback()
    }

    private fun startPlayback() {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Net.UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(30000)

        // DefaultDataSource also reads local files (downloads)
        val p = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        p.setPauseAtEndOfMediaItems(!Store.autoNext)

        val subsOn = Store.subsDefault
        val items = urls.mapIndexed { i, u ->
            val sl = subs.getOrNull(i).orEmpty().mapIndexed { j, s ->
                val mime = when (Names.ext(s.substringBefore('?'))) {
                    "vtt" -> MimeTypes.TEXT_VTT
                    "ass", "ssa" -> MimeTypes.TEXT_SSA
                    else -> MimeTypes.APPLICATION_SUBRIP
                }
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(s))
                    .setMimeType(mime)
                    .setLabel(Uri.decode(s.substringAfterLast('/')))
                    .setSelectionFlags(if (j == 0 && subsOn) C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
            }
            MediaItem.Builder()
                .setMediaId(u)
                .setUri(u)
                .setSubtitleConfigurations(sl)
                .build()
        }

        val startIdx = start.coerceIn(0, items.size - 1)
        p.setMediaItems(items, startIdx, Store.getPos(urls[startIdx]))
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                showError(error)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    lastId?.let { Store.setDone(it, true) } // previous episode finished
                }
                lastId = mediaItem?.mediaId
                val idx = player?.currentMediaItemIndex ?: 0
                names.getOrNull(idx)?.let { if (it.isNotEmpty()) hint(it) }
            }
        })
        p.prepare()
        p.playWhenReady = true

        view.player = p
        player = p
    }

    private fun savePosition() {
        val p = player ?: return
        val id = p.currentMediaItem?.mediaId ?: return
        val dur = p.duration
        val pos = p.currentPosition
        val known = dur != C.TIME_UNSET && dur > 0
        if (known && pos > dur - 60_000) {
            Store.setDone(id, true) // finished
            if (key.isNotEmpty()) Store.setFrac(key, 1f)
        } else if (pos > 15_000) {
            Store.setPos(id, pos)
            if (key.isNotEmpty() && known) Store.setFrac(key, pos.toFloat() / dur.toFloat())
        }
    }

    override fun onStop() {
        super.onStop()
        savePosition()
        player?.let { start = it.currentMediaItemIndex }
        if (::view.isInitialized) view.player = null
        player?.release()
        player = null
    }

    private fun showError(e: PlaybackException) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Can't play this file")
            .setMessage(
                "${e.errorCodeName}\n\nThis device may not support the video or audio format. " +
                    "You can try an external player such as VLC or MX Player."
            )
            .setPositiveButton("Open external player") { _, _ -> openExternal() }
            .setNegativeButton("Close") { _, _ -> finish() }
            .show()
    }

    private fun openExternal() {
        val url = urls.getOrNull(player?.currentMediaItemIndex ?: start) ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "video/*"))
        } catch (e: Exception) {
            Toast.makeText(this, "No external player installed", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareVideo() {
        val url = urls.getOrNull(player?.currentMediaItemIndex ?: start) ?: return
        val name = names.getOrNull(player?.currentMediaItemIndex ?: start) ?: "Video"
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, name)
            .putExtra(Intent.EXTRA_TEXT, url)
        startActivity(Intent.createChooser(send, "Share video"))
    }

    private fun showSubtitlePicker() {
        val p = player ?: return
        val idx = p.currentMediaItemIndex
        val labels = mutableListOf("Off")
        labels += subs.getOrNull(idx).orEmpty().map { s ->
            Uri.decode(s.substringAfterLast('/').substringBefore('?'))
        }
        if (labels.size == 1) {
            Toast.makeText(this, "No subtitles for this file", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Subtitles")
            .setItems(labels.toTypedArray()) { _, i ->
                val textTracks = p.currentTracks.groups.filter { group ->
                    group.type == C.TRACK_TYPE_TEXT
                }
                val trackIndex = i - 1
                val builder = TrackSelectionParameters.Builder(this)
                if (i == 0) {
                    builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                } else {
                    builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    if (trackIndex >= 0) {
                        var remaining = trackIndex
                        for (group in textTracks) {
                            for (j in 0 until group.length) {
                                if (remaining == 0) {
                                    builder.addOverride(
                                        TrackSelectionOverride(group.mediaTrackGroup, listOf(j))
                                    )
                                    break
                                }
                                remaining--
                            }
                        }
                    }
                }
                p.trackSelectionParameters = builder.build()
                hint(if (i == 0) "Subtitles off" else labels[i])
            }
            .show()
    }

    private fun hint(text: String) {
        toast?.cancel()
        toast = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }

    /** With the controls hidden, left/right on the remote seek 10 seconds. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (locked) return true
        val p = player
        if (p != null && !view.isControllerFullyVisible && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    p.seekBack()
                    hint("<<  ${fmtTime(p.currentPosition)}")
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    p.seekForward()
                    hint(">>  ${fmtTime(p.currentPosition)}")
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
