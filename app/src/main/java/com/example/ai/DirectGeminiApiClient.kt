package com.example.ai

import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import com.example.model.MaxActionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lightweight REST client for the user-provided Gemini API key fallback.
 * Used ONLY when Firebase AI Logic (google-services.json) is not bundled in the APK
 * and the user has explicitly entered their own API key in Systems -> AI Brain.
 */
object DirectGeminiApiClient {

    private const val TAG = "DirectGeminiApi"
    private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val FAST_MODEL = "gemini-3.5-flash-lite"
    private const val VISION_MODEL = "gemini-3.8-flash"
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 30_000

    suspend fun generateDecisionJson(
        apiKey: String,
        systemPrompt: String,
        userPrompt: String
    ): String = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemPrompt))
                )
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                    }
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("responseMimeType", "application/json")
                    put("responseSchema", buildDecisionSchemaJson())
                    put("maxOutputTokens", 384)
                    put("temperature", 0.25)
                    put("thinkingConfig", JSONObject().put("thinkingLevel", "MINIMAL"))
                }
            )
        }

        val text = try {
            callWithFallback(
                apiKey = apiKey,
                primaryModel = FAST_MODEL,
                fallbackModel = VISION_MODEL,
                payload = body
            )
        } catch (e: HttpStatusException) {
            if (e.code == 400 && e.message.orEmpty().contains("thinking", ignoreCase = true)) {
                body.optJSONObject("generationConfig")?.remove("thinkingConfig")
                callWithFallback(
                    apiKey = apiKey,
                    primaryModel = FAST_MODEL,
                    fallbackModel = VISION_MODEL,
                    payload = body
                )
            } else {
                throw e
            }
        }
        if (text.isBlank()) {
            throw IllegalStateException("Gemini API ne khali response diya. Dobara try karein.")
        }
        text
    }

    suspend fun analyzeImage(
        apiKey: String,
        systemPrompt: String,
        bitmap: Bitmap,
        userPrompt: String
    ): String = withContext(Dispatchers.IO) {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 82, baos)
        val encodedImage = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

        val parts = JSONArray()
            .put(
                JSONObject().put(
                    "inlineData",
                    JSONObject().apply {
                        put("mimeType", "image/jpeg")
                        put("data", encodedImage)
                    }
                )
            )
            .put(JSONObject().put("text", userPrompt))

        val body = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemPrompt))
                )
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", parts)
                    }
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("maxOutputTokens", 1024)
                }
            )
        }

        val text = callWithFallback(
            apiKey = apiKey,
            primaryModel = VISION_MODEL,
            fallbackModel = FAST_MODEL,
            payload = body
        )
        if (text.isBlank()) {
            throw IllegalStateException("Vision response khali aaya.")
        }
        text
    }

    private fun callWithFallback(
        apiKey: String,
        primaryModel: String,
        fallbackModel: String,
        payload: JSONObject
    ): String {
        return try {
            postGenerateContent(apiKey, primaryModel, payload)
        } catch (e: HttpStatusException) {
            if (e.code == 400 || e.code == 401 || e.code == 403) {
                throw e
            }
            Log.w(TAG, "Primary model $primaryModel failed (${e.code}), trying $fallbackModel")
            postGenerateContent(apiKey, fallbackModel, payload)
        }
    }

    private fun postGenerateContent(
        apiKey: String,
        model: String,
        payload: JSONObject
    ): String {
        val url = URL("$BASE_URL/$model:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            // Send key via header instead of query parameter so it never leaks in URLs
            setRequestProperty("x-goog-api-key", apiKey.trim())
        }

        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val rawBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                val apiMsg = runCatching {
                    JSONObject(rawBody).optJSONObject("error")?.optString("message").orEmpty()
                }.getOrDefault("")
                val friendly = when (code) {
                    400 -> if (apiMsg.contains("API key", ignoreCase = true)) {
                        "Gemini API Key invalid hai. Systems -> AI Brain mein sahi key daalein."
                    } else {
                        apiMsg.ifBlank { "Gemini request rejected (400)." }
                    }
                    401, 403 -> "Gemini API Key galat hai ya permission nahi hai ($code)."
                    429 -> "Gemini API quota/rate limit hit ho gaya (429). Thodi der baad try karein."
                    else -> apiMsg.ifBlank { "Gemini server error ($code)." }
                }
                throw HttpStatusException(code, friendly)
            }

            extractText(rawBody)
        } finally {
            conn.disconnect()
        }
    }

    private fun extractText(rawJson: String): String {
        val root = JSONObject(rawJson)
        val candidates = root.optJSONArray("candidates") ?: return ""
        val first = candidates.optJSONObject(0) ?: return ""
        val content = first.optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""
        val builder = StringBuilder()
        for (i in 0 until parts.length()) {
            val text = parts.optJSONObject(i)?.optString("text").orEmpty()
            if (text.isNotEmpty()) {
                builder.append(text)
            }
        }
        return builder.toString().trim()
    }

    private fun buildDecisionSchemaJson(): JSONObject {
        val enumValues = JSONArray()
        MaxActionType.entries.forEach { enumValues.put(it.name) }

        val actionProps = JSONObject()
            .put("type", JSONObject().put("type", "STRING").put("enum", enumValues))
            .put("target", JSONObject().put("type", "STRING"))
            .put("extra", JSONObject().put("type", "STRING"))
            .put("autoSubmit", JSONObject().put("type", "BOOLEAN"))

        val actionItem = JSONObject()
            .put("type", "OBJECT")
            .put("properties", actionProps)
            .put("required", JSONArray().put("type").put("target"))

        return JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject()
                    .put("replyText", JSONObject().put("type", "STRING"))
                    .put(
                        "actions",
                        JSONObject()
                            .put("type", "ARRAY")
                            .put("items", actionItem)
                    )
            )
            .put("required", JSONArray().put("replyText").put("actions"))
    }

    private class HttpStatusException(val code: Int, message: String) : RuntimeException(message)
}
