package com.deangelis.notificationsync

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log

/**
 * Quick panel tile that cuts every connection the app has (and brings them back), for when
 * something else needs the Wi-Fi radio to itself: Samsung's Auto Hotspot, using the phone as a
 * toolbar in Samsung Notes, and the like. Lit while connections are on.
 */
class PauseTile : TileService() {

    override fun onStartListening() = update()

    override fun onClick() {
        val pause = !SyncPrefs.paused(this)
        Log.i("PauseTile", if (pause) "pausing connections" else "resuming connections")
        SyncEngine.setPaused(this, pause)
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        val paused = SyncPrefs.paused(this)
        tile.state = if (paused) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.subtitle = if (paused) "Paused" else "On"
        tile.updateTile()
    }

    companion object {
        /** The state changed somewhere else (in the app): redraw the tile if it's showing. */
        fun refresh(ctx: Context) = runCatching {
            requestListeningState(ctx, ComponentName(ctx, PauseTile::class.java))
        }
    }
}
