package com.alex.micsim

import kotlin.math.*

// Port từ Web Worker của mo-phong-mic-loa-6.html. Không phụ thuộc Android để dễ kiểm thử.

class StopEx : Exception()

class MicPos(val p: DoubleArray, val ax: DoubleArray)

class Params {
    var fs = 44100
    var rt = 0.6; var am = 0.5; var vol = 1.0; var noi = -45.0
    var norm = true
    var iS = 0.5; var iR = 0.6; var iN = 0.5; var iM = 0.5
    var sid = 1; var voice = false; var vw = 0.0; var vb = 0.0
    var ah = false; var ahPpm = 60.0; var ahDr = 20.0; var ahFs = 0
    var hp = 110.0; var lp = 15000.0; var pf = 180.0; var pg = 5.0; var drv = 1.8; var rg = 1.1
    var L = doubleArrayOf(6.0, 5.0, 2.8)
    var s = doubleArrayOf(0.7, 2.5, 1.0)
    var sa = doubleArrayOf(1.0, 0.0, 0.0)
    var m = doubleArrayOf(2.7, 2.5, 1.2)
    var mics: List<MicPos> = emptyList()
    var d = 2.0
}

class Box(var a: FloatArray?)
class Pcm(val l: FloatArray, val r: FloatArray, val fs: Int)

object Dsp {
    class Rng(seed: Int) {
        private var a = seed
        fun next(): Double {
            a += 0x6D2B79F5
            var t = (a xor (a ushr 15)) * (1 or a)
            t = (t + ((t xor (t ushr 7)) * (61 or t))) xor t
            return ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL).toDouble() / 4294967296.0
        }
        fun g(): Double = (next() + next() + next() + next() - 2) * 1.732
    }

    class FFT(val n: Int) {
        private val rev = IntArray(n)
        private val cs = DoubleArray(n / 2)
        private val sn = DoubleArray(n / 2)
        init {
            val lg = Integer.numberOfTrailingZeros(n)
            for (i in 0 until n) rev[i] = (rev[i shr 1] shr 1) or ((i and 1) shl (lg - 1))
            for (i in 0 until n / 2) { cs[i] = cos(2 * PI * i / n); sn[i] = -sin(2 * PI * i / n) }
        }
        fun run(re: DoubleArray, im: DoubleArray, inv: Boolean) {
            for (i in 0 until n) {
                val j = rev[i]
                if (j > i) {
                    var t = re[i]; re[i] = re[j]; re[j] = t
                    t = im[i]; im[i] = im[j]; im[j] = t
                }
            }
            var s = 2
            while (s <= n) {
                val h = s shr 1; val st = n / s
                var i = 0
                while (i < n) {
                    var j = 0
                    for (k in 0 until h) {
                        val wr = cs[j]; val wi = if (inv) -sn[j] else sn[j]
                        val a = i + k; val b = a + h
                        val xr = re[b] * wr - im[b] * wi; val xi = re[b] * wi + im[b] * wr
                        re[b] = re[a] - xr; im[b] = im[a] - xi
                        re[a] += xr; im[a] += xi
                        j += st
                    }
                    i += s
                }
                s = s shl 1
            }
            if (inv) for (i in 0 until n) { re[i] /= n.toDouble(); im[i] /= n.toDouble() }
        }
    }

    fun bq(ty: String, f: Double, q: Double, g: Double, fs: Int): DoubleArray {
        val w = 2 * PI * f / fs; val c = cos(w); val s = sin(w); val al = s / (2 * q); val A = 10.0.pow(g / 40)
        val b0: Double; val b1: Double; val b2: Double; val a0: Double; val a1: Double; val a2: Double
        when (ty) {
            "hp" -> { b0 = (1 + c) / 2; b1 = -(1 + c); b2 = b0; a0 = 1 + al; a1 = -2 * c; a2 = 1 - al }
            "lp" -> { b0 = (1 - c) / 2; b1 = 1 - c; b2 = b0; a0 = 1 + al; a1 = -2 * c; a2 = 1 - al }
            else -> { b0 = 1 + al * A; b1 = -2 * c; b2 = 1 - al * A; a0 = 1 + al / A; a1 = -2 * c; a2 = 1 - al / A }
        }
        return doubleArrayOf(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    fun filt(x: FloatArray, c: DoubleArray) {
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        val b0 = c[0]; val b1 = c[1]; val b2 = c[2]; val a1 = c[3]; val a2 = c[4]
        for (i in x.indices) {
            val v = x[i].toDouble()
            val y = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = v; y2 = y1; y1 = y
            x[i] = y.toFloat()
        }
    }

    fun filt(x: DoubleArray, c: DoubleArray) {
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        val b0 = c[0]; val b1 = c[1]; val b2 = c[2]; val a1 = c[3]; val a2 = c[4]
        for (i in x.indices) {
            val v = x[i]
            val y = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = v; y2 = y1; y1 = y
            x[i] = y
        }
    }

    fun rms(a: FloatArray): Double {
        var s = 0.0
        for (v in a) s += v.toDouble() * v
        return sqrt(s / a.size)
    }

    private fun smooth(u: Double) = u * u * (3 - 2 * u)

    /* Đáp ứng xung phòng: image-source (hộp chữ nhật) + đuôi vang ngẫu nhiên */
    fun buildIR(p: Params, seed: Int, off: Double): Array<DoubleArray> {
        val fs = p.fs; val rt = p.rt
        val Lx = p.L[0]; val Ly = p.L[1]; val Lz = p.L[2]
        val c = 343.0; val V = Lx * Ly * Lz; val S = 2 * (Lx * Ly + Lx * Lz + Ly * Lz); val iR = p.iR
        val al = min(0.97, 0.161 * V / rt / S)
        val len = min(ceil((rt * 1.15 + 0.12) * fs).toInt(), 4 * fs)
        val a = p.am; val s = p.s; val N = 4
        val dc = 0.057 * sqrt(V / rt); val gT = 0.55 * sqrt(a * a + (1 - a) * (1 - a) / 3)
        val rw = Rng(3)
        val mu = DoubleArray(6) { 1 + iR * 0.9 * (rw.next() * 2 - 1) }
        val mm = mu.sum() / 6
        val rr = DoubleArray(6) { sqrt(1 - max(0.02, min(0.97, al * mu[it] / mm))) }
        val rh = DoubleArray(6) { rr[it].pow(1 + 1.2 * iR) }
        val rnd = Rng(seed); val rj = Rng(seed * 7 + 3)
        val out = ArrayList<DoubleArray>()
        for (m in p.mics) {
            var h = DoubleArray(len + 2); val hh = DoubleArray(len + 2)
            val mp = if (off != 0.0) DoubleArray(3) { m.p[it] + off * (rj.next() * 2 - 1) } else m.p
            for (px in 0..1) for (nx in -N..N) {
                val X = (1 - 2 * px) * s[0] + 2 * nx * Lx
                val ax = abs(nx - px); val bx = abs(nx); val kx = ax + bx
                val wx = rr[0].pow(ax) * rr[1].pow(bx); val wxh = rh[0].pow(ax) * rh[1].pow(bx)
                for (py in 0..1) for (ny in -N..N) {
                    val Y = (1 - 2 * py) * s[1] + 2 * ny * Ly
                    val ay = abs(ny - py); val by = abs(ny); val ky = ay + by
                    val wy = rr[2].pow(ay) * rr[3].pow(by); val wyh = rh[2].pow(ay) * rh[3].pow(by)
                    for (pz in 0..1) for (nz in -N..N) {
                        val Z = (1 - 2 * pz) * s[2] + 2 * nz * Lz
                        val az = abs(nz - pz); val bz = abs(nz); val kz = az + bz
                        val wz = rr[4].pow(az) * rr[5].pow(bz); val wzh = rh[4].pow(az) * rh[5].pow(bz)
                        val dx = mp[0] - X; val dy = mp[1] - Y; val dz = mp[2] - Z
                        val d = sqrt(dx * dx + dy * dy + dz * dz)
                        if (d < 0.05) continue
                        var t = d / c * fs; var jg = 1.0
                        if (iR > 0 && kx + ky + kz > 0) {
                            jg = 1 + 0.18 * iR * (rj.next() * 2 - 1)
                            t += (rj.next() * 2 - 1) * 0.00012 * fs * iR
                        }
                        if (t >= len || t < 0) continue
                        val ux = dx / d; val uy = dy / d; val uz = dz / d
                        val e = (if (kx and 1 != 0) -ux else ux) * p.sa[0] + (if (ky and 1 != 0) -uy else uy) * p.sa[1] + (if (kz and 1 != 0) -uz else uz)
                        val gs = max(0.1, 0.55 + 0.45 * e)
                        val gm = a + (1 - a) * (-(ux * m.ax[0] + uy * m.ax[1] + uz * m.ax[2]))
                        val ge = gm * jg / max(d, 0.3)
                        val amp = wx * wy * wz * gs * ge
                        val ampH = wxh * wyh * wzh * gs.pow(1 + 1.5 * iR) * ge
                        val i = t.toInt(); val f = t - i
                        h[i] += amp * (1 - f); h[i + 1] += amp * f
                        hh[i] += ampH * (1 - f); hh[i + 1] += ampH * f
                    }
                }
            }
            if (iR > 0) {
                val df = DoubleArray(len + 2) { h[it] - hh[it] }
                filt(df, bq("lp", 2500.0, 0.7071, 0.0, fs))
                h = DoubleArray(len + 2) { hh[it] + df[it] }
            }
            val t0 = sqrt((mp[0] - s[0]).pow(2) + (mp[1] - s[1]).pow(2) + (mp[2] - s[2]).pow(2)) / c + 0.01
            val tl = DoubleArray(len); var lp = 0.0; var E = 0.0
            for (i in 0 until len) {
                val t = i.toDouble() / fs; val w = rnd.g()
                lp = 0.8 * lp + 0.2 * w
                val u = (t - t0) / 0.05
                if (u <= 0) continue
                val q = if (u >= 1) 1.0 else smooth(u)
                val v = q * (3 * lp * exp(-6.908 * t / rt) + 0.5 * (w - lp) * exp(-13.8 * t / rt))
                tl[i] = v; E += v * v
            }
            val k = if (E > 0) sqrt(0.8 * gT * gT / (dc * dc) / E) else 0.0
            for (i in 0 until len) h[i] += tl[i] * k
            /* cộng hưởng phòng ở dải trầm */
            if (iR > 0) {
                val i0 = min(len - 1, Math.round(t0 * fs).toInt())
                val modes = ArrayList<DoubleArray>()
                val dims = arrayOf(doubleArrayOf(Lx, s[0], mp[0]), doubleArrayOf(Ly, s[1], mp[1]), doubleArrayOf(Lz, s[2], mp[2]))
                for (dm in dims) {
                    val L = dm[0]; val ss = dm[1]; val mq = dm[2]
                    for (n in 1..60) {
                        val f = c * n / (2 * L)
                        if (f > 250) break
                        if (f < 25) continue
                        modes.add(doubleArrayOf(f, cos(n * PI * ss / L) * cos(n * PI * mq / L)))
                    }
                }
                modes.sortBy { it[0] }
                while (modes.size > 24) modes.removeAt(modes.size - 1)
                val mo = DoubleArray(len); val dec = exp(-6.908 / (rt * 1.1 * fs))
                for (md in modes) {
                    val w = 2 * PI * md[0] / fs; var e = 1.0
                    for (i in i0 until len) { mo[i] += md[1] * e * cos(w * (i - i0)); e *= dec }
                }
                var Em = 0.0; val rp = max(1, Math.round(0.03 * fs).toInt())
                for (i in i0 until len) {
                    val u = min(1.0, (i - i0).toDouble() / rp); val q = smooth(u)
                    mo[i] *= q; Em += mo[i] * mo[i]
                }
                val gm2 = if (Em > 0) 0.5 * iR * sqrt(0.8 * gT * gT / (dc * dc) / Em) else 0.0
                for (i in 0 until len) h[i] += mo[i] * gm2
            }
            out.add(h)
        }
        return out.toTypedArray()
    }

    /* hs: [AL,AR] hoặc [AL,AR,BL,BR]; có B thì trộn A→B chậm theo thời gian */
    fun convolve(x: FloatArray, hs: List<DoubleArray>, dep: Double, fs: Int, post: (Double, String) -> Unit): Array<FloatArray> {
        val L = hs[0].size; val nh = hs.size
        var NF = 2; while (NF < 2 * L) NF = NF shl 1
        val B = NF - L + 1; val f = FFT(NF); val n = x.size + L - 1
        val Hr = Array(nh) { i -> DoubleArray(NF).also { System.arraycopy(hs[i], 0, it, 0, L) } }
        val Hi = Array(nh) { DoubleArray(NF) }
        for (i in 0 until nh) f.run(Hr[i], Hi[i], false)
        var mx: FloatArray? = null
        if (nh > 2) mx = FloatArray(n) { i ->
            val t = i.toDouble() / fs
            (dep * (0.5 + 0.3 * sin(6.2832 * 0.11 * t + 1.3) + 0.2 * sin(6.2832 * 0.27 * t + 4.1))).toFloat()
        }
        val out = arrayOf(FloatArray(n), FloatArray(n))
        val ar = DoubleArray(NF); val ai = DoubleArray(NF); val br = DoubleArray(NF); val bi = DoubleArray(NF)
        var pos = 0
        while (pos < x.size) {
            java.util.Arrays.fill(ar, 0.0); java.util.Arrays.fill(ai, 0.0)
            val m = min(B, x.size - pos)
            for (i in 0 until m) ar[i] = x[pos + i].toDouble()
            f.run(ar, ai, false)
            for (c in 0 until nh) {
                val hr = Hr[c]; val hi = Hi[c]
                for (k in 0 until NF) { br[k] = ar[k] * hr[k] - ai[k] * hi[k]; bi[k] = ar[k] * hi[k] + ai[k] * hr[k] }
                f.run(br, bi, true)
                val o = out[c and 1]; val e = min(m + L - 1, n - pos)
                if (mx == null) for (i in 0 until e) o[pos + i] += br[i].toFloat()
                else if (c < 2) for (i in 0 until e) o[pos + i] += (br[i] * (1 - mx[pos + i])).toFloat()
                else for (i in 0 until e) o[pos + i] += (br[i] * mx[pos + i]).toFloat()
            }
            post(0.15 + 0.65 * min(1.0, (pos + B).toDouble() / x.size), "Mic đang thu âm trong phòng…")
            pos += B
        }
        return out
    }

    /* Lấy mẫu lại có lệch/trôi đồng hồ (analog hole) hoặc đổi tần số lấy mẫu thuần tuý (ppm = 0) */
    fun resample(chs: Array<FloatArray>, fs: Int, fo: Int, ppm: Double, drPpm: Double, o0: Double): Array<FloatArray> {
        val e0 = ppm * 1e-6; val dr = drPpm * 1e-6; val Tp = 23.0; val ph = 1.7; val K = dr * Tp / (2 * PI)
        val nIn = chs[0].size
        if (fo < fs) chs.forEach { c -> filt(c, bq("lp", 0.42 * fo, 0.5412, 0.0, fs)); filt(c, bq("lp", 0.42 * fo, 1.3065, 0.0, fs)) }
        val cap = ceil(nIn.toDouble() * fo / fs * 1.002).toInt() + 8
        val out = Array(chs.size) { FloatArray(cap) }
        var m = 0
        for (k in 0 until cap) {
            val t = k.toDouble() / fo
            val pos = (t * (1 + e0) + K * (cos(ph) - cos(2 * PI * t / Tp + ph))) * fs + o0
            if (pos >= nIn - 2) break
            val i = floor(pos).toInt(); val f = pos - i; val i0 = if (i > 0) i - 1 else 0
            for (c in chs.indices) {
                val h = chs[c]
                val a = h[i0].toDouble(); val b = h[i].toDouble(); val cc = h[i + 1].toDouble(); val d = h[i + 2].toDouble()
                out[c][k] = (b + 0.5 * f * (cc - a + f * (2 * a - 5 * b + 4 * cc - d + f * (3 * (b - cc) + d - a)))).toFloat()
            }
            m = k + 1
        }
        return Array(chs.size) { if (out[it].size == m) out[it] else out[it].copyOf(m) }
    }

    fun run(box: Box, p: Params, post: (Double, String) -> Unit): Pcm {
        val x = box.a!!
        val fs = p.fs; val n0 = x.size; val iS = p.iS; val iSp = if (p.voice) 0.0 else p.iS; val iR = p.iR; val iN = p.iN
        post(0.02, "Dựng đáp ứng xung của phòng…")
        val hA = buildIR(p, 7, 0.0); post(0.06, "Dựng đáp ứng xung của phòng…")
        val hB = if (iR > 0) buildIR(p, 29, 0.04 * iR) else null
        post(0.1, "Xử lý loa…")
        var pe = 0.0
        for (v in x) pe = max(pe, abs(v.toDouble()))
        if (pe == 0.0) pe = 1.0
        /* loa: méo phi đối xứng */
        val k = max(0.05, p.drv * p.vol); val tk = tanh(k); val asym = 0.18 * iS; val ta = tanh(asym)
        if (p.voice) { for (i in 0 until n0) x[i] = (x[i] / pe).toFloat() }
        else for (i in 0 until n0) x[i] = ((tanh(k * x[i] / pe + asym) - ta) / tk).toFloat()
        /* loa nóng lên */
        if (iSp > 0) {
            val a = exp(-1 / (fs * 0.35)); val cc = 0.45 * iS * min(2.0, p.vol); var e = 0.0
            for (i in 0 until n0) {
                val v = x[i].toDouble(); val gc = 1 / (1 + cc * sqrt(e))
                e = a * e + (1 - a) * v * v; x[i] = (v * gc).toFloat()
            }
        }
        filt(x, bq("hp", p.hp, 0.8, 0.0, fs)); filt(x, bq("pk", p.pf, 1.2, p.pg, fs)); filt(x, bq("lp", min(p.lp, fs * 0.45), 0.7, 0.0, fs))
        /* giọng người */
        if (p.voice) {
            val cv = (p.sa[0] * (p.m[0] - p.s[0]) + p.sa[1] * (p.m[1] - p.s[1]) + p.sa[2] * (p.m[2] - p.s[2])) / (if (p.d != 0.0) p.d else 1.0)
            filt(x, bq("pk", 180.0, 0.7, p.vw, fs)); filt(x, bq("pk", 3500.0, 0.8, p.vb, fs))
            filt(x, bq("lp", max(2500.0, 9000 * (1 - 0.75 * (1 - cv) / 2)), 0.7, 0.0, fs))
        }
        /* đáp ứng tần số gồ ghề của loa thật */
        if (iSp > 0) {
            val rs = Rng(41 + p.sid * 17)
            for (j in 0 until 7) {
                val f = min(200 * 40.0.pow(rs.next()), fs * 0.4); val q = 1.5 + rs.next() * 4; val gd = (rs.next() * 2 - 1) * 5 * iS * p.rg
                filt(x, bq("pk", f, q, gd, fs))
            }
        }
        /* loa rè khi bass mạnh */
        if (iSp > 0 && p.drv * p.vol > 0.7) {
            val am = min(1.2, p.drv * p.vol - 0.7) * 0.14 * iS; val nb = FloatArray(n0); val ra = Rng(19)
            for (i in 0 until n0) nb[i] = ra.g().toFloat()
            filt(nb, bq("hp", 1200.0, 0.7, 0.0, fs)); filt(nb, bq("lp", min(6000.0, fs * 0.4), 0.7, 0.0, fs))
            val la = exp(-2 * PI * 180 / fs); val ea = exp(-1 / (fs * 0.02)); var l1 = 0.0; var l2 = 0.0; var en = 0.0
            for (i in 0 until n0) {
                l1 = la * l1 + (1 - la) * x[i]; l2 = la * l2 + (1 - la) * l1
                en = ea * en + (1 - ea) * abs(l2)
                x[i] = (x[i] + nb[i] * min(1.0, 3 * max(0.0, en - 0.1)) * am).toFloat()
            }
        }
        val iM = p.iM; val r1 = rms(x)
        val hs = if (hB != null) listOf(hA[0], hA[1], hB[0], hB[1]) else listOf(hA[0], hA[1])
        val cv = convolve(x, hs, if (hB != null) 0.6 * iR else 0.0, fs, post)
        box.a = null
        var wl = cv[0]; var wr = cv[1]; var n = wl.size; var fo = fs
        post(0.82, "Micro: lọc, tiếng ồn nền…")
        val cut = max(5000.0, min(19000.0, min(20000 / (1 + 0.09 * p.d), fs * 0.45)))
        val rn = Rng(11)
        val prox = 8 * (1 - p.am) / (1 + (p.d / 0.3).pow(2))
        /* nền ồn lúc to lúc nhỏ */
        val md = FloatArray(n)
        val mdA = exp(-2 * PI * 0.4 / fs); val mdS = sqrt((1 - mdA) / (1 + mdA)); val rq = Rng(5); var mdL = 0.0
        for (i in 0 until n) { mdL = mdA * mdL + (1 - mdA) * rq.g(); md[i] = max(0.35, 1 + 0.45 * iN * mdL / mdS).toFloat() }
        val nz = FloatArray(n)
        val ws = arrayOf(wl, wr)
        for (ci in 0..1) {
            val w = ws[ci]; val mq = p.mics[ci]
            val dx = p.s[0] - p.m[0]; val dy = p.s[1] - p.m[1]; val dz = p.s[2] - p.m[2]
            val dd = sqrt(dx * dx + dy * dy + dz * dz).let { if (it == 0.0) 1.0 else it }
            val cs = (mq.ax[0] * dx + mq.ax[1] * dy + mq.ax[2] * dz) / dd
            val cutc = max(3000.0, cut * (1 - 0.6 * iM * (1 - cs) / 2))
            filt(w, bq("lp", cutc, 0.7, 0.0, fs)); filt(w, bq("hp", 70.0, 0.7, 0.0, fs))
            if (fs > 40000) filt(w, bq("lp", 18000.0, 0.7, 0.0, fs))
            if (prox > 0.3) filt(w, bq("pk", 110.0, 0.5, prox, fs))
            if (ci != 0 && iS > 0) {
                val mg = 10.0.pow(-0.5 * iS / 20).toFloat()
                for (i in 0 until n) w[i] *= mg
                filt(w, bq("pk", 4500.0, 1.0, 1.2 * iS, fs))
            }
            var l = 0.0
            for (i in 0 until n) { val q = rn.g(); l = 0.97 * l + 0.03 * q; nz[i] = ((q * 0.3 + l * 4) * md[i]).toFloat() }
            val rz = rms(nz).let { if (it == 0.0) 1.0 else it }
            val g = r1 * 10.0.pow(p.noi / 20) / rz
            for (i in 0 until n) w[i] = (w[i] + nz[i] * g).toFloat()
        }
        /* ù điện 50 Hz và tiếng động đời thường */
        if (iN > 0) {
            val gref = r1 * 10.0.pow(p.noi / 20); val ga = gref * 0.6 * iN; val hw = doubleArrayOf(1.0, 0.55, 0.7, 0.25); var ph = 0.0
            for (i in 0 until n) {
                ph += 2 * PI * 50 * (1 + 0.0007 * sin(6.2832 * 0.05 * i / fs)) / fs
                var q = 0.0
                for (j in 0 until 4) q += hw[j] * sin((j + 1) * ph + j * 0.7)
                q *= ga; wl[i] += q.toFloat(); wr[i] += (q * 0.9).toFloat()
            }
            val re = Rng(77); val dur = n.toDouble() / fs; val sc = 0.5 + 0.5 * iN
            fun add(b: DoubleArray, t: Double) {
                val i0 = Math.round(t * fs).toInt(); val dR = (re.next() * 6).toInt(); val gR = 0.75 + 0.5 * re.next()
                for (j in b.indices) {
                    val a = i0 + j
                    if (a < n) wl[a] += b[j].toFloat()
                    if (a + dR < n) wr[a + dR] += (b[j] * gR).toFloat()
                }
            }
            fun peak(b: DoubleArray, A: Double): DoubleArray {
                var m = 0.0
                for (v in b) m = max(m, abs(v))
                val s = A / (if (m == 0.0) 1.0 else m)
                for (j in b.indices) b[j] *= s
                return b
            }
            fun thump(): DoubleArray {
                val b = DoubleArray((0.8 * fs).toInt()); val a = exp(-2 * PI * (70 + re.next() * 160) / fs); val tau = 0.06 + re.next() * 0.14
                var l1 = 0.0; var l2 = 0.0
                for (j in b.indices) {
                    l1 = a * l1 + (1 - a) * re.g(); l2 = a * l2 + (1 - a) * l1
                    b[j] = l2 * exp(-j / (fs * tau)) * min(1.0, j / (fs * 0.004))
                }
                return peak(b, gref * (3 + 7 * re.next()) * sc)
            }
            fun tick(): DoubleArray {
                val b = DoubleArray((0.06 * fs).toInt()); val tau = 0.002 + re.next() * 0.004; var l = 0.0
                for (j in b.indices) { val w = re.g(); l = 0.9 * l + 0.1 * w; b[j] = (w - l) * exp(-j / (fs * tau)) }
                return peak(b, gref * (2 + 5 * re.next()) * sc)
            }
            fun whoosh(): DoubleArray {
                val N = ((1.2 + re.next() * 1.2) * fs).toInt(); val b = DoubleArray(N); val a = exp(-2 * PI * (250 + re.next() * 350) / fs)
                var l1 = 0.0; var l2 = 0.0
                for (j in 0 until N) {
                    val q = sin(PI * j / N); l1 = a * l1 + (1 - a) * re.g(); l2 = a * l2 + (1 - a) * l1
                    b[j] = l2 * q * q
                }
                return peak(b, gref * (2.5 + 2 * re.next()) * sc)
            }
            val rate = 0.3 * iN; val ev = ArrayList<Double>()
            var t = -ln(1 - re.next()) / rate
            while (t < dur - 0.15) { ev.add(t); t += -ln(1 - re.next()) / rate }
            if (ev.isEmpty() && dur > 2.5) ev.add(dur * (0.25 + 0.5 * re.next()))
            for (tt in ev) {
                val u = re.next()
                add(if (u < 0.45) thump() else if (u < 0.75) tick() else whoosh(), tt)
            }
        }
        /* micro không hoàn hảo: nén, bão hoà */
        if (iM > 0) {
            post(0.88, "Micro: tiền khuếch đại, nén, lượng tử…")
            for (w in ws) {
                filt(w, bq("pk", 9000.0, 2.0, 4 * iM, fs)); filt(w, bq("pk", 2800.0, 1.5, -3 * iM, fs)); filt(w, bq("pk", 420.0, 2.0, -2 * iM, fs))
            }
            val rm = max(1e-9, (rms(wl) + rms(wr)) / 2); val at = exp(-1 / (fs * 0.004)); val rl = exp(-1 / (fs * 0.45)); val th = (5 - 3 * iM) * rm
            var e = 0.0
            for (i in 0 until n) {
                val a = max(abs(wl[i].toDouble()), abs(wr[i].toDouble()))
                e = if (a > e) at * e + (1 - at) * a else rl * e + (1 - rl) * a
                val g = 1 / (1 + 1.5 * iM * e / (2.5 * rm))
                wl[i] = (tanh(wl[i] * g / th) * th).toFloat(); wr[i] = (tanh(wr[i] * g / th) * th).toFloat()
            }
        }
        if (p.ah) {
            post(0.9, "Máy thu: lệch đồng hồ, lấy mẫu lại…")
            val fo2 = if (p.ahFs > 0) p.ahFs else fs
            val o = resample(arrayOf(wl, wr), fs, fo2, p.ahPpm, p.ahDr, Rng(123).next())
            wl = o[0]; wr = o[1]; fo = fo2; n = wl.size
        }
        var mxv = 0.0
        for (i in 0 until n) mxv = max(mxv, max(abs(wl[i].toDouble()), abs(wr[i].toDouble())))
        val scl = (if (p.norm) 0.89 / mxv else if (mxv > 0.99) 0.99 / mxv else 1.0).toFloat()
        for (i in 0 until n) { wl[i] *= scl; wr[i] *= scl }
        if (iM > 0) {
            val q = 2.0.pow(-(14 - 6 * iM)); val rd = Rng(99)
            for (w in arrayOf(wl, wr)) for (i in 0 until n) w[i] = (Math.round((w[i] + (rd.next() - rd.next()) * q) / q) * q).toFloat()
        }
        post(0.92, "Đóng gói…")
        return Pcm(wl, wr, fo)
    }
}
