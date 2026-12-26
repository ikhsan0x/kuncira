package org.kuncira.wallet

import android.animation.ValueAnimator
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kuncira.wallet.ui.App
import org.kuncira.wallet.ui.say
import org.kuncira.wallet.vault.KeystoreSeedVault
import org.kuncira.wallet.vault.KeystoreStateStore

class MainActivity : ComponentActivity() {
    private val model: WalletModel by viewModels { Factory(applicationContext) }

    private class Factory(private val context: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
            WalletModel(KeystoreSeedVault(context), KeystoreStateStore(context), { if (it == 0) context.getString(R.string.main_account) else context.say(R.string.account_n, "n" to it + 1) }, opening = ValueAnimator.areAnimatorsEnabled(), forgetWebsites = { WebPages.clear(context) }) as T
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Other apps must not draw over the wallet, or pass on touches through a window on top.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setHideOverlayWindows(true)
        window.decorView.filterTouchesWhenObscured = true
        // Passwords and phrases must not reach autofill services.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        // The app switcher shows no picture of the balance.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
        model.start()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.lockIfIdle() // time also passed while the app was in the background
                launch { while (true) { delay(5_000); model.lockIfIdle() } }
                launch { while (true) { delay(60_000); if (model.online && !model.loading) model.refresh() } }
            }
        }
        setContent { App(model, SystemGates, SystemPasswordManager) }
    }

    override fun onUserInteraction() { super.onUserInteraction(); model.touch() }

    private val connection = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { runOnUiThread { model.connectionChanged(true) } }
        override fun onLost(network: Network) { runOnUiThread { model.connectionChanged(false) } }
    }
    override fun onStart() {
        super.onStart()
        val manager = getSystemService(ConnectivityManager::class.java)
        model.connectionChanged(manager.activeNetwork != null)
        model.apps.wake()
        manager.registerDefaultNetworkCallback(connection)
    }
    override fun onStop() { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(connection); super.onStop() }
}
