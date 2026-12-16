package com.superwaking

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt

internal object WakeQr {
    const val CAMERA_REQUEST = 40

    fun digest(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/** One in-app camera preview. Camera callbacks run on main, frame decoding runs off main. */
internal class QrScanner(
    private val activity: Activity,
    title: String,
    private val accept: (String) -> Boolean,
    private val onUnavailable: () -> Unit,
    message: String = "把二维码放进取景框。",
    private val mismatchMessage: String = "这不是已绑定的二维码，请对准绑定的那张。",
    private val onClosed: () -> Unit = {}
) : TextureView.SurfaceTextureListener {
    private val main = Handler(Looper.getMainLooper())
    private val worker = HandlerThread("WakeQrDecoder").apply { start() }
    private val decoder = Handler(worker.looper)
    private val qrReader = QRCodeReader()
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var frames: ImageReader? = null
    private var previewSurface: Surface? = null
    private var lastAttempt = 0L
    private var lastRead: String? = null

    private val preview = TextureView(activity).apply { surfaceTextureListener = this@QrScanner }
    private val dialog = AlertDialog.Builder(activity)
        .setTitle(title)
        .setMessage(message)
        .setView(FrameLayout(activity).apply {
            val height = (240 * resources.displayMetrics.density).roundToInt()
            addView(preview, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, height))
        })
        .setNegativeButton("返回", null)
        .create()

    fun show(): AlertDialog {
        dialog.setOnDismissListener {
            closeCamera()
            worker.quitSafely()
            onClosed()
        }
        dialog.show()
        return dialog
    }

    @SuppressLint("MissingPermission")
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            reportCameraError()
            return
        }
        try {
            val manager = activity.getSystemService(CameraManager::class.java)
            val ids = manager.cameraIdList
            val back = ids.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }
            val id = back ?: ids.firstOrNull()
            val streams = id?.let {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            }
            val size = streams?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.minByOrNull { abs(it.width - 640) + abs(it.height - 480) }
            val previewSize = streams?.getOutputSizes(SurfaceTexture::class.java)
                ?.minByOrNull { abs(it.width - 640) + abs(it.height - 480) }
            if (id == null || size == null || previewSize == null) {
                reportCameraError()
                return
            }
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            val surface = Surface(texture).also { previewSurface = it }
            val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
                .also { frames = it }
            reader.setOnImageAvailableListener(::decodeFrame, decoder)
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (!dialog.isShowing || frames !== reader) {
                        device.close()
                        return
                    }
                    camera = device
                    startPreview(device, surface, reader)
                }

                override fun onDisconnected(device: CameraDevice) = onError(device, 0)

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    if (frames === reader) reportCameraError()
                }
            }, main)
        } catch (error: Exception) {
            reportCameraError(error)
        }
    }

    @Suppress("DEPRECATION")
    private fun startPreview(device: CameraDevice, surface: Surface, reader: ImageReader) {
        try {
            val targets = listOf(surface, reader.surface)
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                targets.forEach { addTarget(it) }
            }.build()
            device.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (camera !== device) {
                        configured.close()
                        return
                    }
                    session = configured
                    try {
                        configured.setRepeatingRequest(request, null, main)
                    } catch (error: Exception) {
                        reportCameraError(error)
                    }
                }

                override fun onConfigureFailed(configured: CameraCaptureSession) {
                    configured.close()
                    if (camera === device) reportCameraError()
                }
            }, main)
        } catch (error: Exception) {
            reportCameraError(error)
        }
    }

    private fun decodeFrame(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: IllegalStateException) {
            null
        } ?: return
        val text = image.use {
            val now = SystemClock.elapsedRealtime()
            if (now - lastAttempt < 180L) return
            lastAttempt = now
            val width = image.width
            val height = image.height
            val plane = image.planes[0]
            val buffer = plane.buffer
            val start = buffer.position()
            val pixels = ByteArray(width * height)
            for (row in 0 until height) {
                buffer.position(start + row * plane.rowStride)
                buffer.get(pixels, row * width, width)
            }
            val source = PlanarYUVLuminanceSource(pixels, width, height, 0, 0, width, height, false)
            try {
                qrReader.decode(BinaryBitmap(HybridBinarizer(source))).text
            } catch (_: ReaderException) {
                null
            }
        } ?: return

        main.post {
            if (!dialog.isShowing || frames !== reader || text == lastRead) return@post
            lastRead = text
            if (accept(text)) dialog.dismiss()
            else dialog.setMessage(mismatchMessage)
        }
    }

    private fun reportCameraError(error: Exception? = null) {
        Diagnostics.log(activity, "qr_camera_unavailable ${error?.javaClass?.simpleName.orEmpty()}")
        main.post {
            if (dialog.isShowing) {
                dialog.dismiss()
                onUnavailable()
            }
        }
    }

    private fun closeCamera() {
        session?.close()
        session = null
        camera?.close()
        camera = null
        frames?.let { reader -> decoder.post { reader.close() } }
        frames = null
        previewSurface?.release()
        previewSurface = null
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        closeCamera()
        return true
    }
}
