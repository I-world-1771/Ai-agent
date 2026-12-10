package uz.telefonagent

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var info: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("agent", MODE_PRIVATE)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val title = TextView(this).apply { text = "Telefon Agent"; textSize = 24f }
        info = TextView(this).apply { textSize = 14f; setPadding(0, pad / 2, 0, pad / 2) }

        val keyField = EditText(this).apply {
            hint = "API kalit: Gemini (AIza...) yoki Claude (sk-ant-...)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("key", ""))
        }
        val taskField = EditText(this).apply {
            hint = "Vazifa: masalan, Chrome'da ob-havoni och. O'yin rejimida: Bu o'yinni o'ynab 1000 ball ol"
            minLines = 3; gravity = Gravity.TOP
        }
        val gameBox = CheckBox(this).apply {
            text = "O'yin rejimi (AI o'yin o'ynaydi)"
            isChecked = prefs.getBoolean("game", false)
        }
        val keyBtn = Button(this).apply {
            text = "Bepul Gemini kalit olish"
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://aistudio.google.com/app/apikey")))
            }
        }
        val accBtn = Button(this).apply {
            text = "1. Maxsus imkoniyatlarni yoqish"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val startBtn = Button(this).apply {
            text = "2. Vazifani boshlash"
            setOnClickListener {
                val key = keyField.text.toString().filterNot { it.isWhitespace() }.trim('"', '\'')
                val task = taskField.text.toString().trim()
                val svc = AgentService.instance
                when {
                    key.isEmpty() -> toast("API kalitni kiriting")
                    task.isEmpty() -> toast("Vazifani yozing")
                    svc == null -> toast("Avval 1-tugma orqali \"Telefon Agent\" xizmatini yoqing")
                    svc.isRunning() -> toast("Agent allaqachon ishlayapti")
                    else -> {
                        prefs.edit().putString("key", key).putBoolean("game", gameBox.isChecked).apply()
                        svc.startTask(task, key, gameBox.isChecked)
                        moveTaskToBack(true)
                    }
                }
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
            addView(title); addView(info); addView(keyField); addView(keyBtn); addView(taskField); addView(gameBox)
            addView(accBtn); addView(startBtn)
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        info.text = if (AgentService.instance != null)
            "Xizmat yoqilgan. Vazifa yozib, boshlashingiz mumkin. To'xtatish: ekrandagi STOP tugmasi."
        else
            "Xizmat o'chiq. 1-tugma bilan Sozlamalar > Maxsus imkoniyatlar > Telefon Agent ni yoqing."
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
