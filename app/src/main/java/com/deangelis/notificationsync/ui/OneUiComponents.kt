package com.deangelis.notificationsync.ui

import android.view.HapticFeedbackConstants
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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

private val GroupRadius = 26.dp
private val RowPaddingH = 24.dp
private val CompactBarHeight = 56.dp
private val MaxContentWidth = 720.dp

/** Height the floating bottom bar takes, so screens can scroll their last row above it. */
val BottomBarSpace = 88.dp

/** Extra bottom padding for [OneUiScreen] while the bottom bar is showing. */
val LocalBottomBarInset = compositionLocalOf { 0.dp }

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

        LazyColumn(
            state = state,
            // Shrink above the keyboard so focused fields (pairing code, password) stay visible.
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(start = sidePadding, end = sidePadding, bottom = navBottom + 24.dp + LocalBottomBarInset.current),
        ) {
            item(key = "__header") {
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
            content()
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
            .background(OneUi.colors.surface),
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

/** Rounded pill search box, as at the top of One UI lists. */
@Composable
fun OneUiSearchField(value: String, onValueChange: (String) -> Unit, placeholder: String) {
    val c = OneUi.colors
    Row(
        Modifier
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
                modifier = Modifier.fillMaxWidth(),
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
    Column(Modifier.fillMaxWidth().padding(horizontal = RowPaddingH, vertical = 16.dp)) {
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
