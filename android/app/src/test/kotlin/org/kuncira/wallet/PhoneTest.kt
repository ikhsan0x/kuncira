package org.kuncira.wallet

import android.Manifest
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kuncira.core.AddressCheck
import org.kuncira.core.Phrase
import org.kuncira.core.Networks
import org.kuncira.core.scan
import org.kuncira.wallet.ui.QrReader
import org.kuncira.wallet.ui.qrRows
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhoneTest {
    @Before fun keystore() = FakeKeystore.install()

    @Test fun startsWithTheProtectionsOn() {
        // A phone grants this one at installation.
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                assertTrue(it.window.decorView.filterTouchesWhenObscured)
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, it.window.decorView.importantForAutofill)
            }
        }
    }

    @Test fun asksForNothingItDoesNotNeed() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        assertEquals("another name would be another app, without the wallets of the users", "space.kevincode.kuncira", app.packageName)
        val own = "${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        assertEquals(setOf(Manifest.permission.INTERNET, Manifest.permission.ACCESS_NETWORK_STATE, Manifest.permission.CAMERA, Manifest.permission.USE_BIOMETRIC, Manifest.permission.HIDE_OVERLAY_WINDOWS), info.requestedPermissions!!.toSet() - own)
        assertEquals(0, app.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertEquals(0, app.applicationInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)
    }

    /** Without this file on the site of the passkeys, Android refuses them to the app. */
    @Test fun isTheAppThatTheWebAppNames() {
        val links = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "../web/static/.well-known/assetlinks.json").readText()).jsonArray.single().jsonObject
        assertEquals(listOf("delegate_permission/common.handle_all_urls", "delegate_permission/common.get_login_creds"), links.getValue("relation").jsonArray.map { it.jsonPrimitive.content })
        val target = links.getValue("target").jsonObject
        assertEquals("android_app", target.getValue("namespace").jsonPrimitive.content)
        assertEquals(ApplicationProvider.getApplicationContext<Application>().packageName, target.getValue("package_name").jsonPrimitive.content)
        for (print in target.getValue("sha256_cert_fingerprints").jsonArray) assertTrue(Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}").matches(print.jsonPrimitive.content))
        assertEquals("passkeys belong to this address for good", "app.kuncira.kevincode.space", BuildConfig.PASSKEY_SITE)
    }

    @Test fun readsACodeFromACameraPicture() {
        val address = evmAddress(Phrase.create(12))
        val rows = qrRows("ethereum:${address.text}@8453")
        val (width, height, stride) = Triple(1280, 720, 1344)
        val scale = 11
        // A dim, slightly uneven picture, with the padding that cameras add to each line.
        val picture = ByteArray(stride * height) { i -> (150 + (i % stride) / 40).toByte() }
        for ((y, row) in rows.withIndex()) for ((x, on) in row.withIndex()) if (on) for (dy in 0 until scale) for (dx in 0 until scale) picture[(120 + y * scale + dy) * stride + 400 + x * scale + dx] = 60
        val text = QrReader.read(picture, stride, width, height)!!
        assertEquals(address, (Networks.all.first().scan(text) as AddressCheck.Valid).address)
        assertNull(QrReader.read(ByteArray(stride * height) { 90 }, stride, width, height))
        assertEquals(text, QrReader.read(picture, stride, width, height)) // still works after a picture without a code
    }
}
