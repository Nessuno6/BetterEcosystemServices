package com.deangelis.notificationsync.ui

import android.view.HapticFeedbackConstants
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.PI
import kotlin.math.sin
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import com.deangelis.notificationsync.R
import com.deangelis.notificationsync.ui.theme.OneUi
import com.deangelis.notificationsync.ui.theme.OneUiDimens
import com.deangelis.notificationsync.ui.theme.OneUiGray
import com.deangelis.notificationsync.ui.theme.OneUiShapes
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val GroupRadius = 26.dp
private val RowPaddingH = 16.dp
private val SectionLabelStart = 14.dp
private val CompactBarHeight = OneUiDimens.ToolbarHeight
private val MaxContentWidth = 640.dp

/** Height the floating bottom bar takes (56 + 8 + 16), so screens clear it when scrolled. */
val BottomBarSpace = OneUiDimens.BottomNavHeight + OneUiDimens.BottomNavOffset + 16.dp

/** Extra bottom padding for [OneUiScreen] while the floating bottom bar is showing. */
val LocalBottomBarInset = compositionLocalOf { 0.dp }

/** An action rendered in the hero bar and docked into the floating top-right glass pill on collapse. */
data class OneUiAction(
    @DrawableRes val icon: Int,
    val label: String,
    val onClick: () -> Unit,
)

/**
 * A row a search result points at: [item] is the key of the list item holding it, [rows] the titles
 * the row can show. With no titles, or none of them on screen, the whole item is pointed out.
 */
class ScrollTarget(val item: String, val rows: List<String>)

/** Set around a screen that a search result opened, so its [OneUiScreen] scrolls to the row and lights it up. */
val LocalScrollTarget = compositionLocalOf<ScrollTarget?> { null }

/** A search result being pointed out on its screen, and how brightly it glows right now. */
private class Spotlight(val target: ScrollTarget) {
    val glow = Animatable(0f)
    var rowBounds: Rect? = null
    var wholeItem by mutableStateOf(target.rows.isEmpty())
}

private val LocalSpotlight = compositionLocalOf<Spotlight?> { null }
private val LocalItemSpotlight = compositionLocalOf<Spotlight?> { null }

private class ItemKeys {
    var keys: List<Any?> = emptyList()
    var listTop = 0f
}

private class KeyedScope(private val inner: LazyListScope, private val spot: Spotlight?) : LazyListScope by inner {
    val keys = ArrayList<Any?>()

    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        keys += key
        val lit = spot?.takeIf { it.target.item == key }
        inner.item(key, contentType) {
            CompositionLocalProvider(LocalItemSpotlight provides lit) { content() }
        }
    }

    override fun items(
        count: Int,
        key: ((index: Int) -> Any)?,
        contentType: (index: Int) -> Any?,
        itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
    ) {
        for (i in 0 until count) keys += key?.invoke(i)
        inner.items(count, key, contentType, itemContent)
    }
}

private suspend fun reveal(s: Spotlight, state: LazyListState, items: ItemKeys, aim: Float, collapseRange: Float) {
    val index = withTimeoutOrNull(2_000) {
        var i = items.keys.indexOf(s.target.item)
        while (i < 0) {
            withFrameNanos {}
            i = items.keys.indexOf(s.target.item)
        }
        i
    } ?: return
    state.scrollToItem(index)
    repeat(3) { if (s.rowBounds == null) withFrameNanos {} }
    val row = s.rowBounds
    if (row == null) s.wholeItem = true
    val top = if (row != null) row.top - items.listTop
    else state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == s.target.item }?.offset?.toFloat()
    if (top != null) state.scrollBy(top - aim)
    val offset = state.firstVisibleItemScrollOffset.toFloat()
    if (collapseRange > 0f && state.firstVisibleItemIndex == 0 && offset > 0f && offset < collapseRange) {
        withFrameNanos {}
        val bottom = s.rowBounds?.let { it.bottom - items.listTop }
            ?: state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == s.target.item }?.let { (it.offset + it.size).toFloat() }
        if (bottom != null && bottom + offset < state.layoutInfo.viewportSize.height * 0.9f) state.scrollBy(-offset)
        else state.scrollBy(collapseRange - offset)
    }
    delay(250)
    repeat(2) {
        s.glow.animateTo(1f, tween(OneUiDuration.Dialog, easing = OneUiEasing.Default))
        s.glow.animateTo(0.3f, tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default))
    }
    s.glow.animateTo(1f, tween(OneUiDuration.Dialog, easing = OneUiEasing.Default))
    delay(400)
    s.glow.animateTo(0f, tween(OneUiDuration.PushEnter, easing = OneUiEasing.Default))
}

private fun Modifier.spotlight(s: Spotlight?, title: String, color: Color): Modifier {
    if (s == null || title !in s.target.rows) return this
    return onGloballyPositioned { s.rowBounds = it.boundsInRoot() }
        .drawBehind { if (!s.wholeItem) drawRect(color, alpha = 0.16f * s.glow.value) }
}

private fun Modifier.itemGlow(s: Spotlight?, color: Color): Modifier {
    if (s == null) return this
    return drawWithContent {
        drawContent()
        if (s.wholeItem) drawRect(color, alpha = 0.16f * s.glow.value)
    }
}

/**
 * One UI 9 screen shell: full-bleed edge-to-edge scrolling content with a 34.8% hero header
 * (auto-collapsed when window height < 480dp), progressive top/bottom blur veils, floating
 * glass back/action pills, and a 40dp glass go-to-top button.
 */
@Composable
fun OneUiScreen(
    title: String,
    subtitle: (@Composable () -> Unit)? = null,
    @DrawableRes logo: Int? = null,
    @DrawableRes navigationIcon: Int? = null,
    onNavigate: () -> Unit = {},
    actions: List<OneUiAction> = emptyList(),
    showActionsInHero: Boolean = true,
    content: LazyListScope.() -> Unit,
) {
    val c = OneUi.colors
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomInset = LocalBottomBarInset.current
    val sharedHaze = LocalHazeState.current
    val hazeState = sharedHaze ?: remember { HazeState() }
    val target = LocalScrollTarget.current
    val spot = remember(target) { target?.let(::Spotlight) }
    val items = remember { ItemKeys() }

    BoxWithConstraints(Modifier.fillMaxSize().background(c.background)) {
        // Rule 13 (09 §7.2): collapse hero header automatically when window height < 480dp.
        val shortWindow = maxHeight < OneUiDimens.ShortWindowHeight
        val heroHeight = if (shortWindow) {
            0.dp
        } else {
            val fraction = if (logo != null) 0.36f else OneUiDimens.HeroFraction
            (maxHeight * fraction).coerceIn(if (logo != null) 240.dp else 200.dp, 360.dp)
        }
        val sidePadding = max(OneUiDimens.PageMargin, (maxWidth - MaxContentWidth) / 2)

        val collapse by remember(heroHeight, shortWindow) {
            derivedStateOf {
                if (shortWindow || state.firstVisibleItemIndex > 0) 1f
                else {
                    val range = with(density) { (heroHeight - CompactBarHeight - statusTop).toPx().coerceAtLeast(1f) }
                    (state.firstVisibleItemScrollOffset / range).coerceIn(0f, 1f)
                }
            }
        }
        val showGoTop by remember { derivedStateOf { state.firstVisibleItemIndex > 4 } }

        if (spot != null) {
            val aim = with(density) { max(statusTop + CompactBarHeight + 16.dp, maxHeight * 0.28f).toPx() }
            val collapseRange = with(density) { (heroHeight - CompactBarHeight - statusTop).toPx().coerceAtLeast(0f) }
            LaunchedEffect(spot) { reveal(spot, state, items, aim, collapseRange) }
        }

        CompositionLocalProvider(LocalSpotlight provides spot) {
            LazyColumn(
                state = state,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    .imePadding()
                    .onGloballyPositioned { items.listTop = it.boundsInRoot().top },
                contentPadding = PaddingValues(
                    start = sidePadding,
                    end = sidePadding,
                    top = if (shortWindow) statusTop + CompactBarHeight + 4.dp else 0.dp,
                    bottom = navBottom + if (bottomInset > 0.dp) bottomInset else 24.dp,
                ),
            ) {
                val list = KeyedScope(this, spot)
                if (!shortWindow) {
                    list.item(key = "__header") {
                        Box(Modifier.fillMaxWidth().height(heroHeight)) {
                            Column(
                                Modifier
                                    .align(Alignment.Center)
                                    .padding(top = statusTop + CompactBarHeight * 0.75f, start = 24.dp, end = 24.dp)
                                    .graphicsLayer {
                                        val s = 1f - 0.35f * collapse
                                        scaleX = s
                                        scaleY = s
                                        alpha = (1f - collapse * 1.6f).coerceIn(0f, 1f)
                                    },
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                if (logo != null) {
                                    androidx.compose.foundation.Image(
                                        painterResource(logo),
                                        contentDescription = null,
                                        modifier = Modifier.size(72.dp),
                                    )
                                    Spacer(Modifier.height(14.dp))
                                }
                                Text(
                                    title,
                                    style = OneUi.type.hero,
                                    color = c.text,
                                    textAlign = TextAlign.Center,
                                )
                                if (subtitle != null) {
                                    Spacer(Modifier.height(8.dp))
                                    subtitle()
                                }
                            }
                            if (actions.isNotEmpty() && showActionsInHero) {
                                Row(
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .height(CompactBarHeight)
                                        .padding(end = 2.dp)
                                        .graphicsLayer { alpha = (1f - collapse * 1.4f).coerceIn(0f, 1f) },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    actions.forEach { a ->
                                        Box(
                                            Modifier
                                                .size(OneUiDimens.ActionSlot)
                                                .recoilClickable(RecoilKind.Button, CircleShape, onClick = a.onClick),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                painterResource(a.icon),
                                                contentDescription = a.label,
                                                tint = c.text,
                                                modifier = Modifier.size(OneUiDimens.IconSize),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                list.content()
                items.keys = list.keys
            }
        }

        // Progressive top & bottom edge blur veils (Rule 7).
        // Top veil fades in as content scrolls under the status bar so the hero logo stays crisp at rest.
        if (collapse > 0.02f || shortWindow) {
            OneUiTopEdgeVeil(
                hazeState,
                Modifier
                    .align(Alignment.TopCenter)
                    .graphicsLayer { alpha = if (shortWindow) 1f else collapse },
            )
        }
        if (bottomInset > 0.dp) {
            OneUiBottomEdgeVeil(hazeState, Modifier.align(Alignment.BottomCenter))
        }

        // Floating compact toolbar: glass back circle + title fading in over the top veil.
        Row(
            Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    top = OneUiDimens.TopPillTopOffset,
                    start = OneUiDimens.TopPillEndMargin,
                    end = if (actions.isNotEmpty()) (OneUiDimens.TopPillEndMargin + 16.dp + OneUiDimens.ActionSlot * actions.size) else OneUiDimens.TopPillEndMargin,
                )
                .height(OneUiDimens.TopPillHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (navigationIcon != null) {
                OneUiGlassIconButton(
                    icon = navigationIcon,
                    contentDescription = "Back",
                    hazeState = hazeState,
                    onClick = onNavigate,
                )
                Spacer(Modifier.width(12.dp))
            } else {
                Spacer(Modifier.width(8.dp))
            }
            val titleAlpha = if (shortWindow) 1f else ((collapse - 0.55f) / 0.45f).coerceIn(0f, 1f)
            Text(
                title,
                style = OneUi.type.toolbarTitle,
                color = c.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.graphicsLayer { alpha = titleAlpha },
            )
        }

        // Floating top-right glass action pill (Rule 3): 48dp tall, statusBar+10, end 12.
        if (actions.isNotEmpty()) {
            val pillAlpha = if (shortWindow) 1f else ((collapse - 0.7f) / 0.3f).coerceIn(0f, 1f)
            if (pillAlpha > 0f) {
                OneUiTopActionPill(
                    actions = actions,
                    hazeState = hazeState,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = OneUiDimens.TopPillTopOffset, end = OneUiDimens.TopPillEndMargin)
                        .graphicsLayer { alpha = pillAlpha },
                )
            }
        }

        // Go-to-top 40dp glass circle, 8dp above the bottom bar (or safe bottom).
        val goTopBottom = if (bottomInset > 0.dp) OneUiDimens.BottomNavHeight + OneUiDimens.BottomNavOffset + 8.dp else 16.dp
        OneUiGoToTop(
            visible = showGoTop,
            hazeState = hazeState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = goTopBottom),
            onClick = { scope.launch { state.animateScrollToItem(0) } },
        )
    }
}

/** Floating 48dp glass circle icon button (e.g. Back). */
@Composable
fun OneUiGlassIconButton(
    @DrawableRes icon: Int,
    contentDescription: String,
    hazeState: HazeState?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tick = rememberTick()
    Box(
        modifier
            .size(OneUiDimens.TopPillHeight)
            .oneUiGlass(hazeState, CircleShape)
            .recoilClickable(RecoilKind.Button, CircleShape) { tick(); onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon),
            contentDescription = contentDescription,
            tint = OneUi.colors.text,
            modifier = Modifier.size(OneUiDimens.IconSize),
        )
    }
}

/** Top-right glass action pill: 48dp tall, 40dp per action + 4dp horizontal padding. */
@Composable
fun OneUiTopActionPill(
    actions: List<OneUiAction>,
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
) {
    val tick = rememberTick()
    Row(
        modifier
            .height(OneUiDimens.TopPillHeight)
            .oneUiGlass(hazeState, CircleShape)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        actions.forEach { a ->
            Box(
                Modifier
                    .size(OneUiDimens.ActionSlot)
                    .recoilClickable(RecoilKind.Button, CircleShape) { tick(); a.onClick() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(a.icon),
                    contentDescription = a.label,
                    tint = OneUi.colors.text,
                    modifier = Modifier.size(OneUiDimens.IconSize),
                )
            }
        }
    }
}

/** Go-to-top: 40dp glass circle, fades/scales in (200ms) once [visible]. */
@Composable
fun OneUiGoToTop(
    visible: Boolean,
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tick = rememberTick()
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(OneUiDuration.GoToTop, easing = OneUiEasing.Default)) +
            scaleIn(tween(OneUiDuration.GoToTop, easing = OneUiEasing.Default), initialScale = 0.8f),
        exit = fadeOut(tween(OneUiDuration.Short, easing = OneUiEasing.Exit)) +
            scaleOut(tween(OneUiDuration.Short, easing = OneUiEasing.Exit), targetScale = 0.8f),
    ) {
        Box(
            Modifier
                .size(OneUiDimens.GoToTop)
                .oneUiGlass(hazeState, CircleShape)
                .recoilClickable(RecoilKind.Button, CircleShape) { tick(); onClick() },
            contentAlignment = Alignment.Center,
        ) {
            // ONEUI-FALLBACK: keyboard_arrow_up
            Icon(
                painterResource(R.drawable.ic_chevron_up),
                contentDescription = "Scroll to top",
                tint = OneUi.colors.text,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** Section label above a card group: 13sp medium gray, 14dp start inset (+ 10dp page margin = 24dp). */
fun LazyListScope.sectionHeader(text: String) {
    item(key = "h:$text") {
        Text(
            text,
            style = OneUi.type.sectionLabel,
            color = OneUi.colors.textSecondary,
            modifier = Modifier.padding(start = SectionLabelStart, top = 16.dp, bottom = 8.dp),
        )
    }
}

/** Explanatory text under a card group. */
fun LazyListScope.footnote(text: String, key: String = "f:$text") {
    item(key = key) {
        Text(
            text,
            style = OneUi.type.listSecondary,
            color = OneUi.colors.textSecondary,
            modifier = Modifier.padding(start = SectionLabelStart, end = SectionLabelStart, top = 10.dp),
        )
    }
}

/** Flat grouped card: 26dp radius, surface colour (#FCFCFF / #17171A), no shadow or border. */
@Composable
fun OneUiGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(OneUiShapes.Card)
            .background(OneUi.colors.surface)
            .itemGlow(LocalItemSpotlight.current, OneUi.colors.primary),
        content = content,
    )
}

/** Shape for row [index] of [count] when a group is split across lazy items. */
fun groupShape(index: Int, count: Int): Shape {
    val top = if (index == 0) GroupRadius else 0.dp
    val bottom = if (index == count - 1) GroupRadius else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/** Inset 0.5dp hairline divider between grouped rows. */
@Composable
fun GroupDivider(inset: Dp = RowPaddingH, start: Dp = inset) {
    Box(
        Modifier
            .padding(start = start, end = inset)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(OneUi.colors.divider)
    )
}

/** Subtle tap tick honouring device haptic settings. */
@Composable
fun rememberTick(): () -> Unit {
    val view = LocalView.current
    return remember(view) { { view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK) } }
}

@Composable
fun OneUiRow(
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    titleColor: Color = OneUi.colors.text,
    summaryColor: Color = OneUi.colors.textSecondary,
    summaryStyle: TextStyle = OneUi.type.listSecondary,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val tick = rememberTick()
    Row(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .fillMaxWidth()
            .spotlight(LocalSpotlight.current, title, OneUi.colors.primary)
            .then(
                if (onClick != null) {
                    Modifier.recoilClickable(RecoilKind.List, RectangleShape, enabled = enabled) { tick(); onClick() }
                } else {
                    Modifier
                }
            )
            .heightIn(min = if (summary != null) OneUiDimens.ListRowDouble else OneUiDimens.ListRowSingle)
            .padding(horizontal = RowPaddingH, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = OneUi.type.listPrimary, color = titleColor)
            if (summary != null) {
                Spacer(Modifier.height(2.dp))
                Text(summary, style = summaryStyle, color = summaryColor)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

@Composable
fun OneUiSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    OneUiRow(
        title = title,
        summary = summary,
        modifier = modifier,
        onClick = { onCheckedChange(!checked) },
        leading = leading,
        trailing = { OneUiSwitch(checked) },
    )
}

/** One UI 9 switch: capsule track filling with accent blue, #FCFCFF thumb, 250ms decelerate easing. */
@Composable
fun OneUiSwitch(checked: Boolean) {
    val c = OneUi.colors
    val track by animateColorAsState(
        targetValue = if (checked) c.primary else c.switchTrackOff,
        animationSpec = tween(OneUiDuration.Switch, easing = OneUiEasing.Default),
        label = "track",
    )
    val offset by animateDpAsState(
        targetValue = if (checked) 22.dp else 0.dp,
        animationSpec = tween(OneUiDuration.Switch, easing = OneUiEasing.Default),
        label = "thumb",
    )
    Box(
        Modifier
            .size(width = 50.dp, height = 28.dp)
            .clip(CircleShape)
            .background(track)
            .padding(3.dp),
    ) {
        Box(
            Modifier
                .offset { IntOffset(offset.roundToPx(), 0) }
                .size(22.dp)
                .clip(CircleShape)
                .background(OneUiGray.G01)
        )
    }
}

/** Capsule button with One UI 9 press recoil (scale 0.96). */
@Composable
fun OneUiButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = true,
    enabled: Boolean = true,
) {
    val c = OneUi.colors
    val tick = rememberTick()
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .heightIn(min = 44.dp)
            .clip(CircleShape)
            .background(if (filled) c.primary else c.surfaceVariant)
            .recoilClickable(RecoilKind.Button, CircleShape, enabled = enabled) { tick(); onClick() }
            .padding(horizontal = 22.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = OneUi.type.button,
            color = if (filled) c.onPrimary else c.text,
        )
    }
}

@Composable
fun OneUiIconButton(
    @DrawableRes icon: Int,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = OneUi.colors.text,
) {
    val tick = rememberTick()
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .recoilClickable(RecoilKind.Button, CircleShape) { tick(); onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription, tint = tint, modifier = Modifier.size(OneUiDimens.IconSize))
    }
}

/** Capsule search field (46dp). */
@Composable
fun OneUiSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    val c = OneUi.colors
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(CircleShape)
            .background(c.surface)
            .padding(horizontal = 16.dp)
            .height(OneUiDimens.InputPillHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_search), null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(placeholder, style = OneUi.type.listPrimary, color = c.textSecondary)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = OneUi.type.listPrimary.copy(color = c.text),
                cursorBrush = SolidColor(c.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
            )
        }
        if (value.isNotEmpty()) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .recoilClickable(RecoilKind.Button, CircleShape) { onValueChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_close),
                    contentDescription = "Clear",
                    tint = c.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** Capsule search entry link with One UI 9 recoil. */
@Composable
fun OneUiSearchLink(placeholder: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = OneUi.colors
    val tick = rememberTick()
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(CircleShape)
            .background(c.surface)
            .recoilClickable(RecoilKind.Button, CircleShape) { tick(); onClick() }
            .padding(horizontal = 16.dp)
            .height(OneUiDimens.InputPillHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_search), null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(placeholder, style = OneUi.type.listPrimary, color = c.textSecondary)
    }
}

/**
 * Search page: floating glass back button and capsule search field over a progressive top veil,
 * results scrolling underneath.
 */
@Composable
fun OneUiSearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    onBack: () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    val c = OneUi.colors
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val state = rememberLazyListState()
    val hazeState = remember { HazeState() }
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!opened) {
            opened = true
            focus.requestFocus()
        }
    }
    LaunchedEffect(state.isScrollInProgress) { if (state.isScrollInProgress) keyboard?.hide() }

    BoxWithConstraints(Modifier.fillMaxSize().background(c.background)) {
        val sidePadding = max(OneUiDimens.PageMargin, (maxWidth - MaxContentWidth) / 2)
        LazyColumn(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .imePadding(),
            contentPadding = PaddingValues(
                start = sidePadding,
                end = sidePadding,
                top = statusTop + OneUiDimens.ToolbarHeight + 10.dp,
                bottom = navBottom + 24.dp,
            ),
            content = content,
        )

        OneUiTopEdgeVeil(hazeState, Modifier.align(Alignment.TopCenter))

        Row(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    start = OneUiDimens.TopPillEndMargin,
                    end = OneUiDimens.TopPillEndMargin,
                    top = OneUiDimens.TopPillTopOffset,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OneUiGlassIconButton(R.drawable.ic_back, "Back", hazeState, onBack)
            Spacer(Modifier.width(8.dp))
            OneUiSearchField(query, onQueryChange, placeholder, Modifier.weight(1f), focusRequester = focus)
        }
    }
}

/** Filled rounded input field used inside a group. */
@Composable
fun OneUiTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = OneUi.type.listPrimary,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
    singleLine: Boolean = true,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val c = OneUi.colors
    Row(
        modifier
            .fillMaxWidth()
            .clip(OneUiShapes.TileSmall)
            .background(c.surfaceVariant)
            .padding(start = 16.dp, end = 4.dp)
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(vertical = 14.dp)) {
            if (value.isEmpty()) Text(placeholder, style = textStyle, color = c.textSecondary)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                minLines = if (singleLine) 1 else 4,
                textStyle = textStyle.copy(color = c.text),
                cursorBrush = SolidColor(c.primary),
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                visualTransformation = visualTransformation,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        trailing?.invoke()
    }
}

/** Little coloured dot used for connection state. */
@Composable
fun StatusDot(color: Color, size: Dp = 10.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color))
}

/** Accent text action, e.g. "Paste" inside a field. */
@Composable
fun OneUiTextAction(text: String, onClick: () -> Unit) {
    val tick = rememberTick()
    Text(
        text,
        style = OneUi.type.button,
        color = OneUi.colors.primary,
        modifier = Modifier
            .clip(CircleShape)
            .recoilClickable(RecoilKind.Button, CircleShape) { tick(); onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

/**
 * One UI 9 dialog: 26dp rounded card floating near the bottom on compact windows (thumb zone),
 * centred on ≥600dp windows, equal-width capsule text actions with recoil.
 */
@Composable
fun OneUiDialog(
    title: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissText: String = "Cancel",
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = OneUi.colors
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val wide = with(LocalDensity.current) {
            androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp() >= 600.dp
        }
        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(12.dp),
            contentAlignment = if (wide) Alignment.Center else Alignment.BottomCenter,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .clip(OneUiShapes.Card)
                    .background(c.surface)
                    .padding(top = 24.dp, bottom = 8.dp),
            ) {
                Text(
                    title,
                    style = OneUi.type.toolbarTitle,
                    color = c.text,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(Modifier.height(12.dp))
                Column(Modifier.padding(horizontal = 24.dp), content = content)
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DialogButton(dismissText, Modifier.weight(1f), onDismiss)
                    Box(Modifier.width(1.dp).height(20.dp).background(c.divider))
                    DialogButton(confirmText, Modifier.weight(1f), onConfirm)
                }
            }
        }
    }
}

@Composable
private fun DialogButton(text: String, modifier: Modifier, onClick: () -> Unit) {
    val tick = rememberTick()
    Box(
        modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .recoilClickable(RecoilKind.Button, CircleShape) { tick(); onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = OneUi.type.button, color = OneUi.colors.primary)
    }
}

/** One UI checkbox row: 8dp rounded square that fills with the accent and shows a tick. */
@Composable
fun OneUiCheckboxRow(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val c = OneUi.colors
    val tick = rememberTick()
    val fill by animateColorAsState(
        targetValue = if (checked) c.primary else Color.Transparent,
        animationSpec = tween(OneUiDuration.Short, easing = OneUiEasing.Default),
        label = "check",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .clip(OneUiShapes.Thumb)
            .recoilClickable(RecoilKind.List, OneUiShapes.Thumb) { tick(); onCheckedChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(22.dp)
                .clip(OneUiShapes.Mini)
                .background(fill)
                .then(
                    if (checked) Modifier
                    else Modifier.border(2.dp, c.switchTrackOff, OneUiShapes.Mini)
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(painterResource(R.drawable.ic_check), null, tint = c.onPrimary, modifier = Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.width(14.dp))
        Text(text, style = OneUi.type.listPrimary, color = c.text)
    }
}

/** Mandatory semantic icon micro-animation played when moving to a nav item (One UI 9 §4.1). */
enum class OneUiNavIconMotion {
    /** Universal fallback: directional settle + subtle scale bloom. */
    DirectionalNudge,
    /** Settings, Gear, Tune, Sync, Refresh: clockwise 60° rotation. */
    Rotate,
    /** Notifications, Alarm, Bell: damped pendulum swing from top-centre pivot. */
    Ring,
    /** Home, Dashboard, Favorites, Health: subtle lift + overshoot scale pop. */
    Pop,
    /** Search, Discover, Compass, Developer: quick inspect tilt + subtle scale. */
    Tilt,
}

/** A top-level tab; [selectedIcon] (filled variant if available) replaces [icon] while selected. */
data class OneUiTab(
    val key: String,
    val label: String,
    @DrawableRes val icon: Int,
    @DrawableRes val selectedIcon: Int = icon,
    val iconMotion: OneUiNavIconMotion = OneUiNavIconMotion.DirectionalNudge,
)

private fun androidx.compose.ui.graphics.GraphicsLayerScope.applyNavIconMotion(
    motion: OneUiNavIconMotion,
    t: Float,
    dir: Float,
    vertical: Boolean = false,
) {
    if (t == 1f) return
    val clamped = t.coerceIn(0f, 1f)
    when (motion) {
        OneUiNavIconMotion.Rotate -> {
            rotationZ = -60f * (1f - t)
        }
        OneUiNavIconMotion.Ring -> {
            transformOrigin = TransformOrigin(0.5f, 0.15f)
            rotationZ = sin(clamped * 3f * PI.toFloat()) * (1f - clamped) * -16f
        }
        OneUiNavIconMotion.Pop -> {
            val s = 0.88f + 0.12f * t
            scaleX = s
            scaleY = s
            translationY = -2.dp.toPx() * sin(clamped * PI.toFloat())
        }
        OneUiNavIconMotion.Tilt -> {
            val arch = sin(clamped * PI.toFloat())
            rotationZ = -12f * arch
            val s = 1f + 0.05f * arch
            scaleX = s
            scaleY = s
        }
        OneUiNavIconMotion.DirectionalNudge -> {
            val shift = -dir * 3.dp.toPx() * (1f - t)
            if (vertical) translationY = shift else translationX = shift
            val s = 0.90f + 0.10f * t
            scaleX = s
            scaleY = s
        }
    }
}

/**
 * One UI 9 floating bottom navigation capsule (Rule 2):
 * 56dp tall, 8dp above safe bottom, max 430dp, 4dp inner padding (2dp with ≥5 items),
 * frosted glass, inner 48dp selected capsule with jump+pulse (no sliding indicator),
 * 24dp icon with semantic switch micro-animation + 10sp label (bold when selected).
 */
@Composable
fun OneUiBottomBar(
    tabs: List<OneUiTab>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = OneUi.colors
    val tick = rememberTick()
    val hazeState = LocalHazeState.current
    val pad = if (tabs.size >= 5) 2.dp else OneUiDimens.BottomNavPadding
    val itemWidth = when {
        tabs.size >= 5 -> 64.dp
        tabs.size == 4 -> 72.dp
        else -> OneUiDimens.BottomNavItemTypical
    }.coerceIn(OneUiDimens.BottomNavItemMin, OneUiDimens.BottomNavItemMax)

    val selectedIndex = tabs.indexOfFirst { it.key == selected }.coerceAtLeast(0)
    val prevIndexRef = remember { mutableIntStateOf(selectedIndex) }
    val travelDirRef = remember { mutableFloatStateOf(1f) }
    val switchTick = remember { mutableIntStateOf(0) }
    LaunchedEffect(selectedIndex) {
        if (selectedIndex != prevIndexRef.intValue) {
            travelDirRef.floatValue = if (selectedIndex > prevIndexRef.intValue) 1f else -1f
            prevIndexRef.intValue = selectedIndex
            switchTick.intValue++
        }
    }

    Box(
        modifier
            .navigationBarsPadding()
            .padding(bottom = OneUiDimens.BottomNavOffset),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .widthIn(max = OneUiDimens.BottomNavMaxWidth)
                .height(OneUiDimens.BottomNavHeight)
                .oneUiGlass(hazeState, CircleShape)
                .padding(horizontal = pad),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val isSelected = tab.key == selected
                val pulse = remember { Animatable(0f) }
                val iconAnim = remember { Animatable(1f) }
                val itemDir = remember { mutableFloatStateOf(1f) }
                LaunchedEffect(isSelected) {
                    if (isSelected) {
                        pulse.snapTo(1f)
                        pulse.animateTo(0f, tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default))
                    }
                }
                LaunchedEffect(switchTick.intValue) {
                    if (isSelected && switchTick.intValue > 0) {
                        itemDir.floatValue = travelDirRef.floatValue
                        iconAnim.snapTo(0f)
                        val easing = if (tab.iconMotion == OneUiNavIconMotion.Pop) OneUiEasing.Overshoot else OneUiEasing.Default
                        iconAnim.animateTo(1f, tween(OneUiDuration.NavIconAnim, easing = easing))
                    } else if (!isSelected) {
                        iconAnim.snapTo(1f)
                    }
                }
                Box(
                    Modifier
                        .width(itemWidth)
                        .height(OneUiDimens.BottomNavHeight)
                        .padding(vertical = OneUiDimens.SelectedInset)
                        .recoilClickable(RecoilKind.Button, CircleShape, role = Role.Tab) {
                            if (!isSelected) tick()
                            onSelect(tab.key)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val s = 1f - 0.04f * pulse.value
                                    scaleX = s
                                    scaleY = s
                                }
                                .background(
                                    c.selectedCapsule.copy(alpha = (c.selectedCapsule.alpha * (1f + 1.6f * pulse.value)).coerceAtMost(0.55f)),
                                    CircleShape,
                                )
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            painterResource(if (isSelected) tab.selectedIcon else tab.icon),
                            contentDescription = tab.label,
                            tint = c.text,
                            modifier = Modifier
                                .size(OneUiDimens.IconSize)
                                .graphicsLayer {
                                    applyNavIconMotion(tab.iconMotion, iconAnim.value, itemDir.floatValue, vertical = false)
                                },
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            tab.label,
                            style = OneUi.type.navLabel.copy(fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal),
                            color = c.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * One UI 9 left navigation drawer / rail for ≥600dp windows (Rule 12 / 09 §2):
 * Page background (no border), collapsible between 280dp drawer and 72dp rail via ☰,
 * 48dp tall rows with 16dp rounded-rect selection fill and 8dp inset.
 */
@Composable
fun OneUiNavRail(
    tabs: List<OneUiTab>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    expandedDefault: Boolean = true,
) {
    val c = OneUi.colors
    val tick = rememberTick()
    var expanded by rememberSaveable(expandedDefault) { mutableStateOf(expandedDefault) }
    val width by animateDpAsState(
        targetValue = if (expanded) OneUiDimens.DrawerWidth else OneUiDimens.RailWidth,
        animationSpec = tween(OneUiDuration.Default, easing = OneUiEasing.Default),
        label = "drawerWidth",
    )

    val selectedIndex = tabs.indexOfFirst { it.key == selected }.coerceAtLeast(0)
    val prevIndexRef = remember { mutableIntStateOf(selectedIndex) }
    val travelDirRef = remember { mutableFloatStateOf(1f) }
    val switchTick = remember { mutableIntStateOf(0) }
    LaunchedEffect(selectedIndex) {
        if (selectedIndex != prevIndexRef.intValue) {
            travelDirRef.floatValue = if (selectedIndex > prevIndexRef.intValue) 1f else -1f
            prevIndexRef.intValue = selectedIndex
            switchTick.intValue++
        }
    }

    Column(
        modifier
            .fillMaxHeight()
            .width(width)
            .background(c.background)
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        // Top row: ☰ collapse/expand toggle.
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .recoilClickable(RecoilKind.Button, CircleShape) { tick(); expanded = !expanded },
            contentAlignment = Alignment.Center,
        ) {
            // ONEUI-FALLBACK: menu
            Icon(
                painterResource(R.drawable.ic_menu),
                contentDescription = if (expanded) "Collapse navigation" else "Expand navigation",
                tint = c.text,
                modifier = Modifier.size(OneUiDimens.IconSize),
            )
        }
        Spacer(Modifier.height(12.dp))
        tabs.forEach { tab ->
            val isSelected = tab.key == selected
            val fill by animateColorAsState(
                targetValue = if (isSelected) c.selectedCapsule else Color.Transparent,
                animationSpec = tween(OneUiDuration.Short, easing = OneUiEasing.Default),
                label = "drawerItem",
            )
            val iconAnim = remember { Animatable(1f) }
            val itemDir = remember { mutableFloatStateOf(1f) }
            LaunchedEffect(switchTick.intValue) {
                if (isSelected && switchTick.intValue > 0) {
                    itemDir.floatValue = travelDirRef.floatValue
                    iconAnim.snapTo(0f)
                    val easing = if (tab.iconMotion == OneUiNavIconMotion.Pop) OneUiEasing.Overshoot else OneUiEasing.Default
                    iconAnim.animateTo(1f, tween(OneUiDuration.NavIconAnim, easing = easing))
                } else if (!isSelected) {
                    iconAnim.snapTo(1f)
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(OneUiShapes.TileSmall)
                    .background(fill)
                    .recoilClickable(RecoilKind.List, OneUiShapes.TileSmall, role = Role.Tab) {
                        if (!isSelected) tick()
                        onSelect(tab.key)
                    }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (expanded) Arrangement.Start else Arrangement.Center,
            ) {
                Icon(
                    painterResource(if (isSelected) tab.selectedIcon else tab.icon),
                    contentDescription = tab.label,
                    tint = c.text,
                    modifier = Modifier
                        .size(OneUiDimens.IconSize)
                        .graphicsLayer {
                            applyNavIconMotion(tab.iconMotion, iconAnim.value, itemDir.floatValue, vertical = true)
                        },
                )
                if (expanded) {
                    Spacer(Modifier.width(16.dp))
                    Text(
                        tab.label,
                        style = OneUi.type.listPrimary.copy(
                            fontSize = 16.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = c.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

/** One UI segmented tabs: capsule track with the selected option in its own raised pill. */
@Composable
fun OneUiSegmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = OneUi.colors
    val tick = rememberTick()
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(CircleShape)
            .background(c.surfaceVariant)
            .itemGlow(LocalItemSpotlight.current, c.primary)
            .padding(4.dp),
    ) {
        options.forEachIndexed { i, label ->
            val isSelected = i == selected
            val pill by animateColorAsState(
                targetValue = if (isSelected) c.surface else Color.Transparent,
                animationSpec = tween(OneUiDuration.Default, easing = OneUiEasing.Default),
                label = "segment",
            )
            Box(
                Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(pill)
                    .recoilClickable(RecoilKind.Button, CircleShape, role = Role.Tab) {
                        if (!isSelected) tick()
                        onSelect(i)
                    }
                    .heightIn(min = 40.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = OneUi.type.button, color = if (isSelected) c.text else c.textSecondary)
            }
        }
    }
}

/** Row with a label, a value on the right and a thin One UI progress bar underneath. */
@Composable
fun OneUiProgressRow(title: String, value: String, fraction: Float, summary: String? = null) {
    val c = OneUi.colors
    val f = fraction.coerceIn(0f, 1f)
    val fill = when {
        f >= 0.9f -> c.error
        f >= 0.7f -> c.warning
        else -> c.primary
    }
    Column(
        Modifier
            .fillMaxWidth()
            .spotlight(LocalSpotlight.current, title, c.primary)
            .padding(horizontal = RowPaddingH, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = OneUi.type.listPrimary, color = c.text, modifier = Modifier.weight(1f))
            Text(value, style = OneUi.type.listSecondary, color = c.primary)
        }
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(c.switchTrackOff.copy(alpha = 0.5f))
        ) {
            if (f > 0f) Box(Modifier.fillMaxWidth(maxOf(f, 0.01f)).fillMaxHeight().clip(CircleShape).background(fill))
        }
        if (summary != null) {
            Spacer(Modifier.height(8.dp))
            Text(summary, style = OneUi.type.listSecondary, color = c.textSecondary)
        }
    }
}
