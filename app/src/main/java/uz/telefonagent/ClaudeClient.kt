package uz.telefonagent

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class ClaudeClient(private val apiKey: String) {

    fun nextAction(task: String, screenshotPng: ByteArray, width: Int, height: Int): JSONObject {
        val image = Base64.encodeToString(screenshotPng, Base64.NO_WRAP)
        val body = JSONObject().apply {
            put("model", "claude-sonnet-4-20250514")
            put("max_tokens", 1024)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", JSONArray().apply {
                        put(JSONObject().apply {
                            put("type", "text")
                            put("text", task)
                        })
                        put(JSONObject().apply {
                            put("type", "image")
                            put("source", JSONObject().apply {
                                put("type", "base64")
                                put("media_type", "image/png")
                                put("data", image)
                            })
                        })
                    })
                })
            })
        }

        val connection = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.setRequestProperty("x-api-key", apiKey)
        connection.setRequestProperty("anthropic-version", "2023-06-01")
        connection.setRequestProperty("content-type", "application/json")
        connection.doOutput = true
        connection.outputStream.use { it.write(body.toString().toByteArray()) }

        val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
        val response = stream.bufferedReader().use { it.readText() }
        if (connection.responseCode !in 200..299) throw Exception("Anthropic xatosi: $response")

        val root = JSONObject(response)
        val text = StringBuilder()
        val parts = root.optJSONArray("content") ?: JSONArray()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i)
            if (part?.optString("type") == "text") text.append(part.optString("text"))
        }
        return try {
            JSONObject(text.toString().substringAfter("{").let { "{$it" })
        } catch (_: Exception) {
            JSONObject().apply { put("action", "stop") }
        }
    }
}
