package com.ctgplay.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.view.ViewGroup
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Plays a playlist (one movie, or all episodes of a season) and moves on to the next episode by itself.
 * Works from a remote (left/right seek) and from touch (double-tap to skip 10 s, swipe the left side for
 * brightness and the right side for volume).
 * Extras: urls, names (string lists), subs (JSON array of arrays), start (index), key (movie url).
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {
    private data class ServerOption(val url: String, val label: String)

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
    private var servers: List<ServerOption> = emptyList()
    private var serverIndex = 0
    private var serverButton: TextView? = null

    // touch gestures
    private var swiped = false
    private var volF = -1f

    private fun addPlayerControls() {
        val basic = view.findViewById<LinearLayout>(androidx.media3.ui.R.id.exo_basic_controls)
        val extra = view.findViewById<LinearLayout>(androidx.media3.ui.R.id.exo_extra_controls)
        serverButton = addControl(basic, "Server") { showServerPicker() }
        var lockButton: TextView? = null
        lockButton = addControl(extra, "Lock") {
            locked = !locked
            lockButton?.text = if (locked) "Unlock" else "Lock"
            hint(if (locked) "Player locked" else "Player unlocked")
        }
        addControl(extra, "CC") { showSubtitlePicker() }
        addControl(extra, "External") { openExternal() }
        addControl(extra, "Share") { shareVideo() }
        addControl(extra, "Volume") { showVolumeControl() }
    }

    private fun addControl(parent: LinearLayout, label: String, action: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            setPadding(10, 8, 10, 8)
            setOnClickListener {
                view.showController()
                action()
            }
            parent.addView(
                this,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }

    private fun showVolumeControl() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val slider = SeekBar(this).apply {
            this.max = max
            progress = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) am.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Volume")
            .setView(slider)
            .setPositiveButton("Done", null)
            .create()
        dialog.setOnDismissListener { view.showController() }
        dialog.show()
    }

    private fun showServerPicker() {
        if (servers.size < 2) {
            hint("No other servers available")
            return
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Choose server")
            .setSingleChoiceItems(servers.mapIndexed { i, s ->
                (if (i == serverIndex) "✓ " else "") + s.label
            }.toTypedArray(), serverIndex) { dialog, which ->
                dialog.dismiss()
                if (which != serverIndex) switchServer(which)
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnDismissListener { view.showController() }
        dialog.show()
    }

    private fun switchServer(index: Int) {
        if (index !in servers.indices) return
        val oldPlayer = player ?: return
        serverButton?.isEnabled = false
        val oldIndex = oldPlayer.currentMediaItemIndex
        val currentName = names.getOrNull(oldIndex).orEmpty()
        val position = oldPlayer.currentPosition
        val option = servers[index]
        CoroutineScope(Dispatchers.Main).launch {
            try {
                val folder = loadServerFolder(option.url, currentName)
                if (folder.videos.isEmpty()) throw IllegalStateException("No videos found on ${option.label}")
                val oldName = currentName.substringAfterLast('/').substringBeforeLast('.')
                val nextIndex = folder.videos.indexOfFirst {
                    Names.baseName(it.name).equals(oldName, ignoreCase = true)
                }.takeIf { it >= 0 } ?: oldIndex.coerceIn(folder.videos.indices)
                val nextUrls = folder.videos.map { it.url }
                val nextNames = folder.videos.map { Names.baseName(it.name) }
                val nextSubs = folder.videos.map { Names.subsFor(folder, it).map(DirEntry::url) }
                val nextItems = buildMediaItems(nextUrls, nextSubs)
                oldPlayer.setMediaItems(nextItems, nextIndex, position)
                oldPlayer.prepare()
                oldPlayer.playWhenReady = true
                urls = nextUrls
                names = nextNames
                subs = nextSubs
                start = nextIndex
                serverIndex = index
                serverButton?.text = "Server: ${option.label}"
                hint("Playing from ${option.label}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@PlayerActivity, e.message ?: "Could not switch server", Toast.LENGTH_LONG).show()
            } finally {
                serverButton?.isEnabled = true
                view.showController()
            }
        }
    }

    private suspend fun loadServerFolder(url: String, currentName: String): Folder {
        if (Names.isVideo(Uri.decode(Uri.parse(url).lastPathSegment.orEmpty()))) {
            val parent = url.substringBeforeLast('/') + "/"
            val folder = Net.folder(parent)
            val target = Uri.decode(Uri.parse(url).lastPathSegment.orEmpty())
            val video = folder.videos.firstOrNull { it.name.equals(target, ignoreCase = true) }
                ?: DirEntry(target, url, false, 0, 0)
            return Folder(listOf(video), folder.subs, emptyList())
        }

        val folder = Net.folder(url)
        if (folder.videos.isNotEmpty() || folder.dirs.isEmpty()) return folder
        val seasonMatch = Regex("(?i)s(\\d{1,2})e\\d{1,3}").find(currentName)?.groupValues?.get(1)?.toIntOrNull()
        val seasons = folder.dirs.sortedWith(compareBy({ seasonNumber(it.name) != seasonMatch }, { Names.natKey(it.name) }))
        var fallback: Folder? = null
        for (season in seasons) {
            val candidate = Net.folder(season.url)
            if (fallback == null && candidate.videos.isNotEmpty()) fallback = candidate
            if (candidate.videos.any { Names.baseName(it.name).equals(currentName, ignoreCase = true) }) return candidate
            if (seasonMatch != null && seasonNumber(season.name) == seasonMatch && candidate.videos.isNotEmpty()) {
                return candidate
            }
        }
        return fallback ?: folder
    }

    private fun seasonNumber(name: String): Int? =
        Regex("(?i)season\\s*(\\d+)|s(\\d+)").find(name)?.let {
            (it.groupValues[1].ifEmpty { it.groupValues[2] }).toIntOrNull()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        urls = intent.getStringArrayListExtra("urls") ?: arrayListOf()
        names = intent.getStringArrayListExtra("names") ?: arrayListOf()
        start = intent.getIntExtra("start", 0)
        key = intent.getStringExtra("key") ?: ""
        val serverJson = try {
            JSONArray(intent.getStringExtra("servers") ?: "[]")
        } catch (e: Exception) {
            JSONArray()
        }
        servers = (0 until serverJson.length()).mapNotNull { i ->
            val option = serverJson.optJSONObject(i) ?: return@mapNotNull null
            val url = option.optString("url")
            if (url.isBlank()) null else ServerOption(url, option.optString("label", Uri.parse(url).host ?: url))
        }
        if (servers.isEmpty() && key.isNotBlank()) servers = listOf(ServerOption(key, Uri.parse(key).host ?: key))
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
        addPlayerControls()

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

        val items = buildMediaItems(urls, subs)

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
        serverButton?.text = servers.getOrNull(serverIndex)?.let { "Server: ${it.label}" } ?: "Server"
    }

    private fun buildMediaItems(itemUrls: List<String>, itemSubs: List<List<String>>): List<MediaItem> {
        val subsOn = Store.subsDefault
        return itemUrls.mapIndexed { i, u ->
            val sl = itemSubs.getOrNull(i).orEmpty().mapIndexed { j, s ->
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
        if (locked && event.action == KeyEvent.ACTION_DOWN && !view.isControllerFullyVisible &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        ) return true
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
