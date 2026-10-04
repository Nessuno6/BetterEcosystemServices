package com.deangelis.notificationsync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/**
 * Debug "Notification access": with the explicit, biometric-confirmed consent of the device being
 * observed, that device streams ALL its notifications (including apps not selected for sync) to the
 * device that asked. The consent is a visible, revocable toggle on the sharing device, and while it
 * is on that device shows a persistent notification, so sharing is never silent.
 *
 * This object holds the *viewer* side: what we've requested, what's actively streaming to us, and
 * the notifications received. They're kept only in memory (never written to disk) and cleared when
 * sharing stops or the process dies.
 */
object Sharing {
    /** One notification streamed from another device. */
    data class Item(
        val time: Long,
        val deviceId: String,
        val device: String,
        val pkg: String,
        val app: String,
        val title: String,
        val text: String,
    )

    private const val MAX_ITEMS = 1000

    /** Devices we've asked, still awaiting an answer: id -> name. */
    private val _pending = MutableStateFlow<Map<String, String>>(emptyMap())
    val pending: StateFlow<Map<String, String>> = _pending

    /** Devices currently streaming to us (they granted): id -> name. */
    private val _active = MutableStateFlow<Map<String, String>>(emptyMap())
    val active: StateFlow<Map<String, String>> = _active

    /** Notifications received from sharing devices, newest first (in memory only). */
    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items

    /**
     * Whether the hidden folder of shared notifications is currently unlocked. Transient (never
     * persisted): it re-locks when the app leaves the screen, so the folder is always behind a
     * fresh biometric check.
     */
    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked

    fun unlockFolder() { _unlocked.value = true }
    fun lockFolder() { _unlocked.value = false }

    fun markRequested(id: String, name: String) = _pending.update { it + (id to name) }

    fun markGranted(id: String, name: String) {
        _pending.update { it - id }
        _active.update { it + (id to name) }
    }

    fun markDenied(id: String) = _pending.update { it - id }

    /** The device stopped sharing (or we cancelled): drop it and its items. */
    fun markStopped(id: String) {
        _pending.update { it - id }
        _active.update { it - id }
        _items.update { list -> list.filterNot { it.deviceId == id } }
    }

    fun add(deviceId: String, device: String, m: JSONObject) {
        val title = m.optString("title")
        val text = m.optString("text")
        if (title.isBlank() && text.isBlank()) return
        val item = Item(
            time = System.currentTimeMillis(),
            deviceId = deviceId,
            device = device,
            pkg = m.optString("pkg"),
            app = m.optString("app", m.optString("pkg")),
            title = title,
            text = text,
        )
        _items.update { (listOf(item) + it).take(MAX_ITEMS) }
    }

    fun clearItems() = _items.update { emptyList() }

    /** Forget everything (e.g. on unpair). */
    fun reset() {
        _pending.value = emptyMap()
        _active.value = emptyMap()
        _items.value = emptyList()
        _unlocked.value = false
    }
}
