package com.ctgplay.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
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
    companion object {
        private const val REQUEST_SUBTITLE = 1001
    }

    private data class ServerOption(val url: String, val label: String)
    private data class SubtitleFile(val uri: Uri, val label: String, val mimeType: String)
    private data class SubtitleTrack(val group: Tracks.Group, val index: Int, val label: String, val supported: Boolean)
    private data class AudioTrack(val group: Tracks.Group, val index: Int, val label: String, val supported: Boolean)

    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView
    private lateinit var rootView: FrameLayout
    private lateinit var lockButton: TextView
    private lateinit var titleOverlay: TextView
    private lateinit var toolRow: LinearLayout
    private lateinit var skipIntroBtn: TextView
    private lateinit var nextCard: LinearLayout
    private lateinit var nextText: TextView
    private val introDone = HashSet<Int>()
    private val nextCancelled = HashSet<Int>()
    private lateinit var adjustmentPanel: LinearLayout
    private lateinit var adjustmentLabel: TextView
    private lateinit var adjustmentSlider: ProgressBar
    private var urls: List<String> = emptyList()
    private var names: List<String> = emptyList()
    private var subs: List<List<String>> = emptyList()
    private var start = 0
    private var key = ""
    private var showName = ""
    private var lastId: String? = null
    private var toast: Toast? = null
    private var locked = false
    private var servers: List<ServerOption> = emptyList()
    private var serverIndex = 0
    private var serverButton: View? = null
    private val uploadedSubs = mutableMapOf<String, SubtitleFile>()
    private val handler = Handler(Looper.getMainLooper())
    private val hideLockButton = Runnable { lockButton.animate().alpha(0f).setDuration(450).start() }
    private val hideTitleOverlay = Runnable {
        titleOverlay.animate().alpha(0f).setDuration(700).withEndAction {
            titleOverlay.visibility = View.GONE
        }.start()
    }
    private val hideAdjustmentPanel = Runnable {
        adjustmentPanel.animate().alpha(0f).setDuration(300).withEndAction {
            adjustmentPanel.visibility = View.GONE
        }.start()
    }

    // touch gestures
    private var swiped = false
    private var volF = -1f
    private var pinching = false
    /** Software (FFmpeg) decoding switched on for this viewing only, because a track could not be played by the hardware. */
    private var sessionSoftAudio = false
    private var sessionSoftVideo = false
    private var restarting = false
    private var savedTrackParams: androidx.media3.common.TrackSelectionParameters? = null
    private var swButton: android.widget.ImageView? = null
    private var zoomScale = 1f
    private val clearPinch = Runnable { pinching = false }
    /** Height of the status bar / camera notch area at the top, so portrait overlays start below it. */
    private var topInset = 0

    private fun addPlayerControls() {
        // The tools: the everyday ones, plus a "More" menu for the rest.
        // Landscape: a compact pill-shaped row at the top right, same as before (plenty of width there already).
        // Portrait: an MX Player-style full-width strip under the status bar, icons spread evenly across it, so
        // they are not squeezed into one corner and do not crowd the lock button.
        toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        rootView.addView(toolRow, toolRowLayoutParams())
        addIcon(toolRow, R.drawable.ic_cc, "Subtitles and captions") { showSubtitlePicker() }
        addIcon(toolRow, R.drawable.ic_tune, "Audio track") { showAudioPicker() }
        swButton = addIcon(toolRow, R.drawable.ic_chip, "Software helper") { toggleSoftHelper() }
        updateSoftButton()
        serverButton = addIcon(toolRow, R.drawable.ic_globe, "Choose server") { showServerPicker() }
        addIcon(toolRow, R.drawable.ic_rotate, "Rotate screen") { rotateScreen() }
        addIcon(toolRow, R.drawable.ic_cone, "Play in VLC") { openVlc() }
        addIcon(toolRow, R.drawable.ic_more, "More options") { showMoreMenu() }
    }

    /** Portrait: full-width strip (room for the lock button at the end). Landscape: compact row at the top right. */
    private fun toolRowLayoutParams(): FrameLayout.LayoutParams {
        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        return if (portrait) {
            // below the camera notch and the title (and clear of the lock button), spread over the full width
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44), Gravity.TOP or Gravity.START).apply {
                setMargins(0, toolRowTop(), 0, 0)
            }
        } else {
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(16), dp(72), 0)
            }
        }
    }

    /** Applies the right shape/background for the current orientation to an already-built tool row. */
    private fun restyleToolRow() {
        if (!::toolRow.isInitialized) return
        toolRow.layoutParams = toolRowLayoutParams()
        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        toolRow.setBackgroundColor(if (portrait) Color.argb(150, 0, 0, 0) else Color.TRANSPARENT)
        val iconWidth = if (portrait) 0 else dp(40)
        val iconWeight = if (portrait) 1f else 0f
        for (i in 0 until toolRow.childCount) {
            val child = toolRow.getChildAt(i)
            (child.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.width = iconWidth
                lp.weight = iconWeight
                child.layoutParams = lp
            }
        }
        toolRow.requestLayout()
    }

    private fun addIcon(parent: LinearLayout, icon: Int, description: String, action: () -> Unit): android.widget.ImageView =
        android.widget.ImageView(this).apply {
            setImageResource(icon)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            isFocusable = true
            isClickable = true
            contentDescription = description
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = android.graphics.drawable.StateListDrawable().apply {
                fun box(c: Int, ring: Boolean = false) = android.graphics.drawable.GradientDrawable().apply {
                    setColor(c)
                    cornerRadius = dp(20).toFloat()
                    if (ring) setStroke(dp(3), Color.WHITE) // white ring around the gold: visible from across the room
                }
                addState(intArrayOf(android.R.attr.state_focused), box(Color.rgb(242, 179, 61), true))
                addState(intArrayOf(android.R.attr.state_pressed), box(Color.rgb(242, 179, 61)))
                addState(intArrayOf(), box(Color.argb(170, 0, 0, 0)))
            }
            setOnFocusChangeListener { v, hasFocus ->
                v.animate().scaleX(if (hasFocus) 1.2f else 1f).scaleY(if (hasFocus) 1.2f else 1f).setDuration(120).start()
            }
            setOnClickListener {
                if (locked) return@setOnClickListener
                view.showController()
                action()
            }
            parent.addView(this, LinearLayout.LayoutParams(dp(40), dp(40)).apply { setMargins(dp(2), 0, dp(2), 0) })
        }

    private fun openVlc() {
        val url = urls.getOrNull(player?.currentMediaItemIndex ?: start) ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "video/*").setPackage("org.videolan.vlc"))
        } catch (e: Exception) {
            hint("VLC is not installed. Pick another player.")
            openExternal()
        }
    }

    private fun showMoreMenu() {
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += "Playback speed" to { showSpeedPicker() }
        items += "Picture fit (fit / zoom / stretch)" to { cycleFit() }
        items += "Skip forward 85 s" to { skip85() }
        items += "Volume" to { showVolumeControl() }
        if (canPip()) items += "Picture in picture" to { enterPip() }
        items += "Open in external player" to { openExternal() }
        items += "Share video link" to { shareVideo() }
        AlertDialog.Builder(this)
            .setTitle("More")
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .setNegativeButton("Cancel", null)
            .create()
            .also { d ->
                d.setOnDismissListener { if (!locked) view.showController() }
                d.show()
            }
    }

    private var rotation = 0

    /** Cycles the screen: landscape -> portrait -> automatic (follows the phone's sensor). */
    private fun rotateScreen() {
        rotation = (rotation + 1) % 3
        requestedOrientation = when (rotation) {
            0 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            1 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
        hint(arrayOf("Landscape", "Portrait", "Auto-rotate")[rotation])
    }

    /** Manual override (kept from before): forces software audio + video for everything, and restarts at the same spot. */
    private fun toggleSoftHelper() {
        Store.softMode = (Store.softMode + 1) % 3
        sessionSoftAudio = false
        sessionSoftVideo = false
        updateSoftButton()
        hint(
            when (Store.softMode) {
                0 -> "Software helper: automatic (only when a track needs it)"
                1 -> "Software helper: audio only"
                else -> "Software helper: audio + video (can stutter on weak devices)"
            }
        )
        restartPlayer()
    }

    private fun updateSoftButton() {
        val b = swButton ?: return
        val on = Store.softMode > 0
        val auto = sessionSoftAudio || sessionSoftVideo
        val gold = Color.rgb(242, 179, 61)
        b.imageTintList = android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(Color.BLACK, if (on || auto) gold else Color.WHITE),
        )
        b.contentDescription = when {
            Store.softMode == 2 -> "Software helper: audio and video"
            Store.softMode == 1 -> "Software helper: audio only"
            sessionSoftAudio && sessionSoftVideo -> "Software helper: on automatically for audio and video"
            sessionSoftAudio -> "Software helper: on automatically for audio"
            sessionSoftVideo -> "Software helper: on automatically for video"
            else -> "Software helper: off, used only when needed"
        }
    }

    /** Rebuilds the player (new renderers) and carries on at the same position with the same track choices. */
    private fun restartPlayer() {
        val p = player ?: return
        if (restarting) return
        restarting = true
        val idx = p.currentMediaItemIndex
        val pos = p.currentPosition.coerceAtLeast(0L)
        savedTrackParams = p.trackSelectionParameters
        savePosition()
        view.player = null
        p.release()
        player = null
        start = idx
        try {
            startPlayback(idx, pos)
        } finally {
            restarting = false
        }
    }

    /** Which kind of track a decoder failure is about; null when the error does not say. */
    private fun failedTrackIsAudio(e: PlaybackException): Boolean? {
        val mime = (e as? androidx.media3.exoplayer.ExoPlaybackException)?.rendererFormat?.sampleMimeType
        return when {
            mime != null && MimeTypes.isAudio(mime) -> true
            mime != null && MimeTypes.isVideo(mime) -> false
            e.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED -> true
            else -> null
        }
    }

    /** Turns software decoding on for one kind of track, once per viewing. False when it is already on (no retry loops). */
    private fun enableSoftFor(audio: Boolean): Boolean {
        if (Store.softMode == 2 || (audio && Store.softMode >= 1)) return false
        if (audio && !sessionSoftAudio) { sessionSoftAudio = true; return true }
        if (!audio && !sessionSoftVideo) { sessionSoftVideo = true; return true }
        return false
    }

    /** A decoder failure: retry once with the FFmpeg decoder for just the track that failed. */
    private fun tryAutoSoftFallback(e: PlaybackException): Boolean {
        val decoderProblem = e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        if (!decoderProblem || player == null || !RemoteConfig.flag("auto_soft_fallback")) return false
        val audio = failedTrackIsAudio(e)
        val enabled = if (audio != null) enableSoftFor(audio) else (enableSoftFor(true) || enableSoftFor(false))
        if (!enabled) return false
        updateSoftButton()
        hint("Switching to software decoding for this video")
        handler.post { restartPlayer() } // never release the player from inside its own callback
        return true
    }

    /** Portrait: title just below the camera notch / status bar, the tool row below the title. Landscape: unchanged. */
    private fun applyOverlayLayout() {
        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        val top = if (portrait) topInset + dp(8) else dp(16)
        (titleOverlay.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = top
            leftMargin = if (portrait) dp(16) else dp(28)
            rightMargin = if (portrait) dp(72) else dp(18) // keeps long titles off the lock button in portrait
        }
        titleOverlay.maxWidth = (resources.displayMetrics.widthPixels * (if (portrait) 0.85f else 0.42f)).toInt()
        titleOverlay.requestLayout()
        if (::lockButton.isInitialized) {
            (lockButton.layoutParams as FrameLayout.LayoutParams).topMargin = top
            lockButton.requestLayout()
        }
        placeToolRow()
    }

    /** Top edge for the portrait tool row: under the notch area, the title and the lock button. */
    private fun toolRowTop(): Int {
        val lockBottom = topInset + dp(8) + dp(40)
        val titleBottom = if (::titleOverlay.isInitialized && titleOverlay.visibility == View.VISIBLE && titleOverlay.height > 0) titleOverlay.bottom else 0
        return maxOf(lockBottom, titleBottom) + dp(6)
    }

    /** Moves the portrait tool row to follow the title (which can be one to three lines). */
    /** "Skip intro" and the next-episode countdown card, bottom right above the controls. */
    private fun addAssistViews() {
        fun pill(text: String, accent: Boolean) = TextView(this).apply {
            this.text = text
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(if (accent) Color.BLACK else Color.WHITE)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isFocusable = true
            isClickable = true
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (accent) Color.rgb(242, 179, 61) else Color.argb(200, 30, 30, 30))
                cornerRadius = dp(10).toFloat()
            }
        }
        skipIntroBtn = pill("Skip intro  ⏭", true).apply {
            visibility = View.GONE
            setOnClickListener {
                val p = player ?: return@setOnClickListener
                introDone += p.currentMediaItemIndex
                p.seekTo(p.currentPosition + Store.introSeconds * 1000L)
                visibility = View.GONE
            }
        }
        nextText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 2
        }
        val playNow = pill("Play now", true).apply {
            setOnClickListener {
                nextCard.visibility = View.GONE
                player?.seekToNextMediaItem()
            }
        }
        val cancel = pill("Cancel", false).apply {
            setOnClickListener {
                val p = player ?: return@setOnClickListener
                nextCancelled += p.currentMediaItemIndex
                p.setPauseAtEndOfMediaItems(true) // stay on this episode when it ends
                nextCard.visibility = View.GONE
            }
        }
        nextCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.argb(215, 15, 15, 15))
                cornerRadius = dp(12).toFloat()
            }
            visibility = View.GONE
            addView(nextText)
            addView(LinearLayout(this@PlayerActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(playNow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0, dp(8), dp(6), 0) })
                addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(6), dp(8), 0, 0) })
            })
        }
        val box = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END)
        box.setMargins(0, 0, dp(18), dp(120))
        rootView.addView(skipIntroBtn, box)
        rootView.addView(nextCard, FrameLayout.LayoutParams(dp(260), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(18), dp(120)) })
    }

    private val tick = object : Runnable {
        override fun run() {
            updateAssists()
            handler.postDelayed(this, 1000)
        }
    }

    private fun updateAssists() {
        val p = player ?: return
        if (!::skipIntroBtn.isInitialized) return
        val idx = p.currentMediaItemIndex
        val pos = p.currentPosition
        val dur = p.duration
        val series = urls.size > 1
        // intro: only for episodes, in the first minutes
        skipIntroBtn.visibility =
            if (!locked && series && RemoteConfig.flag("skip_intro") && idx !in introDone && pos in 4_000L..240_000L && p.isPlaying) View.VISIBLE else View.GONE
        // next episode: counts down over the last 10 seconds
        val remain = if (dur > 0 && dur != C.TIME_UNSET) dur - pos else Long.MAX_VALUE
        val show = !locked && Store.autoNext && RemoteConfig.flag("next_episode_card") && p.hasNextMediaItem() && idx !in nextCancelled && remain in 1L..10_000L
        if (show) {
            val nextName = names.getOrNull(idx + 1).orEmpty()
            nextText.text = "Next episode in ${(remain + 999) / 1000} s\n" + nextName
            nextCard.visibility = View.VISIBLE
        } else {
            nextCard.visibility = View.GONE
        }
    }

    private fun placeToolRow() {
        if (!::toolRow.isInitialized) return
        if (resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_PORTRAIT) return
        val lp = toolRow.layoutParams as? FrameLayout.LayoutParams ?: return
        val want = toolRowTop()
        if (lp.topMargin != want) {
            lp.topMargin = want
            toolRow.layoutParams = lp
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::titleOverlay.isInitialized) applyOverlayLayout()
        restyleToolRow()
        goImmersive()
    }

    /** Full screen: hides the status and navigation bars; swiping from the edge shows them for a moment. */
    private fun goImmersive() {
        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(android.view.WindowInsets.Type.systemBars())
                it.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun addOverlays() {
        titleOverlay = TextView(this).apply {
            textSize = 17f
            setTextColor(Color.WHITE)
            setShadowLayer(8f, 0f, 2f, Color.BLACK)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            maxLines = 3
            maxWidth = (resources.displayMetrics.widthPixels * 0.42f).toInt()
            visibility = View.GONE
            alpha = 0f
        }
        titleOverlay.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeToolRow() }
        rootView.addView(
            titleOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
                setMargins(dp(28), dp(16), dp(18), 0)
            },
        )

        adjustmentLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.WHITE)
        }
        adjustmentSlider = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = false
        }
        adjustmentPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setBackgroundColor(Color.argb(190, 0, 0, 0))
            visibility = View.GONE
            alpha = 0f
            addView(adjustmentLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(adjustmentSlider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12)))
        }
        rootView.addView(
            adjustmentPanel,
            FrameLayout.LayoutParams(dp(240), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                setMargins(dp(12), 0, dp(12), dp(76))
            },
        )

        lockButton = TextView(this).apply {
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.StateListDrawable().apply {
                fun oval(c: Int, ring: Boolean = false) = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(c)
                    if (ring) setStroke(dp(3), Color.WHITE)
                }
                addState(intArrayOf(android.R.attr.state_focused), oval(Color.rgb(242, 179, 61), true))
                addState(intArrayOf(), oval(Color.argb(170, 0, 0, 0)))
            }
            isFocusable = true
            isClickable = true
            setOnFocusChangeListener { v, hasFocus ->
                v.animate().scaleX(if (hasFocus) 1.2f else 1f).scaleY(if (hasFocus) 1.2f else 1f).setDuration(120).start()
            }
            setOnClickListener {
                locked = !locked
                updateLockButton()
                if (locked) view.hideController() else view.showController()
                hint(if (locked) "Player locked" else "Player unlocked")
                showLockButton()
            }
        }
        rootView.addView(
            lockButton,
            FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(16), dp(20), 0)
            },
        )
        updateLockButton()
        showLockButton()
    }

    private fun updateLockButton() {
        lockButton.text = if (locked) "🔒" else "🔓"
        lockButton.contentDescription = if (locked) "Unlock player" else "Lock player"
    }

    private fun showLockButton() {
        if (!::lockButton.isInitialized) return
        handler.removeCallbacks(hideLockButton)
        lockButton.animate().cancel()
        lockButton.alpha = 1f
        handler.postDelayed(hideLockButton, 2500)
    }

    private fun showTitle(index: Int, autoHide: Boolean = true) {
        val filename = names.getOrNull(index).orEmpty()
        if (filename.isBlank()) return
        val episode = Regex(
            "(?i)s(\\d{1,2})[ ._-]*e(\\d{1,3})|season\\s*(\\d+).*?episode\\s*(\\d+)|(\\d{1,2})x(\\d{1,3})",
        ).find(filename)
        val label = if (episode != null) {
            val season = (1..3 step 2).firstNotNullOfOrNull { episode.groupValues[it].takeIf(String::isNotEmpty) }
            val episodeNumber = (2..4 step 2).firstNotNullOfOrNull { episode.groupValues[it].takeIf(String::isNotEmpty) }
                ?: episode.groupValues[6].takeIf(String::isNotEmpty)
            val seasonNumber = season ?: episode.groupValues[5].takeIf(String::isNotEmpty)
            listOfNotNull(
                showName.ifBlank { filename.substring(0, episode.range.first).trim(' ', '.', '_', '-') }.ifBlank { filename },
                if (seasonNumber != null && episodeNumber != null) "Season ${seasonNumber.toInt()}  •  Episode ${episodeNumber.toInt()}" else null,
            ).joinToString("\n")
        } else {
            listOfNotNull(
                showName.takeIf(String::isNotBlank),
                filename.takeIf { !it.equals(showName, ignoreCase = true) },
            )
                .joinToString("\n")
        }
        handler.removeCallbacks(hideTitleOverlay)
        titleOverlay.animate().cancel()
        titleOverlay.text = label
        titleOverlay.visibility = View.VISIBLE
        titleOverlay.alpha = 1f
        if (autoHide) handler.postDelayed(hideTitleOverlay, 4500)
    }

    private fun showAdjustment(label: String, value: Int) {
        handler.removeCallbacks(hideAdjustmentPanel)
        adjustmentPanel.animate().cancel()
        adjustmentLabel.text = "$label  $value%"
        adjustmentSlider.progress = value.coerceIn(0, 100)
        adjustmentPanel.visibility = View.VISIBLE
        adjustmentPanel.alpha = 1f
        handler.postDelayed(hideAdjustmentPanel, 1200)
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
                serverButton?.contentDescription = "Server: ${option.label}"
                showTitle(nextIndex)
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
        showName = intent.getStringExtra("show").orEmpty()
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
            controllerShowTimeoutMs = 3000
        }
        rootView = FrameLayout(this)
        rootView.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        setContentView(rootView)
        goImmersive()
        addOverlays()
        addPlayerControls()
        addAssistViews()
        restyleToolRow()
        applyOverlayLayout()
        // title and tools appear with the controls (tap the screen) and fade out a few seconds after the last touch or key press
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { vis ->
            toolRow.visibility = if (vis == View.VISIBLE) View.VISIBLE else View.GONE
            if (vis == View.VISIBLE) {
                showTitle(player?.currentMediaItemIndex ?: start, autoHide = false)
            } else {
                handler.removeCallbacks(hideTitleOverlay)
                handler.post(hideTitleOverlay)
            }
        })
        toolRow.visibility = if (view.isControllerFullyVisible) View.VISIBLE else View.GONE
        // the notch / status bar height, so in portrait nothing sits behind the camera cut-out
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val cut = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val bars = insets.getInsetsIgnoringVisibility(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            val t = maxOf(cut.top, bars.top)
            if (t != topInset) {
                topInset = t
                applyOverlayLayout()
                restyleToolRow()
            }
            insets
        }
        rootView.requestApplyInsets()

        val pinchDetector = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: android.view.ScaleGestureDetector): Boolean {
                pinching = true
                return true
            }

            override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                zoomScale = (zoomScale * d.scaleFactor).coerceIn(0.5f, 3f)
                view.scaleX = zoomScale
                view.scaleY = zoomScale
                return true
            }

            override fun onScaleEnd(d: android.view.ScaleGestureDetector) {
                if (kotlin.math.abs(zoomScale - 1f) < 0.07f) { // close enough: snap back to the normal size
                    zoomScale = 1f
                    view.scaleX = 1f
                    view.scaleY = 1f
                }
                hint("Zoom ${(zoomScale * 100).toInt()}%")
                // pinching stays set until every finger is up (see the touch listener), so a finger left on the
                // screen can never turn into a brightness / volume swipe
            }
        })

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
                if (locked || pinching || e2.pointerCount > 1) return true
                if (e1 == null) return false
                if (abs(distanceY) < abs(distanceX)) return false
                swiped = true
                adjust(e1.x < view.width / 2f, distanceY)
                return true
            }
        })
        view.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) showLockButton()
            if (locked) {
                return@setOnTouchListener true
            }
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                volF = -1f
                swiped = false
                handler.removeCallbacks(clearPinch)
                pinching = false
            }
            if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                // the second finger just touched down: from here on this is a pinch, never a brightness / volume swipe
                pinching = true
                swiped = false
                handler.removeCallbacks(clearPinch)
                val cancel = MotionEvent.obtain(ev)
                cancel.action = MotionEvent.ACTION_CANCEL
                gestures.onTouchEvent(cancel)
                cancel.recycle()
            }
            pinchDetector.onTouchEvent(ev)
            if (!pinching) gestures.onTouchEvent(ev)
            val end = ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL
            if (end && pinching) {
                handler.postDelayed(clearPinch, 150) // swallow the tap that could follow the last finger lifting
                true
            } else if (ev.actionMasked == MotionEvent.ACTION_UP && swiped) {
                swiped = false
                true // a swipe should not also toggle the controls
            } else {
                pinching && ev.actionMasked != MotionEvent.ACTION_DOWN // a pinch should not toggle the controls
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
            showAdjustment("Brightness", (lp.screenBrightness * 100f).toInt())
        } else {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            if (volF < 0f) volF = am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
            volF = (volF + delta * max).coerceIn(0f, max.toFloat())
            am.setStreamVolume(AudioManager.STREAM_MUSIC, volF.toInt(), 0)
            showAdjustment("Volume", (volF / max.toFloat() * 100f).toInt())
        }
    }

    override fun onStart() {
        super.onStart()
        if (urls.isNotEmpty()) startPlayback()
    }

    /** Hardware decoders first; FFmpeg software decoders (AC3, DTS, TrueHD, HEVC, AV1, VP9...) as a fallback when enabled. */
    private fun makeRenderers(): DefaultRenderersFactory {
        val audio = Store.softMode >= 1 || sessionSoftAudio
        val video = Store.softMode == 2 || sessionSoftVideo
        // Hardware only by default. FFmpeg is added per kind of track, so e.g. unsupported audio no longer drags the
        // picture onto the software video decoder (which was what stuttered).
        val f: DefaultRenderersFactory = if (audio || video) SelectiveFfmpegFactory(this, audio, video) else DefaultRenderersFactory(this)
        return f.setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
    }

    private fun startPlayback(resumeIndex: Int? = null, resumePos: Long? = null) {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Net.UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(30000)

        // DefaultDataSource also reads local files (downloads)
        val builder = ExoPlayer.Builder(this, makeRenderers())
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
        if (lowMemoryDevice()) {
            // small boxes (1 GB RAM): a smaller read-ahead buffer and no poster bitmaps kept in memory
            freeImageMemory()
            builder.setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(10_000, 25_000, 2_000, 4_000)
                    .setTargetBufferBytes(16 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build()
            )
        }
        val p = builder.build()
        p.setPauseAtEndOfMediaItems(!Store.autoNext)
        // English audio by default (and English embedded captions when "Subtitles on by default" is set)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage("en")
            .apply { if (Store.subsDefault) setPreferredTextLanguage("en") }
            .build()

        val items = buildMediaItems(urls, subs)

        val startIdx = (resumeIndex ?: start).coerceIn(0, items.size - 1)
        p.setMediaItems(items, startIdx, resumePos ?: Store.getPos(urls[startIdx]))
        savedTrackParams?.let { p.trackSelectionParameters = it } // keep the chosen audio / subtitle tracks after a restart
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (tryAutoSoftFallback(error)) return
                if (tryAutoRetry(error)) return
                showError(error)
            }

            override fun onTracksChanged(tracks: Tracks) {
                // Video plays but no audio: no audio track is playable by the hardware decoders. Use FFmpeg for audio only.
                if (Store.softMode >= 1 || sessionSoftAudio || !RemoteConfig.flag("auto_soft_fallback")) return
                val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                if (audio.isNotEmpty() && audio.none { g -> (0 until g.length).any { g.isTrackSupported(it, true) } }) {
                    if (enableSoftFor(true)) {
                        updateSoftButton()
                        hint("Switching audio to software decoding")
                        handler.post { restartPlayer() }
                    }
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    lastId?.let { Store.setDone(it, true) } // previous episode finished
                }
                lastId = mediaItem?.mediaId
                player?.setPauseAtEndOfMediaItems(!Store.autoNext) // a cancelled countdown only applies to the episode it was pressed on
                if (::nextCard.isInitialized) nextCard.visibility = View.GONE
                val idx = player?.currentMediaItemIndex ?: 0
                showTitle(idx)
                zoomScale = 1f
                view.scaleX = 1f
                view.scaleY = 1f
            }
        })
        p.prepare()
        p.playWhenReady = true
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)

        view.player = p
        player = p
        strengthenControllerFocus()
        serverButton?.contentDescription = servers.getOrNull(serverIndex)?.let { "Server: ${it.label}" } ?: "Choose server"
        showTitle(startIdx)
    }

    private fun buildMediaItems(itemUrls: List<String>, itemSubs: List<List<String>>): List<MediaItem> {
        val subsOn = Store.subsDefault
        return itemUrls.mapIndexed { i, u ->
            val uploaded = uploadedSubs[u]
            val sl = itemSubs.getOrNull(i).orEmpty().mapIndexed { j, s ->
                val mime = when (Names.ext(s.substringBefore('?'))) {
                    "vtt" -> MimeTypes.TEXT_VTT
                    "ass", "ssa" -> MimeTypes.TEXT_SSA
                    else -> MimeTypes.APPLICATION_SUBRIP
                }
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(s))
                    .setMimeType(mime)
                    .setLabel(Uri.decode(s.substringAfterLast('/')))
                    .setSelectionFlags(if (uploaded == null && j == 0 && subsOn) C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
            }.toMutableList()
            uploaded?.let {
                sl += MediaItem.SubtitleConfiguration.Builder(it.uri)
                    .setMimeType(it.mimeType)
                    .setLabel(it.label)
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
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
        handler.removeCallbacks(tick)
        savePosition()
        player?.let { start = it.currentMediaItemIndex }
        if (::view.isInitialized) view.player = null
        player?.release()
        player = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(hideLockButton)
        handler.removeCallbacks(hideTitleOverlay)
        handler.removeCallbacks(hideAdjustmentPanel)
        super.onDestroy()
    }

    private fun showError(e: PlaybackException) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Can't play this file")
            .setMessage(
                "${e.errorCodeName}\n\nThis device may not support the video or audio format. " +
                    (if (Store.softMode == 2) "" else "Try the chip button in the player controls (software helper). ") +
                    "You can also try an external player such as VLC or MX Player."
            )
            .setPositiveButton("Open external player") { _, _ -> openExternal() }
            .setNeutralButton("Try again") { _, _ -> restartPlayer() }
            .setNegativeButton("Close") { _, _ -> finish() }
            .show()
    }

    private var errorRetries = 0
    private var lastRetryAt = 0L

    /** Hiccups (network, decoder out of memory) get two quiet retries from the same spot before any dialog appears. */
    private fun tryAutoRetry(e: PlaybackException): Boolean {
        val transient = e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_UNSPECIFIED
        if (!transient || player == null) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastRetryAt > 120_000) errorRetries = 0 // it ran fine for two minutes since the last retry
        if (errorRetries >= 2) return false
        errorRetries++
        lastRetryAt = now
        freeImageMemory()
        hint("Playback hiccup, resuming...")
        handler.post { restartPlayer() }
        return true
    }

    private fun lowMemoryDevice(): Boolean {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        return am.isLowRamDevice || am.memoryClass <= 192
    }

    /** Poster bitmaps of the screens behind the player are not needed while a video plays. */
    private fun freeImageMemory() {
        try {
            coil.Coil.imageLoader(this).memoryCache?.clear()
        } catch (e: Exception) {
            // nothing to free
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) freeImageMemory()
    }

    /** Clear gold disc, white ring and a size bump on the big centre buttons, so the focused one is obvious from the couch. */
    private fun strengthenControllerFocus() {
        val ids = intArrayOf(
            androidx.media3.ui.R.id.exo_prev, androidx.media3.ui.R.id.exo_next, androidx.media3.ui.R.id.exo_play_pause,
            androidx.media3.ui.R.id.exo_rew, androidx.media3.ui.R.id.exo_ffwd,
            androidx.media3.ui.R.id.exo_rew_with_amount, androidx.media3.ui.R.id.exo_ffwd_with_amount,
        )
        for (id in ids) {
            val b = view.findViewById<View>(id) ?: continue
            b.background = android.graphics.drawable.StateListDrawable().apply {
                fun disc(ring: Int) = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.argb(235, 242, 179, 61))
                    setStroke(ring, Color.WHITE)
                }
                addState(intArrayOf(android.R.attr.state_focused), disc(dp(4)))
                addState(intArrayOf(android.R.attr.state_pressed), disc(dp(2)))
                addState(intArrayOf(), android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            }
            b.setOnFocusChangeListener { v, hasFocus ->
                v.animate().scaleX(if (hasFocus) 1.3f else 1f).scaleY(if (hasFocus) 1.3f else 1f).setDuration(120).start()
            }
        }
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
        val tracks = p.currentTracks.groups
            .filter { it.type == C.TRACK_TYPE_TEXT }
            .flatMap { group ->
                (0 until group.length).map { trackIndex ->
                    val format = group.getTrackFormat(trackIndex)
                    val label = listOfNotNull(
                        format.label?.takeIf(String::isNotBlank),
                        format.language?.takeIf { it.isNotBlank() && it != "und" },
                        format.id?.takeIf(String::isNotBlank),
                    ).firstOrNull() ?: "Subtitle track"
                    SubtitleTrack(
                        group,
                        trackIndex,
                        label + if (group.isTrackSelected(trackIndex)) " ✓" else "",
                        group.isTrackSupported(trackIndex),
                    )
                }
            }
        val labels = listOf("Off") + tracks.map {
            it.label + if (it.supported) "" else " (not supported)"
        } + listOf("Search OpenSubtitles", "Load subtitle file")
        val searchIndex = 1 + tracks.size
        AlertDialog.Builder(this)
            .setTitle("Subtitles and captions")
            .setItems(labels.toTypedArray()) { _, selection ->
                when {
                    selection == 0 -> disableSubtitles(p)
                    selection < searchIndex -> selectSubtitleTrack(p, tracks[selection - 1])
                    selection == searchIndex -> searchOpenSubtitles()
                    else -> pickSubtitleFile()
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
            .also { dialog ->
                dialog.setOnDismissListener { if (!locked) view.showController() }
                dialog.show()
            }
    }

    private fun showAudioPicker() {
        val p = player ?: return
        val tracks = p.currentTracks.groups
            .filter { it.type == C.TRACK_TYPE_AUDIO }
            .flatMap { group ->
                (0 until group.length).map { i ->
                    val f = group.getTrackFormat(i)
                    val lang = f.language?.takeIf { it.isNotBlank() && it != "und" }
                        ?.let { code -> java.util.Locale(code).displayLanguage.ifBlank { code } }
                    val label = listOfNotNull(
                        f.label?.takeIf(String::isNotBlank),
                        lang,
                        f.channelCount.takeIf { it > 0 }?.let { "${it}ch" },
                        f.sampleMimeType?.substringAfter('/')?.uppercase(),
                    ).distinct().joinToString(" · ").ifBlank { "Audio track" }
                    AudioTrack(group, i, label + if (group.isTrackSelected(i)) " ✓" else "", group.isTrackSupported(i))
                }
            }
        if (tracks.size < 2) {
            hint(if (tracks.isEmpty()) "No audio tracks found" else "This file has only one audio track")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Audio track")
            .setItems(tracks.map { it.label + if (it.supported) "" else " (not supported)" }.toTypedArray()) { _, which ->
                val t = tracks[which]
                if (!t.supported) {
                    hint("This device can't play that audio format")
                } else {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .addOverride(TrackSelectionOverride(t.group.mediaTrackGroup, listOf(t.index)))
                        .build()
                    hint(t.label.removeSuffix(" ✓"))
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
            .also { dialog ->
                dialog.setOnDismissListener { if (!locked) view.showController() }
                dialog.show()
            }
    }

    private val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

    private fun showSpeedPicker() {
        val p = player ?: return
        val current = speeds.indexOfFirst { it == p.playbackParameters.speed }.takeIf { it >= 0 } ?: 2
        AlertDialog.Builder(this)
            .setTitle("Playback speed")
            .setSingleChoiceItems(speeds.map { "${it}x" }.toTypedArray(), current) { dialog, which ->
                p.setPlaybackSpeed(speeds[which])
                hint("Speed ${speeds[which]}x")
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .create()
            .also { dialog ->
                dialog.setOnDismissListener { if (!locked) view.showController() }
                dialog.show()
            }
    }

    private var fitIndex = 0

    private fun cycleFit() {
        val modes = intArrayOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL,
        )
        val labels = arrayOf("Fit", "Zoom (crop edges)", "Stretch")
        fitIndex = (fitIndex + 1) % modes.size
        view.resizeMode = modes[fitIndex]
        zoomScale = 1f
        view.scaleX = 1f
        view.scaleY = 1f
        hint(labels[fitIndex])
    }

    private fun skip85() {
        val p = player ?: return
        val d = p.duration
        val target = p.currentPosition + 85_000
        p.seekTo(if (d != C.TIME_UNSET && d > 0) target.coerceAtMost(d - 1000) else target)
        hint("+85 s")
    }

    private fun canPip(): Boolean =
        Build.VERSION.SDK_INT >= 26 && !Device.tv && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            enterPictureInPictureMode(PictureInPictureParams.Builder().build())
        } catch (e: Exception) {
            hint("Picture in picture is not available")
        }
    }

    private fun disableSubtitles(p: ExoPlayer) {
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        hint("Subtitles off")
    }

    private fun selectSubtitleTrack(p: ExoPlayer, track: SubtitleTrack) {
        if (!track.supported) {
            hint("This caption format is not supported by the built-in player")
            return
        }
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .addOverride(TrackSelectionOverride(track.group.mediaTrackGroup, listOf(track.index)))
            .build()
        hint(track.label.removeSuffix(" ✓"))
    }

    private fun searchOpenSubtitles() {
        val title = names.getOrNull(player?.currentMediaItemIndex ?: start)
            ?.takeIf(String::isNotBlank) ?: showName
        val url = Uri.parse("https://www.opensubtitles.com/en/search/subs")
            .buildUpon()
            .appendQueryParameter("query", title)
            .build()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Could not open OpenSubtitles", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickSubtitleFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/x-subrip",
                "text/vtt",
                "text/x-ssa",
                "application/octet-stream",
            ))
        }
        try {
            startActivityForResult(intent, REQUEST_SUBTITLE)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No file picker is available", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_SUBTITLE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val label = subtitleFileName(uri)
        val mime = when (Names.ext(label)) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            else -> null
        }
        if (mime == null) {
            hint("Choose an SRT, VTT, ASS, or SSA subtitle file")
            return
        }
        val url = urls.getOrNull(player?.currentMediaItemIndex ?: start) ?: return
        var permissionPersisted = true
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            permissionPersisted = false
        } catch (e: IllegalArgumentException) {
            permissionPersisted = false
        }
        uploadedSubs[url] = SubtitleFile(uri, label, mime)
        reloadPlaylistWithUploadedSubtitle()
        hint(if (permissionPersisted) "Loaded subtitle: $label" else "Loaded for this playback: $label")
    }

    private fun subtitleFileName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) cursor.getString(nameIndex)?.takeIf(String::isNotBlank)?.let { return it }
            }
        }
        return Uri.decode(uri.lastPathSegment.orEmpty().substringAfterLast('/')).ifBlank { "subtitle.srt" }
    }

    private fun reloadPlaylistWithUploadedSubtitle() {
        val p = player ?: return
        val currentIndex = p.currentMediaItemIndex
        val position = p.currentPosition
        val shouldPlay = p.playWhenReady
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        p.setMediaItems(buildMediaItems(urls, subs), currentIndex, position)
        p.prepare()
        p.playWhenReady = shouldPlay
    }

    private fun hint(text: String) {
        toast?.cancel()
        toast = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN && !locked && ::view.isInitialized && view.isControllerFullyVisible) view.showController()
        return super.dispatchTouchEvent(ev)
    }

    /** With the controls hidden, left/right on the remote seek 10 seconds. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (locked) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                showLockButton()
                if ((event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) &&
                    lockButton.hasFocus()
                ) {
                    lockButton.performClick()
                } else {
                    lockButton.requestFocus()
                }
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) showLockButton()
        if (event.action == KeyEvent.ACTION_DOWN && view.isControllerFullyVisible) view.showController() // restart the hide timer
        if (event.action == KeyEvent.ACTION_DOWN && !view.isControllerFullyVisible &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)
        ) {
            if (lockButton.hasFocus()) {
                lockButton.performClick()
            } else {
                lockButton.requestFocus()
            }
            return true
        }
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

/**
 * Hardware decoders first (the default factory); FFmpeg decoders are added only for the kinds of track asked for.
 * nextlib's own factory is final and always adds both audio and video, so this adds just what is needed.
 */
@OptIn(UnstableApi::class)
private class SelectiveFfmpegFactory(
    context: Context,
    private val audio: Boolean,
    private val video: Boolean,
) : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: androidx.media3.exoplayer.audio.AudioSink,
        eventHandler: Handler,
        eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener,
        out: ArrayList<androidx.media3.exoplayer.Renderer>,
    ) {
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
        if (audio) out.add(io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<androidx.media3.exoplayer.Renderer>,
    ) {
        super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
        if (video) {
            out.add(
                io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer(
                    allowedVideoJoiningTimeMs, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
                ),
            )
        }
    }
}
