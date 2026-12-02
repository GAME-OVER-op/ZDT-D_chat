package com.zdtd.chat.ui

import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.zdtd.chat.core.QrRasterDecoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun QrCameraWindow(onQr: (String) -> Unit, onCameraError: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val currentOnQr by rememberUpdatedState(onQr)
    val currentOnCameraError by rememberUpdatedState(onCameraError)
    val view = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    DisposableEffect(view, owner) {
        val main = ContextCompat.getMainExecutor(context)
        val worker = Executors.newSingleThreadExecutor()
        val closed = AtomicBoolean()
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        val preview = Preview.Builder().build()
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
            ).build())
            .build()
        var lastFrame = -1_000L
        var lastText: String? = null
        var lastRead = -1_500L
        analysis.setAnalyzer(worker) { image ->
            try {
                val now = SystemClock.elapsedRealtime()
                if (!closed.get() && now - lastFrame >= 160L) {
                    lastFrame = now
                    val plane = image.planes.firstOrNull()
                    val bytes = plane?.let { QrRasterDecoder.copyLuma(it.buffer, image.width, image.height, it.rowStride, it.pixelStride) }
                    val result = bytes?.let { QrRasterDecoder.decode(it, image.width, image.height, fromGallery = false) }
                    if (result != null && (result != lastText || now - lastRead >= 1_500L)) {
                        lastText = result
                        lastRead = now
                        main.execute { if (!closed.get()) currentOnQr(result) }
                    }
                }
            } catch (_: Exception) {
                // Плохой кадр не должен мешать разбору следующих кадров.
            } finally {
                image.close()
            }
        }
        providerFuture.addListener({
            if (!closed.get()) {
                try {
                    provider = providerFuture.get().also { camera ->
                        preview.setSurfaceProvider(view.surfaceProvider)
                        camera.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    }
                } catch (_: Exception) {
                    currentOnCameraError()
                }
            }
        }, main)
        onDispose {
            closed.set(true)
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            worker.shutdown()
        }
    }

    val shape = RoundedCornerShape(18.dp)
    val accent = MaterialTheme.colorScheme.primary
    Box(
        Modifier.fillMaxWidth().height(240.dp).clip(shape).background(Color.Black).border(1.dp, accent, shape),
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().clearAndSetSemantics {
            contentDescription = "Предпросмотр камеры для сканирования QR"
        })
        Canvas(Modifier.size(144.dp)) {
            val inset = 3.dp.toPx()
            val arm = 25.dp.toPx()
            val thickness = 3.dp.toPx()
            for (horizontal in listOf(-1, 1)) for (vertical in listOf(-1, 1)) {
                val x = if (horizontal > 0) inset else size.width - inset
                val y = if (vertical > 0) inset else size.height - inset
                val corner = Offset(x, y)
                drawLine(accent, corner, Offset(x + horizontal * arm, y), thickness, StrokeCap.Round)
                drawLine(accent, corner, Offset(x, y + vertical * arm), thickness, StrokeCap.Round)
            }
        }
        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
            shape = RoundedCornerShape(8.dp), color = Color.Black.copy(alpha = 0.72f), contentColor = Color.White,
        ) {
            Text("Держите QR-код в рамке", Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
        }
    }
}
