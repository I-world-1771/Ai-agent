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
        const val MAX_SIDE = 1280
        const val KEEP_IMAGES = 2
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

    fun startTask(task: String, apiKey: String) {
        if (running) return
        running = true
        stopRequested = false
        showBar()
        Thread {
            try {
                runAgent(task, apiKey)
            } catch (e: Exception) {
                status("Xato: ${e.message}")
            } finally {
                running = false
                main.postDelayed({ hideBar() }, 6000)
            }
        }.start()
    }

    private fun runAgent(task: String, apiKey: String) {
        performGlobalAction(GLOBAL_ACTION_HOME)
        Thread.sleep(1200)

        val messages = JSONArray()
        messages.put(
            JSONObject().put("role", "user").put(
                "content",
                JSONArray()
                    .put(textBlock("Vazifa: $task\n\nMana telefonning hozirgi ekrani:"))
                    .put(imageBlock(screenshotB64()))
            )
        )

        for (step in 1..MAX_STEPS) {
            if (stopRequested) { status("To'xtatildi"); return }
            status("Qadam $step: o'ylayapti...")
            val resp = ClaudeClient.call(apiKey, SYSTEM_PROMPT, TOOLS, messages)
            val content = resp.getJSONArray("content")
            messages.put(JSONObject().put("role", "assistant").put("content", content))

            val results = JSONArray()
            var hasCall = false
            for (i in 0 until content.length()) {
                val b = content.getJSONObject(i)
                if (b.getString("type") != "tool_use") continue
                hasCall = true
                val id = b.getString("id")
                val name = b.getString("name")
                val input = b.getJSONObject("input")

                when (name) {
                    "done" -> {
                        status("Tayyor: ${input.optString("summary")}")
                        return
                    }
                    "ask_user" -> {
                        val yes = askUser(input.optString("question"))
                        results.put(toolResult(id, JSONArray().put(textBlock(
                            if (yes) "Foydalanuvchi: Ha, ruxsat berildi." else "Foydalanuvchi: Yo'q, bajarma."
                        ))))
                    }
                    else -> {
                        if (stopRequested) { status("To'xtatildi"); return }
                        status("Qadam $step: $name")
                        val out = try { exec(name, input) } catch (e: Exception) { "Xato: ${e.message}" }
                        Thread.sleep(1300)
                        results.put(toolResult(id, JSONArray().put(textBlock(out)).put(imageBlock(screenshotB64()))))
                    }
                }
            }
            if (!hasCall) { status("Agent to'xtadi"); return }
            messages.put(JSONObject().put("role", "user").put("content", results))
            pruneImages(messages)
        }
        status("$MAX_STEPS qadamdan keyin to'xtadi")
    }

    // ---------- Amallar ----------

    private fun exec(name: String, a: JSONObject): String {
        return when (name) {
            "tap" -> { gesture(a.getInt("x"), a.getInt("y"), a.getInt("x"), a.getInt("y"), 60); "Bajarildi." }
            "long_press" -> { gesture(a.getInt("x"), a.getInt("y"), a.getInt("x"), a.getInt("y"), 900); "Bajarildi." }
            "swipe" -> { gesture(a.getInt("x1"), a.getInt("y1"), a.getInt("x2"), a.getInt("y2"), 350); "Bajarildi." }
            "type_text" -> typeText(a.getString("text"))
            "key" -> pressKey(a.getString("name"))
            "open_app" -> openApp(a.getString("name"))
            "wait" -> {
                Thread.sleep((a.getDouble("seconds").coerceAtMost(15.0) * 1000).toLong()); "Bajarildi."
            }
            else -> "Noma'lum amal: $name"
        }
    }

    private fun real(v: Int): Float = (v / scale).toFloat()

    private fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, dur: Long) {
        val p = Path().apply {
            moveTo(real(x1), real(y1))
            if (x1 != x2 || y1 != y2) lineTo(real(x2), real(y2))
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

    private fun screenshotB64(): String {
        var bmp: Bitmap? = null
        val latch = CountDownLatch(1)
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                val hb = r.hardwareBuffer
                bmp = Bitmap.wrapHardwareBuffer(hb, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                hb.close()
                latch.countDown()
            }
            override fun onFailure(errorCode: Int) { latch.countDown() }
        })
        latch.await(10, TimeUnit.SECONDS)
        val src = bmp ?: throw RuntimeException("Skrinshot olib bo'lmadi")
        val k = minOf(1.0, MAX_SIDE.toDouble() / maxOf(src.width, src.height))
        scale = k
        val out = if (k < 1.0)
            Bitmap.createScaledBitmap(src, (src.width * k).toInt(), (src.height * k).toInt(), true)
        else src
        val bos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 70, bos)
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    // ---------- JSON yordamchilari ----------

    private fun textBlock(t: String) = JSONObject().put("type", "text").put("text", t)

    private fun imageBlock(b64: String) = JSONObject().put("type", "image").put(
        "source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", b64)
    )

    private fun toolResult(id: String, content: JSONArray) =
        JSONObject().put("type", "tool_result").put("tool_use_id", id).put("content", content)

    private fun pruneImages(messages: JSONArray) {
        var seen = 0
        for (i in messages.length() - 1 downTo 0) {
            val m = messages.getJSONObject(i)
            if (m.getString("role") != "user") continue
            val c = m.optJSONArray("content") ?: continue
            for (j in 0 until c.length()) {
                val b = c.getJSONObject(j)
                when (b.getString("type")) {
                    "image" -> { seen++; if (seen > KEEP_IMAGES) c.put(j, textBlock("[eski skrinshot olib tashlandi]")) }
                    "tool_result" -> {
                        val inner = b.optJSONArray("content") ?: continue
                        var has = false
                        for (k in 0 until inner.length()) if (inner.getJSONObject(k).getString("type") == "image") has = true
                        if (has) {
                            seen++
                            if (seen > KEEP_IMAGES) {
                                val n = JSONArray()
                                for (k in 0 until inner.length()) {
                                    val x = inner.getJSONObject(k)
                                    if (x.getString("type") != "image") n.put(x)
                                }
                                n.put(textBlock("[eski skrinshot olib tashlandi]"))
                                b.put("content", n)
                            }
                        }
                    }
                }
            }
        }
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
