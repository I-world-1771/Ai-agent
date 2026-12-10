package uz.oyinbot

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var info: TextView
    private lateinit var swatch: View
    private lateinit var modes: RadioGroup
    private lateinit var interval: EditText
    private lateinit var seconds: EditText
    private lateinit var tol: EditText

    private val modeNames = listOf(
        "Avto-bosish: tanlangan nuqtani ketma-ket bosadi",
        "Rang ovchisi: tanlangan rangdagi nishonni topib bosadi",
        "Surish: ikki nuqta orasida takror suradi",
        "Rang trigeri: nuqta rangi mos kelganda bosadi (reaksiya o'yinlari)"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val prefs = getSharedPreferences("bot", MODE_PRIVATE)

        val title = TextView(this).apply { text = "O'yin Bot (offline)"; textSize = 24f }
        val sub = TextView(this).apply {
            text = "Internetsiz ishlaydi: ekran rangini ko'rib, siz tanlagan joylarni bosadi."; textSize = 13f
            setPadding(0, pad / 4, 0, pad / 2)
        }
        info = TextView(this).apply { textSize = 13f; setPadding(0, pad / 2, 0, pad / 2) }
        swatch = View(this).apply { minimumHeight = pad * 2 }

        modes = RadioGroup(this).apply {
            modeNames.forEachIndexed { i, n -> addView(RadioButton(this@MainActivity).apply { id = 100 + i; text = n }) }
            check(100 + prefs.getInt("mode", 0))
        }
        fun field(h: String, v: String) = EditText(this).apply {
            hint = h; setText(v); inputType = InputType.TYPE_CLASS_NUMBER
        }
        interval = field("Bosishlar orasidagi vaqt (ms)", prefs.getLong("interval", 300L).toString())
        seconds = field("Necha soniyadan keyin to'xtasin (0 = to'xtamasin)", prefs.getInt("seconds", 0).toString())
        tol = field("Rang aniqligi (0-200, standart 60)", prefs.getInt("tol", 60).toString())

        fun save() {
            prefs.edit()
                .putInt("mode", modes.checkedRadioButtonId - 100)
                .putLong("interval", interval.text.toString().toLongOrNull() ?: 300L)
                .putInt("seconds", seconds.text.toString().toIntOrNull() ?: 0)
                .putInt("tol", (tol.text.toString().toIntOrNull() ?: 60).coerceIn(0, 200))
                .apply()
        }

        val acc = Button(this).apply {
            text = "1. Maxsus imkoniyatlarni yoqish"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val pick1 = Button(this).apply {
            text = "2. Nuqta / rangni tanlash (o'yin ustida bosing)"
            setOnClickListener { pickOnScreen(false, ::save) }
        }
        val pick2 = Button(this).apply {
            text = "2b. Ikkinchi nuqta (faqat 'Surish' uchun)"
            setOnClickListener { pickOnScreen(true, ::save) }
        }
        val startBtn = Button(this).apply {
            text = "3. Botni boshlash"
            setOnClickListener {
                save()
                val svc = BotService.instance
                val cfg = BotService.load(this@MainActivity)
                when {
                    svc == null -> toast("Avval 1-tugma orqali \"O'yin Bot\" xizmatini yoqing")
                    svc.isRunning() -> toast("Bot allaqachon ishlayapti")
                    cfg.mode != BotService.MODE_HUNT && cfg.x < 0 -> toast("Avval nuqtani tanlang (2-tugma)")
                    cfg.mode == BotService.MODE_SWIPE && cfg.x2 < 0 -> toast("Ikkinchi nuqtani tanlang (2b)")
                    else -> { svc.start(cfg); moveTaskToBack(true) }
                }
            }
        }

        setContentView(android.widget.ScrollView(this).apply {
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad * 2, pad, pad)
                addView(title); addView(sub); addView(info); addView(swatch)
                addView(modes); addView(interval); addView(seconds); addView(tol)
                addView(acc); addView(pick1); addView(pick2); addView(startBtn)
            })
        })
    }

    private fun pickOnScreen(second: Boolean, save: () -> Unit) {
        val svc = BotService.instance
        if (svc == null) { toast("Avval 1-tugma orqali xizmatni yoqing"); return }
        save()
        toast("O'yin ekraniga o'ting va kerakli joyni bosing")
        svc.pick(second)
        moveTaskToBack(true)
    }

    override fun onResume() {
        super.onResume()
        val c = BotService.load(this)
        val svcOn = BotService.instance != null
        info.text = (if (svcOn) "Xizmat yoqilgan." else "Xizmat o'chiq (1-tugma).") +
            "\nNuqta: ${if (c.x < 0) "tanlanmagan" else "(${c.x}, ${c.y})"}" +
            "   Ikkinchi: ${if (c.x2 < 0) "-" else "(${c.x2}, ${c.y2})"}" +
            "\nTanlangan rang:"
        swatch.setBackgroundColor(c.color or 0xFF000000.toInt())
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
