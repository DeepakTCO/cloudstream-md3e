package com.lagradost.cloudstream3.ui.player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.annotation.OptIn
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.google.android.material.card.MaterialCardView
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.result.ResultFragment
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream4.compose.DockInsets
import kotlin.math.abs

/**
 * In-app picture in picture. Takes over the running player when the full screen player is closed
 * and shows it in a corner above the navigation dock. The same player carries on into the system
 * picture in picture window when the app is left, and back into the corner on return.
 */
@OptIn(UnstableApi::class)
@SuppressLint("StaticFieldLeak") // Cleared in close(), which also runs when the activity dies.
object MiniPlayer {
    /** What is needed to save progress and to reopen the full screen player. */
    class Session(
        val generator: VideoGenerator<*>,
        val index: Int,
        val syncData: HashMap<String, String>?,
        val id: Int?,
        val meta: Any?,
        val nextMeta: Any?,
    )

    private const val TICK_MS = 2_000L

    private var activity: Activity? = null
    private var player: CS3IPlayer? = null
    private var session: Session? = null
    private var card: MaterialCardView? = null
    private var video: androidx.media3.ui.PlayerView? = null
    private var expandAction: ((Session) -> Unit)? = null
    private var receiver: BroadcastReceiver? = null
    private var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private val handler = Handler(Looper.getMainLooper())
    private var inSystemPip = false
    private var onLeftSide = false
    private var raisedBy = 0

    val isActive: Boolean get() = player != null

    private val ticker = object : Runnable {
        override fun run() {
            if (!isActive) return
            saveProgress()
            refresh()
            handler.postDelayed(this, TICK_MS)
        }
    }

    fun show(
        host: Activity,
        newPlayer: CS3IPlayer,
        newSession: Session,
        onExpand: (Session) -> Unit,
    ) {
        close()
        val root = host.findViewById<ViewGroup>(android.R.id.content) ?: return
        val view = host.layoutInflater.inflate(R.layout.mini_player, root, false) as MaterialCardView

        activity = host
        player = newPlayer
        session = newSession
        expandAction = onExpand
        card = view
        onLeftSide = false
        raisedBy = 0

        video = view.findViewById<androidx.media3.ui.PlayerView>(R.id.mini_player_video).apply {
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            this.player = newPlayer.currentExoPlayer
            keepScreenOn = true
        }
        view.findViewById<ImageButton>(R.id.mini_player_close).setOnClickListener { close() }
        view.findViewById<ImageButton>(R.id.mini_player_play).setOnClickListener {
            player?.handleEvent(CSPlayerEvent.PlayPauseToggle, PlayerEventSource.UI)
            handler.post { refresh() }
        }
        view.setOnTouchListener(DragListener())
        view.setOnClickListener { expand() }

        newPlayer.initCallbacks(eventHandler = ::onPlayerEvent, requestedListeningPercentages = null)

        root.addView(view)
        place()
        val listener = ViewTreeObserver.OnGlobalLayoutListener { place() }
        layoutListener = listener
        root.viewTreeObserver.addOnGlobalLayoutListener(listener)
        handler.postDelayed(ticker, TICK_MS)
        refresh()
    }

    /** Stops playback and removes the window. Safe to call when nothing is showing. */
    fun close() {
        if (!isActive) return
        saveProgress()
        handler.removeCallbacksAndMessages(null)
        unregisterReceiver()

        val host = activity
        val view = card
        layoutListener?.let { listener ->
            host?.findViewById<View>(android.R.id.content)?.viewTreeObserver
                ?.removeOnGlobalLayoutListener(listener)
        }
        video?.player = null
        video?.keepScreenOn = false
        (view?.parent as? ViewGroup)?.removeView(view)

        safe {
            player?.release()
            player?.releaseCallbacks()
        }
        PlayerPipHelper.updatePIPModeActions(host, CSPlayerLoading.IsPaused, false, null)
        if (inSystemPip) CommonActivity.isInPIPMode = false

        activity = null
        player = null
        session = null
        card = null
        video = null
        expandAction = null
        layoutListener = null
        inSystemPip = false
        ResultFragment.updateUI()
    }

    /** Only closes if [host] owns the window, so another activity cannot remove it. */
    fun onHostDestroyed(host: Activity) {
        if (activity === host) close()
    }

    /** The app is no longer visible, which also covers the system window being dismissed. */
    fun onHostStopped(host: Activity) {
        if (activity !== host || host.isChangingConfigurations) return
        saveProgress()
        player?.handleEvent(CSPlayerEvent.Pause, PlayerEventSource.Player)
        refresh()
    }

    fun onPictureInPictureModeChanged(host: Activity, isInPip: Boolean) {
        if (activity !== host) return
        inSystemPip = isInPip
        CommonActivity.isInPIPMode = isInPip
        if (isInPip) registerReceiver(host) else unregisterReceiver()
        place()
        refresh()
    }

    private fun expand() {
        val current = session ?: return
        val open = expandAction ?: return
        close()
        open(current)
    }

    private fun onPlayerEvent(event: PlayerEvent) {
        when (event) {
            is StatusEvent -> handler.post { refresh() }
            is VideoEndedEvent -> handler.post {
                saveProgress()
                refresh()
            }
            is ErrorEvent -> handler.post {
                logError(event.error)
                close()
            }
            else -> Unit
        }
    }

    private fun saveProgress() {
        val current = session ?: return
        val position = player?.getPosition() ?: return
        val duration = player?.getDuration() ?: return
        if (position <= 0L || duration <= 0L) return
        DataStoreHelper.setViewPosAndResume(
            current.id, position, duration, current.meta, current.nextMeta
        )
    }

    private fun refresh() {
        val view = card ?: return
        val active = player ?: return
        val playing = active.getIsPlaying()
        view.findViewById<ImageButton>(R.id.mini_player_play).apply {
            setImageResource(if (playing) R.drawable.np_ic_pause else R.drawable.np_ic_play)
            imageTintList = ColorStateList.valueOf(android.graphics.Color.WHITE)
            isVisible = !inSystemPip
        }
        view.findViewById<ImageButton>(R.id.mini_player_close).isVisible = !inSystemPip
        video?.keepScreenOn = playing
        PlayerPipHelper.updatePIPModeActions(
            activity,
            if (playing) CSPlayerLoading.IsPlaying else CSPlayerLoading.IsPaused,
            true,
            active.getAspectRatio()
        )
    }

    /** Height at the bottom of the screen taken by the navigation dock, keyboard or system bar. */
    private fun bottomObstruction(host: Activity, root: View): Int {
        val insets = ViewCompat.getRootWindowInsets(root)
        val system = insets?.getInsets(WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
        val keyboard = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        val dockShown = host.findViewById<View>(R.id.navigation_compose_view)?.isVisible == true
        val dockedBar = host.findViewById<View>(R.id.nav_view)
        val dock = when {
            !dockShown -> 0
            DockInsets.heightPx > 0 -> DockInsets.heightPx
            dockedBar?.visibility == View.INVISIBLE -> dockedBar.height
            else -> 0
        }
        return maxOf(system, keyboard, dock)
    }

    private fun place() {
        val host = activity ?: return
        val view = card ?: return
        val root = view.parent as? ViewGroup ?: return
        val params = view.layoutParams as? FrameLayout.LayoutParams ?: return

        val width: Int
        val height: Int
        val gravity: Int
        val margin: Int
        var bottom = 0
        if (inSystemPip) {
            // The system window shows the whole activity, so the video has to fill it.
            width = ViewGroup.LayoutParams.MATCH_PARENT
            height = ViewGroup.LayoutParams.MATCH_PARENT
            gravity = Gravity.CENTER
            margin = 0
            view.translationX = 0f
            view.translationY = 0f
        } else {
            val ratio = (player?.getAspectRatio()?.toFloat() ?: (16f / 9f)).coerceIn(0.5f, 2.39f)
            val shortSide = minOf(root.width, root.height).takeIf { it > 0 } ?: return
            width = if (ratio >= 1f) minOf((shortSide * 0.6f).toInt(), 320.toPx)
            else (shortSide * 0.34f).toInt()
            height = (width / ratio).toInt()
            gravity = Gravity.BOTTOM or if (onLeftSide) Gravity.LEFT else Gravity.RIGHT
            margin = 12.toPx
            bottom = bottomObstruction(host, root) + 12.toPx + raisedBy
        }
        view.radius = if (inSystemPip) 0f else 20.toPx.toFloat()

        // Only write when something changed, as this runs after every layout.
        if (params.width == width && params.height == height && params.gravity == gravity &&
            params.leftMargin == margin && params.rightMargin == margin &&
            params.bottomMargin == bottom
        ) return
        params.width = width
        params.height = height
        params.gravity = gravity
        params.setMargins(margin, 0, margin, bottom)
        view.layoutParams = params
    }

    private fun registerReceiver(host: Activity) {
        unregisterReceiver()
        val newReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (ACTION_MEDIA_CONTROL != intent.action) return
                player?.handleEvent(
                    CSPlayerEvent.entries[intent.getIntExtra(EXTRA_CONTROL_TYPE, 0)],
                    source = PlayerEventSource.UI
                )
            }
        }
        val filter = IntentFilter().apply { addAction(ACTION_MEDIA_CONTROL) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            host.registerReceiver(newReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @SuppressLint("UnspecifiedRegisterReceiverFlag")
            host.registerReceiver(newReceiver, filter)
        }
        receiver = newReceiver
    }

    private fun unregisterReceiver() {
        val current = receiver ?: return
        safe { activity?.unregisterReceiver(current) }
        receiver = null
    }

    /** Drag to move; let go to snap to the nearer side. A tap without movement opens the player. */
    private class DragListener : View.OnTouchListener {
        private var startX = 0f
        private var startY = 0f
        private var dragging = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            if (inSystemPip) return false
            val root = view.parent as? View ?: return false
            val dx = event.rawX - startX
            val dy = event.rawY - startY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    dragging = false
                }

                MotionEvent.ACTION_MOVE -> {
                    val slop = ViewConfiguration.get(view.context).scaledTouchSlop
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        view.translationX = dx
                        // Never below its resting place, so it cannot cover the dock.
                        view.translationY = dy.coerceAtMost(0f)
                    }
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        view.performClick()
                        return true
                    }
                    val left = view.left + view.translationX
                    onLeftSide = left + view.width / 2f < root.width / 2f
                    val lift = -view.translationY.coerceAtMost(0f)
                    val highest = (view.top - 48.toPx).coerceAtLeast(0)
                    raisedBy += lift.toInt().coerceAtMost(highest)
                    view.translationX = 0f
                    view.translationY = 0f
                    place()
                }

                MotionEvent.ACTION_CANCEL -> {
                    view.translationX = 0f
                    view.translationY = 0f
                }
            }
            return true
        }
    }
}
