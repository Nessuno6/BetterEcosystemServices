package com.deangelis.notificationsync.ui

import android.view.HapticFeedbackConstants
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

private val GroupRadius = 26.dp
private val RowPaddingH = 24.dp
private val CompactBarHeight = 56.dp
private val MaxContentWidth = 720.dp

/** Height the floating bottom bar takes, so screens can scroll their last row above it. */
val BottomBarSpace = 88.dp

/** Extra bottom padding for [OneUiScreen] while the bottom bar is showing. */
val LocalBottomBarInset = compositionLocalOf { 0.dp }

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
    /** Where the row was last laid out, in root coordinates, once it's on screen. */
    var rowBounds: Rect? = null
    /** Light up the whole item: there's no row to point at, or it isn't showing (it depends on a setting). */
    var wholeItem by mutableStateOf(target.rows.isEmpty())
}

/** The screen's spotlight, for its rows; and the item's, for the group or control holding the target. */
private val LocalSpotlight = compositionLocalOf<Spotlight?> { null }
private val LocalItemSpotlight = compositionLocalOf<Spotlight?> { null }

/** The keys of a screen's list items in order, and where the list starts, to find a search result in it. */
private class ItemKeys {
    var keys: List<Any?> = emptyList()
    var listTop = 0f
}

/**
 * Passes items through to the real list, noting each key in order: lazy lists can only scroll to an
 * index, and the item a search result names may be anywhere, not yet composed.
 */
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

/**
 * Brings [s]'s row into view, a third of the way down below the app bar ([aim] px from the top of
 * the list), then makes it pulse twice and fade, as One UI's settings search does. [collapseRange]
 * is how far the list scrolls before the big title is gone.
 */
private suspend fun reveal(s: Spotlight, state: LazyListState, items: ItemKeys, aim: Float, collapseRange: Float) {
    // The screen may still be loading what it lists: give the item a moment to show up.
    val index = withTimeoutOrNull(2_000) {
        var i = items.keys.indexOf(s.target.item)
        while (i < 0) {
            withFrameNanos {}
            i = items.keys.indexOf(s.target.item)
        }
        i
    } ?: return
    state.scrollToItem(index)
    // A frame to compose the item, then up to two more for its rows to say where they are.
    repeat(3) { if (s.rowBounds == null) withFrameNanos {} }
    val row = s.rowBounds
    if (row == null) s.wholeItem = true
    val top = if (row != null) row.top - items.listTop
    else state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == s.target.item }?.offset?.toFloat()
    if (top != null) state.scrollBy(top - aim)
    // Don't leave the big title half faded: show it whole if the row still fits below it, else hide it.
    val offset = state.firstVisibleItemScrollOffset.toFloat()
    if (state.firstVisibleItemIndex == 0 && offset > 0f && offset < collapseRange) {
        withFrameNanos {}
        val bottom = s.rowBounds?.let { it.bottom - items.listTop }
            ?: state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == s.target.item }?.let { (it.offset + it.size).toFloat() }
        if (bottom != null && bottom + offset < state.layoutInfo.viewportSize.height * 0.9f) state.scrollBy(-offset)
        else state.scrollBy(collapseRange - offset)
    }
    delay(250) // let the screen finish sliding in
    repeat(2) {
        s.glow.animateTo(1f, tween(300))
        s.glow.animateTo(0.3f, tween(350))
    }
    s.glow.animateTo(1f, tween(300))
    delay(500)
    s.glow.animateTo(0f, tween(900))
}

/** Tints a row (drawn behind it) while it's the search result being pointed out, and reports where it is. */
private fun Modifier.spotlight(s: Spotlight?, title: String, color: Color): Modifier {
    if (s == null || title !in s.target.rows) return this
    return onGloballyPositioned { s.rowBounds = it.boundsInRoot() }
        .drawBehind { if (!s.wholeItem) drawRect(color, alpha = 0.16f * s.glow.value) }
}

/** Tints a whole group or control (drawn over it) when its item is pointed out and no single row is. */
private fun Modifier.itemGlow(s: Spotlight?, color: Color): Modifier {
    if (s == null) return this
    return drawWithContent {
        drawContent()
        if (s.wholeItem) drawRect(color, alpha = 0.16f * s.glow.value)
    }
}

/**
 * One UI screen: a tall header with a big centred title that scrolls away, and a compact
 * app bar whose title fades in once the header is gone.
 */
@Composable
fun OneUiScreen(
    title: String,
    subtitle: (@Composable () -> Unit)? = null,
    @DrawableRes logo: Int? = null,
    @DrawableRes navigationIcon: Int? = null,
    onNavigate: () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val c = OneUi.colors
    val state = rememberLazyListState()
    val density = LocalDensity.current
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // Opened from a search result: find its row, bring it into view and light it up.
    val target = LocalScrollTarget.current
    val spot = remember(target) { target?.let(::Spotlight) }
    val items = remember { ItemKeys() }

    BoxWithConstraints(Modifier.fillMaxSize().background(c.background)) {
        // Landscape / short windows get a smaller expanded area, like One UI does.
        val headerHeight = if (maxWidth > maxHeight) (if (logo != null) 240.dp else 160.dp)
        else (maxHeight * 0.38f).coerceIn(if (logo != null) 280.dp else 200.dp, 400.dp)
        val sidePadding = max(12.dp, (maxWidth - MaxContentWidth) / 2)

        val collapse by remember(headerHeight) {
            derivedStateOf {
                if (state.firstVisibleItemIndex > 0) 1f
                else {
                    val range = with(density) { (headerHeight - CompactBarHeight - statusTop).toPx() }
                    (state.firstVisibleItemScrollOffset / range).coerceIn(0f, 1f)
                }
            }
        }

        if (spot != null) {
            val aim = with(density) { max(statusTop + CompactBarHeight + 16.dp, maxHeight * 0.28f).toPx() }
            val collapseRange = with(density) { (headerHeight - CompactBarHeight - statusTop).toPx() }
            LaunchedEffect(spot) { reveal(spot, state, items, aim, collapseRange) }
        }

        CompositionLocalProvider(LocalSpotlight provides spot) {
            LazyColumn(
                state = state,
                // Shrink above the keyboard so focused fields (pairing code, password) stay visible.
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .onGloballyPositioned { items.listTop = it.boundsInRoot().top },
                contentPadding = PaddingValues(start = sidePadding, end = sidePadding, bottom = navBottom + 24.dp + LocalBottomBarInset.current),
            ) {
                val list = KeyedScope(this, spot)
                list.item(key = "__header") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .height(headerHeight)
                            .padding(top = statusTop + CompactBarHeight / 2, start = 24.dp, end = 24.dp)
                            .alpha((1f - collapse * 1.6f).coerceIn(0f, 1f)),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (logo != null) {
                            androidx.compose.foundation.Image(
                                painterResource(logo), contentDescription = null, modifier = Modifier.size(72.dp),
                            )
                            Spacer(Modifier.height(16.dp))
                        }
                        Text(
                            title,
                            style = MaterialTheme.typography.displaySmall,
                            color = c.text,
                            textAlign = TextAlign.Center,
                        )
                        if (subtitle != null) {
                            Spacer(Modifier.height(10.dp))
                            subtitle()
                        }
                    }
                }
                list.content()
                items.keys = list.keys
            }
        }

        // Compact bar (always holds the navigation icon; title + background fade in on scroll).
        Box(
            Modifier
                .fillMaxWidth()
                .background(c.background.copy(alpha = collapse))
                .windowInsetsPadding(WindowInsets.statusBars)
                .height(CompactBarHeight)
                .padding(horizontal = sidePadding - 4.dp),
        ) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                if (navigationIcon != null) {
                    OneUiIconButton(navigationIcon, "Back", onNavigate)
                } else {
                    Spacer(Modifier.width(16.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.alpha(((collapse - 0.5f) * 2f).coerceIn(0f, 1f)),
                )
            }
        }
    }
}

/** Grey label above a group. */
fun LazyListScope.sectionHeader(text: String) {
    item(key = "h:$text") {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = OneUi.colors.textSecondary,
            modifier = Modifier.padding(start = RowPaddingH, top = 20.dp, bottom = 8.dp),
        )
    }
}

/** Small explanatory text under a group. */
fun LazyListScope.footnote(text: String, key: String = "f:$text") {
    item(key = key) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = OneUi.colors.textSecondary,
            modifier = Modifier.padding(start = RowPaddingH, end = RowPaddingH, top = 10.dp),
        )
    }
}

/** A white rounded card holding rows; put [GroupDivider]s between them. */
@Composable
fun OneUiGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(GroupRadius))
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

/** A hairline between rows; [start] lines it up with the text when rows have a leading icon. */
@Composable
fun GroupDivider(inset: Dp = RowPaddingH, start: Dp = inset) {
    Box(
        Modifier
            .padding(start = start, end = inset)
            .fillMaxWidth()
            .height(1.dp)
            .background(OneUi.colors.divider)
    )
}

/** A short, subtle tap tick for interactive controls. Honours the device's haptic settings. */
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
    summaryStyle: TextStyle = MaterialTheme.typography.bodyMedium,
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
            .then(if (onClick != null) Modifier.clickable(enabled = enabled) { tick(); onClick() } else Modifier)
            .heightIn(min = 64.dp)
            .padding(horizontal = RowPaddingH, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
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

/** One UI style switch: pill track that fills with the accent, white thumb. */
@Composable
fun OneUiSwitch(checked: Boolean) {
    val c = OneUi.colors
    val track by animateColorAsState(if (checked) c.primary else c.switchTrackOff, label = "track")
    val offset by animateDpAsState(if (checked) 22.dp else 0.dp, label = "thumb")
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
                .background(Color.White)
        )
    }
}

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
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(if (filled) c.primary else c.surfaceVariant)
            .clickable(enabled = enabled) { tick(); onClick() }
            .padding(horizontal = 24.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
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
            .clickable { tick(); onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription, tint = tint, modifier = Modifier.size(24.dp))
    }
}

/** Rounded pill search box, as at the top of One UI lists. The keyboard's search key just closes the keyboard. */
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
            .padding(horizontal = 18.dp)
            .height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_search), null, tint = c.textSecondary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = c.textSecondary)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text),
                cursorBrush = SolidColor(c.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                painterResource(R.drawable.ic_close), "Clear", tint = c.textSecondary,
                modifier = Modifier.size(22.dp).clip(CircleShape).clickable { onValueChange("") },
            )
        }
    }
}

/** Looks like [OneUiSearchField] but opens a search page when tapped, as at the top of One UI's Settings. */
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
            .clickable { tick(); onClick() }
            .padding(horizontal = 18.dp)
            .height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_search), null, tint = c.textSecondary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = c.textSecondary)
    }
}

/**
 * A search page: a back arrow and the search field pinned at the top, the results scrolling below.
 * Opens with the keyboard up, but not when coming back to the results; scrolling them puts it away.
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
        val sidePadding = max(12.dp, (maxWidth - MaxContentWidth) / 2)
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(start = sidePadding - 4.dp, end = sidePadding, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OneUiIconButton(R.drawable.ic_back, "Back", onBack)
                Spacer(Modifier.width(4.dp))
                OneUiSearchField(query, onQueryChange, placeholder, Modifier.weight(1f), focusRequester = focus)
            }
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxSize().imePadding(),
                contentPadding = PaddingValues(start = sidePadding, end = sidePadding, top = 4.dp, bottom = navBottom + 24.dp),
                content = content,
            )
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
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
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
            .clip(RoundedCornerShape(16.dp))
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

/** Bold accent text action, e.g. "Paste" inside a field. */
@Composable
fun OneUiTextAction(text: String, onClick: () -> Unit) {
    val tick = rememberTick()
    Text(
        text,
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp),
        color = OneUi.colors.primary,
        modifier = Modifier
            .clip(CircleShape)
            .clickable { tick(); onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

/**
 * One UI dialog: a rounded card floating near the bottom of the screen (easy to reach with a
 * thumb), bold title, and equal-width text buttons separated by a thin divider.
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
        // Bottom-anchored on phones, centred on tablets — as One UI does.
        val wide = with(LocalDensity.current) {
            androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp() > 600.dp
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
                    .clip(RoundedCornerShape(GroupRadius))
                    .background(c.surface)
                    .padding(top = 24.dp, bottom = 8.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    color = c.text,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(Modifier.height(12.dp))
                Column(Modifier.padding(horizontal = 24.dp), content = content)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
    Box(
        modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = OneUi.colors.primary)
    }
}

/** One UI checkbox row: rounded square that fills with the accent and shows a tick. */
@Composable
fun OneUiCheckboxRow(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val c = OneUi.colors
    val tick = rememberTick()
    val fill by animateColorAsState(if (checked) c.primary else Color.Transparent, label = "check")
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { tick(); onCheckedChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(fill)
                .then(
                    if (checked) Modifier
                    else Modifier.border(2.dp, c.switchTrackOff, RoundedCornerShape(7.dp))
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(painterResource(R.drawable.ic_check), null, tint = c.onPrimary, modifier = Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = c.text)
    }
}

/** A top-level tab; [selectedIcon] (a filled variant, if there is one) replaces [icon] while selected. */
data class OneUiTab(val key: String, val label: String, @DrawableRes val icon: Int, @DrawableRes val selectedIcon: Int = icon)

/**
 * One UI bottom navigation: a floating pill holding the top-level tabs; the selected tab sits in
 * its own tinted pill.
 */
@Composable
fun OneUiBottomBar(tabs: List<OneUiTab>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = OneUi.colors
    val tick = rememberTick()
    // Content scrolling underneath fades into the canvas, so the bar never sits on top of a card.
    Box(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(c.background.copy(alpha = 0f), c.background.copy(alpha = 0.92f), c.background)))
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(top = 28.dp, bottom = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
    Row(
        Modifier
            .shadow(12.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))
            .clip(CircleShape)
            // A step lighter than the cards (they're the same colour in light mode), plus a hairline edge.
            .background(if (c.background == Color.Black) c.surfaceVariant else c.surface)
            .border(1.dp, c.divider, CircleShape)
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab ->
            val isSelected = tab.key == selected
            val pill by animateColorAsState(if (isSelected) c.primary.copy(alpha = 0.14f) else Color.Transparent, label = "tab")
            val tint by animateColorAsState(if (isSelected) c.primary else c.textSecondary, label = "tabTint")
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(pill)
                    .clickable { if (tab.key != selected) tick(); onSelect(tab.key) }
                    .heightIn(min = 52.dp)
                    // Tighten as tabs are added so five still fit a narrow phone in one pill.
                    .padding(horizontal = when { tabs.size > 4 -> 15.dp; tabs.size > 3 -> 22.dp; else -> 30.dp }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(if (isSelected) tab.selectedIcon else tab.icon), tab.label, tint = tint, modifier = Modifier.size(24.dp))
            }
        }
    }
}
}

/**
 * The bottom pill turned on its side for wide screens (tablets, foldables, desktop/DeX): a floating
 * vertical pill of the top-level tabs, centred against the leading edge, selected tab in its own pill.
 */
@Composable
fun OneUiNavRail(tabs: List<OneUiTab>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = OneUi.colors
    val tick = rememberTick()
    Box(
        modifier
            .fillMaxHeight()
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(start = 16.dp, end = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .shadow(12.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))
                .clip(CircleShape)
                .background(if (c.background == Color.Black) c.surfaceVariant else c.surface)
                .border(1.dp, c.divider, CircleShape)
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            tabs.forEach { tab ->
                val isSelected = tab.key == selected
                val pill by animateColorAsState(if (isSelected) c.primary.copy(alpha = 0.14f) else Color.Transparent, label = "rail")
                val tint by animateColorAsState(if (isSelected) c.primary else c.textSecondary, label = "railTint")
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(pill)
                        .clickable { if (tab.key != selected) tick(); onSelect(tab.key) }
                        .size(56.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(if (isSelected) tab.selectedIcon else tab.icon), tab.label, tint = tint, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

/** One UI segmented tabs: a rounded track with the selected option in its own raised pill. */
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
            val pill by animateColorAsState(if (isSelected) c.surface else Color.Transparent, label = "segment")
            Box(
                Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(pill)
                    .clickable { if (i != selected) tick(); onSelect(i) }
                    .heightIn(min = 40.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = MaterialTheme.typography.labelLarge, color = if (isSelected) c.text else c.textSecondary)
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
            .padding(horizontal = RowPaddingH, vertical = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = c.text, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
        }
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(c.switchTrackOff.copy(alpha = 0.5f))
        ) {
            // Always show a sliver so a tiny usage still reads as "some".
            if (f > 0f) Box(Modifier.fillMaxWidth(maxOf(f, 0.01f)).fillMaxHeight().clip(CircleShape).background(fill))
        }
        if (summary != null) {
            Spacer(Modifier.height(8.dp))
            Text(summary, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
        }
    }
}
