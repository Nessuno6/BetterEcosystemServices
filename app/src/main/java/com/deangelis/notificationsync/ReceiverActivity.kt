package com.deangelis.notificationsync

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.Collections

/**
 * What a Miracast source (a PC, a phone) shows on this device, full screen. Back ends the session;
 * the receiver stays on for the next one.
 */
class ReceiverActivity : ComponentActivity() {
    companion object {
        private val open = Collections.synchronizedSet(mutableSetOf<ReceiverActivity>())
        fun closeAll() = open.toList().forEach { a -> a.runOnUiThread { a.finish() } }
    }

    private val callback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = MiracastReceiver.surfaceReady(holder.surface)
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
        override fun surfaceDestroyed(holder: SurfaceHolder) = MiracastReceiver.surfaceReady(null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (MiracastReceiver.state.value !is MiracastReceiver.State.Showing) return finish()
        open += this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent {
            val state by MiracastReceiver.state.collectAsState()
            val s = state as? MiracastReceiver.State.Showing
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                if (s != null) {
                    AndroidView(
                        factory = { SurfaceView(it).apply { holder.addCallback(callback); setOnTouchListener { v, e -> onTouch(v, e); true } } },
                        // Fit keeps the picture's shape; fill stretches a picture of another shape to the edges.
                        modifier = if (SyncPrefs.receiverFill(this@ReceiverActivity)) Modifier.fillMaxSize()
                        else Modifier.aspectRatio(s.width.toFloat() / s.height),
                    )
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                MiracastReceiver.disconnect()
                finish()
            }
        })
    }

    /** Touches on the picture go to the source, which uses them as touch input. */
    private fun onTouch(v: android.view.View, e: android.view.MotionEvent) {
        fun point(i: Int) = Triple(e.getPointerId(i), e.getX(i) / v.width, e.getY(i) / v.height)
        val all = (0 until e.pointerCount).map(::point)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_POINTER_DOWN ->
                ReceiverService.running?.touch(0, listOf(point(e.actionIndex)))
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_POINTER_UP ->
                ReceiverService.running?.touch(1, listOf(point(e.actionIndex)))
            android.view.MotionEvent.ACTION_MOVE -> ReceiverService.running?.touch(2, all)
            android.view.MotionEvent.ACTION_CANCEL -> ReceiverService.running?.touch(1, all)
        }
    }

    override fun onDestroy() {
        open -= this
        super.onDestroy()
    }
}
