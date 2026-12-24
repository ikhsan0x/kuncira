package org.kuncira.wallet

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import org.kuncira.core.NewPasskey
import org.kuncira.core.Passkey

/** The phone has no passkey of this app, or no password manager that could keep one. */
class NoPasskey : Exception()
class PasskeyFailed(message: String) : Exception(message)

/** Where the app meets the phone's password manager. Questions and answers are the JSON of WebAuthn. Tests replace it. */
interface PasswordManager {
    fun available(context: Context): Boolean
    /** Null means that the user said no, here and in [get]. */
    suspend fun create(context: Context, question: String): String?
    suspend fun get(context: Context, question: String): String?
}

suspend fun PasswordManager.makePasskey(context: Context, name: String): NewPasskey? {
    val handle = Passkey.newHandle()
    return create(context, Passkey.createRequest(BuildConfig.PASSKEY_SITE, name, handle))?.let { Passkey.readCreated(it, handle) }
}

/** With [made], this proves that a new passkey gives the same wallet again. Without it, the user chooses one. */
suspend fun PasswordManager.readPasskey(context: Context, made: NewPasskey? = null): Passkey? =
    get(context, Passkey.getRequest(BuildConfig.PASSKEY_SITE, made?.id))?.let { Passkey.read(it, BuildConfig.PASSKEY_SITE, made) }

object SystemPasswordManager : PasswordManager {
    override fun available(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && context.packageManager.hasSystemFeature(PackageManager.FEATURE_CREDENTIALS)

    override suspend fun create(context: Context, question: String): String? = try {
        (CredentialManager.create(context).createCredential(context.activity(), CreatePublicKeyCredentialRequest(question)) as CreatePublicKeyCredentialResponse).registrationResponseJson
    } catch (_: CreateCredentialCancellationException) { null } catch (_: CreateCredentialNoCreateOptionException) { throw NoPasskey() } catch (e: CreateCredentialException) { throw PasskeyFailed(describe(e.type, e.message)) }

    override suspend fun get(context: Context, question: String): String? = try {
        (CredentialManager.create(context).getCredential(context.activity(), GetCredentialRequest(listOf(GetPublicKeyCredentialOption(question)))).credential as PublicKeyCredential).authenticationResponseJson
    } catch (_: GetCredentialCancellationException) { null } catch (_: NoCredentialException) { throw NoPasskey() } catch (e: GetCredentialException) { throw PasskeyFailed(describe(e.type, e.message)) }

    private fun describe(type: String, message: String?) = listOfNotNull(type.substringAfterLast('.'), message).joinToString(": ")
}
