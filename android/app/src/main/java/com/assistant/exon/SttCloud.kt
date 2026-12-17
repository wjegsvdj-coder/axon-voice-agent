package com.assistant.exon

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Cloud listening: records raw 16 kHz mono PCM, cuts on silence, sends the clip to
 * Gemini for a clean Hindi transcript. Better than the system recogniser for Hindi,
 * names and numbers, and it works when the device has no Google speech service.
 *
 * Requires GEMINI_API_KEY in Memory/prefs. Never logs the key.
 */
class SttCloud(
    private val ctx: Context,
    private val apiKey: String,
    private val onText: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    companion object {
        private const val TAG = "ExonSttCloud"
        private const val RATE = 16000
        private const val SILENCE_MS = 900
        private const val MAX_MS = 15000
        private const val MIN_MS = 600
        private const val MODEL = "gemini-omni-flash-preview"
    }

    private var rec: AudioRecord? = null
    private var loop: Thread? = null
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        loop = thread(name = "exon-stt", isDaemon = true) { capture() }
    }

    fun stop() {
        running = false
        try { rec?.stop() } catch (_: Exception) {}
        try { rec?.release() } catch (_: Exception) {}
        rec = null
    }

    private fun capture() {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferSize = maxOf(minBuf, RATE / 2)
        val record = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize)
        } catch (e: Exception) {
            onError("audio record failed: ${e.message}"); return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            onError("microphone unavailable"); return
        }
        rec = record
        try { record.startRecording() } catch (e: Exception) { onError("start failed: ${e.message}"); return }

        val chunk = ShortArray(RATE / 10)      // 100 ms
        var voiced = ByteArrayOutputStream()
        var silenceRun = 0
        var totalSamples = 0
        var speaking = false

        while (running) {
            val n = record.read(chunk, 0, chunk.size)
            if (n <= 0) continue
            var sum = 0.0
            for (i in 0 until n) sum += (chunk[i].toDouble() * chunk[i])
            val rms = sqrt(sum / n)
            val loud = rms > 900.0

            if (loud) {
                speaking = true
                silenceRun = 0
            } else if (speaking) {
                silenceRun += 100
            }

            if (speaking) {
                val bytes = ByteArray(n * 2)
                for (i in 0 until n) {
                    val v = chunk[i].toInt()
                    bytes[i * 2] = (v and 0xFF).toByte()
                    bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
                }
                voiced.write(bytes)
                totalSamples += n
            }

            val tooLong = totalSamples / (RATE / 1000) >= MAX_MS
            val done = speaking && silenceRun >= SILENCE_MS
            if (done || tooLong) {
                val ms = totalSamples / (RATE / 1000)
                val pcm = voiced.toByteArray()
                voiced = ByteArrayOutputStream(); totalSamples = 0; silenceRun = 0; speaking = false
                if (ms >= MIN_MS && pcm.isNotEmpty()) transcribe(pcm)
            }
        }
        try { record.stop() } catch (_: Exception) {}
        try { record.release() } catch (_: Exception) {}
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val dataLen = pcm.size
        fun le32(v: Int) { out.write(byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(), ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte())) }
        fun le16(v: Int) { out.write(byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())) }
        out.write("RIFF".toByteArray()); le32(36 + dataLen); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le32(16); le16(1); le16(1); le32(RATE); le32(RATE * 2); le16(2); le16(16)
        out.write("data".toByteArray()); le32(dataLen); out.write(pcm)
        return out.toByteArray()
    }

    private fun transcribe(pcm: ByteArray) {
        try {
            val b64 = Base64.encodeToString(wav(pcm), Base64.NO_WRAP)
            val body = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(
                    JSONObject().apply {
                        put("text", "Transcribe this Hindi speech exactly. Return only the transcript, no punctuation changes, no commentary. If it is English, return English.")
                    }
                ).put(JSONObject().put("inline_data", JSONObject().apply {
                    put("mime_type", "audio/wav"); put("data", b64)
                })))))
                put("generationConfig", JSONObject().put("temperature", 0.0))
            }
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
                connectTimeout = 20000
                readTimeout = 40000
            }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (code !in 200..299) { onError("transcribe $code"); return }
            val parts = JSONObject(text)
                .getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            val out = buildString {
                for (i in 0 until parts.length()) append(parts.getJSONObject(i).optString("text", ""))
            }.trim()
            if (out.isNotEmpty()) onText(out)
        } catch (e: Exception) {
            Log.w(TAG, "transcribe failed: ${e.message}")
            onError(e.message ?: "transcribe failed")
        }
    }
}
