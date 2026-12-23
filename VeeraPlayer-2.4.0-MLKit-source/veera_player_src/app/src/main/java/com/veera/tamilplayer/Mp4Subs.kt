package com.veera.tamilplayer

import android.content.Context
import android.net.Uri
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Reads the text subtitle tracks (mov_text / tx3g) of an MP4 / MOV / M4V file. */
object Mp4Subs {
    private class Tk {
        var id = 0L
        var handler = ""
        var lang = ""
        var codec = ""
        var timescale = 1000L
        val stts = ArrayList<LongArray>()      // count, delta
        val stsc = ArrayList<LongArray>()      // first chunk, samples per chunk
        var sizes = IntArray(0)
        var offsets = LongArray(0)
        val isText: Boolean get() = codec == "tx3g" || codec == "text"
        val isSub: Boolean get() = handler == "sbtl" || handler == "subt" || handler == "text" || isText
    }

    private fun u32(b: ByteArray, p: Int): Long =
        ((b[p].toLong() and 0xFF) shl 24) or ((b[p + 1].toLong() and 0xFF) shl 16) or
            ((b[p + 2].toLong() and 0xFF) shl 8) or (b[p + 3].toLong() and 0xFF)

    private fun u16(b: ByteArray, p: Int): Int = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)

    private fun u64(b: ByteArray, p: Int): Long = (u32(b, p) shl 32) or u32(b, p + 4)

    private fun fourcc(b: ByteArray, p: Int): String = String(b, p, 4, Charsets.ISO_8859_1)

    private fun boxes(b: ByteArray, s: Int, e: Int, cb: (String, Int, Int) -> Unit) {
        var p = s
        while (p + 8 <= e) {
            var size = u32(b, p)
            val type = fourcc(b, p + 4)
            var hdr = 8
            if (size == 1L) {
                if (p + 16 > e) break
                size = u64(b, p + 8)
                hdr = 16
            } else if (size == 0L) size = (e - p).toLong()
            if (size < hdr || p + size > e) {
                // truncated last box: hand out what we have
                if (size >= hdr) cb(type, p + hdr, e)
                break
            }
            cb(type, p + hdr, (p + size).toInt())
            p += size.toInt()
        }
    }

    private fun langOf(v: Int): String {
        if (v == 0) return ""
        val c = charArrayOf(((v shr 10 and 31) + 0x60).toChar(), ((v shr 5 and 31) + 0x60).toChar(), ((v and 31) + 0x60).toChar())
        val s = String(c)
        return if (s == "und") "" else s
    }

    private fun readMoov(ch: FileChannel): ByteArray? {
        val size = ch.size()
        var pos = 0L
        val hb = ByteBuffer.allocate(16)
        while (pos + 8 <= size) {
            hb.clear()
            var got = 0
            while (got < 16 && pos + got < size) {
                val r = ch.read(hb, pos + got)
                if (r < 0) break
                got += r
            }
            val h = hb.array()
            var bsz = u32(h, 0)
            val type = fourcc(h, 4)
            var hdr = 8
            if (bsz == 1L) { bsz = u64(h, 8); hdr = 16 } else if (bsz == 0L) bsz = size - pos
            if (bsz < hdr) return null
            if (type == "moov") {
                val len = bsz - hdr
                if (len > 96L * 1024 * 1024) return null
                val buf = ByteBuffer.allocate(len.toInt())
                var p = pos + hdr
                while (buf.hasRemaining()) {
                    val r = ch.read(buf, p)
                    if (r < 0) break
                    p += r
                }
                return buf.array().copyOf(buf.position())
            }
            pos += bsz
        }
        return null
    }

    private fun parseTrak(b: ByteArray, s: Int, e: Int): Tk {
        val tk = Tk()
        boxes(b, s, e) { t, ds, de ->
            if (t == "tkhd") {
                val v = b[ds].toInt()
                tk.id = u32(b, ds + if (v == 1) 20 else 12)
            } else if (t == "mdia") {
                boxes(b, ds, de) { t2, s2, e2 ->
                    if (t2 == "mdhd") {
                        val v = b[s2].toInt()
                        if (v == 1) {
                            tk.timescale = u32(b, s2 + 20)
                            tk.lang = langOf(u16(b, s2 + 32))
                        } else {
                            tk.timescale = u32(b, s2 + 12)
                            tk.lang = langOf(u16(b, s2 + 20))
                        }
                    } else if (t2 == "hdlr") {
                        tk.handler = fourcc(b, s2 + 8)
                    } else if (t2 == "minf") {
                        boxes(b, s2, e2) { t3, s3, e3 ->
                            if (t3 == "stbl") {
                                boxes(b, s3, e3) { t4, s4, _ ->
                                    when (t4) {
                                        "stsd" -> if (s4 + 16 <= b.size) tk.codec = fourcc(b, s4 + 12)
                                        "stts" -> {
                                            val n = u32(b, s4 + 4).toInt()
                                            for (i in 0 until n) tk.stts.add(longArrayOf(u32(b, s4 + 8 + i * 8), u32(b, s4 + 12 + i * 8)))
                                        }
                                        "stsz" -> {
                                            val fixed = u32(b, s4 + 4).toInt()
                                            val n = u32(b, s4 + 8).toInt()
                                            tk.sizes = IntArray(n) { i -> if (fixed != 0) fixed else u32(b, s4 + 12 + i * 4).toInt() }
                                        }
                                        "stsc" -> {
                                            val n = u32(b, s4 + 4).toInt()
                                            for (i in 0 until n) tk.stsc.add(longArrayOf(u32(b, s4 + 8 + i * 12), u32(b, s4 + 12 + i * 12)))
                                        }
                                        "stco" -> {
                                            val n = u32(b, s4 + 4).toInt()
                                            tk.offsets = LongArray(n) { i -> u32(b, s4 + 8 + i * 4) }
                                        }
                                        "co64" -> {
                                            val n = u32(b, s4 + 4).toInt()
                                            tk.offsets = LongArray(n) { i -> u64(b, s4 + 8 + i * 8) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return tk
    }

    private fun tracks(ch: FileChannel): Pair<ByteArray, List<Tk>> {
        val moov = readMoov(ch) ?: throw NoSubsException("Indha MP4-la subtitle info (moov) padikka mudiyala.")
        val out = ArrayList<Tk>()
        boxes(moov, 0, moov.size) { t, s, e ->
            if (t == "trak") {
                try {
                    val tk = parseTrak(moov, s, e)
                    if (tk.isSub) out.add(tk)
                } catch (_: Exception) {
                }
            }
        }
        return Pair(moov, out)
    }

    fun list(ctx: Context, uri: Uri): List<SubTrack> {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("File open aagala")
        return pfd.use {
            FileInputStream(it.fileDescriptor).use { fis ->
                tracks(fis.channel).second.map { t -> SubTrack(t.id, t.lang, "", t.codec, t.isText) }
            }
        }
    }

    fun extract(ctx: Context, uri: Uri, wanted: Long, prog: (Float) -> Unit): Mkv.Result {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("File open aagala")
        return pfd.use {
            FileInputStream(it.fileDescriptor).use { fis -> doExtract(fis.channel, wanted, prog) }
        }
    }

    private fun doExtract(ch: FileChannel, wanted: Long, prog: (Float) -> Unit): Mkv.Result {
        val tks = tracks(ch).second.filter { it.isText }
        if (tks.isEmpty()) throw NoSubsException("Indha video-la text subtitle track illa (image-based irukkalam).")
        val tk = (if (wanted > 0) tks.firstOrNull { it.id == wanted } else null)
            ?: tks.firstOrNull { it.lang.startsWith("en", true) || it.lang == "eng" }
            ?: tks[0]
        val n = tk.sizes.size
        if (n == 0 || tk.offsets.isEmpty() || tk.stsc.isEmpty()) throw NoSubsException("MP4 subtitle table empty (fragmented MP4 support illa).")

        // sample -> file offset
        val offs = LongArray(n)
        var si = 0
        var sc = 0
        for (ci in tk.offsets.indices) {
            while (sc + 1 < tk.stsc.size && tk.stsc[sc + 1][0] <= (ci + 1).toLong()) sc++
            var off = tk.offsets[ci]
            for (k in 0 until tk.stsc[sc][1].toInt()) {
                if (si >= n) break
                offs[si] = off
                off += tk.sizes[si]
                si++
            }
        }

        val ts = tk.timescale.toDouble().coerceAtLeast(1.0)
        val out = ArrayList<Cue>()
        var t = 0L
        var idx = 0
        val total = n.toFloat()
        for (run in tk.stts) {
            for (r in 0 until run[0].toInt()) {
                if (idx >= n) break
                val sz = tk.sizes[idx]
                if (sz > 2) {
                    val buf = ByteBuffer.allocate(sz)
                    var p = offs[idx]
                    while (buf.hasRemaining()) {
                        val rd = ch.read(buf, p)
                        if (rd < 0) break
                        p += rd
                    }
                    val d = buf.array()
                    val len = minOf(u16(d, 0), sz - 2)
                    if (len > 0) {
                        var txt = String(d, 2, len, Charsets.UTF_8).trim('\u0000').trim()
                        txt = txt.replace(Regex("<[^>]+>"), "").trim()
                        if (txt.isNotEmpty()) out.add(Cue(t / ts, (t + run[1]) / ts, txt))
                    }
                }
                t += run[1]
                idx++
                if (idx % 200 == 0) prog(idx / total)
            }
        }
        if (out.isEmpty()) throw NoSubsException("Subtitle track irukku aana text ethum kidaikala.")
        out.sortBy { it.s }
        return Mkv.Result(out, tk.lang)
    }
}

/** MKV or MP4 -> one API for the app. */
object EmbeddedSubs {
    private const val MKV = 1
    private const val MP4 = 2

    private fun format(ctx: Context, uri: Uri): Int {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("File open aagala")
        return pfd.use {
            FileInputStream(it.fileDescriptor).use { fis ->
                val b = ByteBuffer.allocate(12)
                fis.channel.read(b, 0)
                val a = b.array()
                when {
                    (a[0].toInt() and 0xFF) == 0x1A && (a[1].toInt() and 0xFF) == 0x45 &&
                        (a[2].toInt() and 0xFF) == 0xDF && (a[3].toInt() and 0xFF) == 0xA3 -> MKV
                    String(a, 4, 4, Charsets.ISO_8859_1) in setOf("ftyp", "moov", "mdat", "free", "wide", "skip") -> MP4
                    else -> 0
                }
            }
        }
    }

    fun list(ctx: Context, uri: Uri): List<SubTrack> = when (format(ctx, uri)) {
        MKV -> Mkv.list(ctx, uri)
        MP4 -> Mp4Subs.list(ctx, uri)
        else -> throw NoSubsException("Indha format-la (MKV / MP4 allaadha) embedded sub padikka mudiyala. 💬 SUB > .srt file load pannunga.")
    }

    fun extract(ctx: Context, uri: Uri, track: SubTrack?, prog: (Float) -> Unit): Mkv.Result {
        val key = track?.key ?: -1L
        return when (format(ctx, uri)) {
            MKV -> Mkv.extract(ctx, uri, key, prog)
            MP4 -> Mp4Subs.extract(ctx, uri, key, prog)
            else -> throw NoSubsException("Indha format-la embedded sub padikka mudiyala.")
        }
    }
}
