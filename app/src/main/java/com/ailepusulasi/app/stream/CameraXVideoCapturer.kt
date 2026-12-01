package com.ailepusulasi.app.stream

import android.content.Context
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import org.webrtc.CapturerObserver
import org.webrtc.JavaI420Buffer
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * CameraX ImageAnalysis çıktısını (YUV_420_888) WebRTC VideoFrame'ine çeviren VideoCapturer.
 * LifecycleOwner olarak LifecycleService verilir; servis çalıştığı sürece kamera açık kalır.
 */
class CameraXVideoCapturer(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private var useFront: Boolean
) : VideoCapturer {

    private var observer: CapturerObserver? = null
    private var cameraProvider: ProcessCameraProvider? = null
    @Volatile private var activeCamera: Camera? = null
    @Volatile private var torchEnabled = false
    private var analysis: ImageAnalysis? = null
    private var executor: ExecutorService? = null
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    private var targetW = 640
    private var targetH = 480
    private var minFrameIntervalNs = 1_000_000_000L / 20
    private var lastFrameNs = 0L
    @Volatile private var capturing = false

    override fun initialize(
        helper: SurfaceTextureHelper?,
        appContext: Context?,
        capturerObserver: CapturerObserver?
    ) {
        observer = capturerObserver
    }

    override fun startCapture(width: Int, height: Int, framerate: Int) {
        targetW = width
        targetH = height
        minFrameIntervalNs = 1_000_000_000L / framerate.coerceAtLeast(1)
        capturing = true
        executor = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            cameraProvider = future.get()
            if (capturing) bind()
        }, mainExecutor)
    }

    /** Yayın sırasında ön/arka kamera değiştirir. */
    fun switchCamera(front: Boolean) {
        if (front == useFront) return
        useFront = front
        if (front) torchEnabled = false
        mainExecutor.execute { if (capturing) bind() }
    }

    /** Flaş yalnızca cihazın arka kamerasında ve donanım destekliyorsa açılır. */
    fun setTorch(enabled: Boolean) {
        torchEnabled = enabled && !useFront
        mainExecutor.execute { applyTorch() }
    }

    private fun applyTorch() {
        val camera = activeCamera ?: return
        if (!camera.cameraInfo.hasFlashUnit()) {
            Log.w(TAG, "Bu kamera flaş donanımına sahip değil")
            return
        }
        try {
            camera.cameraControl.enableTorch(torchEnabled)
        } catch (e: Exception) {
            Log.w(TAG, "Flaş durumu değiştirilemedi", e)
        }
    }

    private fun bind() {
        val provider = cameraProvider ?: return
        val exec = executor ?: return
        provider.unbindAll()
        activeCamera = null

        if (!bindWith(provider, exec, useFront)) {
            // İstenen kamera yoksa diğerini dene
            if (bindWith(provider, exec, !useFront)) useFront = !useFront
        }
    }

    private fun bindWith(provider: ProcessCameraProvider, exec: ExecutorService, front: Boolean): Boolean {
        return try {
            val ia = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(targetW, targetH),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        ).build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()
            ia.setAnalyzer(exec) { image -> onImage(image) }
            val selector =
                if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            activeCamera = provider.bindToLifecycle(lifecycleOwner, selector, ia)
            analysis = ia
            applyTorch()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Kamera bağlanamadı (front=$front)", e)
            false
        }
    }

    private fun onImage(image: ImageProxy) {
        try {
            val now = System.nanoTime()
            if (!capturing || now - lastFrameNs < minFrameIntervalNs) return
            lastFrameNs = now

            val w = image.width
            val h = image.height
            val buf = JavaI420Buffer.allocate(w, h)
            val planes = image.planes
            copyPlane(planes[0], w, h, buf.dataY, buf.strideY)
            copyPlane(planes[1], (w + 1) / 2, (h + 1) / 2, buf.dataU, buf.strideU)
            copyPlane(planes[2], (w + 1) / 2, (h + 1) / 2, buf.dataV, buf.strideV)

            val frame = VideoFrame(buf, image.imageInfo.rotationDegrees, now)
            observer?.onFrameCaptured(frame)
            frame.release()
        } catch (e: Exception) {
            Log.e(TAG, "Kare işlenemedi", e)
        } finally {
            image.close()
        }
    }

    private fun copyPlane(
        plane: ImageProxy.PlaneProxy,
        w: Int,
        h: Int,
        dst: ByteBuffer,
        dstStride: Int
    ) {
        val src = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val tmp = ByteArray(rowStride)
        val out = ByteArray(w)
        for (row in 0 until h) {
            val base = row * rowStride
            val len = minOf(rowStride, src.limit() - base)
            if (len <= 0) break
            src.position(base)
            src.get(tmp, 0, len)
            if (pixelStride == 1) {
                System.arraycopy(tmp, 0, out, 0, minOf(w, len))
            } else {
                var x = 0
                while (x < w && x * pixelStride < len) {
                    out[x] = tmp[x * pixelStride]
                    x++
                }
            }
            dst.position(row * dstStride)
            dst.put(out, 0, w)
        }
    }

    override fun stopCapture() {
        capturing = false
        mainExecutor.execute {
            try {
                analysis?.clearAnalyzer()
                cameraProvider?.unbindAll()
                activeCamera = null
            } catch (e: Exception) {
                Log.e(TAG, "stopCapture", e)
            }
            analysis = null
        }
    }

    override fun changeCaptureFormat(width: Int, height: Int, framerate: Int) {
        targetW = width
        targetH = height
        minFrameIntervalNs = 1_000_000_000L / framerate.coerceAtLeast(1)
        mainExecutor.execute { if (capturing) bind() }
    }

    override fun dispose() {
        capturing = false
        executor?.shutdown()
        executor = null
    }

    override fun isScreencast(): Boolean = false

    private companion object {
        const val TAG = "CameraXCapturer"
    }
}
