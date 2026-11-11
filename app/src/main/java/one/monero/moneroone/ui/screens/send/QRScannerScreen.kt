package one.monero.moneroone.ui.screens.send

import one.monero.moneroone.core.locale.tr
import android.Manifest
import android.content.pm.PackageManager
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.common.util.concurrent.ListenableFuture
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.horizontalsystems.monerokit.MoneroKit
import one.monero.moneroone.core.openalias.OpenAlias
import one.monero.moneroone.core.openalias.RecipientInput
import one.monero.moneroone.ui.components.GlassCard
import one.monero.moneroone.ui.components.PrimaryButton
import one.monero.moneroone.ui.theme.MoneroOrange
import timber.log.Timber
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Native checksum validation is shared by scanning and external payment links.
 * A scanned code can also hold an OpenAlias name in place of the address.
 */
fun parseMoneroUri(uri: String): MoneroUriData? = parsePaymentRequest(uri, ::isKitValidAddress, ::openAliasTarget)

/** [parseMoneroUri] with the reason for a refusal, for payment links. Links stay address-only. */
fun readMoneroUri(uri: String): PaymentRequestResult = readPaymentRequest(uri, ::isKitValidAddress)

private fun isKitValidAddress(address: String): Boolean = isValidMoneroAddress(address)

/**
 * Reads a QR code from the luminance (Y) plane of a camera frame with ZXing core.
 * It runs on the device only and sends nothing over the network.
 */
internal object QrFrameDecoder {

    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true
    )

    /**
     * Copies a Y plane into an array of rowStride * height bytes. CameraX can end the last row
     * at the image width, so the copy keeps the row stride and leaves the tail of that row empty.
     */
    fun copyLumaPlane(buffer: ByteBuffer, rowStride: Int, height: Int): ByteArray {
        val data = ByteArray(rowStride * height)
        val source = buffer.duplicate()
        source.rewind()
        source.get(data, 0, minOf(source.remaining(), data.size))
        return data
    }

    /**
     * Returns the text of a QR code in a Y plane of [width] x [height] pixels with rows of
     * [rowStride] bytes, or null when the frame has no readable QR code. It also tries the
     * inverted image, for light codes on a dark background.
     */
    fun decode(luma: ByteArray, rowStride: Int, width: Int, height: Int): String? {
        val source = PlanarYUVLuminanceSource(luma, rowStride, height, 0, 0, width, height, false)
        return decode(source) ?: decode(source.invert())
    }

    private fun decode(source: LuminanceSource): String? {
        val reader = QRCodeReader()
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (_: ReaderException) {
            null
        } finally {
            reader.reset()
        }
    }
}

/**
 * The target of a scanned code when it is an OpenAlias name (or a reserved
 * name, which the Send screen then rejects): the text after `monero:` and
 * before `?`. Links from other apps stay address-only; this check serves the
 * QR scanner.
 */
private fun openAliasTarget(target: String): String? {
    if ('.' !in target && '@' !in target) return null
    val kind = OpenAlias.classify(target)
    return target.takeIf { kind is RecipientInput.Name || kind == RecipientInput.Reserved }
}

/**
 * CameraX analyzer for QR codes. It decodes on the analysis executor (off the main thread)
 * and reports the first code on [callbackExecutor].
 */
private class QrCodeAnalyzer(
    private val callbackExecutor: Executor,
    private val onQrCodeDetected: (String) -> Unit
) : ImageAnalysis.Analyzer {

    @Volatile
    private var hasDetected = false

    override fun analyze(imageProxy: ImageProxy) {
        try {
            if (hasDetected) return
            val plane = imageProxy.planes.firstOrNull() ?: return
            val luma = QrFrameDecoder.copyLumaPlane(plane.buffer, plane.rowStride, imageProxy.height)
            val rawValue = QrFrameDecoder.decode(luma, plane.rowStride, imageProxy.width, imageProxy.height)
            if (rawValue != null && !hasDetected) {
                hasDetected = true
                callbackExecutor.execute { onQrCodeDetected(rawValue) }
            }
        } catch (e: Exception) {
            Timber.w(e, "QR frame decode failed")
        } finally {
            imageProxy.close()
        }
    }
}

/**
 * Camera preview composable using CameraX.
 */
@Composable
private fun CameraPreview(
    modifier: Modifier = Modifier,
    onQrCodeDetected: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            executor.shutdown()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val previewView = PreviewView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }

            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            cameraProviderFuture.addListener({
                val cameraProvider: ProcessCameraProvider = cameraProviderFuture.get()

                val preview = Preview.Builder()
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also {
                        it.setAnalyzer(executor, QrCodeAnalyzer(ContextCompat.getMainExecutor(ctx), onQrCodeDetected))
                    }

                val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

                try {
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        cameraSelector,
                        preview,
                        imageAnalysis
                    )
                } catch (e: Exception) {
                    Timber.e(e, "Camera bind failed")
                }
            }, ContextCompat.getMainExecutor(ctx))

            previewView
        },
        update = { }
    )
}

/**
 * Viewfinder overlay with iOS-style orange corner markers.
 */
@Composable
private fun ViewfinderOverlay(
    modifier: Modifier = Modifier
) {
    val overlayColor = Color.Black.copy(alpha = 0.5f)
    val cornerColor = MoneroOrange
    val cornerLength = 30.dp
    val cornerStroke = 4.dp
    val cutoutCornerRadius = 12.dp
    val cutoutSize = 240.dp

    Canvas(modifier = modifier.fillMaxSize()) {
        val canvasWidth = size.width
        val canvasHeight = size.height

        // Calculate cutout position (centered)
        val cutoutSizePx = cutoutSize.toPx()
        val cutoutLeft = (canvasWidth - cutoutSizePx) / 2
        val cutoutTop = (canvasHeight - cutoutSizePx) / 2
        val cutoutRight = cutoutLeft + cutoutSizePx
        val cutoutBottom = cutoutTop + cutoutSizePx
        val cornerRadiusPx = cutoutCornerRadius.toPx()

        // Draw semi-transparent overlay with cutout
        val cutoutPath = Path().apply {
            addRoundRect(
                RoundRect(
                    rect = Rect(cutoutLeft, cutoutTop, cutoutRight, cutoutBottom),
                    cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx)
                )
            )
        }

        clipPath(cutoutPath, clipOp = ClipOp.Difference) {
            drawRect(
                color = overlayColor,
                size = Size(canvasWidth, canvasHeight)
            )
        }

        // Draw corner markers
        val cornerLengthPx = cornerLength.toPx()
        val strokeWidthPx = cornerStroke.toPx()
        val strokeStyle = Stroke(width = strokeWidthPx, cap = StrokeCap.Round)

        // Top-left corner
        drawLine(
            color = cornerColor,
            start = Offset(cutoutLeft, cutoutTop + cornerRadiusPx),
            end = Offset(cutoutLeft, cutoutTop + cornerLengthPx),
            strokeWidth = strokeWidthPx,
            cap = StrokeCap.Round
        )
        drawLine(
            color = cornerColor,
            start = Offset(cutoutLeft + cornerRadiusPx, cutoutTop),
            end = Offset(cutoutLeft + cornerLengthPx, cutoutTop),
            strokeWidth = strokeWidthPx,
            cap = StrokeCap.Round
        )

        // Top-right corner
        drawLine(
            color = cornerColor,
            start = Offset(cutoutRight, cutoutTop + cornerRadiusPx),
            end = Offset(cutoutRight, cutoutTop + cornerLengthPx),
            strokeWidth = strokeWidthPx,
            cap = StrokeCap.Round
        )
        drawLine(
            color = cornerColor,
            start = Offset(cutoutRight - cornerRadiusPx, cutoutTop),
            end = Offset(cutoutRight - cornerLengthPx, cutoutTop),
            strokeWidth = strokeWidthPx,
            cap = StrokeCap.Round
        )

        // Bottom-left corner
        drawLine(
            color = cornerColor,
            start = Offset(cutoutLeft, cutoutBottom - cornerRadiusPx),
            end = Offset(cutoutLeft, cutoutBottom - cornerLengthPx),
            strokeWidth = strokeWidthPx,
            cap = StrokeCap.Round
        )
        drawLine(
            color = cornerColor,
            start = Offset(cutoutLeft + cornerRadiusPx, cutoutBottom),
            end = Offset(cutoutLeft + cornerLengthPx, cutoutBottom),
            strokeWidth = strokeWidthPx,
            cap = StrokeCap.Round
        )

        // Bottom-right corner
        drawLine(
            color = cornerColor,
            start = Offset(cutoutRight, cutoutBottom - cornerRadiusPx),
            end = Offset(cutoutRight, cutoutBottom - cornerLengthPx),
            strokeWidth = strokeWidthPx,
            cap = StrokeCap.Round
        )
        drawLine(
            color = cornerColor,
            start = Offset(cutoutRight - cornerRadiusPx, cutoutBottom),
            end = Offset(cutoutRight - cornerLengthPx, cutoutBottom),
            strokeWidth = strokeWidthPx,
            cap = StrokeCap.Round
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QRScannerScreen(
    onBack: () -> Unit,
    onScanned: (MoneroUriData) -> Unit,
    // True when the code was a payment link claim, which opens the claim sheet instead of Send.
    onClaimLink: (String) -> Boolean = { false }
) {
    val context = LocalContext.current
    val view = LocalView.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var scanError by remember { mutableStateOf<String?>(null) }
    var hasScanned by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasCameraPermission = isGranted
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0.dp),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = tr("Scan Monero Address"),
                        style = MaterialTheme.typography.titleMedium
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back"))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                ),
                modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (!hasCameraPermission) {
                // Permission request UI
                GlassCard(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.CameraAlt,
                            contentDescription = null,
                            tint = MoneroOrange,
                            modifier = Modifier.height(48.dp)
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = tr("Camera Permission Required"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = tr("To scan QR codes, please allow camera access."),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(24.dp))

                        PrimaryButton(
                            onClick = {
                                permissionLauncher.launch(Manifest.permission.CAMERA)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(text = tr("Grant Permission"))
                        }
                    }
                }
            } else if (scanError != null) {
                // Error UI
                GlassCard(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = scanError ?: "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        PrimaryButton(
                            onClick = {
                                scanError = null
                                hasScanned = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(text = tr("Try Again"))
                        }
                    }
                }
            } else {
                // Camera preview with viewfinder
                GlassCard(
                    modifier = Modifier.size(280.dp)
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        CameraPreview(
                            modifier = Modifier.fillMaxSize(),
                            onQrCodeDetected = { rawValue ->
                                if (!hasScanned) {
                                    hasScanned = true
                                    Timber.d("QR code scanned")

                                    // Haptic feedback
                                    view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)

                                    val parsed = parseMoneroUri(rawValue)
                                    if (onClaimLink(rawValue)) {
                                        // Handled: the claim sheet opens.
                                    } else if (parsed != null) {
                                        onScanned(parsed)
                                    } else {
                                        scanError = tr("Invalid Monero address or QR code")
                                    }
                                }
                            }
                        )

                        ViewfinderOverlay(
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = tr("Position QR code within the frame"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
