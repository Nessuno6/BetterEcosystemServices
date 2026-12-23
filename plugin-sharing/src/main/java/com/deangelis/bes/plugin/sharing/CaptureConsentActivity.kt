package com.deangelis.bes.plugin.sharing

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class CaptureConsentActivity : ComponentActivity() {
    private lateinit var session: ScreenMirror.Session
    private var asked = false

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) {
            ScreenShareService.start(this, session, r.resultCode, data)
        } else {
            ScreenMirror.declined(this, session, asked)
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
        if (savedInstanceState != null) return
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val prompt = mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        if (Privileged.enabled(this)) {
            Thread {
                Privileged.run(this, "appops set $packageName PROJECT_MEDIA allow")
                runOnUiThread { launch(prompt) }
            }.start()
        } else {
            launch(prompt)
        }
    }

    private fun launch(prompt: Intent) = runCatching { consent.launch(prompt) }.onFailure {
        ScreenMirror.declined(this, session, asked)
        finish()
    }
}
