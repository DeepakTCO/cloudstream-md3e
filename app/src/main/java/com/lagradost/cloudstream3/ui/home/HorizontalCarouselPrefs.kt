package com.lagradost.cloudstream3.ui.home

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-area preference flags for the Metrolist-style Material 3 Expressive horizontal carousel.
 *
 * Uses an in-memory cache kept in sync via [SharedPreferences.OnSharedPreferenceChangeListener]
 * so scroll frames perform a single lock-free map/boolean lookup with zero disk I/O.
 */
object HorizontalCarouselPrefs {
    const val KEY_HERO_BANNER = "carousel_hero_banner"
    const val KEY_HOME_CONTINUE_WATCHING = "carousel_home_continue_watching"
    const val KEY_HOME_BOOKMARKS = "carousel_home_bookmarks"
    const val KEY_HOME_ROWS = "carousel_home_rows"
    const val KEY_MULTI_SOURCE_SEARCH = "carousel_multi_source_search"
    const val KEY_RESULT_CAST = "carousel_result_cast"

    private val allKeys = arrayOf(
        KEY_HERO_BANNER,
        KEY_HOME_CONTINUE_WATCHING,
        KEY_HOME_BOOKMARKS,
        KEY_HOME_ROWS,
        KEY_MULTI_SOURCE_SEARCH,
        KEY_RESULT_CAST,
    )

    private val cache = ConcurrentHashMap<String, Boolean>(allKeys.size)

    @Volatile
    private var initialized = false

    @Volatile
    private var prefsRef: SharedPreferences? = null

    private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key != null && key in allKeys) {
            cache[key] = prefs.getBoolean(key, true)
            listeners.forEach { it.invoke(key) }
        }
    }

    private val listeners = java.util.concurrent.CopyOnWriteArraySet<(String) -> Unit>()

    private fun ensureInit(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            for (key in allKeys) {
                cache[key] = prefs.getBoolean(key, true)
            }
            prefs.registerOnSharedPreferenceChangeListener(changeListener)
            prefsRef = prefs
            initialized = true
        }
    }

    fun isEnabled(context: Context, key: String): Boolean {
        ensureInit(context)
        return cache[key] ?: true
    }

    fun addChangeListener(context: Context, listener: (String) -> Unit) {
        ensureInit(context)
        listeners.add(listener)
    }

    fun removeChangeListener(listener: (String) -> Unit) {
        listeners.remove(listener)
    }
}
