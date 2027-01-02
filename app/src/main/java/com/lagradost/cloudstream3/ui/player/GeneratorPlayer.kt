package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.utils.expandTall
import com.google.android.material.bottomsheet.BottomSheetDialog
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Spanned
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.core.animation.addListener
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.text.toSpanned
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Format.NO_VALUE
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerNotificationManager
import androidx.media3.ui.PlayerNotificationManager.EXTRA_INSTANCE_ID
import androidx.media3.ui.PlayerNotificationManager.MediaDescriptionAdapter
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.getAniListId
import com.lagradost.cloudstream3.LoadResponse.Companion.getImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.getMalId
import com.lagradost.cloudstream3.LoadResponse.Companion.getTMDbId
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.databinding.DialogOnlineSubtitlesBinding
import com.lagradost.cloudstream3.databinding.FragmentPlayerBinding
import com.lagradost.cloudstream3.databinding.PlayerSelectSourceAndSubsBinding
import com.lagradost.cloudstream3.databinding.PlayerSelectTracksBinding
import com.lagradost.cloudstream3.isAnimeOp
import com.lagradost.cloudstream3.isEpisodeBased
import com.lagradost.cloudstream3.isLiveStream
import com.lagradost.cloudstream3.isMovieType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.mvvm.observeNullable
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.subtitles.AbstractSubtitleEntities
import com.lagradost.cloudstream3.subtitles.AbstractSubtitleEntities.SubtitleSearch
import com.lagradost.cloudstream3.syncproviders.AccountManager.Companion.subtitleProviders
import com.lagradost.cloudstream3.ui.download.DownloadButtonSetup
import com.lagradost.cloudstream3.ui.player.CS3IPlayer.Companion.preferredAudioTrackLanguage
import com.lagradost.cloudstream3.ui.player.CustomDecoder.Companion.updateForcedEncoding
import com.lagradost.cloudstream3.ui.player.PlayerSubtitleHelper.Companion.toSubtitleMimeType
import com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore
import com.lagradost.cloudstream3.ui.result.ACTION_CLICK_DEFAULT
import com.lagradost.cloudstream3.ui.result.EpisodeAdapter
import com.lagradost.cloudstream3.ui.result.FOCUS_SELF
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.ResultFragment
import com.lagradost.cloudstream3.ui.result.ResultFragment.bindLogo
import com.lagradost.cloudstream3.ui.result.ResultViewModel2
import com.lagradost.cloudstream3.ui.result.SyncViewModel
import com.lagradost.cloudstream3.ui.result.setLinearListLayout
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.settings.SettingsFragmentScreen.launchSafe
import com.lagradost.cloudstream3.ui.subtitles.SUBTITLE_AUTO_SELECT_KEY
import com.lagradost.cloudstream3.ui.subtitles.SubtitlesFragment
import com.lagradost.cloudstream3.ui.subtitles.SubtitlesFragment.Companion.getAutoSelectLanguageTagIETF
import com.lagradost.cloudstream3.ui.subtitles.SubtitlesFragmentDialog2
import com.lagradost.cloudstream3.utils.AppContextUtils.getShortSeasonText
import com.lagradost.cloudstream3.utils.AppContextUtils.html
import com.lagradost.cloudstream3.utils.AppContextUtils.sortSubs
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.runOnMainThread
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.getViewPos
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showDialog
import com.lagradost.cloudstream3.utils.SubtitleHelper.fromTagToEnglishLanguageName
import com.lagradost.cloudstream3.utils.SubtitleHelper.fromTagToLanguageName
import com.lagradost.cloudstream3.utils.SubtitleHelper.languages
import com.lagradost.cloudstream3.utils.UIHelper.clipboardHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.hideProgress
import com.lagradost.cloudstream3.utils.UIHelper.hideSystemUI
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.UIHelper.popCurrentPage
import com.lagradost.cloudstream3.utils.UIHelper.showProgress
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream3.utils.downloader.DownloadUtils.getImageBitmapFromUrl
import com.lagradost.cloudstream3.utils.setText
import com.lagradost.cloudstream3.utils.txt
import com.lagradost.cloudstream3.utils.videoskip.VideoSkipStamp
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.safefile.SafeFile
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.io.Serializable
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

@OptIn(UnstableApi::class)
class GeneratorPlayer : FullScreenPlayer() {
    companion object {
        const val NOTIFICATION_ID = 2326
        const val CHANNEL_ID = 7340
        const val STOP_ACTION = "stopcs3"
        private const val DEFAULT_AUTO_SKIP_COUNTDOWN_SECONDS = 5

        private val generators = ConcurrentHashMap<String, VideoGenerator<*>>()
        fun newInstance(
            generator: VideoGenerator<*>,
            index: Int,
            syncData: HashMap<String, String>? = null
        ): Bundle {
            Log.i(TAG, "newInstance = $syncData")
            val uuid = UUID.randomUUID().toString()
            generators[uuid] = generator
            return Bundle().apply {
                putString("uuid", uuid)
                putInt("index", index)
                if (syncData != null) putSerializable("syncData", syncData)
            }
        }

        val subsProviders = subtitleProviders
        val subsProvidersIsActive
            get() = subsProviders.isNotEmpty()
    }


    private var limitTitle = 0
    private var showTitle = false
    private var showName = false
    private var showResolution = false
    private var showMediaInfo = false

    private lateinit var viewModel: PlayerGeneratorViewModel //by activityViewModels()
    private lateinit var sync: SyncViewModel

    private var currentSelectedLink: Pair<ExtractorLink?, ExtractorUri?>? = null
    private var currentSelectedSubtitles: SubtitleData? = null
    private val currentMeta: Any? get() = viewModel.state.generatorState?.meta
    private val nextMeta: Any? get() = viewModel.state.generatorState?.nextMeta

    private var isPlayerActive: AtomicBoolean = AtomicBoolean(false)
    private var isNextEpisode: Boolean = false // this is used to reset the watch time
    private val autoStartHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var autoStartRunnable: Runnable? = null
    private var autoStartTier: Int = Int.MAX_VALUE

    private fun cancelAutoStart() {
        autoStartRunnable?.let { autoStartHandler.removeCallbacks(it) }
        autoStartRunnable = null
        autoStartTier = Int.MAX_VALUE
    }

    private fun scheduleAutoStart(tier: Int, delayMs: Long) {
        if (autoStartRunnable != null && tier >= autoStartTier) return
        autoStartRunnable?.let { autoStartHandler.removeCallbacks(it) }
        autoStartTier = tier
        val runnable = Runnable {
            autoStartRunnable = null
            autoStartTier = Int.MAX_VALUE
            if (!isPlayerActive.get() && isAdded) startPlayer()
        }
        autoStartRunnable = runnable
        autoStartHandler.postDelayed(runnable, delayMs)
    }

    private var preferredAutoSelectSubtitles: String? = null // null means do nothing, "" means none
    private val allMeta: List<ResultEpisode>?
        get() = viewModel.state.generatorState?.allMeta?.filterIsInstance<ResultEpisode>()
            ?.map { episode ->
                // Refresh all the episodes watch duration
                getViewPos(episode.id)?.let { data ->
                    episode.copy(position = data.position, duration = data.duration)
                } ?: episode
            }

    // Smart English-only subtitle auto-select & auto-sync state (cleared per episode / releasePlayer)
    private var manualSubtitleOverrideThisSession: Boolean = false
    private var autoSyncJob: Job? = null

    private val ONLINE_SUB_WAIT_MS = 8_000L
    private val ONLINE_SUB_MAX_WAIT_MS = 20_000L
    private var onlineWaitJob: Job? = null

    /** Subtitles skipped with the Smart subs button, per episode, until the player is closed. */
    private val skippedSubKeys = mutableMapOf<String, MutableSet<String>>()

    private fun isSkippedSubtitle(sub: SubtitleData): Boolean =
        skippedSubKeys[subtitleEpisodeKey()]?.contains(SmartSubtitleStore.subtitleKey(sub)) == true

    /** Set by the player button, which runs smart subtitles even if they are off in settings. */
    private var forceSmartSubtitles: Boolean = false
    private var subtitleVerifyJob: Job? = null
    private var onlineSubFallbackDone: Boolean = false
    private var autoSyncRetries: Int = 0
    private var autoSyncConfidentDone: Boolean = false
    private var lastDriftCheckPosMs: Long = -1L
    private val triedAutoSubKeys: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val deadAutoSubKeys: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val verifiedWorkingSubKeys: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val parsedCueCache = java.util.concurrent.ConcurrentHashMap<String, List<SubtitleSyncEngine.CueInterval>>()
    private var cachedAnchorCues: List<SubtitleSyncEngine.CueInterval> = emptyList()

    private fun resetSmartSubtitleSession() {
        autoSyncJob?.cancel()
        autoSyncJob = null
        onlineWaitJob?.cancel()
        onlineWaitJob = null
        subtitleVerifyJob?.cancel()
        subtitleVerifyJob = null
        (player as? CS3IPlayer)?.speechEnergyProcessor?.let {
            it.stopCollection()
            it.onWindowReady = null
        }
        (player as? CS3IPlayer)?.onSignificantSeek = null
        manualSubtitleOverrideThisSession = false
        forceSmartSubtitles = false
        onlineSubFallbackDone = false
        autoSyncRetries = 0
        autoSyncConfidentDone = false
        lastDriftCheckPosMs = -1L
        triedAutoSubKeys.clear()
        deadAutoSubKeys.clear()
        verifiedWorkingSubKeys.clear()
        parsedCueCache.clear()
        cachedAnchorCues = emptyList()
    }

    private fun smartSubtitlesOn(context: Context): Boolean =
        forceSmartSubtitles || SmartSubtitleStore.isSmartAutoSubEnabled(context)

    private fun autoSyncOn(context: Context): Boolean =
        forceSmartSubtitles || SmartSubtitleStore.isAutoSyncEnabled(context)

    override fun rerunSmartSubtitles() {
        val ctx = context ?: return
        if (!isPlayerActive.get() || !::viewModel.isInitialized) return
        // Asking again while a subtitle is on means that one is no good for this session.
        val rejected = currentSelectedSubtitles ?: player.getCurrentPreferredSubtitle()
        val episodeKey = subtitleEpisodeKey()
        if (rejected != null && episodeKey != null) {
            skippedSubKeys.getOrPut(episodeKey) { mutableSetOf() }
                .add(SmartSubtitleStore.subtitleKey(rejected))
        }
        resetSmartSubtitleSession()
        forceSmartSubtitles = true
        // The reset unhooks the sync listeners, so hook them up again.
        (player as? CS3IPlayer)?.onSignificantSeek = { handleSignificantSeekForDrift(it) }
        (player as? CS3IPlayer)?.speechEnergyProcessor?.onWindowReady = { start, bins, isDriftCheck ->
            handleAudioSyncWindowReady(start, bins, isDriftCheck)
        }
        // A remembered offset would stop the sync from running again.
        SmartSubtitleStore.clearOffset(ctx, subtitleEpisodeKey())
        showToast("Finding the best synced subtitles…", Toast.LENGTH_SHORT)

        val ranked = getSmartRankedEnglishSubtitles(viewModel.state.subtitles)
        val syncableCandidates = ranked.filter { it.origin != SubtitleOrigin.EMBEDDED_IN_VIDEO }
        if (syncableCandidates.isEmpty()) {
            // No external/downloaded loadable English tracks yet — search online providers right away
            // instead of stepping blindly into another empty embedded track.
            runOnlineEnglishSubtitleFallbackIfNeeded()
            armAudioSyncIfEligible()
            return
        }
        val firstSyncable = syncableCandidates.first()
        currentSelectedSubtitles = firstSyncable
        setSubtitles(firstSyncable, false)
        player.saveData()
        player.reloadPlayer(ctx)
        player.handleEvent(CSPlayerEvent.Play)
        verifyActiveSubtitleOrFailover(firstSyncable)
        armAudioSyncIfEligible()
    }

    private fun subtitleEpisodeKey(): String? {
        if (!::viewModel.isInitialized) return null
        val api = viewModel.currentApiName().orEmpty()
        val epId = (currentMeta as? ResultEpisode)?.id?.toString()
            ?: currentSelectedLink?.first?.url?.substringBefore('?').orEmpty()
        if (api.isBlank() && epId.isBlank()) return null
        return "$api|$epId"
    }

    private fun isLikelyNonEnglishAudio(): Boolean {
        val resp = if (::viewModel.isInitialized) viewModel.state.generatorState?.response else null
        val ep = currentMeta as? ResultEpisode
        return SmartSubtitleStore.isLikelyNonEnglishVideo(
            tvType = ep?.tvType ?: resp?.type,
            tags = resp?.tags,
            apiName = ep?.apiName ?: resp?.apiName,
        )
    }

    override fun onManualSubtitleOffsetApplied(offsetMs: Long) {
        manualSubtitleOverrideThisSession = true
        autoSyncJob?.cancel()
        subtitleVerifyJob?.cancel()
        (player as? CS3IPlayer)?.speechEnergyProcessor?.stopCollection()
        SmartSubtitleStore.saveOffset(context, subtitleEpisodeKey(), currentSelectedSubtitles, offsetMs)
    }

    private fun setSubtitles(subtitle: SubtitleData?, userInitiated: Boolean): Boolean {
        if (userInitiated) {
            manualSubtitleOverrideThisSession = true
            autoSyncJob?.cancel()
            subtitleVerifyJob?.cancel()
            (player as? CS3IPlayer)?.speechEnergyProcessor?.stopCollection()
            if (subtitle != null && SmartSubtitleStore.isEnglishSubtitle(subtitle) && ::viewModel.isInitialized) {
                SmartSubtitleStore.saveShowWinner(context, viewModel.currentShowKey(), subtitle)
            }
        }
        // If subtitle is changed and user initiated -> Save the language
        if (subtitle != currentSelectedSubtitles && userInitiated) {
            val subtitleLanguageTagIETF = if (subtitle == null) {
                "" // -> No Subtitles
            } else {
                subtitle.getIETF_tag()
            }

            if (subtitleLanguageTagIETF != null) {
                Log.i(TAG, "Set SUBTITLE_AUTO_SELECT_KEY to '$subtitleLanguageTagIETF'")
                setKey(SUBTITLE_AUTO_SELECT_KEY, subtitleLanguageTagIETF)
                preferredAutoSelectSubtitles = subtitleLanguageTagIETF
            }
        }

        currentSelectedSubtitles = subtitle
        if (::viewModel.isInitialized) {
            viewModel.activeSelectedSubtitle = subtitle
            if (userInitiated) {
                persistSession()
            }
        }
        //Log.i(TAG, "setSubtitles = $subtitle")
        return player.setPreferredSubtitles(subtitle)
    }

    override fun embeddedSubtitlesFetched(subtitles: List<SubtitleData>) {
        viewModel.addSubtitles(subtitles.toSet())
    }

    override fun onTracksInfoChanged() {
        val tracks = player.getVideoTracks()
        playerBinding?.playerTracksBtt?.isVisible =
            tracks.allVideoTracks.size > 1 || tracks.allAudioTracks.size > 1
        // Only set the preferred language if it is available.
        // Otherwise, it may give some users audio track init failed!
        if (tracks.allAudioTracks.any { it.language == preferredAudioTrackLanguage }) {
            player.setPreferredAudioTrack(preferredAudioTrackLanguage)
        }
        updatePlayerInfo()
    }

    private var playbackAttemptStartMs: Long = 0L
    private var recordedAttemptForLink: VideoLink? = null
    private var smartRaceJob: Job? = null
    private var qualityUpgradeJob: Job? = null
    private var qualityUpgradeCandidate: VideoLink? = null
    private val dismissedUpgradeUrls = mutableSetOf<String>()
    private val attemptedStallFailoverUrls = mutableSetOf<String>()
    private val attemptedLanguageRescueUrls = mutableSetOf<String>()
    private var hideUpgradePillRunnable: Runnable? = null

    private fun enableEnglishSubtitleFallback() {
        val subs = if (::viewModel.isInitialized) viewModel.state.subtitles else return
        val engSub = subs.firstOrNull { sub ->
            val name = sub.originalName.lowercase()
            val code = sub.languageCode?.lowercase().orEmpty()
            code == "en" || code == "eng" || code.startsWith("en-") ||
                name.contains("english") || name.contains("eng")
        } ?: return
        if (currentSelectedSubtitles != engSub) {
            setSubtitles(engSub, true)
            showToast("No English audio found — English subtitles enabled", Toast.LENGTH_SHORT)
        }
    }

    private fun handleNonEnglishOnlyStream() {
        val ctx = context ?: return
        val active = currentSelectedLink ?: return
        val activeUrl = active.first?.url ?: return
        if (!isAdded || !isPlayerActive.get() || !::viewModel.isInitialized) return
        val audioMode = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.getAudioLanguageMode(ctx)
        if (audioMode == com.lagradost.cloudstream3.ui.settings.sources.AudioLanguageMode.ANY) return
        if (!attemptedLanguageRescueUrls.add(activeUrl)) return

        val apiName = viewModel.currentApiName()
        val bucket = viewModel.currentContentBucket()
        val showKey = viewModel.currentShowKey()

        smartRaceJob?.cancel()
        smartRaceJob = lifecycleScope.launch {
            val candidates = viewModel.state.links.filter {
                it != active &&
                    it !in viewModel.state.erroredLinks &&
                    it.first?.url !in attemptedLanguageRescueUrls &&
                    !com.lagradost.cloudstream3.ui.settings.sources.SourceLanguage.isExplicitNonEnglish(it.first)
            }
            if (candidates.isEmpty()) {
                enableEnglishSubtitleFallback()
                return@launch
            }
            val race = com.lagradost.cloudstream3.ui.settings.sources.SourceRacer.raceBestLink(
                context = ctx,
                apiName = apiName,
                candidates = candidates,
                erroredLinks = viewModel.state.erroredLinks + active,
                mode = com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.INSTANT,
                contentBucket = bucket,
                showKey = showKey,
                audioMode = com.lagradost.cloudstream3.ui.settings.sources.AudioLanguageMode.ENGLISH_ONLY,
            )
            val winner = race.winner
            if (winner != null && winner != active && isAdded && isPlayerActive.get() && currentSelectedLink == active) {
                val resumePos = (player.getPosition() ?: lastRecordedPosition).takeIf { it > 0L }
                showToast("Switching to English stream", Toast.LENGTH_SHORT)
                loadLink(winner, sameEpisode = true, explicitStartPosition = resumePos)
            } else {
                enableEnglishSubtitleFallback()
            }
        }
    }

    private fun hideQualityUpgradePill(animate: Boolean = true) {
        hideUpgradePillRunnable?.let { autoStartHandler.removeCallbacks(it) }
        hideUpgradePillRunnable = null
        val pill = binding?.qualityUpgradePill ?: return
        if (!pill.isVisible && pill.alpha == 0f) return
        if (!animate) {
            pill.animate().cancel()
            pill.alpha = 0f
            pill.isVisible = false
            return
        }
        pill.animate()
            .alpha(0f)
            .translationY(-18f)
            .scaleX(0.92f)
            .scaleY(0.92f)
            .setDuration(180L)
            .withEndAction {
                pill.isVisible = false
                pill.translationY = 0f
                pill.scaleX = 1f
                pill.scaleY = 1f
            }
            .start()
    }

    private fun showQualityUpgradePill(candidate: VideoLink) {
        val ctx = context ?: return
        val ext = candidate.first ?: return
        val pill = binding?.qualityUpgradePill ?: return
        val textView = binding?.qualityUpgradePillText ?: return
        val dismissBtn = binding?.qualityUpgradePillDismiss
        val label = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.formatQualityLabel(ext.quality)
        qualityUpgradeCandidate = candidate
        textView.text = "Switch to $label"

        pill.setOnClickListener {
            val target = qualityUpgradeCandidate ?: return@setOnClickListener
            val haptic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.view.HapticFeedbackConstants.CONFIRM
            } else {
                android.view.HapticFeedbackConstants.VIRTUAL_KEY
            }
            it.performHapticFeedback(haptic)
            hideQualityUpgradePill(animate = true)
            val resumePos = (player.getPosition() ?: lastRecordedPosition).takeIf { p -> p > 0L }
            loadLink(target, sameEpisode = true, explicitStartPosition = resumePos)
        }
        dismissBtn?.setOnClickListener {
            qualityUpgradeCandidate?.first?.url?.let { u -> dismissedUpgradeUrls.add(u) }
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            hideQualityUpgradePill(animate = true)
        }

        if (!pill.isVisible) {
            pill.animate().cancel()
            pill.alpha = 0f
            pill.translationY = -20f
            pill.scaleX = 0.88f
            pill.scaleY = 0.88f
            pill.isVisible = true
            pill.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(280L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.3f))
                .start()
        }
        // Stays visible permanently until the user manually clicks the cross button (or switches quality).
        hideUpgradePillRunnable?.let { autoStartHandler.removeCallbacks(it) }
        hideUpgradePillRunnable = null
    }

    private fun checkAndOfferQualityUpgrade() {
        val ctx = context ?: return
        if (!isPlayerActive.get() || !::viewModel.isInitialized) return
        val active = currentSelectedLink ?: return
        val candidate = viewModel.findQualityUpgrade(ctx, active) ?: return
        val url = candidate.first?.url ?: return
        if (url in dismissedUpgradeUrls || qualityUpgradeCandidate?.first?.url == url) return
        if (qualityUpgradeJob?.isActive == true) return
        val apiName = viewModel.currentApiName()
        val bucket = viewModel.currentContentBucket()
        qualityUpgradeJob = lifecycleScope.launch {
            val probe = com.lagradost.cloudstream3.ui.settings.sources.StreamProber.probe(
                context = ctx,
                apiName = apiName,
                link = candidate.first ?: return@launch,
                contentBucket = bucket,
            )
            if (probe.playable && isAdded && isPlayerActive.get() && currentSelectedLink == active && url !in dismissedUpgradeUrls) {
                showQualityUpgradePill(candidate)
            }
        }
    }

    private var hedgedSwapRunnable: Runnable? = null

    private fun cancelHedgedSwapTimer() {
        hedgedSwapRunnable?.let { autoStartHandler.removeCallbacks(it) }
        hedgedSwapRunnable = null
    }

    private fun isPastFastBudget(): Boolean {
        val started = playTapElapsedMs
        return started > 0L && (android.os.SystemClock.elapsedRealtime() - started) >= 3_200L
    }

    private fun recordStalledLink(link: com.lagradost.cloudstream3.utils.ExtractorLink?) {
        val slowUrl = link?.url
        if (!slowUrl.isNullOrBlank()) {
            attemptedStallFailoverUrls.add(slowUrl)
            val slowCdn = com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.normalizeCdnGroup(slowUrl)
            if (slowCdn.isNotBlank()) sessionStalledCdns.add(slowCdn)
        }
        val slowFamily = com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.stallFamilyKey(link)
        if (!slowFamily.isNullOrBlank()) {
            sessionStalledCdns.add(slowFamily)
        }
    }

    private val sessionExcludedKeys = mutableSetOf<String>()

    private fun isSessionExcluded(link: VideoLink?): Boolean {
        val ext = link?.first ?: return false
        val url = ext.url
        if (url.isNotBlank() && url in sessionExcludedKeys) return true
        val dedupe = com.lagradost.cloudstream3.ui.settings.sources.StreamProber.canonicalDedupeKey(ext)
        return dedupe.isNotBlank() && dedupe in sessionExcludedKeys
    }

    private fun excludeLinkForSession(link: VideoLink?) {
        val ext = link?.first ?: return
        if (ext.url.isNotBlank()) sessionExcludedKeys.add(ext.url)
        val dedupe = com.lagradost.cloudstream3.ui.settings.sources.StreamProber.canonicalDedupeKey(ext)
        if (dedupe.isNotBlank()) sessionExcludedKeys.add(dedupe)
    }

    private fun isLinkStalledInSession(link: com.lagradost.cloudstream3.utils.ExtractorLink?): Boolean {
        val cdn = com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.normalizeCdnGroup(link?.url)
        val family = com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.stallFamilyKey(link)
        return (cdn.isNotBlank() && cdn in sessionStalledCdns) || (family != null && family in sessionStalledCdns)
    }

    override fun skipLinkForSession() {
        val ctx = context ?: return
        val active = currentSelectedLink ?: return
        if (!isAdded || !::viewModel.isInitialized) return

        excludeLinkForSession(active)
        viewModel.modifyState { addError(active) }
        viewModel.resumeBackgroundLinkLoading()
        showToast("Skipped link for this session — switching stream", Toast.LENGTH_SHORT)

        val apiName = viewModel.currentApiName()
        val bucket = viewModel.currentContentBucket()
        val resumePos = (player.getPosition() ?: lastRecordedPosition).takeIf { it > 0L }

        val instantRunnerUp = popVerifiedRunnerUp(ctx, apiName, exclude = active)
        if (instantRunnerUp != null) {
            loadLink(instantRunnerUp, sameEpisode = true, explicitStartPosition = resumePos, explicitAutoPlay = true)
            return
        }

        smartRaceJob?.cancel()
        smartRaceJob = lifecycleScope.launch {
            while (isAdded && isPlayerActive.get() && currentSelectedLink == active) {
                val candidates = viewModel.state.links.filter {
                    it != active &&
                        it !in viewModel.state.erroredLinks &&
                        !isSessionExcluded(it)
                }
                val stillLoading = viewModel.state.loading is Resource.Loading
                if (candidates.isEmpty()) {
                    if (stillLoading) {
                        viewModel.releasePriorityGate()
                        kotlinx.coroutines.delay(1_000L)
                        continue
                    }
                    val fallbackNext = getNextLink()?.link
                    if (fallbackNext != null && fallbackNext != active && !isSessionExcluded(fallbackNext)) {
                        loadLink(fallbackNext, sameEpisode = true, explicitStartPosition = resumePos, explicitAutoPlay = true)
                    } else {
                        showToast("No other links available right now", Toast.LENGTH_SHORT)
                    }
                    return@launch
                }
                val strict4k = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict4kEnabled(ctx)
                val race = com.lagradost.cloudstream3.ui.settings.sources.SourceRacer.raceBestLink(
                    context = ctx,
                    apiName = apiName,
                    candidates = candidates,
                    erroredLinks = viewModel.state.erroredLinks + active,
                    mode = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.getSmartMode(ctx)
                        .takeUnless { it == com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.MANUAL }
                        ?: com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.INSTANT,
                    contentBucket = bucket,
                    showKey = viewModel.currentShowKey(),
                    audioMode = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.getAudioLanguageMode(ctx),
                    stalledCdns = sessionStalledCdns.toSet(),
                    allowNon4kFallback = !strict4k,
                    strict4k = strict4k,
                )
                verifiedRunnerUps.clear()
                verifiedRunnerUps.addAll(race.runnerUps.filterNot { isSessionExcluded(it) })
                val winner = race.winner
                if (!isAdded || !isPlayerActive.get() || currentSelectedLink != active) return@launch
                if (winner != null && !isSessionExcluded(winner)) {
                    loadLink(winner, sameEpisode = true, explicitStartPosition = resumePos, explicitAutoPlay = true)
                    return@launch
                } else if (viewModel.state.loading is Resource.Loading) {
                    viewModel.releasePriorityGate()
                    kotlinx.coroutines.delay(1_000L)
                    continue
                } else {
                    val fallbackNext = getNextLink()?.link
                    val meetsQuality = !strict4k || (fallbackNext?.first?.quality ?: 0) >= com.lagradost.cloudstream3.utils.Qualities.P2160.value
                    if (fallbackNext != null && fallbackNext != active && !isSessionExcluded(fallbackNext) && meetsQuality) {
                        loadLink(fallbackNext, sameEpisode = true, explicitStartPosition = resumePos, explicitAutoPlay = true)
                    } else {
                        showToast(
                            if (strict4k) "No other 4K streams found (Strict 4K)" else "No other playable links found",
                            Toast.LENGTH_SHORT,
                        )
                    }
                    return@launch
                }
            }
        }
    }

    private fun scheduleHedgedSwapTimer(activeLink: VideoLink, startPos: Long?, retryAttempt: Int = 0) {
        cancelHedgedSwapTimer()
        val is4k = (activeLink.first?.quality ?: 0) >= com.lagradost.cloudstream3.utils.Qualities.P2160.value
        val strict4k = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict4kEnabled(context)
        val patientStrict4k = strict4k &&
            com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict4kPatientTimersEnabled(context)
        val legacyStrict4kTimers = strict4k && !patientStrict4k
        val patient = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isPatientBufferingActive(context)
        val initialDelayMs = when {
            legacyStrict4kTimers -> 1_800L
            patientStrict4k -> 6_500L
            is4k || patient -> 4_500L
            else -> 1_800L
        }
        val retryDelayMs = when {
            legacyStrict4kTimers -> 400L
            patientStrict4k -> 1_000L
            is4k || patient -> 800L
            else -> 400L
        }
        val runnerUpWaitMs = when {
            legacyStrict4kTimers -> 2_400L
            patientStrict4k -> 8_000L
            is4k || patient -> 5_500L
            else -> 2_400L
        }
        val delayMs = if (retryAttempt == 0) initialDelayMs else retryDelayMs
        val runnable = Runnable {
            hedgedSwapRunnable = null
            val ctx = context ?: return@Runnable
            if (!isAdded || !isPlayerActive.get() || !::viewModel.isInitialized) return@Runnable
            if (currentSelectedLink != activeLink) return@Runnable
            val cs3 = player as? CS3IPlayer ?: return@Runnable
            if (cs3.hasRenderedFirstFrame() || !cs3.getIsPlaying()) return@Runnable

            val apiName = viewModel.currentApiName()
            val errored = viewModel.state.erroredLinks
            var swapTarget = com.lagradost.cloudstream3.ui.settings.sources.StreamPrefetcher.popWarmedBackup(
                context = ctx,
                apiName = apiName,
                exclude = activeLink,
                erroredLinks = errored,
                stalledCdns = sessionStalledCdns,
            )?.takeUnless { isSessionExcluded(it) }
            if (swapTarget == null) {
                val waitedSinceTap = if (playTapElapsedMs > 0L) {
                    android.os.SystemClock.elapsedRealtime() - playTapElapsedMs
                } else {
                    initialDelayMs + retryAttempt * retryDelayMs
                }
                if (waitedSinceTap >= runnerUpWaitMs || retryAttempt >= 2) {
                    swapTarget = popVerifiedRunnerUp(ctx, apiName, exclude = activeLink)
                }
            }

            if (swapTarget == null) {
                // Don't burn hedgedSwapFired until a backup actually exists; retry briefly.
                if (retryAttempt < 5 && currentSelectedLink == activeLink && !cs3.hasRenderedFirstFrame()) {
                    scheduleHedgedSwapTimer(activeLink, startPos, retryAttempt + 1)
                }
                return@Runnable
            }
            if (!com.lagradost.cloudstream3.ui.settings.sources.StreamPrefetcher.markHedgedSwapAllowed()) return@Runnable

            recordStalledLink(activeLink.first)
            val resumePos = (player.getPosition() ?: startPos ?: lastRecordedPosition).takeIf { it > 0L }
            showToast("Switched to faster server", Toast.LENGTH_SHORT)
            loadLink(swapTarget, sameEpisode = true, explicitStartPosition = resumePos, explicitAutoPlay = true)
        }
        hedgedSwapRunnable = runnable
        autoStartHandler.postDelayed(runnable, delayMs)
    }

    private fun popVerifiedRunnerUp(
        context: android.content.Context?,
        apiName: String?,
        exclude: VideoLink?,
    ): VideoLink? {
        val errored = if (::viewModel.isInitialized) viewModel.state.erroredLinks else emptySet()
        // Prefer a pre-warmed backup first, then a pre-verified runner-up on a non-stalled host/family.
        com.lagradost.cloudstream3.ui.settings.sources.StreamPrefetcher.popWarmedBackup(
            context = context,
            apiName = apiName,
            exclude = exclude,
            erroredLinks = errored,
            stalledCdns = sessionStalledCdns,
        )?.takeUnless { isSessionExcluded(it) }?.let { return it }

        val strict4k = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict4kEnabled(context)
        val iter = verifiedRunnerUps.iterator()
        var fallback: VideoLink? = null
        while (iter.hasNext()) {
            val cand = iter.next()
            val link = cand.first
            if (cand == exclude || cand in errored || isSessionExcluded(cand) ||
                (strict4k && (link?.quality ?: 0) < com.lagradost.cloudstream3.utils.Qualities.P2160.value) ||
                com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isBelowStrict1080p(context, link?.quality) ||
                com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isLinkBlocked(context, apiName, link)
            ) {
                iter.remove()
                continue
            }
            if (!isLinkStalledInSession(link)) {
                iter.remove()
                return cand
            } else if (fallback == null) {
                fallback = cand
            }
        }
        if (fallback != null) {
            verifiedRunnerUps.remove(fallback)
        }
        return fallback
    }

    private var attemptedPatientStallRetry: Boolean = false
    private var notifiedStillSearching: Boolean = false

    private fun handleAllProbesFailedOnStart(fallbackLink: VideoLink) {
        if (!isAdded || isPlayerActive.get()) return
        val stillLoading = ::viewModel.isInitialized && viewModel.state.loading is Resource.Loading
        if (stillLoading) {
            if (!notifiedStillSearching) {
                notifiedStillSearching = true
                showToast("Still searching for a fast stream…", Toast.LENGTH_SHORT)
            }
            viewModel.releasePriorityGate()
            scheduleAutoStart(tier = 2, delayMs = 1_200L)
            return
        }
        val strict4k = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict4kEnabled(context)
        if (strict4k && (fallbackLink.first?.quality ?: 0) < com.lagradost.cloudstream3.utils.Qualities.P2160.value) {
            showToast("No 4K stream found (Strict 4K is enabled)", Toast.LENGTH_LONG)
            return
        }
        if (com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isBelowStrict1080p(context, fallbackLink.first?.quality)) {
            showToast("No 1080p stream found (Strict 1080p is enabled)", Toast.LENGTH_LONG)
            return
        }
        // Scrapers finished and probes didn't confirm a fast winner: try the best un-errored link
        // instead of exiting the player so playback still has a chance to start.
        if (!isPlayerActive.compareAndSet(false, true)) return
        binding?.overlayLoadingSkipButton?.isVisible = false
        viewModel.releasePriorityGate()
        loadLink(fallbackLink, false)
        showPlayerMetadata()
    }

    /**
     * The cached video never played: drop it and load links from scratch, so the usual
     * smart selection picks a source. Returns false when this does not apply.
     */
    private fun reloadAfterCachedLinkFailed(): Boolean {
        if (!awaitingCachedPlayback || !isAdded || !::viewModel.isInitialized) return false
        if (viewModel.generator !is RepoLinkGenerator || viewModel.state.loading is Resource.Loading) return false
        awaitingCachedPlayback = false
        showToast("Saved link didn't play — finding a new source", Toast.LENGTH_SHORT)
        smartRaceJob?.cancel()
        releasePlayer()
        viewModel.forceClearCache = true
        viewModel.loadLinks()
        return true
    }

    private var checkedResolutionForUrl: String? = null
    private var checkedResolutionWidth: Int = 0
    private var checkedResolutionHeight: Int = 0
    private var resolutionUpgradeJob: Job? = null

    private fun handleDetectedVideoResolution(link: VideoLink, width: Int, height: Int) {
        val ctx = context ?: return
        if (!isAdded || !isPlayerActive.get() || !::viewModel.isInitialized) return
        if (currentSelectedLink != link) return
        val linkUrl = link.first?.url ?: return
        val store = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore
        if (!store.isResolutionCheck1080pActive(ctx)) return
        // Always re-check if the reported resolution changed (catches HLS ABR dropping from 1080p to ~800p/720p).
        if (checkedResolutionForUrl == linkUrl && checkedResolutionWidth == width && checkedResolutionHeight == height) {
            return
        }
        checkedResolutionForUrl = linkUrl
        checkedResolutionWidth = width
        checkedResolutionHeight = height
        if (store.isReal1080pResolution(ctx, width, height)) {
            resolutionUpgradeJob?.cancel()
            return
        }
        // Best Quality + Allow 1080p skips streams below 1080p; Balanced + Strict 1080p does the same.
        val apiName = viewModel.currentApiName()
        excludeLinkForSession(link)
        val hasNextCandidate = viewModel.state.links.any {
            it != link &&
                it !in viewModel.state.erroredLinks &&
                !isSessionExcluded(it) &&
                !store.isBelowStrict1080p(ctx, it.first?.quality) &&
                !store.isLinkBlocked(ctx, apiName, it.first)
        }
        if (awaitingCachedPlayback && !hasNextCandidate) {
            reloadAfterCachedLinkFailed()
            return
        }
        awaitingCachedPlayback = false
        val next = getNextLink()?.link?.takeUnless { it == link || isSessionExcluded(it) }
        if (next != null) {
            resolutionUpgradeJob?.cancel()
            val resumePos = (player.getPosition() ?: lastRecordedPosition).takeIf { it > 0L }
            showToast("Stream is ${width}×${height} (below 1080p) — trying another source", Toast.LENGTH_SHORT)
            loadLink(next, sameEpisode = true, explicitStartPosition = resumePos, explicitAutoPlay = true)
        } else {
            viewModel.resumeBackgroundLinkLoading()
            if (viewModel.state.loading is Resource.Loading) {
                viewModel.releasePriorityGate()
                showToast("Stream is ${width}×${height} (below 1080p) — searching for 1080p", Toast.LENGTH_SHORT)
                // Keep checking as new links arrive so we swap immediately once a real 1080p stream appears.
                resolutionUpgradeJob?.cancel()
                resolutionUpgradeJob = lifecycleScope.launch {
                    repeat(20) {
                        kotlinx.coroutines.delay(1_000L)
                        if (!isAdded || !isPlayerActive.get() || currentSelectedLink != link) return@launch
                        val candidate = getNextLink()?.link?.takeUnless {
                            it == link || isSessionExcluded(it) ||
                                store.isBelowStrict1080p(ctx, it.first?.quality)
                        }
                        if (candidate != null) {
                            val resumePos = (player.getPosition() ?: lastRecordedPosition).takeIf { it > 0L }
                            showToast("Found 1080p source — switching", Toast.LENGTH_SHORT)
                            loadLink(candidate, sameEpisode = true, explicitStartPosition = resumePos, explicitAutoPlay = true)
                            return@launch
                        }
                        if (viewModel.state.loading !is Resource.Loading) return@launch
                    }
                }
            } else {
                showToast("Stream is ${width}×${height} (below 1080p) — no higher source found", Toast.LENGTH_SHORT)
            }
        }
    }

    private fun handleSustainedStall() {
        val ctx = context ?: return
        val active = currentSelectedLink ?: return
        val activeUrl = active.first?.url ?: return
        if (!isAdded || !isPlayerActive.get() || !::viewModel.isInitialized) return
        if (activeUrl in attemptedStallFailoverUrls) return
        val apiName = viewModel.currentApiName()
        val bucket = viewModel.currentContentBucket()
        val mode = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.getSmartMode(ctx)
        if (mode == com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.MANUAL) return
        if (reloadAfterCachedLinkFailed()) return

        recordStalledLink(active.first)
        viewModel.resumeBackgroundLinkLoading()
        com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.recordPlaybackFailure(
            context = ctx,
            apiName = apiName,
            link = active.first,
            httpCode = null,
            isTimeout = true,
            isByteRangeError = false,
            contentBucket = bucket,
        )
        val resumePos = (player.getPosition() ?: lastRecordedPosition).takeIf { it > 0L }

        // Instant 0ms failover to a pre-verified runner-up on a different CDN host/family when available.
        val instantRunnerUp = popVerifiedRunnerUp(ctx, apiName, exclude = active)
        if (instantRunnerUp != null) {
            showToast("Server slow — switching instantly", Toast.LENGTH_SHORT)
            loadLink(instantRunnerUp, sameEpisode = true, explicitStartPosition = resumePos, explicitAutoPlay = true)
            return
        }

        smartRaceJob?.cancel()
        smartRaceJob = lifecycleScope.launch {
            while (isAdded && isPlayerActive.get() && currentSelectedLink == active) {
                var candidates = viewModel.state.links.filter {
                    it != active &&
                        it !in viewModel.state.erroredLinks &&
                        !isSessionExcluded(it) &&
                        it.first?.url !in attemptedStallFailoverUrls
                }
                val stillLoading = viewModel.state.loading is Resource.Loading
                var usePatient = false
                if (candidates.isEmpty()) {
                    if (stillLoading) {
                        if (!notifiedStillSearching) {
                            notifiedStillSearching = true
                            showToast("Still searching for a fast stream…", Toast.LENGTH_SHORT)
                        }
                        viewModel.releasePriorityGate()
                        kotlinx.coroutines.delay(1_500L)
                        continue
                    }
                    val retryable = viewModel.state.links.filter {
                        it != active && it !in viewModel.state.erroredLinks && !isSessionExcluded(it)
                    }
                    if (retryable.isNotEmpty() && !attemptedPatientStallRetry) {
                        attemptedPatientStallRetry = true
                        attemptedStallFailoverUrls.clear()
                        attemptedStallFailoverUrls.add(activeUrl)
                        candidates = retryable
                        usePatient = true
                        showToast("Trying slower mirrors…", Toast.LENGTH_SHORT)
                    } else {
                        // Never exit the player — leave it running and let the user pick or retry.
                        showToast("No fast mirrors yet — keeping player open", Toast.LENGTH_LONG)
                        return@launch
                    }
                }
                val strict4k = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict4kEnabled(ctx)
                val race = com.lagradost.cloudstream3.ui.settings.sources.SourceRacer.raceBestLink(
                    context = ctx,
                    apiName = apiName,
                    candidates = candidates,
                    erroredLinks = viewModel.state.erroredLinks + active,
                    mode = if (strict4k) {
                        com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.BEST_QUALITY
                    } else {
                        com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.INSTANT
                    },
                    contentBucket = bucket,
                    stalledCdns = sessionStalledCdns.toSet(),
                    allowNon4kFallback = !strict4k,
                    patient = usePatient,
                    strict4k = strict4k,
                )
                verifiedRunnerUps.clear()
                verifiedRunnerUps.addAll(race.runnerUps)
                val winner = race.winner
                if (!isAdded || !isPlayerActive.get() || currentSelectedLink != active) return@launch
                if (winner != null) {
                    showToast("Stream stalled — switching server", Toast.LENGTH_SHORT)
                    loadLink(winner, sameEpisode = true, explicitStartPosition = resumePos, explicitAutoPlay = true)
                    return@launch
                } else if (viewModel.state.loading is Resource.Loading) {
                    if (!notifiedStillSearching) {
                        notifiedStillSearching = true
                        showToast("Still searching for a fast stream…", Toast.LENGTH_SHORT)
                    }
                    viewModel.releasePriorityGate()
                    kotlinx.coroutines.delay(1_500L)
                    continue
                } else {
                    val fallbackNext = getNextLink()?.link
                    if (fallbackNext != null && fallbackNext != active) {
                        showToast("Trying another mirror…", Toast.LENGTH_SHORT)
                        loadLink(fallbackNext, sameEpisode = true, explicitStartPosition = resumePos, explicitAutoPlay = true)
                    } else {
                        showToast("No fast mirrors yet — keeping player open", Toast.LENGTH_LONG)
                    }
                    return@launch
                }
            }
        }
    }

    override fun playerStatusChanged() {
        super.playerStatusChanged()
        context?.let { ctx ->
            val playing = player.getIsPlaying()
            if (isPlayerActive.get()) {
                com.lagradost.cloudstream3.services.PlayerKeepAliveService.startOrUpdate(
                    ctx,
                    getPlayerVideoTitle(),
                    playing,
                )
                if (playing) {
                    activity?.let { act ->
                        androidx.lifecycle.ViewModelProvider(act)[com.lagradost.cloudstream3.ui.home.HomeViewModel::class.java]
                            .refreshHomeCacheInBackground(delayMs = 6_000L)
                    }
                }
            }
            if (playing && playbackAttemptStartMs > 0L) {
                val activeLink = currentSelectedLink
                if (activeLink != null && activeLink !== recordedAttemptForLink) {
                    recordedAttemptForLink = activeLink
                    val elapsedMs = (System.currentTimeMillis() - playbackAttemptStartMs).coerceAtLeast(1L)
                    playbackAttemptStartMs = 0L
                    val apiName = viewModel.currentApiName()
                    com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.recordPlaybackSuccess(
                        ctx,
                        apiName,
                        activeLink.first,
                        elapsedMs,
                    )
                    com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.recordPlaybackSuccess(
                        context = ctx,
                        apiName = apiName,
                        link = activeLink.first,
                        startMs = elapsedMs,
                        contentBucket = viewModel.currentContentBucket(),
                    )
                    com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.recordShowWinner(
                        context = ctx,
                        showKey = viewModel.currentShowKey(),
                        link = activeLink.first,
                    )
                }
            }
        }
        if (player.getIsPlaying()) {
            viewModel.forceClearCache = false
        } else if (currentPlayerStatus == CSPlayerLoading.IsPaused) {
            if (autoSkipJob?.isActive == true) {
                declinedTimestamp = shownTimestamp
                cancelAutoSkipCountdown()
                // The countdown no longer hides the button, so schedule it
                scheduleHideSkipButton(4000L)
            }
        }
    }

    private fun noSubtitles(): Boolean {
        return setSubtitles(null, true)
    }

    private fun getPos(): Long {
        val durPos = getViewPos(viewModel.state.generatorState?.id) ?: return 0L
        if (durPos.duration == 0L) return 0L
        if (durPos.position * 100L / durPos.duration > 95L) {
            return 0L
        }
        return durPos.position
    }

    private var currentVerifyLink: Job? = null

    private fun loadExtractorJob(extractorLink: ExtractorLink?) {
        currentVerifyLink?.cancel()

        extractorLink?.let { link ->
            currentVerifyLink = ioSafe {
                if (link.extractorData != null) {
                    getApiFromNameNull(link.source)?.extractorVerifierJob(link.extractorData)
                }
            }
        }
    }

    // https://github.com/androidx/media/blob/main/libraries/ui/src/main/java/androidx/media3/ui/PlayerNotificationManager.java#L1517
    private fun createBroadcastIntent(
        action: String,
        context: Context,
        instanceId: Int
    ): PendingIntent {
        val intent: Intent = Intent(action).setPackage(context.packageName)
        intent.putExtra(EXTRA_INSTANCE_ID, instanceId)
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else PendingIntent.FLAG_UPDATE_CURRENT

        return PendingIntent.getBroadcast(context, instanceId, intent, pendingFlags)
    }

    private var cachedPlayerNotificationManager: PlayerNotificationManager? = null

    private fun getMediaNotification(context: Context): PlayerNotificationManager {
        val cache = cachedPlayerNotificationManager
        if (cache != null) return cache
        return PlayerNotificationManager.Builder(
            context,
            NOTIFICATION_ID,
            CHANNEL_ID.toString()
        )
            .setChannelNameResourceId(R.string.player_notification_channel_name)
            .setChannelDescriptionResourceId(R.string.player_notification_channel_description)
            .setMediaDescriptionAdapter(object : MediaDescriptionAdapter {
                override fun getCurrentContentTitle(player: Player): CharSequence {
                    return when (val meta = currentMeta) {
                        is ResultEpisode -> {
                            meta.headerName
                        }

                        is ExtractorUri -> {
                            meta.headerName ?: meta.name
                        }

                        else -> null
                    } ?: "Unknown"
                }

                override fun createCurrentContentIntent(player: Player): PendingIntent? {
                    // Open the app without creating a new task to resume playback seamlessly
                    return PendingIntentCompat.getActivity(
                        context,
                        0,
                        Intent(context, MainActivity::class.java),
                        0,
                        false
                    )
                }

                override fun getCurrentContentText(player: Player): CharSequence? {
                    return when (val meta = currentMeta) {
                        is ResultEpisode -> {
                            meta.name
                        }

                        is ExtractorUri -> {
                            if (meta.headerName == null) {
                                null
                            } else {
                                meta.name
                            }
                        }

                        else -> null
                    }
                }

                override fun getCurrentLargeIcon(
                    player: Player,
                    callback: PlayerNotificationManager.BitmapCallback
                ): Bitmap? {
                    ioSafe {
                        val url = when (val meta = currentMeta) {
                            is ResultEpisode -> {
                                meta.poster
                            }

                            else -> null
                        }
                        // if we have a poster url try with it first
                        if (url != null) {
                            val urlBitmap = context.getImageBitmapFromUrl(url)
                            if (urlBitmap != null) {
                                callback.onBitmap(urlBitmap)
                                return@ioSafe
                            }
                        }

                        // retry several times with a preview in case the preview generator is slow
                        repeat(10) {
                            val preview = this@GeneratorPlayer.player.getPreview(0.5f)
                            if (preview != null) {
                                callback.onBitmap(preview)
                                return@repeat
                            }
                            delay(1000L)
                        }
                    }

                    // return null as we want to use the callback
                    return null
                }
            }).setCustomActionReceiver(object : PlayerNotificationManager.CustomActionReceiver {
                // we have to use a custom action for stop if we want to exit the player instead of just stopping playback
                override fun createCustomActions(
                    context: Context,
                    instanceId: Int
                ): MutableMap<String, NotificationCompat.Action> {
                    return mutableMapOf(
                        STOP_ACTION to NotificationCompat.Action(
                            R.drawable.baseline_stop_24,
                            @SuppressLint("PrivateResource")
                            context.getString(androidx.media3.ui.R.string.exo_controls_stop_description),
                            createBroadcastIntent(STOP_ACTION, context, instanceId)
                        )
                    )
                }

                override fun getCustomActions(player: Player): MutableList<String> {
                    return mutableListOf(STOP_ACTION)
                }

                override fun onCustomAction(player: Player, action: String, intent: Intent) {
                    when (action) {
                        STOP_ACTION -> {
                            exitPlayer()
                        }
                    }
                }
            })
            .setPlayActionIconResourceId(R.drawable.ic_baseline_play_arrow_24)
            .setPauseActionIconResourceId(R.drawable.np_ic_pause)
            .setSmallIconResourceId(R.drawable.baseline_headphones_24)
            .setStopActionIconResourceId(R.drawable.baseline_stop_24)
            .setRewindActionIconResourceId(R.drawable.go_back_30)
            .setFastForwardActionIconResourceId(R.drawable.go_forward_30)
            .setNextActionIconResourceId(R.drawable.ic_baseline_skip_next_24)
            .setPreviousActionIconResourceId(R.drawable.baseline_skip_previous_24)
            .build().apply {
                setColorized(true) // Color
                setUseChronometer(true) // Seekbar

                // Don't show the prev episode button
                setUsePreviousAction(false)
                setUsePreviousActionInCompactView(false)

                // Don't show the next episode button
                setUseNextAction(false)
                setUseNextActionInCompactView(false)

                // Show the skip 30s in both modes
                setUseFastForwardAction(true)
                setUseFastForwardActionInCompactView(true)

                // Only show rewind in expanded
                setUseRewindAction(true)
                setUseFastForwardActionInCompactView(false)

                // Use custom stop action
                setUseStopAction(false)
            }
            .also { cachedPlayerNotificationManager = it }
    }

    override fun playerUpdated(player: Any?) {
        super.playerUpdated(player)

        // Cancel the notification when released
        if (player == null) {
            cachedPlayerNotificationManager?.setPlayer(null)
            cachedPlayerNotificationManager = null
            return
        }

        // setup the notification when starting the player
        if (player is ExoPlayer) {
            val ctx = context ?: return
            getMediaNotification(ctx).apply {
                setPlayer(player)
                mMediaSession?.platformToken?.let {
                    setMediaSessionToken(it)
                }
            }
        }
    }

    override fun onDownload(event: DownloadEvent) {
        super.onDownload(event)
        showDownloadProgress(event)
    }

    private fun showDownloadProgress(event: DownloadEvent) {
        activity?.runOnUiThread {
            playerBinding?.downloadedProgress?.apply {
                val indeterminate = event.totalBytes <= 0 || event.downloadedBytes <= 0
                isIndeterminate = indeterminate
                if (!indeterminate) {
                    max = (event.totalBytes / 1000).toInt()
                    progress = (event.downloadedBytes / 1000).toInt()
                }
            }
            playerBinding?.downloadedProgressText.setText(
                txt(
                    R.string.download_size_format,
                    android.text.format.Formatter.formatShortFileSize(
                        context,
                        event.downloadedBytes
                    ),
                    android.text.format.Formatter.formatShortFileSize(context, event.totalBytes)
                )
            )
            val downloadSpeed =
                android.text.format.Formatter.formatShortFileSize(context, event.downloadSpeed)
            playerBinding?.downloadedProgressSpeedText?.text =
                    // todo string fmt
                event.connections?.let { connections ->
                    "%s/s - %d Connections".format(downloadSpeed, connections)
                } ?: downloadSpeed

            // don't display when done
            playerBinding?.downloadedProgressSpeedText?.isGone =
                event.downloadedBytes != 0L && event.downloadedBytes - 1024 >= event.totalBytes
        }
    }

    private var pendingExpiredReloadPositionMs: Long? = null
    private var attemptedExpiredLinkRefresh: Boolean = false
    private var attemptedEarly401Refresh: Boolean = false
    private var pendingBackgroundRefresh: Boolean = false

    /** True from starting a cached link until it renders its first frame. */
    private var awaitingCachedPlayback: Boolean = false
    private var retriedAutoMimeForUrl: String? = null
    private val verifiedRunnerUps = mutableListOf<VideoLink>()
    private val sessionStalledCdns = mutableSetOf<String>()
    private var playTapElapsedMs: Long = 0L

    private fun loadLink(
        link: VideoLink?,
        sameEpisode: Boolean,
        explicitStartPosition: Long? = null,
        explicitAutoPlay: Boolean? = null,
    ) {
        if (link == null) return
        isPlayerActive.set(true)
        // manage UI
        binding?.playerLoadingOverlay?.isVisible = false
        binding?.overlayLoadingSkipButton?.isVisible = false
        val isTorrent =
            link.first?.type == ExtractorLinkType.MAGNET || link.first?.type == ExtractorLinkType.TORRENT

        playerBinding?.downloadHeader?.isVisible = false
        playerBinding?.downloadHeaderToggle?.isVisible = isTorrent
        if (!isLayout(PHONE)) {
            playerBinding?.downloadBothHeader?.isVisible = isTorrent
        }

        showDownloadProgress(DownloadEvent(0, 0, 0, null))

        // uiReset() // Removed due to UX

        currentSelectedLink = link
        if (::viewModel.isInitialized) {
            viewModel.activeSelectedLink = link
        }
        hideQualityUpgradePill(animate = false)
        qualityUpgradeCandidate = null
        cancelHedgedSwapTimer()
        com.lagradost.cloudstream3.ui.settings.sources.StreamPrefetcher.cancelAll()
        if (!sameEpisode) {
            resetSmartSubtitleSession()
        }
        (player as? CS3IPlayer)?.onSustainedStall = { handleSustainedStall() }
        (player as? CS3IPlayer)?.onNonEnglishOnlyStream = { handleNonEnglishOnlyStream() }
        (player as? CS3IPlayer)?.onSignificantSeek = { newPosMs ->
            handleSignificantSeekForDrift(newPosMs)
        }
        (player as? CS3IPlayer)?.speechEnergyProcessor?.onWindowReady = { windowStartMs, bins, isDriftCheck ->
            handleAudioSyncWindowReady(windowStartMs, bins, isDriftCheck)
        }
        (player as? CS3IPlayer)?.onFirstFrameRendered = {
            awaitingCachedPlayback = false
            cancelHedgedSwapTimer()
            playTapElapsedMs = 0L
            com.lagradost.cloudstream3.ui.settings.sources.StreamPrefetcher.cancelAll()
            if (::viewModel.isInitialized) {
                viewModel.pauseBackgroundLinkLoading()
            }
            onFirstFrameSmartSubtitleTick()
        }
        (player as? CS3IPlayer)?.onVideoResolutionDetected = { width, height ->
            handleDetectedVideoResolution(link, width, height)
        }
        //  setEpisodes(viewModel.getAllMeta() ?: emptyList())
        setPlayerDimen(null)
        setTitle()
        if (!sameEpisode)
            hasRequestedStamps = false

        loadExtractorJob(link.first)
        // load player
        context?.let { ctx ->
            val (url, uri) = link
            val subtitles = viewModel.state.subtitles
            val startPos = explicitStartPosition ?: if (sameEpisode) null else {
                val pendingPos = pendingExpiredReloadPositionMs
                if (pendingPos != null && pendingPos > 0L) {
                    pendingExpiredReloadPositionMs = null
                    pendingPos
                } else if (isNextEpisode) 0L else getPos()
            }
            player.loadPlayer(
                ctx,
                sameEpisode,
                url,
                uri,
                startPosition = startPos,
                subtitles,
                (if (sameEpisode) currentSelectedSubtitles else null) ?: getAutoSelectSubtitle(
                    subtitles, settings = true, downloads = true
                ),
                preview = true,
                autoPlay = explicitAutoPlay,
            )
            // Option A: walk all eligible backup mirrors in sets of 2 (1080p+ in Auto, 2160p first
            // in Best), stopping once 1 backup is warmed, and swap at ~1.8s if Stream #1 still has no frame.
            if (!isTorrent && url != null && ::viewModel.isInitialized && (explicitAutoPlay != false)) {
                val mode = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.getSmartMode(ctx)
                val strict4k = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict4kEnabled(ctx)
                val audioMode = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.getAudioLanguageMode(ctx)
                val apiName = viewModel.currentApiName()
                val bucket = viewModel.currentContentBucket()
                val backups = com.lagradost.cloudstream3.ui.settings.sources.StreamPrefetcher.selectBackupCandidates(
                    context = ctx,
                    apiName = apiName,
                    activeLink = link,
                    candidates = viewModel.state.links,
                    erroredLinks = viewModel.state.erroredLinks,
                    stalledCdns = sessionStalledCdns,
                    mode = mode,
                    audioMode = audioMode,
                    contentBucket = bucket,
                    allow1080pFallback = !strict4k && isPastFastBudget(),
                    strict4k = strict4k,
                )
                if (backups.isNotEmpty()) {
                    com.lagradost.cloudstream3.ui.settings.sources.StreamPrefetcher.startPrefetch(
                        context = ctx,
                        apiName = apiName,
                        activeLink = link,
                        backups = backups,
                        sharedCache = CS3IPlayer.getSharedCache(),
                        mode = mode,
                        onBackupWarmed = { /* Checked by hedgedSwapRunnable at 1.8s or on stall */ },
                    )
                }
                if (backups.isNotEmpty() || verifiedRunnerUps.isNotEmpty()) {
                    scheduleHedgedSwapTimer(link, startPos)
                }
            }
            val ep = viewModel.state.generatorState?.meta as? ResultEpisode
            if (ep != null && url != null) {
                val allLinks = viewModel.state.links.mapNotNull { it.first }
                VideoLinksDiskCache.save(
                    context = ctx,
                    apiName = ep.apiName,
                    episodeId = ep.id,
                    links = allLinks,
                    subtitles = subtitles,
                    lastPlayed = url,
                    parentId = ep.parentId,
                )
            }
            com.lagradost.cloudstream3.services.PlayerKeepAliveService.startOrUpdate(
                ctx,
                getPlayerVideoTitle(),
                explicitAutoPlay ?: true,
            )
            persistSession(sync = false)
        }

        if (!sameEpisode) {
            player.addTimeStamps(emptyList()) // clear stamps
            resetSkipButton()
            // Resets subtitle delay, as we watch some other content
            player.setSubtitleOffset(0)
        }
    }

    data class TempMetaData(
        var episode: Int? = null,
        var season: Int? = null,
        var name: String? = null,
        var imdbId: String? = null,
    )

    private fun getMetaData(): TempMetaData {
        val meta = TempMetaData()

        when (val newMeta = currentMeta) {
            is ResultEpisode -> {
                if (!newMeta.tvType.isMovieType()) {
                    meta.episode = newMeta.episode
                    meta.season = newMeta.season
                }
                meta.name = newMeta.headerName
            }

            is ExtractorUri -> {
                if (newMeta.tvType?.isMovieType() == false) {
                    meta.episode = newMeta.episode
                    meta.season = newMeta.season
                }
                meta.name = newMeta.headerName
            }
        }
        return meta
    }

    fun getName(entry: AbstractSubtitleEntities.SubtitleEntity, withLanguage: Boolean): String {
        if (entry.lang.isBlank() || !withLanguage) {
            return entry.name
        }
        val language = fromTagToLanguageName(entry.lang.trim()) ?: entry.lang
        return "$language ${entry.name}"
    }

    override fun openOnlineSubPicker(
        context: Context, loadResponse: LoadResponse?, dismissCallback: (() -> Unit)
    ) {
        onPlayerInteraction()
        val providers = subsProviders.toList()
        val isSingleProvider = subsProviders.size == 1

        val dialog = BottomSheetDialog(context)
        val binding =
            DialogOnlineSubtitlesBinding.inflate(LayoutInflater.from(context), null, false)
        dialog.setContentView(binding.root)

        var currentSubtitles: List<AbstractSubtitleEntities.SubtitleEntity> = emptyList()
        var currentSubtitle: AbstractSubtitleEntities.SubtitleEntity? = null

        val layout = R.layout.sort_bottom_single_choice_double_text
        val arrayAdapter =
            object : ArrayAdapter<AbstractSubtitleEntities.SubtitleEntity>(dialog.context, layout) {
                fun setHearingImpairedIcon(
                    imageViewEnd: ImageView?, position: Int
                ) {
                    if (imageViewEnd == null) return
                    val isHearingImpaired =
                        currentSubtitles.getOrNull(position)?.isHearingImpaired ?: false

                    val drawableEnd = if (isHearingImpaired) {
                        ContextCompat.getDrawable(
                            context, R.drawable.ic_baseline_hearing_24
                        )?.apply {
                            setTint(
                                ContextCompat.getColor(
                                    context, R.color.textColor
                                )
                            )
                        }
                    } else null

                    imageViewEnd.setImageDrawable(drawableEnd)
                }

                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = convertView ?: LayoutInflater.from(context).inflate(layout, null)

                    val item = getItem(position)

                    val mainTextView = view.findViewById<TextView>(R.id.main_text)
                    val secondaryTextView = view.findViewById<TextView>(R.id.secondary_text)
                    val drawableEnd = view.findViewById<ImageView>(R.id.drawable_end)

                    mainTextView?.text = item?.let { getName(it, false) }

                    val language =
                        item?.let { fromTagToLanguageName(it.lang) ?: it.lang } ?: ""
                    val providerSuffix =
                        if (isSingleProvider || item == null) "" else " · ${item.source}"
                    @SuppressLint("SetTextI18n")
                    secondaryTextView?.text = language + providerSuffix

                    setHearingImpairedIcon(drawableEnd, position)
                    return view
                }
            }

        dialog.show()
        dialog.expandTall()
        dialog.behavior.isDraggable = true
        binding.cancelBtt.setOnClickListener {
            dialog.dismissSafe()
        }

        binding.subtitleAdapter.choiceMode = AbsListView.CHOICE_MODE_SINGLE
        binding.subtitleAdapter.adapter = arrayAdapter

        binding.subtitleAdapter.setOnItemClickListener { _, _, position, _ ->
            currentSubtitle = currentSubtitles.getOrNull(position) ?: return@setOnItemClickListener
        }

        var currentLanguageTagIETF: String = getAutoSelectLanguageTagIETF()


        fun setSubtitlesList(list: List<AbstractSubtitleEntities.SubtitleEntity>) {
            currentSubtitles = list
            arrayAdapter.clear()
            arrayAdapter.addAll(currentSubtitles)
        }

        val currentTempMeta = getMetaData()

        binding.searchLoadingBar.setIndicatorColor(context.colorFromAttribute(R.attr.colorPrimary))

        observeNullable(viewModel.currentSubtitleYear) {
            // When year is changed search again
            binding.subtitlesSearch.setQuery(binding.subtitlesSearch.query, true)
            binding.yearBtt.text = it?.toString() ?: txt(R.string.none).asString(context)
        }

        binding.yearBtt.setOnClickListener {
            val none = txt(R.string.none).asString(context)
            val currentYear = Calendar.getInstance().get(Calendar.YEAR)
            val earliestYear = 1900

            val years = (currentYear downTo earliestYear).toList()
            val options = listOf(none) + years.map {
                it.toString()
            }

            val selectedIndex = viewModel.currentSubtitleYear.value
                ?.let {
                    // + 1 since none also takes a space
                    years.indexOf(it) + 1
                }
                ?.takeIf { it >= 0 } ?: 0

            activity?.showDialog(
                options,
                selectedIndex,
                txt(R.string.year).asString(context),
                true, {
                }, { index ->
                    viewModel.setSubtitleYear(years.getOrNull(index - 1))
                }
            )
        }

        binding.subtitlesSearch.setOnQueryTextListener(object :
            androidx.appcompat.widget.SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                binding.searchLoadingBar.isVisible = true
                ioSafe {
                    val search =
                        SubtitleSearch(
                            query = query ?: return@ioSafe,
                            imdbId = loadResponse?.getImdbId(),
                            tmdbId = loadResponse?.getTMDbId()?.toIntOrNull(),
                            malId = loadResponse?.getMalId()?.toIntOrNull(),
                            aniListId = loadResponse?.getAniListId()?.toIntOrNull(),
                            epNumber = currentTempMeta.episode,
                            seasonNumber = currentTempMeta.season,
                            lang = currentLanguageTagIETF.ifBlank { null },
                            year = viewModel.currentSubtitleYear.value
                        )

                    // TODO Make ui a lot better, like search with tabs
                    val results = providers.amap {
                        when (val response = Resource.fromResult(it.search(search))) {
                            is Resource.Success -> {
                                response.value
                            }

                            is Resource.Loading -> {
                                emptyList()
                            }

                            is Resource.Failure -> {
                                showToast(response.errorString)
                                emptyList()
                            }
                        }
                    }
                    val max = results.maxOfOrNull { it.size }
                    if (max == null) {
                        activity?.runOnUiThread {
                            binding.searchLoadingBar.isVisible = false
                        }
                        return@ioSafe
                    }

                    // very ugly
                    val items = ArrayList<AbstractSubtitleEntities.SubtitleEntity>()
                    val arrays = results.size
                    for (index in 0 until max) {
                        for (i in 0 until arrays) {
                            items.add(results[i].getOrNull(index) ?: continue)
                        }
                    }

                    // ugly ik
                    activity?.runOnUiThread {
                        setSubtitlesList(items)
                        binding.searchLoadingBar.isVisible = false
                    }
                }

                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                return true
            }
        })

        binding.searchFilter.setOnClickListener { view ->
            val languagesTagName =
                languages
                    .map { Pair(it.IETF_tag, it.nameNextToFlagEmoji()) }
                    .sortedBy {
                        it.second.substringAfter("\u00a0").lowercase()
                    } // name ignoring flag emoji
            val (langTagsIETF, langNames) = languagesTagName.unzip()

            activity?.showDialog(
                langNames,
                langTagsIETF.indexOf(currentLanguageTagIETF),
                view?.context?.getString(R.string.subs_subtitle_languages)
                    ?: return@setOnClickListener,
                true,
                { }) { index ->
                currentLanguageTagIETF = langTagsIETF[index]
                binding.subtitlesSearch.setQuery(binding.subtitlesSearch.query, true)
            }
        }

        binding.applyBtt.setOnClickListener {
            val currentSubtitle = currentSubtitle
            if (currentSubtitle == null) {
                dialog.dismissSafe()
                return@setOnClickListener
            }

            val api = providers.firstOrNull { it.idPrefix == currentSubtitle.idPrefix }
            if (api == null) {
                dialog.dismissSafe()
                return@setOnClickListener
            }

            binding.applyBtt.showProgress()
            ioSafe {
                val apiResource =
                    Resource.fromResult(api.resource(currentSubtitle))
                binding.applyBtt.hideProgress()
                when (apiResource) {
                    is Resource.Success -> {
                        val subtitles = apiResource.value.getSubtitles().map { resource ->
                            SubtitleData(
                                originalName = resource.name ?: getName(
                                    currentSubtitle,
                                    true
                                ),
                                nameSuffix = "",
                                url = resource.url,
                                origin = resource.origin,
                                mimeType = resource.url.toSubtitleMimeType(),
                                headers = currentSubtitle.headers,
                                languageCode = currentSubtitle.lang
                            )
                        }
                        if (subtitles.isEmpty()) {
                            showToast(R.string.no_subtitles)
                            return@ioSafe
                        }
                        dialog.dismissSafe()
                        runOnMainThread {
                            addAndSelectSubtitles(*subtitles.toTypedArray())
                        }
                    }

                    is Resource.Failure -> {
                        showToast(apiResource.errorString)
                    }

                    is Resource.Loading -> {
                        // not possible
                    }
                }
            }
        }

        dialog.setOnDismissListener {
            dismissCallback.invoke()
        }

        dialog.show()
        binding.subtitlesSearch.setQuery(currentTempMeta.name, true)
        //TODO: Set year text from currently loaded movie on Player
        //dialog.subtitles_search_year?.setText(currentTempMeta.year)
    }

    private fun openSubPicker() {
        subsPathPicker.launchSafe(
            arrayOf(
                "text/plain",
                "text/str",
                "application/octet-stream",
                MimeTypes.TEXT_UNKNOWN,
                MimeTypes.TEXT_VTT,
                MimeTypes.TEXT_SSA,
                MimeTypes.APPLICATION_TTML,
                MimeTypes.APPLICATION_MP4VTT,
                MimeTypes.APPLICATION_SUBRIP,
            )
        )
    }

    @MainThread
    private fun addAndSelectSubtitles(
        vararg subtitleData: SubtitleData
    ) {
        if (subtitleData.isEmpty()) return
        val ctx = context ?: return
        val selectedSubtitle = subtitleData.first()
        viewModel.addSubtitles(subtitleData.toSet())

        // this is used instead of observe(viewModel._currentSubs), because observe is too slow
        player.setActiveSubtitles(viewModel.state.subtitles)

        // Save current time as to not reset player to 00:00
        player.saveData()
        player.reloadPlayer(ctx)

        setSubtitles(selectedSubtitle, false)

        selectSourceDialog?.dismissSafe()
        selectSourceDialog = null

        showToast(
            String.format(ctx.getString(R.string.player_loaded_subtitles), selectedSubtitle.name),
            Toast.LENGTH_LONG
        )
    }

    // Open file picker
    private val subsPathPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            safe {
                // It lies, it can be null if file manager quits.
                if (uri == null) return@safe
                val ctx = context ?: CloudStreamApp.context ?: return@safe
                // RW perms for the path
                ctx.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )

                val file = SafeFile.fromUri(ctx, uri)
                val fileName = file?.name()
                println("Loaded subtitle file. Selected URI path: $uri - Name: $fileName")
                // DO NOT REMOVE THE FILE EXTENSION FROM NAME, IT'S NEEDED FOR MIME TYPES
                val name = fileName ?: uri.toString()

                val subtitleData = SubtitleData(
                    name,
                    "",
                    uri.toString(),
                    SubtitleOrigin.DOWNLOADED_FILE,
                    name.toSubtitleMimeType(),
                    emptyMap(),
                    null
                )

                addAndSelectSubtitles(subtitleData)
            }
        }

    /** Will toast both when an error is found and when a subtitle is selected,
     * so only use from a user click and not a background process */
    private fun addFirstSub(query: SubtitleSearch) =
        viewModel.viewModelScope.launch {
            // async should not have a race condition if they are on the same group
            var hasSelectASubtitle = false

            // first come first served with these subtitles
            // we might want to change it to prefer different sources when used multiple times,
            // however caching might make this random after the first click too
            subsProviders.toList().amap { provider ->
                val success = when (val result = Resource.fromResult(
                    provider.search(
                        query = query
                    )
                )) {
                    is Resource.Failure -> {
                        // scope might cancel, so we do an extra check
                        if (this.isActive) {
                            showToast("${provider.idPrefix}${result.errorString}")
                        }
                        return@amap
                    }

                    is Resource.Loading -> {
                        // unreachable
                        return@amap
                    }

                    is Resource.Success -> {
                        result.value
                    }
                }

                // try to add every subtitle until we have added a new subtitle file
                for (subtitleEntry in success) {
                    if (hasSelectASubtitle || !this.isActive) {
                        break
                    }

                    val subtitleResources = provider.resource(subtitleEntry).getOrNull() ?: continue

                    val subtitles = subtitleResources.getSubtitles().map { resource ->
                        SubtitleData(
                            originalName = resource.name ?: getName(subtitleEntry, true),
                            nameSuffix = "",
                            url = resource.url,
                            origin = resource.origin,
                            mimeType = resource.url.toSubtitleMimeType(),
                            headers = subtitleEntry.headers,
                            languageCode = subtitleEntry.lang,
                        )
                    }

                    // checks for both a race condition and if any of the subs generated is new
                    if (this.isActive && !viewModel.state.subtitles.containsAll(subtitles) && !hasSelectASubtitle) {
                        hasSelectASubtitle = true
                        runOnMainThread {
                            addAndSelectSubtitles(*subtitles.toTypedArray())
                        }
                        break
                    }
                }
            }
            // maybe better error here?
            if (!hasSelectASubtitle && this.isActive) {
                showToast(R.string.no_subtitles)
            }
        }


    override fun showMirrorsDialogue() {
        onPlayerInteraction()
        try {
            currentSelectedSubtitles = player.getCurrentPreferredSubtitle()
            //println("CURRENT SELECTED :$currentSelectedSubtitles of $currentSubs")
            context?.let { ctx ->
                val isPlaying = player.getIsPlaying()
                player.handleEvent(CSPlayerEvent.Pause, PlayerEventSource.UI)
                val currentSubtitles = sortSubs(viewModel.state.subtitles)

                val sourceDialog = BottomSheetDialog(ctx)
                val binding =
                    PlayerSelectSourceAndSubsBinding.inflate(LayoutInflater.from(ctx), null, false)
                sourceDialog.setContentView(binding.root)

                selectSourceDialog = sourceDialog

                sourceDialog.show()
                sourceDialog.expandTall()
                sourceDialog.behavior.isDraggable = true
                val providerList = binding.sortProviders
                val subtitleList = binding.sortSubtitles
                val subtitleOptionList = binding.sortSubtitlesOptions

                @SuppressLint("ClickableViewAccessibility")
                fun attachNestedListScrollFix(listView: android.widget.ListView) {
                    var startY = 0f
                    listView.setOnTouchListener { v, event ->
                        when (event.actionMasked) {
                            android.view.MotionEvent.ACTION_DOWN -> {
                                startY = event.y
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                            android.view.MotionEvent.ACTION_MOVE -> {
                                val draggingDown = event.y > startY
                                val atTop = !listView.canScrollVertically(-1)
                                // Only allow parent BottomSheet to intercept when pulling down from the very top.
                                v.parent?.requestDisallowInterceptTouchEvent(!(draggingDown && atTop))
                            }
                            android.view.MotionEvent.ACTION_UP,
                            android.view.MotionEvent.ACTION_CANCEL -> {
                                v.parent?.requestDisallowInterceptTouchEvent(false)
                            }
                        }
                        false
                    }
                }
                attachNestedListScrollFix(providerList)
                attachNestedListScrollFix(subtitleList)
                attachNestedListScrollFix(subtitleOptionList)

                val subtitleFooterActions = mutableListOf<() -> Unit>()

                val loadFromFileFooter: TextView =
                    layoutInflater.inflate(R.layout.sort_bottom_footer_add_choice, null) as TextView

                loadFromFileFooter.text = ctx.getString(R.string.player_load_subtitles)
                loadFromFileFooter.isClickable = false
                loadFromFileFooter.isFocusable = false
                subtitleFooterActions.add {
                    openSubPicker()
                }
                subtitleList.addFooterView(loadFromFileFooter, null, true)

                var shouldDismiss = true

                binding.subtitleSettingsBtt.setOnClickListener {
                    safe {
                        val subtitlesFragment = SubtitlesFragmentDialog2()
                        subtitlesFragment.systemBarsAddPadding = true
                        subtitlesFragment.show(this.parentFragmentManager, "SubtitleSettings")
                    }
                }

                fun dismiss() {
                    if (isPlaying) {
                        player.handleEvent(CSPlayerEvent.Play)
                    }
                    if (isResumed && !isRemoving) {
                        activity?.hideSystemUI()
                    }
                }

                if (subsProvidersIsActive) {
                    val currentLoadResponse = viewModel.state.generatorState?.response

                    val loadFromOpenSubsFooter: TextView = layoutInflater.inflate(
                        R.layout.sort_bottom_footer_add_choice, null
                    ) as TextView

                    loadFromOpenSubsFooter.text =
                        ctx.getString(R.string.player_load_subtitles_online)
                    loadFromOpenSubsFooter.isClickable = false
                    loadFromOpenSubsFooter.isFocusable = false
                    subtitleFooterActions.add {
                        shouldDismiss = false
                        sourceDialog.dismissSafe(activity)
                        selectSourceDialog = null
                        openOnlineSubPicker(ctx, currentLoadResponse) {
                            dismiss()
                        }
                    }
                    subtitleList.addFooterView(loadFromOpenSubsFooter, null, true)

                    // subs from 1 button here
                    val metadata = getMetaData()
                    val queryName = metadata.name ?: currentLoadResponse?.name
                    if (queryName != null) {
                        val currentLanguageTagIETF: String = getAutoSelectLanguageTagIETF()
                        val loadFromFirstSubsFooter: TextView = layoutInflater.inflate(
                            R.layout.sort_bottom_footer_add_choice, null
                        ) as TextView

                        loadFromFirstSubsFooter.text =
                            ctx.getString(R.string.player_load_one_subtitle_online)
                        loadFromFirstSubsFooter.isClickable = false
                        loadFromFirstSubsFooter.isFocusable = false
                        subtitleFooterActions.add {
                            sourceDialog.dismissSafe(activity)
                            selectSourceDialog = null
                            showToast(R.string.loading)
                            addFirstSub(
                                SubtitleSearch(
                                    query = queryName,
                                    imdbId = currentLoadResponse?.getImdbId(),
                                    tmdbId = currentLoadResponse?.getTMDbId()?.toIntOrNull(),
                                    malId = currentLoadResponse?.getMalId()?.toIntOrNull(),
                                    aniListId = currentLoadResponse?.getAniListId()?.toIntOrNull(),
                                    epNumber = metadata.episode,
                                    seasonNumber = metadata.season,
                                    lang = currentLanguageTagIETF.ifBlank { null },
                                    year = viewModel.currentSubtitleYear.value
                                )
                            )
                        }
                        subtitleList.addFooterView(loadFromFirstSubsFooter, null, true)
                    }
                }

                var sourceIndex = 0
                var startSource = 0
                // Filtered and sorted links
                var currentHiddenFooter: View? = null
                var filteredLinks: List<DisplayLink> = emptyList()

                fun isSameVideoLink(a: VideoLink?, b: VideoLink?): Boolean {
                    if (a === b) return true
                    if (a == null || b == null) return false
                    val aLink = a.first
                    val bLink = b.first
                    if (aLink != null && bLink != null) {
                        return aLink.url == bLink.url &&
                            aLink.source == bLink.source &&
                            aLink.name == bLink.name
                    }
                    val aUri = a.second
                    val bUri = b.second
                    return aUri != null && bUri != null && aUri.uri == bUri.uri
                }

                fun refreshLinks() {
                    val currentLinkUsed = currentSelectedLink
                    // Always display current linkFooter
                    val sortedLinks = viewModel.state.sortLinks(viewModel.currentApiName())

                    val matched = sortedLinks.filter {
                        it.shouldUseLink || isSameVideoLink(it.link, currentLinkUsed)
                    }
                    filteredLinks = if (
                        currentLinkUsed != null &&
                        matched.none { isSameVideoLink(it.link, currentLinkUsed) }
                    ) {
                        listOf(DisplayLink(currentLinkUsed, shouldUseLink = true, priority = 0)) + matched
                    } else {
                        matched
                    }

                    if (filteredLinks.isEmpty()) {
                        sourceDialog.findViewById<LinearLayout>(R.id.sort_sources_holder)?.isGone =
                            true
                    } else {
                        startSource = filteredLinks.indexOfFirst {
                            isSameVideoLink(it.link, currentLinkUsed)
                        }.coerceAtLeast(0)
                        sourceIndex = startSource

                        val sourcesArrayAdapter =
                            ArrayAdapter<String>(ctx, R.layout.sort_bottom_single_choice)

                        sourcesArrayAdapter.addAll(filteredLinks.map { displayLink ->
                            val (link, uri) = displayLink.link
                            val name = link?.name ?: uri?.name ?: "NULL"
                            "$name ${Qualities.getStringByInt(link?.quality)}"
                        })

                        providerList.choiceMode = AbsListView.CHOICE_MODE_SINGLE
                        providerList.adapter = sourcesArrayAdapter
                        providerList.setSelection(sourceIndex)
                        providerList.setItemChecked(sourceIndex, true)

                        providerList.setOnItemClickListener { _, _, which, _ ->
                            sourceIndex = which
                            providerList.setItemChecked(which, true)
                        }

                        providerList.setOnItemLongClickListener { _, _, position, _ ->
                            filteredLinks.getOrNull(position)?.link?.first?.url?.let {
                                clipboardHelper(
                                    txt(R.string.video_source),
                                    it
                                )
                            }
                            true
                        }

                        val hiddenLinks = sortedLinks.size - filteredLinks.size
                        providerList.removeFooterView(currentHiddenFooter)

                        if (hiddenLinks > 0) {
                            val hiddenLinksFooter: TextView = layoutInflater.inflate(
                                R.layout.sort_bottom_footer_add_choice, null
                            ) as TextView

                            providerList.addFooterView(hiddenLinksFooter, null, false)
                            currentHiddenFooter = hiddenLinksFooter

                            val hiddenLinksText =
                                ctx.resources.getQuantityString(R.plurals.links_hidden, hiddenLinks)
                                    .format(hiddenLinks)
                            hiddenLinksFooter.text = hiddenLinksText
                            hiddenLinksFooter.setCompoundDrawables(null, null, null, null)
                            hiddenLinksFooter.setTypeface(null, Typeface.ITALIC)
                        }
                    }
                }

                refreshLinks()

                sourceDialog.setOnDismissListener {
                    if (shouldDismiss) dismiss()
                    selectSourceDialog = null
                }


                val subsArrayAdapter =
                    ArrayAdapter<Spanned>(ctx, R.layout.sort_bottom_single_choice)
                subsArrayAdapter.add(ctx.getString(R.string.no_subtitles).html())

                val subtitlesGrouped =
                    currentSubtitles.groupBy { it.originalName }.map { (key, value) ->
                        key to value.sortedBy { it.nameSuffix.toIntOrNull() ?: 0 }
                    }.toMap()
                val subtitlesGroupedList = subtitlesGrouped.entries.toList()

                val subtitles = subtitlesGrouped.map { it.key.html() }

                val subtitleGroupIndexStart =
                    subtitlesGrouped.keys.indexOf(currentSelectedSubtitles?.originalName) + 1
                var subtitleGroupIndex = subtitleGroupIndexStart

                val subtitleOptionIndexStart =
                    subtitlesGrouped[currentSelectedSubtitles?.originalName]?.indexOfFirst { it.nameSuffix == currentSelectedSubtitles?.nameSuffix }
                        ?: 0
                var subtitleOptionIndex = subtitleOptionIndexStart

                subsArrayAdapter.addAll(subtitles)

                subtitleList.adapter = subsArrayAdapter
                subtitleList.choiceMode = AbsListView.CHOICE_MODE_SINGLE

                subtitleList.setSelection(subtitleGroupIndex)
                subtitleList.setItemChecked(subtitleGroupIndex, true)

                val subsOptionsArrayAdapter =
                    ArrayAdapter<Spanned>(ctx, R.layout.sort_bottom_single_choice)

                subtitleOptionList.adapter = subsOptionsArrayAdapter
                subtitleOptionList.choiceMode = AbsListView.CHOICE_MODE_SINGLE

                fun updateSubtitleOptionList() {
                    subsOptionsArrayAdapter.clear()

                    val subtitleOptions =
                        subtitlesGroupedList
                            .getOrNull(subtitleGroupIndex - 1)?.value?.map { subtitle ->
                                val nameSuffix = subtitle.nameSuffix.html()
                                nameSuffix.ifBlank {
                                    when (subtitle.origin) {
                                        SubtitleOrigin.URL -> txt(R.string.subtitles_from_online)
                                        SubtitleOrigin.DOWNLOADED_FILE -> txt(R.string.downloaded)
                                        SubtitleOrigin.EMBEDDED_IN_VIDEO -> txt(R.string.subtitles_from_embedded)
                                    }.asString(ctx).toSpanned()
                                }
                            }
                            ?: emptyList()

                    // Show nothing if there is nothing to select
                    val shouldHide = subtitleOptions.size < 2
                    subtitleOptionList.isGone = shouldHide // Make it easier to click
                    if (shouldHide) return

                    subsOptionsArrayAdapter.addAll(subtitleOptions)

                    subtitleOptionList.setSelection(subtitleOptionIndex)
                    subtitleOptionList.setItemChecked(subtitleOptionIndex, true)
                }

                updateSubtitleOptionList()

                subtitleList.setOnItemClickListener { _, _, which, _ ->
                    if (which > subtitlesGrouped.size) {
                        val footerIndex = which - (subtitlesGrouped.size + 1)
                        subtitleFooterActions.getOrNull(footerIndex)?.invoke()
                    } else {
                        if (subtitleGroupIndex != which) {
                            subtitleGroupIndex = which
                            subtitleOptionIndex =
                                if (subtitleGroupIndex == subtitleGroupIndexStart) {
                                    subtitleOptionIndexStart
                                } else {
                                    0
                                }
                        }
                        subtitleList.setItemChecked(which, true)
                        updateSubtitleOptionList()
                    }
                }

                subtitleOptionList.setOnItemClickListener { _, _, which, _ ->
                    if (which >= (subtitlesGroupedList.getOrNull(subtitleGroupIndex - 1)?.value?.size
                            ?: -1)
                    ) {
                        val child = subtitleOptionList.adapter.getView(which, null, subtitleList)
                        child?.performClick()
                    } else {
                        subtitleOptionIndex = which
                        subtitleOptionList.setItemChecked(which, true)
                    }
                }

                binding.cancelBtt.setOnClickListener {
                    sourceDialog.dismissSafe(activity)
                    this.selectSourceDialog = null
                }

                binding.subtitlesEncodingFormat.apply {
                    val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)

                    val prefNames = ctx.resources.getStringArray(R.array.subtitles_encoding_list)
                    val prefValues = ctx.resources.getStringArray(R.array.subtitles_encoding_values)

                    val value = settingsManager.getString(
                        ctx.getString(R.string.subtitles_encoding_key), null
                    )
                    val index = prefValues.indexOf(value)
                    text = prefNames[if (index == -1) 0 else index]
                }

                binding.subtitlesEncodingFormat.setOnClickListener {
                    val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)

                    val prefNames = ctx.resources.getStringArray(R.array.subtitles_encoding_list)
                    val prefValues = ctx.resources.getStringArray(R.array.subtitles_encoding_values)

                    val currentPrefMedia = settingsManager.getString(
                        ctx.getString(R.string.subtitles_encoding_key), null
                    )

                    shouldDismiss = false
                    sourceDialog.dismissSafe(activity)
                    selectSourceDialog = null

                    val index = prefValues.indexOf(currentPrefMedia)
                    activity?.showDialog(
                        prefNames.toList(),
                        if (index == -1) 0 else index,
                        ctx.getString(R.string.subtitles_encoding),
                        true,
                        {}) {
                        settingsManager.edit {
                            putString(
                                ctx.getString(R.string.subtitles_encoding_key), prefValues[it]
                            )
                        }
                        updateForcedEncoding(ctx)
                        dismiss()
                        player.seekTime(-1) // to update subtitles, a dirty trick
                    }
                }

                binding.applyBtt.setOnClickListener {
                    var init = sourceIndex != startSource
                    if (subtitleGroupIndex != subtitleGroupIndexStart || subtitleOptionIndex != subtitleOptionIndexStart) {
                        init = init or if (subtitleGroupIndex <= 0) {
                            noSubtitles()
                        } else {
                            subtitlesGroupedList.getOrNull(subtitleGroupIndex - 1)?.value?.getOrNull(
                                subtitleOptionIndex
                            )?.let {
                                setSubtitles(it, true)
                            } ?: false
                        }
                    }
                    if (init) {
                        filteredLinks.getOrNull(sourceIndex)?.let {
                            loadLink(it.link, true)
                        }
                    }
                    sourceDialog.dismissSafe(activity)
                    selectSourceDialog = null
                }
            }
        } catch (e: Exception) {
            logError(e)
        }
    }

    override fun showTracksDialogue() {
        onPlayerInteraction()
        try {
            //println("CURRENT SELECTED :$currentSelectedSubtitles of $currentSubs")
            context?.let { ctx ->
                val tracks = player.getVideoTracks()

                val isPlaying = player.getIsPlaying()
                player.handleEvent(CSPlayerEvent.Pause)

                val currentVideoTracks = tracks.allVideoTracks.sortedBy {
                    it.height?.times(-1)
                }
                val currentAudioTracks = tracks.allAudioTracks
                val binding: PlayerSelectTracksBinding =
                    PlayerSelectTracksBinding.inflate(LayoutInflater.from(ctx), null, false)
                val trackDialog = BottomSheetDialog(ctx)
                this.selectTrackDialog = trackDialog
                trackDialog.setContentView(binding.root)
                trackDialog.show()
                trackDialog.expandTall()
                trackDialog.behavior.isDraggable = true

                // selectTracksDialog = tracksDialog

                val videosList = binding.videoTracksList
                val audioList = binding.autoTracksList

                binding.videoTracksHolder.isVisible = currentVideoTracks.size > 1
                binding.audioTracksHolder.isVisible = currentAudioTracks.size > 1

                fun dismiss() {
                    if (isPlaying) {
                        player.handleEvent(CSPlayerEvent.Play)
                    }
                    if (isResumed && !isRemoving) {
                        activity?.hideSystemUI()
                    }
                }

                val videosArrayAdapter =
                    ArrayAdapter<String>(ctx, R.layout.sort_bottom_single_choice)

                videosArrayAdapter.addAll(currentVideoTracks.mapIndexed { index, format ->
                    format.label
                        ?: (if (format.height == NO_VALUE || format.width == NO_VALUE) index else "${format.width}x${format.height}").toString()
                })

                videosList.choiceMode = AbsListView.CHOICE_MODE_SINGLE
                videosList.adapter = videosArrayAdapter

                // Sometimes the data is not the same because some data gets resolved at different stages i think
                var videoIndex = currentVideoTracks.indexOf(tracks.currentVideoTrack).takeIf {
                    it != -1
                } ?: currentVideoTracks.indexOfFirst {
                    tracks.currentVideoTrack?.id == it.id
                }

                videosList.setSelection(videoIndex)
                videosList.setItemChecked(videoIndex, true)

                videosList.setOnItemClickListener { _, _, which, _ ->
                    videoIndex = which
                    videosList.setItemChecked(which, true)
                }

                trackDialog.setOnDismissListener {
                    dismiss()
                    // selectTracksDialog = null
                }

                val audioIndexPlaying = currentAudioTracks.indexOfFirst { track ->
                    track.id == tracks.currentAudioTrack?.id &&
                            track.formatIndex == tracks.currentAudioTrack?.formatIndex
                }.coerceAtLeast(0)
                var audioIndexStart = audioIndexPlaying

                val audioArrayAdapter =
                    ArrayAdapter<String>(ctx, R.layout.sort_bottom_single_choice)

                audioArrayAdapter.addAll(
                    currentAudioTracks.mapIndexed { _, track ->

                        val language = (
                                track.language?.trim()?.let { raw ->
                                    fromTagToLanguageName(raw)
                                        ?: fromTagToLanguageName(
                                            raw.replace('_', '-').substringBefore('-').lowercase()
                                        )
                                        ?: raw
                                }
                                    ?: track.label
                                    ?: "Audio"
                                ).replaceFirstChar { it.uppercaseChar() }

                        val codec = audioCodecName(track.sampleMimeType)

                        val channelCount = track.channelCount

                        val channels = when {
                            // May be below 1 or null when unknown
                            channelCount == null || channelCount <= 0 -> ""
                            channelCount == 1 -> "Mono"
                            channelCount == 2 -> "Stereo"
                            channelCount == 6 -> "5.1"
                            channelCount == 8 -> "7.1"
                            else -> "${channelCount}ch"
                        }

                        listOfNotNull(
                            language.takeIf { it.isNotBlank() }
                                ?.replaceFirstChar { it.uppercaseChar() },
                            channels.takeIf { it.isNotBlank() },
                            codec.takeIf { it.isNotBlank() }?.uppercase()
                        ).joinToString(" • ")


                    }
                )

                audioList.adapter = audioArrayAdapter
                audioList.choiceMode = AbsListView.CHOICE_MODE_SINGLE

                audioList.setSelection(audioIndexStart)
                audioList.setItemChecked(audioIndexStart, true)

                audioList.setOnItemClickListener { _, _, which, _ ->
                    audioIndexStart = which
                    audioList.setItemChecked(which, true)
                }

                binding.cancelBtt.setOnClickListener {
                    trackDialog.dismissSafe(activity)
                    this.selectTrackDialog = null
                }

                binding.applyBtt.setOnClickListener {
                    // Apply is also for the video track alone: the audio track, and with it the
                    // preferred audio language, is set only when another one was picked in the list
                    if (audioIndexStart != audioIndexPlaying) {
                        val currentTrack = currentAudioTracks.getOrNull(audioIndexStart)
                        player.setPreferredAudioTrack(
                            currentTrack?.language,
                            currentTrack?.id,
                            currentTrack?.formatIndex,
                        )
                    }

                    val currentVideo = currentVideoTracks.getOrNull(videoIndex)
                    val width = currentVideo?.width ?: NO_VALUE
                    val height = currentVideo?.height ?: NO_VALUE
                    if (width != NO_VALUE && height != NO_VALUE) {
                        player.setMaxVideoSize(width, height, currentVideo?.id)
                    }
                    trackDialog.dismissSafe(activity)
                    this.selectTrackDialog = null
                }
            }
        } catch (e: Exception) {
            logError(e)
        }
    }

    override fun playerError(exception: Throwable) {
        currentSelectedLink?.let { link ->
            viewModel.modifyState { this.addError(link) }
            context?.let { ctx ->
                com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.recordPlaybackFailure(
                    ctx,
                    viewModel.currentApiName(),
                    link.first,
                )
            }
        }
        playbackAttemptStartMs = 0L

        val currentUrl =
            currentSelectedLink?.let { it.first?.url ?: it.second?.uri?.toString() } ?: "unknown"
        val headers = currentSelectedLink?.first?.headers?.toString() ?: "none"
        val referer = currentSelectedLink?.first?.referer ?: "none"
        Log.e(
            TAG,
            "playerError: $currentSelectedLink, " +
                    "type=${exception::class.qualifiedName}, " +
                    "message=${exception.message}, url=$currentUrl, headers=$headers, " +
                    "referer=$referer, position=${player.getPosition() ?: "unknown"}, " +
                    "duration=${player.getDuration() ?: "unknown"}, " +
                    "isPlaying=${player.getIsPlaying()}", exception
        )

        val playbackCode = (exception as? androidx.media3.common.PlaybackException)?.errorCode
        val httpCode = CS3IPlayer.findInvalidResponseCode(exception)
        val isHttpError =
            playbackCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        val isReadPositionError =
            playbackCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
                httpCode == 416
        val isTimeoutError =
            playbackCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        val isContainerError =
            playbackCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED

        currentSelectedLink?.let { link ->
            context?.let { ctx ->
                com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.recordPlaybackFailure(
                    context = ctx,
                    apiName = viewModel.currentApiName(),
                    link = link.first,
                    httpCode = httpCode,
                    isTimeout = isTimeoutError,
                    isByteRangeError = isReadPositionError,
                    contentBucket = viewModel.currentContentBucket(),
                )
                com.lagradost.cloudstream3.ui.settings.sources.StreamProber.invalidateUrl(link.first?.url)
            }
        }

        // Evict dead HTTP responses, out-of-range byte cache entries, or mislabeled/HTML error pages.
        if ((isHttpError || isReadPositionError || isContainerError) && currentUrl != "unknown") {
            CS3IPlayer.evictCacheForUrl(currentUrl)
        }

        // On 3003 (ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED), retry once bypassing cache with
        // auto-detected MIME type in case the source was mislabeled or an HTML error page was cached.
        if (isContainerError &&
            currentUrl != "unknown" &&
            retriedAutoMimeForUrl != currentUrl &&
            player is CS3IPlayer
        ) {
            val ctx = context
            if (ctx != null) {
                retriedAutoMimeForUrl = currentUrl
                (player as CS3IPlayer).reloadWithoutCacheAndAutoMime(ctx)
                return
            }
        }

        if (reloadAfterCachedLinkFailed()) return

        // If a cached link fails with HTTP 401 while backup mirrors remain, kick off a silent
        // background refresh immediately so fresh tokens are ready without delaying failover.
        if (::viewModel.isInitialized &&
            httpCode == 401 &&
            !attemptedEarly401Refresh &&
            viewModel.generator is RepoLinkGenerator &&
            hasNextMirror()
        ) {
            val hasDiskCachedEp = (viewModel.state.generatorState?.meta as? ResultEpisode)?.let { ep ->
                context?.let { ctx -> VideoLinksDiskCache.load(ctx, ep.apiName, ep.id) != null }
            } == true
            if (viewModel.restoredFromDiskCache || hasDiskCachedEp) {
                attemptedEarly401Refresh = true
                viewModel.forceClearCache = true
                viewModel.refreshLinksInBackground()
            }
        }

        // If cached links are exhausted or stale and failed with HTTP 401/403/404/410/416 (2004),
        // refresh fresh links in the background while staying inside the player UI (never
        // wiping back to the full-screen Skip Loading overlay).
        if (::viewModel.isInitialized &&
            !attemptedExpiredLinkRefresh &&
            viewModel.generator is RepoLinkGenerator &&
            !hasNextMirror()
        ) {
            val hasDiskCachedEp = (viewModel.state.generatorState?.meta as? ResultEpisode)?.let { ep ->
                context?.let { ctx -> VideoLinksDiskCache.load(ctx, ep.apiName, ep.id) != null }
            } == true
            val shouldRefreshNow = viewModel.restoredFromDiskCache || hasDiskCachedEp || isHttpError || isReadPositionError
            if (shouldRefreshNow) {
                attemptedExpiredLinkRefresh = true
                pendingBackgroundRefresh = true
                pendingExpiredReloadPositionMs =
                    (player.getPosition() ?: lastRecordedPosition).takeIf { it > 0L }
                        ?: viewModel.savedPositionMs.takeIf { it > 0L }
                viewModel.forceClearCache = true
                viewModel.refreshLinksInBackground { foundNew ->
                    activity?.runOnUiThread {
                        if (pendingBackgroundRefresh && !foundNew && isAdded) {
                            pendingBackgroundRefresh = false
                            pendingExpiredReloadPositionMs = null
                            forwardPlayerErrorToSuper(exception)
                        }
                    }
                }
                return
            }
        }

        if (!hasNextMirror()) {
            viewModel.forceClearCache = true
        }
        super.playerError(exception)
    }

    private fun forwardPlayerErrorToSuper(exception: Throwable) {
        super.playerError(exception)
    }

    private fun noLinksFound() {
        viewModel.forceClearCache = true
        val hiddenLinks =
            viewModel.state.sortLinks(viewModel.currentApiName()).count { !it.shouldUseLink }

        context?.let { ctx ->
            // Display that there are hidden links to the user.
            if (hiddenLinks > 0) {
                val noLinksString = ctx.getString(R.string.no_links_found_toast)
                val hiddenString =
                    ctx.resources.getQuantityString(R.plurals.links_hidden, hiddenLinks)
                        .format(hiddenLinks)
                val toastText = "$noLinksString\n($hiddenString)"
                showToast(toastText, Toast.LENGTH_SHORT)
            } else {
                showToast(R.string.no_links_found_toast, Toast.LENGTH_SHORT)
            }
        }

        activity?.popCurrentPage(backCallbackId)
    }

    private fun startPlayer() {
        cancelAutoStart()
        // We don't want double load when you skip loading
        if (isPlayerActive.get()) {
            return
        }

        val ctx = context
        val apiName = viewModel.currentApiName()
        val ep = viewModel.state.generatorState?.meta as? ResultEpisode
        val cachedEntry = if (ctx != null && ep != null) {
            VideoLinksDiskCache.load(ctx, ep.apiName, ep.id)
        } else null
        val lastPlayedUrl = cachedEntry?.lastPlayedUrl

        val links = viewModel.state.sortLinks(apiName)
        val mode = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.getSmartMode(ctx)
        val strict4k = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict4kEnabled(ctx)
        val preferredCachedLink = lastPlayedUrl?.let { targetUrl ->
            links.firstOrNull {
                it.link.first?.url == targetUrl &&
                    it.shouldUseLink &&
                    !isSessionExcluded(it.link) &&
                    (!strict4k || (it.link.first?.quality ?: 0) >= com.lagradost.cloudstream3.utils.Qualities.P2160.value) &&
                    !com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isBelowStrict1080p(ctx, it.link.first?.quality)
            }?.link
        }
        val firstAvailableLink = preferredCachedLink ?: links.firstOrNull {
            it.shouldUseLink &&
                !isSessionExcluded(it.link) &&
                (!strict4k || (it.link.first?.quality ?: 0) >= com.lagradost.cloudstream3.utils.Qualities.P2160.value) &&
                !com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isBelowStrict1080p(ctx, it.link.first?.quality)
        }?.link
        if (firstAvailableLink == null) {
            if (viewModel.state.loading is Resource.Loading) {
                viewModel.releasePriorityGate()
                if (!notifiedStillSearching) {
                    notifiedStillSearching = true
                    showToast(
                        when {
                            strict4k -> "Searching for a 4K stream…"
                            com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict1080pEnabled(ctx) -> "Searching for a 1080p stream…"
                            else -> "Still searching for a fast stream…"
                        },
                        Toast.LENGTH_SHORT,
                    )
                }
                return
            }
            if (strict4k && links.any { it.shouldUseLink && !isSessionExcluded(it.link) }) {
                showToast("No 4K stream found (Strict 4K is enabled)", Toast.LENGTH_LONG)
                return
            }
            if (com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict1080pEnabled(ctx) && links.any { it.shouldUseLink && !isSessionExcluded(it.link) }) {
                showToast("No 1080p stream found (Strict 1080p is enabled)", Toast.LENGTH_LONG)
                return
            }
            noLinksFound()
            return
        }

        // Replay cached links immediately with zero pre-play probing/racing (unless upgrading to 4K).
        // If playback actually fails or stalls, reloadAfterCachedLinkFailed() reloads fresh links.
        val resumingFromCache = preferredCachedLink != null && viewModel.state.loading !is Resource.Loading
        val usableCandidates = viewModel.state.links.filter {
            it !in viewModel.state.erroredLinks &&
                !isSessionExcluded(it) &&
                (!strict4k || (it.first?.quality ?: 0) >= com.lagradost.cloudstream3.utils.Qualities.P2160.value) &&
                !com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isBelowStrict1080p(ctx, it.first?.quality) &&
                !com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isLinkBlocked(ctx, apiName, it.first)
        }
        val wants4kUpgrade = mode == com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.BEST_QUALITY &&
            (preferredCachedLink?.first?.quality ?: 0) < com.lagradost.cloudstream3.utils.Qualities.P2160.value &&
            viewModel.state.links.any {
                val ext = it.first ?: return@any false
                it !in viewModel.state.erroredLinks &&
                    !isSessionExcluded(it) &&
                    !com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isLinkBlocked(ctx, apiName, ext) &&
                    ext.quality >= com.lagradost.cloudstream3.utils.Qualities.P2160.value
            }
        val shouldRace = ctx != null &&
            mode != com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.MANUAL &&
            usableCandidates.isNotEmpty() &&
            (!resumingFromCache || wants4kUpgrade) &&
            (preferredCachedLink == null || wants4kUpgrade)

        if (shouldRace && smartRaceJob?.isActive != true) {
            if (playTapElapsedMs == 0L) {
                playTapElapsedMs = android.os.SystemClock.elapsedRealtime()
            }
            smartRaceJob = lifecycleScope.launch {
                val race = viewModel.raceAndPickLink(
                    ctx,
                    preferredUrl = lastPlayedUrl,
                    stalledCdns = sessionStalledCdns.toSet(),
                    allowNon4kFallback = !strict4k && isPastFastBudget(),
                )
                if (!isAdded || isPlayerActive.get()) return@launch
                if (race.allProbesFailed) {
                    awaitingCachedPlayback = resumingFromCache
                    handleAllProbesFailedOnStart(firstAvailableLink)
                    return@launch
                }
                val chosen = race.winner?.takeUnless { isSessionExcluded(it) } ?: firstAvailableLink
                if (strict4k && (chosen.first?.quality ?: 0) < com.lagradost.cloudstream3.utils.Qualities.P2160.value) {
                    showToast("No 4K stream found (Strict 4K is enabled)", Toast.LENGTH_LONG)
                    return@launch
                }
                verifiedRunnerUps.clear()
                verifiedRunnerUps.addAll(race.runnerUps.filterNot { isSessionExcluded(it) })
                if (!isPlayerActive.compareAndSet(false, true)) return@launch
                binding?.overlayLoadingSkipButton?.isVisible = false
                viewModel.releasePriorityGate()
                awaitingCachedPlayback = resumingFromCache
                loadLink(chosen, false)
                showPlayerMetadata()
            }
            return
        }

        // Atomic operation to prevent double loading
        if (!isPlayerActive.compareAndSet(false, true)) {
            return
        }
        binding?.overlayLoadingSkipButton?.isVisible = false
        // Open background extraction gate immediately so remaining sources load in the background.
        viewModel.releasePriorityGate()
        awaitingCachedPlayback = resumingFromCache
        loadLink(firstAvailableLink, false)
        showPlayerMetadata()
    }

    private fun showPlayerMetadata() {
        val overlay = playerBinding?.playerMetadataScrim ?: return

        val titleView = overlay.findViewById<TextView>(R.id.player_movie_title)
        val logoView = overlay.findViewById<ImageView>(R.id.player_movie_logo)
        val metaView = overlay.findViewById<TextView>(R.id.player_movie_meta)
        val descView = overlay.findViewById<TextView>(R.id.player_movie_overview)

        val load = viewModel.state.generatorState?.response ?: return
        val episode = currentMeta as? ResultEpisode
        titleView.text = load.name

        bindLogo(
            url = load.logoUrl,
            headers = load.posterHeaders,
            titleView = titleView,
            logoView = logoView
        )

        val meta = arrayOf(
            load.tags?.takeIf { it.isNotEmpty() }?.take(6)?.joinToString(", "),
            load.year?.toString(),
            if (!load.type.isMovieType())
                context?.getShortSeasonText(
                    episode = episode?.episode,
                    season = episode?.season
                )
            else null,
            load.score?.let { "⭐ $it" }
        ).filterNotNull()
            .joinToString(" • ")

        metaView.text = meta
        metaView.isVisible = meta.isNotBlank()


        val description = load.plot

        if (!description.isNullOrBlank()) {
            descView.isVisible = true
            descView.text = description.html()
        } else {
            descView.isVisible = false

        }
    }

    override fun nextEpisode() {
        if (viewModel.hasNextEpisode() == true) {
            isNextEpisode = true
            releasePlayer()
            viewModel.loadLinksNext()
        }
    }

    override fun prevEpisode() {
        if (viewModel.hasPrevEpisode() == true) {
            isNextEpisode = true
            releasePlayer()
            viewModel.loadLinksPrev()
        }
    }

    private fun getNextLink(): DisplayLink? {
        val errored = viewModel.state.erroredLinks
        val links = viewModel.state.sortLinks(viewModel.currentApiName())
            .filter {
                it.shouldUseLink &&
                    it.link != currentSelectedLink &&
                    it.link !in errored &&
                    !isSessionExcluded(it.link) &&
                    !com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isBelowStrict1080p(context, it.link.first?.quality)
            }
        return links.firstOrNull {
            !isLinkStalledInSession(it.link.first)
        } ?: links.firstOrNull()
    }

    override fun hasNextMirror(): Boolean {
        return verifiedRunnerUps.any {
            it != currentSelectedLink &&
                it !in viewModel.state.erroredLinks &&
                !isSessionExcluded(it) &&
                !com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isBelowStrict1080p(context, it.first?.quality) &&
                !com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore
                    .isLinkBlocked(context, viewModel.currentApiName(), it.first)
        } || getNextLink() != null
    }

    override fun nextMirror() {
        viewModel.resumeBackgroundLinkLoading()
        val runnerUp = popVerifiedRunnerUp(context, viewModel.currentApiName(), exclude = currentSelectedLink)
        if (runnerUp != null) {
            loadLink(runnerUp, true, explicitAutoPlay = true)
            return
        }
        val nextLink = getNextLink()
        if (nextLink == null) {
            if (viewModel.state.loading is Resource.Loading) {
                pendingBackgroundRefresh = true
                viewModel.releasePriorityGate()
                if (!notifiedStillSearching) {
                    notifiedStillSearching = true
                    showToast("Still searching for a fast stream…", Toast.LENGTH_SHORT)
                }
                return
            }
            noLinksFound()
            return
        }

        loadLink(nextLink.link, true, explicitAutoPlay = true)
    }

    private fun persistSession(sync: Boolean = false) {
        val ctx = context?.applicationContext ?: return
        if (!::viewModel.isInitialized) return
        val sessionUuid = viewModel.sessionUuid ?: arguments?.getString("uuid") ?: return
        val selected = currentSelectedLink ?: viewModel.activeSelectedLink ?: return
        val cachedSelected = PlayerSessionCache.CachedVideoLink.from(selected) ?: return

        val currentPos = player.getPosition()?.takeIf { it > 0L }
            ?: lastRecordedPosition.takeIf { it > 0L }
            ?: viewModel.savedPositionMs
        val currentDuration = player.getDuration()?.takeIf { it > 0L } ?: 0L
        viewModel.savedPositionMs = currentPos
        viewModel.savedWasPlaying = player.getIsPlaying()
        viewModel.activeSelectedLink = selected
        viewModel.activeSelectedSubtitle = currentSelectedSubtitles

        val episodes = viewModel.generator?.videos
            ?.filterIsInstance<ResultEpisode>()
            .orEmpty()
        val cachedLinks = viewModel.state.links.mapNotNull(PlayerSessionCache.CachedVideoLink::from)
        val snapshot = PlayerSessionCache.PlayerSessionSnapshot(
            uuid = sessionUuid,
            episodeIndex = viewModel.episodeIndex,
            positionMs = currentPos,
            durationMs = currentDuration,
            selectedLink = cachedSelected,
            selectedSubtitle = currentSelectedSubtitles,
            links = cachedLinks.ifEmpty { listOf(cachedSelected) },
            subtitles = viewModel.state.subtitles.toList(),
            episodes = episodes,
            fallbackId = viewModel.generator?.getId(viewModel.episodeIndex),
        )
        PlayerSessionCache.save(ctx, snapshot, sync = sync)
    }

    private fun clearSessionCache() {
        val sessionUuid = if (::viewModel.isInitialized) {
            viewModel.sessionUuid ?: arguments?.getString("uuid")
        } else {
            arguments?.getString("uuid")
        }
        if (sessionUuid != null) {
            generators.remove(sessionUuid)
        }
        context?.applicationContext?.let { ctx ->
            PlayerSessionCache.clear(ctx, onlyUuid = sessionUuid)
            com.lagradost.cloudstream3.services.PlayerKeepAliveService.onCloseRequested = null
            com.lagradost.cloudstream3.services.PlayerKeepAliveService.stop(ctx)
        }
    }

    /** The back button, gesture and loading screen can all ask; only the first may act. */
    private var handedToMiniPlayer = false

    override fun minimizeToMiniPlayer() {
        val host = activity as? MainActivity ?: return
        if (!isLayout(PHONE or com.lagradost.cloudstream3.ui.settings.Globals.TV or com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR)) {
            com.lagradost.cloudstream3.ui.settings.Globals.run { host.updateTv() }
        }
        if (!isLayout(PHONE) || !::viewModel.isInitialized) return
        val pipEnabled = PreferenceManager.getDefaultSharedPreferences(host)
            .getBoolean(host.getString(R.string.pip_enabled_key), true)
        if (!pipEnabled || handedToMiniPlayer) return
        val generator = viewModel.generator ?: return
        val loading = !isPlayerActive.get()
        val running = player as? CS3IPlayer ?: return
        val buffering = currentPlayerStatus == CSPlayerLoading.IsBuffering
        // A video that failed has nothing to show.
        if (!loading && running.currentExoPlayer?.playerError != null) return
        handedToMiniPlayer = true

        val session = MiniPlayer.Session(
            generator = generator,
            index = viewModel.episodeIndex,
            syncData = arguments?.getSafeSerializable<HashMap<String, String>>("syncData"),
            id = viewModel.state.generatorState?.id,
            meta = currentMeta,
            nextMeta = nextMeta,
            links = viewModel.state.links,
            subtitles = viewModel.state.subtitles,
            selectedLink = currentSelectedLink ?: viewModel.activeSelectedLink,
            selectedSubtitle = currentSelectedSubtitles ?: viewModel.activeSelectedSubtitle,
        )
        val reopen: (MiniPlayer.Session) -> Unit = { saved ->
            if (!host.isFinishing && !host.isDestroyed) {
                host.navigate(
                    R.id.global_to_navigation_player,
                    newInstance(saved.generator, saved.index, saved.syncData)
                )
            }
        }
        // Without a live player (being swapped or reloaded) the window loads the video itself.
        if (loading || running.currentExoPlayer == null) {
            if (!MiniPlayer.showLoading(host, session, reopen)) {
                handedToMiniPlayer = false
            }
            return
        }
        // Hand the running player over, so closing this screen releases an empty one instead.
        playerView?.player = null
        player = CS3IPlayer()
        isPlayerActive.set(false)
        if (!MiniPlayer.show(host, running, session, buffering, reopen)) {
            player = running
            playerView?.player = running.currentExoPlayer
            isPlayerActive.set(true)
            handedToMiniPlayer = false
        }
    }

    override fun onResume() {
        handedToMiniPlayer = false
        super.onResume()
    }

    override fun onUserExitPlayer() {
        playerHostView?.exitFullscreen()
        clearSessionCache()
    }

    override fun onPause() {
        persistSession(sync = false)
        super.onPause()
    }

    override fun onStop() {
        persistSession(sync = false)
        super.onStop()
    }

    override fun onDestroy() {
        cancelAutoStart()
        if (isRemoving) {
            clearSessionCache()
        }
        ResultFragment.updateUI()
        currentVerifyLink?.cancel()
        super.onDestroy()
    }

    var maxEpisodeSet: Int? = null
    var hasRequestedStamps: Boolean = false
    private var lastRecordedPosition: Long = 0L

    override fun playerPositionChanged(position: Long, duration: Long) {
        shownTimestamp?.let { shown ->
            if (position >= shown.timestamp.endMs || position < shown.timestamp.startMs) {
                cancelHideSkipButton()
                cancelAutoSkipCountdown()
                displayTimeStamp(false)
                shownTimestamp = null
            }
        }

        if (position < lastRecordedPosition - 1000L) {
            // User sought backwards: allow auto-skip to trigger again
            declinedTimestamp = null
            shownTimestamp = null
        } else {
            declinedTimestamp?.let { declined ->
                if (position >= declined.timestamp.endMs || position < declined.timestamp.startMs) {
                    declinedTimestamp = null
                }
            }
        }
        lastRecordedPosition = position

        // Don't save livestream data
        if ((currentMeta as? ResultEpisode)?.tvType?.isLiveStream() == true) return

        // Don't save NSFW data
        if ((currentMeta as? ResultEpisode)?.tvType == TvType.NSFW) return

        if (duration <= 0L) return // idk how you achieved this, but div by zero crash
        if (!hasRequestedStamps) {
            hasRequestedStamps = true
            val fetchStamps = context?.let { ctx ->
                val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)
                settingsManager.getBoolean(
                    ctx.getString(R.string.enable_skip_op_from_database),
                    true
                )
            } ?: true
            if (fetchStamps)
                viewModel.loadStamps(duration)
        }

        val percentage = position * 100L / duration

        DataStoreHelper.setViewPosAndResume(
            viewModel.state.generatorState?.id,
            position,
            duration,
            currentMeta,
            nextMeta
        )

        var isOpVisible = false
        when (val meta = currentMeta) {
            is ResultEpisode -> {
                if (percentage >= UPDATE_SYNC_PROGRESS_PERCENTAGE && (maxEpisodeSet
                        ?: -1) < meta.episode
                ) {
                    context?.let { ctx ->
                        val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)
                        if (settingsManager.getBoolean(
                                ctx.getString(R.string.episode_sync_enabled_key), true
                            )
                        ) {
                            maxEpisodeSet = meta.episode
                            sync.modifyMaxEpisode(meta.totalEpisodeIndex ?: meta.episode)
                        }
                    }
                }

                if (meta.tvType.isAnimeOp()) isOpVisible = percentage < SKIP_OP_VIDEO_PERCENTAGE
            }
        }

        playerBinding?.playerSkipOp?.isVisible = isOpVisible

        when {
            isLayout(PHONE) ->
                playerBinding?.playerSkipEpisode?.isVisible =
                    !isOpVisible && viewModel.hasNextEpisode() == true

            else -> {
                val hasNextEpisode = viewModel.hasNextEpisode() == true
                playerBinding?.playerGoForward?.isVisible = hasNextEpisode
                playerBinding?.playerGoForwardRoot?.isVisible = hasNextEpisode
            }

        }

        if (percentage >= NextEpisodePreloader.PRELOAD_TRIGGER_PERCENT) {
            NextEpisodePreloader.preloadIfNeeded(
                context = context,
                generator = viewModel.generator,
                currentEpisodeIndex = viewModel.episodeIndex,
                percentage = percentage,
                contentBucket = viewModel.currentContentBucket(),
            )
        }
        if (percentage >= PRELOAD_NEXT_EPISODE_PERCENTAGE) {
            viewModel.preLoadNextLinks()
        }
        maybeTriggerPeriodicDriftCheck(position)
    }

    private fun getSmartRankedEnglishSubtitles(
        subtitles: Set<SubtitleData>,
        downloadsOnly: Boolean = false,
        includeDownloads: Boolean = true,
    ): List<SubtitleData> {
        val ctx = context ?: return emptyList()
        val filtered = when {
            downloadsOnly -> subtitles.filter { it.origin == SubtitleOrigin.DOWNLOADED_FILE }
            !includeDownloads -> subtitles.filter { it.origin != SubtitleOrigin.DOWNLOADED_FILE }
            else -> subtitles
        }
        val alive = filtered.filterNot {
            SmartSubtitleStore.subtitleKey(it) in deadAutoSubKeys || isSkippedSubtitle(it)
        }
        val pool = if (alive.isNotEmpty()) alive else emptyList()
        val videoTitle = getPlayerVideoTitle()
        val videoUrl = currentSelectedLink?.first?.url
        val nonEnglishAudio = isLikelyNonEnglishAudio()
        val showKey = if (::viewModel.isInitialized) viewModel.currentShowKey() else null
        return SmartSubtitleStore.rankEnglishSubtitles(
            context = ctx,
            subtitles = pool,
            videoTitle = videoTitle,
            videoUrl = videoUrl,
            isNonEnglishAudio = nonEnglishAudio,
            showKey = showKey,
        )
    }

    private fun applySyncedSubtitleOffset(
        offsetMs: Long,
        sub: SubtitleData?,
        showToast: Boolean,
        label: String = "Synced",
    ) {
        val snapped = if (kotlin.math.abs(offsetMs) <= SubtitleSyncEngine.DEADZONE_MS) 0L else offsetMs
        subtitleDelay = snapped
        SmartSubtitleStore.saveOffset(context, subtitleEpisodeKey(), sub, snapped)
        if (sub != null && SmartSubtitleStore.isEnglishSubtitle(sub) && ::viewModel.isInitialized) {
            SmartSubtitleStore.saveShowWinner(context, viewModel.currentShowKey(), sub)
        }
        if (showToast && kotlin.math.abs(snapped) >= SubtitleSyncEngine.DEADZONE_MS) {
            val sec = snapped / 1000.0
            val sign = if (snapped > 0) "+" else ""
            val formatted = String.format(java.util.Locale.US, "%s%.1fs", sign, sec)
            showToast("$label English sub ($formatted)", Toast.LENGTH_SHORT)
        }
    }

    private fun applyRememberedOffsetIfAny(sub: SubtitleData?) {
        if (sub == null) return
        val saved = SmartSubtitleStore.getSavedOffset(context, subtitleEpisodeKey(), sub) ?: return
        subtitleDelay = saved
        autoSyncConfidentDone = true
    }

    private fun getAutoSelectSubtitle(
        subtitles: Set<SubtitleData>, settings: Boolean, downloads: Boolean
    ): SubtitleData? {
        val ctx = context
        if (ctx != null && smartSubtitlesOn(ctx)) {
            if (downloads && !settings) {
                return getSmartRankedEnglishSubtitles(subtitles, downloadsOnly = true).firstOrNull()
            }
            if (!settings) return null
            return getSmartRankedEnglishSubtitles(subtitles, includeDownloads = downloads).firstOrNull()
        }
        val langCode = preferredAutoSelectSubtitles ?: return null
        if (downloads) {
            sortSubs(subtitles).firstOrNull {
                it.origin == SubtitleOrigin.DOWNLOADED_FILE && it.matchesLanguageCode(
                    langCode
                )
            }?.let { return it }
        }

        if (!settings) return null

        return sortSubs(subtitles).firstOrNull { it.matchesLanguageCode(langCode) }
    }

    private fun autoSelectFromSettings(): Boolean {
        // auto select subtitle based on settings
        val langCode = preferredAutoSelectSubtitles
        val current = player.getCurrentPreferredSubtitle()
        Log.i(TAG, "autoSelectFromSettings = $current")
        context?.let { ctx ->
            if (smartSubtitlesOn(ctx)) {
                if (manualSubtitleOverrideThisSession) return false
                val best = getAutoSelectSubtitle(
                    viewModel.state.subtitles, settings = true, downloads = true
                )
                if (best != null) {
                    if (current != null && SmartSubtitleStore.subtitleKey(current) == SmartSubtitleStore.subtitleKey(best)) {
                        if (setSubtitles(current, false)) {
                            applyRememberedOffsetIfAny(current)
                            return true
                        }
                    } else {
                        // Capture any currently loaded embedded cues as a Tier 2 timing anchor before switching
                        if (current?.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO && cachedAnchorCues.isEmpty()) {
                            val playerCues = SubtitleSyncEngine.fromPlayerCues(player.getSubtitleCues())
                            if (playerCues.size >= 12) cachedAnchorCues = playerCues
                        }
                        if (setSubtitles(best, false)) {
                            applyRememberedOffsetIfAny(best)
                            player.saveData()
                            player.reloadPlayer(ctx)
                            player.handleEvent(CSPlayerEvent.Play)
                            return true
                        }
                    }
                }
                return false
            }
            // Only use the player preferred subtitle if it matches the available language
            if (current != null && (langCode == null || current.matchesLanguageCode(langCode))) {
                if (setSubtitles(current, false)) {
                    player.saveData()
                    player.reloadPlayer(ctx)
                    player.handleEvent(CSPlayerEvent.Play)
                    return true
                }
            } else if (!langCode.isNullOrEmpty()) {
                getAutoSelectSubtitle(
                    viewModel.state.subtitles, settings = true, downloads = false
                )?.let { sub ->
                    if (setSubtitles(sub, false)) {
                        player.saveData()
                        player.reloadPlayer(ctx)
                        player.handleEvent(CSPlayerEvent.Play)
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun autoSelectFromDownloads() {
        if (player.getCurrentPreferredSubtitle() != null) {
            return
        }
        val sub =
            getAutoSelectSubtitle(viewModel.state.subtitles, settings = false, downloads = true)
                ?: return
        val ctx = context ?: return
        if (!setSubtitles(sub, false)) {
            return
        }
        applyRememberedOffsetIfAny(sub)
        player.saveData()
        player.reloadPlayer(ctx)
        player.handleEvent(CSPlayerEvent.Play)
    }

    private fun autoSelectSubtitles() {
        //Log.i(TAG, "autoSelectSubtitles")
        safe {
            if (!autoSelectFromSettings()) {
                autoSelectFromDownloads()
            }
        }
    }

    private fun onFirstFrameSmartSubtitleTick() {
        val ctx = context ?: return
        if (!::viewModel.isInitialized || manualSubtitleOverrideThisSession) return
        val smartEnabled = smartSubtitlesOn(ctx)
        val syncEnabled = autoSyncOn(ctx)
        if (!smartEnabled && !syncEnabled) return

        // Capture embedded cues as a Tier 2 anchor if present
        if (cachedAnchorCues.isEmpty()) {
            val existingCues = SubtitleSyncEngine.fromPlayerCues(player.getSubtitleCues())
            if (existingCues.size >= 12) {
                cachedAnchorCues = existingCues
            }
        }

        // Ensure best English subtitle is selected if smart auto-sub is enabled
        if (smartEnabled) {
            val active = currentSelectedSubtitles ?: player.getCurrentPreferredSubtitle()
            val ranked = getSmartRankedEnglishSubtitles(viewModel.state.subtitles)
            if (ranked.isEmpty()) {
                runOnlineEnglishSubtitleFallbackIfNeeded()
                return
            }
            val selected = if (active == null || !SmartSubtitleStore.isEnglishSubtitle(active) ||
                SmartSubtitleStore.subtitleKey(active) in deadAutoSubKeys ||
                isSkippedSubtitle(active) ||
                (isLikelyNonEnglishAudio() && SmartSubtitleStore.isSignsOrForced(active) &&
                    ranked.any { !SmartSubtitleStore.isSignsOrForced(it) })
            ) {
                autoSelectFromSettings()
                currentSelectedSubtitles ?: player.getCurrentPreferredSubtitle()
            } else {
                currentSelectedSubtitles = active
                applyRememberedOffsetIfAny(active)
                active
            }
            if (selected != null) {
                verifyActiveSubtitleOrFailover(selected)
            }
        }

        armAudioSyncIfEligible()
    }

    private fun verifyActiveSubtitleOrFailover(active: SubtitleData) {
        val ctx = context ?: return
        if (!::viewModel.isInitialized || manualSubtitleOverrideThisSession) return
        if (!smartSubtitlesOn(ctx)) return
        if (SubtitleSyncEngine.isBitmapSubtitleMime(active.mimeType)) return
        val activeKey = SmartSubtitleStore.subtitleKey(active)
        if (activeKey in verifiedWorkingSubKeys) return

        // Snapshot candidates on main thread before jumping to IO
        val rankedSnapshot = getSmartRankedEnglishSubtitles(viewModel.state.subtitles)
        val anchorSnapshot = cachedAnchorCues
        val isEmbedded = active.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO

        subtitleVerifyJob?.cancel()
        subtitleVerifyJob = viewModel.viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // Check whether external/downloaded English candidates exist that actually have loadable cues & sync support.
            val hasExternalCandidates = rankedSnapshot.any {
                it.origin != SubtitleOrigin.EMBEDDED_IN_VIDEO &&
                    SmartSubtitleStore.subtitleKey(it) != activeKey &&
                    SmartSubtitleStore.subtitleKey(it) !in deadAutoSubKeys
            }
            val activeIsWorking = if (isEmbedded) {
                if (SubtitleSyncEngine.isUsableDialogueTrack(anchorSnapshot)) {
                    true
                } else {
                    // Poll live decoded cues briefly so working embedded tracks finish loading,
                    // while empty/broken embedded tracks are reliably rejected and failed over.
                    var liveCues: List<SubtitleCue> = emptyList()
                    var stillSameSub = true
                    for (attempt in 0..3) {
                        if (attempt > 0) kotlinx.coroutines.delay(1_500L)
                        if (!isActive || manualSubtitleOverrideThisSession) return@launch
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            if (!isAdded || !isPlayerActive.get()) {
                                stillSameSub = false
                                return@withContext
                            }
                            if (currentSelectedSubtitles != null &&
                                SmartSubtitleStore.subtitleKey(currentSelectedSubtitles) != activeKey
                            ) {
                                stillSameSub = false
                                return@withContext
                            }
                            liveCues = player.getSubtitleCues()
                        }
                        if (!stillSameSub) return@launch
                        if (liveCues.size >= 3) break
                    }
                    if (liveCues.size >= 12 && cachedAnchorCues.isEmpty()) {
                        cachedAnchorCues = SubtitleSyncEngine.fromPlayerCues(liveCues)
                    }
                    liveCues.size >= 3
                }
            } else {
                val cues = getParsedCuesForSub(active)
                if (SubtitleSyncEngine.isUsableDialogueTrack(cues)) {
                    val sample = SubtitleSyncEngine.sampleTextForLanguageCheck(cues)
                    SmartSubtitleStore.isStrictEnglishText(sample)
                } else {
                    // Double-check ExoPlayer in case its HTTP interceptor loaded cues OkHttp didn't
                    kotlinx.coroutines.delay(5_000L)
                    if (!isActive || manualSubtitleOverrideThisSession) return@launch
                    var playerCuesCount = 0
                    var stillSameSub = true
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        if (!isAdded || !isPlayerActive.get()) {
                            stillSameSub = false
                            return@withContext
                        }
                        if (currentSelectedSubtitles != null &&
                            SmartSubtitleStore.subtitleKey(currentSelectedSubtitles) != activeKey
                        ) {
                            stillSameSub = false
                            return@withContext
                        }
                        playerCuesCount = player.getSubtitleCues().size
                    }
                    if (!stillSameSub) return@launch
                    playerCuesCount >= 3
                }
            }

            if (activeIsWorking) {
                verifiedWorkingSubKeys.add(activeKey)
                return@launch
            }

            if (!isActive || manualSubtitleOverrideThisSession) return@launch
            deadAutoSubKeys.add(activeKey)
            Log.i(TAG, "SmartSubtitle: '${active.originalName}' had no usable cues; failing over")

            // Find the next ranked English subtitle that actually contains usable English cues.
            // Try loadable external/downloaded tracks before falling back to any other candidate.
            val orderedCandidates = rankedSnapshot.sortedBy {
                if (it.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) 1 else 0
            }
            var chosen: SubtitleData? = null
            var chosenOffsetMs: Long? = null
            var driftingFallback: SubtitleData? = null
            for (cand in orderedCandidates) {
                if (!isActive || manualSubtitleOverrideThisSession) return@launch
                val ck = SmartSubtitleStore.subtitleKey(cand)
                if (ck == activeKey || ck in deadAutoSubKeys || ck in triedAutoSubKeys) continue
                if (cand.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) {
                    // Never blindly select another unverified embedded track without loadable cues.
                    continue
                }
                val cues = getParsedCuesForSub(cand)
                if (!SubtitleSyncEngine.isUsableDialogueTrack(cues)) {
                    deadAutoSubKeys.add(ck)
                    continue
                }
                val sample = SubtitleSyncEngine.sampleTextForLanguageCheck(cues)
                if (!SmartSubtitleStore.isStrictEnglishText(sample)) {
                    deadAutoSubKeys.add(ck)
                    triedAutoSubKeys.add(ck)
                    continue
                }
                if (anchorSnapshot.size >= 12) {
                    val corr = SubtitleSyncEngine.correlateCueTimelines(anchorSnapshot, cues)
                    if (corr.hasDrift) {
                        // Still better than an online download if nothing else works.
                        if (driftingFallback == null) driftingFallback = cand
                        continue
                    }
                    if (corr.confident) {
                        chosen = cand
                        chosenOffsetMs = corr.offsetMs
                        break
                    }
                }
                chosen = cand
                break
            }

            // Never fall back blindly to an unverified embedded track that leaves Sync Subs empty.
            val winner = chosen ?: driftingFallback
            if (winner != null) {
                val winnerKey = SmartSubtitleStore.subtitleKey(winner)
                if (winner.origin != SubtitleOrigin.EMBEDDED_IN_VIDEO) {
                    verifiedWorkingSubKeys.add(winnerKey)
                }
                runOnMainThread {
                    if (manualSubtitleOverrideThisSession || !isAdded || !isPlayerActive.get()) return@runOnMainThread
                    autoSyncConfidentDone = false
                    lastDriftCheckPosMs = -1L
                    player.saveData()
                    player.reloadPlayer(ctx)
                    setSubtitles(winner, false)
                    player.handleEvent(CSPlayerEvent.Play)
                    if (chosenOffsetMs != null) {
                        autoSyncConfidentDone = true
                        lastDriftCheckPosMs = player.getPosition() ?: 0L
                        applySyncedSubtitleOffset(chosenOffsetMs, winner, showToast = true, label = "Synced")
                    } else {
                        SmartSubtitleStore.saveShowWinner(ctx, viewModel.currentShowKey(), winner)
                        applyRememberedOffsetIfAny(winner)
                        if (winner.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) {
                            verifyActiveSubtitleOrFailover(winner)
                        }
                        armAudioSyncIfEligible()
                    }
                }
            } else {
                // Every extension/local English subtitle was empty or unusable -> try online providers silently
                runOnMainThread {
                    runOnlineEnglishSubtitleFallbackIfNeeded()
                }
            }
        }
    }

    private suspend fun getParsedCuesForSub(
        sub: SubtitleData,
        embeddedCuesSnapshot: List<SubtitleSyncEngine.CueInterval> = emptyList(),
    ): List<SubtitleSyncEngine.CueInterval> {
        val key = SmartSubtitleStore.subtitleKey(sub)
        parsedCueCache[key]?.let { return it }
        val cues = if (sub.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) {
            if (embeddedCuesSnapshot.isNotEmpty()) embeddedCuesSnapshot else cachedAnchorCues
        } else {
            SubtitleSyncEngine.fetchAndParseSubtitles(sub)
        }
        if (cues.isNotEmpty()) {
            parsedCueCache[key] = cues
        }
        return cues
    }

    /** Online search is the last resort: wait for the video's own subtitles and try those first. */
    private fun runOnlineEnglishSubtitleFallbackIfNeeded() {
        if (onlineSubFallbackDone || onlineWaitJob?.isActive == true) return
        onlineWaitJob = lifecycleScope.launch {
            // No wait when the button asked: the local ones have already been tried.
            if (!forceSmartSubtitles) kotlinx.coroutines.delay(ONLINE_SUB_WAIT_MS)
            var waitedMs = 0L
            while (viewModel.state.loading is Resource.Loading && waitedMs < ONLINE_SUB_MAX_WAIT_MS) {
                kotlinx.coroutines.delay(1_000L)
                waitedMs += 1_000L
            }
            if (manualSubtitleOverrideThisSession || !isAdded || !isPlayerActive.get()) return@launch
            val available = getSmartRankedEnglishSubtitles(viewModel.state.subtitles)
            val hasSyncable = available.any { it.origin != SubtitleOrigin.EMBEDDED_IN_VIDEO }
            if (available.isEmpty() || (forceSmartSubtitles && !hasSyncable)) {
                searchOnlineEnglishSubtitles()
                return@launch
            }
            autoSelectFromSettings()
            (currentSelectedSubtitles ?: player.getCurrentPreferredSubtitle())?.let {
                verifyActiveSubtitleOrFailover(it)
            }
            armAudioSyncIfEligible()
        }
    }

    private fun searchOnlineEnglishSubtitles() {
        val ctx = context ?: return
        if (onlineSubFallbackDone || manualSubtitleOverrideThisSession || !subsProvidersIsActive) return
        if (!smartSubtitlesOn(ctx)) return
        val currentLoadResponse = viewModel.state.generatorState?.response
        val metadata = getMetaData()
        val queryName = metadata.name ?: currentLoadResponse?.name ?: return
        onlineSubFallbackDone = true

        autoSyncJob?.cancel()
        autoSyncJob = viewModel.viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val search = SubtitleSearch(
                query = queryName,
                imdbId = currentLoadResponse?.getImdbId(),
                tmdbId = currentLoadResponse?.getTMDbId()?.toIntOrNull(),
                malId = currentLoadResponse?.getMalId()?.toIntOrNull(),
                aniListId = currentLoadResponse?.getAniListId()?.toIntOrNull(),
                epNumber = metadata.episode,
                seasonNumber = metadata.season,
                lang = "en",
                year = viewModel.currentSubtitleYear.value,
            )

            // Silent background lookup — no error toasts on failure
            val collected = mutableListOf<SubtitleData>()
            subsProviders.toList().amap { provider ->
                val result = Resource.fromResult(provider.search(query = search))
                val entries = (result as? Resource.Success)?.value ?: return@amap emptyList()
                val sortedEntries = entries
                    .sortedBy { entry ->
                        if (SmartSubtitleStore.isSignsOrForced(
                                SubtitleData(
                                    originalName = getName(entry, true),
                                    nameSuffix = "",
                                    url = "",
                                    origin = SubtitleOrigin.URL,
                                    mimeType = "",
                                    headers = emptyMap(),
                                    languageCode = entry.lang,
                                )
                            )
                        ) 1 else 0
                    }
                    .take(6)
                val resolved = mutableListOf<SubtitleData>()
                for (entry in sortedEntries) {
                    if (!isActive || manualSubtitleOverrideThisSession) break
                    val res = provider.resource(entry).getOrNull() ?: continue
                    res.getSubtitles().forEach { subRes ->
                        resolved.add(
                            SubtitleData(
                                originalName = subRes.name ?: getName(entry, true),
                                nameSuffix = "",
                                url = subRes.url,
                                origin = subRes.origin,
                                mimeType = subRes.url.toSubtitleMimeType(),
                                headers = entry.headers,
                                languageCode = entry.lang.ifBlank { "en" },
                            )
                        )
                    }
                }
                resolved
            }.forEach { list -> collected.addAll(list) }

            if (collected.isEmpty() || !isActive || manualSubtitleOverrideThisSession) return@launch

            val ranked = SmartSubtitleStore.rankEnglishSubtitles(
                context = ctx,
                subtitles = collected.filterNot { isSkippedSubtitle(it) },
                videoTitle = getPlayerVideoTitle(),
                videoUrl = currentSelectedLink?.first?.url,
                isNonEnglishAudio = isLikelyNonEnglishAudio(),
                showKey = viewModel.currentShowKey(),
            )
            if (ranked.isEmpty() || !isActive || manualSubtitleOverrideThisSession) return@launch

            // Verify usable dialogue cues, strict English text & Tier 2 anchor alignment
            var chosen: SubtitleData? = null
            var chosenOffsetMs: Long? = null
            val anchor = cachedAnchorCues
            for (cand in ranked.take(6)) {
                if (!isActive || manualSubtitleOverrideThisSession) return@launch
                val ck = SmartSubtitleStore.subtitleKey(cand)
                val cues = getParsedCuesForSub(cand)
                if (!SubtitleSyncEngine.isUsableDialogueTrack(cues)) {
                    deadAutoSubKeys.add(ck)
                    continue
                }
                val sample = SubtitleSyncEngine.sampleTextForLanguageCheck(cues)
                if (!SmartSubtitleStore.isStrictEnglishText(sample)) {
                    deadAutoSubKeys.add(ck)
                    triedAutoSubKeys.add(ck)
                    continue
                }
                if (anchor.size >= 12) {
                    val corr = SubtitleSyncEngine.correlateCueTimelines(anchor, cues)
                    if (corr.hasDrift) {
                        triedAutoSubKeys.add(ck)
                        continue
                    }
                    if (corr.confident) {
                        chosen = cand
                        chosenOffsetMs = corr.offsetMs
                        break
                    }
                }
                if (chosen == null) chosen = cand
            }

            val best = chosen ?: return@launch
            verifiedWorkingSubKeys.add(SmartSubtitleStore.subtitleKey(best))
            runOnMainThread {
                if (manualSubtitleOverrideThisSession || !isAdded || !isPlayerActive.get()) return@runOnMainThread
                val merged = collected.toSet()
                viewModel.addSubtitles(merged)
                player.setActiveSubtitles(viewModel.state.subtitles)
                autoSyncConfidentDone = false
                lastDriftCheckPosMs = -1L
                player.saveData()
                player.reloadPlayer(ctx)
                setSubtitles(best, false)
                player.handleEvent(CSPlayerEvent.Play)
                SmartSubtitleStore.saveShowWinner(ctx, viewModel.currentShowKey(), best)
                if (chosenOffsetMs != null) {
                    autoSyncConfidentDone = true
                    lastDriftCheckPosMs = player.getPosition() ?: 0L
                    applySyncedSubtitleOffset(chosenOffsetMs, best, showToast = true, label = "Synced")
                } else {
                    applyRememberedOffsetIfAny(best)
                    armAudioSyncIfEligible()
                }
            }
        }
    }

    private fun armAudioSyncIfEligible(forceDelayMs: Long = 0L) {
        val ctx = context ?: return
        if (!autoSyncOn(ctx) || manualSubtitleOverrideThisSession || autoSyncConfidentDone) {
            return
        }
        val active = currentSelectedSubtitles ?: player.getCurrentPreferredSubtitle() ?: return
        if (!SmartSubtitleStore.isEnglishSubtitle(active)) return
        if (SmartSubtitleStore.getSavedOffset(ctx, subtitleEpisodeKey(), active) != null) {
            applyRememberedOffsetIfAny(active)
            return
        }
        val cs3 = player as? CS3IPlayer ?: return
        if (cs3.speechEnergyProcessor.isCollecting()) return
        if (forceDelayMs > 0L) {
            autoSyncJob?.cancel()
            autoSyncJob = viewModel.viewModelScope.launch {
                kotlinx.coroutines.delay(forceDelayMs)
                if (!isActive || manualSubtitleOverrideThisSession || autoSyncConfidentDone) return@launch
                val pos = player.getPosition() ?: return@launch
                cs3.speechEnergyProcessor.startWindow(pos, durationSec = 60, driftCheck = false)
            }
        } else {
            val pos = player.getPosition() ?: 0L
            cs3.speechEnergyProcessor.startWindow(pos, durationSec = 60, driftCheck = false)
        }
    }

    private fun maybeTriggerPeriodicDriftCheck(positionMs: Long) {
        if (!autoSyncConfidentDone || manualSubtitleOverrideThisSession) return
        val ctx = context ?: return
        if (!autoSyncOn(ctx)) return
        val cs3 = player as? CS3IPlayer ?: return
        if (cs3.speechEnergyProcessor.isCollecting() || autoSyncJob?.isActive == true) return
        if (lastDriftCheckPosMs >= 0L && positionMs - lastDriftCheckPosMs >= 6L * 60_000L) {
            lastDriftCheckPosMs = positionMs
            cs3.speechEnergyProcessor.startWindow(positionMs, durationSec = 35, driftCheck = true)
        }
    }

    private fun handleSignificantSeekForDrift(newPosMs: Long) {
        if (!autoSyncConfidentDone || manualSubtitleOverrideThisSession) return
        val ctx = context ?: return
        if (!autoSyncOn(ctx)) return
        val cs3 = player as? CS3IPlayer ?: return
        if (autoSyncJob?.isActive == true) return
        lastDriftCheckPosMs = newPosMs
        cs3.speechEnergyProcessor.startWindow(newPosMs, durationSec = 35, driftCheck = true)
    }

    private fun handleAudioSyncWindowReady(
        windowStartMs: Long,
        bins: FloatArray,
        isDriftCheck: Boolean,
    ) {
        runOnMainThread {
            val ctx = context ?: return@runOnMainThread
            if (!::viewModel.isInitialized || manualSubtitleOverrideThisSession || !isAdded || !isPlayerActive.get()) return@runOnMainThread
            if (!autoSyncOn(ctx)) return@runOnMainThread
            val active = currentSelectedSubtitles ?: player.getCurrentPreferredSubtitle() ?: return@runOnMainThread
            if (!SmartSubtitleStore.isEnglishSubtitle(active)) return@runOnMainThread
            val skipStamps = viewModel.state.stamps
            val currentOffsetSnapshot = player.getSubtitleOffset()
            val embeddedCuesSnapshot = if (active.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) {
                SubtitleSyncEngine.fromPlayerCues(player.getSubtitleCues())
            } else {
                emptyList()
            }
            val rankedSnapshot = if (!isDriftCheck) {
                getSmartRankedEnglishSubtitles(viewModel.state.subtitles)
            } else {
                emptyList()
            }

            autoSyncJob?.cancel()
            autoSyncJob = viewModel.viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                if (isDriftCheck) {
                    val cues = getParsedCuesForSub(active, embeddedCuesSnapshot)
                    if (cues.isEmpty() || !isActive || manualSubtitleOverrideThisSession) return@launch
                    val res = SubtitleSyncEngine.correlateAudioWithCues(
                        rawAudioBins = bins,
                        windowStartMs = windowStartMs,
                        candidateCues = cues,
                        skipStamps = skipStamps,
                    )
                    if (res.confident && isActive && !manualSubtitleOverrideThisSession) {
                        if (kotlin.math.abs(res.offsetMs - currentOffsetSnapshot) >= SubtitleSyncEngine.DRIFT_THRESHOLD_MS) {
                            runOnMainThread {
                                if (manualSubtitleOverrideThisSession || !isAdded || !isPlayerActive.get()) return@runOnMainThread
                                applySyncedSubtitleOffset(res.offsetMs, active, showToast = true, label = "Re-synced")
                            }
                        }
                    }
                    return@launch
                }

                // Initial sync pass: score active English sub (if it has cues) + up to 6 untried loadable English candidates
                val activeKey = SmartSubtitleStore.subtitleKey(active)
                val activeCues = getParsedCuesForSub(active, embeddedCuesSnapshot)
                val activeWorks = SubtitleSyncEngine.isUsableDialogueTrack(activeCues)
                val hasExternalBackup = rankedSnapshot.any {
                    it.origin != SubtitleOrigin.EMBEDDED_IN_VIDEO &&
                        SmartSubtitleStore.subtitleKey(it) != activeKey &&
                        SmartSubtitleStore.subtitleKey(it) !in triedAutoSubKeys &&
                        SmartSubtitleStore.subtitleKey(it) !in deadAutoSubKeys
                }
                if (!SubtitleSyncEngine.isBitmapSubtitleMime(active.mimeType) &&
                    !activeWorks &&
                    embeddedCuesSnapshot.isEmpty() &&
                    !hasExternalBackup &&
                    !forceSmartSubtitles
                ) {
                    runOnMainThread {
                        if (!manualSubtitleOverrideThisSession && isAdded && isPlayerActive.get()) {
                            verifyActiveSubtitleOrFailover(active)
                        }
                    }
                    return@launch
                }
                val candidates = mutableListOf<Pair<SubtitleData, List<SubtitleSyncEngine.CueInterval>>>()
                if (activeWorks) {
                    candidates.add(active to activeCues)
                }
                val activeRes = if (activeCues.isNotEmpty()) {
                    SubtitleSyncEngine.correlateAudioWithCues(bins, windowStartMs, activeCues, skipStamps)
                } else null

                if (activeRes?.confident != true && (!activeWorks || forceSmartSubtitles)) {
                    val orderedCandidates = rankedSnapshot.sortedBy {
                        if (it.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) 1 else 0
                    }
                    val maxCandidates = if (forceSmartSubtitles) 6 else 4
                    for (cand in orderedCandidates) {
                        if (candidates.size >= maxCandidates) break
                        if (cand.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) continue
                        val ck = SmartSubtitleStore.subtitleKey(cand)
                        if (ck == activeKey || ck in triedAutoSubKeys || ck in deadAutoSubKeys) continue
                        val cues = getParsedCuesForSub(cand)
                        if (!SubtitleSyncEngine.isUsableDialogueTrack(cues)) {
                            deadAutoSubKeys.add(ck)
                            continue
                        }
                        if (!SmartSubtitleStore.isStrictEnglishText(SubtitleSyncEngine.sampleTextForLanguageCheck(cues))) {
                            deadAutoSubKeys.add(ck)
                            triedAutoSubKeys.add(ck)
                            continue
                        }
                        candidates.add(cand to cues)
                    }
                }

                var bestSub: SubtitleData? = null
                var bestRes: SubtitleSyncEngine.SyncResult? = null
                for ((cand, cues) in candidates) {
                    if (!isActive || manualSubtitleOverrideThisSession) return@launch
                    if (cues.isEmpty()) continue
                    val res = if (cand === active && activeRes != null) {
                        activeRes
                    } else {
                        SubtitleSyncEngine.correlateAudioWithCues(bins, windowStartMs, cues, skipStamps)
                    }
                    if (res.confident && (bestRes == null || res.normalizedScore > bestRes.normalizedScore)) {
                        bestSub = cand
                        bestRes = res
                    }
                }

                if (bestSub != null && bestRes != null && isActive && !manualSubtitleOverrideThisSession) {
                    val winSub = bestSub
                    val winOffset = bestRes.offsetMs
                    runOnMainThread {
                        if (manualSubtitleOverrideThisSession || !isAdded || !isPlayerActive.get()) return@runOnMainThread
                        autoSyncConfidentDone = true
                        lastDriftCheckPosMs = windowStartMs + (bins.size * SubtitleSyncEngine.BIN_MS)
                        val changedSub = SmartSubtitleStore.subtitleKey(winSub) != activeKey
                        if (changedSub) {
                            player.saveData()
                            player.reloadPlayer(ctx)
                            setSubtitles(winSub, false)
                        }
                        applySyncedSubtitleOffset(winOffset, winSub, showToast = true, label = "Synced")
                    }
                } else if (autoSyncRetries < 2 && isActive && !manualSubtitleOverrideThisSession) {
                    autoSyncRetries++
                    runOnMainThread {
                        armAudioSyncIfEligible(forceDelayMs = 15_000L)
                    }
                }
            }
        }
    }

    private fun getHeaderName(): String? {
        return when (val meta = currentMeta) {
            is ResultEpisode -> meta.headerName
            is ExtractorUri -> meta.headerName
            else -> null
        }
    }

    private fun getPlayerVideoTitle(): String {
        var headerName: String? = null
        var subName: String? = null
        var episode: Int? = null
        var season: Int? = null
        var tvType: TvType? = null

        when (val meta = currentMeta) {
            is ResultEpisode -> {
                headerName = meta.headerName
                subName = meta.name
                episode = meta.episode
                season = meta.season
                tvType = meta.tvType
            }

            is ExtractorUri -> {
                headerName = meta.headerName
                subName = meta.name
                episode = meta.episode
                season = meta.season
                tvType = meta.tvType
            }
        }
        context?.let { ctx ->
            //Generate video title
            val playerVideoTitle = if (headerName != null) {
                (headerName + if (tvType.isEpisodeBased() && episode != null) if (season == null) " - ${
                    ctx.getString(
                        R.string.episode
                    )
                } $episode"
                else " \"${ctx.getString(R.string.season_short)}${season}:${
                    ctx.getString(
                        R.string.episode_short
                    )
                }${episode}\""
                else "") + if (subName.isNullOrBlank() || subName == headerName) "" else " - $subName"
            } else {
                ""
            }
            return playerVideoTitle
        }
        return ""
    }

    fun setTitle() {
        var playerVideoTitle = getPlayerVideoTitle()

        //Hide title, if set in setting
        if (limitTitle < 0) {
            playerBinding?.playerVideoTitle?.visibility = View.GONE
        } else {
            //Truncate video title if it exceeds limit
            val differenceInLength = playerVideoTitle.length - limitTitle
            val margin = 3 //If the difference is smaller than or equal to this value, ignore it
            if (limitTitle > 0 && differenceInLength > margin) {
                playerVideoTitle = playerVideoTitle.substring(0, limitTitle - 1) + "..."
            }
        }
        val isFiller: Boolean? = (currentMeta as? ResultEpisode)?.isFiller

        playerBinding?.playerEpisodeFillerHolder?.isVisible = isFiller ?: false
        playerBinding?.playerVideoTitle?.text = playerVideoTitle
        playerBinding?.offlinePin?.isVisible = viewModel.generator is DownloadFileGenerator
    }

    fun setPlayerDimen(widthHeight: Pair<Int, Int>?) {
        val resolution = widthHeight?.let { "${it.first}x${it.second}" }
        val name = currentSelectedLink?.first?.name ?: currentSelectedLink?.second?.name
        val title = getHeaderName()

        val result = listOfNotNull(
            title?.takeIf { showTitle && it.isNotBlank() },
            name?.takeIf { showName && it.isNotBlank() },
            resolution?.takeIf { showResolution && it.isNotBlank() },
        ).joinToString(" - ")

        playerBinding?.playerVideoTitleRez?.apply {
            text = result
            isVisible = result.isNotBlank()
        }
    }


    private fun videoCodecName(mime: String?): String? {
        val m = mime?.lowercase() ?: return null
        return when {
            m.contains("avc") || m.contains("h264") -> "AVC"
            m.contains("hevc") || m.contains("h265") -> "HEVC"
            m.contains("av1") -> "AV1"
            m.contains("vp9") -> "VP9"
            m.contains("vp8") -> "VP8"
            "/" in m -> m.substringAfter("/").uppercase()
            else -> m.uppercase()
        }
    }

    private fun audioCodecName(mime: String?): String {
        val m = mime?.lowercase()?.trim().orEmpty()
        if (m.isBlank()) return ""
        return when {
            m.contains("eac3-joc") -> "Dolby Atmos"
            m.contains("truehd") -> "TrueHD"
            m.contains("eac3") -> "E-AC3"
            m.contains("ac-3") || m.contains("ac3") -> "AC3"
            m.contains("aac") || m.contains("mp4a") -> "AAC"
            m.contains("opus") -> "Opus"
            m.contains("vorbis") -> "Vorbis"
            m.contains("mp3") -> "MP3"
            m.contains("flac") -> "FLAC"
            m.contains("dts") -> "DTS"
            m.contains("pcm") -> "PCM"
            m.contains("alac") -> "ALAC"
            m.contains("amr") -> "AMR"
            m.contains("/") -> m.substringAfter("/").uppercase().takeIf { it.isNotBlank() } ?: ""
            else -> ""
        }
    }

    private fun updatePlayerInfo() {
        val tracks = player.getVideoTracks()

        val videoTrack = tracks.currentVideoTrack
        val audioTrack = tracks.currentAudioTrack

        val ctx = context ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        showMediaInfo = prefs.getBoolean(ctx.getString(R.string.show_media_info_key), false)

        val videoCodec = videoCodecName(videoTrack?.sampleMimeType)
        val audioCodec = audioCodecName(audioTrack?.sampleMimeType)
        val languageName = fromTagToLanguageName(audioTrack?.language)
        val label = audioTrack?.label

        val channelCount = audioTrack?.channelCount

        val channels = when {
            // May be below 1 or null when unknown
            channelCount == null || channelCount <= 0 -> ""
            channelCount == 1 -> "Mono"
            channelCount == 2 -> "Stereo"
            channelCount == 6 -> "5.1"
            channelCount == 8 -> "7.1"
            else -> "${channelCount}ch"
        }

        val language = languageName?.takeIf { it.isNotBlank() }?.let { lang ->
            label?.takeIf { it.isNotBlank() && !it.equals(lang, true) }
                ?.let { lang }
                ?: lang
        } ?: label?.takeIf { it.isNotBlank() }

        val stats = arrayOf(
            videoCodec,
            language,
            channels,
            audioCodec
        ).filter { !it.isNullOrBlank() }.joinToString(" • ")

        playerBinding?.playerVideoInfo?.apply {
            text = stats
            isVisible = showMediaInfo && stats.isNotBlank()
        }
    }

    override fun playerDimensionsLoaded(width: Int, height: Int) {
        super.playerDimensionsLoaded(width, height)
        setPlayerDimen(width to height)
    }

    private fun unwrapBundle(savedInstanceState: Bundle?) {
        Log.i(TAG, "unwrapBundle = $savedInstanceState")
        savedInstanceState?.let { bundle ->
            sync.addSyncs(bundle.getSafeSerializable<HashMap<String, String>>("syncData"))
        }
    }

    /**
     * This is used instead of layout-television to follow the
     * settings and some TV devices are not classified as TV
     * for some reason.
     */
    override fun pickLayout(): Int =
        if (isLayout(TV or EMULATOR)) R.layout.fragment_player_tv else R.layout.fragment_player

    var skipAnimator: ValueAnimator? = null
    var skipIndex = 0
    private var autoSkipJob: Job? = null

    /**
     * Timestamp the user declined by interacting with the player during its
     * countdown. Never auto-skip it again.
     */
    private var declinedTimestamp: VideoSkipStamp? = null

    private fun isAutoSkipEnabled(timestamp: VideoSkipStamp): Boolean {
        val ctx = context ?: return false
        val playerSettings = AppSettings(ctx).player

        if (!playerSettings.autoSkipEnabled.get()) return false

        // The user can select which skip types are automatically skipped
        return timestamp.timestamp.type in playerSettings.autoSkipTypes.get()
    }

    private fun getAutoSkipCountdownSeconds(): Int {
        val ctx = context ?: return DEFAULT_AUTO_SKIP_COUNTDOWN_SECONDS
        return AppSettings(ctx).player.autoSkipCountdown.get()
    }

    private fun cancelAutoSkipCountdown() {
        autoSkipJob?.cancel()
        autoSkipJob = null
    }

    private var hideSkipButtonRunnable: Runnable? = null

    private fun scheduleHideSkipButton(delayMs: Long) {
        cancelHideSkipButton()
        val runnable = Runnable {
            displayTimeStamp(false)
        }
        hideSkipButtonRunnable = runnable
        playerBinding?.skipChapterButton?.postDelayed(runnable, delayMs)
    }

    private fun cancelHideSkipButton() {
        hideSkipButtonRunnable?.let {
            playerBinding?.skipChapterButton?.removeCallbacks(it)
        }
        hideSkipButtonRunnable = null
    }

    /** Instantly hides the skip button and clears all state related to it */
    private fun resetSkipButton() {
        cancelHideSkipButton()
        cancelAutoSkipCountdown()
        shownTimestamp = null
        declinedTimestamp = null
        skipIndex++
        timestampShowState = false
        // Remove the listeners first, as cancel() would invoke onEnd and move the focus
        skipAnimator?.removeAllListeners()
        skipAnimator?.cancel()
        skipAnimator = null
        playerBinding?.skipChapterButton?.isVisible = false
    }

    private fun startAutoSkipCountdown(timestamp: VideoSkipStamp, currentIndex: Int): Boolean {
        cancelAutoSkipCountdown()
        if (!isAutoSkipEnabled(timestamp)) return false
        if (timestamp == declinedTimestamp) return false
        if (currentPlayerStatus == CSPlayerLoading.IsPaused) return false
        declinedTimestamp = null

        val countdownSeconds = getAutoSkipCountdownSeconds()
        autoSkipJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                yield()
                for (secondsRemaining in countdownSeconds downTo 1) {
                    if (skipIndex != currentIndex) return@launch
                    if (currentPlayerStatus == CSPlayerLoading.IsPaused) {
                        cancelAutoSkipCountdown()
                        declinedTimestamp = shownTimestamp
                        scheduleHideSkipButton(4000L)
                        return@launch
                    }

                    playerBinding?.skipChapterButton?.setText(
                        txt(
                            R.string.skip_chapter_countdown_format,
                            timestamp.uiText,
                            secondsRemaining
                        )
                    )
                    delay(1000.milliseconds)
                }

                if (skipIndex == currentIndex && currentPlayerStatus != CSPlayerLoading.IsPaused) {
                    player.handleEvent(CSPlayerEvent.SkipCurrentChapter)
                }

                if (skipIndex == currentIndex) {
                    displayTimeStamp(false)
                }
            } finally {
                // Restore the plain label no matter how the countdown ended
                // (fired, cancelled or replaced by a new timestamp)
                if (skipIndex == currentIndex && timestampShowState) {
                    playerBinding?.skipChapterButton?.setText(timestamp.uiText)
                }
            }
        }
        return true
    }

    override fun onPlayerInteraction() {
        // The user wants manual control: stop the countdown and decline
        // the currently shown timestamp if the countdown was active
        if (autoSkipJob?.isActive == true) {
            declinedTimestamp = shownTimestamp
            cancelAutoSkipCountdown()
            scheduleHideSkipButton(4000L)
        }
    }

    private fun displayTimeStamp(show: Boolean) {
        if (timestampShowState == show) return
        skipIndex++
        timestampShowState = show
        playerBinding?.skipChapterButton?.apply {
            val showWidth = 170.toPx
            val noShowWidth = 10.toPx
            //if((show && width == showWidth) || (!show && width == noShowWidth)) {
            //    return
            //}
            val to = if (show) showWidth else noShowWidth
            val from = if (!show) showWidth else noShowWidth

            skipAnimator?.cancel()
            isVisible = true

            /** Focus instantly to make the focus color appear instantly */
            if (show && !isShowing) {
                // Automatically request focus if the menu is not opened
                playerBinding?.skipChapterButton?.requestFocus()
            }

            // just in case
            val lay = layoutParams
            lay.width = from
            layoutParams = lay
            skipAnimator = ValueAnimator.ofInt(
                from, to
            ).apply {
                addListener(onEnd = {
                    if (!show) {
                        playerBinding?.skipChapterButton?.isVisible = false
                        if (!isShowing) {
                            // Automatically return focus to play pause
                            playerBinding?.playerPausePlay?.requestFocus()
                        }
                    }
                })
                addUpdateListener { valueAnimator ->
                    val value = valueAnimator.animatedValue as Int
                    val layoutParams: ViewGroup.LayoutParams = layoutParams
                    layoutParams.width = value
                    setLayoutParams(layoutParams)
                }
                duration = 500
                start()
            }
        }
    }

    override fun onTimestampSkipped(timestamp: VideoSkipStamp) {
        cancelHideSkipButton()
        cancelAutoSkipCountdown()
        displayTimeStamp(false)
        shownTimestamp = null
        declinedTimestamp = null
    }

    /** Timestamp currently shown on the skip button */
    private var shownTimestamp: VideoSkipStamp? = null

    override fun onTimestamp(timestamp: VideoSkipStamp?) {
        if (timestamp != null) {
            // The player re-invokes the current timestamp on seeks and
            // buffering transitions, so ignore it while the skip button is
            // already showing it, otherwise the countdown restarts endlessly
            if (timestamp == shownTimestamp && timestampShowState) return

            cancelHideSkipButton()
            shownTimestamp = timestamp
            playerBinding?.skipChapterButton?.setText(timestamp.uiText)
            displayTimeStamp(true)
            val currentIndex = skipIndex

            val started = startAutoSkipCountdown(timestamp, currentIndex)
            if (!started) {
                scheduleHideSkipButton(6000L)
            }
        } else {
            cancelHideSkipButton()
            shownTimestamp = null
            declinedTimestamp = null
            cancelAutoSkipCountdown()
            displayTimeStamp(false)
        }
    }

    override fun isThereEpisodes(): Boolean {
        // Checks if there is a second episode of type ResultEpisode
        // => There exists more than 1 episode, and they are all ResultEpisode
        return viewModel.state.generatorState?.allMeta?.getOrNull(1) as? ResultEpisode != null
    }

    override fun showEpisodesOverlay() {
        onPlayerInteraction()
        try {
            playerBinding?.apply {
                playerEpisodeList.setRecycledViewPool(EpisodeAdapter.sharedPool)
                playerEpisodeList.adapter = EpisodeAdapter(
                    false,
                    { episodeClick ->
                        if (episodeClick.action == ACTION_CLICK_DEFAULT) {
                            isNextEpisode = false
                            releasePlayer()
                            playerEpisodeOverlay.isGone = true
                            episodeClick.position?.let { viewModel.loadThisEpisode(it) }
                        }
                    },
                    { downloadClickEvent ->
                        DownloadButtonSetup.handleDownloadClick(downloadClickEvent)
                    }
                )
                playerEpisodeList.setLinearListLayout(
                    isHorizontal = false,
                    nextUp = FOCUS_SELF,
                    nextDown = FOCUS_SELF,
                    nextRight = FOCUS_SELF,
                )
                val episodes = allMeta ?: emptyList()
                (playerEpisodeList.adapter as? EpisodeAdapter)?.submitList(episodes)

                // Scroll to current episode
                viewModel.state.generatorState?.index?.let { index ->
                    playerEpisodeList.scrollToPosition(index)
                    // Ensure focus on tv
                    if (isLayout(TV)) {
                        playerEpisodeList.post {
                            val viewHolder =
                                playerEpisodeList.findViewHolderForAdapterPosition(index)
                            viewHolder?.itemView?.requestFocus()
                            viewHolder?.itemView?.let { itemView ->
                                itemView.isFocusableInTouchMode = true
                                itemView.requestFocus()
                            }
                        }
                    }
                }

                // update overlay season title
                var lastTopIndex = -1
                playerEpisodeList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                        val layoutManager =
                            recyclerView.layoutManager as? LinearLayoutManager ?: return
                        val topIndex = layoutManager.findFirstCompletelyVisibleItemPosition()
                        if (topIndex != RecyclerView.NO_POSITION && topIndex != lastTopIndex) {
                            @Suppress("AssignedValueIsNeverRead")
                            lastTopIndex = topIndex
                            val topItem = episodes.getOrNull(topIndex)
                            topItem?.let {
                                playerEpisodeOverlayTitle.setText(
                                    ResultViewModel2.seasonToTxt(
                                        topItem.seasonData,
                                        topItem.seasonIndex
                                    )
                                )
                            }
                        }
                    }
                })
            }
        } catch (e: Exception) {
            logError(e)
        }
    }

    @MainThread
    fun releasePlayer() {
        cancelAutoStart()
        smartRaceJob?.cancel()
        smartRaceJob = null
        qualityUpgradeJob?.cancel()
        qualityUpgradeJob = null
        qualityUpgradeCandidate = null
        attemptedStallFailoverUrls.clear()
        attemptedLanguageRescueUrls.clear()
        dismissedUpgradeUrls.clear()
        hideQualityUpgradePill(animate = false)
        player.release()
        resetSkipButton()
        lastRecordedPosition = 0L
        currentSelectedSubtitles = null
        currentSelectedLink = null
        pendingBackgroundRefresh = false
        awaitingCachedPlayback = false
        attemptedExpiredLinkRefresh = false
        attemptedEarly401Refresh = false
        cancelHedgedSwapTimer()
        resetSmartSubtitleSession()
        com.lagradost.cloudstream3.ui.settings.sources.StreamPrefetcher.cancelAll()
        verifiedRunnerUps.clear()
        sessionStalledCdns.clear()
        sessionExcludedKeys.clear()
        playTapElapsedMs = 0L
        attemptedPatientStallRetry = false
        checkedResolutionForUrl = null
        checkedResolutionWidth = 0
        checkedResolutionHeight = 0
        resolutionUpgradeJob?.cancel()
        notifiedStillSearching = false
        isPlayerActive.set(false)
        binding?.overlayLoadingSkipButton?.isVisible = false
        binding?.playerLoadingOverlay?.isVisible = true
        viewModel.modifyState { setError(emptyList()) }
        uiReset()
    }

    fun exitPlayer() {
        clearSessionCache()
        playerHostView?.exitFullscreen()
        player.release()
        // Skips this screen's own back handler, which would open the mini player again.
        activity?.popCurrentPage(backCallbackId)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val currentUuid = if (::viewModel.isInitialized) {
            viewModel.sessionUuid ?: arguments?.getString("uuid")
        } else {
            arguments?.getString("uuid")
        }
        if (currentUuid != null) {
            outState.putString("uuid", currentUuid)
        }
        if (::viewModel.isInitialized) {
            outState.putInt("index", viewModel.episodeIndex)
            val pos = player.getPosition()?.takeIf { it > 0L }
                ?: lastRecordedPosition.takeIf { it > 0L }
                ?: viewModel.savedPositionMs
            if (pos > 0L) {
                outState.putLong("saved_position", pos)
            }
            outState.putBoolean("was_playing", player.getIsPlaying())
        }
        persistSession(sync = true)
        super.onSaveInstanceState(outState)
    }

    override fun onBindingCreated(binding: FragmentPlayerBinding, savedInstanceState: Bundle?) {
        handedToMiniPlayer = false
        val handedOff = MiniPlayer.takePendingExpand()
        if (handedOff != null) {
            player = handedOff.player
        } else {
            // Only one video at a time.
            MiniPlayer.close()
        }
        viewModel = ViewModelProvider(this)[PlayerGeneratorViewModel::class.java]
        sync = ViewModelProvider(this)[SyncViewModel::class.java]

        val uuid = savedInstanceState?.getString("uuid") ?: arguments?.getString("uuid")
        val argIndex = if (savedInstanceState?.containsKey("index") == true) {
            savedInstanceState.getInt("index")
        } else {
            arguments?.getInt("index")
        }
        val savedPos = savedInstanceState?.getLong("saved_position", 0L) ?: 0L

        var generator = uuid?.let { generators[it] } ?: viewModel.generator
        var index = argIndex
        var restoredSnapshot: PlayerSessionCache.PlayerSessionSnapshot? = null
        var restoredLinks: Set<VideoLink> = emptySet()
        var restoredSubtitles: Set<SubtitleData> = emptySet()
        var restoredSelectedLink: VideoLink? = null

        if (generator == null && uuid != null) {
            context?.let { ctx ->
                val snapshot = PlayerSessionCache.load(ctx, expectedUuid = uuid)
                if (snapshot != null) {
                    restoredSnapshot = snapshot
                    val sessionLinks = snapshot.links.map { it.toVideoLink() }
                    val ep = snapshot.episodes.getOrNull(snapshot.episodeIndex)
                    val diskLinks = ep?.let {
                        VideoLinksDiskCache.load(ctx, it.apiName, it.id)?.links?.map { cached ->
                            cached.toExtractorLink() to null
                        }
                    }.orEmpty()
                    val combined = linkedMapOf<String, VideoLink>()
                    (sessionLinks + diskLinks).forEach { candidate ->
                        val key = candidate.first?.let { "${it.source}|${it.name}|${it.url}" }
                            ?: candidate.second?.uri?.toString()
                            ?: return@forEach
                        combined.putIfAbsent(key, candidate)
                    }
                    val rawSelected = snapshot.selectedLink?.toVideoLink()
                    if (rawSelected != null) {
                        val selKey = rawSelected.first?.let { "${it.source}|${it.name}|${it.url}" }
                            ?: rawSelected.second?.uri?.toString()
                        if (selKey != null) {
                            restoredSelectedLink = combined.getOrPut(selKey) { rawSelected }
                        } else {
                            restoredSelectedLink = rawSelected
                        }
                    }
                    restoredLinks = combined.values.toSet()
                    val diskSubs = ep?.let {
                        VideoLinksDiskCache.load(ctx, it.apiName, it.id)?.subtitles
                    }.orEmpty()
                    restoredSubtitles = (snapshot.subtitles + diskSubs).toSet()
                    val rebuilt = PlayerSessionCache.buildRestoredGenerator(
                        snapshot = snapshot,
                        links = restoredLinks,
                        subtitles = restoredSubtitles,
                    )
                    generators[uuid] = rebuilt
                    generator = rebuilt
                    index = snapshot.episodeIndex
                }
            }
        }

        com.lagradost.cloudstream3.services.PlayerKeepAliveService.onCloseRequested = {
            activity?.runOnUiThread { exitPlayer() }
        }

        unwrapBundle(savedInstanceState)
        unwrapBundle(arguments)

        super.onBindingCreated(binding, savedInstanceState)

        // Avoid showing no links found
        val activeGenerator = generator
        val activeIndex = index
        if (activeGenerator == null || activeIndex == null) {
            exitPlayer()
            return
        }
        viewModel.sessionUuid = uuid

        val snapshotToRestore = restoredSnapshot
        if (handedOff != null) {
            val mergedLinks = handedOff.links.ifEmpty {
                listOfNotNull(handedOff.currentLink).toSet()
            }
            viewModel.restoreCachedState(
                newGenerator = activeGenerator,
                index = activeIndex,
                cachedLinks = mergedLinks,
                cachedSubtitles = handedOff.subtitles,
            )
            val livePos = handedOff.player.getPosition()?.takeIf { it > 0L } ?: 0L
            viewModel.savedPositionMs = livePos
            viewModel.savedWasPlaying = handedOff.player.getIsPlaying()
            viewModel.activeSelectedLink = handedOff.currentLink
            viewModel.activeSelectedSubtitle = handedOff.selectedSubtitle
            currentSelectedLink = handedOff.currentLink
            currentSelectedSubtitles = handedOff.selectedSubtitle
            lastRecordedPosition = livePos
        } else if (snapshotToRestore != null) {
            viewModel.restoreCachedState(
                newGenerator = activeGenerator,
                index = activeIndex,
                cachedLinks = restoredLinks,
                cachedSubtitles = restoredSubtitles,
            )
            val resumePos = snapshotToRestore.positionMs.takeIf { it > 0L } ?: savedPos
            viewModel.savedPositionMs = resumePos
            viewModel.savedWasPlaying = false
            viewModel.activeSelectedLink = restoredSelectedLink
            viewModel.activeSelectedSubtitle = snapshotToRestore.selectedSubtitle
            currentSelectedLink = restoredSelectedLink
            currentSelectedSubtitles = snapshotToRestore.selectedSubtitle
            lastRecordedPosition = resumePos
        } else {
            viewModel.attachGenerator(activeGenerator, activeIndex)
        }

        context?.let { ctx ->
            val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)
            showName = settingsManager.getBoolean(ctx.getString(R.string.show_name_key), true)
            showResolution =
                settingsManager.getBoolean(ctx.getString(R.string.show_resolution_key), true)
            showMediaInfo =
                settingsManager.getBoolean(ctx.getString(R.string.show_media_info_key), false)
            limitTitle = settingsManager.getInt(ctx.getString(R.string.prefer_title_limit_key), 0)
            updateForcedEncoding(ctx)
            viewModel.filterSubByLang =
                settingsManager.getBoolean(getString(R.string.filter_sub_lang_key), false)
            if (viewModel.filterSubByLang) {
                val langFromPrefMedia = settingsManager.getStringSet(
                    this.getString(R.string.provider_lang_key), mutableSetOf("en")
                )
                viewModel.langFilterList = langFromPrefMedia?.mapNotNull {
                    fromTagToEnglishLanguageName(it)?.lowercase() ?: return@mapNotNull null
                } ?: listOf()
            }

            // Set up TV clock visibility
            if (isLayout(TV)) {
                val showTvClock =
                    settingsManager.getBoolean(ctx.getString(R.string.tv_layout_clock_key), false)
                playerBinding?.playerVideoClock?.isVisible = showTvClock
            } else {
                playerBinding?.playerVideoClock?.isVisible = false
            }
        }

        unwrapBundle(savedInstanceState)
        unwrapBundle(arguments)

        sync.updateUserData()

        preferredAutoSelectSubtitles = getAutoSelectLanguageTagIETF()

        val selectedLink = currentSelectedLink ?: viewModel.activeSelectedLink
        if (handedOff != null) {
            // Live player handed straight back from MiniPlayer / PiP: attach with zero reload.
            isPlayerActive.set(true)
            binding.playerLoadingOverlay.isVisible = false
            binding.overlayLoadingSkipButton.isVisible = false
            playerView?.player = handedOff.player.currentExoPlayer
            val liveStatus = when {
                handedOff.player.getIsPlaying() -> CSPlayerLoading.IsPlaying
                handedOff.buffering -> CSPlayerLoading.IsBuffering
                else -> CSPlayerLoading.IsPaused
            }
            currentPlayerStatus = liveStatus
            playerHostView?.updateIsPlaying(liveStatus, liveStatus)
            val isTorrent = handedOff.currentLink?.first?.type == ExtractorLinkType.MAGNET ||
                handedOff.currentLink?.first?.type == ExtractorLinkType.TORRENT
            playerBinding?.downloadHeader?.isVisible = false
            playerBinding?.downloadHeaderToggle?.isVisible = isTorrent
            if (!isLayout(PHONE)) {
                playerBinding?.downloadBothHeader?.isVisible = isTorrent
            }
            setTitle()
            handedOff.player.getAspectRatio()?.let { ratio ->
                setPlayerDimen(ratio.numerator to ratio.denominator)
            }
            showPlayerMetadata()
            playerStatusChanged()
        } else if (selectedLink == null) {
            viewModel.loadLinks()
        } else {
            // Restored from ViewModel or PlayerSessionCache: resume right on the cached
            // frame and link without re-fetching links.
            val resumePos = (viewModel.savedPositionMs.takeIf { it > 0L } ?: savedPos)
                .takeIf { it > 0L }
            loadLink(
                link = selectedLink,
                sameEpisode = true,
                explicitStartPosition = resumePos,
            )
            showPlayerMetadata()
        }

        com.lagradost.cloudstream3.utils.BounceAnimations.run {
            binding.overlayLoadingSkipButton.attachBounceOnTouch(0.92f)
            binding.playerLoadingGoBack.attachBounceOnTouch(0.88f)
        }
        binding.overlayLoadingSkipButton.setOnClickListener {
            com.lagradost.cloudstream4.haptics.AppHapticsState.let { state ->
                if (state.enabled) {
                    androidx.core.view.ViewCompat.performHapticFeedback(
                        it,
                        androidx.core.view.HapticFeedbackConstantsCompat.CONFIRM,
                    )
                }
            }
            // Mark as "success" early
            viewModel.modifyState {
                copy(loading = Resource.Success(Unit))
            }
        }

        binding.playerLoadingGoBack.setOnClickListener {
            minimizeToMiniPlayer()
            exitPlayer()
        }

        playerBinding?.downloadHeader?.setOnClickListener {
            it?.isVisible = false
        }

        playerBinding?.downloadHeaderToggle?.setOnClickListener {
            playerBinding?.downloadHeader?.let {
                it.isVisible = !it.isVisible
            }
        }

        observe(viewModel.currentStamps) { (stamps, instance) ->
            if (instance != viewModel.state.instance) return@observe // Outdated observe
            player.addTimeStamps(stamps)
        }

        observe(viewModel.currentSubtitles) { (subtitles, instance) ->
            if (instance != viewModel.state.instance) return@observe // Outdated observe
            player.setActiveSubtitles(subtitles)

            // If the file is downloaded then do not select auto select the subtitles
            // Downloaded subtitles cannot be selected immediately after loading since
            // player.getCurrentPreferredSubtitle() cannot fetch data from non-loaded subtitles
            // Resulting in unselecting the downloaded subtitle
            if (currentSelectedSubtitles == null &&
                subtitles.lastOrNull()?.origin != SubtitleOrigin.DOWNLOADED_FILE
            ) {
                autoSelectSubtitles()
            }
        }
        observe(viewModel.loadingLinks) { (loading, instance) ->
            if (instance != viewModel.state.instance) return@observe // Outdated observe

            when (loading) {
                is Resource.Loading -> {
                    if (!isPlayerActive.get()) {
                        releasePlayer()
                        if (playTapElapsedMs == 0L) {
                            playTapElapsedMs = android.os.SystemClock.elapsedRealtime()
                        }
                    }
                }

                is Resource.Success -> {
                    // provider returned false
                    //if (it.value != true) {
                    //    showToast(activity, R.string.unexpected_error, Toast.LENGTH_SHORT)
                    //}
                    startPlayer()
                }

                is Resource.Failure -> {
                    showToast(loading.errorString, Toast.LENGTH_LONG)
                    startPlayer()
                }
            }
        }

        observe(viewModel.currentLinks) { (_, instance) ->
            if (instance != viewModel.state.instance) return@observe // Outdated observe
            if (isPlayerActive.get() && !pendingBackgroundRefresh) return@observe

            val apiName = viewModel.currentApiName()
            if (pendingBackgroundRefresh) {
                val sortedLinks = viewModel.state.sortLinks(apiName)
                val errored = viewModel.state.erroredLinks
                val fresh = sortedLinks.firstOrNull {
                    it.shouldUseLink && it.link !in errored
                }
                if (fresh != null) {
                    pendingBackgroundRefresh = false
                    val resumePos = pendingExpiredReloadPositionMs
                    pendingExpiredReloadPositionMs = null
                    loadLink(
                        link = fresh.link,
                        sameEpisode = true,
                        explicitStartPosition = resumePos,
                        explicitAutoPlay = true,
                    )
                    return@observe
                }
            }

            val ctx = context
            val contentBucket = viewModel.currentContentBucket()
            val audioLangMode = if (ctx != null) {
                com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.getAudioLanguageMode(ctx)
            } else {
                com.lagradost.cloudstream3.ui.settings.sources.AudioLanguageMode.ENGLISH_PRIORITY
            }
            val filterNonEnglish = audioLangMode != com.lagradost.cloudstream3.ui.settings.sources.AudioLanguageMode.ANY
            val allLinks = viewModel.state.links

            // Single O(N) pass with zero sorting or list allocations on the main thread.
            var usableLinks = 0
            var atLeast1080Count = 0
            var hasHealthy4k = false
            var hasHealthyTopQ = false
            for (item in allLinks) {
                val ext = item.first
                if (ext == null) {
                    usableLinks++
                    continue
                }
                if (com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isLinkBlocked(ctx, apiName, ext)) {
                    continue
                }
                usableLinks++
                if (ctx == null) continue
                val is1080Plus = ext.quality <= 0 || ext.quality >= com.lagradost.cloudstream3.utils.Qualities.P1080.value
                if (!is1080Plus) continue
                val is4k = ext.quality >= com.lagradost.cloudstream3.utils.Qualities.P2160.value
                val isTopQ = !hasHealthyTopQ &&
                    com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isTopQuality(ctx, ext.quality)
                val nonEng = filterNonEnglish &&
                    com.lagradost.cloudstream3.ui.settings.sources.SourceLanguage.isExplicitNonEnglish(ext)
                if (nonEng && !isTopQ) continue
                val cooling = com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore.isCoolingDown(
                    ctx, apiName, ext, contentBucket
                )
                if (cooling) continue
                if (!nonEng) {
                    atLeast1080Count++
                    if (is4k) hasHealthy4k = true
                }
                if (isTopQ) hasHealthyTopQ = true
            }

            val turnVisible = !isPlayerActive.get() && usableLinks > 0 && viewModel.generator?.canSkipLoading == true
            val wasGone = binding.overlayLoadingSkipButton.isGone

            binding.overlayLoadingSkipButton.apply {
                isVisible = turnVisible

                if (usableLinks == 0) {
                    setText(R.string.skip_loading)
                } else {
                    @SuppressLint("SetTextI18n")
                    text = "${context.getString(R.string.skip_loading)} (${usableLinks})"
                }
            }

            safe {
                if (!isPlayerActive.get() && ctx != null) {
                    val smartMode = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.getSmartMode(ctx)
                    val topSources = SourceSelectionStore.getTopSources(ctx, apiName, 3)
                    if (smartMode != com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.MANUAL && usableLinks > 0) {
                        val isStillLoading = viewModel.state.loading is Resource.Loading
                        // Never auto-start early on <1080p while scrapers are still running.
                        if (atLeast1080Count == 0 && isStillLoading) {
                            return@safe
                        }
                        when (smartMode) {
                            com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.INSTANT -> {
                                when {
                                    atLeast1080Count >= 1 -> {
                                        cancelAutoStart()
                                        startPlayer()
                                    }
                                    else -> scheduleAutoStart(tier = 1, delayMs = 200L)
                                }
                            }
                            com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.BALANCED -> {
                                when {
                                    hasHealthyTopQ && atLeast1080Count >= 1 -> scheduleAutoStart(tier = 0, delayMs = 100L)
                                    atLeast1080Count >= 2 -> scheduleAutoStart(tier = 1, delayMs = 250L)
                                    else -> scheduleAutoStart(tier = 2, delayMs = 600L)
                                }
                            }
                            com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.BEST_QUALITY -> {
                                val strict4k = com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore.isStrict4kEnabled(ctx)
                                val waitedMs = if (playTapElapsedMs > 0L) {
                                    android.os.SystemClock.elapsedRealtime() - playTapElapsedMs
                                } else {
                                    0L
                                }
                                when {
                                    hasHealthy4k -> scheduleAutoStart(tier = 0, delayMs = 200L)
                                    strict4k && isStillLoading -> cancelAutoStart()
                                    isStillLoading && waitedMs < 1_800L -> {
                                        // Wait up to 1.8s for a 4K stream while scrapers are searching,
                                        // then fall back to fast 1080p+ to honor the <=5s startup budget.
                                        if (atLeast1080Count >= 1) {
                                            scheduleAutoStart(tier = 2, delayMs = (1_800L - waitedMs).coerceAtLeast(50L))
                                        } else {
                                            cancelAutoStart()
                                        }
                                    }
                                    else -> scheduleAutoStart(tier = 1, delayMs = 50L)
                                }
                            }
                            com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.MANUAL -> Unit
                        }
                    } else if (topSources.isNotEmpty()) {
                        var hasRank0 = false
                        var hasRank0TopQuality = false
                        var hasRank1 = false
                        var hasRank1TopQuality = false
                        var hasRank2 = false
                        var hasRank2TopQuality = false
                        for (link in viewModel.state.links) {
                            val rank = SourceSelectionStore.getSourceRank(ctx, apiName, link.first)
                            val isTopQ = SourceSelectionStore.isTopQuality(ctx, link.first?.quality)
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
                        val rank0Done = viewModel.isTopRankSettled(0)
                        val rank0Active = viewModel.isTopRankActive(0)
                        val rank1Done = viewModel.isTopRankSettled(1)
                        val rank1Active = viewModel.isTopRankActive(1)
                        when {
                            hasRank0TopQuality -> {
                                cancelAutoStart()
                                startPlayer()
                            }
                            hasRank0 -> scheduleAutoStart(tier = 1, delayMs = 300L)
                            hasRank1 -> {
                                when {
                                    rank0Done && hasRank1TopQuality -> {
                                        cancelAutoStart()
                                        startPlayer()
                                    }
                                    rank0Done -> scheduleAutoStart(tier = 2, delayMs = 250L)
                                    rank0Active -> scheduleAutoStart(tier = 3, delayMs = 650L)
                                    else -> scheduleAutoStart(tier = 2, delayMs = 250L)
                                }
                            }
                            hasRank2 -> {
                                val higherDone = rank0Done && rank1Done
                                val higherActive = rank0Active || rank1Active
                                when {
                                    higherDone && hasRank2TopQuality -> {
                                        cancelAutoStart()
                                        startPlayer()
                                    }
                                    higherDone -> scheduleAutoStart(tier = 4, delayMs = 250L)
                                    higherActive -> scheduleAutoStart(tier = 5, delayMs = 750L)
                                    else -> scheduleAutoStart(tier = 4, delayMs = 350L)
                                }
                            }
                        }
                    }
                }
            }

            if (turnVisible && wasGone) {
                binding.overlayLoadingSkipButton.requestFocus()
            }

            if (isPlayerActive.get() && viewModel.state.links.isNotEmpty()) {
                val ep = viewModel.state.generatorState?.meta as? ResultEpisode
                context?.let { ctx ->
                    if (ep != null) {
                        VideoLinksDiskCache.save(
                            context = ctx,
                            apiName = ep.apiName,
                            episodeId = ep.id,
                            links = viewModel.state.links.mapNotNull { it.first },
                            subtitles = viewModel.state.subtitles,
                            lastPlayed = currentSelectedLink?.first,
                            parentId = ep.parentId,
                        )
                    }
                    persistSession(sync = false)
                }
                checkAndOfferQualityUpgrade()
            }
        }
    }
}

@Suppress("DEPRECATION")
inline fun <reified T : Serializable> Bundle.getSafeSerializable(key: String): T? =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) getSerializable(key) as? T else getSerializable(
        key,
        T::class.java
    )
