package com.deangelis.notificationsync

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Optional lock in front of the app (Settings → General → Security). Fingerprint or face, with the screen
 * lock as fallback. The app locks again whenever it leaves the screen.
 */
object AppLock {
    /** Weak covers Samsung's face recognition; the PIN/pattern/password is always offered as fallback. */
    private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    private val _locked = MutableStateFlow(true)
    val locked: StateFlow<Boolean> = _locked

    /** A prompt is showing: the screen-lock fallback stops the activity, which mustn't re-lock under it. */
    @Volatile private var authenticating = false

    /** Already prompted since the last lock, so cancelling doesn't bring the prompt straight back. */
    @Volatile var autoPrompted = false
        private set

    /** The device has a fingerprint, face or screen lock to check against. */
    fun available(ctx: Context): Boolean =
        ctx.getSystemService(BiometricManager::class.java).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    /** elapsedRealtime when the app last went to the background, for the delayed lock. */
    @Volatile private var backgroundedAt = 0L

    fun lock() {
        if (authenticating) return
        _locked.value = true
        autoPrompted = false
    }

    /** The app left the screen: lock now, or start the countdown for a delayed lock. */
    fun onBackground(delayMs: Long) {
        if (authenticating) return
        if (delayMs <= 0L) lock() else backgroundedAt = SystemClock.elapsedRealtime()
    }

    /** The app came back: lock if the delay elapsed while it was away. */
    fun onForeground(delayMs: Long) {
        if (_locked.value || authenticating) return
        if (delayMs > 0L && backgroundedAt > 0L && SystemClock.elapsedRealtime() - backgroundedAt >= delayMs) lock()
    }

    fun unlock() {
        _locked.value = false
    }

    /** Shows the system prompt; [onResult] runs on the main thread. */
    fun authenticate(activity: Activity, title: String, subtitle: String? = null, onResult: (Boolean) -> Unit) {
        if (authenticating) return
        authenticating = true
        autoPrompted = true
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .apply { subtitle?.let { setSubtitle(it) } }
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()
        prompt.authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                authenticating = false
                onResult(true)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                authenticating = false
                onResult(false)
            }
            // onAuthenticationFailed (a finger that didn't match) keeps the prompt open: nothing to do.
        })
    }
}
