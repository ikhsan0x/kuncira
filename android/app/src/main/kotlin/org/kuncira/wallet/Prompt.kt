package org.kuncira.wallet

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import org.kuncira.wallet.vault.Gate

class PromptFailed(message: String) : Exception(message)

/** Android's own sheet for a fingerprint, face or the screen lock. Success unlocks [Cipher] for one use, inside the security hardware. */
class SystemGate(private val activity: Activity, private val title: String, private val subtitle: String) : Gate {
    override suspend fun pass(cipher: Cipher): Boolean = suspendCancellableCoroutine { next ->
        val stop = CancellationSignal()
        next.invokeOnCancellation { stop.cancel() }
        BiometricPrompt.Builder(activity).setTitle(title).setSubtitle(subtitle).setConfirmationRequired(true)
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL).build()
            .authenticate(BiometricPrompt.CryptoObject(cipher), stop, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { if (next.isActive) next.resume(true) }
                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    if (!next.isActive) return
                    if (code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) next.resume(false) else next.resumeWithException(PromptFailed(message.toString()))
                }
            })
    }
}

fun Context.activity(): Activity = generateSequence(this) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().first()
