package com.deangelis.bes.plugin.calendar

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.ui.R as UiR
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Smart Calendar Sync bridge between BES for Windows and Android's CalendarContract.
 */
object PhoneCalendar {
    private const val TAG = "PhoneCalendar"
    private const val CHANNEL = "calendar"
    private const val NOTICE_ID = 7101

    val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

    private val worker = Executors.newSingleThreadExecutor()

    fun granted(ctx: Context) = PERMISSIONS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun onMessage(ctx: Context, senderId: String, name: String, msg: JSONObject) = worker.execute {
        val t = msg.optString("t")
        val reply = JSONObject()
            .put("t", if (t == "calList") "calLists" else "calDone")
            .put("req", msg.optString("req"))
        try {
            if (!granted(ctx)) {
                askForAccess(ctx, name)
                reply.put("ok", false).put("why", "permission")
            } else when (t) {
                "calList" -> reply.put("ok", true).put("items", list(ctx.contentResolver))
                "calPut" -> put(ctx.contentResolver, msg)
                    ?.let { reply.put("ok", true).put("eventId", it) }
                    ?: reply.put("ok", false).put("why", "calendar")
                "calDel" -> {
                    delete(ctx.contentResolver, msg.optLong("eventId"))
                    reply.put("ok", true)
                }
                "calCheck" -> {
                    val ids = msg.optJSONArray("eventIds") ?: JSONArray()
                    val asked = (0 until ids.length()).map { ids.optLong(it) }.filter { it > 0 }
                    reply.put("ok", true).put("missing", JSONArray(missing(ctx.contentResolver, asked)))
                }
                "calEvents" -> reply.put("ok", true).put("items", events(ctx.contentResolver, msg.optLong("since"), msg.optLong("until")))
            }
        } catch (e: Exception) {
            Log.w(TAG, "$t failed", e)
            reply.put("ok", false).put("why", e.message ?: e.javaClass.simpleName)
        }
        BesCoreClient.sendTo(ctx, senderId, reply)
    }

    private fun list(cr: ContentResolver): JSONArray {
        val out = JSONArray()
        cr.query(
            Calendars.CONTENT_URI,
            arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE, Calendars.IS_PRIMARY),
            "${Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND ${Calendars.VISIBLE} = 1",
            arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                out.put(JSONObject()
                    .put("id", c.getLong(0))
                    .put("name", c.getString(1)?.takeIf { it.isNotBlank() } ?: "Calendar")
                    .put("account", accountLabel(c.getString(2), c.getString(3)))
                    .put("primary", !c.isNull(4) && c.getInt(4) == 1))
            }
        }
        return out
    }

    internal fun accountLabel(name: String?, type: String?): String = when {
        type == "com.osp.app.signin" -> "Samsung account"
        type == "com.google" -> "Google · ${name.orEmpty()}"
        type.equals("local", ignoreCase = true) -> "This phone only"
        else -> name.orEmpty()
    }

    private fun put(cr: ContentResolver, m: JSONObject): Long? {
        val calendar = m.optLong("calendar")
        if (!calendarExists(cr, calendar)) return null
        val uid = m.optString("uid")
        val allDay = m.optBoolean("allDay")
        val values = ContentValues().apply {
            put(Events.TITLE, m.optString("title"))
            put(Events.DTSTART, m.optLong("start"))
            put(Events.DTEND, m.optLong("end"))
            put(Events.ALL_DAY, if (allDay) 1 else 0)
            put(Events.EVENT_TIMEZONE, if (allDay) "UTC" else m.optString("tz").ifEmpty { TimeZone.getDefault().id })
            put(Events.EVENT_LOCATION, if (m.isNull("location")) null else m.optString("location"))
            put(Events.DESCRIPTION, m.optString("description"))
            put(Events.STATUS, Events.STATUS_CONFIRMED)
            if (uid.isNotEmpty()) put(Events.UID_2445, uid)
        }
        val existing = m.optLong("eventId").takeIf { it > 0 && eventExists(cr, it) }
            ?: uid.takeIf { it.isNotEmpty() }?.let { findByUid(cr, calendar, it) }
        if (existing != null) {
            cr.update(ContentUris.withAppendedId(Events.CONTENT_URI, existing), values, null, null)
            return existing
        }
        values.put(Events.CALENDAR_ID, calendar)
        return cr.insert(Events.CONTENT_URI, values)?.let { ContentUris.parseId(it) }
    }

    private fun delete(cr: ContentResolver, id: Long) {
        if (id > 0) cr.delete(ContentUris.withAppendedId(Events.CONTENT_URI, id), null, null)
    }

    private fun missing(cr: ContentResolver, ids: List<Long>): List<Long> {
        if (ids.isEmpty()) return emptyList()
        val present = HashSet<Long>()
        ids.distinct().chunked(200).forEach { chunk ->
            cr.query(
                Events.CONTENT_URI, arrayOf(Events._ID),
                "${Events._ID} IN (${chunk.joinToString(",") { "?" }}) AND ${Events.DELETED} = 0",
                chunk.map { it.toString() }.toTypedArray(), null,
            )?.use { while (it.moveToNext()) present += it.getLong(0) }
        }
        return ids.distinct().filter { it !in present }
    }

    private const val MAX_EVENTS = 300

    private fun events(cr: ContentResolver, from: Long, to: Long): JSONArray {
        val out = JSONArray()
        if (to <= from) return out
        val uri = Instances.CONTENT_URI.buildUpon()
            .let { ContentUris.appendId(it, from); ContentUris.appendId(it, to); it }
            .build()
        cr.query(
            uri,
            arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.EVENT_LOCATION, Instances.CALENDAR_DISPLAY_NAME),
            "${Instances.VISIBLE} = 1 AND ${Instances.SELF_ATTENDEE_STATUS} <> ? AND " +
                "(${Instances.STATUS} IS NULL OR ${Instances.STATUS} <> ?)",
            arrayOf(Attendees.ATTENDEE_STATUS_DECLINED.toString(), Events.STATUS_CANCELED.toString()),
            "${Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext() && out.length() < MAX_EVENTS) {
                val title = c.getString(0)?.trim().orEmpty()
                if (title.isEmpty()) continue
                out.put(JSONObject()
                    .put("title", title)
                    .put("start", c.getLong(1))
                    .put("end", c.getLong(2))
                    .put("allDay", !c.isNull(3) && c.getInt(3) == 1)
                    .put("location", c.getString(4)?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                    .put("calendar", c.getString(5).orEmpty()))
            }
        }
        return out
    }

    private fun calendarExists(cr: ContentResolver, id: Long) =
        cr.query(ContentUris.withAppendedId(Calendars.CONTENT_URI, id), arrayOf(Calendars._ID), null, null, null)
            ?.use { it.moveToFirst() } == true

    private fun eventExists(cr: ContentResolver, id: Long) =
        cr.query(ContentUris.withAppendedId(Events.CONTENT_URI, id), arrayOf(Events._ID), "${Events.DELETED} = 0", null, null)
            ?.use { it.moveToFirst() } == true

    private fun findByUid(cr: ContentResolver, calendar: Long, uid: String): Long? =
        cr.query(
            Events.CONTENT_URI, arrayOf(Events._ID),
            "${Events.CALENDAR_ID} = ? AND ${Events.UID_2445} = ? AND ${Events.DELETED} = 0",
            arrayOf(calendar.toString(), uid), null,
        )?.use { if (it.moveToFirst()) it.getLong(0) else null }

    private fun askForAccess(ctx: Context, name: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Calendar", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "When Smart Calendar Sync on your PC needs access to your calendar"
                }
            )
        }
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, CalendarPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(NOTICE_ID, NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(IconCompat.createWithResource(ctx, UiR.drawable.ic_calendar))
            .setContentTitle("Allow calendar access")
            .setContentText("$name wants to add events to your calendar")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Smart Calendar Sync on $name adds the plans you confirm there to a calendar on this phone, " +
                    "such as Samsung Calendar. Tap to allow it."))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build())
    }

    fun cancelNotice(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(NOTICE_ID)

    private const val SUMMARY_CHANNEL = "summary"
    private const val SUMMARY_ID = 7102
    private const val RUN_ID = 7103

    fun requestRun(ctx: Context, onResult: (Boolean) -> Unit) =
        onResult(BesCoreClient.sendToPcs(ctx, JSONObject().put("t", "calRunReq")))

    fun requestDigest(ctx: Context, onResult: (Boolean) -> Unit) =
        onResult(BesCoreClient.sendToPcs(ctx, JSONObject().put("t", "calDigestReq")))

    data class Proposal(
        val id: Long,
        val action: String,
        val title: String,
        val whenText: String,
        val was: String?,
        val location: String?,
        val description: String,
        val source: String,
        val snippet: String,
        val error: String?,
    )

    data class Review(
        val items: List<Proposal> = emptyList(),
        val loading: Boolean = false,
        val busy: Set<Long> = emptySet(),
        val target: String? = null,
        val error: String? = null,
        val pc: String? = null,
    )

    private val _review = MutableStateFlow(Review())
    val review: StateFlow<Review> = _review

    private const val ANSWER_TIMEOUT_MS = 15_000L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var asked = 0L

    private fun giveUpLater(ask: Long) = main.postDelayed({
        val r = _review.value
        if (asked == ask && (r.loading || r.busy.isNotEmpty())) {
            _review.value = r.copy(loading = false, busy = emptySet(), error = "Your PC didn't answer. Check it's on and up to date.")
        }
    }, ANSWER_TIMEOUT_MS)

    fun requestReview(ctx: Context) {
        val ask = ++asked
        _review.value = _review.value.copy(loading = true, error = null)
        val sent = BesCoreClient.sendToPcs(ctx, JSONObject().put("t", "calReviewReq"))
        if (!sent) _review.value = _review.value.copy(loading = false, error = "No PC connected")
        giveUpLater(ask)
    }

    fun decide(ctx: Context, id: Long, ok: Boolean) {
        val ask = ++asked
        _review.value = _review.value.copy(busy = _review.value.busy + id, error = null)
        val sent = BesCoreClient.sendToPcs(ctx, JSONObject().put("t", "calDecide").put("id", id).put("ok", ok))
        if (!sent) _review.value = _review.value.copy(busy = _review.value.busy - id, error = "No PC connected")
        giveUpLater(ask)
    }

    private fun onReview(name: String, msg: JSONObject) {
        asked++
        _review.value = parseReview(name, msg)
    }

    internal fun parseReview(name: String, msg: JSONObject): Review {
        val a = msg.optJSONArray("items") ?: JSONArray()
        fun JSONObject.str(k: String) = optString(k).takeIf { !isNull(k) && it.isNotBlank() }
        return Review(
            items = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { p ->
                Proposal(
                    id = p.optLong("id"),
                    action = p.optString("action"),
                    title = p.optString("title"),
                    whenText = p.optString("when"),
                    was = p.str("was"),
                    location = p.str("location"),
                    description = p.optString("description"),
                    source = p.optString("source"),
                    snippet = p.optString("snippet"),
                    error = p.str("error"),
                )
            },
            target = msg.str("target"),
            error = msg.str("error"),
            pc = name,
        )
    }

    fun onPcMessage(ctx: Context, name: String, msg: JSONObject) {
        if (msg.optString("t") == "calReview") return onReview(name, msg)
        if (msg.optString("t") == "calDigest") Summaries.add(ctx, name, msg)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        if (nm.getNotificationChannel(SUMMARY_CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(SUMMARY_CHANNEL, "Daily summary", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "The day's summary and calendar updates from Smart Calendar Sync on your PC"
                }
            )
        }
        val route = when {
            msg.optString("t") == "calDigest" -> "summaries"
            msg.optInt("toReview") > 0 -> "review"
            else -> null
        }
        val reqCode = when (route) {
            "summaries" -> 3
            "review" -> 4
            else -> 5
        }
        val open = PendingIntent.getActivity(
            ctx, reqCode, Intent(ctx, CalendarPluginActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .apply { if (route != null) putExtra(BesPluginContract.EXTRA_ROUTE, route) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(ctx, SUMMARY_CHANNEL)
            .setSmallIcon(IconCompat.createWithResource(ctx, UiR.drawable.ic_calendar))
            .setSubText(name)
            .setAutoCancel(true)
            .setContentIntent(open)
        if (msg.optString("t") == "calDigest") {
            val lines = msg.optJSONArray("lines")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val headline = msg.optString("headline")
            val note = msg.optString("note").takeIf { !msg.isNull("note") && it.isNotBlank() }
            val body = (listOf(headline) + lines.map { "• $it" } + listOfNotNull(note)).joinToString("\n")
            nm.notify(SUMMARY_ID, b
                .setContentTitle(msg.optString("title").ifEmpty { "Your day" })
                .setContentText(headline)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .build())
        } else {
            val error = msg.optString("error").takeIf { !msg.isNull("error") && it.isNotBlank() }
            val toReview = msg.optInt("toReview")
            val result = msg.optString("result").takeIf { !msg.isNull("result") && it.isNotBlank() } ?: "Done"
            val added = msg.optJSONArray("added")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val text = error ?: if (toReview > 0) "$result · $toReview to review" else result
            val big = (listOf(text) + added.map { "• $it" }).joinToString("\n")
            nm.notify(RUN_ID, b
                .setContentTitle(when {
                    error != null -> "Calendar update had a problem"
                    added.isNotEmpty() -> "Added to your calendar"
                    else -> "Calendar updated"
                })
                .setContentText(if (added.size == 1) added[0] else text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(big))
                .build())
        }
    }

    fun sendTest(ctx: Context, chat: String, group: Boolean, text: String, readNow: Boolean, onResult: (Boolean) -> Unit) =
        onResult(
            BesCoreClient.send(
                ctx,
                JSONObject()
                    .put("t", "calTest")
                    .put("chat", chat)
                    .put("group", group)
                    .put("text", text)
                    .put("when", System.currentTimeMillis())
                    .put("process", readNow),
            )
        )
}

class CalendarPermissionActivity : ComponentActivity() {
    private var askedAt = 0L

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { !it } && SystemClock.elapsedRealtime() - askedAt < 500) {
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PhoneCalendar.cancelNotice(this)
        if (savedInstanceState != null) return
        if (PhoneCalendar.granted(this)) return finish()
        askedAt = SystemClock.elapsedRealtime()
        ask.launch(PhoneCalendar.PERMISSIONS)
    }
}
