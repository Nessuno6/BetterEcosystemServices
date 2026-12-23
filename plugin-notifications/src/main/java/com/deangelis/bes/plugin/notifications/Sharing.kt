package com.deangelis.bes.plugin.notifications

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

object Sharing {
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
    private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    private val _pending = MutableStateFlow<Map<String, String>>(emptyMap())
    val pending: StateFlow<Map<String, String>> = _pending

    private val _active = MutableStateFlow<Map<String, String>>(emptyMap())
    val active: StateFlow<Map<String, String>> = _active

    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items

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

    fun reset() {
        _pending.value = emptyMap()
        _active.value = emptyMap()
        _items.value = emptyList()
        _unlocked.value = false
    }

    fun authenticate(activity: Activity, title: String, onResult: (Boolean) -> Unit) {
        val bm = activity.getSystemService(BiometricManager::class.java)
        if (bm.canAuthenticate(AUTHENTICATORS) != BiometricManager.BIOMETRIC_SUCCESS) {
            onResult(false)
            return
        }
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()
        prompt.authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(true)
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onResult(false)
        })
    }
}
