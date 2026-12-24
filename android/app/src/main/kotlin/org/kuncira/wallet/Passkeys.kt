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
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import org.kuncira.core.Passkey

/** The phone has no passkey of this app, or no password manager that keeps passkeys. */
class NoPasskey : Exception()
class PasskeyFailed(message: String) : Exception(message)

/** A passkey that was just made. Password managers may leave out its [secret] until it is read again. */
class NewPasskey(val id: String, val handle: ByteArray, val secret: ByteArray?)

/** Where the app meets the phone's password manager. Tests replace it. Null always means that the user said no. */
interface Passkeys {
    fun available(context: Context): Boolean
    suspend fun create(context: Context, name: String): NewPasskey?
    /** Without [made], the user chooses one of the passkeys of this app. */
    suspend fun read(context: Context, made: NewPasskey? = null): Passkey?
}

object SystemPasskeys : Passkeys {
    private const val SITE = BuildConfig.PASSKEY_SITE

    override fun available(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && context.packageManager.hasSystemFeature(PackageManager.FEATURE_CREDENTIALS)

    override suspend fun create(context: Context, name: String): NewPasskey? {
        val handle = Passkey.newHandle()
        val answer = try {
            CredentialManager.create(context).createCredential(context.activity(), CreatePublicKeyCredentialRequest(Passkey.createRequest(SITE, name, handle)))
        } catch (_: CreateCredentialCancellationException) { return null } catch (e: CreateCredentialException) { throw PasskeyFailed(describe(e.type, e.message)) }
        val (id, secret) = Passkey.readCreated((answer as CreatePublicKeyCredentialResponse).registrationResponseJson)
        return NewPasskey(id, handle, secret)
    }

    override suspend fun read(context: Context, made: NewPasskey?): Passkey? {
        val answer = try {
            CredentialManager.create(context).getCredential(context.activity(), GetCredentialRequest(listOf(GetPublicKeyCredentialOption(Passkey.getRequest(SITE, made?.id)))))
        } catch (_: GetCredentialCancellationException) { return null } catch (_: NoCredentialException) { throw NoPasskey() } catch (e: GetCredentialException) { throw PasskeyFailed(describe(e.type, e.message)) }
        return Passkey.read((answer.credential as PublicKeyCredential).authenticationResponseJson, SITE, made?.handle)
    }

    private fun describe(type: String, message: String?) = listOfNotNull(type.substringAfterLast('.'), message).joinToString(": ")
}
