package com.ailepusulasi.app

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.provider.Settings
import com.google.firebase.firestore.FirebaseFirestore
import java.util.Calendar

/**
 * UsageStatsManager ile günlük uygulama kullanım sürelerini toplar.
 *
 * Yalnızca paket adı + toplam süre (dakika) tutulur. Bildirim/mesaj İÇERİĞİ
 * okunmaz; bu sınıf NotificationListenerService değildir.
 */
object UsageStatsHelper {

    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun openUsageAccessSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /**
     * Bugünün başından şimdiye kadarki kullanım sürelerini toplayıp
     * families/{familyId}/usage_stats/{yyyyMMdd} belgesine yazar.
     */
    fun collectAndUploadToday(context: Context, familyId: String) {
        if (!hasUsageAccess(context)) return

        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfDay = cal.timeInMillis
        val now = System.currentTimeMillis()

        val statsMap = usm.queryAndAggregateUsageStats(startOfDay, now)
        val ownPackage = context.packageName

        val minutesByPackage: Map<String, Long> = statsMap
            .filterKeys { it != ownPackage && !it.startsWith("com.android.systemui") }
            .mapValues { (_, stats) -> stats.totalTimeInForeground / 60_000L }
            .filterValues { it > 0 }

        val dateKey = "%04d%02d%02d".format(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )

        FirebaseFirestore.getInstance()
            .collection("families").document(familyId)
            .collection("usage_stats").document(dateKey)
            .set(minutesByPackage)
    }
}
