package com.deangelis.bes.plugin.api

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Typeface
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

/**
 * One UI 9 styled entry activity for standalone plugin APKs: shows plugin status, links to
 * Better Ecosystem Services core via AIDL bridge, and lets the user grant plugin-specific permissions.
 */
abstract class BaseBesPluginActivity : ComponentActivity() {
    abstract val plugin: BesPluginContract.Plugin
    open fun hasPermission(): Boolean = true
    open fun permissionActionLabel(): String? = null
    open fun onRequestPermission() = Unit

    private var bridgeStatus by mutableStateOf("Connecting to Better Ecosystem Services…")
    private var coreInstalled by mutableStateOf(false)
    private var permGranted by mutableStateOf(true)
    private var bound = false

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bridge = IBesCoreBridge.Stub.asInterface(service)
            bridgeStatus = runCatching { bridge.connectedSummary }.getOrDefault("Connected to core")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridgeStatus = "Core bridge disconnected"
        }
    }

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
        refreshState()
        setContent {
            PluginScreen()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshState()
    }

    override fun onDestroy() {
        if (bound) {
            runCatching { unbindService(conn) }
            bound = false
        }
        super.onDestroy()
    }

    private fun refreshState() {
        permGranted = hasPermission()
        coreInstalled = runCatching {
            packageManager.getPackageInfo(BesPluginContract.CORE_PACKAGE, 0)
            true
        }.getOrDefault(false)
        if (coreInstalled && !bound) {
            val intent = Intent(BesPluginContract.ACTION_CORE_BRIDGE).setPackage(BesPluginContract.CORE_PACKAGE)
            bound = runCatching { bindService(intent, conn, BIND_AUTO_CREATE) }.getOrDefault(false)
            if (!bound) bridgeStatus = "Open Better Ecosystem Services to activate"
        } else if (!coreInstalled) {
            bridgeStatus = "Install Better Ecosystem Services core app first"
        }
    }

    private fun openCore() {
        val i = packageManager.getLaunchIntentForPackage(BesPluginContract.CORE_PACKAGE) ?: return
        i.putExtra("page", plugin.id)
        startActivity(i)
    }

    @Composable
    private fun PluginScreen() {
        val dark = isSystemInDarkTheme()
        val bg = if (dark) Color(0xFF010102) else Color(0xFFF3F3F5)
        val surface = if (dark) Color(0xFF17171A) else Color(0xFFFCFCFF)
        val text = if (dark) Color(0xFFFCFCFF) else Color(0xFF010102)
        val secondary = if (dark) Color(0xFFA3A3A7) else Color(0xFF636368)
        val accent = if (dark) Color(0xFF528BFF) else Color(0xFF387AFF)
        val onAccent = Color(0xFFFCFCFF)
        val tonal = if (dark) Color(0xFF252528) else Color(0xFFE4E4E7)

        Box(
            Modifier
                .fillMaxSize()
                .background(bg)
                .systemBarsPadding()
                .padding(horizontal = 10.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    plugin.displayName,
                    style = TextStyle(fontFamily = OneUiFont, fontSize = 32.sp, fontWeight = FontWeight.Bold, lineHeight = 38.sp),
                    color = text,
                    textAlign = TextAlign.Center,
                )
                Text(
                    "Better Ecosystem Services plugin",
                    style = TextStyle(fontFamily = OneUiFont, fontSize = 14.sp, lineHeight = 20.sp),
                    color = secondary,
                )
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        .background(surface)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        plugin.description,
                        style = TextStyle(fontFamily = OneUiFont, fontSize = 15.sp, lineHeight = 22.sp),
                        color = text,
                    )
                    Text(
                        bridgeStatus,
                        style = TextStyle(fontFamily = OneUiFont, fontSize = 13.sp, lineHeight = 18.sp),
                        color = accent,
                    )
                }
                val permLabel = permissionActionLabel()
                if (!permGranted && permLabel != null) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(CircleShape)
                            .background(tonal)
                            .clickable { onRequestPermission() }
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            permLabel,
                            style = TextStyle(fontFamily = OneUiFont, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                            color = text,
                        )
                    }
                }
                if (coreInstalled) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(CircleShape)
                            .background(accent)
                            .clickable { openCore() }
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "Open in Better Ecosystem Services",
                            style = TextStyle(fontFamily = OneUiFont, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                            color = onAccent,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTextApi::class)
private val OneUiFont: FontFamily by lazy {
    val vf = File("/system/fonts/OneUISans-VF.ttf")
    if (vf.exists() && vf.canRead()) {
        runCatching {
            FontFamily(
                Font(vf, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
                Font(vf, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
                Font(vf, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
                Font(vf, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
            )
        }.getOrElse {
            runCatching { FontFamily(Typeface.create("sec", Typeface.NORMAL)) }.getOrDefault(FontFamily.Default)
        }
    } else {
        runCatching { FontFamily(Typeface.create("sec", Typeface.NORMAL)) }.getOrDefault(FontFamily.Default)
    }
}
