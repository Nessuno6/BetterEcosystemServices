package com.deangelis.notificationsync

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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Smart Calendar Sync on the PC finds plans in your chats; the ones you confirm there can go into a
 * calendar on this phone. Samsung Calendar has no API a PC could reach, so the PC asks over the same
 * encrypted channel as everything else, and this writes through Android's calendar storage, which
 * Samsung Calendar (or any calendar app) shows and the calendar's account (Samsung, Google, or this
 * phone only) syncs.
 *
 * Every request carries a "req" the answer repeats:
 *  - "calList" → "calLists" with the calendars events can be added to;
 *  - "calPut" → "calDone" with "eventId": adds the event, or updates it if it's already here;
 *  - "calDel" → "calDone": removes it;
 *  - "calCheck" → "calDone" with "missing": which of "eventIds" aren't in the calendar any more;
 *  - "calEvents" → "calDone" with "items": the events between "since" and "until" in every visible calendar,
 *    so the PC's AI knows what's planned already and doesn't propose it again.
 * Without calendar access the answer is ok=false, why="permission", and a notification asks for it.
 */
object PhoneCalendar {
    private const val TAG = "PhoneCalendar"
    private const val CHANNEL = "calendar"
    private const val NOTICE_ID = 7101

    val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

    /** Calendar storage is a content provider: off the network threads, one request at a time. */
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
        SyncEngine.sendTo(senderId, reply)
    }

    // ------------------------------------------------------------- calendar storage

    /** The visible calendars this app may add to (contributor access or more), the main one marked. */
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

    /** Adds or updates the event; its id here, or null when the calendar asked for is gone. */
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
            // All-day events are stored at midnight UTC, as Android's calendar requires.
            put(Events.EVENT_TIMEZONE, if (allDay) "UTC" else m.optString("tz").ifEmpty { TimeZone.getDefault().id })
            put(Events.EVENT_LOCATION, if (m.isNull("location")) null else m.optString("location"))
            put(Events.DESCRIPTION, m.optString("description"))
            put(Events.STATUS, Events.STATUS_CONFIRMED)
            if (uid.isNotEmpty()) put(Events.UID_2445, uid)
        }
        // The event it was added as; failing that (deleted here meanwhile, or an answer that got lost) the one with its uid.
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
        // Already gone is fine.
        if (id > 0) cr.delete(ContentUris.withAppendedId(Events.CONTENT_URI, id), null, null)
    }

    /** Which of [ids] aren't in the calendar any more (deleted here, on another device, or in the cloud). */
    private fun missing(cr: ContentResolver, ids: List<Long>): List<Long> {
        if (ids.isEmpty()) return emptyList()
        val present = HashSet<Long>()
        // A few hundred at most; in chunks, under SQLite's limit on query arguments.
        ids.distinct().chunked(200).forEach { chunk ->
            cr.query(
                Events.CONTENT_URI, arrayOf(Events._ID),
                "${Events._ID} IN (${chunk.joinToString(",") { "?" }}) AND ${Events.DELETED} = 0",
                chunk.map { it.toString() }.toTypedArray(), null,
            )?.use { while (it.moveToNext()) present += it.getLong(0) }
        }
        return ids.distinct().filter { it !in present }
    }

    /** Most events sent back for one "calEvents": a month of a busy calendar. */
    private const val MAX_EVENTS = 300

    /**
     * The events (each repetition of a recurring one) overlapping [from]..[to] (epoch ms) in every visible
     * calendar, whichever app or account they came from, soonest first. Declined ones are left out.
     */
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

    // ------------------------------------------------------------- access

    /** A notification that opens Android's calendar permission prompt. */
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
            .setSmallIcon(IconCompat.createWithResource(ctx, R.drawable.ic_calendar))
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

    // ------------------------------------------------------------- Smart Calendar Sync on the PC, from here

    private const val SUMMARY_CHANNEL = "summary"
    private const val SUMMARY_ID = 7102
    private const val RUN_ID = 7103

    /** Asks the PCs to read the new chats for plans now; the answer comes back as a notification. */
    fun requestRun(onResult: (Boolean) -> Unit) = SyncEngine.sendToPcs(JSONObject().put("t", "calRunReq"), onResult)

    /** Asks the PCs for the daily summary now; it comes back as a notification. */
    fun requestDigest(onResult: (Boolean) -> Unit) = SyncEngine.sendToPcs(JSONObject().put("t", "calDigestReq"), onResult)

    // ------------------------------------------------------------- reviewing the PC's proposals from here

    /** A proposal waiting on the PC: [action] "CREATE", "UPDATE" (of an event in the calendar) or "CANCEL". */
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
        /** Being confirmed or dismissed on the PC. */
        val busy: Set<Long> = emptySet(),
        val target: String? = null,
        val error: String? = null,
        val pc: String? = null,
    )

    private val _review = MutableStateFlow(Review())
    val review: StateFlow<Review> = _review

    /** A PC that doesn't answer (off, or an older version) mustn't leave the screen waiting for ever. */
    private const val ANSWER_TIMEOUT_MS = 15_000L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var asked = 0L

    private fun giveUpLater(ask: Long) = main.postDelayed({
        val r = _review.value
        if (asked == ask && (r.loading || r.busy.isNotEmpty())) {
            _review.value = r.copy(loading = false, busy = emptySet(), error = "Your PC didn't answer. Check it's on and up to date.")
        }
    }, ANSWER_TIMEOUT_MS)

    /** Asks the PCs for the proposals; the list comes back as "calReview". */
    fun requestReview() {
        val ask = ++asked
        _review.value = _review.value.copy(loading = true, error = null)
        SyncEngine.sendToPcs(JSONObject().put("t", "calReviewReq")) { sent ->
            if (!sent) _review.value = _review.value.copy(loading = false, error = "No PC connected")
        }
        giveUpLater(ask)
    }

    /** Confirm & sync ([ok]) or dismiss proposal [id] on the PC; it answers with the new list. */
    fun decide(id: Long, ok: Boolean) {
        val ask = ++asked
        _review.value = _review.value.copy(busy = _review.value.busy + id, error = null)
        SyncEngine.sendToPcs(JSONObject().put("t", "calDecide").put("id", id).put("ok", ok)) { sent ->
            if (!sent) _review.value = _review.value.copy(busy = _review.value.busy - id, error = "No PC connected")
        }
        giveUpLater(ask)
    }

    private fun onReview(name: String, msg: JSONObject) {
        asked++ // answered: no timeout for what was asked before
        _review.value = parseReview(name, msg)
    }

    /** The PC's "calReview" answer as the screen shows it. */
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

    /** "calDigest" (the day's summary), "calRunDone" (a calendar update) or "calReview" (the proposals) from PC [name]. */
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
        // A summary opens the list of summaries; a calendar update, the review (or the app). With the app
        // already open, single-top + clear-top hand it the page to show instead of just bringing it forward.
        val page = when {
            msg.optString("t") == "calDigest" -> "summaries"
            msg.optInt("toReview") > 0 -> "review"
            else -> null
        }
        val reqCode = when (page) {
            "summaries" -> 3
            "review" -> 4
            else -> 5
        }
        val open = PendingIntent.getActivity(
            ctx, reqCode, Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .apply { if (page != null) putExtra(MainActivity.EXTRA_PAGE, page) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(ctx, SUMMARY_CHANNEL)
            .setSmallIcon(IconCompat.createWithResource(ctx, R.drawable.ic_calendar))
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

    // ------------------------------------------------------------- developer option

    /**
     * A made-up conversation for Smart Calendar Sync on the PCs, kept there as if it had arrived from
     * this phone ("Name: text" per line, "Me:" is you; the PC parses it). [onResult]: handed over to a device.
     */
    fun sendTest(chat: String, group: Boolean, text: String, readNow: Boolean, onResult: (Boolean) -> Unit) =
        SyncEngine.send(
            JSONObject()
                .put("t", "calTest")
                .put("chat", chat)
                .put("group", group)
                .put("text", text)
                .put("when", System.currentTimeMillis())
                .put("process", readNow),
            onResult,
        )
}

/** Invisible: asks for calendar access (from the notification above), then goes away. */
class CalendarPermissionActivity : ComponentActivity() {
    private var askedAt = 0L

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // Refused before for good, Android doesn't even show the prompt (the answer is instant):
        // open the app's settings so it can be allowed there.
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
        if (savedInstanceState != null) return // the prompt is already up
        if (PhoneCalendar.granted(this)) return finish()
        askedAt = SystemClock.elapsedRealtime()
        ask.launch(PhoneCalendar.PERMISSIONS)
    }
}
