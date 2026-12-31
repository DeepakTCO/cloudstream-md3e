package com.lagradost.cloudstream3.ui.navigation

import com.lagradost.cloudstream3.R

import android.content.Context
import androidx.navigation.NavController
import androidx.navigation.NavOptions
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.preference.PreferenceManager

/**
 * Thor-inspired horizontal fade/slide motion, adapted to CloudStream's Fragment Navigation graph.
 * Existing destination and back-stack options are copied; only transition resources are replaced.
 */
object NavigationMotion {
    const val ANIMATION_INTENSITY_KEY = "cs_nav_animation_intensity"

    private data class AnimationSet(
        val enter: Int,
        val exit: Int,
        val popEnter: Int,
        val popExit: Int,
    )

    @Volatile
    private var cachedIntensity: Int? = null

    fun invalidateCache() {
        cachedIntensity = null
    }

    private fun animations(context: Context): AnimationSet {
        val intensity = cachedIntensity ?: PreferenceManager.getDefaultSharedPreferences(context)
            .getInt(ANIMATION_INTENSITY_KEY, 1)
            .coerceIn(0, 2)
            .also { cachedIntensity = it }

        return when (intensity) {
            0 -> AnimationSet(-1, -1, -1, -1)
            2 -> AnimationSet(
                R.anim.nav_enter_high,
                R.anim.nav_exit_high,
                R.anim.nav_pop_enter_high,
                R.anim.nav_pop_exit_high,
            )
            else -> AnimationSet(
                R.anim.nav_enter_medium,
                R.anim.nav_exit_medium,
                R.anim.nav_pop_enter_medium,
                R.anim.nav_pop_exit_medium,
            )
        }
    }

    fun withAnimations(context: Context, source: NavOptions? = null): NavOptions {
        val builder = NavOptions.Builder()
        if (source != null) {
            builder.setLaunchSingleTop(source.shouldLaunchSingleTop())
            builder.setRestoreState(source.shouldRestoreState())
            if (source.popUpToId > 0) {
                builder.setPopUpTo(
                    source.popUpToId,
                    source.isPopUpToInclusive(),
                    source.shouldPopUpToSaveState(),
                )
            }
        }

        val motion = animations(context)
        return builder
            .setEnterAnim(motion.enter)
            .setExitAnim(motion.exit)
            .setPopEnterAnim(motion.popEnter)
            .setPopExitAnim(motion.popExit)
            .build()
    }

    /** Match NavigationUI's top-level tab behaviour and CloudStream's standard page transition. */
    fun topLevelOptions(context: Context, navController: NavController): NavOptions {
        return NavOptions.Builder()
            .setLaunchSingleTop(true)
            .setRestoreState(true)
            .setPopUpTo(navController.graph.findStartDestination().id, false, true)
            .setEnterAnim(R.anim.enter_anim)
            .setExitAnim(R.anim.exit_anim)
            .setPopEnterAnim(R.anim.pop_enter)
            .setPopExitAnim(R.anim.pop_exit)
            .build()
    }
}
