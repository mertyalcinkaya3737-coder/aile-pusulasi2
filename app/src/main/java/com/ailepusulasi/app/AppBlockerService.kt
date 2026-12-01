package com.ailepusulasi.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.usage.UsageStatsManager
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import java.util.Calendar

/**
 * Ebeveynin belirlediği kısıtlı uygulamaları, günlük ekran süresi sınırını
 * ve saatlik kullanım planlamasını (Okul / Uyku saatleri zamanlayıcısı) denetler.
 */
class AppBlockerService : AccessibilityService() {

    private var blockedPackages: Set<String> = emptySet()
    private var dailyLimitMinutes: Long = 0L
    private var deviceLocked: Boolean = false

    // Saatlik Kullanım Planlaması (Zamanlayıcı) değişkenleri
    private var scheduleEnabled: Boolean = false
    private var scheduleStartHour: Int = 20
    private var scheduleStartMinute: Int = 0
    private var scheduleEndHour: Int = 7
    private var scheduleEndMinute: Int = 0
    private var scheduleWeekdaysOnly: Boolean = false
    private var scheduleLabel: String = "Uyku / Ders Saati"
    private var scheduleTargetPackages: Set<String> = emptySet() // Boşsa tüm uygulamaları kısıtlar

    private var blockListener: ListenerRegistration? = null
    private var limitListener: ListenerRegistration? = null
    private var scheduleListener: ListenerRegistration? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            notificationTimeout = 200
        }

        val prefs = getSharedPreferences("aile_pusulasi", MODE_PRIVATE)
        val familyId = prefs.getString("familyId", null) ?: return
        val db = FirebaseFirestore.getInstance()

        blockListener = db.collection("families").document(familyId)
            .collection("controls").document("block_list")
            .addSnapshotListener { snap, _ ->
                @Suppress("UNCHECKED_CAST")
                val list = snap?.get("packages") as? List<String>
                blockedPackages = list?.toSet() ?: emptySet()
            }

        limitListener = db.collection("families").document(familyId)
            .collection("controls").document("screen_limits")
            .addSnapshotListener { snap, _ ->
                dailyLimitMinutes = snap?.getLong("dailyLimitMinutes") ?: 0L
                deviceLocked = snap?.getBoolean("deviceLocked") == true
            }

        scheduleListener = db.collection("families").document(familyId)
            .collection("controls").document("schedule_rules")
            .addSnapshotListener { snap, _ ->
                if (snap != null && snap.exists()) {
                    scheduleEnabled = snap.getBoolean("enabled") == true
                    scheduleStartHour = (snap.getLong("startHour") ?: 20L).toInt()
                    scheduleStartMinute = (snap.getLong("startMinute") ?: 0L).toInt()
                    scheduleEndHour = (snap.getLong("endHour") ?: 7L).toInt()
                    scheduleEndMinute = (snap.getLong("endMinute") ?: 0L).toInt()
                    scheduleWeekdaysOnly = snap.getBoolean("weekdaysOnly") == true
                    scheduleLabel = snap.getString("label") ?: "Uyku / Ders Saati"
                    @Suppress("UNCHECKED_CAST")
                    val targets = snap.get("packages") as? List<String>
                    scheduleTargetPackages = targets?.toSet() ?: emptySet()
                } else {
                    scheduleEnabled = false
                }
            }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (
            pkg == packageName ||
            pkg == "com.android.systemui" ||
            pkg == "com.android.settings" ||
            pkg.contains("launcher") ||
            pkg.contains("dialer") ||
            pkg.contains("contacts") ||
            pkg.contains("emergency")
        ) return

        if (deviceLocked) {
            showBlockScreen(pkg, "Cihaz ebeveyniniz tarafından uzaktan kilitlendi.")
            return
        }

        if (pkg in blockedPackages) {
            showBlockScreen(pkg, "\$pkg uygulaması ebeveyniniz tarafından kısıtlandı.")
            return
        }

        if (scheduleEnabled && isWithinScheduledRestriction()) {
            val isTargeted = scheduleTargetPackages.isEmpty() || pkg in scheduleTargetPackages
            if (isTargeted) {
                val startStr = "%02d:%02d".format(scheduleStartHour, scheduleStartMinute)
                val endStr = "%02d:%02d".format(scheduleEndHour, scheduleEndMinute)
                showBlockScreen(
                    pkg,
                    "$scheduleLabel aktif ($startStr - $endStr). Bu saat aralığında uygulama kullanımı kısıtlıdır."
                )
                return
            }
        }

        if (dailyLimitMinutes > 0 && isDailyLimitExceeded()) {
            showBlockScreen(pkg, "Günlük toplam ekran süresi sınırına ($dailyLimitMinutes dk) ulaşıldı.")
        }
    }

    /**
     * Gece yarısını aşan (ör. 20:00 - 07:00) ve aynı gün içinde kalan (ör. 09:00 - 15:00)
     * zaman aralıklarını hafta içi / tüm gün seçeneğiyle birlikte kontrol eder.
     */
    private fun isWithinScheduledRestriction(): Boolean {
        val now = Calendar.getInstance()
        val currentMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val startMinutes = scheduleStartHour * 60 + scheduleStartMinute
        val endMinutes = scheduleEndHour * 60 + scheduleEndMinute

        if (startMinutes == endMinutes) return false

        val dayOfWeek = now.get(Calendar.DAY_OF_WEEK)

        return if (startMinutes < endMinutes) {
            // Aynı gün içi aralık (ör. 08:30 - 15:30 Okul Saati)
            if (scheduleWeekdaysOnly && (dayOfWeek == Calendar.SATURDAY || dayOfWeek == Calendar.SUNDAY)) {
                return false
            }
            currentMinutes in startMinutes until endMinutes
        } else {
            // Gece yarısını aşan aralık (ör. 20:00 - 07:00 Uyku Saati)
            if (currentMinutes >= startMinutes) {
                // Akşam dilimi (20:00 - 23:59): Bugün hafta içi mi? (Pzt-Cum)
                if (scheduleWeekdaysOnly && (dayOfWeek == Calendar.SATURDAY || dayOfWeek == Calendar.SUNDAY)) {
                    return false
                }
                true
            } else if (currentMinutes < endMinutes) {
                // Sabah dilimi (00:00 - 06:59): Dün akşam hafta içi miydi? (Sal-Cmt sabahı)
                if (scheduleWeekdaysOnly && (dayOfWeek == Calendar.SUNDAY || dayOfWeek == Calendar.MONDAY)) {
                    return false
                }
                true
            } else {
                false
            }
        }
    }

    private fun isDailyLimitExceeded(): Boolean {
        return try {
            val usm = getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val statsMap = usm.queryAndAggregateUsageStats(cal.timeInMillis, System.currentTimeMillis())
            val totalMinutes = statsMap
                .filterKeys { it != packageName && !it.startsWith("com.android.systemui") && !it.contains("launcher") }
                .values
                .sumOf { it.totalTimeInForeground } / 60_000L
            totalMinutes >= dailyLimitMinutes
        } catch (_: Exception) {
            false
        }
    }

    private fun showBlockScreen(pkg: String, reason: String) {
        val intent = Intent(this, BlockedAccessActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra("blockedPackage", pkg)
            putExtra("blockReason", reason)
        }
        startActivity(intent)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        blockListener?.remove()
        limitListener?.remove()
        scheduleListener?.remove()
    }
}
