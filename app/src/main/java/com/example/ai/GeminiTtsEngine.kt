package com.example.ai

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import android.util.Log
import com.example.model.GeminiMaleVoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.sqrt

/**
 * Real Gemini Neural TTS playback engine supporting ALL 16 official Gemini male prebuilt voices.
 * Requests pure PCM/WAV audio via Gemini TTS API (v1beta) and streams directly to AudioTrack
 * with live RMS audio levels so the Max orb animates in sync with Gemini's Hindi male voice.
 */
class GeminiTtsEngine(
    private val onSpeakingChanged: (Boolean) -> Unit,
    private val onAudioLevel: (Float) -> Unit
) {
    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var isStopped = false

    fun stop() {
        isStopped = true
        val track = activeTrack
        activeTrack = null
        if (track != null) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
                track.stop()
                track.release()
            }
        }
        onAudioLevel(0f)
    }

    /**
     * Synthesizes [text] using the specified Gemini male voice name and plays it synchronously
     * on Dispatchers.IO. Returns true if Gemini TTS played successfully, or false if caller
     * should fall back to on-device Hindi TextToSpeech.
     */
    suspend fun speakBlocking(
        apiKey: String,
        text: String,
        voiceName: String,
        speechRate: Float
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val cleanText = sanitizeAndDedupe(text)
        if (cleanKey.isEmpty() || cleanText.isEmpty()) return@withContext false

        isStopped = false
        val safeVoice = GeminiMaleVoice.fromId(voiceName).id
        // Send ONLY the exact spoken text — adding director notes/instructions triggers
        // prompt echoing and repetition artifacts in Gemini TTS models.
        val payload = buildTtsPayload(cleanText, safeVoice)

        for (model in TTS_MODELS) {
            if (isStopped) return@withContext true
            try {
                if (streamTtsAndPlay(cleanKey, model, payload, speechRate)) {
                    return@withContext true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gemini TTS SSE stream $model failed: ${e.message}")
            }

            if (isStopped) return@withContext true
            try {
                val fallbackAudio = postTtsNonStreaming(cleanKey, model, payload)
                if (fallbackAudio != null) {
                    if (isStopped) return@withContext true
                    val (rawPcm, sampleRate) = stripWavHeaderIfPresent(
                        fallbackAudio.bytes,
                        fallbackAudio.sampleRate
                    )
                    if (rawPcm.isNotEmpty()) {
                        playPcm(rawPcm, sampleRate, speechRate)
                        return@withContext true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gemini TTS unary $model failed: ${e.message}")
            }
        }
        false
    }

    private data class AudioPayload(val bytes: ByteArray, val sampleRate: Int)

    private fun sanitizeAndDedupe(raw: String): String {
        val normalized = raw
            .replace(Regex("\\s+"), " ")
            .replace("**", "")
            .replace("*", "")
            .trim()
        if (normalized.isEmpty()) return ""

        // Split on Hindi/English sentence boundaries and drop exact consecutive duplicates
        val parts = normalized.split(SENTENCE_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parts.size <= 1) return normalized

        val seen = LinkedHashSet<String>()
        val result = mutableListOf<String>()
        for (part in parts) {
            val key = part.lowercase().replace(PUNCT_STRIP_REGEX, "").trim()
            if (key.isEmpty() || seen.add(key)) {
                result.add(part)
            }
        }
        return result.joinToString(" ").trim()
    }

    private fun buildTtsPayload(cleanText: String, voiceName: String): JSONObject {
        // Cap tokens to prevent runaway repetition loops in generative audio models
        val tokenCap = (cleanText.length * 8).coerceIn(256, 1280)
        return JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", cleanText))
                    )
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put("maxOutputTokens", tokenCap)
                    put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put(
                                "prebuiltVoiceConfig",
                                JSONObject().put("voiceName", voiceName)
                            )
                        )
                    )
                }
            )
        }
    }

    /**
     * Streams audio chunks over SSE and starts AudioTrack playback on the very first chunk
     * so voice replies begin almost instantaneously instead of waiting for full synthesis.
     */
    private fun streamTtsAndPlay(
        apiKey: String,
        model: String,
        payload: JSONObject,
        speechRate: Float
    ): Boolean {
        val url = URL("$BASE_URL/$model:streamGenerateContent?alt=sse")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("x-goog-api-key", apiKey)
        }

        var track: AudioTrack? = null
        var receivedAnyAudio = false
        var firstChunk = true

        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                Log.w(TAG, "TTS SSE HTTP $code on $model: ${errBody.take(200)}")
                return false
            }

            conn.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (rawLine in lines) {
                    if (isStopped) break
                    if (!rawLine.startsWith("data:")) continue
                    val jsonStr = rawLine.removePrefix("data:").trim()
                    if (jsonStr.isEmpty() || jsonStr == "[DONE]") continue

                    val chunk = extractInlineAudio(jsonStr) ?: continue
                    val (pcmChunk, rate) = if (firstChunk) {
                        firstChunk = false
                        stripWavHeaderIfPresent(chunk.bytes, chunk.sampleRate)
                    } else {
                        chunk.bytes to chunk.sampleRate
                    }
                    if (pcmChunk.isEmpty()) continue

                    if (track == null) {
                        track = createStreamingTrack(rate, speechRate)
                        activeTrack = track
                        onSpeakingChanged(true)
                        track?.play()
                    }
                    receivedAnyAudio = true
                    track?.let { writePcmChunked(it, pcmChunk) }
                }
            }

            if (track != null && !isStopped) {
                runCatching { track?.stop() }
            }
            receivedAnyAudio || isStopped
        } finally {
            conn.disconnect()
            if (track != null) {
                if (activeTrack === track) {
                    activeTrack = null
                }
                runCatching { track?.release() }
                onAudioLevel(0f)
                onSpeakingChanged(false)
            }
        }
    }

    private fun postTtsNonStreaming(
        apiKey: String,
        model: String,
        payload: JSONObject
    ): AudioPayload? {
        val url = URL("$BASE_URL/$model:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }

        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                Log.w(TAG, "TTS HTTP $code on $model: ${errBody.take(220)}")
                return null
            }

            val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            extractInlineAudio(raw)
        } finally {
            conn.disconnect()
        }
    }

    private fun extractInlineAudio(rawJson: String): AudioPayload? {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val candidates = root.optJSONArray("candidates") ?: return null
        val parts = candidates.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts") ?: return null

        for (i in 0 until parts.length()) {
            val inlineData = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
            val mimeType = inlineData.optString("mimeType")
            val dataB64 = inlineData.optString("data")
            if (dataB64.isNotBlank()) {
                val bytes = Base64.decode(dataB64, Base64.DEFAULT)
                val rate = parseSampleRate(mimeType)
                return AudioPayload(bytes, rate)
            }
        }
        return null
    }

    private fun parseSampleRate(mimeType: String): Int {
        val match = SAMPLE_RATE_REGEX.find(mimeType)
        val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (parsed != null && parsed in 8000..48000) parsed else DEFAULT_SAMPLE_RATE
    }

    private fun stripWavHeaderIfPresent(bytes: ByteArray, defaultRate: Int): Pair<ByteArray, Int> {
        if (bytes.size > 44 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        ) {
            val wavRate = (bytes[24].toInt() and 0xFF) or
                ((bytes[25].toInt() and 0xFF) shl 8) or
                ((bytes[26].toInt() and 0xFF) shl 16) or
                ((bytes[27].toInt() and 0xFF) shl 24)
            val safeRate = if (wavRate in 8000..48000) wavRate else defaultRate
            return bytes.copyOfRange(44, bytes.size) to safeRate
        }
        return bytes to defaultRate
    }

    private fun createStreamingTrack(sampleRate: Int, speechRate: Float): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuf)
            .build()

        val safeRate = speechRate.coerceIn(0.80f, 1.35f)
        if (kotlin.math.abs(safeRate - 1.0f) > 0.03f) {
            runCatching {
                track.playbackParams = track.playbackParams.setSpeed(safeRate)
            }
        }
        return track
    }

    private fun writePcmChunked(track: AudioTrack, pcmData: ByteArray) {
        var offset = 0
        val chunkSize = 2048
        while (offset < pcmData.size && !isStopped) {
            val len = minOf(chunkSize, pcmData.size - offset)
            val written = runCatching { track.write(pcmData, offset, len) }.getOrDefault(-1)
            if (written <= 0) break
            onAudioLevel(computeRmsLevel(pcmData, offset, written))
            offset += written
        }
    }

    private fun playPcm(pcmData: ByteArray, sampleRate: Int, speechRate: Float) {
        val track = createStreamingTrack(sampleRate, speechRate)
        activeTrack = track
        onSpeakingChanged(true)

        try {
            track.play()
            writePcmChunked(track, pcmData)
            if (!isStopped) {
                runCatching { track.stop() }
            }
        } catch (e: Exception) {
            Log.e(TAG, "AudioTrack playback error", e)
        } finally {
            if (activeTrack === track) {
                activeTrack = null
            }
            runCatching { track.release() }
            onAudioLevel(0f)
            onSpeakingChanged(false)
        }
    }

    private fun computeRmsLevel(pcm: ByteArray, offset: Int, length: Int): Float {
        var sumSq = 0.0
        var samples = 0
        var i = offset
        while (i + 1 < offset + length) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val normalized = sample / 32768.0
            sumSq += normalized * normalized
            samples++
            i += 2
        }
        if (samples == 0) return 0f
        val rms = sqrt(sumSq / samples)
        return (rms * 3.4).toFloat().coerceIn(0f, 1f)
    }

    private companion object {
        const val TAG = "GeminiTtsEngine"
        const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        const val DEFAULT_SAMPLE_RATE = 24000
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 18_000
        val SAMPLE_RATE_REGEX = Regex("rate=(\\d+)")
        val SENTENCE_SPLIT_REGEX = Regex("(?<=[।.!?])\\s+")
        val PUNCT_STRIP_REGEX = Regex("[।.,!?;:\"'`~()\\[\\]{}\\-—]+")
        val TTS_MODELS = listOf(
            "gemini-3.8-flash-tts",
            "gemini-3.1-flash-tts-preview"
        )
    }
}
