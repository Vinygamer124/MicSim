package com.alex.micsim

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class Probe(val fs: Int, val ch: Int, val durSec: Double, val mime: String, val bytes: Long)

object Planner {
    const val MAX_SEC_HARD = 1800.0

    fun probe(ctx: Context, uri: Uri): Probe? {
        var fs = 0; var ch = 0; var dur = 0.0; var mime = ""; var size = 0L
        try {
            val e = MediaExtractor()
            try {
                e.setDataSource(ctx, uri, null)
                for (i in 0 until e.trackCount) {
                    val f = e.getTrackFormat(i)
                    val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (m.startsWith("audio/")) {
                        mime = m
                        fs = if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) f.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
                        ch = if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
                        if (f.containsKey(MediaFormat.KEY_DURATION)) dur = f.getLong(MediaFormat.KEY_DURATION) / 1e6
                        break
                    }
                }
            } finally { e.release() }
        } catch (_: Exception) { return null }
        if (mime.isEmpty()) return null
        if (dur <= 0) {
            val r = MediaMetadataRetriever()
            try { r.setDataSource(ctx, uri); dur = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L) / 1000.0 }
            catch (_: Exception) {} finally { try { r.release() } catch (_: Exception) {} }
        }
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) size = it.getLong(0) }
        } catch (_: Exception) {}
        return Probe(if (fs > 0) fs else 44100, ch, dur, mime, size)
    }

    // Bộ nhớ cần cho một file: ~24 byte mỗi mẫu (mảng float của nguồn, loa, hai mic, nhiễu, FFT…)
    fun memoryNeed(durSec: Double, fs: Int, room: Room): Long = ((durSec + room.tailSec()) * fs * 24).toLong() + 90L * 1024 * 1024

    fun maxSeconds(fs: Int, room: Room): Double {
        val avail = Runtime.getRuntime().maxMemory() * 0.85 - 90.0 * 1024 * 1024
        return Math.min(MAX_SEC_HARD, Math.max(0.0, avail / (fs * 24.0) - room.tailSec()))
    }

    fun bitrate(c: Codec, level: Int, capKbps: Double): Int {
        if (c.bitrates.isEmpty()) return 0
        var b = c.bitrates[level.coerceIn(0, 2)]
        if (capKbps > 0) b = Math.min(b, (capKbps * 1000).toInt())
        return b
    }

    // Tần số đầu ra dự kiến (chưa xét giới hạn của encoder)
    fun outRate(c: Codec, srcFs: Int, room: Room, outRate: Int): Int {
        val want = if (outRate > 0) outRate else if (room.ah && room.ahFs > 0) room.ahFs else srcFs
        return c.fixedRates?.minByOrNull { Math.abs(it - want) } ?: want
    }

    fun estimate(c: Codec, level: Int, capKbps: Double, durSec: Double, srcFs: Int, room: Room, outRate: Int): Long {
        val sec = durSec + room.tailSec()
        val rate = outRate(c, srcFs, room, outRate)
        return when (c.id) {
            "wav" -> (rate.toLong() * 2 * (if (level == 0) 3 else 2) * sec).toLong() + 44
            "flac" -> (rate * 2 * 2 * sec * 0.55).toLong()
            else -> (bitrate(c, level, capKbps) * sec / 8).toLong()
        }
    }

    // Gợi ý kbps theo codec và mức nén (không vượt bitrate mặc định của mức đó)
    fun recommendKbps(c: Codec, level: Int): Double = if (c.bitrates.isEmpty()) 0.0 else c.bitrates[level.coerceIn(0, 2)] / 1000.0
}

object AudioIO {
    private class FBuf {
        var a = FloatArray(1 shl 20); var n = 0
        fun add(v: Float) { if (n == a.size) a = a.copyOf(a.size * 2); a[n++] = v }
    }

    // Giải mã mọi file âm thanh (hoặc video có tiếng) về mono float; trung bình các kênh như bản HTML
    fun decode(ctx: Context, uri: Uri, durSec: Double, onProg: (Double) -> Unit, cancelled: () -> Boolean): Pair<FloatArray, Int> {
        val ex = MediaExtractor()
        var dec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            var tr = -1; var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { tr = i; fmt = f; break }
            }
            if (tr < 0 || fmt == null) throw IOException("File không có đường tiếng.")
            ex.selectTrack(tr)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            if (!Enc.canDecode(mime)) throw IOException("Máy không có bộ giải mã cho định dạng $mime.")
            dec = MediaCodec.createDecoderByType(mime)
            dec.configure(fmt, null, null, 0)
            dec.start()
            val out = FBuf(); val info = MediaCodec.BufferInfo()
            var ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
            var fs = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var enc = 2   // ENCODING_PCM_16BIT
            var inDone = false; var lastAct = SystemClock.elapsedRealtime()
            while (true) {
                if (cancelled()) throw StopEx()
                if (!inDone) {
                    val ii = dec.dequeueInputBuffer(5000)
                    if (ii >= 0) {
                        val b = dec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(b, 0)
                        if (n < 0) { dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { dec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance() }
                        lastAct = SystemClock.elapsedRealtime()
                    }
                }
                val oi = dec.dequeueOutputBuffer(info, 5000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = dec.outputFormat
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fs = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    enc = if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) of.getInteger(MediaFormat.KEY_PCM_ENCODING) else 2
                } else if (oi >= 0) {
                    lastAct = SystemClock.elapsedRealtime()
                    val ob = dec.getOutputBuffer(oi)!!
                    ob.position(info.offset); ob.limit(info.offset + info.size)
                    val c = Math.max(1, ch)
                    if (enc == 4) {
                        val fb = ob.order(ByteOrder.nativeOrder()).asFloatBuffer()
                        while (fb.remaining() >= c) { var s = 0f; for (k in 0 until c) s += fb.get(); out.add(s / c) }
                    } else if (enc == 3) {
                        while (ob.remaining() >= c) { var s = 0f; for (k in 0 until c) s += ((ob.get().toInt() and 255) - 128) / 128f; out.add(s / c) }
                    } else {
                        val sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer()
                        while (sb.remaining() >= c) { var s = 0f; for (k in 0 until c) s += sb.get() / 32768f; out.add(s / c) }
                    }
                    dec.releaseOutputBuffer(oi, false)
                    if (durSec > 0) onProg(Math.min(1.0, out.n.toDouble() / fs / durSec))
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (SystemClock.elapsedRealtime() - lastAct > 20000) throw IOException("Bộ giải mã không phản hồi.")
            }
            if (out.n < fs / 20) throw IOException("Không giải mã được âm thanh (quá ngắn hoặc lỗi file).")
            return Pair(out.a.copyOf(out.n), fs)
        } finally {
            try { dec?.stop() } catch (_: Throwable) {}
            try { dec?.release() } catch (_: Throwable) {}
            ex.release()
        }
    }

    // Âm thử: tiếng vỗ tay, nốt nhạc, quét tần số (như nút "Dùng âm thử" của bản HTML)
    fun demo(): Pair<FloatArray, Int> {
        val fs = 44100; val x = FloatArray(fs * 7); val r = java.util.Random(7)
        fun clap(t0: Double) {
            for (i in 0 until (fs * 0.25).toInt()) { val k = (t0 * fs).toInt() + i; if (k < x.size) x[k] += ((r.nextDouble() * 2 - 1) * exp(-i.toDouble() / fs * 45) * 0.9).toFloat() }
        }
        clap(0.3); clap(3.1); clap(6.2)
        doubleArrayOf(261.6, 329.6, 392.0, 523.3).forEachIndexed { k, f ->
            val t0 = 1 + k * 0.45
            for (i in 0 until (fs * 0.5).toInt()) {
                val t = i.toDouble() / fs; val e = min(1.0, t * 60) * exp(-t * 5)
                var v = 0.0
                for (h in 1..4) v += sin(6.2832 * f * h * t) / h
                x[(t0 * fs).toInt() + i] += (v * e * 0.25).toFloat()
            }
        }
        for (i in 0 until fs * 2) {
            val t = i.toDouble() / fs; val ph = 6.2832 * 150 * 2 * (40.0.pow(t / 2) - 1) / ln(40.0)
            x[(3.6 * fs).toInt() + i] += (sin(ph) * sin(PI * t / 2) * 0.3).toFloat()
        }
        return Pair(x, fs)
    }

    fun mixMono(chs: Array<FloatArray>): Array<FloatArray> {
        if (chs.size == 1) return chs
        val n = chs[0].size; val m = FloatArray(n)
        for (i in 0 until n) m[i] = (chs[0][i] + chs[1][i]) * 0.5f
        return arrayOf(m)
    }

    private fun s16(v: Float): Int { val q = Math.round(if (v < 0) v * 32768f else v * 32767f); return q.coerceIn(-32768, 32767) }

    fun writeWav(file: File, chs: Array<FloatArray>, fs: Int, bits: Int, onProg: (Double) -> Unit, cancelled: () -> Boolean) {
        val nc = chs.size; val n = chs[0].size; val bp = bits / 8; val dataLen = n.toLong() * nc * bp
        BufferedOutputStream(FileOutputStream(file), 1 shl 16).use { o ->
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt((dataLen + 36).toInt()); h.put("WAVE".toByteArray()); h.put("fmt ".toByteArray())
            h.putInt(16); h.putShort(1); h.putShort(nc.toShort()); h.putInt(fs); h.putInt(fs * nc * bp); h.putShort((nc * bp).toShort()); h.putShort(bits.toShort())
            h.put("data".toByteArray()); h.putInt(dataLen.toInt())
            o.write(h.array())
            val blk = 16384; val buf = ByteArray(blk * nc * bp)
            var i = 0
            while (i < n) {
                if (cancelled()) throw StopEx()
                val m = Math.min(blk, n - i); var p = 0
                for (k in 0 until m) for (c in 0 until nc) {
                    val s = chs[c][i + k]
                    if (bits == 16) { val q = s16(s); buf[p++] = q.toByte(); buf[p++] = (q shr 8).toByte() }
                    else {
                        val q = Math.round(if (s < 0) s * 8388608.0 else s * 8388607.0).toInt().coerceIn(-8388608, 8388607)
                        buf[p++] = q.toByte(); buf[p++] = (q shr 8).toByte(); buf[p++] = (q shr 16).toByte()
                    }
                }
                o.write(buf, 0, p); i += m
                onProg(i.toDouble() / n)
            }
        }
    }

    // Mã hoá bằng MediaCodec (FLAC / AAC / HE-AAC / Opus / AMR / MP3 nếu máy có) rồi ghi vào MediaMuxer hoặc file thô
    fun encode(c: Codec, chk: Enc.Check, chs: Array<FloatArray>, out: File, bitrate: Int, level: Int,
               onProg: (Double) -> Unit, cancelled: () -> Boolean) {
        val mime = c.mime ?: throw IOException("Không phải codec MediaCodec")
        val rate = chk.rate; val ch = chs.size; val total = chs[0].size
        fun fmt(extra: Boolean): MediaFormat {
            val f = MediaFormat.createAudioFormat(mime, rate, ch)
            if (c.id != "flac") f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            if (c.profile > 0) f.setInteger(MediaFormat.KEY_AAC_PROFILE, c.profile)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            if (extra) {
                if (c.id == "flac") f.setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, if (level == 0) 5 else if (level == 2) 8 else 6)
                if (c.id == "aac" || c.id == "heaac" || c.id == "opus") f.setInteger(MediaFormat.KEY_BITRATE_MODE, chk.bitrateMode)
            }
            return f
        }
        fun open(f: MediaFormat): MediaCodec {
            val m = MediaCodec.createByCodecName(chk.name!!)
            try { m.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); m.start() } catch (e: Throwable) { try { m.release() } catch (_: Throwable) {}; throw e }
            return m
        }
        val mc = try { open(fmt(true)) } catch (_: Throwable) { open(fmt(false)) }
        var muxer: MediaMuxer? = null; var raw: FileOutputStream? = null
        var track = -1; var started = false
        try {
            if (c.muxer >= 0) muxer = MediaMuxer(out.absolutePath, c.muxer) else raw = FileOutputStream(out)
            val info = MediaCodec.BufferInfo()
            var pos = 0; var inDone = false; var lastAct = SystemClock.elapsedRealtime(); var wrote = false
            while (true) {
                if (cancelled()) throw StopEx()
                if (!inDone) {
                    val ii = mc.dequeueInputBuffer(5000)
                    if (ii >= 0) {
                        val b = mc.getInputBuffer(ii)!!; b.clear()
                        val cap = b.capacity() / 2 / ch
                        val nf = Math.min(cap, total - pos)
                        val pts = pos * 1_000_000L / rate
                        if (nf <= 0) { mc.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else {
                            val sb = b.order(ByteOrder.nativeOrder()).asShortBuffer()
                            for (k in 0 until nf) for (cc in 0 until ch) sb.put(s16(chs[cc][pos + k]).toShort())
                            mc.queueInputBuffer(ii, 0, nf * ch * 2, pts, 0); pos += nf
                        }
                        lastAct = SystemClock.elapsedRealtime()
                    }
                }
                val oi = mc.dequeueOutputBuffer(info, 5000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (muxer != null && !started) { track = muxer.addTrack(mc.outputFormat); muxer.start(); started = true }
                } else if (oi >= 0) {
                    lastAct = SystemClock.elapsedRealtime()
                    val ob = mc.getOutputBuffer(oi)!!
                    val cfg = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (info.size > 0) {
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        if (muxer != null) { if (!cfg && started) { muxer.writeSampleData(track, ob, info); wrote = true } }
                        else { val arr = ByteArray(info.size); ob.get(arr); raw!!.write(arr); wrote = true }
                    }
                    mc.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (SystemClock.elapsedRealtime() - lastAct > 20000) throw IOException("Bộ mã hoá ${c.label} không phản hồi.")
                onProg(Math.min(1.0, pos.toDouble() / total))
            }
            if (!wrote) throw IOException("Bộ mã hoá ${c.label} không xuất ra dữ liệu.")
        } finally {
            try { mc.stop() } catch (_: Throwable) {}
            try { mc.release() } catch (_: Throwable) {}
            try { if (started) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try { raw?.close() } catch (_: Throwable) {}
        }
    }
}
