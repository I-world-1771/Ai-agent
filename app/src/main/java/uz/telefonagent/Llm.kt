package uz.telefonagent

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Model chaqirgan bitta amal. */
data class Call(val id: String, val name: String, val args: JSONObject)

/** Amaldan keyingi kuzatuv: natija matni, ixtiyoriy skrinshot va ekran elementlari ro'yxati. */
data class Obs(val text: String, val imageB64: String? = null, val ui: String? = null)

class HttpError(val code: Int, msg: String) : RuntimeException(msg)

fun postJson(url: String, headers: Map<String, String>, body: JSONObject): JSONObject {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.connectTimeout = 30_000
    conn.readTimeout = 180_000
    conn.doOutput = true
    conn.setRequestProperty("content-type", "application/json")
    headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
    conn.outputStream.use { it.write(body.toString().toByteArray()) }
    val code = conn.responseCode
    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
    val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
    if (code !in 200..299) throw HttpError(code, "API xatosi $code: ${text.take(300)}")
    return JSONObject(text)
}

const val UI_MARK = "[UI]"
const val OLD_MARK = "[eski skrinshot olib tashlandi]"
const val KEEP_OBS = 2

interface Backend {
    /** true: koordinatalar 0..1000 normallashtirilgan; false: skrinshot pikselida. */
    val normalized: Boolean
    fun begin(task: String, obs: Obs)
    fun next(onStatus: (String) -> Unit): List<Call>
    fun results(res: List<Pair<Call, Obs>>)
}

// ---------------- Claude (Anthropic) ----------------

class ClaudeBackend(private val key: String, private val game: Boolean = false) : Backend {
    override val normalized = false
    private val messages = JSONArray()
    private val model = "claude-sonnet-5-5"

    private fun text(t: String) = JSONObject().put("type", "text").put("text", t)
    private fun image(b64: String) = JSONObject().put("type", "image").put(
        "source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", b64)
    )

    private fun obsBlocks(o: Obs): JSONArray {
        val a = JSONArray().put(text(o.text))
        o.ui?.let { a.put(text("$UI_MARK\n$it")) }
        o.imageB64?.let { a.put(image(it)) }
        return a
    }

    override fun begin(task: String, obs: Obs) {
        val c = JSONArray().put(text("Vazifa: $task\n\nMana telefonning hozirgi ekrani:"))
        obsBlocks(obs).let { for (i in 0 until it.length()) c.put(it.get(i)) }
        messages.put(JSONObject().put("role", "user").put("content", c))
    }

    override fun next(onStatus: (String) -> Unit): List<Call> {
        val body = JSONObject()
            .put("model", model).put("max_tokens", 1024)
            .put("system", systemPrompt(false, game))
            .put("tools", TOOLS)
            .put("messages", messages)
        var resp: JSONObject? = null
        for (attempt in 1..4) {
            try {
                resp = postJson(
                    "https://api.anthropic.com/v1/messages",
                    mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"), body
                )
                break
            } catch (e: HttpError) {
                if ((e.code == 429 || e.code == 529 || e.code >= 500) && attempt < 4) {
                    onStatus("Server band, kutilyapti..."); Thread.sleep(15_000)
                } else throw e
            }
        }
        val content = resp!!.getJSONArray("content")
        messages.put(JSONObject().put("role", "assistant").put("content", content))
        val calls = mutableListOf<Call>()
        for (i in 0 until content.length()) {
            val b = content.getJSONObject(i)
            if (b.getString("type") == "tool_use")
                calls.add(Call(b.getString("id"), b.getString("name"), b.optJSONObject("input") ?: JSONObject()))
        }
        return calls
    }

    override fun results(res: List<Pair<Call, Obs>>) {
        val a = JSONArray()
        for ((c, o) in res) {
            a.put(JSONObject().put("type", "tool_result").put("tool_use_id", c.id).put("content", obsBlocks(o)))
        }
        messages.put(JSONObject().put("role", "user").put("content", a))
        prune()
    }

    private fun prune() {
        var seen = 0
        for (i in messages.length() - 1 downTo 0) {
            val m = messages.getJSONObject(i)
            if (m.getString("role") != "user") continue
            val c = m.optJSONArray("content") ?: continue
            var toolResults = false
            for (j in c.length() - 1 downTo 0) {
                val b = c.getJSONObject(j)
                if (b.getString("type") != "tool_result") continue
                toolResults = true
                val inner = b.optJSONArray("content") ?: continue
                if (!hasObs(inner)) continue
                seen++
                if (seen > KEEP_OBS) b.put("content", stripObs(inner))
            }
            if (!toolResults && hasObs(c)) {
                seen++
                if (seen > KEEP_OBS) m.put("content", stripObs(c))
            }
        }
    }

    private fun hasObs(a: JSONArray): Boolean {
        for (k in 0 until a.length()) {
            val x = a.getJSONObject(k)
            if (x.getString("type") == "image") return true
            if (x.getString("type") == "text" && x.getString("text").startsWith(UI_MARK)) return true
        }
        return false
    }

    private fun stripObs(a: JSONArray): JSONArray {
        val n = JSONArray()
        for (k in 0 until a.length()) {
            val x = a.getJSONObject(k)
            val t = x.getString("type")
            if (t == "image") continue
            if (t == "text" && x.getString("text").startsWith(UI_MARK)) continue
            n.put(x)
        }
        n.put(text(OLD_MARK))
        return n
    }
}

// ---------------- Gemini (Google AI Studio, bepul daraja) ----------------

class GeminiBackend(private val key: String, private val game: Boolean = false) : Backend {
    override val normalized = true
    private val contents = JSONArray()
    private val models = listOf("gemini-2.5-flash", "gemini-flash-latest", "gemini-2.0-flash")
    private var modelIdx = 0
    private var lastCall = 0L

    private fun textPart(t: String) = JSONObject().put("text", t)
    private fun imgPart(b64: String) =
        JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", b64))

    private fun addObs(parts: JSONArray, o: Obs) {
        o.ui?.let { parts.put(textPart("$UI_MARK\n$it")) }
        o.imageB64?.let { parts.put(imgPart(it)) }
    }

    override fun begin(task: String, obs: Obs) {
        val p = JSONArray().put(textPart("Vazifa: $task\n\nMana telefonning hozirgi ekrani:"))
        addObs(p, obs)
        contents.put(JSONObject().put("role", "user").put("parts", p))
    }

    private fun upperTypes(o: Any): Any = when (o) {
        is JSONObject -> {
            val n = JSONObject()
            for (k in o.keys()) {
                val v = o.get(k)
                n.put(k, if (k == "type" && v is String) v.uppercase() else upperTypes(v))
            }
            n
        }
        is JSONArray -> JSONArray().also { a -> for (i in 0 until o.length()) a.put(upperTypes(o.get(i))) }
        else -> o
    }

    private val tools: JSONArray by lazy {
        val decls = JSONArray()
        for (i in 0 until TOOLS.length()) {
            val t = TOOLS.getJSONObject(i)
            decls.put(
                JSONObject().put("name", t.getString("name"))
                    .put("description", t.getString("description"))
                    .put("parameters", upperTypes(t.getJSONObject("input_schema")))
            )
        }
        JSONArray().put(JSONObject().put("functionDeclarations", decls))
    }

    override fun next(onStatus: (String) -> Unit): List<Call> {
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(textPart(systemPrompt(true, game)))))
            .put("contents", contents)
            .put("tools", tools)
            .put("generationConfig", JSONObject().put("temperature", 0.2))

        var resp: JSONObject? = null
        var attempt = 0
        while (resp == null) {
            attempt++
            // Bepul daraja: daqiqasiga ~10 so'rov, shuning uchun kamida 6 soniya oraliq
            val gap = System.currentTimeMillis() - lastCall
            if (gap < 6_000) Thread.sleep(6_000 - gap)
            lastCall = System.currentTimeMillis()
            try {
                resp = postJson(
                    "https://generativelanguage.googleapis.com/v1beta/models/${models[modelIdx]}:generateContent",
                    mapOf("x-goog-api-key" to key), body
                )
            } catch (e: HttpError) {
                when {
                    e.code == 404 && modelIdx < models.size - 1 -> modelIdx++
                    (e.code == 429 || e.code >= 500) && attempt < 6 -> {
                        onStatus("Bepul limit: 30 soniya kutilyapti..."); Thread.sleep(30_000)
                    }
                    e.code == 429 -> throw RuntimeException("Bepul limit tugadi. Birozdan keyin yoki ertaga urinib ko'ring.")
                    else -> throw e
                }
            }
        }

        val cands = resp.optJSONArray("candidates")
        if (cands == null || cands.length() == 0) {
            throw RuntimeException("Gemini javob bermadi: ${resp.optJSONObject("promptFeedback")?.toString()?.take(200)}")
        }
        val content = cands.getJSONObject(0).optJSONObject("content")
            ?: JSONObject().put("role", "model").put("parts", JSONArray())
        if (!content.has("role")) content.put("role", "model")
        if (!content.has("parts")) content.put("parts", JSONArray())
        contents.put(content)

        val calls = mutableListOf<Call>()
        val parts = content.getJSONArray("parts")
        for (i in 0 until parts.length()) {
            val fc = parts.getJSONObject(i).optJSONObject("functionCall") ?: continue
            calls.add(Call(fc.optString("id", "c$i"), fc.getString("name"), fc.optJSONObject("args") ?: JSONObject()))
        }
        return calls
    }

    override fun results(res: List<Pair<Call, Obs>>) {
        val parts = JSONArray()
        for ((c, o) in res) {
            val fr = JSONObject().put("name", c.name).put("response", JSONObject().put("result", o.text))
            if (!c.id.startsWith("c")) fr.put("id", c.id)
            parts.put(JSONObject().put("functionResponse", fr))
        }
        // Skrinshot faqat oxirgi kuzatuvdan
        res.lastOrNull { it.second.imageB64 != null || it.second.ui != null }?.let { addObs(parts, it.second) }
        contents.put(JSONObject().put("role", "user").put("parts", parts))
        prune()
    }

    private fun prune() {
        var seen = 0
        for (i in contents.length() - 1 downTo 0) {
            val m = contents.getJSONObject(i)
            if (m.getString("role") != "user") continue
            val p = m.getJSONArray("parts")
            var has = false
            for (k in 0 until p.length()) {
                val x = p.getJSONObject(k)
                if (x.has("inlineData") || x.optString("text").startsWith(UI_MARK)) has = true
            }
            if (!has) continue
            seen++
            if (seen > KEEP_OBS) {
                val n = JSONArray()
                for (k in 0 until p.length()) {
                    val x = p.getJSONObject(k)
                    if (x.has("inlineData") || x.optString("text").startsWith(UI_MARK)) continue
                    n.put(x)
                }
                n.put(textPart(OLD_MARK))
                m.put("parts", n)
            }
        }
    }
}
