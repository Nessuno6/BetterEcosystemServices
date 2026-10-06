package com.deangelis.notificationsync

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Invisible step that gets Android's permission to capture the screen, then hands it to
 * [ScreenShareService]. Android asks every time; with root (developer options) the app is
 * pre-approved, so the prompt is skipped.
 */
class CaptureConsentActivity : ComponentActivity() {
    private lateinit var session: ScreenMirror.Session
    private var asked = false

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) {
            ScreenShareService.start(this, session, r.resultCode, data)
        } else {
            ScreenMirror.declined(session, asked)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenMirror.cancelNotices(this)
        session = ScreenMirror.Session(
            intent.getStringExtra("session") ?: return finish(),
            intent.getStringExtra("peer") ?: return finish(),
            intent.getStringExtra("name") ?: "your device",
        )
        asked = intent.getBooleanExtra("asked", false)
        if (savedInstanceState != null) return // the prompt is already up
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // The whole screen: picking a single app is App casting.
        val prompt = mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        if (Privileged.enabled(this)) {
            // Pre-approve this app for screen capture so Android skips its prompt.
            Thread {
                Privileged.run(this, "appops set $packageName PROJECT_MEDIA allow")
                runOnUiThread { launch(prompt) }
            }.start()
        } else {
            launch(prompt)
        }
    }

    private fun launch(prompt: Intent) = runCatching { consent.launch(prompt) }.onFailure {
        ScreenMirror.declined(session, asked)
        finish()
    }
}
