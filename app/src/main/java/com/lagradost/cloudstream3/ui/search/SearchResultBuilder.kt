package com.lagradost.cloudstream3.ui.search

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.view.isVisible
import androidx.palette.graphics.Palette
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.LiveSearchResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.isMovieType
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.getNameFull
import com.lagradost.cloudstream3.utils.AppContextUtils.getShortSeasonText
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.fixVisual
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.SubtitleHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.getImageFromDrawable

object SearchResultBuilder {
    private val showCache: MutableMap<String, Boolean> = mutableMapOf()

    @Volatile private var showSub = false
    @Volatile private var showDub = false
    @Volatile private var showTitle = false
    @Volatile private var showEpisodeText = false
    @Volatile private var showHd = false
    @Volatile private var showRatingView = false

    @Volatile private var cachedDubText: String? = null
    @Volatile private var cachedSubText: String? = null
    @Volatile private var cachedDubSubFormat: String? = null
    @Volatile private var cachedTextColorInt: Int = 0
    @Volatile private var cachedTextTintList: ColorStateList? = null

    private class CardRefs(itemView: View) {
        val cardView: ImageView = itemView.findViewById(R.id.imageView)
        val cardText: TextView? = itemView.findViewById(R.id.imageText)
        val textIsDub: TextView? = itemView.findViewById(R.id.text_is_dub)
        val textIsSub: TextView? = itemView.findViewById(R.id.text_is_sub)
        val textFlag: TextView? = itemView.findViewById(R.id.text_flag)
        val rating: TextView? = itemView.findViewById(R.id.text_rating)
        val textQuality: TextView? = itemView.findViewById(R.id.text_quality)
        val shadow: View? = itemView.findViewById(R.id.title_shadow)
        val bg: CardView = itemView.findViewById(R.id.background_card)
        val bar: ProgressBar? = itemView.findViewById(R.id.watchProgress)
        val playImg: ImageView? = itemView.findViewById(R.id.search_item_download_play)
        val episodeText: TextView? = itemView.findViewById(R.id.episode_text)

        init {
            com.lagradost.cloudstream3.utils.BounceAnimations.run {
                itemView.attachBounceOnTouch(0.94f)
            }
        }
    }

    fun updateCache(context: Context?) {
        if (context == null) return
        val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)

        for (k in context.resources.getStringArray(R.array.poster_ui_options_values)) {
            showCache[k] = settingsManager.getBoolean(k, showCache[k] ?: true)
        }
        showSub = showCache[context.getString(R.string.show_sub_key)] ?: false
        showDub = showCache[context.getString(R.string.show_dub_key)] ?: false
        showTitle = showCache[context.getString(R.string.show_title_key)] ?: false
        showEpisodeText = showCache[context.getString(R.string.show_episode_text_key)] ?: false
        showHd = showCache[context.getString(R.string.show_hd_key)] ?: false
        showRatingView = showCache[context.getString(R.string.show_rating_key)] ?: false
        cachedDubText = context.getString(R.string.app_dubbed_text)
        cachedSubText = context.getString(R.string.app_subbed_text)
        cachedDubSubFormat = context.getString(R.string.app_dub_sub_episode_text_format)
        val color = context.colorFromAttribute(R.attr.textColor)
        if (color != cachedTextColorInt || cachedTextTintList == null) {
            cachedTextColorInt = color
            cachedTextTintList = ColorStateList.valueOf(color)
        }
    }

    @SuppressLint("StringFormatInvalid")
    fun bind(
        clickCallback: (SearchClickCallback) -> Unit,
        card: SearchResponse,
        position: Int,
        itemView: View,
        nextFocusUp: Int? = null,
        nextFocusDown: Int? = null,
        colorCallback: ((Palette) -> Unit)? = null
    ) {
        val refs = (itemView.getTag(R.id.background_card) as? CardRefs)
            ?: CardRefs(itemView).also { itemView.setTag(R.id.background_card, it) }

        val cardView = refs.cardView
        val cardText = refs.cardText
        val textIsDub = refs.textIsDub
        val textIsSub = refs.textIsSub
        val textFlag = refs.textFlag
        val rating = refs.rating
        val textQuality = refs.textQuality
        val shadow = refs.shadow
        val bg = refs.bg
        val bar = refs.bar
        val playImg = refs.playImg
        val episodeText = refs.episodeText

        bar?.isVisible = false
        playImg?.isVisible = false
        textIsDub?.isVisible = false
        textIsSub?.isVisible = false
        textFlag?.isVisible = false
        rating?.isVisible = false
        episodeText?.isVisible = false

        val showSubLocal = showSub
        val showDubLocal = showDub
        val showTitleLocal = showTitle
        val showEpisodeTextLocal = showEpisodeText
        val showHdLocal = showHd
        val showRatingViewLocal = showRatingView

        if (card is SyncAPI.LibraryItem) {
            val ratingText = card.personalRating?.toStringNull(0.1, 10, 1)
            val showRating = !ratingText.isNullOrBlank()
            rating?.isVisible = showRating
            if (showRating) {
                rating?.text = ratingText
            }
        } else if (showRatingViewLocal) {
            val ratingText = card.score?.toStringNull(0.1, 10, 1)
            val showRating = !ratingText.isNullOrBlank()
            rating?.isVisible = showRating
            if (showRating) {
                rating?.text = ratingText
            }
        }

        shadow?.isVisible = showTitleLocal

        when (card.quality) {
            SearchQuality.BlueRay -> R.string.quality_blueray
            SearchQuality.Cam -> R.string.quality_cam
            SearchQuality.CamRip -> R.string.quality_cam_rip
            SearchQuality.DVD -> R.string.quality_dvd
            SearchQuality.HD -> R.string.quality_hd
            SearchQuality.HQ -> R.string.quality_hq
            SearchQuality.HdCam -> R.string.quality_cam_hd
            SearchQuality.Telecine -> R.string.quality_tc
            SearchQuality.Telesync -> R.string.quality_ts
            SearchQuality.WorkPrint -> R.string.quality_workprint
            SearchQuality.SD -> R.string.quality_sd
            SearchQuality.FourK -> R.string.quality_4k
            SearchQuality.UHD -> R.string.quality_uhd
            SearchQuality.SDR -> R.string.quality_sdr
            SearchQuality.HDR -> R.string.quality_hdr
            SearchQuality.WebRip -> R.string.quality_webrip
            null -> null
        }?.let { textRes ->
            textQuality?.setText(textRes)
            textQuality?.isVisible = showHdLocal
        } ?: run {
            textQuality?.isVisible = false
        }

        cardText?.text = card.name
        cardText?.isVisible = showTitleLocal
        cardView.isVisible = true
        if (!card.posterUrl.isNullOrEmpty()) {
            cardView.loadImage(card.posterUrl, card.posterHeaders) {
                error { getImageFromDrawable(itemView.context, R.drawable.default_cover) }
            }
        } else cardView.loadImage(R.drawable.default_cover)

        val clickListener = View.OnClickListener { view ->
            clickCallback.invoke(
                SearchClickCallback(
                    if (card is DataStoreHelper.ResumeWatchingResult) SEARCH_ACTION_PLAY_FILE else SEARCH_ACTION_LOAD,
                    view ?: return@OnClickListener,
                    position,
                    card
                )
            )
        }
        val longClickListener = View.OnLongClickListener { view ->
            clickCallback.invoke(
                SearchClickCallback(
                    SEARCH_ACTION_SHOW_METADATA,
                    view ?: return@OnLongClickListener false,
                    position,
                    card
                )
            )
            true
        }

        val prefetchRunnable = Runnable {
            com.lagradost.cloudstream3.ui.APIRepository.prefetchCard(card)
        }
        val touchPrefetchListener = View.OnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    v.removeCallbacks(prefetchRunnable)
                    v.postDelayed(prefetchRunnable, 70L)
                }
                android.view.MotionEvent.ACTION_MOVE,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(prefetchRunnable)
                }
                android.view.MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(prefetchRunnable)
                    com.lagradost.cloudstream3.ui.APIRepository.prefetchCard(card)
                }
            }
            false
        }

        bg.isFocusable = false
        bg.isFocusableInTouchMode = false
        if (!isLayout(TV)) {
            bg.setOnClickListener(clickListener)
            bg.setOnLongClickListener(longClickListener)
            bg.setOnTouchListener(touchPrefetchListener)
        }

        itemView.setOnClickListener(clickListener)
        itemView.setOnTouchListener(touchPrefetchListener)
        if (nextFocusUp != null) {
            itemView.nextFocusUpId = nextFocusUp
        }
        if (nextFocusDown != null) {
            itemView.nextFocusDownId = nextFocusDown
        }
        if (isLayout(TV)) {
            itemView.isFocusableInTouchMode = true
            itemView.isFocusable = true
        }
        itemView.setOnLongClickListener(longClickListener)
        itemView.setOnFocusChangeListener { view, b ->
            if (b) {
                clickCallback.invoke(
                    SearchClickCallback(
                        SEARCH_ACTION_FOCUSED,
                        view ?: return@setOnFocusChangeListener,
                        position,
                        card
                    )
                )
            }
        }

        when (card) {
            is LiveSearchResponse -> {
                SubtitleHelper.getFlagFromIso(card.lang)?.let { flagEmoji ->
                    textFlag?.apply {
                        isVisible = true
                        text = flagEmoji
                    }
                }
            }

            is DataStoreHelper.ResumeWatchingResult -> {
                val pos = card.watchPos?.fixVisual()
                if (pos != null) {
                    bar?.max = (pos.duration / 1000).toInt()
                    bar?.progress = (pos.position / 1000).toInt()
                    bar?.visibility = View.VISIBLE
                }
                playImg?.visibility = View.GONE
                if (card.type?.isMovieType() == false && showEpisodeTextLocal) {
                    episodeText?.context?.getShortSeasonText(card.episode, card.season)?.let { text ->
                        episodeText.text = text
                        episodeText.isVisible = true
                    }
                }
            }

            is AnimeSearchResponse -> {
                val dubStatus = card.dubStatus
                if (!dubStatus.isNullOrEmpty()) {
                    if (dubStatus.contains(DubStatus.Dubbed)) {
                        textIsDub?.isVisible = showDubLocal
                    }
                    if (dubStatus.contains(DubStatus.Subbed)) {
                        textIsSub?.isVisible = showSubLocal
                    }
                }

                val dubEpisodes = card.episodes[DubStatus.Dubbed]
                val subEpisodes = card.episodes[DubStatus.Subbed]
                val fmt = cachedDubSubFormat

                textIsDub?.apply {
                    val dubText = cachedDubText ?: context.getString(R.string.app_dubbed_text)
                    text = if (dubEpisodes != null && dubEpisodes > 0) {
                        (fmt ?: context.getString(R.string.app_dub_sub_episode_text_format))
                            .format(dubText, dubEpisodes)
                    } else {
                        dubText
                    }
                }

                textIsSub?.apply {
                    val subText = cachedSubText ?: context.getString(R.string.app_subbed_text)
                    text = if (subEpisodes != null && subEpisodes > 0) {
                        (fmt ?: context.getString(R.string.app_dub_sub_episode_text_format))
                            .format(subText, subEpisodes)
                    } else {
                        subText
                    }
                }
            }
        }

        // Zero-allocation rounded-corner assignment (ordering matches XML: dub, sub, rating).
        var b0: TextView? = null
        var b1: TextView? = null
        var b2: TextView? = null
        var count = 0
        if (textIsDub?.isVisible == true) {
            b0 = textIsDub
            count = 1
        }
        if (textIsSub?.isVisible == true) {
            when (count) {
                0 -> b0 = textIsSub
                else -> b1 = textIsSub
            }
            count++
        }
        if (rating?.isVisible == true) {
            when (count) {
                0 -> b0 = rating
                1 -> b1 = rating
                else -> b2 = rating
            }
            count++
        }
        when (count) {
            1 -> b0?.setBackgroundResource(R.drawable.bg_color_both)
            2 -> {
                b0?.setBackgroundResource(R.drawable.bg_color_top)
                b1?.setBackgroundResource(R.drawable.bg_color_bottom)
            }
            3 -> {
                b0?.setBackgroundResource(R.drawable.bg_color_top)
                b1?.setBackgroundResource(R.drawable.bg_color_center)
                b2?.setBackgroundResource(R.drawable.bg_color_bottom)
            }
        }
        if (textIsDub?.isVisible == true) {
            val tint = cachedTextTintList ?: ColorStateList.valueOf(
                textIsDub.context.colorFromAttribute(R.attr.textColor)
            ).also { cachedTextTintList = it }
            textIsDub.backgroundTintList = tint
        }
    }
}
