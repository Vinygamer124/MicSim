package com.alex.micsim

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaMuxer

// Định nghĩa các codec đầu ra. mime = null nghĩa là bộ ghi WAV tích hợp (không qua MediaCodec).
class Codec(
    val id: String, val label: String, val sub: String, val mime: String?, val ext: String, val outMime: String,
    val muxer: Int,                    // định dạng MediaMuxer, -1 = ghi thẳng dữ liệu thô
    val fixedRates: IntArray?, val maxCh: Int, val bitrates: IntArray, val profile: Int = 0
)

object Codecs {
    val all = listOf(
        Codec("wav", "WAV", "PCM không nén · 16/24-bit", null, "wav", "audio/x-wav", -1, null, 2, intArrayOf()),
        Codec("flac", "FLAC", "Nén không mất dữ liệu", "audio/flac", "flac", "audio/flac", -1, null, 2, intArrayOf()),
        Codec("aac", "AAC-LC", "M4A · dùng được ở mọi nơi", "audio/mp4a-latm", "m4a", "audio/mp4", MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            null, 2, intArrayOf(192_000, 128_000, 64_000), MediaCodecInfo.CodecProfileLevel.AACObjectLC),
        Codec("heaac", "HE-AAC", "M4A · bitrate rất thấp", "audio/mp4a-latm", "m4a", "audio/mp4", MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            null, 2, intArrayOf(96_000, 64_000, 32_000), MediaCodecInfo.CodecProfileLevel.AACObjectHE),
        Codec("opus", "Opus", "OGG · hiệu quả cao", "audio/opus", "ogg", "audio/ogg", MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
            intArrayOf(8000, 12000, 16000, 24000, 48000), 2, intArrayOf(128_000, 96_000, 48_000)),
        Codec("amrnb", "AMR-NB", "3GP · giọng nói điện thoại 8 kHz", "audio/3gpp", "3gp", "audio/3gpp", MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP,
            intArrayOf(8000), 1, intArrayOf(12_200, 7_400, 4_750)),
        Codec("amrwb", "AMR-WB", "3GP · giọng nói băng rộng 16 kHz", "audio/amr-wb", "3gp", "audio/3gpp", MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP,
            intArrayOf(16000), 1, intArrayOf(23_850, 15_850, 8_850)),
        Codec("mp3", "MP3", "Chỉ có khi hãng máy cài encoder", "audio/mpeg", "mp3", "audio/mpeg", -1, null, 2, intArrayOf(192_000, 128_000, 64_000))
    )
    fun byId(id: String): Codec = all.firstOrNull { it.id == id } ?: all[2]
}

object Levels {
    val names = listOf("Giữ chất lượng", "Cân bằng", "Nhỏ gọn")
}

// Liệt kê, kiểm tra trước và chọn bộ mã hoá phần cứng / phần mềm
object Enc {
    class Info(val hw: List<String>, val sw: List<String>)
    class Check(val ok: Boolean, val msg: String, val bitrate: Int, val name: String? = null,
                val bitrateMode: Int = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR, val rate: Int = 0, val ch: Int = 2)
    class Status(val ok: Boolean, val warn: Boolean, val text: String)

    private val STD = intArrayOf(48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000)

    private fun codecs(mime: String, encoder: Boolean): List<MediaCodecInfo> = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { c ->
            c.isEncoder == encoder && c.supportedTypes.any { it.equals(mime, true) }
        }
    } catch (_: Exception) { emptyList() }

    private fun isHw(c: MediaCodecInfo) = c.isHardwareAccelerated && !c.isSoftwareOnly

    // mode: 0 = tự động (ưu tiên phần cứng), 1 = phần cứng, 2 = phần mềm
    private fun pool(mime: String, mode: Int): List<MediaCodecInfo> {
        val all = codecs(mime, true)
        return when (mode) {
            1 -> all.filter { isHw(it) }
            2 -> all.filter { it.isSoftwareOnly }
            else -> all.sortedByDescending { isHw(it) }
        }
    }

    fun list(mime: String?): Info {
        if (mime == null) return Info(emptyList(), emptyList())
        val all = codecs(mime, true)
        return Info(all.filter { isHw(it) }.map { it.name }, all.filter { it.isSoftwareOnly }.map { it.name })
    }

    // Máy có bộ giải mã cho định dạng của file nguồn không
    fun decoders(mime: String): List<String> = codecs(mime, false).map { it.name }
    fun canDecode(mime: String): Boolean = try { decoders(mime).isNotEmpty() } catch (_: Throwable) { true }

    private fun rateOk(c: Codec, caps: MediaCodecInfo.AudioCapabilities?, r: Int): Boolean {
        if (c.fixedRates != null && !c.fixedRates.contains(r)) return false
        return try { caps?.isSampleRateSupported(r) ?: true } catch (_: Throwable) { true }
    }

    // Chọn tần số lấy mẫu gần nhất mà encoder nhận được (0 = không có)
    fun pickRate(c: Codec, caps: MediaCodecInfo.AudioCapabilities?, want: Int): Int {
        if (rateOk(c, caps, want)) return want
        var best = 0; var bd = Double.MAX_VALUE
        for (r in STD) if (rateOk(c, caps, r)) {
            val d = Math.abs(Math.log(r.toDouble() / want))
            if (d < bd) { bd = d; best = r }
        }
        return best
    }

    private fun hasProfile(caps: MediaCodecInfo.CodecCapabilities, profile: Int): Boolean =
        profile == 0 || profile == MediaCodecInfo.CodecProfileLevel.AACObjectLC && caps.profileLevels.isEmpty() ||
            caps.profileLevels.any { it.profile == profile }

    // Kiểm tra encoder có làm được codec / tần số / kênh / bitrate này không TRƯỚC khi chạy,
    // để báo lỗi dễ hiểu thay vì để codec lỗi hoặc làm app dừng đột ngột.
    fun preflight(c: Codec, mode: Int, wantRate: Int, wantCh: Int, br: Int, wantCbr: Boolean): Check {
        val mime = c.mime ?: return Check(true, "", br, null, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR, wantRate, wantCh)
        val pool = pool(mime, mode)
        if (pool.isEmpty()) return Check(false, "Máy không có encoder ${c.label} theo chế độ đã chọn.", br)
        val cbrM = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
        val vbrM = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
        var why = ""
        for (ci in pool) {
            try {
                val caps = ci.getCapabilitiesForType(mime)
                val ac = caps.audioCapabilities ?: continue
                if (!hasProfile(caps, c.profile)) { why = "${ci.name} không hỗ trợ ${c.label}."; continue }
                val rate = pickRate(c, ac, wantRate)
                if (rate == 0) { why = "${ci.name} không nhận tần số lấy mẫu phù hợp cho ${c.label}."; continue }
                val ch = Math.min(Math.min(wantCh, c.maxCh), Math.max(1, ac.maxInputChannelCount))
                val ec = caps.encoderCapabilities
                val cbr = try { ec.isBitrateModeSupported(cbrM) } catch (_: Throwable) { false }
                val vbr = try { ec.isBitrateModeSupported(vbrM) } catch (_: Throwable) { false }
                val bm = when { wantCbr && cbr -> cbrM; vbr -> vbrM; cbr -> cbrM; else -> vbrM }
                val b = try { ac.bitrateRange?.let { br.coerceIn(it.lower, it.upper) } ?: br } catch (_: Throwable) { br }
                return Check(true, "", b, ci.name, bm, rate, ch)
            } catch (e: Throwable) { why = "${ci.name}: ${e.message}" }
        }
        return Check(false, why.ifEmpty { "Không có encoder ${c.label} phù hợp." }, br)
    }

    private fun kh(r: Int): String = if (r % 1000 == 0) "${r / 1000}" else (r / 1000.0).toString().trimEnd('0')

    // Trạng thái hỗ trợ hiển thị cho từng codec
    fun status(ctx: Context, c: Codec, mode: Int): Status {
        if (c.mime == null) return Status(true, false, "✓ Bộ ghi WAV tích hợp · luôn dùng được")
        if (CrashGuard.bad(ctx, c.id)) return Status(true, true, "⚠ Từng làm app dừng đột ngột trên máy này. Nên chọn codec khác")
        val all = pool(c.mime, 0)
        if (all.isEmpty()) return Status(false, false, "✗ Máy không có encoder ${c.label}" + if (c.id == "mp3") " (Android không kèm sẵn)" else "")
        val pl = pool(c.mime, mode)
        if (pl.isEmpty()) return Status(false, false, "✗ Không có encoder ${if (mode == 1) "phần cứng" else "phần mềm"} cho ${c.label} (có loại còn lại)")
        for (ci in pl) {
            try {
                val caps = ci.getCapabilitiesForType(c.mime)
                val ac = caps.audioCapabilities ?: continue
                if (!hasProfile(caps, c.profile)) continue
                val rs = ac.supportedSampleRateRanges
                val rr = if (c.fixedRates != null) c.fixedRates.joinToString("/") { kh(it) } + " kHz"
                         else if (rs.isNotEmpty()) "${kh(rs.minOf { it.lower })}–${kh(rs.maxOf { it.upper })} kHz" else ""
                return Status(true, false, "✓ ${ci.name} · ${if (isHw(ci)) "phần cứng" else "phần mềm"} · $rr · tối đa ${Math.min(c.maxCh, ac.maxInputChannelCount)} kênh")
            } catch (_: Throwable) {}
        }
        return Status(false, false, "✗ Encoder có nhưng không hỗ trợ ${c.label}")
    }

    // Trạng thái giải mã (đọc file nguồn)
    val decoderList = listOf(
        "AAC / M4A" to "audio/mp4a-latm", "MP3" to "audio/mpeg", "FLAC" to "audio/flac", "Opus" to "audio/opus",
        "Vorbis" to "audio/vorbis", "AMR-NB" to "audio/3gpp", "AMR-WB" to "audio/amr-wb", "WAV / PCM" to "audio/raw"
    )
}
