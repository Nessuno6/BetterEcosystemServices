package com.deangelis.bes.plugin.notifications

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ADB-shell-only command receiver (protected by android.permission.DUMP in AndroidManifest.xml).
 * Supports creating approval requests and reading their status via ordered broadcast results.
 */
class ApprovalCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                when (action) {
                    ACTION_APPROVAL_REQUEST -> handleRequest(app, intent, pending)
                    ACTION_APPROVAL_STATUS -> handleStatus(app, intent, pending)
                    else -> pending.setResult(RESULT_ERROR, "error:unknown_action", null)
                }
            } catch (e: Exception) {
                pending.setResult(RESULT_ERROR, "error:${e.message ?: "exception"}", null)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    private suspend fun handleRequest(app: Context, intent: Intent, pending: PendingResult) {
        val id = intent.getStringExtra(EXTRA_ID)?.trim().orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE)?.trim().orEmpty()
        val text = intent.getStringExtra(EXTRA_TEXT)?.trim().orEmpty()
        val ttlMs = parseTtlMs(intent)
        when (val res = ApprovalManager.createRequest(app, id, title, text, ttlMs)) {
            is ApprovalStore.CreateResult.Created -> {
                val rec = res.record
                val extras = Bundle().apply {
                    putString("id", rec.id)
                    putString("status", rec.status.wire)
                    putLong("created_at", rec.createdAt)
                    putLong("expires_at", rec.expiresAt)
                }
                pending.setResult(Activity.RESULT_OK, rec.status.wire, extras)
            }
            is ApprovalStore.CreateResult.Rejected -> {
                val extras = Bundle().apply {
                    putString("id", id)
                    putString("error", res.reason)
                }
                pending.setResult(RESULT_ERROR, "error:${res.reason}", extras)
            }
        }
    }

    private fun handleStatus(app: Context, intent: Intent, pending: PendingResult) {
        val id = intent.getStringExtra(EXTRA_ID)?.trim().orEmpty()
        if (id.isEmpty()) {
            pending.setResult(RESULT_ERROR, "error:missing_id", null)
            return
        }
        val rec = ApprovalManager.queryStatus(app, id)
        if (rec == null) {
            val extras = Bundle().apply {
                putString("id", id)
                putString("status", ApprovalStore.ApprovalStatus.Unknown.wire)
            }
            pending.setResult(RESULT_UNKNOWN, ApprovalStore.ApprovalStatus.Unknown.wire, extras)
            return
        }
        val extras = Bundle().apply {
            putString("id", rec.id)
            putString("status", rec.status.wire)
            putLong("created_at", rec.createdAt)
            putLong("expires_at", rec.expiresAt)
            rec.answeredAt?.let { putLong("answered_at", it) }
            rec.answeredByDeviceName?.let { putString("device", it) }
            rec.answeredByDeviceId?.let { putString("device_id", it) }
        }
        pending.setResult(Activity.RESULT_OK, rec.status.wire, extras)
    }

    @Suppress("DEPRECATION")
    private fun parseTtlMs(intent: Intent): Long {
        val extras = intent.extras ?: return ApprovalStore.DEFAULT_TTL_MS
        val msRaw = extras.get(EXTRA_TTL_MS)
        if (msRaw != null) {
            val ms = when (msRaw) {
                is Number -> msRaw.toLong()
                is String -> msRaw.toLongOrNull()
                else -> null
            }
            if (ms != null && ms > 0L) return ms
        }
        val secRaw = extras.get(EXTRA_TTL_SEC)
        if (secRaw != null) {
            val sec = when (secRaw) {
                is Number -> secRaw.toLong()
                is String -> secRaw.toLongOrNull()
                else -> null
            }
            if (sec != null && sec > 0L) return sec * 1_000L
        }
        return ApprovalStore.DEFAULT_TTL_MS
    }

    companion object {
        const val ACTION_APPROVAL_REQUEST =
            "com.deangelis.betterecosystemservices.plugin.notifications.ACTION_APPROVAL_REQUEST"
        const val ACTION_APPROVAL_STATUS =
            "com.deangelis.betterecosystemservices.plugin.notifications.ACTION_APPROVAL_STATUS"

        const val EXTRA_ID = "id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_TTL_SEC = "ttl_sec"
        const val EXTRA_TTL_MS = "ttl_ms"

        private const val RESULT_UNKNOWN = 0
        private const val RESULT_ERROR = 1

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** Handles Approve / Reject notification action button presses. */
class ApprovalActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ApprovalNotification.EXTRA_ID)?.trim().orEmpty()
        val decision = ApprovalStore.ApprovalDecision.fromWire(
            intent.getStringExtra(ApprovalNotification.EXTRA_DECISION),
        ) ?: return
        if (id.isEmpty()) return
        val originPeerId = intent.getStringExtra(ApprovalNotification.EXTRA_ORIGIN_PEER)
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                ApprovalManager.onActionClicked(app, id, decision, originPeerId)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** Cancels notifications and marks requests expired when their TTL elapses. */
class ApprovalExpiryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ApprovalNotification.EXTRA_ID)
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                ApprovalManager.onExpiryAlarm(app, id)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** Restores active pending approval notifications and wakes Core after reboot or upgrade. */
class ApprovalBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                ApprovalManager.onBootOrRestart(app)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
