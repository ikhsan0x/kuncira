package org.kuncira.wallet

import android.content.Context
import org.kuncira.wallet.vault.Gate

/** Where the app meets the phone's screen lock. Tests replace it. */
interface Gates {
    fun deviceIsSecure(context: Context): Boolean
    fun make(context: Context, title: String, subtitle: String): Gate
}

object SystemGates : Gates {
    override fun deviceIsSecure(context: Context) = org.kuncira.wallet.ui.deviceIsSecure(context)
    override fun make(context: Context, title: String, subtitle: String): Gate = SystemGate(context.activity(), title, subtitle)
}
