package org.kuncira.wallet.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Network
import org.kuncira.core.scan
import org.kuncira.wallet.R

/** Reads QR codes from the brightness of a camera picture. Nothing is saved or sent. */
object QrReader {
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true)

    fun read(brightness: ByteArray, rowStride: Int, width: Int, height: Int): String? = try {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(brightness, rowStride, height, 0, 0, width, height, false))), hints).text
    } catch (_: ReaderException) { null }

    fun read(image: ImageProxy): String? = image.use {
        val plane = it.planes[0]
        val data = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
        // The last row can be shorter than the stride.
        read(data.copyOf(plane.rowStride * it.height), plane.rowStride, it.width, it.height)
    }
}

private val ink = Color(0xFFF2F7F4)

/** For the address of somebody. */
@Composable
fun Scan(network: Network, onBack: () -> Unit, onFound: (AddressCheck.Valid) -> Unit) =
    Scanner(say(R.string.scan_title), say(R.string.scan_text), say(R.string.scan_other, "network" to network.name), say(R.string.scan_denied_android), say(R.string.scan_paste), onBack) { text -> (network.scan(text) as? AddressCheck.Valid)?.let { onFound(it); true } == true }

/** For the code of an app that speaks Jabat. */
@Composable
fun ScanApp(onBack: () -> Unit, onFound: (String) -> Unit) =
    Scanner(say(R.string.scan_app), say(R.string.scan_app_android), say(R.string.scan_app_other), say(R.string.scan_app_denied), say(R.string.scan_app_paste), onBack) { text -> text.trim().startsWith("jabat:").also { if (it) onFound(text.trim()) } }

/** [onText] is false for a code that says something else. */
@Composable
private fun Scanner(title: String, hint: String, wrong: String, denied: String, paste: String, onBack: () -> Unit, onText: (String) -> Boolean) {
    StatusBar(onBand = true)
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var asked by remember { mutableStateOf(false) }
    var other by remember { mutableStateOf(false) }
    var broken by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it; asked = true }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    fun found(text: String) { if (!onText(text)) other = true }
    Column(Modifier.fillMaxSize().background(Color(0xFF0B1210)).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.padding(4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) { RoundAction(Icon.BACK, say(R.string.back), onBack, ink); Say(title, Modifier.padding(start = 4.dp).semantics { heading() }, Type.bar, ink) }
        Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), Alignment.Center) {
            val shape = RoundedCornerShape(24.dp)
            Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).border(4.dp, colors.key, shape), Alignment.Center) { if (allowed && !broken) Camera({ broken = true }, ::found) else if (asked || broken) Say(denied, Modifier.padding(28.dp), color = ink, align = TextAlign.Center) }
        }
        Column(Modifier.padding(24.dp, 0.dp, 24.dp, 28.dp), Arrangement.spacedBy(14.dp)) {
            Say(if (other) wrong else hint, Modifier.fillMaxWidth(), color = ink, align = TextAlign.Center)
            Say(say(R.string.scan_private), Modifier.fillMaxWidth(), Type.small, Color(0xFFB3CCC1), TextAlign.Center)
            if (!allowed && asked) Action(say(R.string.scan_allow), { ask.launch(Manifest.permission.CAMERA) }, Modifier.fillMaxWidth(), Look.BAND)
            Action(paste, { clipboard(context)?.let(::found) }, Modifier.fillMaxWidth(), Look.BAND_LINE, Icon.COPY)
        }
    }
}

private fun clipboard(context: Context): String? = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()

@Composable
private fun Camera(onBroken: () -> Unit, onText: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var surface by remember { mutableStateOf<SurfaceRequest?>(null) }
    LaunchedEffect(owner) {
        val executor = Executors.newSingleThreadExecutor()
        val preview = Preview.Builder().build().apply { setSurfaceProvider { surface = it } }
        val size = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
        val analysis = ImageAnalysis.Builder().setResolutionSelector(size).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build().apply { setAnalyzer(executor) { image -> QrReader.read(image)?.let { text -> context.mainExecutor.execute { onText(text) } } } }
        try {
            val provider = ProcessCameraProvider.awaitInstance(context)
            try {
                val camera = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).first(provider::hasCamera)
                provider.bindToLifecycle(owner, camera, preview, analysis)
                awaitCancellation()
            } finally { provider.unbindAll() }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { onBroken() /* no camera, or another app holds it */ } finally { executor.shutdown() }
    }
    surface?.let { CameraXViewfinder(it, Modifier.fillMaxSize()) }
}
