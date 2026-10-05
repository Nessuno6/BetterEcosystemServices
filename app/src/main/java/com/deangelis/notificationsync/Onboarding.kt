package com.deangelis.notificationsync

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.deangelis.notificationsync.ui.OneUiButton
import com.deangelis.notificationsync.ui.OneUiIconButton
import com.deangelis.notificationsync.ui.theme.OneUi

/** One point on the intro page: what the app does and how, in plain words. */
private data class IntroPoint(@DrawableRes val icon: Int, val title: String, val text: String)

private val IntroPoints = listOf(
    IntroPoint(
        R.drawable.ic_devices,
        "Pair your devices once",
        "Install Better Ecosystem Services on each device and enter the same pairing code in Settings → General. " +
            "Every device with the code connects to all the others, for every service.",
    ),
    IntroPoint(
        R.drawable.ic_home,
        "Pick a service on Home",
        "Notification sync is ready now; screen mirroring and app casting are on the way. Each service " +
            "explains itself on its page and has its own settings.",
    ),
    IntroPoint(
        R.drawable.ic_notification_sync,
        "Choose what to sync",
        "Only the apps you turn on in Apps to sync are shared. Reply to chats, control music and " +
            "dismiss notifications from whichever device is in your hand.",
    ),
    IntroPoint(
        R.drawable.ic_wifi,
        "Directly on your Wi-Fi",
        "On a network you trust, like your home Wi-Fi, notifications go straight from one device to " +
            "the other without leaving your network.",
    ),
    IntroPoint(
        R.drawable.ic_wifi_direct,
        "Or straight to each other",
        "With no shared Wi-Fi, like on public Wi-Fi or with none around, nearby devices link up over " +
            "Wi-Fi Direct, with no router or internet.",
    ),
    IntroPoint(
        R.drawable.ic_globe,
        "Over the internet everywhere else",
        "Sign in with Google to keep syncing when you're out or on public Wi-Fi. Firebase only passes " +
            "notifications along and deletes each one within 30 seconds.",
    ),
    IntroPoint(
        R.drawable.ic_lock,
        "Private by design",
        "Everything is end-to-end encrypted with your pairing code, so only your devices can read it. " +
            "Your history stays on this device.",
    ),
)

/**
 * How the app works, shown once on first launch ([onDone] = "Start") and again from About →
 * How it works, where [onBack] adds the back arrow.
 */
@Composable
fun IntroScreen(onDone: () -> Unit, onBack: (() -> Unit)? = null) {
    val c = OneUi.colors
    Column(
        Modifier
            .fillMaxSize()
            .background(c.background)
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
            if (onBack != null) OneUiIconButton(R.drawable.ic_back, "Back", onClick = onBack)
        }
        Column(
            Modifier
                .weight(1f)
                .widthIn(max = 600.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(24.dp))
            Image(
                painterResource(if (isSystemInDarkTheme()) R.drawable.logo_dark else R.drawable.logo_light),
                contentDescription = null,
                modifier = Modifier.size(72.dp),
            )
            Spacer(Modifier.height(20.dp))
            Text(
                "Welcome to Better Ecosystem Services",
                style = MaterialTheme.typography.headlineSmall,
                color = c.text,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Your devices, working together",
                style = MaterialTheme.typography.bodyLarge,
                color = c.textSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(36.dp))
            Column(verticalArrangement = Arrangement.spacedBy(28.dp)) {
                IntroPoints.forEach { IntroRow(it) }
            }
            Spacer(Modifier.height(32.dp))
            if (onBack == null) {
                Text(
                    "Next, the app asks for notification access and a few permissions it needs to work.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.textSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(24.dp))
            }
        }
        OneUiButton(
            if (onBack == null) "Start" else "Done",
            onClick = onDone,
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .padding(horizontal = 32.dp, vertical = 16.dp),
        )
    }
}

@Composable
private fun IntroRow(p: IntroPoint) {
    val c = OneUi.colors
    Row {
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(c.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(p.icon), null, tint = c.primary, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(p.title, style = MaterialTheme.typography.titleMedium, color = c.text)
            Spacer(Modifier.height(4.dp))
            Text(p.text, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
        }
    }
}
