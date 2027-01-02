package com.lagradost.cloudstream3.ui.player

import android.content.Context
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper

/** Clears cached video data when titles are removed from Continue Watching. */
object ContinueWatchingCache {
    /** Call after the title's resume entry has been removed. */
    fun forget(context: Context?, parentId: Int?, episodeId: Int?) {
        val appContext = context?.applicationContext ?: return
        if (DataStoreHelper.getAllResumeStateIds().isNullOrEmpty()) {
            forgetAll(appContext)
            return
        }
        if (parentId == null) return
        val ids = setOfNotNull(parentId, episodeId)
        VideoLinksDiskCache.removeTitle(appContext, parentId, ids) { removed ->
            val removedIds = ids + removed.map { it.episodeId }
            synchronized(RepoLinkGenerator.cache) {
                RepoLinkGenerator.cache.keys.removeAll { it.second in removedIds }
            }
            removed.flatMap { it.links }.forEach {
                CS3IPlayer.evictCacheForUrl(it.url, appContext)
            }

            val session = PlayerSessionCache.load(appContext) ?: return@removeTitle
            if (session.fallbackId in removedIds || session.episodes.any { it.parentId == parentId }) {
                PlayerSessionCache.clear(appContext)
            }
        }
    }

    fun forgetAll(context: Context?) {
        val appContext = context?.applicationContext ?: return
        ioSafe {
            CS3IPlayer.clearPersistentVideoCache(appContext)
        }
    }
}
