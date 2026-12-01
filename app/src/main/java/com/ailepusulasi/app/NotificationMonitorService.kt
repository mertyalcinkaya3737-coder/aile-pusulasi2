package com.ailepusulasi.app

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore

/** Çocuk cihazındaki bildirimleri ebeveynin görebilmesi için Firestore'a kaydeder. */
class NotificationMonitorService : NotificationListenerService() {

    private var lastKey = ""
    private var lastTime = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg == packageName || pkg == "android" || pkg == "com.android.systemui") return

        val prefs = getSharedPreferences("aile_pusulasi", Context.MODE_PRIVATE)
        if (prefs.getString("role", null) != "child") return
        val familyId = prefs.getString("familyId", null) ?: return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val dedupKey = "$pkg|$title|$text"
        val now = System.currentTimeMillis()
        if (dedupKey == lastKey && now - lastTime < 3000L) return
        lastKey = dedupKey
        lastTime = now

        val appName = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
        }

        FirebaseFirestore.getInstance()
            .collection("families").document(familyId)
            .collection("notifications")
            .add(
                mapOf(
                    "package" to pkg,
                    "appName" to appName,
                    "title" to title.take(120),
                    "text" to text.take(300),
                    "timestamp" to now,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            )
    }
}
