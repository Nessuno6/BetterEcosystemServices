package com.deangelis.notificationsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Base64
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.drawable.toBitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/** Turns local notifications into JSON, and JSON from the peer back into local "mirror" notifications. */
object Mirror {
    const val CHANNEL_PREFIX = "mirror:"
    private const val TEST_CHANNEL = "test"
    private const val NOTIFICATION_ID = 1
    private const val MAX_CHOICES = 5

    /** Android shows at most three buttons under a notification. */
    private const val MAX_ACTIONS = 3
    private const val ONGOING_GROUP = "mirror-ongoing"

    /** Last payload of each persistent mirror (they're never "kept" once the original stops). */
    private val ongoingPayloads = ConcurrentHashMap<String, JSONObject>()

    /** What each mirror currently says, and what it said when the user dismissed a "keep" mirror here. */
    private val shownContent = ConcurrentHashMap<String, Int>()
    private val dismissedContent = ConcurrentHashMap<String, Int>()

    private fun contentOf(m: JSONObject) = listOf("title", "text", "big", "sub").map { m.optString(it) }.hashCode()

    /**
     * Mirrors are tagged "originDeviceId~originalKey": several devices may post notifications with
     * the same key, and commands (dismiss, reply, media) go back to the device the original is on.
     */
    fun localKey(origin: String, key: String) = "$origin~$key"

    /** (origin device id, its notification key), or null for something that isn't a mirror key. */
    fun splitKey(localKey: String): Pair<String, String>? {
        val i = localKey.indexOf('~')
        if (i <= 0) return null
        return localKey.substring(0, i) to localKey.substring(i + 1)
    }

    // ------------------------------------------------------------- encoding

    fun encode(ctx: Context, sbn: StatusBarNotification, smartReplies: List<CharSequence> = emptyList()): JSONObject? {
        val n = sbn.notification
        val e = n.extras
        // Samsung's Now Bar items (Clock timers…) keep what they show in private extras, not in the usual fields.
        val bar = NowBar.read(ctx, sbn)
        val paused = bar?.clock?.takeIf { !it.running }
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: e.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
            ?: bar?.title
        val text = e.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            .let { if (it.isNullOrBlank()) bar?.text ?: it else it }
            // A paused one says so itself ("BEStest / Paused"); what's left is the part a clock would have shown.
            .let { t -> if (paused?.shown == null) t else listOfNotNull(t?.takeIf(String::isNotBlank), paused.shown).joinToString(" · ") }
        if (title.isNullOrBlank() && text.isNullOrBlank()) return null

        val pkg = sbn.packageName
        val ongoing = sbn.isOngoing || !sbn.isClearable
        val kind = if (ongoing) OngoingKind.of(ctx, sbn) else null
        val isPlayer = kind == OngoingKind.Media || kind == OngoingKind.Video
        return JSONObject()
            .put("t", "post")
            .put("key", sbn.key)
            .put("pkg", pkg)
            .put("app", appLabel(ctx, pkg))
            .put("title", title ?: "")
            .put("text", text ?: "")
            .put("big", expandedText(n) ?: JSONObject.NULL)
            .put("sub", e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: JSONObject.NULL)
            // A Now Bar clock's own time: the end of a timer, the start of a stopwatch (the notification's is just its last post).
            .put("when", bar?.clock?.takeIf { it.running }?.at ?: if (n.`when` != 0L) n.`when` else sbn.postTime)
            .put("color", n.color)
            .put("alertOnce", n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
            .put("small", n.smallIcon?.let { iconToBase64(ctx, it, 48) } ?: JSONObject.NULL)
            .put("large", (n.getLargeIcon()?.let { iconToBase64(ctx, it, 128) }
                ?: appIconBase64(ctx, pkg)) ?: JSONObject.NULL)
            .put("ongoing", ongoing)
            .put("keep", pkg in SyncPrefs.keepOnDismiss(ctx))
            .put("kind", kind?.name ?: JSONObject.NULL)
            .put("media", (if (isPlayer) MediaMirror.encode(ctx, n) else null) ?: JSONObject.NULL)
            .put("progress", progress(e) ?: bar?.progress?.let { (value, max) ->
                JSONObject().put("max", max).put("value", value).put("indeterminate", false)
            } ?: JSONObject.NULL)
            // Android 16 Live Update: the system promoted it (status bar chip, top of the shade, lock screen).
            // A Samsung Now Bar item is the same idea in One UI's own words.
            .put("live", n.flags and Notification.FLAG_PROMOTED_ONGOING != 0 || bar != null)
            .put("critical", n.shortCriticalText ?: bar?.chip?.takeIf { bar.clock == null } ?: JSONObject.NULL)
            .put("pstyle", progressStyle(ctx, n) ?: JSONObject.NULL)
            .put("chrono", if (e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) {
                JSONObject().put("down", e.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
            } else bar?.clock?.takeIf { it.running }?.let { JSONObject().put("down", it.down) } ?: JSONObject.NULL)
            // The chip shows the app's own icon; the large icon (often a photo or cover) is for the shade. When the
            // app has none, the large icon sent above already is the app's icon.
            .put("nowbar", bar?.json?.also { if (n.getLargeIcon() != null) it.put("icon", appIconBase64(ctx, pkg) ?: JSONObject.NULL) }
                ?: JSONObject.NULL)
            .put("reply", replyInfo(n, smartReplies) ?: JSONObject.NULL)
            .put("conv", conversation(n) ?: JSONObject.NULL)
    }

    /** Progress bar state (downloads, installs…), if the notification shows one. */
    private fun progress(e: Bundle): JSONObject? {
        // Media players often flag an "indeterminate" bar they never show; MediaStyle has no bar.
        if ("Media" in e.getString(Notification.EXTRA_TEMPLATE).orEmpty()) return null
        val max = e.getInt(Notification.EXTRA_PROGRESS_MAX)
        val indeterminate = e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
        if (max <= 0 && !indeterminate) return null
        return JSONObject().put("max", max).put("value", e.getInt(Notification.EXTRA_PROGRESS)).put("indeterminate", indeterminate)
    }

    /** Android 16 ProgressStyle (navigation, rides, deliveries): segments, points and the tracker icon. */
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

    /** The action a messaging app offers for inline replies (free-form RemoteInput), preferring one marked as "reply". */
    fun replyAction(n: Notification): Notification.Action? {
        val candidates = n.actions?.filter { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }.orEmpty()
        return candidates.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
            ?: candidates.firstOrNull()
    }

    /** Label plus canned replies: the app's own choices, then the system's smart replies. */
    private fun replyInfo(n: Notification, smartReplies: List<CharSequence>): JSONObject? {
        val action = replyAction(n) ?: return null
        val choices = (action.remoteInputs.flatMap { it.choices?.toList().orEmpty() } + smartReplies)
            .map { it.toString().trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_CHOICES)
        return JSONObject()
            .put("label", action.remoteInputs.firstOrNull { it.allowFreeFormInput }?.label?.toString() ?: JSONObject.NULL)
            .put("choices", JSONArray(choices))
    }

    /** Structured chat history (who said what) so the peer can generate replies; null "who" = the user. */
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

    /** Best effort at the full text: chat history, inbox lines, or big text. */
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

    /** Encoded app icons: they rarely change, and re-encoding one to PNG for every post is wasted work. */
    private val appIcons = ConcurrentHashMap<String, String>()

    private fun appIconBase64(ctx: Context, pkg: String): String? =
        appIcons[pkg] ?: appIcon(ctx, pkg)?.let { drawableToBase64(it, 128) }?.also { appIcons[pkg] = it }

    private fun iconToBase64(ctx: Context, icon: Icon, size: Int): String? =
        runCatching { icon.loadDrawable(ctx)?.let { drawableToBase64(it, size) } }.getOrNull()

    private fun drawableToBase64(d: Drawable, size: Int): String {
        val bmp = d.toBitmap(size, size, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun decodeBitmap(b64: String?): Bitmap? = b64?.takeIf { it.isNotEmpty() }?.let {
        runCatching { Base64.decode(it, Base64.DEFAULT).let { b -> BitmapFactory.decodeByteArray(b, 0, b.size) } }.getOrNull()
    }

    // -------------------------------------------------------------- posting

    fun post(ctx: Context, m: JSONObject, silent: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        val key = m.optString("key").ifEmpty { return }
        val pkg = m.optString("pkg")
        val appName = m.optString("app", pkg)

        // Dismissed here while the original stays over there: only come back once there's something new.
        val content = contentOf(m)
        if (dismissedContent[key] == content) return
        dismissedContent.remove(key)
        shownContent[key] = content

        // Persistent ones keep their category (media, calls, navigation…) and get that category's channel.
        val kind = if (m.optBoolean("ongoing")) OngoingKind.parse(m.optString("kind").takeIf { !m.isNull("kind") }) else null
        val channelId = if (kind != null) ongoingChannel(nm, kind) else appChannel(nm, pkg, appName)

        val text = m.optString("text")
        val big = m.optString("big").takeIf { m.has("big") && !m.isNull("big") } ?: text
        val small = decodeBitmap(m.optString("small").takeIf { !m.isNull("small") })
        val large = decodeBitmap(m.optString("large").takeIf { !m.isNull("large") })

        // Tapping opens the same app on this device if it's installed, otherwise our app.
        val launch = ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?: Intent(ctx, MainActivity::class.java)
        val contentIntent = PendingIntent.getActivity(
            ctx, key.hashCode(), launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val b = NotificationCompat.Builder(ctx, channelId)
            .setSmallIcon(
                kind?.let { IconCompat.createWithResource(ctx, it.icon) }
                    ?: small?.let { IconCompat.createWithBitmap(it) }
                    ?: IconCompat.createWithResource(ctx, R.drawable.ic_stat_sync)
            )
            .setContentTitle(m.optString("title"))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(big))
            // "WhatsApp · Galaxy Tab S11 · Work": which app, which device, then the app's own sub text.
            .setSubText(
                listOfNotNull(
                    appName,
                    m.optString("name").takeIf { it.isNotBlank() },
                    m.optString("sub").takeIf { !m.isNull("sub") && it.isNotBlank() },
                ).joinToString(" · ")
            )
            .setWhen(m.optLong("when", System.currentTimeMillis()))
            .setShowWhen(true)
            .setAutoCancel(kind == null)
            .setOngoing(kind != null)
            // Persistent ones (media, progress…) update constantly; only the first post should make a sound.
            .setOnlyAlertOnce(m.optBoolean("alertOnce") || kind != null)
            .setContentIntent(contentIntent)
            .addExtras(Bundle().apply {
                putString(EXTRA_REMOTE_KEY, key)
                putBoolean(EXTRA_KEEP, m.optBoolean("keep"))
            })
        large?.let { b.setLargeIcon(it) }
        m.optInt("color").takeIf { it != 0 }?.let { b.setColor(it) }
        if (silent) b.setSilent(true)
        kind?.let { b.setCategory(it.category) }
        if (!m.has("pstyle") || m.isNull("pstyle")) m.optJSONObject("progress")?.let {
            b.setProgress(it.optInt("max"), it.optInt("value"), it.optBoolean("indeterminate"))
        }
        m.optJSONObject("chrono")?.let { b.setUsesChronometer(true).setChronometerCountDown(it.optBoolean("down")) }
        m.optJSONObject("reply")?.let { addReplyActions(ctx, b, key, m, it) }
        m.optJSONObject("nowbar")?.let { bar ->
            bar.optJSONArray("acts")?.let { addNowBarActions(ctx, b, key, it, kind) }
            // Samsung's own description of a Now Bar item. One UI shows it in its status bar chip with the original
            // app's icon, where the plain Live Update has this app's (and a glyph of ours) on a solid pill.
            val chipIcon = decodeBitmap(bar.optString("icon").takeIf { !bar.isNull("icon") }) ?: large
            b.addExtras(Bundle().apply {
                putInt(NowBar.PREFIX + "style", 1)
                // The values Clock uses to have its buttons shown on the card.
                if ((0 until (bar.optJSONArray("acts")?.length() ?: 0)).any { bar.optJSONArray("acts")!!.optString(it).isNotBlank() }) {
                    putInt(NowBar.PREFIX + "actionType", 1)
                    putInt(NowBar.PREFIX + "actionPrimarySet", 1)
                }
                // The card One UI draws for this doesn't show the notification's own chronometer: it wants a view of ours.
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
                chipIcon?.let { putParcelable(NowBar.PREFIX + "chipIcon", Icon.createWithBitmap(it)) }
            })
        }

        if (kind != null) ongoingPayloads[key] = m else ongoingPayloads.remove(key)
        var n = b.build()
        if (kind != null) n = live(ctx, n, m)
        n = player(ctx, n, key, m, large)
        nm.notify(key, NOTIFICATION_ID, n)
    }

    /** Media/video players get a real MediaStyle player here, backed by a session that controls the original. */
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

    /**
     * If the original is a Live Update over there, ask for the same here, with its status-bar chip
     * text and ProgressStyle. The system decides: it needs our "Live notifications" permission and
     * a promotable notification (ongoing, has a title, not colorized, BigText/Progress style).
     */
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
        if (nm.getNotificationChannel(kind.channelId) == null) {
            nm.createNotificationChannelGroup(NotificationChannelGroup(ONGOING_GROUP, "Persistent notifications"))
            nm.createNotificationChannel(
                NotificationChannel(kind.channelId, kind.title, kind.importance).apply {
                    description = "${kind.summary} on your other device"
                    group = ONGOING_GROUP
                    setShowBadge(false)
                }
            )
        }
        return kind.channelId
    }

    /**
     * Inline "Reply" (with the app's/system's canned answers as chips) and, where the on-device
     * Prompt API is usable, "Suggest" which opens [ReplyActivity] to generate replies with Gemini Nano.
     */
    private fun addReplyActions(ctx: Context, b: NotificationCompat.Builder, key: String, m: JSONObject, reply: JSONObject) {
        val choices = reply.optJSONArray("choices")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        val label = reply.optString("label").takeIf { !reply.isNull("label") && it.isNotBlank() } ?: "Reply"
        val input = RemoteInput.Builder(Replies.KEY_TEXT)
            .setLabel(label)
            .apply { if (choices.isNotEmpty()) setChoices(choices.toTypedArray()) }
            .build()
        // Must be mutable so the system can attach what the user typed; the intent is explicit, so that's safe.
        val replyIntent = PendingIntent.getBroadcast(
            ctx, key.hashCode(),
            Intent(ctx, ReplyReceiver::class.java).putExtra(Replies.EXTRA_KEY, key),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        b.addAction(
            NotificationCompat.Action.Builder(IconCompat.createWithResource(ctx, R.drawable.ic_send), "Reply", replyIntent)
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
                NotificationCompat.Action.Builder(IconCompat.createWithResource(ctx, R.drawable.ic_sparkle), "Suggest", suggestIntent)
                    .setShowsUserInterface(true)
                    .build()
            )
        }
    }

    /** A Now Bar item's buttons (Pause, Cancel…), each pressing the same one on the original (see [NowBar.press]). */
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
            b.addAction(NotificationCompat.Action.Builder(IconCompat.createWithResource(ctx, kind?.icon ?: R.drawable.ic_stat_sync), label, press).build())
        }
    }

    /**
     * Shows the reply under the mirror (and stops the "sending" spinner the system shows after an
     * inline reply). [failed] marks one the peer couldn't deliver.
     */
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
        ctx.getSystemService(NotificationManager::class.java).cancel(key, NOTIFICATION_ID)
    }

    /** Make our mirrors of device [origin] match exactly the set of notifications it currently shows. */
    fun replaceAll(ctx: Context, origin: String, items: JSONArray) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val incoming = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
        val keep = incoming.map { it.optString("key") }.toSet()
        val prefix = localKey(origin, "")
        nm.activeNotifications
            .filter { isMirror(it) && it.tag !in keep && !isDetached(it) }
            // Its own mirrors, plus untagged ones left over from 1.4 (single device, plain keys).
            .filter { it.tag?.startsWith(prefix) == true || it.tag?.contains('~') == false }
            .forEach { nm.cancel(it.tag, it.id) }
        ongoingPayloads.keys.removeIf { it.startsWith(prefix) && it !in keep }
        MediaMirror.releaseAllExcept(prefix, keep)
        incoming.forEach { post(ctx, it, silent = true) }
    }

    /** Clears every mirror from device [origin] (turned off or forgotten). */
    fun removeFrom(ctx: Context, origin: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val prefix = localKey(origin, "")
        nm.activeNotifications.filter { isMirror(it) && it.tag?.startsWith(prefix) == true }.forEach { cancel(ctx, it.tag) }
        ongoingPayloads.keys.removeIf { it.startsWith(prefix) }
        MediaMirror.releaseAllExcept(prefix, emptySet())
    }

    fun postTest(ctx: Context, from: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(TEST_CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(TEST_CHANNEL, "Test", NotificationManager.IMPORTANCE_HIGH))
        }
        val n = Notification.Builder(ctx, TEST_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle("Sync is working")
            .setContentText("Test notification from $from")
            .setAutoCancel(true)
            .build()
        nm.notify("test", NOTIFICATION_ID, n)
    }

    fun isMirror(sbn: StatusBarNotification): Boolean =
        sbn.notification.channelId?.startsWith(CHANNEL_PREFIX) == true

    /** The app asked for dismissals not to cross over: this mirror lives its own life. */
    fun keepsOnDismiss(sbn: StatusBarNotification): Boolean =
        sbn.notification.extras.getBoolean(EXTRA_KEEP) || isDetached(sbn)

    /** The user dismissed a "keep" mirror here: don't let syncs of the unchanged original bring it back. */
    fun dismissedLocally(key: String) {
        shownContent[key]?.let { dismissedContent[key] = it }
    }

    private fun isDetached(sbn: StatusBarNotification): Boolean = sbn.notification.extras.getBoolean(EXTRA_DETACHED)

    /**
     * The original was dismissed over there but this app keeps mirrors: leave ours, and mark it so
     * later full syncs (which only list what's still showing there) don't remove it.
     */
    fun detach(ctx: Context, key: String) {
        // Persistent ones mirror something that's running; once it's gone there's nothing to keep.
        if (ongoingPayloads.containsKey(key)) return cancel(ctx, key)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val sbn = nm.activeNotifications.firstOrNull { it.tag == key && it.id == NOTIFICATION_ID } ?: return
        val n = Notification.Builder.recoverBuilder(ctx, sbn.notification)
            .addExtras(Bundle().apply { putBoolean(EXTRA_DETACHED, true) })
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(key, NOTIFICATION_ID, n)
    }

    const val EXTRA_REMOTE_KEY = "com.deangelis.notificationsync.REMOTE_KEY"
    private const val EXTRA_KEEP = "com.deangelis.notificationsync.KEEP_ON_DISMISS"
    private const val EXTRA_DETACHED = "com.deangelis.notificationsync.DETACHED"
}
