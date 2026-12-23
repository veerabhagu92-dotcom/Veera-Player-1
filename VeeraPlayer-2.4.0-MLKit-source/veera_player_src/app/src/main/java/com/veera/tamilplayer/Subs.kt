package com.veera.tamilplayer

import android.content.Context
import android.net.Uri
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

class NoSubsException(msg: String) : Exception(msg)

class Cue(val s: Double, val e: Double, val en: String) {
    @Volatile var ta: String? = null
}

object Srt {
    private val tre = Regex("""(?:(\d+):)?(\d+):(\d+)[,.](\d+)""")

    private fun ts(x: String): Double? {
        val m = tre.find(x) ?: return null
        val g = m.groupValues
        val h = if (g[1].isEmpty()) 0 else g[1].toInt()
        val mi = g[2].toInt()
        val sec = g[3].toInt()
        val ms = g[4].padEnd(3, '0').take(3).toInt()
        return h * 3600.0 + mi * 60.0 + sec + ms / 1000.0
    }

    fun parse(text: String): List<Cue> {
        val out = ArrayList<Cue>()
        val t = text.replace("\uFEFF", "").replace("\r", "").trim()
        for (block in t.split(Regex("\n{2,}"))) {
            val lines = block.split("\n")
            val idx = lines.indexOfFirst { it.contains("-->") }
            if (idx < 0) continue
            val parts = lines[idx].split("-->")
            if (parts.size < 2) continue
            val s = ts(parts[0]) ?: continue
            val e = ts(parts[1].trim().split(" ")[0]) ?: continue
            val en = lines.drop(idx + 1).joinToString("\n")
                .replace(Regex("<[^>]+>"), "")
                .replace(Regex("\\{\\\\[^}]*\\}"), "")
                .trim()
            if (en.isNotEmpty()) out.add(Cue(s, e, en))
        }
        return out
    }

    private fun fmt(x: Double): String {
        val v = if (x < 0) 0.0 else x
        val h = (v / 3600).toInt()
        val m = ((v % 3600) / 60).toInt()
        val s = (v % 60).toInt()
        val ms = Math.round((v - Math.floor(v)) * 1000).toInt().coerceAtMost(999)
        return "%02d:%02d:%02d,%03d".format(h, m, s, ms)
    }

    fun build(cues: List<Cue>): String {
        val sb = StringBuilder()
        cues.forEachIndexed { i, c ->
            sb.append(i + 1).append('\n')
                .append(fmt(c.s)).append(" --> ").append(fmt(c.e)).append('\n')
                .append(c.ta ?: c.en).append("\n\n")
        }
        return sb.toString()
    }
}

/** One subtitle track inside a video (MKV or MP4) - like the audio track list. */
class SubTrack(val key: Long, val lang: String, val name: String, val codec: String, val text: Boolean) {
    private val base: String get() = lang.substringBefore('-').lowercase()

    /** language code for the translator ("auto" when unknown) */
    val code: String
        get() = when (base) {
            "en", "eng" -> "en"
            "ja", "jpn", "jp" -> "ja"
            "hi", "hin" -> "hi"
            "ta", "tam" -> "ta"
            "te", "tel" -> "te"
            "ml", "mal" -> "ml"
            "kn", "kan" -> "kn"
            "ko", "kor" -> "ko"
            "es", "spa" -> "es"
            "fr", "fre", "fra" -> "fr"
            "de", "ger", "deu" -> "de"
            "zh", "chi", "zho" -> "zh-CN"
            "ru", "rus" -> "ru"
            "ar", "ara" -> "ar"
            "pt", "por" -> "pt"
            "it", "ita" -> "it"
            "id", "ind" -> "id"
            "th", "tha" -> "th"
            else -> "auto"
        }

    val isTamil: Boolean get() = code == "ta"

    private val langName: String
        get() = when (code) {
            "en" -> "English"; "ja" -> "Japanese"; "hi" -> "Hindi"; "ta" -> "Tamil"; "te" -> "Telugu"
            "ml" -> "Malayalam"; "kn" -> "Kannada"; "ko" -> "Korean"; "es" -> "Spanish"; "fr" -> "French"
            "de" -> "German"; "zh-CN" -> "Chinese"; "ru" -> "Russian"; "ar" -> "Arabic"; "pt" -> "Portuguese"
            "it" -> "Italian"; "id" -> "Indonesian"; "th" -> "Thai"
            else -> if (lang.isBlank() || base == "und") "Unknown" else lang.uppercase()
        }

    private val codecName: String
        get() = when {
            codec.startsWith("S_TEXT/UTF8") -> "SRT"
            codec.startsWith("S_TEXT/ASS") || codec.startsWith("S_TEXT/SSA") -> "ASS"
            codec.startsWith("S_TEXT/WEBVTT") -> "WebVTT"
            codec == "tx3g" || codec == "text" -> "MP4 text"
            codec.contains("PGS") -> "PGS image"
            codec.contains("VOBSUB") -> "VobSub image"
            else -> codec.removePrefix("S_")
        }

    fun label(i: Int): String {
        val nm = if (name.isNotBlank() && !name.equals(langName, true) && !name.contains("Handler", true)) " · $name" else ""
        return "${i + 1}.  $langName$nm  ·  $codecName" + if (text) "" else "  (support illa)"
    }
}

/** Minimal Matroska reader: pulls the first English text subtitle track (SRT / ASS / SSA). */
object Mkv {
    class Result(val cues: List<Cue>, val trackName: String)

    private class V(val v: Long, val l: Int, val unk: Boolean)
    private class El(val id: Long, val h: Int, val n: Long)
    private class Track {
        var n = -1L
        var t = -1L
        var c = ""
        var l = "eng"
        var name = ""
    }

    private fun vint(b: ByteArray, p: Int, keep: Boolean): V? {
        if (p < 0 || p >= b.size) return null
        val f = b[p].toInt() and 0xFF
        var l = 1
        var m = 0x80
        while (l <= 8 && (f and m) == 0) { l++; m = m shr 1 }
        if (l > 8) return null
        var x = (if (keep) f else (f and (m - 1))).toLong()
        var unk = (f and (m - 1)) == m - 1
        for (i in 1 until l) {
            if (p + i >= b.size) return null
            val y = b[p + i].toInt() and 0xFF
            x = x * 256 + y
            if (y != 255) unk = false
        }
        return V(x, l, !keep && unk)
    }

    private fun el(b: ByteArray, p: Int): El? {
        val i = vint(b, p, true) ?: return null
        val z = vint(b, p + i.l, false) ?: return null
        return El(i.v, i.l + z.l, if (z.unk) -1L else z.v)
    }

    private fun walk(b: ByteArray, s: Int, e: Int, cb: (Long, Int, Int) -> Unit) {
        var p = s
        while (p < e) {
            val i = vint(b, p, true) ?: break
            val z = vint(b, p + i.l, false) ?: break
            val ds = p + i.l + z.l
            val de = if (z.unk) e else minOf(ds.toLong() + z.v, e.toLong()).toInt()
            cb(i.v, ds, de)
            p = de
        }
    }

    private fun u(b: ByteArray, s: Int, e: Int): Long {
        var x = 0L
        for (i in s until e) x = x * 256 + (b[i].toInt() and 0xFF)
        return x
    }

    private fun str(b: ByteArray, s: Int, e: Int): String =
        String(b, s, maxOf(0, e - s), Charsets.UTF_8).trimEnd('\u0000')

    private fun clean(d0: String, codec: String): String {
        var d = d0
        if (d0.contains("\\p1")) return ""      // ASS vector-drawing (typesetting shapes), not dialogue
        if (codec.contains("ASS") || codec.contains("SSA")) {
            val parts = d.split(",", limit = 9)
            d = if (parts.size == 9) parts[8] else d
        }
        return d.replace("\r", "").replace(Regex("\\{[^}]*\\}"), "")
            .replace("\\N", "\n").replace("\\n", "\n")
            .replace(Regex("<[^>]+>"), "")
            .trim()
    }

    private fun toSub(t: Track) = SubTrack(
        t.n, t.l, t.name, t.c,
        t.c.matches(Regex("^S_TEXT/(UTF8|ASS|SSA|WEBVTT).*"))
    )

    fun list(ctx: Context, uri: Uri): List<SubTrack> {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("File open aagala")
        return pfd.use {
            FileInputStream(it.fileDescriptor).use { fis -> doExtract(fis.channel, -1L, true) { }.first.map { t -> toSub(t) } }
        }
    }

    /** wanted = track number from SubTrack.key, or -1 for "auto (English first)". */
    fun extract(ctx: Context, uri: Uri, wanted: Long, prog: (Float) -> Unit): Result {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("File open aagala")
        return pfd.use {
            FileInputStream(it.fileDescriptor).use { fis -> doExtract(fis.channel, wanted, false, prog).second!! }
        }
    }

    private fun doExtract(ch: FileChannel, wanted: Long, listOnly: Boolean, prog: (Float) -> Unit): Pair<List<Track>, Result?> {
        val size = ch.size()
        fun rd(a: Long, bb: Long): ByteArray {
            val end = minOf(bb, size)
            if (end <= a) return ByteArray(0)
            val buf = ByteBuffer.allocate((end - a).toInt())
            var pos = a
            while (buf.hasRemaining()) {
                val r = ch.read(buf, pos)
                if (r < 0) break
                pos += r
            }
            return buf.array().copyOf(buf.position())
        }

        val notMkv = "Idhu MKV illa, so embedded sub edukka mudiyathu. 💬 button-la subtitle file select pannunga."
        val e0 = el(rd(0, 64), 0)
        if (e0 == null || e0.id != 0x1A45DFA3L) throw NoSubsException(notMkv)
        val off = e0.h + e0.n
        val e1 = el(rd(off, off + 16), 0)
        if (e1 == null || e1.id != 0x18538067L) throw NoSubsException(notMkv)
        var pos = off + e1.h
        val end = if (e1.n < 0) size else minOf(size, pos + e1.n)

        var scale = 1_000_000L
        var pick: Track? = null
        val tracks = ArrayList<Track>()
        val out = ArrayList<Cue>()

        while (pos < end) {
            val e = el(rd(pos, minOf(pos + 16, size)), 0) ?: break
            if (e.n < 0) break
            val body = pos + e.h
            val next = body + e.n

            if (e.id == 0x1549A966L) {
                val b = rd(body, next)
                walk(b, 0, b.size) { id, s, t ->
                    if (id == 0x2AD7B1L) { scale = u(b, s, t) }
                }
            } else if (e.id == 0x1654AE6BL) {
                val b = rd(body, next)
                walk(b, 0, b.size) { id, s, t ->
                    if (id == 0xAEL) {
                        val tr = Track()
                        walk(b, s, t) { i, s2, t2 ->
                            if (i == 0xD7L) { tr.n = u(b, s2, t2) }
                            else if (i == 0x83L) { tr.t = u(b, s2, t2) }
                            else if (i == 0x86L) { tr.c = str(b, s2, t2) }
                            else if (i == 0x22B59CL) { tr.l = str(b, s2, t2) }
                            else if (i == 0x536EL) { tr.name = str(b, s2, t2) }
                        }
                        tracks.add(tr)
                    }
                }
                val subs = tracks.filter { it.t == 17L }
                if (listOnly) return Pair(subs, null)
                val txt = subs.filter { Regex("^S_TEXT/(UTF8|ASS|SSA|WEBVTT)").containsMatchIn(it.c) }
                if (txt.isEmpty()) {
                    throw NoSubsException(
                        if (subs.isNotEmpty()) "Indha sub image-based (PGS/VobSub), text illa, translate panna mudiyathu."
                        else "Indha video-la subtitle track illa. 💬 button-la subtitle file select pannunga."
                    )
                }
                pick = if (wanted > 0) {
                    txt.firstOrNull { it.n == wanted } ?: throw NoSubsException("Andha sub track text subtitle illa (image-based).")
                } else {
                    txt.firstOrNull { it.l.startsWith("en", true) || it.name.contains("eng", true) } ?: txt[0]
                }
            } else if (e.id == 0x1F43B675L && pick != null) {
                // FAST PATH: don't read the whole cluster (video data = GBs).
                // Walk the children with tiny header reads and only load blocks of our subtitle track.
                val pk: Track = pick
                var tc = 0L
                fun block(b: ByteArray, id: Long, s: Int, t: Int) {
                    var bs = s
                    var bt = t
                    var dur = -1L
                    if (id == 0xA0L) {
                        bs = -1
                        walk(b, s, t) { i, s2, t2 ->
                            if (i == 0xA1L) { bs = s2; bt = t2 }
                            else if (i == 0x9BL) { dur = u(b, s2, t2) }
                        }
                        if (bs < 0) return
                    }
                    val tv = vint(b, bs, false) ?: return
                    if (tv.v != pk.n || bs + tv.l + 3 > bt) return
                    val q = bs + tv.l
                    val rel = ((b[q].toInt() and 0xFF) shl 8) or (b[q + 1].toInt() and 0xFF)
                    val r = if (rel > 32767) rel - 65536 else rel
                    val st = (tc + r) * scale / 1e9
                    val en = clean(str(b, q + 3, bt), pk.c)
                    if (en.isNotEmpty()) {
                        val len = if (dur >= 0) dur * scale / 1e9 else 3.0
                        out.add(Cue(st, st + len, en))
                    }
                }
                val cend = minOf(next, size)
                var p = body
                while (p < cend) {
                    val hb = rd(p, minOf(p + 24, cend))
                    val h = el(hb, 0) ?: break
                    if (h.n < 0) break
                    val ds = p + h.h
                    val de = minOf(ds + h.n, cend)
                    if (h.id == 0xE7L) {
                        val d = rd(ds, minOf(de, ds + 8))
                        tc = u(d, 0, d.size)
                    } else if (h.id == 0xA3L) {
                        val tv = vint(hb, h.h, false)
                        if (tv != null && tv.v == pk.n) {
                            val d = rd(ds, de)
                            block(d, 0xA3L, 0, d.size)
                        }
                    } else if (h.id == 0xA0L) {
                        val first = el(hb, h.h)
                        val mine = if (first != null && first.id == 0xA1L) {
                            val tv = vint(hb, h.h + first.h, false)
                            tv != null && tv.v == pk.n
                        } else h.n < 1_000_000L
                        if (mine) {
                            val d = rd(ds, de)
                            block(d, 0xA0L, 0, d.size)
                        }
                    }
                    p = de
                }
            }
            pos = next
            prog(minOf(1f, pos.toFloat() / size.toFloat()))
        }

        val pk = pick ?: throw NoSubsException("Subtitle track kidaikala.")
        if (out.isEmpty()) throw NoSubsException("Subtitle track irukku aana text ethum kidaikala.")
        out.sortBy { it.s }
        return Pair(emptyList(), Result(out, if (pk.name.isNotEmpty()) pk.name else pk.l))
    }
}
