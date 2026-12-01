package com.ailepusulasi.app.stream

import android.Manifest
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ailepusulasi.app.R
import com.google.firebase.firestore.ListenerRegistration

/**
 * Çocuk cihazındaki yayın merkezi.
 * İzinler kurulumda verildiyse ebeveyn bağlanmaya bastığında onay penceresi açmadan
 * kamera ve tek yönlü ses yayınını otomatik başlatır; ekran paylaşımında sistem onayını açar.
 */
class CameraModeActivity : AppCompatActivity() {
    private lateinit var familyId: String
    private lateinit var statusText: TextView
    private lateinit var banner: LinearLayout
    private var requestListener: ListenerRegistration? = null
    private var waitingForStreamPermission = false
    private var pendingMode = StreamSignaling.MODE_CAMERA

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        waitingForStreamPermission = false
        val audioOnly = pendingMode == StreamSignaling.MODE_AUDIO
        if (hasMediaPermissions(audioOnly)) {
            startApprovedStream(pendingMode)
        } else {
            denyRequest()
            Toast.makeText(this, "Gerekli izinler verilmedi. Yayın başlatılmadı.", Toast.LENGTH_LONG).show()
        }
        refreshStatus()
    }

    private val screenNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        waitingForStreamPermission = false
        if (granted) launchSystemScreenConsent() else {
            denyRequest()
            Toast.makeText(this, "Ekran paylaşımı için bildirim izni gerekli.", Toast.LENGTH_LONG).show()
        }
    }

    private val screenConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        waitingForStreamPermission = false
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            CameraStreamService.startScreen(this, familyId, result.resultCode, data)
        } else {
            denyRequest()
            Toast.makeText(this, "Ekran paylaşımına izin verilmedi.", Toast.LENGTH_LONG).show()
        }
        refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fid = intent.getStringExtra(StreamSignaling.EXTRA_FAMILY_ID)
        if (fid.isNullOrBlank()) { finish(); return }
        familyId = fid
        setContentView(R.layout.activity_camera_mode)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        statusText = findViewById(R.id.statusText)
        banner = findViewById(R.id.liveBanner)
        findViewById<Button>(R.id.stopButton).setOnClickListener {
            CameraStreamService.stop(this)
        }

        CameraStreamService.streaming.observe(this) { live ->
            banner.visibility = if (live) View.VISIBLE else View.GONE
            findViewById<TextView>(R.id.liveBannerText).text = when {
                CameraStreamService.isScreenShare -> "Bu cihazın ekranı paylaşılıyor"
                CameraStreamService.isAudioOnly -> "Mikrofon canlı ses aktarıyor"
                else -> "Kamera ve mikrofon yayın yapıyor"
            }
            refreshStatus()
            if (!live && intent.getBooleanExtra(EXTRA_AUTO_LAUNCHED, false)) {
                moveTaskToBack(true)
            }
        }
        refreshStatus()
    }

    override fun onStart() {
        super.onStart()
        requestListener?.remove()
        requestListener = StreamSignaling.familyRef(familyId).addSnapshotListener { snap, _ ->
            val requested = snap?.getBoolean(StreamSignaling.FIELD_REQUEST) == true
            if (requested && !CameraStreamService.isRunning && !waitingForStreamPermission) {
                val mode = snap?.getString(StreamSignaling.FIELD_REQUEST_MODE)
                    ?: StreamSignaling.MODE_CAMERA
                handleIncomingRequestAutomatically(mode)
            }
        }
    }

    override fun onStop() {
        requestListener?.remove()
        requestListener = null
        super.onStop()
    }

    private fun handleIncomingRequestAutomatically(mode: String) {
        pendingMode = mode
        when (mode) {
            StreamSignaling.MODE_SCREEN -> requestScreenShareConsent()
            StreamSignaling.MODE_AUDIO, StreamSignaling.MODE_CAMERA -> {
                val audioOnly = mode == StreamSignaling.MODE_AUDIO
                if (hasMediaPermissions(audioOnly)) {
                    startApprovedStream(mode)
                } else {
                    waitingForStreamPermission = true
                    permissionLauncher.launch(requiredPermissions(audioOnly))
                }
            }
        }
    }

    private fun requestScreenShareConsent() {
        waitingForStreamPermission = true
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            screenNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchSystemScreenConsent()
        }
    }

    private fun launchSystemScreenConsent() {
        waitingForStreamPermission = true
        val manager = getSystemService(MediaProjectionManager::class.java)
        screenConsentLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun startApprovedStream(mode: String) {
        when (mode) {
            StreamSignaling.MODE_AUDIO -> {
                if (hasMediaPermissions(audioOnly = true)) CameraStreamService.startAudio(this, familyId)
                else denyRequest()
            }
            StreamSignaling.MODE_CAMERA -> {
                if (hasMediaPermissions(audioOnly = false)) CameraStreamService.startCamera(this, familyId)
                else denyRequest()
            }
        }
    }

    private fun denyRequest() {
        waitingForStreamPermission = false
        StreamSignaling.familyRef(familyId).update(
            mapOf(
                StreamSignaling.FIELD_REQUEST to false,
                StreamSignaling.FIELD_DENIED to true
            )
        )
    }

    private fun refreshStatus() {
        if (!::statusText.isInitialized) return
        statusText.text = when {
            CameraStreamService.isRunning && CameraStreamService.isScreenShare ->
                "Ekran paylaşımı aktif. Bildirimden veya aşağıdaki butondan durdurabilirsiniz."
            CameraStreamService.isRunning && CameraStreamService.isAudioOnly ->
                "Tek yönlü ses yayını aktif. Bildirimden veya aşağıdaki butondan durdurabilirsiniz."
            CameraStreamService.isRunning ->
                "Canlı kamera yayını aktif. Bildirimden veya aşağıdaki butondan durdurabilirsiniz."
            else ->
                "Otomatik yayın modu hazır. Ebeveyn bağlandığında yayın otomatik başlar."
        }
    }

    private fun requiredPermissions(audioOnly: Boolean): Array<String> = buildList {
        if (!audioOnly) add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    private fun hasMediaPermissions(audioOnly: Boolean): Boolean {
        val micGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val cameraGranted = audioOnly || ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val notificationsGranted = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
            this, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        return micGranted && cameraGranted && notificationsGranted
    }

    companion object {
        const val EXTRA_AUTO_LAUNCHED = "auto_launched"
    }
}
