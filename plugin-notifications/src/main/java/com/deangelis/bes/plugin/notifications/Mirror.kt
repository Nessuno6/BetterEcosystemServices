package com.deangelis.bes.plugin.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Base64
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.drawable.toBitmap
import com.deangelis.bes.plugin.notifications.wear.WearBridge
import com.deangelis.bes.ui.R as UiR
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

object Mirror {
    const val CHANNEL_PREFIX = "mirror:"
    private const val TEST_CHANNEL = "test"
    private const val NOTIFICATION_ID = 1
    private const val MAX_CHOICES = 5
    private const val MAX_ACTIONS = 3
    private const val ONGOING_GROUP = "mirror-ongoing"
    private const val DEFAULT_ACCENT_COLOR = 0xFF387AFF.toInt()

    private val isSamsung: Boolean by lazy {
        Build.MANUFACTURER.equals("samsung", ignoreCase = true) ||
            Build.BRAND.equals("samsung", ignoreCase = true)
    }

    private val ongoingPayloads = ConcurrentHashMap<String, JSONObject>()
    private val shownContent = ConcurrentHashMap<String, Int>()
    private val dismissedContent = ConcurrentHashMap<String, Int>()
    private val appIcons = ConcurrentHashMap<String, String>()
    private val appIconColors = ConcurrentHashMap<String, Int>()

    private fun contentOf(m: JSONObject) = listOf("title", "text", "big", "sub").map { m.optString(it) }.hashCode()

    fun localKey(origin: String, key: String) = "$origin~$key"

    fun splitKey(localKey: String): Pair<String, String>? {
        val i = localKey.indexOf('~')
        if (i <= 0) return null
        return localKey.substring(0, i) to localKey.substring(i + 1)
    }

    fun encode(ctx: Context, sbn: StatusBarNotification, smartReplies: List<CharSequence> = emptyList()): JSONObject? {
        val n = sbn.notification
        val e = n.extras
        val bar = NowBar.read(ctx, sbn)
        val paused = bar?.clock?.takeIf { !it.running }
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: e.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
            ?: bar?.title
        val text = e.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            .let { if (it.isNullOrBlank()) bar?.text ?: it else it }
            .let { t -> if (paused?.shown == null) t else listOfNotNull(t?.takeIf(String::isNotBlank), paused.shown).joinToString(" · ") }
        if (title.isNullOrBlank() && text.isNullOrBlank()) return null

        val pkg = sbn.packageName
        val ongoing = sbn.isOngoing || !sbn.isClearable
        val kind = if (ongoing) OngoingKind.of(ctx, sbn) else null
        val isPlayer = kind == OngoingKind.Media || kind == OngoingKind.Video
        val sourceLarge = n.getLargeIcon()?.let { iconToBase64(ctx, it, 128) }
        val appIcon = appIconBase64(ctx, pkg)
        return JSONObject()
            .put("t", "post")
            .put("key", sbn.key)
            .put("pkg", pkg)
            .put("app", appLabel(ctx, pkg))
            .put("title", title ?: "")
            .put("text", text ?: "")
            .put("big", expandedText(n) ?: JSONObject.NULL)
            .put("sub", e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: JSONObject.NULL)
            .put("when", bar?.clock?.takeIf { it.running }?.at ?: if (n.`when` != 0L) n.`when` else sbn.postTime)
            .put("color", n.color)
            .put("alertOnce", n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
            .put("small", n.smallIcon?.let { iconToBase64(ctx, it, 48) } ?: JSONObject.NULL)
            .put("appIcon", appIcon ?: JSONObject.NULL)
            .put("large", (sourceLarge ?: appIcon) ?: JSONObject.NULL)
            .put("contentLarge", sourceLarge != null)
            .put("ongoing", ongoing)
            .put("keep", pkg in NotifPrefs.keepOnDismiss(ctx))
            .put("kind", kind?.name ?: JSONObject.NULL)
            .put("media", (if (isPlayer) MediaMirror.encode(ctx, n) else null) ?: JSONObject.NULL)
            .put("progress", progress(e) ?: bar?.progress?.let { (value, max) ->
                JSONObject().put("max", max).put("value", value).put("indeterminate", false)
            } ?: JSONObject.NULL)
            .put("live", n.flags and Notification.FLAG_PROMOTED_ONGOING != 0 || bar != null)
            .put("critical", n.shortCriticalText ?: bar?.chip?.takeIf { bar.clock == null } ?: JSONObject.NULL)
            .put("pstyle", progressStyle(ctx, n) ?: JSONObject.NULL)
            .put("chrono", if (e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) {
                JSONObject().put("down", e.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
            } else bar?.clock?.takeIf { it.running }?.let { JSONObject().put("down", it.down) } ?: JSONObject.NULL)
            .put("nowbar", bar?.json?.also { if (n.getLargeIcon() != null) it.put("icon", appIconBase64(ctx, pkg) ?: JSONObject.NULL) }
                ?: JSONObject.NULL)
            .put("reply", replyInfo(n, smartReplies) ?: JSONObject.NULL)
            .put("conv", conversation(n) ?: JSONObject.NULL)
    }

    private fun progress(e: Bundle): JSONObject? {
        if ("Media" in e.getString(Notification.EXTRA_TEMPLATE).orEmpty()) return null
        val max = e.getInt(Notification.EXTRA_PROGRESS_MAX)
        val indeterminate = e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
        if (max <= 0 && !indeterminate) return null
        return JSONObject().put("max", max).put("value", e.getInt(Notification.EXTRA_PROGRESS)).put("indeterminate", indeterminate)
    }

    private fun progressStyle(ctx: Context, n: Notification): JSONObject? {
        if (n.extras.getString(Notification.EXTRA_TEMPLATE)?.endsWith("ProgressStyle") != true) return null
        val style = runCatching { Notification.Builder.recoverBuilder(ctx, n).style as? Notification.ProgressStyle }
            .getOrNull() ?: return null
        return JSONObject()
            .put("progress", style.progress)
            .put("indeterminate", style.isProgressIndeterminate)
            .put("styled", style.isStyledByProgress)
            .put("segments", JSONArray(style.progressSegments.map { JSONObject().put("len", it.length).put("color", it.color) }))
            .put("points", JSONArray(style.progressPoints.map { JSONObject().put("pos", it.position).put("color", it.color) }))
            .put("tracker", style.progressTrackerIcon?.let { iconToBase64(ctx, it, 72) } ?: JSONObject.NULL)
    }

    fun replyAction(n: Notification): Notification.Action? {
        val candidates = n.actions?.filter { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }.orEmpty()
        return candidates.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
            ?: candidates.firstOrNull()
    }

    private fun replyInfo(n: Notification, smartReplies: List<CharSequence>): JSONObject? {
        val action = replyAction(n) ?: return null
        val choices = (action.remoteInputs.flatMap { it.choices?.toList().orEmpty() } + smartReplies)
            .map { it.toString().trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_CHOICES)
        return JSONObject()
            .put("label", action.remoteInputs.firstOrNull { it.allowFreeFormInput }?.label?.toString() ?: JSONObject.NULL)
            .put("choices", JSONArray(choices))
    }

    private fun conversation(n: Notification): JSONObject? {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) ?: return null
        val me = style.user
        val msgs = JSONArray()
        style.messages.takeLast(10).forEach { m ->
            val p = m.person
            val mine = p == null || (me.key != null && p.key == me.key) || (me.name != null && p.name == me.name)
            msgs.put(JSONObject().put("who", if (mine) JSONObject.NULL else p?.name?.toString() ?: "").put("text", m.text?.toString() ?: ""))
        }
        if (msgs.length() == 0) return null
        return JSONObject()
            .put("title", style.conversationTitle?.toString() ?: JSONObject.NULL)
            .put("group", style.isGroupConversation)
            .put("msgs", msgs)
    }

    private fun expandedText(n: Notification): String? {
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)?.let { style ->
            val lines = style.messages.takeLast(6).map { m ->
                val who = m.person?.name
                if (who.isNullOrBlank()) m.text.toString() else "$who: ${m.text}"
            }
            if (lines.isNotEmpty()) return lines.joinToString("\n")
        }
        n.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.let { lines ->
            if (lines.isNotEmpty()) return lines.joinToString("\n")
        }
        return n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
    }

    fun appLabel(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    fun appIcon(ctx: Context, pkg: String): Drawable? =
        runCatching { ctx.packageManager.getApplicationIcon(pkg) }.getOrNull()

    private fun appIconBase64(ctx: Context, pkg: String): String? =
        appIcons[pkg] ?: appIcon(ctx, pkg)?.let { d ->
            val bmp = runCatching { AppIconCropPolicy.renderFullSizeIcon(d, 128) }
                .getOrElse { d.toBitmap(128, 128, Bitmap.Config.ARGB_8888) }
            bitmapToBase64(bmp)
        }?.also { appIcons[pkg] = it }

    private fun iconToBase64(ctx: Context, icon: Icon, size: Int): String? =
        runCatching { icon.loadDrawable(ctx)?.let { drawableToBase64(it, size) } }.getOrNull()

    private fun drawableToBase64(d: Drawable, size: Int): String =
        bitmapToBase64(d.toBitmap(size, size, Bitmap.Config.ARGB_8888))

    private fun bitmapToBase64(bmp: Bitmap): String {
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun resolveAppIconAccentColor(pkg: String, icon: Bitmap?): Int? {
        if (pkg.isNotEmpty()) {
            appIconColors[pkg]?.let { cached -> return if (cached == 0) null else cached }
        }
        val extracted = icon?.let(AppAccentColorPolicy::extractFromBitmap)
        if (pkg.isNotEmpty() && icon != null) {
            appIconColors[pkg] = extracted ?: 0
        }
        return extracted
    }

    private fun decodeBitmap(b64: String?): Bitmap? = b64?.takeIf { it.isNotEmpty() }?.let {
        runCatching { Base64.decode(it, Base64.DEFAULT).let { b -> BitmapFactory.decodeByteArray(b, 0, b.size) } }.getOrNull()
    }

    fun post(ctx: Context, m: JSONObject, silent: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        val key = m.optString("key").ifEmpty { return }
        val pkg = m.optString("pkg")
        val appName = m.optString("app", pkg)

        val content = contentOf(m)
        if (dismissedContent[key] == content) return
        dismissedContent.remove(key)
        shownContent[key] = content

        val kind = if (m.optBoolean("ongoing")) OngoingKind.parse(m.optString("kind").takeIf { !m.isNull("kind") }) else null
        val channelId = if (kind != null) ongoingChannel(nm, kind) else appChannel(nm, pkg, appName)

        val text = m.optString("text")
        val big = m.optString("big").takeIf { m.has("big") && !m.isNull("big") } ?: text
        val small = decodeBitmap(m.optString("small").takeIf { !m.isNull("small") })
        val large = decodeBitmap(m.optString("large").takeIf { !m.isNull("large") })
        val remoteAppIcon = decodeBitmap(m.optString("appIcon").takeIf { m.has("appIcon") && !m.isNull("appIcon") })
        val localAppIcon = if (remoteAppIcon == null && pkg.isNotEmpty()) {
            appIcon(ctx, pkg)?.let { runCatching { AppIconCropPolicy.renderFullSizeIcon(it, 128) }.getOrNull() }
        } else {
            null
        }
        val appIconBitmap = remoteAppIcon ?: localAppIcon
        // Separate the source app icon (shown on the LEFT on One UI) from actual content art
        // (contact avatar, video thumbnail, etc., shown on the RIGHT only when distinct).
        val leftIconBitmap = appIconBitmap ?: large
        val contentLargeBitmap = when {
            m.has("contentLarge") -> if (m.optBoolean("contentLarge")) large else null
            remoteAppIcon != null -> large
            else -> null
        }

        val launch = ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?: Intent(ctx, NotificationsPluginActivity::class.java)
        val contentIntent = PendingIntent.getActivity(
            ctx, key.hashCode(), launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val monoSmallIcon = kind?.let { IconCompat.createWithResource(ctx, it.icon) }
            ?: small?.let { IconCompat.createWithBitmap(it) }
            ?: IconCompat.createWithResource(ctx, UiR.drawable.ic_stat_sync)
        val mediaObj = m.optJSONObject("media")
        val useLiveMedia = mediaObj != null &&
            NotifPrefs.liveMediaNotification(ctx, defaultValue = WearBridge.isWatchCompanionReady(ctx))
        val mediaArt = if (useLiveMedia) {
            decodeBitmap(mediaObj!!.optString("art").takeIf { !mediaObj.isNull("art") && it.isNotEmpty() })
        } else {
            null
        }
        val effectiveTitle = if (useLiveMedia) {
            mediaObj!!.optString("title").takeIf { !mediaObj.isNull("title") && it.isNotBlank() }
                ?: m.optString("title")
        } else {
            m.optString("title")
        }
        val effectiveText = if (useLiveMedia) {
            mediaObj!!.optString("artist").takeIf { !mediaObj.isNull("artist") && it.isNotBlank() }
                ?: text
        } else {
            text
        }
        val extractedIconColor = resolveAppIconAccentColor(pkg, appIconBitmap ?: leftIconBitmap)
        val accentColor = AppAccentColorPolicy.resolveColor(
            sourceNotificationColor = m.optInt("color"),
            extractedAppIconColor = extractedIconColor,
            defaultColor = DEFAULT_ACCENT_COLOR,
        )
        val subTextJoined = listOfNotNull(
            appName,
            m.optString("name").takeIf { it.isNotBlank() },
            m.optString("sub").takeIf { !m.isNull("sub") && it.isNotBlank() },
        ).joinToString(" · ")

        val b = NotificationCompat.Builder(ctx, channelId)
            .setSmallIcon(
                if (isSamsung) {
                    leftIconBitmap?.let { IconCompat.createWithBitmap(it) } ?: monoSmallIcon
                } else {
                    monoSmallIcon
                }
            )
            .setContentTitle(effectiveTitle)
            .setContentText(effectiveText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(if (useLiveMedia) effectiveText else big))
            .setSubText(subTextJoined)
            .setWhen(m.optLong("when", System.currentTimeMillis()))
            .setShowWhen(!useLiveMedia)
            .setAutoCancel(kind == null)
            .setOngoing(kind != null)
            .setOnlyAlertOnce(m.optBoolean("alertOnce") || kind != null)
            .setVisibility(if (kind != null) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(contentIntent)
            .addExtras(Bundle().apply {
                putString(EXTRA_REMOTE_KEY, key)
                putBoolean(EXTRA_KEEP, m.optBoolean("keep"))
                if (isSamsung) {
                    // On Samsung One UI, android.showSmallIcon=true replaces BES's blue bell
                    // launcher icon on the left with smallIcon (our full-color synced app icon).
                    putBoolean("android.showSmallIcon", true)
                    if (kind != null) {
                        putInt(NowBar.PREFIX + "chipBgColor", accentColor)
                        putInt(NowBar.PREFIX + "progressSegments.progressColor", accentColor)
                        runCatching { monoSmallIcon.toIcon(ctx) }.getOrNull()?.let {
                            putParcelable(NowBar.PREFIX + "chipIcon", it)
                        }
                        leftIconBitmap?.let { Icon.createWithBitmap(it) }?.let { cardIcon ->
                            putParcelable(NowBar.PREFIX + "cardIcon", cardIcon)
                            putParcelable(NowBar.PREFIX + "nowbarIcon", cardIcon)
                        }
                    }
                }
            })
        if (isSamsung) {
            if (!useLiveMedia) contentLargeBitmap?.let { b.setLargeIcon(it) }
        } else {
            (mediaArt ?: large)?.let { b.setLargeIcon(it) }
        }
        b.setColor(accentColor)
        if (silent) b.setSilent(true)
        kind?.let { b.setCategory(it.category) }
        // When the BES Watch companion is installed and bridging ongoing/media updates natively
        // to the Watch Now Bar (with the source app's icon), mark the phone ongoing notification
        // local-only so Samsung's built-in bridge doesn't show a duplicate "[bell] BES · Noti..." pill.
        if (kind != null && WearBridge.isWatchCompanionReady(ctx)) {
            b.setLocalOnly(true)
        }
        if (useLiveMedia) {
            addMediaActions(ctx, b, key, mediaObj!!)
        }
        if (!useLiveMedia && (!m.has("pstyle") || m.isNull("pstyle"))) m.optJSONObject("progress")?.let {
            b.setProgress(it.optInt("max"), it.optInt("value"), it.optBoolean("indeterminate"))
        }
        m.optJSONObject("chrono")?.let { b.setUsesChronometer(true).setChronometerCountDown(it.optBoolean("down")) }
        m.optJSONObject("reply")?.let { addReplyActions(ctx, b, key, m, it) }
        m.optJSONObject("nowbar")?.let { bar ->
            bar.optJSONArray("acts")?.let { addNowBarActions(ctx, b, key, it, kind) }
            val barCardBmp = decodeBitmap(bar.optString("icon").takeIf { !bar.isNull("icon") }) ?: leftIconBitmap
            b.addExtras(Bundle().apply {
                putInt(NowBar.PREFIX + "style", 1)
                if ((0 until (bar.optJSONArray("acts")?.length() ?: 0)).any { bar.optJSONArray("acts")!!.optString(it).isNotBlank() }) {
                    putInt(NowBar.PREFIX + "actionType", 1)
                    putInt(NowBar.PREFIX + "actionPrimarySet", 1)
                }
                m.optJSONObject("chrono")?.let { chrono ->
                    val view = RemoteViews(ctx.packageName, R.layout.nowbar_chronometer).apply {
                        val base = SystemClock.elapsedRealtime() + (m.optLong("when") - System.currentTimeMillis())
                        setChronometer(R.id.nowbar_chronometer, base, null, true)
                        setChronometerCountDown(R.id.nowbar_chronometer, chrono.optBoolean("down"))
                    }
                    putParcelable(NowBar.PREFIX + "chronometerRemoteView", view)
                    putString(NowBar.PREFIX + "chronometerRemoteViewTag", "nowbar_chronometer")
                    putInt(NowBar.PREFIX + "chronometerRemoteViewPosition", 1)
                    putInt(NowBar.PREFIX + "nowbarChronometerPosition", 1)
                }
                putString(NowBar.PREFIX + "nowbarPrimaryInfo", m.optString("title"))
                putString(NowBar.PREFIX + "secondaryInfo", text)
                barCardBmp?.let { Icon.createWithBitmap(it) }?.let { icon ->
                    putParcelable(NowBar.PREFIX + "cardIcon", icon)
                    putParcelable(NowBar.PREFIX + "nowbarIcon", icon)
                    if (!isSamsung) putParcelable(NowBar.PREFIX + "chipIcon", icon)
                }
            })
        }

        if (kind != null) ongoingPayloads[key] = m else ongoingPayloads.remove(key)
        var n = b.build()
        if (useLiveMedia) {
            MediaMirror.release(key)
            n = liveMedia(ctx, n, mediaObj!!, effectiveTitle.ifBlank { appName }, accentColor)
        } else {
            if (kind != null) n = live(ctx, n, m)
            n = player(ctx, n, key, m, large)
        }
        nm.notify(key, NOTIFICATION_ID, n)

        if (kind != null) {
            bridgeOngoingToWatch(ctx, key, m, appName, subTextJoined, accentColor, leftIconBitmap)
        } else {
            WearBridge.cancel(ctx, key)
        }
    }

    private fun bridgeOngoingToWatch(
        ctx: Context,
        key: String,
        m: JSONObject,
        appName: String,
        subText: String,
        accentColor: Int,
        iconBitmap: Bitmap?,
    ) {
        val media = m.optJSONObject("media")
        val isMedia = media != null
        val isPlaying = media?.optInt("state", PlaybackState.STATE_NONE) == PlaybackState.STATE_PLAYING
        val mediaTitle = media?.optString("title")?.takeIf { !media.isNull("title") && it.isNotBlank() }
        val mediaArtist = media?.optString("artist")?.takeIf { !media.isNull("artist") && it.isNotBlank() }
        val title = mediaTitle ?: m.optString("title").ifBlank { appName }
        val text = mediaArtist ?: m.optString("text")
        val critical = m.optString("critical").takeIf { m.has("critical") && !m.isNull("critical") && it.isNotBlank() }
        val chipText = critical ?: if (isMedia) title.take(24) else appName.ifBlank { title }.take(24)

        var progress = -1
        var progressMax = 0
        var indeterminate = false
        if (isMedia) {
            val dur = media!!.optLong("duration", 0L)
            val pos = media.optLong("position", 0L)
            if (dur > 0L) {
                progressMax = 100
                progress = ((pos.toFloat() / dur.toFloat()) * 100f).toInt().coerceIn(0, 100)
            }
        } else {
            m.optJSONObject("progress")?.let { p ->
                progressMax = p.optInt("max", 0)
                progress = p.optInt("value", -1)
                indeterminate = p.optBoolean("indeterminate", false)
            }
        }

        WearBridge.publish(
            context = ctx,
            key = key,
            title = title,
            text = text,
            subText = subText,
            appName = appName,
            chipText = chipText,
            accentColor = accentColor,
            progress = progress,
            progressMax = progressMax,
            indeterminate = indeterminate,
            isMedia = isMedia,
            isPlaying = isPlaying,
            iconBitmap = iconBitmap,
        )
    }

    fun republishOngoingToWatch(ctx: Context) {
        if (!NotifPrefs.wearCompanion(ctx)) {
            WearBridge.clearAll(ctx)
        }
        ongoingPayloads.values.toList().forEach { payload ->
            post(ctx, payload, silent = true)
        }
    }

    fun dismissFromWatch(ctx: Context, key: String) {
        if (key.isEmpty()) return
        val keep = ongoingPayloads[key]?.optBoolean("keep", false) == true
        cancel(ctx, key)
        if (keep) {
            dismissedLocally(key)
        } else {
            NotifHub.sendBack(ctx, key, JSONObject().put("t", "dismiss"))
        }
    }

    private fun player(ctx: Context, n: Notification, key: String, m: JSONObject, art: Bitmap?): Notification {
        val media = m.optJSONObject("media")
        if (media == null) {
            MediaMirror.release(key)
            return n
        }
        return runCatching {
            val device = m.optString("name").ifBlank { "Other device" }
            val token = MediaMirror.publish(ctx, key, media, m.optString("title"), m.optString("text"), art, device)
            Notification.Builder.recoverBuilder(ctx, n)
                .setStyle(Notification.MediaStyle().setMediaSession(token))
                .setShowWhen(false)
                .build()
        }.getOrDefault(n)
    }

    private fun liveMedia(
        ctx: Context,
        n: Notification,
        media: JSONObject,
        chipText: String,
        accentColor: Int,
    ): Notification = runCatching {
        val b = Notification.Builder.recoverBuilder(ctx, n)
            .setRequestPromotedOngoing(true)
            .setShortCriticalText(chipText.take(24))
        val dur = media.optLong("duration", 0L)
        val pos = media.optLong("position", 0L)
        if (dur > 0L) {
            val pct = ((pos.toFloat() / dur.toFloat()) * 100f).toInt().coerceIn(0, 100)
            val style = Notification.ProgressStyle()
                .setStyledByProgress(true)
                .setProgressSegments(listOf(Notification.ProgressStyle.Segment(100).setColor(accentColor)))
                .setProgress(pct)
            b.setStyle(style)
        }
        b.build()
    }.getOrDefault(n)

    private fun addMediaActions(ctx: Context, b: NotificationCompat.Builder, key: String, media: JSONObject) {
        val isPlaying = media.optInt("state", PlaybackState.STATE_NONE) == PlaybackState.STATE_PLAYING
        val transparent = IconCompat.createWithBitmap(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        fun mediaPi(cmd: String, slot: Int): PendingIntent = PendingIntent.getBroadcast(
            ctx,
            "$key#media#$slot".hashCode(),
            Intent(ctx, MediaActionReceiver::class.java)
                .putExtra(EXTRA_REMOTE_KEY, key)
                .putExtra(EXTRA_MEDIA_CMD, cmd),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        b.addAction(NotificationCompat.Action.Builder(transparent, "\u23EE\uFE0E", mediaPi("prev", 1)).build())
        val toggleCmd = if (isPlaying) "pause" else "play"
        val toggleLabel = if (isPlaying) "\u2016\uFE0E" else "\u25B6\uFE0E"
        b.addAction(NotificationCompat.Action.Builder(transparent, toggleLabel, mediaPi(toggleCmd, 2)).build())
        b.addAction(NotificationCompat.Action.Builder(transparent, "\u23ED\uFE0E", mediaPi("next", 3)).build())
    }

    private fun live(ctx: Context, n: Notification, m: JSONObject): Notification {
        val pstyle = m.optJSONObject("pstyle")
        val isLive = m.optBoolean("live")
        if (pstyle == null && !isLive) return n
        return runCatching {
            val b = Notification.Builder.recoverBuilder(ctx, n)
            pstyle?.let { b.setStyle(progressStyle(it)) }
            if (isLive) {
                b.setRequestPromotedOngoing(true)
                m.optString("critical").takeIf { !m.isNull("critical") && it.isNotBlank() }?.let { b.setShortCriticalText(it) }
            }
            b.build()
        }.getOrDefault(n)
    }

    private fun progressStyle(p: JSONObject): Notification.ProgressStyle {
        fun objects(name: String) = p.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
        val style = Notification.ProgressStyle()
            .setStyledByProgress(p.optBoolean("styled", true))
            .setProgressIndeterminate(p.optBoolean("indeterminate"))
            .setProgressSegments(objects("segments").map { Notification.ProgressStyle.Segment(it.optInt("len")).setColor(it.optInt("color")) })
            .setProgressPoints(objects("points").map { Notification.ProgressStyle.Point(it.optInt("pos")).setColor(it.optInt("color")) })
            .setProgress(p.optInt("progress"))
        decodeBitmap(p.optString("tracker").takeIf { !p.isNull("tracker") })?.let { style.setProgressTrackerIcon(Icon.createWithBitmap(it)) }
        return style
    }

    private fun appChannel(nm: NotificationManager, pkg: String, appName: String): String {
        val id = CHANNEL_PREFIX + pkg
        if (nm.getNotificationChannel(id) == null) {
            nm.createNotificationChannel(
                NotificationChannel(id, appName, NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Notifications from $appName on your other device"
                }
            )
        }
        return id
    }

    private fun ongoingChannel(nm: NotificationManager, kind: OngoingKind): String {
        val existing = nm.getNotificationChannel(kind.channelId)
        if (existing == null) {
            nm.createNotificationChannelGroup(NotificationChannelGroup(ONGOING_GROUP, "Persistent notifications"))
            nm.createNotificationChannel(
                NotificationChannel(kind.channelId, kind.title, kind.importance).apply {
                    description = "${kind.summary} on your other device"
                    group = ONGOING_GROUP
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        } else if (existing.lockscreenVisibility != Notification.VISIBILITY_PUBLIC) {
            existing.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            nm.createNotificationChannel(existing)
        }
        return kind.channelId
    }

    private fun addReplyActions(ctx: Context, b: NotificationCompat.Builder, key: String, m: JSONObject, reply: JSONObject) {
        val choices = reply.optJSONArray("choices")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        val label = reply.optString("label").takeIf { !reply.isNull("label") && it.isNotBlank() } ?: "Reply"
        val input = RemoteInput.Builder(Replies.KEY_TEXT)
            .setLabel(label)
            .apply { if (choices.isNotEmpty()) setChoices(choices.toTypedArray()) }
            .build()
        val replyIntent = PendingIntent.getBroadcast(
            ctx, key.hashCode(),
            Intent(ctx, ReplyReceiver::class.java).putExtra(Replies.EXTRA_KEY, key),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        b.addAction(
            NotificationCompat.Action.Builder(IconCompat.createWithResource(ctx, UiR.drawable.ic_send), "Reply", replyIntent)
                .addRemoteInput(input)
                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                .setAllowGeneratedReplies(true)
                .setShowsUserInterface(false)
                .build()
        )
        if (SmartReplies.offered(ctx)) {
            val suggestIntent = PendingIntent.getActivity(
                ctx, key.hashCode(), ReplyActivity.intent(ctx, m),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(
                NotificationCompat.Action.Builder(IconCompat.createWithResource(ctx, UiR.drawable.ic_sparkle), "Suggest", suggestIntent)
                    .setShowsUserInterface(true)
                    .build()
            )
        }
    }

    private fun addNowBarActions(ctx: Context, b: NotificationCompat.Builder, key: String, labels: JSONArray, kind: OngoingKind?) {
        var added = 0
        for (i in 0 until labels.length()) {
            if (added == MAX_ACTIONS) break
            val label = labels.optString(i).takeIf { it.isNotBlank() } ?: continue
            added++
            val press = PendingIntent.getBroadcast(
                ctx, "$key#$i".hashCode(),
                Intent(ctx, NowBarActionReceiver::class.java).putExtra(NowBar.EXTRA_KEY, key).putExtra(NowBar.EXTRA_INDEX, i),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(NotificationCompat.Action.Builder(IconCompat.createWithResource(ctx, kind?.icon ?: UiR.drawable.ic_stat_sync), label, press).build())
        }
    }

    fun showReply(ctx: Context, key: String, text: String, failed: Boolean = false) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val sbn = nm.activeNotifications.firstOrNull { it.tag == key && it.id == NOTIFICATION_ID } ?: return
        val history = sbn.notification.extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY).orEmpty()
            .filterNot { it.toString() == text }
        val line = if (failed) "Not sent: $text" else text
        val n = Notification.Builder.recoverBuilder(ctx, sbn.notification)
            .setRemoteInputHistory((listOf(line) + history).take(3).toTypedArray())
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(key, NOTIFICATION_ID, n)
    }

    fun cancel(ctx: Context, key: String) {
        if (key.isEmpty()) return
        ongoingPayloads.remove(key)
        shownContent.remove(key)
        dismissedContent.remove(key)
        MediaMirror.release(key)
        WearBridge.cancel(ctx, key)
        ctx.getSystemService(NotificationManager::class.java).cancel(key, NOTIFICATION_ID)
    }

    fun replaceAll(ctx: Context, origin: String, items: JSONArray) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val incoming = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
        val keep = incoming.map { it.optString("key") }.toSet()
        val prefix = localKey(origin, "")
        nm.activeNotifications
            .filter { isMirror(it) && it.tag !in keep && !isDetached(it) }
            .filter { it.tag?.startsWith(prefix) == true || it.tag?.contains('~') == false }
            .forEach { nm.cancel(it.tag, it.id) }
        ongoingPayloads.keys.removeIf { it.startsWith(prefix) && it !in keep }
        MediaMirror.releaseAllExcept(prefix, keep)
        WearBridge.cancelAllExcept(ctx, prefix, keep)
        incoming.forEach { post(ctx, it, silent = true) }
    }

    fun removeFrom(ctx: Context, origin: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val prefix = localKey(origin, "")
        nm.activeNotifications.filter { isMirror(it) && it.tag?.startsWith(prefix) == true }.forEach { cancel(ctx, it.tag) }
        ongoingPayloads.keys.removeIf { it.startsWith(prefix) }
        MediaMirror.releaseAllExcept(prefix, emptySet())
        WearBridge.cancelAllExcept(ctx, prefix, emptySet())
    }

    fun removeAll(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.activeNotifications.filter { isMirror(it) }.forEach { cancel(ctx, it.tag) }
        ongoingPayloads.clear()
        shownContent.clear()
        dismissedContent.clear()
        MediaMirror.releaseAllExcept("", emptySet())
        WearBridge.clearAll(ctx)
    }

    fun postTest(ctx: Context, from: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(TEST_CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(TEST_CHANNEL, "Test", NotificationManager.IMPORTANCE_HIGH))
        }
        val n = Notification.Builder(ctx, TEST_CHANNEL)
            .setSmallIcon(UiR.drawable.ic_stat_sync)
            .setContentTitle("Sync is working")
            .setContentText("Test notification from $from")
            .setAutoCancel(true)
            .build()
        nm.notify("test", NOTIFICATION_ID, n)
    }

    fun isMirror(sbn: StatusBarNotification): Boolean =
        sbn.notification.channelId?.startsWith(CHANNEL_PREFIX) == true

    fun keepsOnDismiss(sbn: StatusBarNotification): Boolean =
        sbn.notification.extras.getBoolean(EXTRA_KEEP) || isDetached(sbn)

    fun dismissedLocally(key: String) {
        shownContent[key]?.let { dismissedContent[key] = it }
    }

    private fun isDetached(sbn: StatusBarNotification): Boolean = sbn.notification.extras.getBoolean(EXTRA_DETACHED)

    fun detach(ctx: Context, key: String) {
        if (ongoingPayloads.containsKey(key)) return cancel(ctx, key)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val sbn = nm.activeNotifications.firstOrNull { it.tag == key && it.id == NOTIFICATION_ID } ?: return
        val n = Notification.Builder.recoverBuilder(ctx, sbn.notification)
            .addExtras(Bundle().apply { putBoolean(EXTRA_DETACHED, true) })
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(key, NOTIFICATION_ID, n)
    }

    const val EXTRA_REMOTE_KEY = "com.deangelis.bes.plugin.notifications.REMOTE_KEY"
    const val EXTRA_MEDIA_CMD = "com.deangelis.bes.plugin.notifications.MEDIA_CMD"
    private const val EXTRA_KEEP = "com.deangelis.bes.plugin.notifications.KEEP_ON_DISMISS"
    private const val EXTRA_DETACHED = "com.deangelis.bes.plugin.notifications.DETACHED"
}

class MediaActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val key = intent.getStringExtra(Mirror.EXTRA_REMOTE_KEY) ?: return
        val cmd = intent.getStringExtra(Mirror.EXTRA_MEDIA_CMD) ?: return
        NotifHub.sendBack(ctx.applicationContext, key, JSONObject().put("t", "media").put("cmd", cmd).put("pos", 0L))
    }
}
