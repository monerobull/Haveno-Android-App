package haveno.mobile.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import haveno.mobile.core.text.tr
import java.util.concurrent.Executors

/**
 * Reads a QR code with the camera, until [parse] recognizes one. [hint] says what to look for, [wrong] that a code was something else.
 * The pictures are only looked at on the phone and never kept.
 */
@Composable
fun <T : Any> ScanScreen(hint: String, wrong: String, parse: (String) -> T?, onBack: () -> Unit, onFound: (T) -> Unit) {
    val context = LocalContext.current
    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it; refused = !it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    // it may have been allowed in the settings meanwhile
    LifecycleResumeEffect(Unit) { allowed = granted(); onPauseOrDispose {} }
    BackHandler(onBack = onBack)
    Page(tr("Scan QR code"), onBack) { inner ->
        Column(Modifier.padding(inner).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            if (allowed) Camera(hint, wrong, parse, onFound)
            else if (refused) Notice(tr("Haveno needs the camera to read a QR code. You can also paste the address."), Mood.Warn, tr("No access to the camera"), tr("Open settings")) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }
        }
    }
}

@Composable
private fun <T : Any> Camera(hint: String, wrong: String, parse: (String) -> T?, onFound: (T) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val found by rememberUpdatedState(onFound)
    var other by remember { mutableStateOf(false) }
    val controller = remember { LifecycleCameraController(context) }
    DisposableEffect(owner) {
        val worker = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        var done = false // only touched on the main thread
        controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
        controller.imageAnalysisResolutionSelector = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
        controller.imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
        controller.setImageAnalysisAnalyzer(worker) { image ->
            val text = image.use {
                val plane = it.planes[0]
                // the last row may be shorter than the others
                val bytes = ByteArray(plane.rowStride * it.height).also { all -> plane.buffer.get(all, 0, minOf(all.size, plane.buffer.remaining())) }
                readQr(bytes, plane.rowStride, it.width, it.height)
            } ?: return@setImageAnalysisAnalyzer
            val content = parse(text)
            main.execute { if (!done) { if (content == null) other = true else { done = true; found(content) } } }
        }
        controller.bindToLifecycle(owner)
        onDispose { done = true; controller.unbind(); worker.shutdown() }
    }
    AndroidView({ PreviewView(it).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; this.controller = controller } },
        Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)))
    if (other) Small(wrong, color = palette.warn) else Small(hint)
}

/** The text of the QR code in a greyscale picture, or null. Also reads light codes on a dark ground, as dark apps show them. */
internal fun readQr(grey: ByteArray, rowLength: Int, width: Int, height: Int): String? {
    val source: LuminanceSource = PlanarYUVLuminanceSource(grey, rowLength, height, 0, 0, width, height, false)
    val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
    for (picture in listOf(source, source.invert())) try {
        return MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(picture)), hints).text
    } catch (_: ReaderException) {
        // nothing in this one
    }
    return null
}
