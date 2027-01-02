package com.lagradost.cloudstream3.ui.account

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.result.CastExpressiveShapes
import com.lagradost.cloudstream3.ui.settings.SettingsFragmentScreen.launchSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.Account
import com.lagradost.cloudstream4.compose.SheetAlertDialog
import com.lagradost.cloudstream4.compose.TV
import com.lagradost.cloudstream4.compose.isLayout
import com.lagradost.cloudstream4.haptics.HapticEvent
import com.lagradost.cloudstream4.haptics.rememberAppHaptics
import com.lagradost.cloudstream4.state.SearchableData
import com.lagradost.cloudstream4.state.sortByInt
import com.lagradost.cloudstream4.theme.CloudStreamPreviewTheme
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Wraps [CastExpressiveShapes]'s cached Metrolist organic paths into a Compose [Shape]
 * so profile avatars reuse the exact same crisp 9-shape library with zero duplicated math.
 */
class ExpressiveAccountShape(private val shapeKey: Int) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val androidPath = android.graphics.Path(CastExpressiveShapes.getUnitPath(shapeKey))
        val composePath = androidPath.asComposePath()
        val dim = minOf(size.width, size.height).coerceAtLeast(1f)
        val dx = (size.width - dim) * 0.5f
        val dy = (size.height - dim) * 0.5f
        composePath.transform(Matrix().apply { scale(dim, dim) })
        composePath.translate(Offset(dx, dy))
        return Outline.Generic(composePath)
    }
}

data class ProfileRevealPayload(
    val account: Account,
    val shapeKey: Int,
)

@PreviewLightDark
@Composable
fun Preview() {
    CloudStreamPreviewTheme {
        AccountScreen.Content(
            state = AccountState(
                canEditAccount = false,
                accounts = SearchableData.from(
                    data = (0..5).associateWith { index ->
                        Account(
                            keyIndex = index,
                            name = "Profile ${index + 1}",
                            defaultImageIndex = index,
                            lockPin = if (index % 2 == 1) "1234" else null,
                        )
                    }.toPersistentMap(),
                    sortedBy = sortByInt { it.keyIndex },
                ),
            ),
            onAction = {},
        )
    }
}

object AccountScreen {
    @Composable
    fun Content(
        state: AccountState,
        onAction: (AccountAction) -> Unit,
        onProfileSelectedForReveal: ((ProfileRevealPayload) -> Unit)? = null,
        isOverlayInMainActivity: Boolean = false,
        isHomeReadyForReveal: () -> Boolean = { true },
        onOverlayLoginStarted: ((Account) -> Unit)? = null,
        onOverlayRevealStarted: (() -> Unit)? = null,
        onOverlayRevealFinished: (() -> Unit)? = null,
    ) {
        val context = LocalContext.current
        val haptics = rememberAppHaptics()
        val scope = rememberCoroutineScope()
        val density = LocalDensity.current
        val splashPalette = remember(context) {
            com.lagradost.cloudstream3.ui.splash.SplashPreferences.resolvePalette(context)
        }
        val pageBg = splashPalette.background

        // Ensure status/navigation bar icon colors always match the actual dark/light background.
        androidx.compose.runtime.LaunchedEffect(splashPalette.isDark, isOverlayInMainActivity) {
            val act = context as? android.app.Activity ?: return@LaunchedEffect
            androidx.core.view.WindowInsetsControllerCompat(act.window, act.window.decorView).apply {
                isAppearanceLightStatusBars = !splashPalette.isDark
                isAppearanceLightNavigationBars = !splashPalette.isDark
            }
        }

        var rootSize by remember { mutableStateOf(IntSize.Zero) }
        val itemCenters = remember { mutableStateMapOf<Int, Offset>() }

        // Selected profile center-glide transition + direct circular iris reveal right from THIS screen.
        var revealingPayload by remember { mutableStateOf<ProfileRevealPayload?>(null) }
        var revealStartCenter by remember { mutableStateOf<Offset?>(null) }
        val glideProgress = remember { Animatable(0f) }
        val irisProgress = remember { Animatable(0f) }

        val uiFade by animateFloatAsState(
            targetValue = if (revealingPayload != null) 0f else 1f,
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
            label = "profileUiFade",
        )

        LaunchedEffect(revealingPayload) {
            val payload = revealingPayload ?: return@LaunchedEffect
            if (isOverlayInMainActivity) {
                onOverlayLoginStarted?.invoke(payload.account)
            }
            glideProgress.snapTo(0f)
            irisProgress.snapTo(0f)
            glideProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
            if (isOverlayInMainActivity) {
                // Wait briefly for Home underneath to settle so zero dropped frames eat the iris reveal.
                var waited = 0L
                while (!isHomeReadyForReveal() && waited < 1_400L) {
                    delay(16L)
                    waited += 16L
                }
                delay(70L)
                onOverlayRevealStarted?.invoke()
                irisProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = 520,
                        easing = androidx.compose.animation.core.CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
                    ),
                )
                onOverlayRevealFinished?.invoke()
            } else {
                delay(60L)
                if (onProfileSelectedForReveal != null) {
                    onProfileSelectedForReveal(payload)
                } else {
                    onAction(AccountAction.LoginWithAccount(payload.account.keyIndex))
                }
            }
        }

        if (state.editAccount != null) {
            val slotIndex = state.accounts.sorted.indexOf(state.editAccount.keyIndex)
                .takeIf { it >= 0 } ?: state.accounts.sorted.size
            val resolvedShapeIndex = state.editAccount.shapeIndex ?: slotIndex
            EditAccountDialog(
                exists = state.accounts.data.containsKey(state.editAccount.keyIndex),
                account = state.editAccount,
                shapeIndex = resolvedShapeIndex,
                onAction = onAction,
            )
        }

        Scaffold(
            containerColor = if (revealingPayload != null && isOverlayInMainActivity) {
                androidx.compose.ui.graphics.Color.Transparent
            } else {
                pageBg
            },
        ) { contentPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { rootSize = it.size },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(if (isOverlayInMainActivity && revealingPayload != null) androidx.compose.ui.graphics.Color.Transparent else pageBg)
                        .padding(contentPadding)
                        .graphicsLayer { alpha = uiFade },
                ) {
                    val (editFocus, accountsFocus) = remember { FocusRequester.createRefs() }

                    // Top bar: symbolic + (add profile) on the left, symbolic pencil/close on the right.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BouncyIconButton(
                            onClick = {
                                haptics.perform(HapticEvent.PRESS)
                                onAction(AccountAction.NewAccount)
                            },
                            iconRes = R.drawable.add_24px,
                            contentDescription = stringResource(R.string.add_account),
                        )

                        BouncyIconButton(
                            onClick = {
                                haptics.perform(HapticEvent.PRESS)
                                onAction(AccountAction.SetEditMode(!state.canEditAccount))
                            },
                            iconRes = if (state.canEditAccount) R.drawable.close_24px else R.drawable.edit_24px,
                            contentDescription = stringResource(R.string.manage_accounts),
                            selected = state.canEditAccount,
                            modifier = Modifier.focusRequester(editFocus),
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = if (state.canEditAccount) {
                                stringResource(R.string.manage_accounts)
                            } else {
                                stringResource(R.string.select_an_account)
                            },
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = splashPalette.text,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (state.canEditAccount) {
                                "Tap a profile to customize its name, photo, or PIN"
                            } else {
                                "Hold any profile to edit"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = splashPalette.text.copy(alpha = 0.68f),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(32.dp))

                        AccountsGrid(
                            state = state,
                            onAction = onAction,
                            modifier = Modifier.focusRequester(accountsFocus),
                            onPositionMeasured = { keyIndex, center ->
                                itemCenters[keyIndex] = center
                            },
                            onSelectForLogin = { account, shapeKey ->
                                if (revealingPayload != null) return@AccountsGrid
                                revealStartCenter = itemCenters[account.keyIndex]
                                revealingPayload = ProfileRevealPayload(account, shapeKey)
                                scope.launch {
                                    // Ensure UI smoothly commits before heavy activity transition.
                                    delay(16L)
                                }
                            },
                        )

                        Spacer(modifier = Modifier.height(72.dp))
                    }
                }

                // Selected profile floating overlay: glides cleanly to exact screen center, then punches
                // a circular iris hole straight out from the avatar edge to reveal Home underneath.
                val payload = revealingPayload
                if (payload != null && rootSize.width > 0 && rootSize.height > 0) {
                    val startCenter = revealStartCenter
                        ?: Offset(rootSize.width * 0.5f, rootSize.height * 0.5f)
                    val endCenter = Offset(rootSize.width * 0.5f, rootSize.height * 0.5f)
                    val p = glideProgress.value.coerceIn(0f, 1.12f)
                    val irisP = irisProgress.value.coerceIn(0f, 1f)
                    val cx = startCenter.x + (endCenter.x - startCenter.x) * p
                    val cy = startCenter.y + (endCenter.y - startCenter.y) * p
                    val avatarSizeDp = 136.dp
                    val baseSizeDp = 108.dp
                    val scaleStart = baseSizeDp.value / avatarSizeDp.value
                    val glideScale = scaleStart + (1f - scaleStart) * p
                    val avatarSizePx = with(density) { avatarSizeDp.toPx() }
                    val shape = remember(payload.shapeKey) { ExpressiveAccountShape(payload.shapeKey) }
                    val model = payload.account.customImage
                        ?: DataStoreHelper.profileImages[
                            payload.account.defaultImageIndex % DataStoreHelper.profileImages.size
                        ]

                    Box(modifier = Modifier.fillMaxSize()) {
                        // Solid matching backdrop with offscreen circular iris cutout expanding from avatar edge.
                        androidx.compose.foundation.Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                                },
                        ) {
                            drawRect(
                                color = pageBg,
                                alpha = (1f - uiFade).coerceIn(0f, 1f),
                            )
                            if (isOverlayInMainActivity && irisP > 0f) {
                                val minRadius = avatarSizePx * 0.48f
                                val maxRadius = kotlin.math.hypot(
                                    size.width.toDouble(),
                                    size.height.toDouble(),
                                ).toFloat() * 0.72f
                                val radius = minRadius + (maxRadius - minRadius) * irisP
                                drawCircle(
                                    color = androidx.compose.ui.graphics.Color.Transparent,
                                    radius = radius.coerceAtLeast(1f),
                                    center = endCenter,
                                    blendMode = androidx.compose.ui.graphics.BlendMode.Clear,
                                )
                            }
                        }

                        // Fade avatar quickly in the first 45% of the iris reveal so Home blooms visibly right away.
                        val avatarRevealFade = (1f - irisP / 0.45f).coerceIn(0f, 1f)
                        val avatarExitScale = glideScale * (1f + irisP * 0.14f)

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.graphicsLayer {
                                translationX = cx - avatarSizePx * 0.5f
                                translationY = cy - avatarSizePx * 0.5f
                                scaleX = avatarExitScale
                                scaleY = avatarExitScale
                                alpha = avatarRevealFade
                            },
                        ) {
                            AsyncImage(
                                model = model,
                                contentDescription = payload.account.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(avatarSizeDp)
                                    .clip(shape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = payload.account.name,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = splashPalette.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.graphicsLayer {
                                    alpha = glideProgress.value.coerceIn(0f, 1f) * avatarRevealFade
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun BouncyIconButton(
        onClick: () -> Unit,
        iconRes: Int,
        contentDescription: String,
        modifier: Modifier = Modifier,
        selected: Boolean = false,
    ) {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (pressed) 0.90f else 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
            label = "iconBounce",
        )
        val cornerRadius by androidx.compose.animation.core.animateDpAsState(
            targetValue = when {
                pressed -> 12.dp
                selected -> 24.dp
                else -> 16.dp
            },
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "md3eIconCorner",
        )
        FilledTonalIconButton(
            onClick = onClick,
            interactionSource = interaction,
            shape = RoundedCornerShape(cornerRadius),
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                contentColor = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                },
            ),
            modifier = modifier
                .size(48.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                modifier = Modifier.size(22.dp),
            )
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun AccountsGrid(
        state: AccountState,
        onAction: (AccountAction) -> Unit,
        onPositionMeasured: (Int, Offset) -> Unit,
        onSelectForLogin: (Account, Int) -> Unit,
        modifier: Modifier = Modifier,
    ) {
        FlowRow(
            modifier = modifier
                .fillMaxWidth()
                .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(24.dp, alignment = Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(24.dp, alignment = Alignment.Top),
        ) {
            state.accounts.sorted.forEachIndexed { slotIndex, key ->
                val account = state.accounts.data[key] ?: return@forEachIndexed
                val shapeKey = CastExpressiveShapes.distinctShapeKeyForIndex(account.shapeIndex ?: slotIndex)
                AccountTile(
                    slotIndex = slotIndex,
                    shapeKey = shapeKey,
                    edit = state.canEditAccount,
                    selected = state.lastLoginKeyIndex == account.keyIndex,
                    account = account,
                    onAction = onAction,
                    onPositionMeasured = { center -> onPositionMeasured(account.keyIndex, center) },
                    onSelectForLogin = { onSelectForLogin(account, shapeKey) },
                )
            }
        }
    }

    @Composable
    private fun AccountTile(
        slotIndex: Int,
        shapeKey: Int,
        edit: Boolean,
        selected: Boolean,
        account: Account,
        onAction: (AccountAction) -> Unit,
        onPositionMeasured: (Offset) -> Unit,
        onSelectForLogin: () -> Unit,
    ) {
        var waitForLock by remember { mutableStateOf(false) }
        if (waitForLock && account.lockPin != null) {
            EnterPinDialog(
                expected = account.lockPin,
                onDismissRequest = { waitForLock = false },
                onCorrect = { onSelectForLogin() },
            )
        }

        // Crisp staggered spring pop-in on first display.
        val entryScale = remember { Animatable(0.65f) }
        val entryAlpha = remember { Animatable(0f) }
        LaunchedEffect(account.keyIndex) {
            delay((slotIndex * 45L).coerceAtMost(270L))
            launch {
                entryAlpha.animateTo(1f, tween(durationMillis = 200, easing = FastOutSlowInEasing))
            }
            entryScale.animateTo(
                1f,
                spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            )
        }

        val haptics = rememberAppHaptics()
        AccountImage(
            shapeKey = shapeKey,
            size = 108.dp,
            edit = edit,
            selected = selected,
            account = account,
            modifier = Modifier.graphicsLayer {
                scaleX = entryScale.value
                scaleY = entryScale.value
                alpha = entryAlpha.value
            },
            onAvatarCenterPositioned = onPositionMeasured,
            onClick = {
                haptics.perform(HapticEvent.PRESS)
                if (edit) {
                    onAction(AccountAction.EditAccount(account))
                } else if (account.lockPin != null) {
                    waitForLock = true
                } else {
                    onSelectForLogin()
                }
            },
            onLongClick = {
                haptics.perform(HapticEvent.LONG_PRESS)
                onAction(AccountAction.EditAccount(account))
            },
        )
    }

    @Composable
    fun AccountImage(
        shapeKey: Int,
        size: Dp = 108.dp,
        edit: Boolean,
        selected: Boolean,
        showName: Boolean = true,
        account: Account,
        modifier: Modifier = Modifier,
        onAvatarCenterPositioned: ((Offset) -> Unit)? = null,
        onClick: () -> Unit,
        onLongClick: () -> Unit,
    ) {
        val image = account.customImage
            ?: DataStoreHelper.profileImages[account.defaultImageIndex % DataStoreHelper.profileImages.size]
        val shape = remember(shapeKey) { ExpressiveAccountShape(shapeKey) }

        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
        var hasFocus by remember { mutableStateOf(false) }

        val pressScale by animateFloatAsState(
            targetValue = if (isPressed) 0.90f else if (hasFocus) 1.05f else 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
            label = "accountPressScale",
        )
        val editTilt by animateFloatAsState(
            targetValue = if (edit) (if (account.keyIndex % 2 == 0) -2.2f else 2.2f) else 0f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessLow,
            ),
            label = "editTilt",
        )

        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            if (selected) {
                runCatching { focusRequester.requestFocus() }
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = modifier
                .width(size + 8.dp)
                .focusRequester(focusRequester)
                .onFocusChanged { hasFocus = it.hasFocus },
        ) {
            Box(
                modifier = Modifier
                    .size(size)
                    .graphicsLayer {
                        scaleX = pressScale
                        scaleY = pressScale
                        rotationZ = editTilt
                    }
                    .onGloballyPositioned { coords ->
                        val pos = coords.positionInRoot()
                        onAvatarCenterPositioned?.invoke(
                            Offset(pos.x + coords.size.width * 0.5f, pos.y + coords.size.height * 0.5f)
                        )
                    }
                    .combinedClickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                        onLongClick = onLongClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = image,
                    contentDescription = account.name,
                    contentScale = ContentScale.Crop,
                    alpha = if (edit) 0.72f else 1.0f,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .then(
                            if (selected || hasFocus) {
                                Modifier.border(
                                    width = if (hasFocus) 3.dp else 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = shape,
                                )
                            } else {
                                Modifier
                            }
                        ),
                )

                // Lock badge for PIN-protected profiles
                if (account.lockPin != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(2.dp)
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.video_locked),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                // Edit overlay badge when in manage mode
                androidx.compose.animation.AnimatedVisibility(
                    visible = edit,
                    enter = fadeIn(tween(180)) + scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy)),
                    exit = fadeOut(tween(140)) + scaleOut(tween(140)),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.94f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.edit_24px),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            if (showName) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = account.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    enum class WaitForDialogType {
        RemoveLock,
        NewPassword,
        DeleteAccount,
        NewProfileUrl,
        NewProfilePicture,
        Login,
    }

    @Composable
    fun WaitForDialog(
        type: WaitForDialogType,
        onDismissRequest: () -> Unit,
        account: Account,
        onAction: (AccountAction) -> Unit,
    ) {
        when (type) {
            WaitForDialogType.RemoveLock -> {
                if (account.lockPin != null) {
                    EnterPinDialog(
                        expected = account.lockPin,
                        onDismissRequest = onDismissRequest,
                        onCorrect = {
                            onAction(AccountAction.EditAccount(account.copy(lockPin = null)))
                        },
                    )
                }
            }

            WaitForDialogType.Login -> {
                if (account.lockPin != null) {
                    EnterPinDialog(
                        expected = account.lockPin,
                        onDismissRequest = onDismissRequest,
                        onCorrect = {
                            onAction(AccountAction.SaveAccount(account))
                            onAction(AccountAction.EditAccount(null))
                        },
                    )
                }
            }

            WaitForDialogType.NewPassword -> {
                SetPinDialog(
                    onDismissRequest = onDismissRequest,
                    onSet = { newLockPin ->
                        onAction(AccountAction.EditAccount(account.copy(lockPin = newLockPin)))
                    },
                )
            }

            WaitForDialogType.DeleteAccount -> {
                SheetAlertDialog(
                    onDismissRequest = onDismissRequest,
                    title = {
                        Text(
                            text = stringResource(R.string.delete),
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    text = {
                        Text(text = stringResource(R.string.delete_message, account.name))
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                onAction(AccountAction.DeleteAccount(account.keyIndex))
                                onAction(AccountAction.EditAccount(null))
                                onDismissRequest()
                            },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        ) {
                            Text(text = stringResource(R.string.delete), fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        FilledTonalButton(
                            onClick = onDismissRequest,
                            shape = CircleShape,
                        ) {
                            Text(text = stringResource(R.string.cancel))
                        }
                    },
                )
            }

            WaitForDialogType.NewProfilePicture -> {
                SetPictureDialog(
                    account = account,
                    onDismissRequest = onDismissRequest,
                    onSet = { newImage ->
                        onAction(
                            AccountAction.EditAccount(
                                account.copy(
                                    defaultImageIndex = newImage,
                                    customImage = null,
                                )
                            )
                        )
                        onDismissRequest()
                    },
                )
            }

            WaitForDialogType.NewProfileUrl -> {
                SetUrlDialog(
                    onDismissRequest = onDismissRequest,
                    onSet = { newImage ->
                        onAction(AccountAction.EditAccount(account.copy(customImage = newImage)))
                        onDismissRequest()
                    },
                )
            }
        }
    }

    @Composable
    fun EditAccountDialog(
        exists: Boolean,
        account: Account,
        shapeIndex: Int,
        onAction: (AccountAction) -> Unit,
    ) {
        val context = LocalContext.current
        val haptics = rememberAppHaptics()
        val scope = rememberCoroutineScope()

        val galleryPicker =
            rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                val keyIndex = account.keyIndex
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val savedUri = AccountAvatarStorage.copyFromUri(context, uri, keyIndex)
                    if (!savedUri.isNullOrBlank()) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            onAction(AccountAction.EditAccount(account.copy(customImage = savedUri)))
                        }
                    }
                }
            }

        var pendingDialog by remember { mutableStateOf<WaitForDialogType?>(null) }
        pendingDialog?.let { waitType ->
            WaitForDialog(
                type = waitType,
                onDismissRequest = { pendingDialog = null },
                account = account,
                onAction = onAction,
            )
        }

        SheetAlertDialog(
            onDismissRequest = {
                onAction(AccountAction.EditAccount(null))
            },
            title = {
                Text(
                    text = if (exists) stringResource(R.string.edit_account) else stringResource(R.string.add_account),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            },
            confirmButton = {
                if (exists && account.keyIndex != 0) {
                    TextButton(
                        onClick = {
                            haptics.perform(HapticEvent.PRESS)
                            pendingDialog = WaitForDialogType.DeleteAccount
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(text = stringResource(R.string.delete), fontWeight = FontWeight.Bold)
                    }
                }
                Button(
                    onClick = {
                        haptics.perform(HapticEvent.CONFIRM)
                        if (account.lockPin == null) {
                            onAction(AccountAction.SaveAccount(account))
                            onAction(AccountAction.EditAccount(null))
                        } else {
                            pendingDialog = WaitForDialogType.Login
                        }
                    },
                    shape = CircleShape,
                ) {
                    Text(text = stringResource(R.string.sort_apply), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                FilledTonalButton(
                    onClick = {
                        haptics.perform(HapticEvent.PRESS)
                        onAction(AccountAction.EditAccount(null))
                    },
                    shape = CircleShape,
                ) {
                    Text(text = stringResource(R.string.cancel))
                }
            },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ProfileShapeCarousel(
                        account = account,
                        selectedShapeIndex = shapeIndex,
                        onShapeSelected = { newShapeIndex ->
                            if (account.shapeIndex != newShapeIndex) {
                                onAction(AccountAction.EditAccount(account.copy(shapeIndex = newShapeIndex)))
                            }
                        },
                    )

                    // Direct MD3E pill photo picker actions: Gallery (local storage), URL, Default avatars
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, alignment = Alignment.CenterHorizontally),
                    ) {
                        FilledTonalButton(
                            onClick = {
                                haptics.perform(HapticEvent.PRESS)
                                galleryPicker.launchSafe(arrayOf("image/*"))
                            },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.add_photo_alternate_24px),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(text = "Gallery", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        FilledTonalButton(
                            onClick = {
                                haptics.perform(HapticEvent.PRESS)
                                pendingDialog = WaitForDialogType.NewProfileUrl
                            },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(text = "URL", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        FilledTonalButton(
                            onClick = {
                                haptics.perform(HapticEvent.PRESS)
                                pendingDialog = WaitForDialogType.NewProfilePicture
                            },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(text = "Avatars", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    OutlinedTextField(
                        value = account.name,
                        onValueChange = { newText ->
                            val newName = if (newText.length <= 100) newText else newText.substring(0, 100)
                            onAction(AccountAction.EditAccount(account.copy(name = newName)))
                        },
                        singleLine = true,
                        label = { Text(stringResource(R.string.name)) },
                        shape = RoundedCornerShape(18.dp),
                        keyboardOptions = KeyboardOptions.Default.copy(
                            imeAction = ImeAction.Done,
                            keyboardType = KeyboardType.PersonName,
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (account.keyIndex != 0) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = stringResource(R.string.lock_profile),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Switch(
                                    checked = account.lockPin != null,
                                    onCheckedChange = {
                                        haptics.perform(HapticEvent.PRESS)
                                        pendingDialog = if (account.lockPin == null) {
                                            WaitForDialogType.NewPassword
                                        } else {
                                            WaitForDialogType.RemoveLock
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            },
        )
    }

    @Composable
    fun EnterPinDialog(
        expected: String,
        onDismissRequest: () -> Unit,
        onCorrect: () -> Unit,
    ) {
        var inputText by remember { mutableStateOf("") }
        var hasError by remember { mutableStateOf(false) }

        SheetAlertDialog(
            onDismissRequest = onDismissRequest,
            confirmButton = {},
            dismissButton = {
                FilledTonalButton(onClick = onDismissRequest, shape = CircleShape) {
                    Text(text = stringResource(R.string.cancel))
                }
            },
            title = {
                Text(text = stringResource(R.string.enter_pin), fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { newText ->
                            hasError = false
                            if (newText.length == expected.length) {
                                if (newText == expected) {
                                    onCorrect()
                                    onDismissRequest()
                                } else {
                                    inputText = ""
                                    hasError = true
                                }
                            } else {
                                inputText = newText
                            }
                        },
                        singleLine = true,
                        label = { Text(stringResource(R.string.pin)) },
                        shape = RoundedCornerShape(18.dp),
                        keyboardOptions = KeyboardOptions.Default.copy(
                            imeAction = ImeAction.Done,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.NumberPassword,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (hasError) {
                        Text(
                            text = stringResource(R.string.pin_error_incorrect),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
        )
    }

    @Composable
    fun SetPinDialog(onDismissRequest: () -> Unit, onSet: (String) -> Unit) {
        var inputText by remember { mutableStateOf("") }
        SheetAlertDialog(
            onDismissRequest = onDismissRequest,
            title = {
                Text(text = stringResource(R.string.enter_pin), fontWeight = FontWeight.Bold)
            },
            confirmButton = {
                if (inputText.length == 4) {
                    Button(
                        onClick = {
                            onSet(inputText)
                            onDismissRequest()
                        },
                        shape = CircleShape,
                    ) {
                        Text(text = stringResource(R.string.sort_apply), fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                FilledTonalButton(onClick = onDismissRequest, shape = CircleShape) {
                    Text(text = stringResource(R.string.cancel))
                }
            },
            text = {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { newText ->
                        val digits = newText.filter(Char::isDigit)
                        inputText = if (digits.length <= 4) digits else digits.substring(0, 4)
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.pin)) },
                    shape = RoundedCornerShape(18.dp),
                    keyboardOptions = KeyboardOptions.Default.copy(
                        imeAction = ImeAction.Done,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.NumberPassword,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }

    @Composable
    fun SetUrlDialog(onDismissRequest: () -> Unit, onSet: (String) -> Unit) {
        var inputText by remember { mutableStateOf("") }
        SheetAlertDialog(
            onDismissRequest = onDismissRequest,
            title = {
                Text(text = stringResource(R.string.edit_profile_image_title), fontWeight = FontWeight.Bold)
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (inputText.isNotBlank()) {
                            onSet(inputText.trim())
                            onDismissRequest()
                        }
                    },
                    shape = CircleShape,
                ) {
                    Text(text = stringResource(R.string.sort_apply), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                FilledTonalButton(onClick = onDismissRequest, shape = CircleShape) {
                    Text(text = stringResource(R.string.cancel))
                }
            },
            text = {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.edit_profile_image_hint)) },
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun SetPictureDialog(
        account: Account,
        onDismissRequest: () -> Unit,
        onSet: (Int) -> Unit,
    ) {
        SheetAlertDialog(
            properties = DialogProperties(usePlatformDefaultWidth = false),
            onDismissRequest = onDismissRequest,
            confirmButton = {},
            dismissButton = {
                FilledTonalButton(onClick = onDismissRequest, shape = CircleShape) {
                    Text(text = stringResource(R.string.cancel))
                }
            },
            title = {
                Text(text = stringResource(R.string.edit_profile_image_title), fontWeight = FontWeight.Bold)
            },
            text = {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, alignment = Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(12.dp, alignment = Alignment.CenterVertically),
                ) {
                    for (i in DataStoreHelper.profileImages.indices) {
                        AccountImage(
                            shapeKey = CastExpressiveShapes.distinctShapeKeyForIndex(i),
                            size = 76.dp,
                            edit = false,
                            showName = false,
                            selected = account.customImage == null && account.defaultImageIndex == i,
                            account = account.copy(
                                customImage = null,
                                defaultImageIndex = i,
                                lockPin = null,
                            ),
                            onClick = { onSet(i) },
                            onLongClick = {},
                        )
                    }
                }
            },
        )
    }

    /**
     * Metrolist-style horizontal snapping shape carousel matching the Cast & Crew carousel curve:
     * whichever expressive shape settles in the center becomes selected for this profile.
     */
    @Composable
    private fun ProfileShapeCarousel(
        account: Account,
        selectedShapeIndex: Int,
        onShapeSelected: (Int) -> Unit,
    ) {
        val haptics = rememberAppHaptics()
        val scope = rememberCoroutineScope()
        val shapeCount = CastExpressiveShapes.shapeCount.coerceAtLeast(1)
        val normalizedInitial = ((selectedShapeIndex % shapeCount) + shapeCount) % shapeCount
        val listState = androidx.compose.foundation.lazy.rememberLazyListState(
            initialFirstVisibleItemIndex = normalizedInitial
        )
        val snapFlingBehavior = androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior(
            lazyListState = listState
        )
        val image = account.customImage
            ?: DataStoreHelper.profileImages[account.defaultImageIndex % DataStoreHelper.profileImages.size]
        val itemSize = 96.dp
        val itemSpacing = 8.dp
        val density = LocalDensity.current

        val centeredIndex by remember(listState) {
            androidx.compose.runtime.derivedStateOf {
                val layoutInfo = listState.layoutInfo
                val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) * 0.5f
                var bestIdx = normalizedInitial
                var bestDist = Float.MAX_VALUE
                for (item in layoutInfo.visibleItemsInfo) {
                    val itemCenter = item.offset + item.size * 0.5f
                    val dist = kotlin.math.abs(itemCenter - viewportCenter)
                    if (dist < bestDist) {
                        bestDist = dist
                        bestIdx = item.index
                    }
                }
                bestIdx.coerceIn(0, shapeCount - 1)
            }
        }

        var lastReported by remember { mutableStateOf(normalizedInitial) }
        LaunchedEffect(centeredIndex) {
            if (centeredIndex != lastReported) {
                lastReported = centeredIndex
                haptics.perform(HapticEvent.SEGMENT_TICK)
                onShapeSelected(centeredIndex)
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            androidx.compose.foundation.layout.BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp),
                contentAlignment = Alignment.Center,
            ) {
                val horizontalPad = ((maxWidth - itemSize) * 0.5f).coerceAtLeast(0.dp)
                val itemPx = with(density) { (itemSize + itemSpacing).toPx() }.coerceAtLeast(1f)
                androidx.compose.foundation.lazy.LazyRow(
                    state = listState,
                    flingBehavior = snapFlingBehavior,
                    contentPadding = PaddingValues(horizontal = horizontalPad),
                    horizontalArrangement = Arrangement.spacedBy(itemSpacing),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(count = shapeCount, key = { it }) { index ->
                        val shapeKey = remember(index) { CastExpressiveShapes.distinctShapeKeyForIndex(index) }
                        val shape = remember(shapeKey) { ExpressiveAccountShape(shapeKey) }
                        val isCenter = index == centeredIndex
                        val clickableSource = remember { MutableInteractionSource() }
                        Box(
                            modifier = Modifier
                                .size(itemSize)
                                .graphicsLayer {
                                    val layoutInfo = listState.layoutInfo
                                    val viewportCenter =
                                        (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) * 0.5f
                                    val info = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                                    val normDist = if (info != null) {
                                        (kotlin.math.abs((info.offset + info.size * 0.5f) - viewportCenter) / itemPx)
                                            .coerceIn(0f, 2f)
                                    } else {
                                        1.5f
                                    }
                                    // Exact Metrolist-style uniform shrink curve (no horizontal squeeze).
                                    val scale = when {
                                        normDist <= 1f -> 1f - 0.36f * normDist
                                        else -> (0.64f - 0.22f * (normDist - 1f)).coerceAtLeast(0.38f)
                                    }
                                    scaleX = scale
                                    scaleY = scale
                                    alpha = (1f - 0.34f * normDist).coerceIn(0.38f, 1f)
                                }
                                .combinedClickable(
                                    interactionSource = clickableSource,
                                    indication = null,
                                    onClick = {
                                        haptics.perform(HapticEvent.PRESS)
                                        scope.launch { listState.animateScrollToItem(index) }
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            AsyncImage(
                                model = image,
                                contentDescription = account.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(shape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .then(
                                        if (isCenter) {
                                            Modifier.border(
                                                width = 3.dp,
                                                color = MaterialTheme.colorScheme.primary,
                                                shape = shape,
                                            )
                                        } else {
                                            Modifier
                                        }
                                    ),
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Swipe to choose shape",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}