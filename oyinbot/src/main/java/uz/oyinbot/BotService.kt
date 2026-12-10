package uz.oyinbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Bot sozlamalari (SharedPreferences'da saqlanadi). */
data class Cfg(
    val mode: Int, val x: Int, val y: Int, val x2: Int, val y2: Int,
    val color: Int, val tol: Int, val intervalMs: Long, val seconds: Int
)

class BotService : AccessibilityService() {

    companion object {
        @Volatile var instance: BotService? = null
        const val MODE_TAP = 0      // bir nuqtani ketma-ket bosish
        const val MODE_HUNT = 1     // berilgan rangdagi nishonni topib bosish
        const val MODE_SWIPE = 2    // ikki nuqta orasida takror surish
        const val MODE_TRIGGER = 3  // nuqta rangi mos kelganda bosish
        fun load(ctx: Context): Cfg {
            val p = ctx.getSharedPreferences("bot", MODE_PRIVATE)
            return Cfg(
                p.getInt("mode", 0), p.getInt("x", -1), p.getInt("y", -1), p.getInt("x2", -1), p.getInt("y2", -1),
                p.getInt("color", Color.RED), p.getInt("tol", 60), p.getLong("interval", 300L), p.getInt("seconds", 0)
            )
        }
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var stopRequested = false
    private var bar: View? = null
    private var statusView: TextView? = null
    private var picker: View? = null

    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean {
        instance = null; stopRequested = true
        return super.onUnbind(intent)
    }

    fun isRunning() = running
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- Ekrandan nuqta/rang tanlash ----------

    /** Butun ekran ustiga shaffof qatlam qo'yadi; foydalanuvchi bosgan nuqta (va uning rangi) saqlanadi. */
    fun pick(second: Boolean) {
        main.post {
            if (picker != null) return@post
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val v = object : View(this) {
                override fun onTouchEvent(e: MotionEvent): Boolean {
                    if (e.action == MotionEvent.ACTION_UP) {
                        val x = e.rawX.toInt(); val y = e.rawY.toInt()
                        wm.removeView(this); picker = null
                        onPicked(x, y, second)
                    }
                    return true
                }
            }.apply { setBackgroundColor(0x55000000) }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            wm.addView(v, lp)
            picker = v
        }
    }

    private fun onPicked(x: Int, y: Int, second: Boolean) {
        val prefs = getSharedPreferences("bot", MODE_PRIVATE)
        if (second) {
            prefs.edit().putInt("x2", x).putInt("y2", y).apply()
            returnToApp(); return
        }
        prefs.edit().putInt("x", x).putInt("y", y).apply()
        // Qatlam olingandan keyin skrinshotdan rang o'qiymiz
        Thread {
            try {
                Thread.sleep(400)
                val bmp = capture()
                val px = bmp.getPixel(x.coerceIn(0, bmp.width - 1), y.coerceIn(0, bmp.height - 1))
                prefs.edit().putInt("color", px).apply()
            } catch (_: Exception) {}
            main.post { returnToApp() }
        }.start()
    }

    private fun returnToApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        startActivity(i)
    }

    // ---------- Asosiy sikl ----------

    fun start(cfg: Cfg) {
        if (running) return
        running = true; stopRequested = false
        showBar()
        Thread {
            var taps = 0; var found = 0
            try {
                val t0 = System.currentTimeMillis()
                while (!stopRequested) {
                    if (cfg.seconds > 0 && System.currentTimeMillis() - t0 > cfg.seconds * 1000L) break
                    when (cfg.mode) {
                        MODE_TAP -> { gesture(cfg.x, cfg.y, cfg.x, cfg.y, 30); taps++ }
                        MODE_SWIPE -> { gesture(cfg.x, cfg.y, cfg.x2, cfg.y2, 150); taps++ }
                        MODE_HUNT -> {
                            val bmp = capture()
                            val p = findBlob(bmp, cfg.color, cfg.tol)
                            if (p != null) { found++; gesture(p.first, p.second, p.first, p.second, 40); taps++ }
                        }
                        MODE_TRIGGER -> {
                            val bmp = capture()
                            val px = bmp.getPixel(cfg.x.coerceIn(0, bmp.width - 1), cfg.y.coerceIn(0, bmp.height - 1))
                            if (near(px, cfg.color, cfg.tol)) { gesture(cfg.x, cfg.y, cfg.x, cfg.y, 30); taps++; found++ }
                        }
                    }
                    status("Bosildi: $taps" + if (cfg.mode == MODE_HUNT || cfg.mode == MODE_TRIGGER) " | topildi: $found" else "")
                    Thread.sleep(cfg.intervalMs.coerceAtLeast(20))
                }
                status(if (stopRequested) "To'xtatildi. Bosildi: $taps" else "Vaqt tugadi. Bosildi: $taps")
            } catch (e: Exception) {
                status("Xato: ${e.message}")
            } finally {
                running = false
                main.postDelayed({ hideBar() }, 5000)
            }
        }.start()
    }

    private fun near(p: Int, t: Int, tol: Int): Boolean {
        val dr = Color.red(p) - Color.red(t); val dg = Color.green(p) - Color.green(t); val db = Color.blue(p) - Color.blue(t)
        return dr * dr + dg * dg + db * db <= tol * tol
    }

    /** Rangga mos pikselli eng zich katakni topib, uning markazini qaytaradi. */
    private fun findBlob(bmp: Bitmap, color: Int, tol: Int): Pair<Int, Int>? {
        val cell = 48
        val cols = bmp.width / cell + 1; val rows = bmp.height / cell + 1
        val cnt = IntArray(cols * rows); val sx = LongArray(cols * rows); val sy = LongArray(cols * rows)
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                if (near(bmp.getPixel(x, y), color, tol)) {
                    val i = (y / cell) * cols + x / cell
                    cnt[i]++; sx[i] += x.toLong(); sy[i] += y.toLong()
                }
                x += 6
            }
            y += 6
        }
        var best = -1; var bc = 0
        for (i in cnt.indices) if (cnt[i] > bc) { bc = cnt[i]; best = i }
        if (best < 0 || bc < 4) return null
        return Pair((sx[best] / bc).toInt(), (sy[best] / bc).toInt())
    }

    private fun capture(): Bitmap {
        for (attempt in 1..4) {
            var bmp: Bitmap? = null
            val latch = CountDownLatch(1)
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val hb = r.hardwareBuffer
                    bmp = Bitmap.wrapHardwareBuffer(hb, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    hb.close(); latch.countDown()
                }
                override fun onFailure(errorCode: Int) { latch.countDown() }
            })
            latch.await(10, TimeUnit.SECONDS)
            bmp?.let { return it }
            Thread.sleep(300L * attempt)
        }
        throw RuntimeException("Skrinshot olib bo'lmadi")
    }

    private fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, dur: Long) {
        val p = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); if (x1 != x2 || y1 != y2) lineTo(x2.toFloat(), y2.toFloat()) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, dur)).build()
        val latch = CountDownLatch(1)
        dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { latch.countDown() }
            override fun onCancelled(d: GestureDescription?) { latch.countDown() }
        }, null)
        latch.await(5, TimeUnit.SECONDS)
    }

    // ---------- STOP paneli ----------

    private fun showBar() {
        main.post {
            if (bar != null) return@post
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val tv = TextView(this).apply {
                setTextColor(Color.WHITE); textSize = 12f; setPadding(dp(10), dp(4), dp(10), dp(4)); text = "Bot ishga tushdi..."
            }
            val btn = Button(this).apply { text = "STOP"; setOnClickListener { stopRequested = true } }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(0xDD000000.toInt())
                addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)); addView(btn)
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP; y = dp(24) }
            wm.addView(row, lp); bar = row; statusView = tv
        }
    }

    private fun hideBar() {
        main.post {
            bar?.let { try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } catch (_: Exception) {} }
            bar = null; statusView = null
        }
    }

    private fun status(msg: String) { main.post { statusView?.text = msg } }
}
