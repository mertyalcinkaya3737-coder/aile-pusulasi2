package com.ailepusulasi.app.stream

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.MutableLiveData
import com.google.firebase.firestore.ListenerRegistration

/** Kamera, mikrofon veya ekran aktarımı için görünür foreground servis. */
class CameraStreamService : LifecycleService() {

    private var streamer: CameraStreamer? = null
    private var familyListener: ListenerRegistration? = null
    private var familyId: String? = null
    private var started = false
    private var activeMode = StreamSignaling.MODE_CAMERA
    private var projectionResultData: Intent? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val commandIntent = intent ?: return START_NOT_STICKY
        when (commandIntent.action) {
            ACTION_STOP -> {
                stopStreaming(clearRequest = true)
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_START_CAMERA, ACTION_START_AUDIO, ACTION_START_SCREEN -> {
                val mode = when (commandIntent.action) {
                    ACTION_START_AUDIO -> StreamSignaling.MODE_AUDIO
                    ACTION_START_SCREEN -> StreamSignaling.MODE_SCREEN
                    else -> StreamSignaling.MODE_CAMERA
                }
                if (isRunning) {
                    if (mode != activeMode) Log.w(TAG, "Yayın zaten çalışıyor; önce mevcut yayını durdurun")
                    return START_NOT_STICKY
                }
                val fid = commandIntent.getStringExtra(StreamSignaling.EXTRA_FAMILY_ID)
                familyId = fid
                activeMode = mode
                val projectionResultCode = commandIntent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, 0)
                projectionResultData = if (mode == StreamSignaling.MODE_SCREEN) {
                    getProjectionData(commandIntent)
                } else null
                if (fid.isNullOrBlank() ||
                    (mode == StreamSignaling.MODE_SCREEN &&
                        (projectionResultCode != Activity.RESULT_OK || projectionResultData == null)) ||
                    !hasRequiredPermissions(mode) || !beginForeground(mode)
                ) {
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
                isRunning = true
                isAudioOnly = mode == StreamSignaling.MODE_AUDIO
                isScreenShare = mode == StreamSignaling.MODE_SCREEN
                streaming.postValue(true)
                watchFamily(fid, mode)
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun getProjectionData(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
        }

    private fun beginForeground(mode: String): Boolean {
        createChannel()
        val notification = buildNotification(mode)
        val type = when (mode) {
            StreamSignaling.MODE_AUDIO -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            StreamSignaling.MODE_SCREEN -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        return try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, type)
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "Foreground servis başlatılamadı; yayın başlatılmadı", e)
            false
        }
    }

    private fun watchFamily(fid: String, mode: String) {
        streamer = CameraStreamer(applicationContext, this, fid) {
            main.post { stopStreaming(clearRequest = true) }
        }
        familyListener = StreamSignaling.familyRef(fid).addSnapshotListener { snap, _ ->
            snap ?: return@addSnapshotListener
            val requested = snap.getBoolean(StreamSignaling.FIELD_REQUEST) == true
            val front = snap.getString(StreamSignaling.FIELD_FACING) != "back"
            val torchOn = snap.getBoolean(StreamSignaling.FIELD_TORCH) == true
            when {
                !requested -> stopStreaming(clearRequest = false)
                !started -> {
                    started = true
                    try {
                        when (mode) {
                            StreamSignaling.MODE_AUDIO -> streamer?.start(front, audioOnly = true)
                            StreamSignaling.MODE_SCREEN -> {
                                val projectionData = projectionResultData
                                if (projectionData == null) stopStreaming(clearRequest = true)
                                else streamer?.startScreen(projectionData)
                            }
                            else -> streamer?.start(front, audioOnly = false)
                        }
                        if (mode == StreamSignaling.MODE_CAMERA && torchOn) streamer?.setTorch(true)
                    } catch (e: Exception) {
                        Log.e(TAG, "Yayın kaynağı başlatılamadı", e)
                        stopStreaming(clearRequest = true)
                    }
                }
                else -> if (mode == StreamSignaling.MODE_CAMERA) {
                    streamer?.setFacing(front)
                    streamer?.setTorch(torchOn)
                }
            }
        }
    }

    private fun stopStreaming(clearRequest: Boolean) {
        if (!isRunning) {
            stopSelfSafely()
            return
        }
        isRunning = false
        isAudioOnly = false
        isScreenShare = false
        started = false
        familyListener?.remove()
        familyListener = null
        streamer?.stop()
        streamer = null
        projectionResultData = null
        val fid = familyId
        if (clearRequest && fid != null) {
            StreamSignaling.familyRef(fid).update(StreamSignaling.FIELD_REQUEST, false)
        }
        streaming.postValue(false)
        stopSelfSafely()
    }

    private fun stopSelfSafely() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (isRunning) {
            isRunning = false
            isAudioOnly = false
            isScreenShare = false
            started = false
            familyListener?.remove()
            streamer?.stop()
            projectionResultData = null
            streaming.postValue(false)
        }
        super.onDestroy()
    }

    private fun hasRequiredPermissions(mode: String): Boolean {
        if (mode == StreamSignaling.MODE_SCREEN) return true
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (mode == StreamSignaling.MODE_AUDIO) return mic
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        return cam && mic
    }

    private fun createChannel() {
        val ch = NotificationChannel(
            CHANNEL_ID, "Aktif ekran/kamera/ses paylaşımı", NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Ekran, kamera veya mikrofon paylaşılırken görünür ve durdurulabilir bildirim"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(mode: String): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, CameraStreamService::class.java).setAction(ACTION_STOP), flags
        )
        val openIntent = PendingIntent.getActivity(
            this, 2, Intent(this, CameraModeActivity::class.java)
                .putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags
        )
        val title: String
        val message: String
        val icon: Int
        when (mode) {
            StreamSignaling.MODE_AUDIO -> {
                title = "Mikrofon yayında"
                message = "Bu cihazın mikrofonundan canlı ses aktarılıyor"
                icon = android.R.drawable.ic_btn_speak_now
            }
            StreamSignaling.MODE_SCREEN -> {
                title = "Ekran paylaşımı aktif"
                message = "Bu cihazın ekranı canlı olarak paylaşılıyor"
                icon = android.R.drawable.ic_menu_view
            }
            else -> {
                title = "Kamera yayını aktif"
                message = "Bu cihazın kamerası ve mikrofonu yayın yapıyor"
                icon = android.R.drawable.ic_menu_camera
            }
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(message)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Paylaşımı durdur", stopIntent)
            .build()
    }

    companion object {
        private const val TAG = "CameraStreamService"
        const val ACTION_START = "com.ailepusulasi.app.stream.START"
        const val ACTION_START_CAMERA = "com.ailepusulasi.app.stream.START_CAMERA"
        const val ACTION_START_AUDIO = "com.ailepusulasi.app.stream.START_AUDIO"
        const val ACTION_START_SCREEN = "com.ailepusulasi.app.stream.START_SCREEN"
        const val ACTION_STOP = "com.ailepusulasi.app.stream.STOP"
        const val EXTRA_PROJECTION_DATA = "projectionData"
        const val EXTRA_PROJECTION_RESULT_CODE = "projectionResultCode"
        private const val CHANNEL_ID = "stream_channel"
        private const val NOTIF_ID = 4201

        @Volatile var isRunning = false
            private set
        @Volatile var isAudioOnly = false
            private set
        @Volatile var isScreenShare = false
            private set
        val streaming = MutableLiveData(false)

        fun start(context: Context, familyId: String) = startCamera(context, familyId)
        fun startCamera(context: Context, familyId: String) = launch(context, familyId, ACTION_START_CAMERA)
        fun startAudio(context: Context, familyId: String) = launch(context, familyId, ACTION_START_AUDIO)

        fun startScreen(context: Context, familyId: String, resultCode: Int, data: Intent) {
            val serviceIntent = baseIntent(context, familyId, ACTION_START_SCREEN)
                .putExtra(EXTRA_PROJECTION_RESULT_CODE, resultCode)
                .putExtra(EXTRA_PROJECTION_DATA, data)
            ContextCompat.startForegroundService(context, serviceIntent)
        }

        private fun launch(context: Context, familyId: String, action: String) {
            ContextCompat.startForegroundService(context, baseIntent(context, familyId, action))
        }

        private fun baseIntent(context: Context, familyId: String, action: String) =
            Intent(context, CameraStreamService::class.java)
                .setAction(action)
                .putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId)

        fun stop(context: Context) {
            context.startService(Intent(context, CameraStreamService::class.java).setAction(ACTION_STOP))
        }
    }
}
