package com.lagradost.cloudstream3.ui.account

import android.annotation.SuppressLint
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.CommonActivity.loadThemes
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.splash.SplashPreferences
import com.lagradost.cloudstream3.utils.BiometricAuthenticator
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.BiometricCallback
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.biometricPrompt
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.deviceHasPasswordPinLock
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.promptInfo
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.startBiometricAuthentication
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.Account
import com.lagradost.cloudstream3.utils.UIHelper.enableEdgeToEdgeCompat
import com.lagradost.cloudstream3.utils.UIHelper.openActivity
import com.lagradost.cloudstream3.utils.UIHelper.setNavigationBarColorCompat
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.compose.CloudStreamThemeAppSettings
import com.lagradost.cloudstream4.state.SearchableData
import com.lagradost.cloudstream4.state.sortByInt
import kotlinx.collections.immutable.persistentMapOf

class AccountSelectActivity2 : FragmentActivity(), BiometricCallback {
    companion object {
        var hasLoggedIn: Boolean = false
        const val IS_FROM_MAIN_ACTIVITY = "isFromMainActivity"
        const val IS_EDITING_FROM_MAIN_ACTIVITY = "isEditingFromMainActivity"
        const val EXTRA_SHOW_PROFILE_SWITCHER = "extra_show_profile_switcher"
        const val EXTRA_REVEAL_FROM_PROFILE = "extra_reveal_from_profile"
        const val EXTRA_REVEAL_PROFILE_NAME = "extra_reveal_profile_name"
        const val EXTRA_REVEAL_CUSTOM_IMAGE = "extra_reveal_custom_image"
        const val EXTRA_REVEAL_DEFAULT_IMAGE_IDX = "extra_reveal_default_image_idx"
        const val EXTRA_REVEAL_SHAPE_KEY = "extra_reveal_shape_key"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)

        // Immediately match window background + centered resting cloud to splash preference for zero flicker.
        val splashPalette = SplashPreferences.resolvePalette(this)
        val splashLayer = android.graphics.drawable.ColorDrawable(splashPalette.backgroundInt).let { bg ->
            val cloud = androidx.core.content.ContextCompat.getDrawable(
                this,
                com.lagradost.cloudstream3.R.drawable.splash_cloud_static,
            )?.mutate()?.apply { setTint(splashPalette.primaryInt) }
            if (cloud != null) {
                val sizePx = (288f * resources.displayMetrics.density).toInt()
                android.graphics.drawable.LayerDrawable(arrayOf(bg, cloud)).apply {
                    setLayerSize(1, sizePx, sizePx)
                    setLayerGravity(1, android.view.Gravity.CENTER)
                }
            } else bg
        }
        window.setBackgroundDrawable(splashLayer)

        // Are we editing and coming from MainActivity?
        val isEditingFromMainActivity = intent.getBooleanExtra(IS_EDITING_FROM_MAIN_ACTIVITY, false)

        // Are we invoked from the main activity to edit it?
        val isFromMainActivity = intent.getBooleanExtra(IS_FROM_MAIN_ACTIVITY, false)

        /**
         * Sometimes we start this activity when we have already logged in
         * For example when using cloudstreamsearch://
         *
         * In those cases we want to just go to the main activity instantly
         **/
        if (hasLoggedIn && !isEditingFromMainActivity && !isFromMainActivity) {
            navigateToMainActivity()
            return
        }

        /**
         * Here we set the themes, this *can* be deferred for faster instant login,
         * but has some consequences that makes it undesirable even if it is slower
         *
         * CommonActivity.init : loads the correct locale for default_account
         * loadThemes : loads the correct color on the toast when logging in
         * */
        CommonActivity.init(this)
        loadThemes(this)
        enableEdgeToEdgeCompat()
        window.setBackgroundDrawable(splashLayer)

        /**
         * To avoid touching the UI layer, we use the raw state before the viewmodel is created
         * to enable us to skip account selection but still use the ergonomics of AccountState
         * */
        val defaultName = getString(R.string.default_account)
        val defaultAccount = Account(
            keyIndex = 0,
            name = defaultName,
            defaultImageIndex = 0,
        )
        val initialState = AccountState(
            canEditAccount = isEditingFromMainActivity,
            lastLoginKeyIndex = DataStoreHelper.selectedKeyIndex,
            accounts = SearchableData.from(
                /** We must always have a default account
                 * even if DataStoreHelper.accounts.size = 0 */
                data = persistentMapOf(defaultAccount.keyIndex to defaultAccount)
                    .puttingAll(DataStoreHelper.accounts.associateBy { it.keyIndex }),
                sortedBy = sortByInt { it.keyIndex }
            )
        )

        val settings = AppSettings(this)
        val skipAccountSelection = settings.security.skipAccountSelection.get()

        /** Don't show account selection if there is only one account that exists */
        if (
            !isFromMainActivity &&
            !isEditingFromMainActivity &&
            (skipAccountSelection || initialState.accounts.data.size == 1)
        ) {
            /** We must have an account without a pin */
            val currentAccount = initialState.accounts.data[initialState.lastLoginKeyIndex]
            if (
                currentAccount != null &&
                currentAccount.lockPin == null
            ) {
                /**
                 * Show toast if we have many accounts,
                 * as it is unnecessary for 1 account
                 * */
                DataStoreHelper.setAccount(
                    currentAccount,
                    showToast = false
                )
                /**
                 * We avoid using the viewmodel Login as we
                 * can return *before* we load Compose code!
                 * */
                navigateToMainActivity()
                return
            }
        }

        val needsBiometric = !isFromMainActivity &&
            !isEditingFromMainActivity &&
            isLayout(PHONE) &&
            settings.security.biometrics.get() &&
            deviceHasPasswordPinLock(this)

        // Multi-profile cold start without biometric lock: host splash + profile switcher + direct iris
        // reveal inside MainActivity itself so there is NEVER a second activity/page transition.
        if (
            !isFromMainActivity &&
            !isEditingFromMainActivity &&
            !needsBiometric &&
            !isLayout(com.lagradost.cloudstream3.ui.settings.Globals.TV)
        ) {
            navigateToMainActivity(showProfileSwitcherOverlay = true)
            return
        }

        /**
         * If this app is locked with biometrics,
         * then require that on a startup that is not skipped!
         * */
        if (needsBiometric) {
            startBiometricAuthentication(
                this,
                R.string.biometric_authentication_title,
                false
            )
            promptInfo?.let { prompt ->
                biometricPrompt?.authenticate(prompt)
            }
        }

        val showStartupSplashBeforeSwitcher = !isFromMainActivity &&
            !isEditingFromMainActivity &&
            !SplashPreferences.hasPlayedColdSplash &&
            !isLayout(com.lagradost.cloudstream3.ui.settings.Globals.TV)
        if (showStartupSplashBeforeSwitcher) {
            SplashPreferences.hasPlayedColdSplash = true
        }

        setContent {
            val viewModel = viewModel<AccountViewModel2> {
                AccountViewModel2(
                    defaultAccount = defaultAccount,
                    initialState = initialState
                )
            }
            val state by viewModel.state.collectAsState()
            if (state.loggedInWith != null) {
                navigateToMainActivity()
            }
            var showSplash by androidx.compose.runtime.remember {
                androidx.compose.runtime.mutableStateOf(showStartupSplashBeforeSwitcher)
            }
            var switcherVisible by androidx.compose.runtime.remember {
                androidx.compose.runtime.mutableStateOf(!showStartupSplashBeforeSwitcher)
            }
            val switcherAlpha by androidx.compose.animation.core.animateFloatAsState(
                targetValue = if (switcherVisible) 1f else 0f,
                animationSpec = androidx.compose.animation.core.tween(
                    durationMillis = 360,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing,
                ),
                label = "profileSwitcherFadeIn",
            )
            CloudStreamThemeAppSettings {
                androidx.compose.foundation.layout.Box(
                    modifier = androidx.compose.ui.Modifier.fillMaxSize()
                ) {
                    androidx.compose.foundation.layout.Box(
                        modifier = androidx.compose.ui.Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = switcherAlpha }
                    ) {
                        AccountScreen.Content(
                            state = state,
                            onAction = viewModel::onAction,
                            onProfileSelectedForReveal = { payload ->
                                val account = payload.account
                                DataStoreHelper.setAccount(
                                    account,
                                    showToast = false,
                                )
                                com.lagradost.cloudstream3.MainActivity.reloadAccountEvent(true)
                                navigateToMainActivity(revealPayload = payload)
                            },
                        )
                    }
                    if (showSplash) {
                        com.lagradost.cloudstream3.ui.splash.AnimatedSplashOverlay(
                            palette = splashPalette,
                            isContentReady = { true },
                            onRevealStarted = { switcherVisible = true },
                            onFinished = { showSplash = false },
                            skipCircularReveal = true,
                        )
                    }
                }
            }
        }
    }

    @SuppressLint("UnsafeIntentLaunch")
    @Suppress("DEPRECATION")
    private fun navigateToMainActivity(
        revealPayload: ProfileRevealPayload? = null,
        showProfileSwitcherOverlay: Boolean = false,
    ) {
        hasLoggedIn = !showProfileSwitcherOverlay
        val launchIntent = android.content.Intent(this, MainActivity::class.java).apply {
            action = intent?.action
            data = intent?.data
            intent?.extras?.let { putExtras(it) }
            if (showProfileSwitcherOverlay) {
                putExtra(EXTRA_SHOW_PROFILE_SWITCHER, true)
            }
            if (revealPayload != null) {
                putExtra(EXTRA_REVEAL_FROM_PROFILE, true)
                putExtra(EXTRA_REVEAL_PROFILE_NAME, revealPayload.account.name)
                putExtra(EXTRA_REVEAL_CUSTOM_IMAGE, revealPayload.account.customImage)
                putExtra(EXTRA_REVEAL_DEFAULT_IMAGE_IDX, revealPayload.account.defaultImageIndex)
                putExtra(EXTRA_REVEAL_SHAPE_KEY, revealPayload.shapeKey)
            }
        }
        startActivity(launchIntent)
        overridePendingTransition(0, 0)
        finish() // Finish the account selection activity
        overridePendingTransition(0, 0)
    }

    override fun onAuthenticationSuccess() {
        Log.i(BiometricAuthenticator.TAG, "Authentication successful in AccountSelectActivity")
    }

    override fun onAuthenticationError() {
        finish()
    }
}