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
        val cleanText = text.trim()
        if (cleanKey.isEmpty() || cleanText.isEmpty()) return@withContext false

        isStopped = false
        val safeVoice = GeminiMaleVoice.fromId(voiceName).id
        val styleHint = if (speechRate >= 1.15f) {
            "slightly brisk, crisp"
        } else if (speechRate <= 0.9f) {
            "calm, deliberate"
        } else {
            "natural, poised"
        }

        val instruction =
            "Speak the following text verbatim in a warm, dignified, Tony Stark JARVIS-style male voice " +
                "with crystal-clear, pure Hindi pronunciation and a $styleHint pace. " +
                "Do not add or omit any words:\n$cleanText"

        val audioResult = fetchAudioBytes(cleanKey, safeVoice, instruction) ?: return@withContext false
        if (isStopped) return@withContext true

        val (rawPcm, sampleRate) = stripWavHeaderIfPresent(audioResult.bytes, audioResult.sampleRate)
        if (rawPcm.isEmpty()) return@withContext false

        playPcm(rawPcm, sampleRate)
        true
    }

    private data class AudioPayload(val bytes: ByteArray, val sampleRate: Int)

    private fun fetchAudioBytes(
        apiKey: String,
        voiceName: String,
        prompt: String
    ): AudioPayload? {
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", prompt))
                    )
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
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

        for (model in TTS_MODELS) {
            try {
                val result = postTtsRequest(apiKey, model, payload)
                if (result != null) return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gemini TTS model $model failed: ${e.message}")
            }
        }
        return null
    }

    private fun postTtsRequest(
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
            val root = JSONObject(raw)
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
            null
        } finally {
            conn.disconnect()
        }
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

    private fun playPcm(pcmData: ByteArray, sampleRate: Int) {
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

        activeTrack = track
        onSpeakingChanged(true)

        try {
            track.play()
            var offset = 0
            val chunkSize = 2048
            while (offset < pcmData.size && !isStopped) {
                val len = minOf(chunkSize, pcmData.size - offset)
                val written = track.write(pcmData, offset, len)
                if (written <= 0) break
                onAudioLevel(computeRmsLevel(pcmData, offset, written))
                offset += written
            }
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
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 22_000
        val SAMPLE_RATE_REGEX = Regex("rate=(\\d+)")
        val TTS_MODELS = listOf(
            "gemini-3.8-flash-tts",
            "gemini-3.1-flash-tts-preview"
        )
    }
}
