package com.deangelis.notificationsync

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.Collections

/** Shows a video sink's [SurfaceView]: the decoder starts when the surface exists and stops with it. */
private class DecoderSurface(private val onSink: (SurfaceDecoder?) -> Unit) : SurfaceHolder.Callback {
    private var decoder: SurfaceDecoder? = null

    override fun surfaceCreated(holder: SurfaceHolder) {
        val d = SurfaceDecoder(holder.surface) { SecondScreenService.keyFrame() }
        decoder = d
        SecondScreenService.addSink(d)
        onSink(d)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        decoder?.let { SecondScreenService.removeSink(it) }
        decoder = null
        onSink(null)
    }
}

/** Hides the system bars and keeps the screen on, for a window that's all picture. */
private fun ComponentActivity.fullScreen() {
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowInsetsControllerCompat(window, window.decorView).apply {
        hide(WindowInsetsCompat.Type.systemBars())
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

/**
 * The second screen on a Miracast receiver: this window fills the receiver's display (which is a
 * display of this device while connected) with the desktop's picture.
 */
class SecondScreenOutputActivity : ComponentActivity() {
    companion object {
        private val open = Collections.synchronizedSet(mutableSetOf<SecondScreenOutputActivity>())
        fun closeAll() = open.toList().forEach { a -> a.runOnUiThread { a.finish() } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        open += this
        fullScreen()
        setContent {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                val size by SecondScreenService.size.collectAsState()
                if (size.first > 0) {
                    AndroidView(
                        factory = { SurfaceView(it).apply { holder.addCallback(DecoderSurface {}) } },
                        modifier = Modifier.aspectRatio(size.first.toFloat() / size.second),
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        open -= this
        super.onDestroy()
    }
}

/**
 * This device as the remote for a second screen on a TV: the desktop's picture to touch, plus the
 * apps list, Back and Stop. Closing it leaves the second screen running.
 */
class SecondScreenRemoteActivity : ComponentActivity() {
    companion object {
        private val open = Collections.synchronizedSet(mutableSetOf<SecondScreenRemoteActivity>())
        fun closeAll() = open.toList().forEach { a -> a.runOnUiThread { a.finish() } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (SecondScreenService.size.value.first == 0) return finish()
        open += this
        fullScreen()
        setContent { Remote() }
    }

    override fun onDestroy() {
        open -= this
        super.onDestroy()
    }

    @Composable
    private fun Remote() {
        val size by SecondScreenService.size.collectAsState()
        val local by SecondScreen.local.collectAsState()
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            Text(
                local?.status ?: "Second screen",
                color = Color(0xFFB0B0B0), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.statusBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
            )
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (size.first > 0) {
                    Box(
                        Modifier.aspectRatio(size.first.toFloat() / size.second).pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val e = awaitPointerEvent()
                                    val p = e.changes.firstOrNull() ?: continue
                                    val action = when {
                                        p.pressed && !p.previousPressed -> ScreenStream.TOUCH_DOWN
                                        !p.pressed && p.previousPressed -> ScreenStream.TOUCH_UP
                                        p.pressed -> ScreenStream.TOUCH_MOVE
                                        else -> null
                                    }
                                    if (action != null) {
                                        SecondScreenService.touch(action, p.position.x / this.size.width, p.position.y / this.size.height)
                                    }
                                    p.consume()
                                }
                            }
                        },
                    ) {
                        AndroidView(
                            factory = { SurfaceView(it).apply { holder.addCallback(DecoderSurface {}) } },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            Text(
                "Touch the picture to use the second screen. Closing this leaves it running.",
                color = Color(0xFF8A8A8A), style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).align(Alignment.CenterHorizontally),
            )
            Row(
                Modifier.align(Alignment.CenterHorizontally).navigationBarsPadding().padding(bottom = 12.dp)
                    .clip(CircleShape).background(Color(0xCC1C1C1E)).padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(R.drawable.ic_recents, "Next window") { SecondScreenService.key(ScreenStream.KEY_RECENTS) }
                Button(R.drawable.ic_apps, "Apps") { SecondScreenService.key(ScreenStream.KEY_HOME) }
                Button(R.drawable.ic_back, "Back") { SecondScreenService.key(ScreenStream.KEY_BACK) }
                Box(Modifier.size(width = 1.dp, height = 24.dp).background(Color(0x55FFFFFF)))
                Button(R.drawable.ic_close, "Stop second screen") { SecondScreen.stop(this@SecondScreenRemoteActivity); finish() }
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    @Composable
    private fun Button(icon: Int, label: String, onClick: () -> Unit) {
        Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), label, tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }
}
