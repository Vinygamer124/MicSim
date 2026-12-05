package com.alex.micsim

import android.os.SystemClock
import java.util.Locale

// ---------- Định dạng ----------
fun fmtDur(sec: Double): String {
    val s = Math.max(0L, Math.round(sec))
    val h = s / 3600; val m = (s % 3600) / 60; val x = s % 60
    return if (h > 0) "${h}g ${m}p ${x}s" else if (m > 0) "${m}p ${x}s" else "${x}s"
}

fun humanSize(b: Long): String {
    val v = b.toDouble()
    return when {
        v >= 1073741824.0 -> String.format(Locale.US, "%.2f GB", v / 1073741824.0)
        v >= 1048576.0 -> String.format(Locale.US, "%.0f MB", v / 1048576.0)
        else -> String.format(Locale.US, "%.0f KB", v / 1024.0)
    }
}

fun deltaText(now: Long, src: Long): String {
    if (src <= 0) return ""
    val d = Math.round(now * 100.0 / src - 100.0).toInt()
    return if (d <= 0) "−${-d}%" else "+$d%"
}

// ---------- ETA hai mốc A – B (port từ bản HTML) ----------
class EtaText(val t: String, val atMs: Long, val conf: String)

class Eta {
    private class S(val t: Double, val r: Double)
    private val s = ArrayList<S>()
    private val inst = ArrayList<Double>()
    private var est = -1.0
    private var estAt = 0L
    var disp = -1.0; private set
    private var last = 0L
    var p = 0.0; private set
    var f = 0.6; private set

    fun reset(nowMs: Long) { s.clear(); inst.clear(); est = -1.0; estAt = 0L; disp = -1.0; last = nowMs; p = 0.0; f = 0.6 }

    // t = giây đã chạy, r = tiến độ 0..1
    fun push(t: Double, r: Double) {
        p = r
        val l = s.lastOrNull()
        if (r <= 0 || (l != null && (r <= l.r || t - l.t < 0.5))) return
        if (l != null && t - l.t >= 1) { inst.add((r - l.r) / (t - l.t)); if (inst.size > 24) inst.removeAt(0) }
        s.add(S(t, r))
        if (s.size > 800) repeat(100) { s.removeAt(1) }
        compute()
    }

    private fun compute() {
        val i0 = s.indexOfFirst { it.r >= 0.01 || it.t >= 3 }
        if (i0 < 0 || i0 >= s.size - 1) return
        val a = s[i0]; val z = s[s.size - 1]
        if (z.t - a.t < 4) return                       // chưa đủ dữ liệu
        val ro = (z.r - a.r) / (z.t - a.t)
        val w0 = Math.max(10.0, (z.t - a.t) * 0.2)
        val j = s.indexOfFirst { it.t >= z.t - w0 && it.t >= a.t }
        val b = s[Math.min(if (j < 0) i0 else j, s.size - 2)]
        val rr = (z.r - b.r) / (z.t - b.t)
        val w = Math.min(0.7, z.r * 3)
        val rate = ro * (1 - w) + rr * w
        if (!(rate > 0)) return
        est = (1 - z.r) / rate; estAt = SystemClock.elapsedRealtime()
        var cv = 0.4; val n = inst.size
        if (n >= 3) {
            val m = inst.sum() / n
            var v = 0.0; for (x in inst) v += (x - m) * (x - m)
            cv = Math.sqrt(v / n) / m / Math.sqrt(n.toDouble())
        }
        f = Math.min(0.6, Math.max(0.03, cv + 0.3 * Math.max(0.0, 1 - z.r / 0.1)))
    }

    fun tick(now: Long) {
        val dt = (now - last) / 1000.0; last = now
        if (est < 0) return
        val cur = Math.max(0.0, est - (now - estAt) / 1000.0)
        if (disp < 0) disp = cur
        else {
            disp = Math.max(0.0, disp - dt)
            val k = 0.05 + 0.3 * Math.min(1.0, p / 0.3)   // càng về sau càng tin ước tính mới
            disp += Math.min(1.0, k * dt) * (cur - disp)
        }
    }

    fun text(): EtaText {
        if (p >= 0.985) return EtaText("sắp xong", 0L, "Cao")
        val d = disp
        if (d < 0) return EtaText("đang đo tốc độ…", 0L, "–")
        val q = if (d > 3600) 300 else if (d > 600) 60 else if (d > 120) 15 else if (d > 30) 5 else 1
        fun rq(x: Double): String = fmtDur(Math.max(q.toDouble(), Math.round(x / q) * q.toDouble()))
        val t = if (f > 0.12) "${rq(d * (1 - f))} – ${rq(d * (1 + f))}" else "~${rq(d)}"
        val at = System.currentTimeMillis() + (d * 1000).toLong()
        return EtaText(t, at, if (f > 0.25) "Thấp" else if (f > 0.1) "Trung bình" else "Cao")
    }
}

// ---------- Dự đoán dung lượng file đầu ra theo tiến độ hiện tại ----------
class SizePred {
    private val rs = ArrayList<Double>()
    private val bs = ArrayList<Long>()
    var prior = 0L
    var now = 0L; private set

    fun reset(prior: Long) { rs.clear(); bs.clear(); this.prior = prior; now = 0L }

    fun push(r: Double, bytes: Long) {
        now = bytes
        if (r <= 0 || bytes <= 0) return
        if (rs.isNotEmpty() && r <= rs[rs.size - 1]) return
        rs.add(r); bs.add(bytes)
        if (rs.size > 600) { rs.removeAt(1); bs.removeAt(1) }
    }

    // [thấp, giữa, cao] hoặc null nếu chưa có gì để dự đoán
    fun est(): LongArray? {
        val n = rs.size
        if (prior <= 0 && n < 2) return null
        val r = if (n > 0) rs[n - 1] else 0.0
        val b = if (n > 0) bs[n - 1].toDouble() else 0.0
        var meas = -1.0
        if (n >= 2 && r >= 0.01 && b > 0) {
            val global = b / r
            val span = Math.max(0.03, r * 0.2)
            var j = n - 1
            while (j > 0 && rs[j] > r - span) j--
            val dr = r - rs[j]; val db = b - bs[j]
            val recent = if (dr > 0 && db > 0) db / dr else global
            val w = Math.min(0.7, r * 3)
            meas = b + (1 - r) * (global * (1 - w) + recent * w)
        }
        val m = Math.min(1.0, r / 0.1)             // đầu job tin vào dự tính theo bitrate, về sau tin số đo thật
        val mid = if (meas > 0 && prior > 0) prior * (1 - m) + meas * m else if (meas > 0) meas else prior.toDouble()
        val g = Math.max(0.03, 0.35 * (1 - r)) + (if (meas < 0) 0.15 else 0.0)
        val low = Math.max(mid * (1 - g), b)
        return longArrayOf(low.toLong(), Math.max(mid, b).toLong(), (mid * (1 + g)).toLong())
    }
}
