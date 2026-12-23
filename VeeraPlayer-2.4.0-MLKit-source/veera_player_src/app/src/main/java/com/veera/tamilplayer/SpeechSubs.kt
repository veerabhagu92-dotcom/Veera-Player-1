package com.veera.tamilplayer

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

class AudioTrackInfo(val index: Int, val lang: String, val mime: String) {
    /** "en" / "ja" / "hi" / "ta" or "" when the track has no usable language tag. */
    val code: String
        get() = when (lang.substringBefore('-').lowercase()) {
            "en", "eng", "english" -> "en"
            "ja", "jpn", "jp", "japanese" -> "ja"
            "hi", "hin", "hindi" -> "hi"
            "ta", "tam", "tamil" -> "ta"
            else -> ""
        }
    val label: String
        get() = "Audio ${index + 1} · ${if (lang.isEmpty()) "?" else lang} · ${mime.removePrefix("audio/")}"
}

/** Audio -> text (offline, Vosk). Used when a video has no text subtitles. */
object SpeechSubs {

    fun audioTracks(ctx: Context, uri: Uri): List<AudioTrackInfo> {
        val out = ArrayList<AudioTrackInfo>()
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return out
        pfd.use {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(it.fileDescriptor)
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (m.startsWith("audio/")) {
                        val l = if (f.containsKey(MediaFormat.KEY_LANGUAGE)) (f.getString(MediaFormat.KEY_LANGUAGE) ?: "") else ""
                        out.add(AudioTrackInfo(i, l.lowercase(), m))
                    }
                }
            } finally {
                ex.release()
            }
        }
        return out
    }

    private fun modelName(code: String) = when (code) {
        "ja" -> "vosk-model-small-ja-0.22"
        "hi" -> "vosk-model-small-hi-0.22"
        else -> "vosk-model-small-en-us-0.15"
    }

    fun ensureModel(ctx: Context, code: String, prog: (String, Float) -> Unit): File {
        val name = modelName(code)
        val root = File(ctx.filesDir, "models")
        root.mkdirs()
        val dir = File(root, name)
        val ok = File(root, "$name.ok")
        if (ok.exists() && dir.isDirectory) return dir
        dir.deleteRecursively()
        val zip = File(root, "$name.zip")

        val c = URL("https://alphacephei.com/vosk/models/$name.zip").openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        try {
            if (c.responseCode != 200) throw IllegalStateException("Model download fail: HTTP ${c.responseCode}")
            val total = c.contentLengthLong
            c.inputStream.use { ins ->
                FileOutputStream(zip).use { os ->
                    val buf = ByteArray(64 * 1024)
                    var got = 0L
                    var lastP = -1
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                        got += n
                        if (total > 0) {
                            val p = (got * 100 / total).toInt()
                            if (p != lastP) {
                                lastP = p
                                prog("Speech model download (one-time)", got.toFloat() / total)
                            }
                        }
                    }
                }
            }
        } finally {
            c.disconnect()
        }

        prog("Model unzip aaguthu…", -1f)
        val rootPath = root.canonicalPath
        ZipInputStream(FileInputStream(zip)).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                val target = File(root, e.name)
                if (!target.canonicalPath.startsWith(rootPath)) continue
                if (e.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { zis.copyTo(it) }
                }
            }
        }
        zip.delete()
        if (!dir.isDirectory) throw IllegalStateException("Model folder kidaikala")
        ok.writeText("ok")
        return dir
    }

    private fun emit(json: String, off: Double, code: String, onCue: (Cue) -> Unit) {
        val arr = try { JSONObject(json).optJSONArray("result") } catch (_: Exception) { null } ?: return
        val ja = code == "ja"
        var ws = ArrayList<Triple<String, Double, Double>>()
        fun flush() {
            if (ws.isEmpty()) return
            val txt = ws.joinToString(if (ja) "" else " ") { it.first }.trim()
            if (txt.isNotEmpty()) {
                val t = if (code == "en") txt.replaceFirstChar { c -> c.uppercase() } else txt
                onCue(Cue(off + ws.first().second, off + ws.last().third + 0.25, t))
            }
            ws = ArrayList()
        }
        for (i in 0 until arr.length()) {
            val w = arr.getJSONObject(i)
            val s = w.optDouble("start")
            val e = w.optDouble("end")
            val word = w.optString("word")
            if (ws.isNotEmpty() && (ws.size >= 9 || s - ws.last().third > 0.7 || e - ws.first().second > 5.5)) flush()
            ws.add(Triple(word, s, e))
        }
        flush()
    }

    private fun durationUs(ctx: Context, uri: Uri, track: Int): Long {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return 0L
        pfd.use {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(it.fileDescriptor)
                val f = ex.getTrackFormat(track)
                return if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
            } catch (_: Exception) {
                return 0L
            } finally {
                ex.release()
            }
        }
    }

    /** ranges (startUs, endUs) ; endUs = -1 means "until the end of the track". */
    private fun plan(durUs: Long, startAtUs: Long, parallel: Boolean): List<Pair<Long, Long>> {
        if (startAtUs >= 15_000_000L) {
            // start where the person is watching, then go back and cover the beginning
            return listOf(Pair(startAtUs, -1L), Pair(0L, startAtUs))
        }
        if (parallel && durUs > 5 * 60 * 1_000_000L) {
            val mid = durUs / 2
            return listOf(Pair(0L, mid), Pair(mid, -1L))
        }
        return listOf(Pair(0L, -1L))
    }

    /**
     * Speech -> text (Vosk). Starts from startAtUs (current playing position) and then wraps
     * to the beginning. On phones with 4+ cores both parts run in parallel, sharing one model.
     * onCue may be called from 2 threads.
     */
    fun transcribe(
        ctx: Context, uri: Uri, track: Int, model: Model, code: String, startAtUs: Long,
        onProg: (Float) -> Unit, onCue: (Cue) -> Unit, alive: () -> Boolean
    ) {
        val durUs = durationUs(ctx, uri, track)
        val cores = Runtime.getRuntime().availableProcessors()
        val parallel = cores >= 4
        val at = if (durUs > 0 && startAtUs > durUs - 30_000_000L) 0L else startAtUs
        val ranges = plan(durUs, at, parallel)
        val weights = FloatArray(ranges.size) { i ->
            val (f, t) = ranges[i]
            val end = if (t > 0) t else durUs
            if (durUs > 0 && end > f) (end - f).toFloat() / durUs else 1f / ranges.size
        }
        val prog = FloatArray(ranges.size)
        fun report(i: Int, p: Float) {
            synchronized(prog) {
                prog[i] = p
                var tot = 0f
                for (k in prog.indices) tot += prog[k] * weights[k]
                onProg(minOf(1f, tot / weights.sum()))
            }
        }
        if (!parallel || ranges.size == 1) {
            ranges.forEachIndexed { i, r ->
                transcribeRange(ctx, uri, track, model, code, r.first, r.second, durUs, { p -> report(i, p) }, onCue, alive)
            }
            return
        }
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val threads = ranges.mapIndexed { i, r ->
            Thread {
                try {
                    transcribeRange(ctx, uri, track, model, code, r.first, r.second, durUs, { p -> report(i, p) }, onCue, alive)
                } catch (t: Throwable) {
                    errors.add(t)
                }
            }.also { it.start() }
        }
        threads.forEach { it.join() }
        val first = errors.firstOrNull()
        if (first != null) throw first
    }

    private fun transcribeRange(
        ctx: Context, uri: Uri, track: Int, model: Model, code: String,
        startUs: Long, endUs: Long, durUs: Long,
        onProg: (Float) -> Unit, onCue: (Cue) -> Unit, alive: () -> Boolean
    ) {
        val rec = Recognizer(model, 16000f)
        try {
            rec.setWords(true)
            var base = -1.0
            var lastStart = 0.0
            decodeRange(ctx, uri, track, startUs, endUs, durUs, 32000, alive, onProg) { buf, len, chunkStart ->
                if (base < 0) base = chunkStart
                lastStart = base
                if (rec.acceptWaveForm(buf, len)) emit(rec.result, maxOf(0.0, base), code, onCue)
            }
            emit(rec.finalResult, maxOf(0.0, if (base < 0) lastStart else base), code, onCue)
        } finally {
            try { rec.close() } catch (_: Exception) {}
        }
    }

    /**
     * Decode one audio track range to 16 kHz mono PCM16 and hand it out in chunks of chunkBytes.
     * sink(buf, len, chunkStartSec): chunkStartSec = presentation time (s) of the chunk's first sample.
     */
    fun decodeRange(
        ctx: Context, uri: Uri, track: Int,
        startUs: Long, endUs: Long, durUs: Long, chunkBytes: Int,
        alive: () -> Boolean, onProg: (Float) -> Unit,
        sink: (ByteArray, Int, Double) -> Unit
    ) {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("File open aagala")
        pfd.use {
            val ex = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                ex.setDataSource(it.fileDescriptor)
                ex.selectTrack(track)
                if (startUs > 0) ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val fmt = ex.getTrackFormat(track)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: throw IllegalStateException("Audio format theriyala")
                val cd = try {
                    MediaCodec.createDecoderByType(mime)
                } catch (e: Exception) {
                    throw IllegalStateException("Indha audio format ($mime) phone-la decode panna mudiyala. Vera audio track try pannunga.")
                }
                codec = cd
                cd.configure(fmt, null, null, 0)
                cd.start()

                var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var chs = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var step = sr / 16000.0
                var acc = 0f
                var cnt = 0
                var phase = 0.0
                var t0 = -1.0
                var outSamples = 0L          // 16 kHz samples produced so far
                var chunkStartSamples = 0L
                val info = MediaCodec.BufferInfo()
                val buf = ByteArray(chunkBytes)
                var bl = 0
                var inDone = false
                var outDone = false
                var lastP = 0f
                val rangeEnd = if (endUs > 0) endUs else durUs
                val span = if (rangeEnd > startUs) (rangeEnd - startUs).toFloat() else 0f

                fun flushChunk() {
                    if (bl > 0) sink(buf, bl, maxOf(0.0, t0) + chunkStartSamples / 16000.0)
                    bl = 0
                    chunkStartSamples = outSamples
                }

                while (!outDone) {
                    if (!alive()) throw kotlinx.coroutines.CancellationException("stopped")
                    if (!inDone) {
                        val ii = cd.dequeueInputBuffer(5000)
                        if (ii >= 0) {
                            val st = ex.sampleTime
                            if (st < 0 || (endUs > 0 && st >= endUs)) {
                                cd.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inDone = true
                            } else {
                                val ib = cd.getInputBuffer(ii)!!
                                val n = ex.readSampleData(ib, 0)
                                if (n < 0) {
                                    cd.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inDone = true
                                } else {
                                    cd.queueInputBuffer(ii, 0, n, st, 0)
                                    ex.advance()
                                }
                            }
                        }
                    }
                    val oi = cd.dequeueOutputBuffer(info, 5000)
                    if (oi >= 0) {
                        val ob = cd.getOutputBuffer(oi)!!
                        if (info.size > 0) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            val sb = ob.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            if (t0 < 0) t0 = info.presentationTimeUs / 1e6
                            val frames = sb.remaining() / chs
                            for (f in 0 until frames) {
                                var sum = 0
                                for (c in 0 until chs) sum += sb.get()
                                acc += sum / chs.toFloat()
                                cnt++
                                phase += 1.0
                                if (phase >= step) {
                                    val v = (acc / cnt).toInt().coerceIn(-32768, 32767)
                                    buf[bl++] = (v and 0xFF).toByte()
                                    buf[bl++] = ((v shr 8) and 0xFF).toByte()
                                    outSamples++
                                    acc = 0f
                                    cnt = 0
                                    phase -= step
                                    if (bl >= buf.size) flushChunk()
                                }
                            }
                            if (span > 0) {
                                val p = ((info.presentationTimeUs - startUs).toFloat() / span).coerceIn(0f, 1f)
                                if (p - lastP >= 0.01f) {
                                    lastP = p
                                    onProg(p)
                                }
                            }
                        }
                        cd.releaseOutputBuffer(oi, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true
                    } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val nf = cd.outputFormat
                        sr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        chs = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        step = sr / 16000.0
                    }
                }
                flushChunk()
                onProg(1f)
            } finally {
                try { codec?.stop() } catch (_: Exception) {}
                try { codec?.release() } catch (_: Exception) {}
                try { ex.release() } catch (_: Exception) {}
            }
        }
    }

    fun durationUsPublic(ctx: Context, uri: Uri, track: Int) = durationUs(ctx, uri, track)
}
