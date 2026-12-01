package com.ailepusulasi.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ailepusulasi.app.stream.CameraModeActivity
import com.ailepusulasi.app.stream.StreamSignaling
import com.ailepusulasi.app.stream.ViewerActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Ebeveyn ve Çocuk cihazı yönetim merkezi (Material Design 3 Kart Arayüzü):
 * - Canlı Cihaz Durumu, Pil Seviyesi & Anlık Konum
 * - Günlük Konum Geçmişi Listesi & Rota Takibi
 * - Güvenli Bölge (Geofence) Giriş/Çıkış Takibi
 * - Canlı Kamera, Tek Yönlü Ortam Dinleme ve Ekran Yansıtma
 * - Saatlik Kullanım Planlaması (Okul / Uyku Saati Zamanlayıcı)
 * - Günlük Ekran Süresi, Uygulama Engelleme ve Uzaktan Cihaz Kilidi
 * - Bildirim Senkronizasyonu ve Yüksek Sesli Telefon Bulma Alarmı
 */
class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("aile_pusulasi", Context.MODE_PRIVATE) }
    private val auth by lazy { FirebaseAuth.getInstance() }
    private val db by lazy { FirebaseFirestore.getInstance() }

    private var familyListener: ListenerRegistration? = null
    private var locationListener: ListenerRegistration? = null
    private var locationHistoryListener: ListenerRegistration? = null
    private var usageListener: ListenerRegistration? = null
    private var notifListener: ListenerRegistration? = null
    private var geofenceEventListener: ListenerRegistration? = null
    private var scheduleListener: ListenerRegistration? = null

    private var lastKnownLat: Double? = null
    private var lastKnownLng: Double? = null
    private var historyPoints: List<Pair<Double, Double>> = emptyList()

    // Material 3 Renk Paleti
    private val colorBg = Color.parseColor("#F4F7FB")
    private val colorPrimary = Color.parseColor("#1E4E8C")
    private val colorPrimarySoft = Color.parseColor("#E8F0FE")
    private val colorTeal = Color.parseColor("#006A60")
    private val colorTealSoft = Color.parseColor("#E0F2F1")
    private val colorDanger = Color.parseColor("#B3261E")
    private val colorDangerSoft = Color.parseColor("#FDECEA")
    private val colorWarning = Color.parseColor("#B25E02")
    private val colorWarningSoft = Color.parseColor("#FEF3C7")
    private val colorCardBg = Color.WHITE
    private val colorStroke = Color.parseColor("#E2E8F0")
    private val colorTextPrimary = Color.parseColor("#0F172A")
    private val colorTextSecondary = Color.parseColor("#475569")

    private val root by lazy {
        ScrollView(this).apply {
            setBackgroundColor(colorBg)
            isFillViewport = true
        }
    }
    private val container by lazy {
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(36))
        }
    }

    private val requestCorePermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val fineGranted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (fineGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                toast("Arka plan konumu için Ayarlar'da Konum iznini 'Her zaman izin ver' seçin.")
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
                continueChildSetup()
            } else {
                requestBackgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        } else {
            continueChildSetup()
        }
    }

    private val requestBackgroundLocation = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { continueChildSetup() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(root)
        root.addView(container)

        val role = prefs.getString("role", null)
        val familyId = prefs.getString("familyId", null)

        when {
            role == "parent" && familyId != null -> showParentDashboard(familyId)
            role == "child" && familyId != null -> {
                ContextCompat.startForegroundService(
                    this,
                    Intent(this, ProtectionService::class.java).putExtra("familyId", familyId)
                )
                showChildStatus(familyId)
            }
            else -> showRoleSelection()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        clearListeners()
    }

    private fun clearListeners() {
        familyListener?.remove()
        locationListener?.remove()
        locationHistoryListener?.remove()
        usageListener?.remove()
        notifListener?.remove()
        geofenceEventListener?.remove()
        scheduleListener?.remove()
    }

    // ---------------------------------------------------------------------
    // Rol Seçimi
    // ---------------------------------------------------------------------

    private fun showRoleSelection() {
        clearListeners()
        container.removeAllViews()

        container.addView(createHeaderBanner(
            badge = "AİLE GÜVENLİK PLATFORMU",
            title = "Aile Pusulası",
            subtitle = "Canlı konum, rota geçmişi, zamanlayıcı ve anlık ortam bağlantısı için cihaz rolünü seçin."
        ))

        addCardSection {
            addView(badgeChip("YÖNETİCİ PANELİ", colorPrimary, colorPrimarySoft))
            addView(cardTitle("Ebeveyn Cihazı"))
            addView(cardBody("Çocuğun konum geçmişini izleyin, saatlik uygulama kuralları belirleyin ve canlı kamera/sese bağlanın."))
            addView(primaryButton("Ebeveyn Olarak Devam Et", colorPrimary) { startParentSetup() })
        }

        addCardSection {
            addView(badgeChip("KORUNAN CİHAZ", colorTeal, colorTealSoft))
            addView(cardTitle("Çocuk Cihazı"))
            addView(cardBody("Ebeveyninizin oluşturduğu 6 haneli aile koduyla eşleştirerek koruma servislerini başlatın."))
            addView(primaryButton("Çocuk Cihazını Kur", colorTeal) { startChildSetup() })
        }
    }

    // ---------------------------------------------------------------------
    // Ebeveyn Akışı
    // ---------------------------------------------------------------------

    private fun startParentSetup() {
        ensureSignedIn { uid ->
            val code = generateSixDigitCode()
            val familyRef = db.collection("families").document(code)
            familyRef.set(
                mapOf(
                    "parentUid" to uid,
                    "childUid" to null,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).addOnSuccessListener {
                prefs.edit().putString("role", "parent").putString("familyId", code).apply()
                showPairingWait(code)
            }.addOnFailureListener {
                toast("Aile kaydı oluşturulamadı: ${it.message}")
            }
        }
    }

    private fun showPairingWait(familyId: String) {
        container.removeAllViews()
        container.addView(createHeaderBanner(
            badge = "CİHAZ EŞLEŞTİRME",
            title = "Eşleştirme Kodu",
            subtitle = "Çocuğun cihazındaki uygulamaya aşağıdaki 6 haneli kodu girin."
        ))

        addCardSection {
            addView(TextView(this@MainActivity).apply {
                text = familyId
                textSize = 40f
                setTextColor(colorPrimary)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                letterSpacing = 0.15f
                setPadding(0, dp(16), 0, dp(16))
            })
            addView(TextView(this@MainActivity).apply {
                text = "Çocuk cihazından onay bekleniyor…"
                textSize = 14f
                setTextColor(colorTextSecondary)
                gravity = Gravity.CENTER
            })
        }

        familyListener?.remove()
        familyListener = db.collection("families").document(familyId)
            .addSnapshotListener { snap, _ ->
                val childUid = snap?.getString("childUid")
                if (childUid != null) {
                    showParentDashboard(familyId)
                }
            }
    }

    private fun showParentDashboard(familyId: String) {
        clearListeners()
        container.removeAllViews()

        container.addView(createHeaderBanner(
            badge = "AKTİF AİLE KODU: $familyId",
            title = "Ebeveyn Kontrol Merkezi",
            subtitle = "Çocuk cihazının canlı durumu, rota geçmişi ve zamanlama kuralları anlık senkronize ediliyor."
        ))

        // KART 1: CİHAZ DURUMU, PİL & CANLI KONUM
        val statusBadge = badgeChip("DURUM BEKLENİYOR", colorPrimary, colorPrimarySoft)
        val batteryText = infoRowText("Pil Durumu: ölçülüyor…")
        val locationText = infoRowText("Koordinat: konum bekleniyor…")
        val geofenceStatusText = infoRowText("Güvenli Bölge: henüz tanımlanmadı")
        val radiusInput = outlinedInput("Güvenli bölge yarıçapı (metre, ör. 300)", InputType.TYPE_CLASS_NUMBER)

        addCardSection {
            addView(statusBadge)
            addView(cardTitle("Cihaz Durumu & Canlı Konum"))
            addView(batteryText)
            addView(locationText)
            addView(geofenceStatusText)
            addView(space(8))
            addView(primaryButton("Anlık Konum Güncelle", colorPrimary) {
                db.collection("families").document(familyId).collection("commands")
                    .document("latest").set(
                        mapOf(
                            "action" to "REQUEST_LOCATION_NOW",
                            "requestedAt" to FieldValue.serverTimestamp()
                        )
                    )
                toast("Anlık konum isteği gönderildi")
            })
            addView(space(8))
            addView(outlinedButton("Son Konumu Haritada Aç", colorPrimary) {
                val lat = lastKnownLat
                val lng = lastKnownLng
                if (lat != null && lng != null) {
                    val uri = Uri.parse("geo:$lat,$lng?q=$lat,$lng(Çocuk Cihazı)")
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                } else {
                    toast("Henüz konum verisi alınmadı")
                }
            })
            addView(space(10))
            addView(radiusInput.first)
            addView(space(6))
            addView(tonalButton("Mevcut Konumu Güvenli Bölge Yap", colorTeal, colorTealSoft) {
                val lat = lastKnownLat
                val lng = lastKnownLng
                val radius = radiusInput.second.text.toString().trim().toDoubleOrNull() ?: 300.0
                if (lat != null && lng != null) {
                    db.collection("families").document(familyId)
                        .collection("controls").document("geofence")
                        .set(mapOf("lat" to lat, "lng" to lng, "radiusMeters" to radius))
                    toast("Güvenli bölge kaydedildi (${radius.toInt()} m)")
                } else {
                    toast("Önce çocuğun konumu alınmalı")
                }
            })
        }

        // KART 2: KONUM GEÇMİŞİ LİSTESİ & ROTA TAKİBİ
        val historyListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val historySummaryText = infoRowText("Bugünkü rota noktaları yükleniyor…")

        addCardSection {
            addView(badgeChip("ROTA & HAREKET KAYDI", colorTeal, colorTealSoft))
            addView(cardTitle("Konum Geçmişi Listesi"))
            addView(cardBody("Gün boyunca kaydedilen konum koordinatları zaman damgası, hız ve pil bilgisiyle listelenir."))
            addView(historySummaryText)
            addView(space(6))
            addView(historyListContainer)
            addView(space(8))
            addView(outlinedButton("Rota Başlangıç → Son Noktayı Haritada Çiz", colorTeal) {
                if (historyPoints.size >= 2) {
                    val end = historyPoints.first()
                    val start = historyPoints.last()
                    val url = "https://www.google.com/maps/dir/?api=1&origin=${start.first},${start.second}&destination=${end.first},${end.second}&travelmode=walking"
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } else if (historyPoints.size == 1) {
                    val pt = historyPoints.first()
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${pt.first},${pt.second}?q=${pt.first},${pt.second}")))
                } else {
                    toast("Haritada çizilecek geçmiş konum kaydı henüz yok")
                }
            })
        }

        // KART 3: CANLI KAMERA, ORTAM SESİ & EKRAN YANSITMA
        addCardSection {
            addView(badgeChip("OTOMATİK CANLI BAĞLANTI", colorPrimary, colorPrimarySoft))
            addView(cardTitle("Canlı Kamera, Ses & Ekran"))
            addView(cardBody("Çocuk cihazında izinler verildiyse kamera ve mikrofon onay beklemeden otomatik bağlanır."))
            addView(primaryButton("Canlı Kamerayı İzle", colorPrimary) {
                startActivity(
                    Intent(this@MainActivity, ViewerActivity::class.java)
                        .putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId)
                )
            })
            addView(space(8))
            addView(tonalButton("Tek Yönlü Ortam Dinleme (Ses)", colorPrimary, colorPrimarySoft) {
                startActivity(
                    Intent(this@MainActivity, ViewerActivity::class.java)
                        .putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId)
                        .putExtra(StreamSignaling.EXTRA_STREAM_MODE, StreamSignaling.MODE_AUDIO)
                )
            })
            addView(space(8))
            addView(outlinedButton("Canlı Ekran Yansıtma", colorPrimary) {
                startActivity(
                    Intent(this@MainActivity, ViewerActivity::class.java)
                        .putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId)
                        .putExtra(StreamSignaling.EXTRA_STREAM_MODE, StreamSignaling.MODE_SCREEN)
                )
            })
        }

        // KART 4: SAATLİK KULLANIM PLANLAMASI (ZAMANLAYICI / OKUL & UYKU SAATİ)
        val scheduleSwitch = MaterialSwitch(this).apply {
            text = "Zamanlayıcı Kuralı Aktif"
            textSize = 15f
            setTextColor(colorTextPrimary)
            typeface = Typeface.DEFAULT_BOLD
        }
        val weekdaysSwitch = MaterialSwitch(this).apply {
            text = "Sadece Hafta İçi (Pazartesi - Cuma)"
            textSize = 14f
            setTextColor(colorTextSecondary)
        }
        val scheduleLabelInput = outlinedInput("Kural adı (ör. Uyku Saati / Okul Vakti)", InputType.TYPE_CLASS_TEXT)
        scheduleLabelInput.second.setText("Uyku / Ders Saati")
        val startTimeInput = outlinedInput("Başlangıç saati (SS:DD, ör. 20:00)", InputType.TYPE_CLASS_TEXT)
        startTimeInput.second.setText("20:00")
        val endTimeInput = outlinedInput("Bitiş saati (SS:DD, ör. 07:00)", InputType.TYPE_CLASS_TEXT)
        endTimeInput.second.setText("07:00")
        val schedulePackagesInput = outlinedInput("Kısıtlanacak paketler (boş = tüm uygulamalar)", InputType.TYPE_CLASS_TEXT)
        val scheduleStatusText = infoRowText("Mevcut plan: yükleniyor…")

        addCardSection {
            addView(badgeChip("SAATLİK KULLANIM PLANLAYICI", colorWarning, colorWarningSoft))
            addView(cardTitle("Okul & Uyku Saati Zamanlayıcı"))
            addView(cardBody("Belirlediğiniz saat aralığında (ör. 20:00 - 07:00) seçili veya tüm uygulamalar otomatik kısıtlanır."))
            addView(scheduleStatusText)
            addView(space(6))
            addView(scheduleSwitch)
            addView(weekdaysSwitch)
            addView(space(6))
            addView(scheduleLabelInput.first)
            addView(space(6))
            addView(startTimeInput.first)
            addView(space(6))
            addView(endTimeInput.first)
            addView(space(6))
            addView(schedulePackagesInput.first)
            addView(space(8))
            addView(primaryButton("Saatlik Planlamayı Kaydet", colorWarning) {
                val startParsed = parseHourMinute(startTimeInput.second.text.toString().trim())
                val endParsed = parseHourMinute(endTimeInput.second.text.toString().trim())
                if (startParsed == null || endParsed == null) {
                    toast("Saat formatı SS:DD olmalıdır (ör. 20:00)")
                    return@primaryButton
                }
                val label = scheduleLabelInput.second.text.toString().trim().ifEmpty { "Uyku / Ders Saati" }
                val pkgList = schedulePackagesInput.second.text.toString()
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }

                db.collection("families").document(familyId)
                    .collection("controls").document("schedule_rules")
                    .set(
                        mapOf(
                            "enabled" to scheduleSwitch.isChecked,
                            "label" to label,
                            "startHour" to startParsed.first,
                            "startMinute" to startParsed.second,
                            "endHour" to endParsed.first,
                            "endMinute" to endParsed.second,
                            "weekdaysOnly" to weekdaysSwitch.isChecked,
                            "packages" to pkgList,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                toast("Saatlik kullanım planı güncellendi")
            })
        }

        // KART 5: EKRAN SÜRESİ, UYGULAMA ENGELLEME & CİHAZ KİLİDİ
        val usageText = infoRowText("Bugünkü ekran süresi: yükleniyor…")
        val limitInput = outlinedInput("Günlük toplam süre sınırı (dakika, 0 = limitsiz)", InputType.TYPE_CLASS_NUMBER)
        val blockedAppsInput = outlinedInput("Engellenecek paket adı (ör. com.instagram.android)", InputType.TYPE_CLASS_TEXT)

        addCardSection {
            addView(badgeChip("SÜRE & ERİŞİM KONTROLÜ", colorPrimary, colorPrimarySoft))
            addView(cardTitle("Ekran Süresi & Uygulama Kilidi"))
            addView(usageText)
            addView(space(8))
            addView(limitInput.first)
            addView(space(6))
            addView(primaryButton("Günlük Süre Sınırını Kaydet", colorPrimary) {
                val mins = limitInput.second.text.toString().trim().toLongOrNull() ?: 0L
                db.collection("families").document(familyId)
                    .collection("controls").document("screen_limits")
                    .set(mapOf("dailyLimitMinutes" to mins), SetOptions.merge())
                toast(if (mins > 0) "Günlük sınır: $mins dk" else "Süre sınırı kaldırıldı")
            })
            addView(space(10))
            addView(blockedAppsInput.first)
            addView(space(6))
            addView(tonalButton("Uygulamayı Engelle", colorDanger, colorDangerSoft) {
                val pkg = blockedAppsInput.second.text.toString().trim()
                if (pkg.isNotEmpty()) {
                    db.collection("families").document(familyId)
                        .collection("controls").document("block_list")
                        .set(mapOf("packages" to FieldValue.arrayUnion(pkg)), SetOptions.merge())
                    blockedAppsInput.second.setText("")
                    toast("Engellendi: $pkg")
                }
            })
            addView(space(6))
            addView(outlinedButton("Uygulama Engelini Kaldır", colorPrimary) {
                val pkg = blockedAppsInput.second.text.toString().trim()
                if (pkg.isNotEmpty()) {
                    db.collection("families").document(familyId)
                        .collection("controls").document("block_list")
                        .set(mapOf("packages" to FieldValue.arrayRemove(pkg)), SetOptions.merge())
                    blockedAppsInput.second.setText("")
                    toast("Engel kaldırıldı: $pkg")
                }
            })
            addView(space(12))
            addView(primaryButton("Cihazı Şimdi Kilitle", colorDanger) {
                db.collection("families").document(familyId)
                    .collection("controls").document("screen_limits")
                    .set(mapOf("deviceLocked" to true), SetOptions.merge())
                toast("Çocuk cihazı uzaktan kilitlendi")
            })
            addView(space(6))
            addView(outlinedButton("Cihaz Kilidini Aç", colorTeal) {
                db.collection("families").document(familyId)
                    .collection("controls").document("screen_limits")
                    .set(mapOf("deviceLocked" to false), SetOptions.merge())
                toast("Cihaz kilidi açıldı")
            })
        }

        // KART 6: ACİL TELEFON BULMA ALARMI & SON BİLDİRİMLER
        val notificationsText = infoRowText("Son bildirimler: yükleniyor…")
        addCardSection {
            addView(badgeChip("ACİL DURUM & BİLDİRİMLER", colorDanger, colorDangerSoft))
            addView(cardTitle("Telefon Bulma Alarmı & Bildirimler"))
            addView(cardBody("Cihaz sessizde olsa dahi yüksek sesli alarm çaldırabilir ve son gelen bildirimleri takip edebilirsiniz."))
            addView(primaryButton("Yüksek Sesle Alarm Çaldır", colorDanger) {
                db.collection("families").document(familyId).collection("commands")
                    .document("latest").set(
                        mapOf("action" to "RING_ALARM", "requestedAt" to FieldValue.serverTimestamp())
                    )
                toast("Çocuk cihazında alarm başlatıldı")
            })
            addView(space(6))
            addView(outlinedButton("Alarmı Sustur", colorTextSecondary) {
                db.collection("families").document(familyId).collection("commands")
                    .document("latest").set(
                        mapOf("action" to "STOP_ALARM", "requestedAt" to FieldValue.serverTimestamp())
                    )
                toast("Alarm durdurma komutu gönderildi")
            })
            addView(space(12))
            addView(TextView(this@MainActivity).apply {
                text = "Son Bildirim Akışı"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(colorTextPrimary)
                setPadding(0, dp(4), 0, dp(6))
            })
            addView(notificationsText)
        }

        // --- Firestore Canlı Dinleyiciler ---
        locationListener = db.collection("families").document(familyId)
            .collection("live_location").document("current")
            .addSnapshotListener { snap, _ ->
                if (snap != null && snap.exists()) {
                    val lat = snap.getDouble("lat")
                    val lng = snap.getDouble("lng")
                    lastKnownLat = lat
                    lastKnownLng = lng
                    val ts = snap.getLong("timestamp") ?: 0L
                    val bat = snap.getLong("batteryLevel")?.toInt() ?: -1
                    val charging = snap.getBoolean("isCharging") == true
                    val speed = snap.getLong("speedKmh")?.toInt() ?: 0
                    val updated = if (ts > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(ts)) else ""

                    statusBadge.text = "ÇEVRİMİÇİ • SON VERİ: $updated"
                    batteryText.text = if (bat >= 0) {
                        "Pil Seviyesi: %$bat ${if (charging) "(Şarj Oluyor)" else ""} • Hız: $speed km/s"
                    } else {
                        "Pil Seviyesi: bekleniyor…"
                    }
                    locationText.text = "Koordinat: %.5f, %.5f".format(Locale.US, lat ?: 0.0, lng ?: 0.0)
                } else {
                    locationText.text = "Henüz konum paylaşılmadı"
                }
            }

        // Günlük Konum Geçmişi Listesi Dinleyicisi
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        locationHistoryListener = db.collection("families").document(familyId)
            .collection("location_history")
            .whereEqualTo("dateKey", todayStr)
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(25)
            .addSnapshotListener { snap, _ ->
                val docs = snap?.documents.orEmpty()
                historyListContainer.removeAllViews()
                if (docs.isEmpty()) {
                    historySummaryText.text = "Bugün için henüz rota kaydı oluşmadı."
                    historyPoints = emptyList()
                } else {
                    historySummaryText.text = "Bugün kaydedilen nokta sayısı: ${docs.size}"
                    val pts = mutableListOf<Pair<Double, Double>>()
                    docs.forEachIndexed { index, doc ->
                        val lat = doc.getDouble("lat") ?: return@forEachIndexed
                        val lng = doc.getDouble("lng") ?: return@forEachIndexed
                        val ts = doc.getLong("timestamp") ?: 0L
                        val bat = doc.getLong("batteryLevel")?.toInt() ?: -1
                        val speed = doc.getLong("speedKmh")?.toInt() ?: 0
                        val timeStr = doc.getString("timeLabel")
                            ?: if (ts > 0) SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ts)) else "--:--"
                        pts.add(lat to lng)

                        val row = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            setBackgroundColor(if (index % 2 == 0) Color.parseColor("#F8FAFC") else Color.WHITE)
                        }
                        val infoCol = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        infoCol.addView(TextView(this@MainActivity).apply {
                            text = "$timeStr  •  %.5f, %.5f".format(Locale.US, lat, lng)
                            textSize = 13f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(colorTextPrimary)
                        })
                        infoCol.addView(TextView(this@MainActivity).apply {
                            val batLabel = if (bat >= 0) "Pil: %$bat" else ""
                            text = "Hız: $speed km/s  $batLabel".trim()
                            textSize = 12f
                            setTextColor(colorTextSecondary)
                        })
                        val mapBtn = MaterialButton(this@MainActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                            text = "Harita"
                            textSize = 12f
                            setTextColor(colorTeal)
                            strokeColor = ColorStateList.valueOf(colorTeal)
                            setOnClickListener {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lng?q=$lat,$lng($timeStr)")))
                            }
                        }
                        row.addView(infoCol)
                        row.addView(mapBtn)
                        historyListContainer.addView(row)
                    }
                    historyPoints = pts
                }
            }

        // Saatlik Planlama Dinleyicisi
        scheduleListener = db.collection("families").document(familyId)
            .collection("controls").document("schedule_rules")
            .addSnapshotListener { snap, _ ->
                if (snap != null && snap.exists()) {
                    val enabled = snap.getBoolean("enabled") == true
                    val label = snap.getString("label") ?: "Uyku / Ders Saati"
                    val sh = (snap.getLong("startHour") ?: 20L).toInt()
                    val sm = (snap.getLong("startMinute") ?: 0L).toInt()
                    val eh = (snap.getLong("endHour") ?: 7L).toInt()
                    val em = (snap.getLong("endMinute") ?: 0L).toInt()
                    val weekdays = snap.getBoolean("weekdaysOnly") == true
                    @Suppress("UNCHECKED_CAST")
                    val pkgs = snap.get("packages") as? List<String> ?: emptyList()

                    scheduleSwitch.isChecked = enabled
                    weekdaysSwitch.isChecked = weekdays
                    scheduleLabelInput.second.setText(label)
                    startTimeInput.second.setText("%02d:%02d".format(sh, sm))
                    endTimeInput.second.setText("%02d:%02d".format(eh, em))
                    if (pkgs.isNotEmpty()) {
                        schedulePackagesInput.second.setText(pkgs.joinToString(", "))
                    }
                    val stateStr = if (enabled) "AKTİF" else "PASİF"
                    val daysStr = if (weekdays) "Hafta içi" else "Her gün"
                    scheduleStatusText.text = "Durum: $stateStr • $label (%02d:%02d - %02d:%02d, $daysStr)".format(sh, sm, eh, em)
                } else {
                    scheduleStatusText.text = "Henüz saatlik kısıtlama kuralı tanımlanmadı."
                }
            }

        geofenceEventListener = db.collection("families").document(familyId)
            .collection("geofence_events")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(1)
            .addSnapshotListener { snap, _ ->
                val doc = snap?.documents?.firstOrNull()
                if (doc != null) {
                    val msg = doc.getString("message") ?: ""
                    val ts = doc.getLong("timestamp") ?: 0L
                    val timeStr = if (ts > 0) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ts)) else ""
                    geofenceStatusText.text = "Bölge Uyarısı ($timeStr): $msg"
                }
            }

        usageListener = db.collection("families").document(familyId)
            .collection("usage_stats").document(todayKey())
            .addSnapshotListener { snap, _ ->
                val data = snap?.data
                if (data != null && data.isNotEmpty()) {
                    val sorted = data.entries
                        .filter { it.value is Number }
                        .sortedByDescending { (it.value as Number).toLong() }
                        .take(8)
                    usageText.text = sorted.joinToString("
") { (pkg, minutes) -> "• $pkg: $minutes dk" }
                } else {
                    usageText.text = "Bugün için henüz kullanım verisi yok"
                }
            }

        notifListener = db.collection("families").document(familyId)
            .collection("notifications")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(10)
            .addSnapshotListener { snap, _ ->
                val docs = snap?.documents.orEmpty()
                if (docs.isEmpty()) {
                    notificationsText.text = "Henüz bildirim kaydedilmedi"
                } else {
                    notificationsText.text = docs.joinToString("

") { d ->
                        val app = d.getString("appName") ?: ""
                        val title = d.getString("title") ?: ""
                        val body = d.getString("text") ?: ""
                        "[$app] $title: $body"
                    }
                }
            }
    }

    // ---------------------------------------------------------------------
    // Çocuk Akışı
    // ---------------------------------------------------------------------

    private fun startChildSetup() {
        container.removeAllViews()
        container.addView(createHeaderBanner(
            badge = "CİHAZ EŞLEŞTİRME",
            title = "Çocuk Cihazı Kurulumu",
            subtitle = "Ebeveyn cihazında oluşturulan 6 haneli aile kodunu girerek bağlantıyı başlatın."
        ))

        val codeInput = outlinedInput("6 haneli aile kodu (ör. 123456)", InputType.TYPE_CLASS_NUMBER)
        addCardSection {
            addView(cardTitle("Aile Kodu ile Eşleştir"))
            addView(codeInput.first)
            addView(space(12))
            addView(primaryButton("Cihazı Eşleştir", colorTeal) {
                val code = codeInput.second.text.toString().trim()
                if (code.length == 6) pairChild(code) else toast("6 haneli kodu girin")
            })
        }
    }

    private fun pairChild(code: String) {
        ensureSignedIn { uid ->
            val ref = db.collection("families").document(code)
            ref.get().addOnSuccessListener { snap ->
                if (!snap.exists()) {
                    toast("Kod bulunamadı")
                    return@addOnSuccessListener
                }
                if (snap.getString("childUid") != null) {
                    toast("Bu kod zaten kullanılmış")
                    return@addOnSuccessListener
                }
                ref.update(
                    mapOf(
                        "childUid" to uid,
                        "pairedAt" to FieldValue.serverTimestamp()
                    )
                ).addOnSuccessListener {
                    prefs.edit().putString("role", "child").putString("familyId", code).apply()
                    requestChildPermissions()
                }.addOnFailureListener {
                    toast("Eşleştirme başarısız: ${it.message}")
                }
            }
        }
    }

    private fun requestChildPermissions() {
        container.removeAllViews()
        container.addView(createHeaderBanner(
            badge = "ADIM 1 / 2",
            title = "Temel Cihaz İzinleri",
            subtitle = "Konum takibi, rota geçmişi ve otomatik kamera/mikrofon bağlantısı için izinleri onaylayın."
        ))

        addCardSection {
            addView(cardTitle("Konum, Kamera ve Mikrofon"))
            addView(cardBody("Bu izinler verildiğinde ebeveyn bağlandığında onay penceresi açılmadan doğrudan yayın başlatılır."))
            addView(primaryButton("Tüm Temel İzinleri Ver", colorTeal) {
                val perms = buildList {
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                    add(Manifest.permission.CAMERA)
                    add(Manifest.permission.RECORD_AUDIO)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }.toTypedArray()
                requestCorePermissions.launch(perms)
            })
        }
    }

    private fun continueChildSetup() {
        container.removeAllViews()
        container.addView(createHeaderBanner(
            badge = "ADIM 2 / 2",
            title = "Sistem İzinleri",
            subtitle = "Arka plan korumasının kesintisiz çalışması için aşağıdaki sistem ayarlarını etkinleştirin."
        ))

        addCardSection {
            addView(cardTitle("Gerekli Sistem Yetkileri"))
            addView(outlinedButton("1. Kullanım Erişimi (Ekran Süresi)", colorPrimary) {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            })
            addView(space(8))
            addView(outlinedButton("2. Erişilebilirlik (Zamanlayıcı & Uygulama Kilidi)", colorPrimary) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            })
            addView(space(8))
            addView(outlinedButton("3. Bildirim Erişimi (Bildirim Senkronizasyonu)", colorPrimary) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            })
            addView(space(8))
            addView(outlinedButton("4. Üstte Gösterme (Otomatik Kamera Başlatma)", colorPrimary) {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } else {
                    toast("Üstte gösterme izni zaten açık")
                }
            })
            addView(space(8))
            addView(outlinedButton("5. Pil Optimizasyonu Muafiyeti", colorPrimary) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            })
            addView(space(14))
            addView(primaryButton("Kurulumu Tamamla ve Başlat", colorTeal) {
                val familyId = prefs.getString("familyId", null) ?: return@primaryButton
                ContextCompat.startForegroundService(
                    this@MainActivity,
                    Intent(this@MainActivity, ProtectionService::class.java).putExtra("familyId", familyId)
                )
                showChildStatus(familyId)
            })
        }
    }

    private fun showChildStatus(familyId: String) {
        container.removeAllViews()
        val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        container.addView(createHeaderBanner(
            badge = "KORUMA AKTİF • KOD: $familyId",
            title = "Aile Pusulası Çalışıyor",
            subtitle = "Konum, rota geçmişi, zamanlayıcı ve canlı bağlantı servisleri arka planda aktif."
        ))

        addCardSection {
            addView(badgeChip(
                if (hasCam && hasMic) "KAMERA & MİKROFON HAZIR" else "İZİN EKSİK",
                if (hasCam && hasMic) colorTeal else colorDanger,
                if (hasCam && hasMic) colorTealSoft else colorDangerSoft
            ))
            addView(cardTitle("Bağlantı ve İzin Durumu"))
            addView(cardBody(
                if (hasCam && hasMic) {
                    "Kamera ve mikrofon izinleri tamamlandı. Ebeveyn bağlandığında yayın onay penceresi açılmadan otomatik başlar."
                } else {
                    "Kamera veya mikrofon izni eksik. Otomatik canlı bağlantı için izinleri tamamlayın."
                }
            ))
            if (!hasCam || !hasMic) {
                addView(primaryButton("Eksik İzinleri Tamamla", colorDanger) {
                    requestChildPermissions()
                })
                addView(space(8))
            }
            addView(outlinedButton("Sistem Ayarlarını Kontrol Et", colorPrimary) {
                continueChildSetup()
            })
            addView(space(8))
            addView(tonalButton("Manuel Yayın Ekranını Aç", colorTeal, colorTealSoft) {
                startActivity(
                    Intent(this@MainActivity, CameraModeActivity::class.java)
                        .putExtra(StreamSignaling.EXTRA_FAMILY_ID, familyId)
                )
            })
        }
    }

    // ---------------------------------------------------------------------
    // Material Design 3 Bileşen Yardımcıları
    // ---------------------------------------------------------------------

    private fun createHeaderBanner(badge: String, title: String, subtitle: String): MaterialCardView {
        val card = MaterialCardView(this).apply {
            radius = dp(20).toFloat()
            cardElevation = dp(2).toFloat()
            setCardBackgroundColor(colorPrimary)
            strokeWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        inner.addView(TextView(this).apply {
            text = badge
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#BFDBFE"))
            letterSpacing = 0.08f
        })
        inner.addView(TextView(this).apply {
            text = title
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, dp(4), 0, dp(6))
        })
        inner.addView(TextView(this).apply {
            text = subtitle
            textSize = 13.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            setLineSpacing(dp(2).toFloat(), 1f)
        })
        card.addView(inner)
        return card
    }

    private fun addCardSection(block: LinearLayout.() -> Unit) {
        val card = MaterialCardView(this).apply {
            radius = dp(18).toFloat()
            cardElevation = dp(1).toFloat()
            setCardBackgroundColor(colorCardBg)
            strokeColor = colorStroke
            strokeWidth = dp(1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        inner.block()
        card.addView(inner)
        container.addView(card)
    }

    private fun badgeChip(label: String, fgColor: Int, bgColor: Int): TextView {
        val drawable = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(bgColor)
        }
        return TextView(this).apply {
            text = label
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(fgColor)
            background = drawable
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
    }

    private fun cardTitle(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(colorTextPrimary)
        setPadding(0, 0, 0, dp(6))
    }

    private fun cardBody(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13.5f
        setTextColor(colorTextSecondary)
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(0, 0, 0, dp(12))
    }

    private fun infoRowText(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13.5f
        setTextColor(colorTextPrimary)
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun outlinedInput(hintText: String, type: Int): Pair<TextInputLayout, TextInputEditText> {
        val til = TextInputLayout(this).apply {
            hint = hintText
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(dp(12).toFloat(), dp(12).toFloat(), dp(12).toFloat(), dp(12).toFloat())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val edit = TextInputEditText(til.context).apply {
            inputType = type
            textSize = 14f
        }
        til.addView(edit)
        return til to edit
    }

    private fun primaryButton(label: String, bgColor: Int, onClick: () -> Unit) =
        MaterialButton(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            cornerRadius = dp(12)
            backgroundTintList = ColorStateList.valueOf(bgColor)
            setTextColor(Color.WHITE)
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }

    private fun tonalButton(label: String, fgColor: Int, bgColor: Int, onClick: () -> Unit) =
        MaterialButton(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            cornerRadius = dp(12)
            backgroundTintList = ColorStateList.valueOf(bgColor)
            setTextColor(fgColor)
            minimumHeight = dp(46)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }

    private fun outlinedButton(label: String, strokeAndTextColor: Int, onClick: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            textSize = 13.5f
            isAllCaps = false
            cornerRadius = dp(12)
            strokeColor = ColorStateList.valueOf(strokeAndTextColor)
            strokeWidth = dp(1)
            setTextColor(strokeAndTextColor)
            minimumHeight = dp(46)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }

    private fun space(heightDp: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun parseHourMinute(raw: String): Pair<Int, Int>? {
        val parts = raw.split(":")
        if (parts.size != 2) return null
        val h = parts[0].trim().toIntOrNull() ?: return null
        val m = parts[1].trim().toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h to m
    }

    private fun ensureSignedIn(onReady: (uid: String) -> Unit) {
        val current = auth.currentUser
        if (current != null) {
            onReady(current.uid)
            return
        }
        auth.signInAnonymously()
            .addOnSuccessListener { result -> result.user?.uid?.let(onReady) }
            .addOnFailureListener { toast("Giriş başarısız: ${it.message}") }
    }

    private fun generateSixDigitCode(): String = (100000..999999).random().toString()

    private fun todayKey(): String {
        val cal = Calendar.getInstance()
        return "%04d%02d%02d".format(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
