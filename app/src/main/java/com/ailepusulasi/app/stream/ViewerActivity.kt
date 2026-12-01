package com.ailepusulasi.app.stream

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.ailepusulasi.app.R
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/** Ebeveyn cihazındaki canlı kamera, ses veya ekran paylaşımı izleyicisi. */
class ViewerActivity : AppCompatActivity() {

    private lateinit var familyId: String
    private lateinit var renderer: SurfaceViewRenderer
    private lateinit var statusText: TextView
    private var viewer: StreamViewer? = null
    private var front = true
    private var flashOn = false
    private var audioOnly = false
    private var screenShare = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fid = intent.getStringExtra(StreamSignaling.EXTRA_FAMILY_ID)
        if (fid.isNullOrBlank()) { finish(); return }
        familyId = fid
        val mode = intent.getStringExtra(StreamSignaling.EXTRA_STREAM_MODE)
        audioOnly = mode == StreamSignaling.MODE_AUDIO
        screenShare = mode == StreamSignaling.MODE_SCREEN
        setContentView(R.layout.activity_viewer)

        statusText = findViewById(R.id.statusText)
        renderer = findViewById(R.id.renderer)
        renderer.init(WebRtcProvider.eglBase.eglBaseContext, null)
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        renderer.setEnableHardwareScaler(true)
        if (audioOnly) renderer.visibility = View.GONE

        val switchButton = findViewById<Button>(R.id.switchButton)
        val flashButton = findViewById<Button>(R.id.flashButton)
        val cameraControlsVisible = !audioOnly && !screenShare
        switchButton.visibility = if (cameraControlsVisible) View.VISIBLE else View.GONE
        flashButton.visibility = if (cameraControlsVisible) View.VISIBLE else View.GONE
        statusText.text = when {
            audioOnly -> "Tek yönlü ses isteği gönderiliyor…"
            screenShare -> "Ekran yansıtma isteği gönderiliyor…"
            else -> "Canlı kamera isteği gönderiliyor…"
        }

        switchButton.setOnClickListener {
            front = !front
            viewer?.setFacing(front)
            if (front) {
                flashOn = false
                flashButton.text = "Flaş Aç"
            }
        }
        flashButton.setOnClickListener {
            if (front) {
                statusText.text = "Flaş yalnızca arka kamera seçiliyken kullanılabilir."
            } else {
                flashOn = !flashOn
                viewer?.setTorch(flashOn)
                flashButton.text = if (flashOn) "Flaş Kapat" else "Flaş Aç"
            }
        }
        findViewById<Button>(R.id.closeButton).setOnClickListener { finish() }
    }

    override fun onStart() {
        super.onStart()
        viewer = StreamViewer(
            this, familyId, renderer,
            { statusText.text = it },
            audioOnly,
            screenShare
        ).also { it.start() }
    }

    override fun onStop() {
        // Ebeveyn izleyicisi kapatılırsa çocuk cihazına da yayını durdurma isteği gider.
        viewer?.stop()
        viewer = null
        super.onStop()
    }

    override fun onDestroy() {
        renderer.release()
        super.onDestroy()
    }
}
