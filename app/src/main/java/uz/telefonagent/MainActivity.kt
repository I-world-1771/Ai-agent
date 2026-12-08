package uz.telefonagent

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val prefs get() = getSharedPreferences("telefon_agent", Context.MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }

        val status = TextView(this).apply { text = "Accessibility xizmatini yoqing" }
        val key = EditText(this).apply {
            hint = "Anthropic API kalit"
            setText(prefs.getString("api_key", ""))
        }
        val task = EditText(this).apply {
            hint = "Masalan: Chrome'da ob-havoni och"
            minHeight = 180
        }
        val start = Button(this).apply { text = "Boshlash" }

        start.setOnClickListener {
            prefs.edit()
                .putString("api_key", key.text.toString().trim())
                .putString("task", task.text.toString().trim())
                .apply()

            if (!isAccessibilityEnabled()) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Ruxsat kerak")
                    .setMessage("Sozlamalar > Maxsus imkoniyatlar > Telefon Agent ni yoqing")
                    .setPositiveButton("Ochish") { _, _ ->
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    .setNegativeButton("Bekor qilish", null)
                    .show()
            } else if (key.text.isBlank() || task.text.isBlank()) {
                status.text = "API kalit va vazifa kiriting"
            } else {
                status.text = "Agent ishga tushmoqda..."
                AgentService.start(this@MainActivity, task.text.toString())
            }
        }

        root.addView(status)
        root.addView(key)
        root.addView(task)
        root.addView(start)
        setContentView(root)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return enabled.contains("$packageName/.AgentService")
    }
}
