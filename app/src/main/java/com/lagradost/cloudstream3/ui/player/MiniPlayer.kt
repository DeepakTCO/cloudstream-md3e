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
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.settings.sources.SourceLoadCoordinatorRegistry
import com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore
import com.lagradost.cloudstream3.ui.result.ResultFragment
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream4.compose.DockInsets
import kotlin.math.abs
import kotlinx.coroutines.cancel

/**
 * In-app picture in picture. Either loads the video itself or takes over the running player when the full screen player is closed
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
        val links: Set<VideoLink> = emptySet(),
        val subtitles: Set<SubtitleData> = emptySet(),
        val selectedLink: VideoLink? = null,
        val selectedSubtitle: SubtitleData? = null,
    )

    /** Live player handed straight back to [GeneratorPlayer] on expand without reloading links. */
    class HandedOffPlayer(
        val player: CS3IPlayer,
        val session: Session,
        val links: Set<VideoLink>,
        val subtitles: Set<SubtitleData>,
        val currentLink: VideoLink?,
        val selectedSubtitle: SubtitleData?,
        val buffering: Boolean,
    )

    private const val TICK_MS = 2_000L
    private const val CONTROLS_MS = 3_000L
    private const val RANK0_LOWER_QUALITY_WAIT_MS = 300L
    private const val RANK12_WAIT_FOR_RANK0_MS = 900L

    private var pendingExpand: HandedOffPlayer? = null

    fun takePendingExpand(): HandedOffPlayer? {
        val handed = pendingExpand
        pendingExpand = null
        return handed
    }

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
    private var autoStartRunnable: Runnable? = null
    private var autoStartTier: Int = Int.MAX_VALUE

    /** Where the user left the window: distance from the left edge, null until first moved. */
    private var positionX: Int? = null

    /** Height above the resting place just over the dock. */
    private var lift = 0
    private var controlsShown = false
    private val hideControls = Runnable {
        controlsShown = false
        refresh()
    }
    private var buffering = false

    /** Only set while links are still being fetched. */
    private var loader: PlayerGeneratorViewModel? = null
    private var linksObserver: Observer<VideoLive<Set<VideoLink>>?>? = null
    private var loadingObserver: Observer<VideoLive<Resource<Unit>>>? = null
    private val failedLinks = mutableSetOf<VideoLink>()
    private var retriedFreshLinksInMiniPlayer = false
    private var currentLink: VideoLink? = null
    private var playbackAttemptStartMs: Long = 0L
    private var recordedAttemptForLink: VideoLink? = null

    val isActive: Boolean get() = card != null

    private fun cancelAutoStart() {
        autoStartRunnable?.let { handler.removeCallbacks(it) }
        autoStartRunnable = null
        autoStartTier = Int.MAX_VALUE
    }

    private fun scheduleAutoStart(tier: Int, delayMs: Long) {
        if (autoStartRunnable != null && tier >= autoStartTier) return
        autoStartRunnable?.let { handler.removeCallbacks(it) }
        autoStartTier = tier
        val runnable = Runnable {
            autoStartRunnable = null
            autoStartTier = Int.MAX_VALUE
            if (isActive && player == null) start()
        }
        autoStartRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!isActive) return
            saveProgress()
            refresh()
            handler.postDelayed(this, TICK_MS)
        }
    }

    /** Takes over a player that already has a video. Returns false if the overlay could not attach. */
    fun show(
        host: Activity,
        newPlayer: CS3IPlayer,
        newSession: Session,
        isBuffering: Boolean,
        onExpand: (Session) -> Unit,
    ): Boolean {
        if (!attach(host, newSession, onExpand)) return false
        buffering = isBuffering
        player = newPlayer
        currentLink = newSession.selectedLink
        video?.player = newPlayer.currentExoPlayer
        newPlayer.initCallbacks(eventHandler = ::onPlayerEvent, requestedListeningPercentages = null)
        refresh()
        return true
    }

    /** Shows the window straight away and fetches the links from inside it. */
    fun showLoading(
        host: Activity,
        newSession: Session,
        onExpand: (Session) -> Unit,
    ): Boolean {
        if (!attach(host, newSession, onExpand)) return false
        val model = PlayerGeneratorViewModel()
        model.attachGenerator(newSession.generator, newSession.index)
        loader = model

        val links = Observer<VideoLive<Set<VideoLink>>?> {
            if (player == null) {
                val startedNow = safe {
                    val apiName = model.currentApiName()
                    val smartMode = SourceSelectionStore.getSmartMode(host)
                    if (smartMode != com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.MANUAL) {
                        val hasAtLeast1080 = model.state.links.any { item ->
                            val ext = item.first ?: return@any false
                            (ext.quality <= 0 || ext.quality >= com.lagradost.cloudstream3.utils.Qualities.P1080.value) &&
                                !com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.isCoolingDown(host, apiName, ext)
                        }
                        if (!hasAtLeast1080) {
                            return@safe false
                        }
                    }
                    val topSources = SourceSelectionStore.getTopSources(host, apiName, 3)
                    if (topSources.isNotEmpty()) {
                        var hasRank0 = false
                        var hasRank0TopQuality = false
                        var hasRank1 = false
                        var hasRank1TopQuality = false
                        var hasRank2 = false
                        var hasRank2TopQuality = false
                        for (link in model.state.links) {
                            val rank = SourceSelectionStore.getSourceRank(host, apiName, link.first)
                            val isTopQ = SourceSelectionStore.isTopQuality(host, link.first?.quality)
                            when (rank) {
                                0 -> {
                                    hasRank0 = true
                                    if (isTopQ) {
                                        hasRank0TopQuality = true
                                        break
                                    }
                                }
                                1 -> {
                                    hasRank1 = true
                                    if (isTopQ) hasRank1TopQuality = true
                                }
                                2 -> {
                                    hasRank2 = true
                                    if (isTopQ) hasRank2TopQuality = true
                                }
                            }
                        }
                        val rank0Done = model.isTopRankSettled(0)
                        val rank0Active = model.isTopRankActive(0)
                        val rank1Done = model.isTopRankSettled(1)
                        val rank1Active = model.isTopRankActive(1)
                        when {
                            hasRank0TopQuality -> {
                                cancelAutoStart()
                                start()
                                true
                            }
                            hasRank0 -> {
                                scheduleAutoStart(tier = 1, delayMs = RANK0_LOWER_QUALITY_WAIT_MS)
                                false
                            }
                            hasRank1 -> {
                                when {
                                    rank0Done && hasRank1TopQuality -> {
                                        cancelAutoStart()
                                        start()
                                        true
                                    }
                                    rank0Done -> {
                                        scheduleAutoStart(tier = 2, delayMs = 250L)
                                        false
                                    }
                                    rank0Active -> {
                                        scheduleAutoStart(tier = 3, delayMs = 650L)
                                        false
                                    }
                                    else -> {
                                        scheduleAutoStart(tier = 2, delayMs = 250L)
                                        false
                                    }
                                }
                            }
                            hasRank2 -> {
                                val higherDone = rank0Done && rank1Done
                                val higherActive = rank0Active || rank1Active
                                when {
                                    higherDone && hasRank2TopQuality -> {
                                        cancelAutoStart()
                                        start()
                                        true
                                    }
                                    higherDone -> {
                                        scheduleAutoStart(tier = 4, delayMs = 250L)
                                        false
                                    }
                                    higherActive -> {
                                        scheduleAutoStart(tier = 5, delayMs = 750L)
                                        false
                                    }
                                    else -> {
                                        scheduleAutoStart(tier = 4, delayMs = 350L)
                                        false
                                    }
                                }
                            }
                            else -> false
                        }
                    } else {
                        false
                    }
                } == true
                if (startedNow) return@Observer
            }
            refresh()
        }
        val loading = Observer<VideoLive<Resource<Unit>>> { live ->
            if (live.instance == model.state.instance && live.value !is Resource.Loading) {
                cancelAutoStart()
                start()
            }
        }
        linksObserver = links
        loadingObserver = loading
        model.loadLinks()
        model.currentLinks.observeForever(links)
        model.loadingLinks.observeForever(loading)
        refresh()
        return true
    }

    private fun attach(host: Activity, newSession: Session, onExpand: (Session) -> Unit): Boolean {
        if (host.isFinishing || host.isDestroyed) return false
        pendingExpand = null
        close()
        val root = host.findViewById<ViewGroup>(android.R.id.content) ?: return false
        val view = host.layoutInflater.inflate(R.layout.mini_player, root, false) as MaterialCardView

        activity = host
        session = newSession
        expandAction = onExpand
        card = view
        positionX = null
        lift = 0
        controlsShown = false
        buffering = false
        inSystemPip = false
        failedLinks.clear()
        retriedFreshLinksInMiniPlayer = false

        video = view.findViewById<androidx.media3.ui.PlayerView>(R.id.mini_player_video).apply {
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            keepScreenOn = true
        }
        view.findViewById<ImageButton>(R.id.mini_player_close).setOnClickListener { close() }
        view.findViewById<ImageButton>(R.id.mini_player_play).setOnClickListener {
            player?.handleEvent(CSPlayerEvent.PlayPauseToggle, PlayerEventSource.UI)
            handler.post { refresh() }
            restartHideTimer()
        }
        view.findViewById<View>(R.id.mini_player_skip).setOnClickListener { start() }
        view.findViewById<View>(R.id.mini_player_expand).setOnClickListener { expand() }
        // A layer above the video takes the drags and taps, so the video view cannot swallow them.
        view.findViewById<View>(R.id.mini_player_touch).apply {
            setOnTouchListener(DragListener(view))
            setOnClickListener { toggleControls() }
        }

        val overlayElevation = 16.toPx.toFloat()
        view.elevation = overlayElevation
        view.translationZ = overlayElevation
        view.visibility = View.VISIBLE
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
        root.addView(view)
        view.bringToFront()
        place()
        view.post { place() }
        val listener = ViewTreeObserver.OnGlobalLayoutListener { place() }
        layoutListener = listener
        if (root.viewTreeObserver.isAlive) {
            root.viewTreeObserver.addOnGlobalLayoutListener(listener)
        }
        handler.postDelayed(ticker, TICK_MS)
        return true
    }

    /** Picks a link the same way the full screen player does and starts it. */
    private fun start() {
        cancelAutoStart()
        if (player != null) return
        val model = loader ?: return
        val current = session ?: return
        val host = activity as? ComponentActivity ?: return

        val links = model.state.sortLinks(model.currentApiName())
            .filter { it.link !in failedLinks }
            .filterNot { SourceSelectionStore.isBelowStrict1080p(host, it.link.first?.quality) }
        val episode = model.state.generatorState?.meta as? ResultEpisode
        val lastUrl = episode?.let {
            VideoLinksDiskCache.getLastPlayed(host, it.apiName, it.id)?.url
        }
        val link = links.firstOrNull { it.shouldUseLink && it.link.first?.url == lastUrl }?.link
            ?: links.firstOrNull { it.shouldUseLink }?.link
        if (link == null) {
            // Keep waiting while more links can still arrive.
            if (model.state.loading !is Resource.Loading) {
                if (!retriedFreshLinksInMiniPlayer && model.generator is RepoLinkGenerator) {
                    retriedFreshLinksInMiniPlayer = true
                    failedLinks.clear()
                    model.forceClearCache = true
                    model.loadLinks()
                    refresh()
                    return
                }
                showToast(R.string.no_links_found_toast, Toast.LENGTH_SHORT)
                close()
            }
            return
        }

        // Open background extraction gate immediately now that top link is starting.
        model.releasePriorityGate()
        currentLink = link
        playbackAttemptStartMs = System.currentTimeMillis()
        recordedAttemptForLink = null
        link.first?.let { extractor ->
            extractor.extractorData?.let { data ->
                ioSafe { getApiFromNameNull(extractor.source)?.extractorVerifierJob(data) }
            }
        }

        val saved = DataStoreHelper.getViewPos(current.id)
        val resumeAt = saved?.takeIf { it.duration > 0L && it.position * 100L / it.duration <= 95L }
            ?.position ?: 0L

        val newPlayer = CS3IPlayer()
        player = newPlayer
        buffering = true
        newPlayer.initCallbacks(eventHandler = ::onPlayerEvent, requestedListeningPercentages = null)
        val visible = host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        newPlayer.loadPlayer(
            host,
            false,
            link.first,
            link.second,
            startPosition = resumeAt,
            model.state.subtitles,
            null,
            autoPlay = visible,
            preview = false,
        )
        if (!visible) newPlayer.playOnReturn()
        video?.player = newPlayer.currentExoPlayer
        refresh()
    }

    private fun stopLoader() {
        cancelAutoStart()
        val model = loader ?: return
        linksObserver?.let { model.currentLinks.removeObserver(it) }
        loadingObserver?.let { model.loadingLinks.removeObserver(it) }
        model.viewModelScope.cancel()
        loader = null
        linksObserver = null
        loadingObserver = null
    }

    /** Stops playback and removes the window. Safe to call when nothing is showing. */
    fun close() {
        val host = activity
        val view = card
        val listener = layoutListener
        val activePlayer = player
        val activeVideo = video
        val wasInSystemPip = inSystemPip
        if (!isActive && activePlayer == null && host == null) return
        try {
            safe { saveProgress() }
            safe { cancelAutoStart() }
            handler.removeCallbacksAndMessages(null)
            safe { unregisterReceiver() }
            safe { stopLoader() }

            safe {
                val observer = host?.findViewById<View>(android.R.id.content)?.viewTreeObserver
                if (listener != null && observer != null && observer.isAlive) {
                    observer.removeOnGlobalLayoutListener(listener)
                }
            }
            safe { activeVideo?.player = null }
            safe { activeVideo?.keepScreenOn = false }
            safe { (view?.parent as? ViewGroup)?.removeView(view) }

            safe {
                activePlayer?.release()
                activePlayer?.releaseCallbacks()
            }
            safe {
                PlayerPipHelper.updatePIPModeActions(host, CSPlayerLoading.IsPaused, false, null)
            }
            if (wasInSystemPip) CommonActivity.isInPIPMode = false
        } finally {
            activity = null
            currentLink = null
            playbackAttemptStartMs = 0L
            recordedAttemptForLink = null
            player = null
            session = null
            card = null
            video = null
            expandAction = null
            layoutListener = null
            inSystemPip = false
            controlsShown = false
            buffering = false
            failedLinks.clear()
            retriedFreshLinksInMiniPlayer = false
            safe { ResultFragment.updateUI() }
        }
    }

    /** Detaches the window and returns the live player so [GeneratorPlayer] can resume with zero reload. */
    private fun detachWithoutReleasing(): HandedOffPlayer? {
        if (!isActive) return null
        val activePlayer = player ?: return null
        val currentSession = session ?: return null
        if (activePlayer.currentExoPlayer == null) return null

        val handedLinks = loader?.state?.links?.takeIf { it.isNotEmpty() } ?: currentSession.links
        val handedSubs = loader?.state?.subtitles?.takeIf { it.isNotEmpty() } ?: currentSession.subtitles
        val handedLink = currentLink ?: currentSession.selectedLink
        val handedSub = currentSession.selectedSubtitle
        val wasBuffering = buffering

        val host = activity
        val view = card
        val listener = layoutListener
        val activeVideo = video
        val wasInSystemPip = inSystemPip
        try {
            safe { saveProgress() }
            safe { cancelAutoStart() }
            handler.removeCallbacksAndMessages(null)
            safe { unregisterReceiver() }
            safe { stopLoader() }

            safe {
                val observer = host?.findViewById<View>(android.R.id.content)?.viewTreeObserver
                if (listener != null && observer != null && observer.isAlive) {
                    observer.removeOnGlobalLayoutListener(listener)
                }
            }
            safe { activeVideo?.player = null }
            safe { activeVideo?.keepScreenOn = false }
            safe { (view?.parent as? ViewGroup)?.removeView(view) }

            safe { activePlayer.releaseCallbacks() }
            if (wasInSystemPip) CommonActivity.isInPIPMode = false
        } finally {
            activity = null
            currentLink = null
            playbackAttemptStartMs = 0L
            recordedAttemptForLink = null
            player = null
            session = null
            card = null
            video = null
            expandAction = null
            layoutListener = null
            inSystemPip = false
            controlsShown = false
            buffering = false
            failedLinks.clear()
            retriedFreshLinksInMiniPlayer = false
            safe { ResultFragment.updateUI() }
        }

        return HandedOffPlayer(
            player = activePlayer,
            session = currentSession,
            links = handedLinks,
            subtitles = handedSubs,
            currentLink = handedLink,
            selectedSubtitle = handedSub,
            buffering = wasBuffering,
        )
    }

    /** Only closes if [host] owns the window, so another activity cannot remove it. */
    fun onHostDestroyed(host: Activity) {
        if (activity === host) {
            pendingExpand = null
            close()
        }
    }

    /** The app is no longer visible, which also covers the system window being dismissed. */
    fun onHostStopped(host: Activity) {
        if (activity !== host || host.isChangingConfigurations) return
        if (inSystemPip || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && host.isInPictureInPictureMode)) {
            saveProgress()
            return
        }
        saveProgress()
        player?.pauseForBackground()
        refresh()
    }

    fun onHostStarted(host: Activity) {
        if (activity !== host) return
        // Guard against OEMs dropping the exit-PiP callback after dismissing system PiP.
        if (inSystemPip && (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !host.isInPictureInPictureMode)) {
            inSystemPip = false
            CommonActivity.isInPIPMode = false
            unregisterReceiver()
            place()
        }
        player?.resumeFromBackground()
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

    private fun toggleControls() {
        controlsShown = !controlsShown
        refresh()
        restartHideTimer()
    }

    private fun restartHideTimer() {
        handler.removeCallbacks(hideControls)
        if (controlsShown) handler.postDelayed(hideControls, CONTROLS_MS)
    }

    private fun expand() {
        val current = session ?: return
        val open = expandAction ?: return
        val handed = detachWithoutReleasing()
        if (handed != null) {
            pendingExpand = handed
        } else {
            close()
        }
        try {
            open(current)
        } catch (t: Throwable) {
            logError(t)
            val leaked = pendingExpand
            pendingExpand = null
            safe {
                leaked?.player?.release()
                leaked?.player?.releaseCallbacks()
            }
        }
    }

    private fun onPlayerEvent(event: PlayerEvent) {
        when (event) {
            is StatusEvent -> handler.post {
                buffering = event.isPlaying == CSPlayerLoading.IsBuffering
                if (event.isPlaying == CSPlayerLoading.IsPlaying && playbackAttemptStartMs > 0L) {
                    val activeLink = currentLink
                    val ctx = activity
                    if (activeLink != null && ctx != null && activeLink !== recordedAttemptForLink) {
                        recordedAttemptForLink = activeLink
                        val elapsedMs = (System.currentTimeMillis() - playbackAttemptStartMs).coerceAtLeast(1L)
                        playbackAttemptStartMs = 0L
                        val apiName = (session?.meta as? ResultEpisode)?.apiName
                        SourceSelectionStore.recordPlaybackSuccess(ctx, apiName, activeLink.first, elapsedMs)
                        com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.recordPlaybackSuccess(
                            context = ctx,
                            apiName = apiName,
                            link = activeLink.first,
                            startMs = elapsedMs,
                        )
                    }
                }
                refresh()
            }
            is PlayerAttachedEvent -> handler.post {
                video?.player = player?.currentExoPlayer
            }
            is VideoEndedEvent -> handler.post {
                saveProgress()
                refresh()
            }
            is ErrorEvent -> handler.post {
                logError(event.error)
                val failed = currentLink
                val ctx = activity
                if (failed != null && ctx != null) {
                    val apiName = (session?.meta as? ResultEpisode)?.apiName
                    val playbackCode = (event.error as? androidx.media3.common.PlaybackException)?.errorCode
                    val httpCode = CS3IPlayer.findInvalidResponseCode(event.error)
                    val isRangeErr = playbackCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE || httpCode == 416
                    val isTimeout = playbackCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                    SourceSelectionStore.recordPlaybackFailure(ctx, apiName, failed.first)
                    com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.recordPlaybackFailure(
                        context = ctx,
                        apiName = apiName,
                        link = failed.first,
                        httpCode = httpCode,
                        isTimeout = isTimeout,
                        isByteRangeError = isRangeErr,
                    )
                    com.lagradost.cloudstream3.ui.settings.sources.StreamProber.invalidateUrl(failed.first?.url)
                }
                playbackAttemptStartMs = 0L
                if (loader != null && failed != null) {
                    // Try the next link, as the full screen player would.
                    failedLinks.add(failed)
                    video?.player = null
                    safe {
                        player?.release()
                        player?.releaseCallbacks()
                    }
                    player = null
                    start()
                } else {
                    // The running player cannot recover by itself: fetch the links again here.
                    val current = session
                    val host = activity
                    val reopen = expandAction
                    if (current != null && host != null && reopen != null) {
                        showLoading(host, current, reopen)
                    } else {
                        close()
                    }
                }
            }
            else -> Unit
        }
    }

    private fun saveProgress() {
        val current = session ?: return
        // Do not overwrite the saved position before the video has loaded and seeked.
        if (buffering) return
        val position = player?.getPosition() ?: return
        val duration = player?.getDuration() ?: return
        if (position <= 0L || duration <= 0L) return
        DataStoreHelper.setViewPosAndResume(
            current.id, position, duration, current.meta, current.nextMeta
        )
    }

    private fun refresh() {
        val view = card ?: return
        val active = player
        val playing = active?.getIsPlaying() == true
        val waiting = active == null || buffering
        view.findViewById<ImageButton>(R.id.mini_player_play).apply {
            setImageResource(if (playing) R.drawable.np_ic_pause else R.drawable.np_ic_play)
            imageTintList = ColorStateList.valueOf(android.graphics.Color.WHITE)
            isVisible = !inSystemPip && !waiting && controlsShown
        }
        view.findViewById<View>(R.id.mini_player_loading).isVisible = waiting
        view.findViewById<MaterialButton>(R.id.mini_player_skip).apply {
            val model = loader
            val usable = if (model == null || active != null) 0 else {
                model.state.sortLinks(model.currentApiName()).count { it.shouldUseLink }
            }
            isVisible = !inSystemPip && usable > 0 && session?.generator?.canSkipLoading == true
            @SuppressLint("SetTextI18n")
            text = "${context.getString(R.string.skip_loading)} ($usable)"
        }
        view.findViewById<View>(R.id.mini_player_close).isVisible = !inSystemPip && controlsShown
        view.findViewById<View>(R.id.mini_player_expand).isVisible = !inSystemPip && controlsShown
        video?.keepScreenOn = playing || waiting
        PlayerPipHelper.updatePIPModeActions(
            activity,
            when {
                playing -> CSPlayerLoading.IsPlaying
                waiting -> CSPlayerLoading.IsBuffering
                else -> CSPlayerLoading.IsPaused
            },
            true,
            active?.getAspectRatio()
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
        var left = 0
        var bottom = 0
        if (inSystemPip) {
            // The system window shows the whole activity, so the video has to fill it.
            width = ViewGroup.LayoutParams.MATCH_PARENT
            height = ViewGroup.LayoutParams.MATCH_PARENT
            gravity = Gravity.CENTER
        } else {
            val ratio = (player?.getAspectRatio()?.toFloat() ?: (16f / 9f)).coerceIn(0.5f, 2.39f)
            val shortSide = minOf(root.width, root.height).takeIf { it > 0 } ?: return
            width = if (ratio >= 1f) minOf((shortSide * 0.6f).toInt(), 320.toPx)
            else (shortSide * 0.34f).toInt()
            height = (width / ratio).toInt()
            gravity = Gravity.BOTTOM or Gravity.LEFT
            val margin = 12.toPx
            val rightmost = (root.width - width - margin).coerceAtLeast(margin)
            left = (positionX ?: rightmost).coerceIn(margin, rightmost)
            val resting = bottomObstruction(host, root) + margin
            val statusBar = ViewCompat.getRootWindowInsets(root)
                ?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0
            val highest = (root.height - height - resting - statusBar - margin).coerceAtLeast(0)
            // Clamped for display only, so an opening keyboard does not lose the chosen place.
            bottom = resting + lift.coerceIn(0, highest)
        }
        view.radius = if (inSystemPip) 0f else 20.toPx.toFloat()
        view.translationX = 0f
        view.translationY = 0f
        view.alpha = 1f
        view.visibility = View.VISIBLE
        if (root.indexOfChild(view) != root.childCount - 1) {
            view.bringToFront()
        }

        // Only write when something changed, as this runs after every layout.
        if (params.width == width && params.height == height && params.gravity == gravity &&
            params.leftMargin == left && params.bottomMargin == bottom
        ) return
        params.width = width
        params.height = height
        params.gravity = gravity
        params.setMargins(left, 0, 0, bottom)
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

    /** Drag to put the window anywhere above the dock. A tap without movement shows the controls. */
    private class DragListener(private val window: View) : View.OnTouchListener {
        private var startX = 0f
        private var startY = 0f
        private var startLeft = 0
        private var startLift = 0
        private var dragging = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            if (inSystemPip) return false
            val params = window.layoutParams as? FrameLayout.LayoutParams ?: return false
            val host = activity ?: return false
            val root = window.parent as? View ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    startLeft = params.leftMargin
                    // What is on screen, which may be lower than what was asked for.
                    startLift = (params.bottomMargin - bottomObstruction(host, root) - 12.toPx)
                        .coerceAtLeast(0)
                    dragging = false
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    val slop = ViewConfiguration.get(view.context).scaledTouchSlop
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        positionX = startLeft + dx.toInt()
                        lift = (startLift - dy.toInt()).coerceAtLeast(0)
                        place()
                    }
                }

                MotionEvent.ACTION_UP -> if (dragging) {
                    // Forget any distance the finger went past the edges.
                    positionX = params.leftMargin
                    lift = (params.bottomMargin - bottomObstruction(host, root) - 12.toPx)
                        .coerceAtLeast(0)
                } else {
                    view.performClick()
                }
            }
            return true
        }
    }
}
