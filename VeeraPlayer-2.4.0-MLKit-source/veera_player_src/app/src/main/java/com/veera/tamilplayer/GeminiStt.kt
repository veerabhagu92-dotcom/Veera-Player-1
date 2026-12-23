package com.veera.tamilplayer

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger

/**
 * ONLINE audio -> Tamil subtitles using the Gemini API (user's own free API key).
 * Audio is cut in ~2.5 minute chunks (16 kHz mono WAV) and each chunk comes back as timed Tamil lines.
 * Works for Tamil speech and for any other language (it is translated to Tamil).
 * Starts at the current playing position, then goes back to the beginning.
 */
object GeminiStt {
    const val DEFAULT_MODEL = "gemini-3.8-flash"
    private const val CHUNK_SEC = 150
    private const val MIN_CHUNK_BYTES = 32000            // < 1 s of audio: not worth a request

    class KeyException(msg: String) : Exception(msg)

    private const val PROMPT =
        "You are a subtitle generator. Listen to this audio clip from a movie or video. " +
            "Transcribe all spoken dialogue and write it as TAMIL subtitles in Tamil script " +
            "(if the speech is in another language, translate it into natural spoken Tamil). " +
            "Keep every line short (max about 70 characters); split long sentences into several lines. " +
            "Ignore music and sound effects. " +
            "Return ONLY a JSON array of objects like {\"start\": 1.5, \"end\": 3.2, \"text\": \"...\"} " +
            "where start and end are numbers in seconds counted from the START OF THIS CLIP, in time order. " +
            "If there is no speech return []."

    private fun wav(pcm: ByteArray, len: Int): ByteArray {
        val out = ByteArray(44 + len)
        fun w32(o: Int, v: Int) { for (i in 0 until 4) out[o + i] = ((v shr (8 * i)) and 0xFF).toByte() }
        fun w16(o: Int, v: Int) { out[o] = (v and 0xFF).toByte(); out[o + 1] = ((v shr 8) and 0xFF).toByte() }
        "RIFF".toByteArray().copyInto(out, 0)
        w32(4, 36 + len)
        "WAVEfmt ".toByteArray().copyInto(out, 8)
        w32(16, 16); w16(20, 1); w16(22, 1)
        w32(24, 16000); w32(28, 32000); w16(32, 2); w16(34, 16)
        "data".toByteArray().copyInto(out, 36)
        w32(40, len)
        System.arraycopy(pcm, 0, out, 44, len)
        return out
    }

    private fun num(o: JSONObject, k: String): Double {
        val v = o.opt(k)
        if (v is Number) return v.toDouble()
        if (v is String) {
            val p = v.trim().split(":")
            return try {
                var x = 0.0
                for (q in p) x = x * 60 + q.toDouble()
                x
            } catch (_: Exception) { 0.0 }
        }
        return 0.0
    }

    private fun parse(text: String): List<Triple<Double, Double, String>> {
        var t = text.trim()
        if (t.startsWith("```")) t = t.substringAfter('\n').substringBeforeLast("```").trim()
        val a = JSONArray(t)
        val out = ArrayList<Triple<Double, Double, String>>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val tx = o.optString("text", "").trim()
            if (tx.isEmpty()) continue
            val s = num(o, "start")
            out.add(Triple(s, maxOf(num(o, "end"), s + 0.8), tx))
        }
        return out
    }

    private fun ask(key: String, model: String, wav: ByteArray): List<Triple<Double, Double, String>> {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", PROMPT))
                .put(JSONObject().put("inline_data", JSONObject()
                    .put("mime_type", "audio/wav")
                    .put("data", Base64.encodeToString(wav, Base64.NO_WRAP)))))))
            .put("generationConfig", JSONObject()
                .put("responseMimeType", "application/json")
                .put("temperature", 0.2))
            .toString().toByteArray(Charsets.UTF_8)

        val waits = longArrayOf(3000, 8000, 15000, 25000)
        var last = "network"
        for (attempt in 0..waits.size) {
            try {
                val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    .openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 150000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", key)
                c.outputStream.use { it.write(body) }
                val code = c.responseCode
                if (code == 200) {
                    val resp = c.inputStream.bufferedReader().use { it.readText() }
                    val parts = JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
                        .getJSONObject("content").getJSONArray("parts")
                    val sb = StringBuilder()
                    for (i in 0 until parts.length()) {
                        val p = parts.getJSONObject(i)
                        if (!p.optBoolean("thought", false)) sb.append(p.optString("text", ""))
                    }
                    return parse(sb.toString())
                }
                val err = try { c.errorStream?.bufferedReader()?.use { it.readText() } ?: "" } catch (_: Exception) { "" }
                val msg = try { JSONObject(err).getJSONObject("error").optString("message", "") } catch (_: Exception) { "" }
                if (code == 400 || code == 401 || code == 403 || code == 404) {
                    throw KeyException("Gemini HTTP $code: ${msg.take(120)}\n(API key / model name check pannunga — 🎙 > 🔑)")
                }
                last = "HTTP $code ${msg.take(80)}"      // 429 / 5xx -> wait and retry
            } catch (e: KeyException) {
                throw e
            } catch (e: org.json.JSONException) {
                last = "Gemini reply padikka mudiyala"     // bad JSON: retry once or twice
                if (attempt >= 1) return emptyList()
            } catch (e: IOException) {
                last = e.message ?: "network"
            }
            if (attempt < waits.size) Thread.sleep(waits[attempt])
        }
        throw IOException("Gemini: $last")
    }

    fun run(
        ctx: Context, uri: Uri, track: Int, key: String, model: String, startAtUs: Long,
        alive: () -> Boolean, onProg: (Float) -> Unit, onCue: (Cue) -> Unit
    ) {
        val durUs = SpeechSubs.durationUsPublic(ctx, uri, track)
        val at = if (durUs > 0 && startAtUs > durUs - 30_000_000L) 0L else startAtUs
        val ranges = if (at >= 15_000_000L) listOf(Pair(at, -1L), Pair(0L, at)) else listOf(Pair(0L, -1L))
        val totalChunks = if (durUs > 0) maxOf(1, (durUs / 1_000_000L / CHUNK_SEC).toInt() + 1) else 0
        val done = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(2)
        val slots = 3
        val sem = Semaphore(slots)
        val errors = ConcurrentLinkedQueue<Throwable>()
        try {
            for ((from, to) in ranges) {
                SpeechSubs.decodeRange(ctx, uri, track, from, to, durUs, CHUNK_SEC * 32000, alive, { }) { buf, len, startSec ->
                    errors.firstOrNull()?.let { throw it }
                    if (len >= MIN_CHUNK_BYTES) {
                        sem.acquire()
                        val copy = buf.copyOf(len)
                        pool.execute {
                            try {
                                if (alive()) {
                                    val lines = ask(key, model, wav(copy, copy.size))
                                    val clipLen = copy.size / 32000.0
                                    for ((s, e, t) in lines) {
                                        val ss = s.coerceIn(0.0, clipLen)
                                        val c = Cue(startSec + ss, startSec + maxOf(e, ss + 0.8), t)
                                        c.ta = t
                                        onCue(c)
                                    }
                                }
                            } catch (t: Throwable) {
                                errors.add(t)
                            } finally {
                                val d = done.incrementAndGet()
                                if (totalChunks > 0) onProg(minOf(1f, d.toFloat() / totalChunks))
                                sem.release()
                            }
                        }
                    }
                }
            }
            sem.acquire(slots)     // wait until every chunk finished
        } finally {
            pool.shutdownNow()
        }
        errors.firstOrNull()?.let { throw it }
    }
}
