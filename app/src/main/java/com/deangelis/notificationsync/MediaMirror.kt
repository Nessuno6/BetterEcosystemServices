package com.deangelis.notificationsync

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.VolumeProvider
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import androidx.core.graphics.scale
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Media players across devices. A media notification isn't a Live Update (Android never promotes
 * MediaStyle), so it's mirrored as a real player instead: the source reads the app's MediaSession,
 * the mirror gets its own session (quick panel player, Now Bar, lock screen), and that session's
 * buttons drive the original over there.
 */
object MediaMirror {
    private const val ART_SIZE = 512
    private const val DEFAULT_ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
        PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP

    private val main = Handler(Looper.getMainLooper())

    /** Mirror key -> the session we publish for it on this device. */
    private val sessions = ConcurrentHashMap<String, MediaSession>()

    // ------------------------------------------------------------ source side

    fun token(n: Notification): MediaSession.Token? =
        n.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)

    fun controller(ctx: Context, n: Notification): MediaController? =
        token(n)?.let { runCatching { MediaController(ctx, it) }.getOrNull() }

    /** What's playing, from the app's own session. Positions use wall-clock time so the peer can extrapolate. */
    fun encode(ctx: Context, n: Notification): JSONObject? {
        val c = controller(ctx, n) ?: return null
        val md = c.metadata
        val ps = c.playbackState
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        return JSONObject()
            .put("title", md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: JSONObject.NULL)
            .put("artist", (md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)) ?: JSONObject.NULL)
            .put("album", md?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: JSONObject.NULL)
            .put("duration", md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
            .put("state", ps?.state ?: PlaybackState.STATE_NONE)
            .put("position", ps?.position ?: 0L)
            .put("speed", (ps?.playbackSpeed ?: 1f).toDouble())
            .put("updated", ps?.let { System.currentTimeMillis() - (SystemClock.elapsedRealtime() - it.lastPositionUpdateTime) } ?: 0L)
            .put("actions", ps?.actions ?: 0L)
            .put("art", art?.let { jpeg(it) } ?: JSONObject.NULL)
            .put("volume", audio(ctx).getStreamVolume(AudioManager.STREAM_MUSIC))
            .put("volumeMax", audio(ctx).getStreamMaxVolume(AudioManager.STREAM_MUSIC))
    }

    private fun audio(ctx: Context) = ctx.getSystemService(AudioManager::class.java)

    /** Runs a button press from the peer's player on the real app here. */
    fun execute(ctx: Context, n: Notification, cmd: String, pos: Long): Boolean {
        val t = controller(ctx, n)?.transportControls ?: return false
        when (cmd) {
            "play" -> t.play()
            "pause" -> t.pause()
            "next" -> t.skipToNext()
            "prev" -> t.skipToPrevious()
            "stop" -> t.stop()
            "seek" -> t.seekTo(pos)
            "volume" -> audio(ctx).setStreamVolume(AudioManager.STREAM_MUSIC, pos.toInt(), 0)
            else -> return false
        }
        return true
    }

    private fun jpeg(src: Bitmap): String {
        val scale = ART_SIZE.toFloat() / maxOf(src.width, src.height)
        val bmp = if (scale < 1f) src.scale((src.width * scale).toInt(), (src.height * scale).toInt()) else src
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    // ------------------------------------------------------------ mirror side

    /** Creates or refreshes the session for mirror [key]; returns the token for its MediaStyle notification. */
    fun publish(ctx: Context, key: String, media: JSONObject, title: String, subtitle: String, fallbackArt: Bitmap?, device: String): MediaSession.Token {
        val s = sessions.getOrPut(key) {
            MediaSession(ctx, "mirror:$key").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() = command(key, "play")
                    override fun onPause() = command(key, "pause")
                    override fun onSkipToNext() = command(key, "next")
                    override fun onSkipToPrevious() = command(key, "prev")
                    override fun onStop() = command(key, "stop")
                    override fun onSeekTo(pos: Long) = command(key, "seek", pos)
                }, main)
            }
        }
        // Remote before anything else: an active, playing session that's still local makes One UI think
        // this device started playing, and Buds Auto Switch pulls the earbuds away from the real player.
        remoteVolume(ctx, s, key, media, device)
        val art = media.optString("art").takeIf { !media.isNull("art") && it.isNotEmpty() }
            ?.let { runCatching { Base64.decode(it, Base64.DEFAULT).let { b -> BitmapFactory.decodeByteArray(b, 0, b.size) } }.getOrNull() }
            ?: fallbackArt
        s.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, media.str("title") ?: title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, media.str("artist") ?: subtitle)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, media.str("album"))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, media.optLong("duration"))
                .apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
                .build()
        )
        // Convert the peer's wall-clock timestamp back to our elapsedRealtime base.
        val updated = media.optLong("updated").takeIf { it > 0 }
            ?.let { SystemClock.elapsedRealtime() - (System.currentTimeMillis() - it) }
            ?: SystemClock.elapsedRealtime()
        s.setPlaybackState(
            PlaybackState.Builder()
                .setState(media.optInt("state", PlaybackState.STATE_NONE), media.optLong("position"), media.optDouble("speed", 1.0).toFloat(), updated)
                .setActions(media.optLong("actions").takeIf { it != 0L } ?: DEFAULT_ACTIONS)
                .build()
        )
        lastMedia[key] = media to device
        if (!s.isActive) s.isActive = true
        return s.sessionToken
    }

    /** Volume providers per mirror, so updates reuse the one the system already knows. */
    private val volumes = ConcurrentHashMap<String, VolumeProvider>()

    /** Latest state per mirror, to re-apply the volume setting when the user flips it. */
    private val lastMedia = ConcurrentHashMap<String, Pair<JSONObject, String>>()

    /** The "control the other device's volume" switch changed: update the players already showing. */
    fun applyVolumeSetting(ctx: Context) {
        sessions.forEach { (key, s) ->
            val (media, device) = lastMedia[key] ?: return@forEach
            remoteVolume(ctx, s, key, media, device)
        }
    }

    /**
     * The sound comes from the other device: the session is always remote playback there, so the
     * player doesn't claim "This phone" and the system never sees local audio starting here. With the
     * volume switch on, volume changes go to the device that's playing; off, the volume is fixed,
     * which keeps volume keys on this device.
     */
    private fun remoteVolume(ctx: Context, s: MediaSession, key: String, media: JSONObject, device: String) {
        val max = media.optInt("volumeMax")
        val control = max > 0 && SyncPrefs.remoteVolume(ctx)
        val type = if (control) VolumeProvider.VOLUME_CONTROL_ABSOLUTE else VolumeProvider.VOLUME_CONTROL_FIXED
        val current = if (control) media.optInt("volume").coerceIn(0, max) else 0
        val existing = volumes[key]
        if (existing != null && existing.volumeControl == type && existing.maxVolume == (if (control) max else 0)) {
            if (control && existing.currentVolume != current) existing.currentVolume = current
            return
        }
        val provider = if (!control) object : VolumeProvider(VOLUME_CONTROL_FIXED, 0, 0, device) {}
        else object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, max, current, device) {
            override fun onSetVolumeTo(volume: Int) = set(volume)
            override fun onAdjustVolume(direction: Int) = set(currentVolume + direction)
            private fun set(v: Int) {
                val clamped = v.coerceIn(0, maxVolume)
                currentVolume = clamped
                command(key, "volume", clamped.toLong())
            }
        }
        volumes[key] = provider
        s.setPlaybackToRemote(provider)
    }

    fun release(key: String) {
        volumes.remove(key)
        lastMedia.remove(key)
        sessions.remove(key)?.release()
    }

    /** Releases the players of mirrors starting with [prefix] (one origin device), except [keep]. */
    fun releaseAllExcept(prefix: String, keep: Set<String>) {
        sessions.keys.filter { it.startsWith(prefix) && it !in keep }.forEach(::release)
    }

    private fun command(key: String, cmd: String, pos: Long = 0) {
        SyncEngine.sendBack(key, JSONObject().put("t", "media").put("cmd", cmd).put("pos", pos))
    }

    private fun JSONObject.str(name: String): String? = optString(name).takeIf { !isNull(name) && it.isNotEmpty() }
}
