package com.ailepusulasi.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Kısıtlanan bir uygulama veya süre limiti dolduğunda gösterilen uyarı ekranı.
 */
class BlockedAccessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 200, 64, 64)
        }
        val blockedPackage = intent.getStringExtra("blockedPackage") ?: ""
        val blockReason = intent.getStringExtra("blockReason")
            ?: ""$blockedPackage" uygulaması ebeveyniniz tarafından kısıtlandı."

        layout.addView(
            TextView(this).apply {
                text = "Ekran Süresi / Erişim Kısıtlandı"
                textSize = 22f
                setPadding(0, 0, 0, 24)
            }
        )
        layout.addView(
            TextView(this).apply {
                text = blockReason
                textSize = 16f
                setPadding(0, 0, 0, 48)
            }
        )
        layout.addView(
            Button(this).apply {
                text = "Ana Ekrana Dön"
                setOnClickListener {
                    startActivity(
                        Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                    finish()
                }
            }
        )

        setContentView(layout)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        moveTaskToBack(true)
    }
}
