package com.lagradost.cloudstream3.ui.settings.extensions

import android.content.Context
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent pin & reorder store for Extension Repositories.
 * Stores pinned repository URLs in exact user order so pinned repos float to the top
 * and keep their custom drag-reordered positions across restarts.
 */
object RepositoryOrderStore {
    private const val PREF_KEY = "pinned_repositories_order"

    private val _pinnedUrls = MutableStateFlow<List<String>>(emptyList())
    val pinnedUrlsFlow: StateFlow<List<String>> = _pinnedUrls.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context? = null): List<String> {
        if (loaded) return _pinnedUrls.value
        val ctx = context?.applicationContext ?: CloudStreamApp.context?.applicationContext
        if (ctx != null) {
            val saved = getKey<Array<String>>(PREF_KEY)?.toList().orEmpty()
            _pinnedUrls.value = saved
            loaded = true
        }
        return _pinnedUrls.value
    }

    private fun save(list: List<String>) {
        val cleaned = list.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        _pinnedUrls.value = cleaned
        loaded = true
        setKey(PREF_KEY, cleaned.toTypedArray())
    }

    fun isPinned(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return url.trim() in ensureLoaded()
    }

    fun togglePin(url: String?) {
        if (url.isNullOrBlank()) return
        val clean = url.trim()
        val current = ensureLoaded().toMutableList()
        if (!current.remove(clean)) {
            current.add(clean)
        }
        save(current)
    }

    fun setPinnedOrder(orderedUrls: List<String>) {
        save(orderedUrls)
    }
}
