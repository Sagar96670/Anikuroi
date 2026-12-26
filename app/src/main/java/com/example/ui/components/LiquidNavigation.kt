/*
 * Bottom navigation capsule and physics adapted from:
 * - Kyant0/AndroidLiquidGlass catalog LiquidBottomTabs.kt & DampedDragAnimation.kt
 *   (Apache License 2.0, Copyright 2025 Kyant)
 * - ntvien/liquid-glass LiquidTabBar.kt (Apache License 2.0, Copyright 2026 ntvien)
 * - styropyr0/PrismalAGSL droplet_magnify.agsl (MIT License, Copyright (c) 2026 Saurav Sajeev)
 *
 * Refined for CineVault 6.0:
 * - Liquid Glass: 5-tab main capsule (Home | Live TV or Radio | Downloads | Library | Settings)
 *   plus a separate circular Search button on the right (8 dp gap, matching height & material).
 * - Liquid Search dock: replaces the dock with [Home] + [Back | Search field | Clear], IME-aware.
 * - Minimal & Boxy Legacy: flat/rectangular single docked bar with all 6 tabs (Search second, Settings integrated).
 */

package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.glass.CineBackdrop
import com.example.ui.glass.CineDropletSpring
import com.example.ui.glass.CineGlassHighlight
import com.example.ui.glass.CineGlassInnerShadow
import com.example.ui.glass.CineGlassShadow
import com.example.ui.glass.CineInteractiveHighlight
import com.example.ui.glass.LocalGlassBackdrop
import com.example.ui.glass.LocalGlassTier
import com.example.ui.glass.drawCineGlass
import com.example.ui.theme.Appearance
import com.example.ui.theme.CineHaptics
import com.example.ui.theme.systemAnimationsEnabled
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

data class LiquidNavItem(
    val id: String,
    val label: String,
    val icon: ImageVector
)

val FloatingNavHeight = 58.dp
val FloatingNavGap = 8.dp

/**
 * Dual floating Liquid Glass bottom navigation:
 * - Main capsule: 5 tabs (Home | Live TV or Radio | Downloads | Library | Settings).
 * - Separate circular Search button on the right (8 dp gap, matching height & material).
 * - Minimal & Boxy Legacy: single docked bar with all 6 items in order (Search second, Settings integrated).
 */
@Composable
fun LiquidGlassNavigation(
    items: List<LiquidNavItem>,
    dockedItems: List<LiquidNavItem> = items,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    onDockedSelected: (Int) -> Unit = onSelected,
    modifier: Modifier = Modifier,
    backdrop: CineBackdrop = LocalGlassBackdrop.current,
    hapticsEnabled: Boolean = Appearance.hapticsEnabled,
    searchSelected: Boolean = false,
    onSearchClick: (() -> Unit)? = null,
    seasonalOverlay: @Composable BoxScope.() -> Unit = {}
) {
    if (items.isEmpty()) return
    val minimal = Appearance.isMinimal
    val legacyBoxy = Appearance.isLegacy
    val context = LocalContext.current
    val systemAnimate = remember(context) { systemAnimationsEnabled(context) }
    val animate = Appearance.animationsEnabled && systemAnimate

    if (minimal || legacyBoxy) {
        val safeDocked = selectedIndex.coerceIn(0, (dockedItems.size - 1).coerceAtLeast(0))
        DockedBottomNavigation(
            items = dockedItems,
            safeSelected = safeDocked,
            onSelected = onDockedSelected,
            hapticsEnabled = hapticsEnabled,
            boxyLegacy = legacyBoxy,
            seasonalOverlay = seasonalOverlay,
            modifier = modifier
        )
        return
    }

    val safeSelected = selectedIndex.coerceIn(0, items.lastIndex)
    val dark = Appearance.resolvedDark
    val amoled = Appearance.isAmoled
    val palette = Appearance.palette
    val accent = Appearance.accent
    val tier = LocalGlassTier.current
    val view = LocalView.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val latestSelected = rememberUpdatedState(safeSelected)
    val latestOnSelected = rememberUpdatedState(onSelected)
    val latestHaptics = rememberUpdatedState(hapticsEnabled)

    val capsuleTint = when {
        amoled -> Color(0xFF0A0A10).copy(alpha = GlassDensity.NAV_AMOLED)
        dark -> Color(0xFF13131A).copy(alpha = GlassDensity.NAV_DARK)
        else -> Color(0xFFFAFAFC).copy(alpha = GlassDensity.NAV_LIGHT)
    }
    val legacyCapsuleFill = when {
        amoled -> Color(0xFF0D0D12).copy(alpha = 0.88f)
        dark -> Color(0xFF1A1A22).copy(alpha = 0.84f)
        else -> Color(0xFFFFFFFF).copy(alpha = 0.90f)
    }
    val borderFallback = if (dark) Color.White.copy(alpha = 0.16f) else palette.outline

    val droplet = remember(scope, items.size) {
        CineDropletSpring(
            animationScope = scope,
            initialValue = safeSelected.toFloat(),
            valueRange = 0f..(items.size - 1).coerceAtLeast(0).toFloat(),
            pressedScale = 1.10f
        )
    }
    val panelOffsetAnim = remember { Animatable(0f) }

    var dragging by remember { mutableStateOf(false) }
    var dragLastTab by remember { mutableIntStateOf(safeSelected) }
    var dragCurrentIndex by remember { mutableFloatStateOf(safeSelected.toFloat()) }

    LaunchedEffect(safeSelected, animate, items.size) {
        if (!dragging) {
            droplet.animateTo(safeSelected.toFloat(), animate)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BoxWithConstraints(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            val outerWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val innerPadPx = with(density) { 4.dp.toPx() }
            val innerWidthPx = (outerWidthPx - innerPadPx * 2f).coerceAtLeast(1f)
            val tabWidthPx = innerWidthPx / items.size
            val lastIndex = (items.size - 1).toFloat()

            val panelOffsetPx by remember(density, outerWidthPx) {
                derivedStateOf {
                    val fraction = (panelOffsetAnim.value / outerWidthPx).coerceIn(-1f, 1f)
                    with(density) {
                        2.5.dp.toPx() * fraction.sign * EaseOut.transform(abs(fraction))
                    }
                }
            }

            val interactiveHighlight = remember(scope, dark) {
                CineInteractiveHighlight(
                    animationScope = scope,
                    glowColor = Color.White,
                    position = { size, _ ->
                        val slotX = if (isLtr) {
                            (droplet.value + 0.5f) * tabWidthPx + innerPadPx
                        } else {
                            size.width - (droplet.value + 0.5f) * tabWidthPx - innerPadPx
                        }
                        Offset(slotX, size.height / 2f)
                    }
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(FloatingNavHeight)
                    .graphicsLayer {
                        translationX = if (animate) panelOffsetPx else 0f
                        val p = if (animate) droplet.pressProgress else 0f
                        val expand = 1f + (with(density) { 6.dp.toPx() } / outerWidthPx) * p
                        scaleX = expand
                        scaleY = 1f + 0.02f * p
                    }
                    .drawCineGlass(
                        backdrop = backdrop,
                        shape = { CircleShape },
                        tier = tier,
                        effects = { d ->
                            with(d) {
                                blurRadiusPx = 5.5.dp.toPx()
                                refractionHeightPx = 15.dp.toPx()
                                refractionAmountPx = 16.dp.toPx()
                                depthEffect = true
                                magnification = 0.04f
                                saturation = if (dark) 1.08f else 1.05f
                            }
                        },
                        highlight = {
                            CineGlassHighlight(
                                width = 0.9.dp,
                                blurRadius = 0.4.dp,
                                alpha = if (dark) 0.52f else 0.72f,
                                color = Color.White.copy(alpha = if (dark) 0.24f else 0.52f),
                                angleDegrees = 90f,
                                falloff = 1.8f
                            )
                        },
                        shadow = {
                            CineGlassShadow(
                                radius = 10.dp,
                                offset = DpOffset(0.dp, 3.5.dp),
                                color = Color.Black.copy(alpha = if (dark) 0.30f else 0.13f),
                                alpha = 1f
                            )
                        },
                        onDrawSurface = { drawRect(capsuleTint) },
                        fallbackSurfaceColor = legacyCapsuleFill,
                        fallbackBorderColor = borderFallback
                    )
                    .then(if (animate) interactiveHighlight.drawModifier else Modifier)
                    .then(if (animate) interactiveHighlight.pointerModifier else Modifier)
                    .pointerInput(items.size, tabWidthPx, animate, isLtr) {
                        detectHorizontalDragGestures(
                            onDragStart = { startOffset ->
                                dragging = true
                                val rawPos = if (isLtr) {
                                    (startOffset.x - innerPadPx) / tabWidthPx - 0.5f
                                } else {
                                    (size.width - startOffset.x - innerPadPx) / tabWidthPx - 0.5f
                                }
                                val startValue = if (abs(rawPos - droplet.value) <= 1.1f) {
                                    droplet.value
                                } else {
                                    rawPos.coerceIn(0f, lastIndex)
                                }
                                dragCurrentIndex = startValue
                                dragLastTab = startValue.roundToInt().coerceIn(0, items.lastIndex)
                                if (animate) droplet.press()
                                if (startValue != droplet.value) droplet.snapTo(startValue)
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                val delta = (dragAmount / tabWidthPx) * if (isLtr) 1f else -1f
                                val next = (dragCurrentIndex + delta).coerceIn(0f, lastIndex)
                                dragCurrentIndex = next
                                if (animate) {
                                    droplet.updateValue(next)
                                    scope.launch {
                                        panelOffsetAnim.snapTo(panelOffsetAnim.value + dragAmount)
                                    }
                                } else {
                                    droplet.snapTo(next)
                                }
                                val nearest = next.roundToInt().coerceIn(0, items.lastIndex)
                                if (nearest != dragLastTab) {
                                    dragLastTab = nearest
                                    if (latestHaptics.value) CineHaptics.tick(view)
                                }
                            },
                            onDragEnd = {
                                val target = dragCurrentIndex.roundToInt().coerceIn(0, items.lastIndex)
                                dragging = false
                                droplet.animateTo(target.toFloat(), animate)
                                if (animate) {
                                    scope.launch {
                                        panelOffsetAnim.animateTo(
                                            0f,
                                            spring(dampingRatio = 0.8f, stiffness = 320f)
                                        )
                                    }
                                }
                                if (target != latestSelected.value) {
                                    latestOnSelected.value(target)
                                }
                            },
                            onDragCancel = {
                                val target = latestSelected.value
                                dragging = false
                                droplet.animateTo(target.toFloat(), animate)
                                if (animate) {
                                    scope.launch {
                                        panelOffsetAnim.animateTo(
                                            0f,
                                            spring(dampingRatio = 0.8f, stiffness = 320f)
                                        )
                                    }
                                }
                            }
                        )
                    }
            ) {
                if (!searchSelected) {
                    val pillTint = accent.copy(alpha = if (dark) 0.22f else 0.14f)
                    val restNeutralTint = if (dark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f)
                    val dropletBase = lerp(restNeutralTint, pillTint, 0.58f)
                    val legacyPillFill = accent.copy(alpha = if (dark) 0.24f else 0.16f)

                    Box(
                        modifier = Modifier
                            .padding(horizontal = 4.dp, vertical = 5.dp)
                            .fillMaxHeight()
                            .width(with(density) { tabWidthPx.toDp() })
                            .graphicsLayer {
                                val pos = droplet.value
                                translationX = if (isLtr) pos * tabWidthPx else (lastIndex - pos) * tabWidthPx
                                if (animate) {
                                    val v = (droplet.velocity / 4.5f).coerceIn(-0.14f, 0.14f)
                                    val stretch = abs(v)
                                    scaleX = (droplet.scaleX + stretch * 0.40f).coerceIn(0.95f, 1.24f)
                                    scaleY = (droplet.scaleY - stretch * 0.22f).coerceIn(0.90f, 1.15f)
                                }
                                transformOrigin = TransformOrigin(0.5f, 0.5f)
                            }
                            .drawCineGlass(
                                backdrop = backdrop,
                                shape = { CircleShape },
                                tier = tier,
                                effects = { d ->
                                    with(d) {
                                        val p = if (animate) droplet.pressProgress else 0f
                                        blurRadiusPx = (1.5.dp + 0.8.dp * p).toPx()
                                        refractionHeightPx = (7.dp + 5.dp * p).toPx()
                                        refractionAmountPx = (7.dp + 6.dp * p).toPx()
                                        depthEffect = true
                                        magnification = 0.02f + 0.04f * p
                                        chromaticAberration = false
                                        saturation = 1.08f
                                    }
                                },
                                highlight = {
                                    val p = if (animate) droplet.pressProgress else 0f
                                    CineGlassHighlight(
                                        width = 0.85.dp,
                                        blurRadius = 0.35.dp,
                                        alpha = 0.40f + 0.20f * p,
                                        color = Color.White.copy(alpha = if (dark) 0.26f else 0.55f),
                                        angleDegrees = 90f,
                                        falloff = 1.7f
                                    )
                                },
                                shadow = {
                                    val p = if (animate) droplet.pressProgress else 0f
                                    CineGlassShadow(
                                        radius = 4.dp + 2.dp * p,
                                        offset = DpOffset(0.dp, 1.dp + 1.dp * p),
                                        color = Color.Black.copy(alpha = if (dark) 0.20f else 0.09f),
                                        alpha = 0.28f + 0.40f * p
                                    )
                                },
                                innerShadow = {
                                    val p = if (animate) droplet.pressProgress else 0f
                                    CineGlassInnerShadow(
                                        radius = 4.dp,
                                        offset = DpOffset(0.dp, 1.dp),
                                        color = Color.Black.copy(alpha = if (dark) 0.18f else 0.07f),
                                        alpha = p * 0.55f
                                    )
                                },
                                onDrawSurface = {
                                    val p = if (animate) droplet.pressProgress else 0f
                                    drawRect(dropletBase.copy(alpha = dropletBase.alpha * (1f - 0.30f * p)))
                                },
                                fallbackSurfaceColor = legacyPillFill,
                                fallbackBorderColor = accent.copy(alpha = if (dark) 0.36f else 0.28f)
                            )
                            .testTag("nav_indicator")
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 4.dp)
                        .selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items.forEachIndexed { index, item ->
                        val selected = !searchSelected && index == safeSelected
                        val activeFraction by remember(index, searchSelected) {
                            derivedStateOf {
                                if (searchSelected) 0f
                                else (1f - abs(droplet.value - index.toFloat())).coerceIn(0f, 1f)
                            }
                        }
                        val interactionSource = remember(item.id) { MutableInteractionSource() }
                        val itemTint = lerp(palette.textSecondary, palette.textPrimary, activeFraction)

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .testTag("nav_${item.id}")
                                .selectable(
                                    selected = selected,
                                    interactionSource = interactionSource,
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = {
                                        if (searchSelected || index != safeSelected) {
                                            if (hapticsEnabled) CineHaptics.tick(view)
                                            onSelected(index)
                                        }
                                    }
                                ),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                tint = itemTint,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(Modifier.height(1.dp))
                            Text(
                                text = item.label,
                                color = itemTint,
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                fontWeight = if (activeFraction > 0.5f) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Clip
                            )
                        }
                    }
                }
            }

            // Unclipped slot along the straight top edge of the main capsule (for Santa walker).
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 26.dp)
                    .height(40.dp)
                    .offset(y = (-40).dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                seasonalOverlay()
            }
        }

        // Detached circular Liquid Glass Search button matching height & material.
        if (onSearchClick != null) {
            Spacer(Modifier.width(FloatingNavGap))
            val searchTint = if (searchSelected) {
                accent.copy(alpha = if (dark) 0.28f else 0.20f)
            } else {
                capsuleTint
            }
            val searchIconTint = if (searchSelected) Appearance.accentContent else palette.textPrimary
            Box(
                modifier = Modifier
                    .size(FloatingNavHeight)
                    .drawCineGlass(
                        backdrop = backdrop,
                        shape = { CircleShape },
                        tier = tier,
                        effects = { d ->
                            with(d) {
                                blurRadiusPx = 5.5.dp.toPx()
                                refractionHeightPx = 15.dp.toPx()
                                refractionAmountPx = 16.dp.toPx()
                                depthEffect = true
                                magnification = 0.04f
                                saturation = if (dark) 1.08f else 1.05f
                            }
                        },
                        highlight = {
                            CineGlassHighlight(
                                width = 0.9.dp,
                                blurRadius = 0.4.dp,
                                alpha = if (dark) 0.52f else 0.72f,
                                color = Color.White.copy(alpha = if (dark) 0.24f else 0.52f),
                                angleDegrees = 90f,
                                falloff = 1.8f
                            )
                        },
                        shadow = {
                            CineGlassShadow(
                                radius = 10.dp,
                                offset = DpOffset(0.dp, 3.5.dp),
                                color = Color.Black.copy(alpha = if (dark) 0.30f else 0.13f),
                                alpha = 1f
                            )
                        },
                        onDrawSurface = { drawRect(searchTint) },
                        fallbackSurfaceColor = if (searchSelected) accent.copy(alpha = if (dark) 0.26f else 0.18f) else legacyCapsuleFill,
                        fallbackBorderColor = if (searchSelected) accent.copy(alpha = 0.45f) else borderFallback
                    )
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            if (!searchSelected && hapticsEnabled) CineHaptics.tick(view)
                            onSearchClick()
                        }
                    )
                    .testTag("nav_search"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = "Search",
                    tint = searchIconTint,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

/**
 * Liquid Search dock replacing the bottom bar when Search is active in Liquid Glass mode:
 * `[Home]` (routes directly to the active mode's Home) + `[Back | Search field | Clear]`.
 * IME-aware without double-applying navigation bar insets.
 */
@Composable
fun LiquidSearchDock(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onBackClick: () -> Unit,
    onHomeClick: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: CineBackdrop = LocalGlassBackdrop.current,
    requestFocusOnMount: Boolean = true
) {
    val dark = Appearance.resolvedDark
    val amoled = Appearance.isAmoled
    val palette = Appearance.palette
    val tier = LocalGlassTier.current
    val view = LocalView.current
    val density = LocalDensity.current
    val focusRequester = remember { FocusRequester() }
    val imeOpen = WindowInsets.ime.getBottom(density) > 0
    val context = LocalContext.current
    val animate = Appearance.animationsEnabled && remember(context) { systemAnimationsEnabled(context) }
    val expansion = remember { Animatable(if (animate) 0f else 1f) }
    var isExiting by remember { mutableStateOf(false) }
    val exitScope = rememberCoroutineScope()
    val smoothEasing = remember { androidx.compose.animation.core.CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
    // Only the glass expands. Keyboard changes and typing must never restart the transition.
    LaunchedEffect(animate) {
        if (animate) expansion.animateTo(1f, tween(460, easing = smoothEasing))
        else expansion.snapTo(1f)
    }

    fun collapseAndRun(action: () -> Unit) {
        if (!animate || isExiting) {
            action()
            return
        }
        isExiting = true
        exitScope.launch {
            expansion.animateTo(0f, tween(360, easing = smoothEasing))
            action()
        }
    }

    // Shrink Home circle 58 -> 42 dp (icon 26 -> 21 dp) smoothly when keyboard opens; keep >= 48 dp touch target.
    val homeVisualSize by animateDpAsState(
        targetValue = if (imeOpen) 42.dp else FloatingNavHeight,
        animationSpec = if (animate) tween(320, easing = smoothEasing) else tween(0),
        label = "search_home_size"
    )
    val homeIconSize by animateDpAsState(
        targetValue = if (imeOpen) 21.dp else 26.dp,
        animationSpec = if (animate) tween(320, easing = smoothEasing) else tween(0),
        label = "search_home_icon"
    )

    LaunchedEffect(requestFocusOnMount) {
        if (requestFocusOnMount) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    val capsuleTint = when {
        amoled -> Color(0xFF0A0A10).copy(alpha = GlassDensity.NAV_AMOLED + 0.08f)
        dark -> Color(0xFF13131A).copy(alpha = GlassDensity.NAV_DARK + 0.08f)
        else -> Color(0xFFFAFAFC).copy(alpha = GlassDensity.NAV_LIGHT + 0.06f)
    }
    val legacyFill = if (dark) Color(0xFF1A1A22).copy(alpha = 0.92f) else Color.White.copy(alpha = 0.95f)
    val borderFallback = if (dark) Color.White.copy(alpha = 0.16f) else palette.outline

    // Apply max(IME, navigationBars) ONCE — never double-pad on top of keyboard!
    // Leave an explicit 8dp clearance above Gboard / navigation bar.
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Detached circular Home button (48 dp hit target guaranteed even while visually 42 dp).
        Box(
            modifier = Modifier
                .size(maxOf(homeVisualSize, 48.dp))
                .graphicsLayer {
                    alpha = expansion.value
                    scaleX = .86f + .14f * alpha
                    scaleY = scaleX
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button
                ) {
                    if (Appearance.hapticsEnabled) CineHaptics.tick(view)
                    collapseAndRun(onHomeClick)
                }
                .testTag("search_dock_home"),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(homeVisualSize)
                    .drawCineGlass(
                        backdrop = backdrop,
                        shape = { CircleShape },
                        tier = tier,
                        effects = { d ->
                            with(d) {
                                blurRadiusPx = 5.5.dp.toPx()
                                refractionHeightPx = 15.dp.toPx()
                                refractionAmountPx = 16.dp.toPx()
                                depthEffect = true
                                magnification = 0.04f
                                saturation = if (dark) 1.08f else 1.05f
                            }
                        },
                        highlight = {
                            CineGlassHighlight(
                                width = 0.9.dp,
                                blurRadius = 0.4.dp,
                                alpha = if (dark) 0.52f else 0.72f,
                                color = Color.White.copy(alpha = if (dark) 0.24f else 0.52f),
                                angleDegrees = 90f,
                                falloff = 1.8f
                            )
                        },
                        shadow = {
                            CineGlassShadow(
                                radius = 10.dp,
                                offset = DpOffset(0.dp, 3.5.dp),
                                color = Color.Black.copy(alpha = if (dark) 0.30f else 0.13f),
                                alpha = 1f
                            )
                        },
                        onDrawSurface = { drawRect(capsuleTint) },
                        fallbackSurfaceColor = legacyFill,
                        fallbackBorderColor = borderFallback
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Home,
                    contentDescription = "Home",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(homeIconSize)
                )
            }
        }

        Spacer(Modifier.width(FloatingNavGap))

        // Keep the field at its final width and focusable from the first frame. The
        // glass starts at the detached Search button and grows from the trailing edge.
        Box(
            modifier = Modifier.weight(1f).height(FloatingNavHeight),
            contentAlignment = Alignment.CenterEnd
        ) {
            Box(
                Modifier.matchParentSize()
                    .layout { measurable, constraints ->
                        val full = constraints.maxWidth
                        val start = minOf(constraints.maxHeight, full)
                        val width = start + ((full - start) * expansion.value).roundToInt()
                        val glass = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                        layout(full, constraints.maxHeight) { glass.placeRelative(full - width, 0) }
                    }
                    .drawCineGlass(
                        backdrop = backdrop,
                        shape = { CircleShape },
                        tier = tier,
                        effects = { d ->
                            with(d) {
                                blurRadiusPx = 6.dp.toPx()
                                refractionHeightPx = 15.dp.toPx()
                                refractionAmountPx = 16.dp.toPx()
                                depthEffect = true
                                magnification = 0.03f
                                saturation = if (dark) 1.08f else 1.05f
                            }
                        },
                        highlight = {
                            CineGlassHighlight(
                                width = 0.9.dp,
                                blurRadius = 0.4.dp,
                                alpha = if (dark) 0.52f else 0.72f,
                                color = Color.White.copy(alpha = if (dark) 0.24f else 0.52f),
                                angleDegrees = 90f,
                                falloff = 1.8f
                            )
                        },
                        shadow = {
                            CineGlassShadow(
                                radius = 10.dp,
                                offset = DpOffset(0.dp, 3.5.dp),
                                color = Color.Black.copy(alpha = if (dark) 0.30f else 0.13f),
                                alpha = 1f
                            )
                        },
                        onDrawSurface = { drawRect(capsuleTint) },
                        fallbackSurfaceColor = legacyFill,
                        fallbackBorderColor = borderFallback
                    )
            )
            Box(
                Modifier.size(FloatingNavHeight).graphicsLayer {
                    alpha = (1f - expansion.value / .64f).coerceIn(0f, 1f)
                },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.Search, null, Modifier.size(22.dp), tint = palette.textPrimary)
            }
            Row(
                modifier = Modifier.fillMaxSize()
                    .graphicsLayer { alpha = ((expansion.value - .55f) / .45f).coerceIn(0f, 1f) }
                    .drawWithContent {
                        val hidden = (size.width - size.height).coerceAtLeast(0f) * (1f - expansion.value)
                        val rtl = layoutDirection == LayoutDirection.Rtl
                        clipRect(left = if (rtl) 0f else hidden, right = if (rtl) size.width - hidden else size.width) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { collapseAndRun(onBackClick) },
                    modifier = Modifier.size(48.dp).testTag("search_dock_back")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Exit search",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(21.dp)
                    )
                }

                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            color = palette.textSecondary,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = palette.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal
                        ),
                        cursorBrush = SolidColor(Appearance.accentContent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyUp &&
                                    (event.key == Key.Enter || event.key == Key.NumPadEnter)
                                ) {
                                    onSubmit()
                                    true
                                } else false
                            }
                            .testTag("search_dock_input")
                    )
                }

                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = onClear,
                        modifier = Modifier.size(40.dp).testTag("search_dock_clear")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Clear search",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onSubmit,
                        modifier = Modifier.size(44.dp).testTag("search_dock_submit")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = "Search",
                            tint = Appearance.accentContent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    Spacer(Modifier.width(12.dp))
                }
            }
        }
    }
}

/**
 * Classic docked bottom bar for Minimal and Boxy Legacy styles.
 * Holds all 6 destinations in order: Home | Search | Live TV or Radio | Downloads | Library | Settings.
 */
@Composable
private fun DockedBottomNavigation(
    items: List<LiquidNavItem>,
    safeSelected: Int,
    onSelected: (Int) -> Unit,
    hapticsEnabled: Boolean,
    boxyLegacy: Boolean,
    seasonalOverlay: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = Appearance.palette
    val accentContent = Appearance.accentContent
    val view = LocalView.current

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(if (boxyLegacy) palette.surfaceElevated else palette.surface)
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(palette.outline)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(FloatingNavHeight)
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEachIndexed { index, item ->
                    val selected = index == safeSelected
                    val interactionSource = remember(item.id) { MutableInteractionSource() }
                    val itemTint = if (selected) accentContent else palette.textSecondary
                    val labelColor = if (selected) palette.textPrimary else palette.textSecondary

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .testTag("nav_${item.id}")
                            .selectable(
                                selected = selected,
                                interactionSource = interactionSource,
                                indication = null,
                                role = Role.Tab,
                                onClick = {
                                    if (index != safeSelected) {
                                        if (hapticsEnabled) CineHaptics.tick(view)
                                        onSelected(index)
                                    }
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (selected) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .width(if (boxyLegacy) 34.dp else 24.dp)
                                    .height(if (boxyLegacy) 3.dp else 2.dp)
                                    .background(accentContent)
                                    .testTag("nav_indicator")
                            )
                        }
                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                tint = itemTint,
                                modifier = Modifier.size(19.dp)
                            )
                            Text(
                                text = item.label,
                                color = labelColor,
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Clip
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = if (boxyLegacy) 24.dp else 36.dp)
                .height(40.dp)
                .offset(y = (-40).dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            seasonalOverlay()
        }
    }
}

/** Backwards-compatible wrapper used by existing screens. */
@Composable
fun LiquidNavigationBar(
    items: List<LiquidNavItem>,
    dockedItems: List<LiquidNavItem> = items,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    onDockedSelected: (Int) -> Unit = onSelected,
    modifier: Modifier = Modifier,
    backdrop: CineBackdrop = LocalGlassBackdrop.current,
    searchSelected: Boolean = false,
    onSearchClick: (() -> Unit)? = null,
    seasonalOverlay: @Composable BoxScope.() -> Unit = {}
) {
    LiquidGlassNavigation(
        items = items,
        dockedItems = dockedItems,
        selectedIndex = selectedIndex,
        onSelected = onSelected,
        onDockedSelected = onDockedSelected,
        modifier = modifier,
        backdrop = backdrop,
        searchSelected = searchSelected,
        onSearchClick = onSearchClick,
        seasonalOverlay = seasonalOverlay
    )
}
