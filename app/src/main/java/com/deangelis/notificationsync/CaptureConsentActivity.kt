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
    private var cast = false
    private var pkg = ""
    private var label = ""

    private fun castSession() = AppCast.Session(session.id, session.peer, session.peerName, pkg, label)

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) {
            if (cast) AppCastService.start(this, castSession(), r.resultCode, data)
            else ScreenShareService.start(this, session, r.resultCode, data)
        } else {
            if (cast) AppCast.failed(castSession(), "capture refused", tellPeer = asked)
            else ScreenMirror.declined(session, asked)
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
        cast = intent.getBooleanExtra("cast", false)
        pkg = intent.getStringExtra("pkg") ?: ""
        label = intent.getStringExtra("label") ?: "App"
        if (savedInstanceState != null) return // the prompt is already up
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // The whole screen: picking a single app is App casting.
        val prompt = mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        if (SyncPrefs.useRoot(this)) {
            // Pre-approve this app for screen capture so Android skips its prompt.
            Thread {
                Root.run("appops set $packageName PROJECT_MEDIA allow")
                runOnUiThread { launch(prompt) }
            }.start()
        } else {
            launch(prompt)
        }
    }

    private fun launch(prompt: Intent) = runCatching { consent.launch(prompt) }.onFailure {
        if (cast) AppCast.failed(castSession(), "couldn't start capture", tellPeer = asked)
        else ScreenMirror.declined(session, asked)
        finish()
    }
}
