package com.ailepusulasi.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ailepusulasi.app.stream.CameraModeActivity
import com.ailepusulasi.app.stream.CameraStreamService
import com.ailepusulasi.app.stream.StreamSignaling
import com.google.android.gms.location.*
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Konum, konum geçmişi, pil durumu, güvenli bölge (Geofence), ekran süresi ve otomatik yayın servisi. */
class ProtectionService : Service() {
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private var locationCallback: LocationCallback? = null
    private var commandListener: ListenerRegistration? = null
    private var streamRequestListener: ListenerRegistration? = null
    private var geofenceListener: ListenerRegistration? = null
    private val db by lazy { FirebaseFirestore.getInstance() }
    private var familyId: String = ""
    private val handler = Handler(Looper.getMainLooper())
    private var activeRingtone: Ringtone? = null

    private var safeLat: Double? = null
    private var safeLng: Double? = null
    private var safeRadiusMeters: Float = 0f
    private var wasInsideSafeZone: Boolean? = null

    // Konum geçmişine gereksiz sık yazımı önlemek için son kayıt bilgileri
    private var lastHistoryTime: Long = 0L
    private var lastHistoryLocation: Location? = null

    private val usageRunnable = object : Runnable {
        override fun run() {
            if (familyId.isNotBlank()) UsageStatsHelper.collectAndUploadToday(this@ProtectionService, familyId)
            handler.postDelayed(this, 15 * 60 * 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences("aile_pusulasi", Context.MODE_PRIVATE)
        familyId = intent?.getStringExtra("familyId") ?: prefs.getString("familyId", "") ?: ""
        if (familyId.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        prefs.edit().putString("familyId", familyId).apply()

        if (!startVisibleForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startLocationUpdates()
        listenForCommands()
        listenForGeofence()
        listenForStreamRequests()
        handler.removeCallbacks(usageRunnable)
        handler.post(usageRunnable)
        return START_STICKY
    }

    private fun startVisibleForeground(): Boolean {
        val channelId = "aile_pusulasi_servis"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Aile Pusulası koruma servisi", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Konum, güvenli bölge, ekran süresi ve canlı bağlantı servisi"
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Aile Pusulası aktif")
            .setContentText("Cihaz koruması, rota takibi ve aile bağlantısı çalışıyor")
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this, 101, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(101, notification)
            }
            true
        } catch (e: SecurityException) {
            false
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasMediaPermission(audioOnly: Boolean): Boolean {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (audioOnly) return mic
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        return cam && mic
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        if (!hasLocationPermission()) return
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        val request = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 60_000L)
            .setMinUpdateIntervalMillis(30_000L)
            .build()
        locationCallback?.let { fusedLocationClient.removeLocationUpdates(it) }
        locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.lastLocation?.let { publishLocation(it, forceHistory = false) }
            }
        }
        try {
            fusedLocationClient.requestLocationUpdates(request, locationCallback!!, Looper.getMainLooper())
        } catch (_: SecurityException) { }
    }

    private fun listenForGeofence() {
        geofenceListener?.remove()
        geofenceListener = db.collection("families").document(familyId)
            .collection("controls").document("geofence")
            .addSnapshotListener { snap, _ ->
                safeLat = snap?.getDouble("lat")
                safeLng = snap?.getDouble("lng")
                safeRadiusMeters = (snap?.getDouble("radiusMeters") ?: 0.0).toFloat()
                wasInsideSafeZone = null
            }
    }

    private fun listenForCommands() {
        commandListener?.remove()
        commandListener = db.collection("families").document(familyId)
            .collection("commands").document("latest")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) return@addSnapshotListener
                val action = snapshot.getString("action") ?: return@addSnapshotListener
                if (action == "IDLE") return@addSnapshotListener
                when (action) {
                    "REQUEST_LOCATION_NOW" -> requestOneLocation()
                    "RING_ALARM" -> playLoudAlarm()
                    "STOP_ALARM" -> stopLoudAlarm()
                }
                snapshot.reference.update("action", "IDLE")
            }
    }

    private fun listenForStreamRequests() {
        streamRequestListener?.remove()
        streamRequestListener = StreamSignaling.familyRef(familyId)
            .addSnapshotListener { snap, error ->
                if (error != null || snap == null || !snap.exists()) return@addSnapshotListener
                val requested = snap.getBoolean(StreamSignaling.FIELD_REQUEST) == true
                if (!requested || CameraStreamService.isRunning) return@addSnapshotListener

                val mode = snap.getString(StreamSignaling.FIELD_REQUEST_MODE) ?: StreamSignaling.MODE_CAMERA
                triggerAutoStream(mode)
            }
    }

    private fun triggerAutoStream(mode: String) {
        if (CameraStreamService.isRunning) return

        if (mode == StreamSignaling.MODE_AUDIO && hasMediaPermission(audioOnly = true)) {
            try {
                CameraStreamService.startAudio(this, familyId)
            } catch (e: Exception) {
                Log.w(TAG, "Doğrudan ses servisi başlatılamadı", e)
            }
        } else if (mode == StreamSignaling.MODE_CAMERA && hasMediaPermission(audioOnly = false)) {
            try {
                CameraStreamService.startCamera(this, familyId)
            } catch (e: Exception) {
                Log.w(TAG, "Doğrudan kamera servisi başlatılamadı", e)
            }
        }

        handler.postDelayed({
            if (!CameraStreamService.isRunning) {
                val streamIntent = Intent(this, CameraModeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId)
                    putExtra(CameraModeActivity.EXTRA_AUTO_LAUNCHED, true)
                }
                startActivity(streamIntent)
            }
        }, 350L)
    }

    private fun playLoudAlarm() {
        try {
            stopLoudAlarm()
            val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val ringtone = RingtoneManager.getRingtone(this, alarmUri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ringtone.isLooping = true
            }
            ringtone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            ringtone.play()
            activeRingtone = ringtone
            handler.postDelayed({ stopLoudAlarm() }, 30_000L)
        } catch (e: Exception) {
            Log.e(TAG, "Alarm çalınamadı", e)
        }
    }

    private fun stopLoudAlarm() {
        try {
            activeRingtone?.stop()
            activeRingtone = null
        } catch (_: Exception) { }
    }

    @SuppressLint("MissingPermission")
    private fun requestOneLocation() {
        if (!hasLocationPermission()) return
        if (!::fusedLocationClient.isInitialized) {
            fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        }
        try {
            fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { location -> if (location != null) publishLocation(location, forceHistory = true) }
        } catch (_: SecurityException) { }
    }

    private fun getBatteryStatus(): Pair<Int, Boolean> {
        return try {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            pct to charging
        } catch (_: Exception) {
            -1 to false
        }
    }

    private fun publishLocation(location: Location, forceHistory: Boolean) {
        val now = System.currentTimeMillis()
        val (batteryPct, isCharging) = getBatteryStatus()
        val speedKmh = if (location.hasSpeed()) (location.speed * 3.6f).toInt() else 0

        val data = hashMapOf(
            "lat" to location.latitude,
            "lng" to location.longitude,
            "accuracy" to location.accuracy.toInt(),
            "speedKmh" to speedKmh,
            "batteryLevel" to batteryPct,
            "isCharging" to isCharging,
            "timestamp" to now
        )
        db.collection("families").document(familyId)
            .collection("live_location").document("current").set(data)

        // Konum Geçmişi Listesine (Rota Takibi) Kayıt:
        // İlk konumda, manuel anlık istekte, 5 dakika geçtiğinde veya cihaz >40m hareket ettiğinde kaydet
        val prevLoc = lastHistoryLocation
        val movedMeters = if (prevLoc != null) location.distanceTo(prevLoc) else Float.MAX_VALUE
        val elapsedMs = now - lastHistoryTime

        if (forceHistory || prevLoc == null || elapsedMs >= 5 * 60 * 1000L || movedMeters >= 40f) {
            lastHistoryLocation = location
            lastHistoryTime = now
            val dateKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))
            val timeFormatted = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))
            db.collection("families").document(familyId)
                .collection("location_history")
                .add(
                    mapOf(
                        "lat" to location.latitude,
                        "lng" to location.longitude,
                        "accuracy" to location.accuracy.toInt(),
                        "speedKmh" to speedKmh,
                        "batteryLevel" to batteryPct,
                        "dateKey" to dateKey,
                        "timeLabel" to timeFormatted,
                        "timestamp" to now,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                )
        }

        // Güvenli Bölge (Geofence) kontrolü
        val sLat = safeLat
        val sLng = safeLng
        if (sLat != null && sLng != null && safeRadiusMeters > 0f) {
            val results = FloatArray(1)
            Location.distanceBetween(location.latitude, location.longitude, sLat, sLng, results)
            val inside = results[0] <= safeRadiusMeters
            if (wasInsideSafeZone != null && wasInsideSafeZone != inside) {
                val statusText = if (inside) "Çocuk güvenli bölgeye GİRDİ" else "UYARI: Çocuk güvenli bölgeden ÇIKTI"
                db.collection("families").document(familyId)
                    .collection("geofence_events")
                    .add(
                        mapOf(
                            "inside" to inside,
                            "message" to statusText,
                            "distanceMeters" to results[0].toInt(),
                            "timestamp" to now,
                            "createdAt" to FieldValue.serverTimestamp()
                        )
                    )
            }
            wasInsideSafeZone = inside
        }
    }

    override fun onDestroy() {
        stopLoudAlarm()
        handler.removeCallbacks(usageRunnable)
        commandListener?.remove()
        streamRequestListener?.remove()
        geofenceListener?.remove()
        locationCallback?.let { if (::fusedLocationClient.isInitialized) fusedLocationClient.removeLocationUpdates(it) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private companion object {
        const val TAG = "ProtectionService"
    }
}
