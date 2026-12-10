package uz.telefonagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AgentService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AgentService? = null
        const val MAX_STEPS = 40
        const val MAX_STEPS_GAME = 300
        const val MAX_SIDE = 1280
    }

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var running = false
    @Volatile private var stopRequested = false
    private var scale = 1.0
    private var bar: View? = null
    private var statusView: TextView? = null

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        stopRequested = true
        return super.onUnbind(intent)
    }

    // ---------- Asosiy sikl ----------

    fun isRunning() = running

    fun startTask(task: String, apiKey: String, game: Boolean = false) {
        if (running) return
        running = true
        stopRequested = false
        showBar()
        Thread {
            try {
                runAgent(task, apiKey, game)
            } catch (e: Exception) {
                status("Xato: ${e.message}")
            } finally {
                running = false
                main.postDelayed({ hideBar() }, 6000)
            }
        }.start()
    }

    private fun runAgent(task: String, apiKey: String, game: Boolean) {
        val maxSteps = if (game) MAX_STEPS_GAME else MAX_STEPS
        val key = apiKey.trim().trim('"', '\'', ' ')
        val backend: Backend = if (key.startsWith("sk-ant")) ClaudeBackend(key, game) else GeminiBackend(key, game)
        normalized = backend.normalized
        // O'yin rejimida bosh ekranga qaytmaymiz: foydalanuvchi ochgan o'yin ustida ishlaymiz
        if (!game) performGlobalAction(GLOBAL_ACTION_HOME)
        Thread.sleep(if (game) 1500 else 1200)
        backend.begin(task, observe("Boshlanish"))

        for (step in 1..maxSteps) {
            if (stopRequested) { status("To'xtatildi"); return }
            status("Qadam $step: o'ylayapti...")
            val calls = backend.next { status(it) }
            if (calls.isEmpty()) { status("Agent to'xtadi"); return }

            val results = mutableListOf<Pair<Call, Obs>>()
            for (c in calls) {
                when (c.name) {
                    "done" -> { status("Tayyor: ${c.args.optString("summary")}"); return }
                    "ask_user" -> {
                        val yes = askUser(c.args.optString("question"))
                        results.add(c to Obs(if (yes) "Foydalanuvchi: Ha, ruxsat berildi." else "Foydalanuvchi: Yo'q, bajarma."))
                    }
                    else -> {
                        if (stopRequested) { status("To'xtatildi"); return }
                        status("Qadam $step: ${c.name}")
                        val out = try { exec(c.name, c.args) } catch (e: Exception) { "Xato: ${e.message}" }
                        results.add(c to Obs(out))
                    }
                }
            }
            // Oxirgi amaldan keyin ekranni bir marta kuzatamiz
            val lastIdx = results.indexOfLast { it.first.name != "ask_user" }
            val i = if (lastIdx >= 0) lastIdx else results.size - 1
            Thread.sleep(if (game) 500 else 1300)
            val o = observe(results[i].second.text)
            results[i] = results[i].first to o
            backend.results(results)
        }
        status("$maxSteps qadamdan keyin to'xtadi")
    }

    private fun observe(text: String): Obs {
        val img = screenshotB64()
        val ui = try { uiList() } catch (_: Exception) { null }
        return Obs(text, img, ui)
    }

    /** Ekrandagi ko'rinadigan elementlar: matni, turi va markaz koordinatasi (model koordinatasida). */
    private fun uiList(): String? {
        val root = rootInActiveWindow ?: return null
        val lines = mutableListOf<String>()
        val r = android.graphics.Rect()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40 || lines.size >= 80) return
            if (n.isVisibleToUser) {
                val label = (n.text ?: n.contentDescription ?: n.hintText)?.toString()?.trim()?.replace("\n", " ")
                val kind = when {
                    n.isEditable -> "maydon"
                    n.isClickable -> "tugma"
                    else -> null
                }
                if (!label.isNullOrEmpty() || kind != null) {
                    n.getBoundsInScreen(r)
                    if (r.width() > 0 && r.height() > 0) {
                        val (x, y) = toModel(r.centerX(), r.centerY())
                        lines.add("${kind ?: "matn"} \"${(label ?: "").take(60)}\" ($x, $y)")
                    }
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return if (lines.isEmpty()) null else lines.joinToString("\n")
    }

    // ---------- Amallar ----------

    private fun exec(name: String, a: JSONObject): String {
        return when (name) {
            "tap" -> { gesture(a.getInt("x"), a.getInt("y"), a.getInt("x"), a.getInt("y"), 60); "Bajarildi." }
            "long_press" -> { gesture(a.getInt("x"), a.getInt("y"), a.getInt("x"), a.getInt("y"), 900); "Bajarildi." }
            "swipe" -> {
                val d = a.optLong("duration_ms", 350).coerceIn(60, 3000)
                gesture(a.getInt("x1"), a.getInt("y1"), a.getInt("x2"), a.getInt("y2"), d); "Bajarildi."
            }
            "tap_repeat" -> tapRepeat(a.getInt("x"), a.getInt("y"), a.getInt("times"), a.optLong("interval_ms", 120))
            "hold" -> {
                val ms = (a.getDouble("seconds").coerceIn(0.2, 10.0) * 1000).toLong()
                gesture(a.getInt("x"), a.getInt("y"), a.getInt("x"), a.getInt("y"), ms); "Bajarildi."
            }
            "tap_color" -> tapColor(a)
            "type_text" -> typeText(a.getString("text"))
            "key" -> pressKey(a.getString("name"))
            "open_app" -> openApp(a.getString("name"))
            "wait" -> {
                Thread.sleep((a.getDouble("seconds").coerceAtMost(15.0) * 1000).toLong()); "Bajarildi."
            }
            else -> "Noma'lum amal: $name"
        }
    }

    @Volatile private var normalized = false
    private var realW = 1
    private var realH = 1

    private fun realX(v: Int): Float = if (normalized) v * realW / 1000f else (v / scale).toFloat()
    private fun realY(v: Int): Float = if (normalized) v * realH / 1000f else (v / scale).toFloat()

    private fun toModel(x: Int, y: Int): Pair<Int, Int> =
        if (normalized) Pair(x * 1000 / realW, y * 1000 / realH)
        else Pair((x * scale).toInt(), (y * scale).toInt())

    private fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, dur: Long) {
        val p = Path().apply {
            moveTo(realX(x1), realY(y1))
            if (x1 != x2 || y1 != y2) lineTo(realX(x2), realY(y2))
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, dur))
            .build()
        val latch = CountDownLatch(1)
        dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { latch.countDown() }
            override fun onCancelled(d: GestureDescription?) { latch.countDown() }
        }, null)
        latch.await(5, TimeUnit.SECONDS)
    }

    private fun focusedInput(): AccessibilityNodeInfo? =
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    private fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun currentText(node: AccessibilityNodeInfo): String =
        if (node.isShowingHintText) "" else node.text?.toString().orEmpty()

    private fun typeText(text: String): String {
        val node = focusedInput() ?: return "Matn maydoni fokusda emas. Avval maydonni bosing."
        return if (setNodeText(node, currentText(node) + text)) "Matn yozildi." else "Matn yozib bo'lmadi."
    }

    private fun pressKey(name: String): String {
        when (name) {
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "recent" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "enter" -> {
                val n = focusedInput() ?: return "Fokusda maydon yo'q."
                n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            "delete" -> {
                val n = focusedInput() ?: return "Fokusda maydon yo'q."
                setNodeText(n, currentText(n).dropLast(1))
            }
        }
        return "Bajarildi."
    }

    private fun openApp(name: String): String {
        val pm = packageManager
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(q, 0)
        val hit = apps.firstOrNull { it.loadLabel(pm).toString().equals(name, true) }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().contains(name, true) }
            ?: apps.firstOrNull { it.activityInfo.packageName.equals(name, true) }
            ?: return "Ilova topilmadi: $name"
        val launch = pm.getLaunchIntentForPackage(hit.activityInfo.packageName)
            ?: return "Ilovani ochib bo'lmadi."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        return "Ochildi: ${hit.loadLabel(pm)}"
    }

    // ---------- Skrinshot ----------

    private fun captureBitmap(): Bitmap {
        var lastErr = 0
        for (attempt in 1..4) {
            var bmp: Bitmap? = null
            val latch = CountDownLatch(1)
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val hb = r.hardwareBuffer
                    bmp = Bitmap.wrapHardwareBuffer(hb, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    hb.close()
                    latch.countDown()
                }
                override fun onFailure(errorCode: Int) { lastErr = errorCode; latch.countDown() }
            })
            latch.await(10, TimeUnit.SECONDS)
            bmp?.let { return it }
            // Skrinshotlar orasidagi minimal interval: biroz kutib qayta urinamiz
            Thread.sleep(500L * attempt)
        }
        throw RuntimeException("Skrinshot olib bo'lmadi (kod $lastErr)")
    }

    private fun screenshotB64(): String {
        val src = captureBitmap()
        realW = src.width; realH = src.height
        val k = minOf(1.0, MAX_SIDE.toDouble() / maxOf(src.width, src.height))
        scale = k
        val out = if (k < 1.0)
            Bitmap.createScaledBitmap(src, (src.width * k).toInt(), (src.height * k).toInt(), true)
        else src
        val bos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 70, bos)
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    // ---------- O'yin vositalari ----------

    private fun tapRepeat(x: Int, y: Int, times: Int, intervalMs: Long): String {
        val n = times.coerceIn(1, 300)
        val gap = intervalMs.coerceIn(40, 2000)
        var done = 0
        for (i in 1..n) {
            if (stopRequested) break
            gesture(x, y, x, y, 30)
            done++
            Thread.sleep(gap)
        }
        return "$done marta bosildi."
    }

    /** Rang berilgan namunaga mos keladimi (nomli ranglar HSV bo'yicha, #RRGGBB masofa bo'yicha). */
    private fun colorMatcher(spec: String): ((Int) -> Boolean)? {
        val s = spec.trim().lowercase()
        if (s.startsWith("#") && s.length == 7) {
            val t = try { Color.parseColor(s) } catch (_: Exception) { return null }
            val tr = Color.red(t); val tg = Color.green(t); val tb = Color.blue(t)
            return { p: Int ->
                val dr = Color.red(p) - tr; val dg = Color.green(p) - tg; val db = Color.blue(p) - tb
                dr * dr + dg * dg + db * db < 70 * 70
            }
        }
        val hsv = FloatArray(3)
        fun hue(lo: Float, hi: Float): (Int) -> Boolean = { p ->
            Color.colorToHSV(p, hsv)
            hsv[1] > 0.5f && hsv[2] > 0.4f && (if (lo <= hi) hsv[0] in lo..hi else hsv[0] >= lo || hsv[0] <= hi)
        }
        return when (s) {
            "red", "qizil" -> hue(345f, 12f)
            "orange", "to'q sariq" -> hue(13f, 38f)
            "yellow", "sariq" -> hue(45f, 68f)
            "green", "yashil" -> hue(75f, 160f)
            "blue", "ko'k" -> hue(195f, 255f)
            "purple", "binafsha" -> hue(262f, 320f)
            "white", "oq" -> ({ p: Int -> Color.red(p) > 235 && Color.green(p) > 235 && Color.blue(p) > 235 })
            "black", "qora" -> ({ p: Int -> Color.red(p) < 30 && Color.green(p) < 30 && Color.blue(p) < 30 })
            else -> null
        }
    }

    private fun tapColor(a: JSONObject): String {
        val match = colorMatcher(a.getString("color")) ?: return "Noma'lum rang: ${a.getString("color")}"
        val bmp = captureBitmap()
        realW = bmp.width; realH = bmp.height
        // Hudud model koordinatasida beriladi; haqiqiy piksellarga o'tkazamiz
        val hasRegion = a.has("x1") && a.has("y1") && a.has("x2") && a.has("y2")
        val rx1 = if (hasRegion) realX(a.getInt("x1")).toInt().coerceIn(0, realW - 1) else 0
        val ry1 = if (hasRegion) realY(a.getInt("y1")).toInt().coerceIn(0, realH - 1) else 0
        val rx2 = if (hasRegion) realX(a.getInt("x2")).toInt().coerceIn(rx1 + 1, realW) else realW
        val ry2 = if (hasRegion) realY(a.getInt("y2")).toInt().coerceIn(ry1 + 1, realH) else realH
        val cell = 48
        val cols = (rx2 - rx1) / cell + 1
        val rows = (ry2 - ry1) / cell + 1
        val cnt = IntArray(cols * rows); val sx = LongArray(cols * rows); val sy = LongArray(cols * rows)
        var y = ry1
        while (y < ry2) {
            var x = rx1
            while (x < rx2) {
                if (match(bmp.getPixel(x, y))) {
                    val i = ((y - ry1) / cell) * cols + (x - rx1) / cell
                    cnt[i]++; sx[i] += x.toLong(); sy[i] += y.toLong()
                }
                x += 6
            }
            y += 6
        }
        var best = -1; var bc = 0
        for (i in cnt.indices) if (cnt[i] > bc) { bc = cnt[i]; best = i }
        if (best < 0 || bc < 4) return "Bu rangdagi nishon topilmadi."
        val px = (sx[best] / bc).toInt(); val py = (sy[best] / bc).toInt()
        val (mx, my) = toModel(px, py)
        gesture(mx, my, mx, my, 50)
        return "Topilib bosildi: ($mx, $my)."
    }

    // ---------- Ekrandagi panel (STOP) va ruxsat so'rash ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun showBar() {
        main.post {
            if (bar != null) return@post
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val tv = TextView(this).apply {
                setTextColor(Color.WHITE); textSize = 12f; maxLines = 2
                setPadding(dp(10), dp(4), dp(10), dp(4)); text = "Agent ishga tushmoqda..."
            }
            val btn = Button(this).apply {
                text = "STOP"; setOnClickListener { stopRequested = true }
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(0xDD000000.toInt())
                addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(btn)
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP; y = dp(24) }
            wm.addView(row, lp)
            bar = row; statusView = tv
        }
    }

    private fun hideBar() {
        main.post {
            bar?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
            bar = null; statusView = null
        }
    }

    private fun status(msg: String) {
        main.post { statusView?.text = msg }
    }

    private fun askUser(question: String): Boolean {
        val latch = CountDownLatch(1)
        var answer = false
        var dialog: View? = null
        main.post {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val q = TextView(this).apply {
                text = question; setTextColor(Color.BLACK); textSize = 16f; setPadding(dp(16), dp(16), dp(16), dp(8))
            }
            val yes = Button(this).apply { text = "Ha" }
            val no = Button(this).apply { text = "Yo'q" }
            val btns = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
                addView(no); addView(yes)
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE)
                addView(q); addView(btns)
            }
            val lp = WindowManager.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.9).toInt(), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.CENTER }
            val close = { a: Boolean ->
                answer = a
                wm.removeView(box)
                latch.countDown()
            }
            yes.setOnClickListener { close(true) }
            no.setOnClickListener { close(false) }
            wm.addView(box, lp)
            dialog = box
        }
        // Foydalanuvchi javob bermasa 2 daqiqadan keyin "Yo'q"
        if (!latch.await(120, TimeUnit.SECONDS)) {
            main.post { dialog?.let { try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } catch (_: Exception) {} } }
            return false
        }
        return answer
    }
}
