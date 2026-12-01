package com.ailepusulasi.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** Cihaz yeniden başlatıldığında veya güncellendiğinde koruma servisini otomatik başlatır. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            val prefs = context.getSharedPreferences("aile_pusulasi", Context.MODE_PRIVATE)
            val role = prefs.getString("role", null)
            val familyId = prefs.getString("familyId", null)
            if (role == "child" && !familyId.isNullOrBlank()) {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, ProtectionService::class.java).putExtra("familyId", familyId)
                )
            }
        }
    }
}
