package com.deangelis.bes.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.CoreLinkState
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.theme.NotificationSyncTheme
import com.deangelis.notificationsync.ui.theme.OneUi
import kotlinx.coroutines.CancellationException

/**
 * Shared One UI 9 base Activity for all standalone Better Ecosystem Services plugin APKs.
 * Automatically binds to [BesCoreClient], supports deep-link routes via [BesPluginContract.EXTRA_ROUTE],
 * applies 120Hz frame boost + edge-to-edge + One UI 9 theme, and returns cleanly to BES Core on back.
 */
abstract class OneUiPluginActivity : ComponentActivity() {
    abstract val plugin: BesPluginContract.Plugin

    private var resumeTick by mutableIntStateOf(0)
    protected var currentRoute by mutableStateOf("main")
    private val backStack = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        display?.supportedModes?.maxByOrNull { it.refreshRate }?.let { mode ->
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = mode.modeId
                preferredRefreshRate = mode.refreshRate
            }
        }
        window.frameRateBoostOnTouchEnabled = true
        BesCoreClient.ensureBound(applicationContext, plugin.id)
        applyIntentRoute(intent)
        setContent {
            NotificationSyncTheme {
                PredictiveBackHandler(enabled = backStack.isNotEmpty() || currentRoute != "main") { events ->
                    try {
                        events.collect { }
                        navigateBack()
                    } catch (_: CancellationException) {
                    }
                }
                PluginContent(
                    route = currentRoute,
                    tick = resumeTick,
                    onNavigate = ::navigateTo,
                    onBack = ::navigateBack,
                    onOpenCoreGeneral = { BesCoreClient.openCoreRoute(this, "set_general") },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntentRoute(intent)
    }

    override fun onResume() {
        super.onResume()
        BesCoreClient.refreshNow(applicationContext)
        resumeTick++
    }

    private fun applyIntentRoute(i: Intent?) {
        val requested = i?.getStringExtra(BesPluginContract.EXTRA_ROUTE)?.takeIf { it.isNotBlank() }
        if (requested != null && requested != currentRoute) {
            backStack.clear()
            if (requested != "main") backStack.add("main")
            currentRoute = requested
        }
    }

    protected fun navigateTo(route: String) {
        if (route == currentRoute) return
        backStack.add(currentRoute)
        currentRoute = route
    }

    protected fun navigateBack() {
        val prev = backStack.removeLastOrNull()
        if (prev != null) {
            currentRoute = prev
        } else if (currentRoute != "main") {
            currentRoute = "main"
        } else {
            finish()
        }
    }

    @Composable
    abstract fun PluginContent(
        route: String,
        tick: Int,
        onNavigate: (String) -> Unit,
        onBack: () -> Unit,
        onOpenCoreGeneral: () -> Unit,
    )
}

data class PluginLinkUiStatus(val color: Color, val text: String)

@Composable
fun rememberPluginLinkStatus(): PluginLinkUiStatus {
    val c = OneUi.colors
    val core by BesCoreClient.state.collectAsState()
    return core.toUiStatus(c.success, c.textSecondary)
}

fun CoreLinkState.toUiStatus(successColor: Color, mutedColor: Color): PluginLinkUiStatus {
    val connected = onlinePeers()
    return when {
        !connectedToCore -> PluginLinkUiStatus(mutedColor, connectedSummary)
        paused -> PluginLinkUiStatus(mutedColor, "Connections paused")
        !paired -> PluginLinkUiStatus(mutedColor, "Not paired")
        connected.size == 1 -> PluginLinkUiStatus(successColor, "Connected to ${connected[0].name}")
        connected.isNotEmpty() -> PluginLinkUiStatus(successColor, "Connected to ${connected.size} devices")
        else -> PluginLinkUiStatus(mutedColor, "Looking for your devices…")
    }
}

@Composable
fun PluginLinkSubtitle(status: PluginLinkUiStatus) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(status.color)
        Spacer(Modifier.width(8.dp))
        Text(status.text, style = MaterialTheme.typography.bodySmall, color = OneUi.colors.textSecondary)
    }
}

@Composable
fun PluginServiceIcon(@DrawableRes icon: Int, enabled: Boolean = true, size: Int = 40) {
    val c = OneUi.colors
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background((if (enabled) c.primary else c.textSecondary).copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            tint = if (enabled) c.primary else c.textSecondary,
            modifier = Modifier.size((size * 0.55f).dp),
        )
    }
}

fun LazyListScope.pluginServiceIntro(
    key: String,
    @DrawableRes icon: Int,
    about: String,
) {
    item(key = "intro:$key") {
        OneUiGroup(Modifier.padding(top = 8.dp)) {
            Row(Modifier.padding(24.dp), verticalAlignment = Alignment.Top) {
                PluginServiceIcon(icon, size = 44)
                Spacer(Modifier.width(18.dp))
                Text(about, style = MaterialTheme.typography.bodyMedium, color = OneUi.colors.text)
            }
        }
    }
}
