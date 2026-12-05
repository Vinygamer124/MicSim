package com.alex.micsim

import kotlin.math.*

// Thông số căn phòng / loa / mic (port từ bảng G, PR, VP, SPK của bản HTML). Không phụ thuộc Android.

class Spec(val id: String, val label: String, val min: Double, val max: Double, val step: Double, val def: Double, val unit: String)
class Group(val key: String, val title: String, val specs: List<Spec>)

object RoomDefs {
    val groups = listOf(
        Group("room", "Căn phòng", listOf(
            Spec("rw", "Chiều dài", 2.0, 40.0, 0.5, 6.0, " m"), Spec("rd", "Chiều rộng", 2.0, 30.0, 0.5, 5.0, " m"),
            Spec("rh", "Chiều cao", 2.0, 15.0, 0.1, 2.8, " m"), Spec("rt", "Độ vang (RT60)", 0.1, 3.5, 0.05, 0.6, " s"))),
        Group("pos", "Vị trí loa và mic", listOf(
            Spec("dist", "Khoảng cách loa – mic", 0.2, 12.0, 0.1, 2.0, " m"), Spec("ang", "Góc mic quanh loa", -80.0, 80.0, 5.0, 0.0, "°"),
            Spec("mh", "Độ cao mic", 0.3, 3.0, 0.1, 1.2, " m"), Spec("sy", "Loa quay lệch khỏi mic", -180.0, 180.0, 5.0, 0.0, "°"),
            Spec("my", "Mic quay lệch khỏi loa", -180.0, 180.0, 5.0, 0.0, "°"))),
        Group("spk", "Loa", listOf(Spec("vol", "Âm lượng loa (càng to càng méo)", 0.2, 4.0, 0.1, 1.0, ""))),
        Group("voice", "Giọng tùy chỉnh", listOf(
            Spec("vh", "Độ cao miệng", 0.8, 2.0, 0.05, 1.6, " m"), Spec("vw", "Độ trầm ấm", -8.0, 8.0, 0.5, 0.0, " dB"),
            Spec("vb", "Độ sáng, rõ lời", -8.0, 8.0, 0.5, 0.0, " dB"))),
        Group("mic", "Micro", listOf(
            Spec("sp", "Khoảng cách 2 mic", 0.0, 60.0, 1.0, 20.0, " cm"), Spec("noi", "Tiếng ồn nền", -70.0, -10.0, 1.0, -45.0, " dB"),
            Spec("iM", "Micro không thu hết", 0.0, 100.0, 5.0, 50.0, "%"))),
        Group("imp", "Độ không hoàn hảo (thực tế)", listOf(
            Spec("iS", "Loa và mic lệch chuẩn", 0.0, 100.0, 5.0, 50.0, "%"), Spec("iR", "Phòng không lý tưởng", 0.0, 100.0, 5.0, 60.0, "%"),
            Spec("iN", "Tạp âm đời thường", 0.0, 100.0, 5.0, 50.0, "%"))),
        Group("ah", "Chế độ analog hole", listOf(
            Spec("ahPpm", "Lệch đồng hồ máy thu", -300.0, 300.0, 5.0, 60.0, " ppm"), Spec("ahDr", "Đồng hồ trôi chậm theo thời gian", 0.0, 100.0, 5.0, 20.0, " ppm"))))

    val spkIds = listOf("laptop", "bt", "hifi", "pa", "voice")
    val spkNames = listOf("Loa laptop", "Loa bluetooth", "Loa hi-fi", "Loa hội trường", "Giọng người")
    val spkSubs = listOf("mỏng, ít trầm", "ù trầm", "trung thực", "công suất lớn", "tùy chỉnh")
    val micIds = listOf("omni", "card", "hyper")
    val micNames = listOf("Mic vô hướng", "Mic tim (cardioid)", "Mic hypercardioid")
    val micSubs = listOf("thu đều mọi phía", "thu phía trước", "hẹp, chọn lọc")
    val ahFsList = listOf(0, 48000, 44100, 22050, 16000, 8000)
    val ahFsNames = listOf("Gốc", "48k", "44,1k", "22k", "16k", "8k")

    // hp, lp, pf, pg, drv, rg
    val spk = mapOf(
        "laptop" to doubleArrayOf(380.0, 11000.0, 1800.0, 5.0, 2.5, 1.4), "bt" to doubleArrayOf(110.0, 15000.0, 180.0, 5.0, 1.8, 1.1),
        "hifi" to doubleArrayOf(40.0, 20000.0, 1000.0, 0.0, 0.5, 0.35), "pa" to doubleArrayOf(80.0, 16000.0, 3000.0, 3.0, 1.4, 0.9),
        "voice" to doubleArrayOf(80.0, 12000.0, 2800.0, 0.0, 0.5, 0.0))

    class Preset(val name: String, val v: Map<String, Double>, val spk: String, val mic: String)
    val presets = listOf(
        Preset("Phòng khách", mapOf("rw" to 5.0, "rd" to 4.0, "rh" to 2.7, "rt" to 0.5, "dist" to 2.5, "ang" to 20.0), "bt", "card"),
        Preset("Phòng thu nhỏ", mapOf("rw" to 4.0, "rd" to 3.5, "rh" to 2.6, "rt" to 0.25, "dist" to 1.0, "ang" to 0.0), "hifi", "card"),
        Preset("Phòng tắm", mapOf("rw" to 2.5, "rd" to 2.0, "rh" to 2.4, "rt" to 1.2, "dist" to 1.2, "ang" to 30.0), "bt", "omni"),
        Preset("Laptop ở xa", mapOf("rw" to 7.0, "rd" to 5.0, "rh" to 2.8, "rt" to 0.7, "dist" to 5.0, "ang" to -30.0), "laptop", "omni"),
        Preset("Hội trường", mapOf("rw" to 24.0, "rd" to 16.0, "rh" to 8.0, "rt" to 2.2, "dist" to 8.0, "ang" to 10.0), "pa", "card"),
        Preset("Nhà thờ", mapOf("rw" to 38.0, "rd" to 18.0, "rh" to 14.0, "rt" to 3.5, "dist" to 10.0, "ang" to 0.0), "pa", "omni"))

    val voicePresets = listOf(
        "Nam trầm" to mapOf("vh" to 1.7, "vw" to 5.0, "vb" to -1.0), "Nữ" to mapOf("vh" to 1.55, "vw" to -1.0, "vb" to 2.0),
        "Trẻ em" to mapOf("vh" to 1.2, "vw" to -4.0, "vb" to 3.0), "Ngồi nói" to mapOf("vh" to 1.1, "vw" to 0.0, "vb" to 0.0),
        "Thì thầm" to mapOf("vh" to 1.3, "vw" to -3.0, "vb" to 5.0))

    val ahPreset = mapOf("rw" to 4.0, "rd" to 3.5, "rh" to 2.6, "rt" to 0.2, "dist" to 0.6, "ang" to 0.0, "mh" to 1.1)
    const val AH_RT_MAX = 0.35

    fun spec(id: String): Spec = groups.flatMap { it.specs }.first { it.id == id }
}

class Geo(val L: DoubleArray, val s: DoubleArray, val sa: DoubleArray, val m: DoubleArray, val mics: List<MicPos>, val d: Double)

class Room {
    val v = HashMap<String, Double>()
    var spk = "bt"
    var mic = "card"
    var ah = false
    var ahFs = 0
    var norm = true

    operator fun get(id: String): Double = v[id] ?: RoomDefs.spec(id).def
    operator fun set(id: String, x: Double) { v[id] = x }

    fun copy(): Room = Room().also { r -> r.v.putAll(v); r.spk = spk; r.mic = mic; r.ah = ah; r.ahFs = ahFs; r.norm = norm }

    fun applyPreset(p: RoomDefs.Preset) { v.putAll(p.v); spk = p.spk; mic = p.mic; clampAh() }

    fun enableAh(on: Boolean) {
        ah = on
        if (on) v.putAll(RoomDefs.ahPreset)
        clampAh()
    }

    fun clampAh() { if (ah && this["rt"] > RoomDefs.AH_RT_MAX) v["rt"] = RoomDefs.AH_RT_MAX }

    fun rtMax(): Double = if (ah) RoomDefs.AH_RT_MAX else RoomDefs.spec("rt").max

    val voice get() = spk == "voice"

    fun geo(): Geo {
        val D2 = PI / 180
        val Lx = this["rw"]; val Ly = this["rd"]; val Lz = this["rh"]
        fun cl(x: Double, l: Double) = max(0.05, min(l - 0.05, x))
        val s = doubleArrayOf(min(0.7, Lx / 4), Ly / 2, min(if (voice) this["vh"] else 1.0, Lz - 0.2))
        val a = this["ang"] * D2
        val m = doubleArrayOf(cl(s[0] + this["dist"] * cos(a), Lx), cl(s[1] + this["dist"] * sin(a), Ly), min(this["mh"], Lz - 0.1))
        val to = doubleArrayOf(m[0] - s[0], m[1] - s[1], m[2] - s[2])
        val d = sqrt(to[0] * to[0] + to[1] * to[1] + to[2] * to[2])
        val u = DoubleArray(3) { to[it] / d }
        fun rz(w: DoubleArray, t: Double) = doubleArrayOf(w[0] * cos(t) - w[1] * sin(t), w[0] * sin(t) + w[1] * cos(t), w[2])
        val sa = rz(u, this["sy"] * D2)
        val ma = rz(DoubleArray(3) { -u[it] }, this["my"] * D2)
        val spr = if (mic == "omni") 0.0 else PI / 4
        val pn = hypot(ma[0], ma[1]).let { if (it == 0.0) 1.0 else it }
        val pp = doubleArrayOf(-ma[1] / pn, ma[0] / pn)
        val h = this["sp"] / 200
        val mics = listOf(1, -1).map { g ->
            MicPos(doubleArrayOf(cl(m[0] + g * h * pp[0], Lx), cl(m[1] + g * h * pp[1], Ly), m[2]), rz(ma, g * spr))
        }
        return Geo(doubleArrayOf(Lx, Ly, Lz), s, sa, m, mics, d)
    }

    fun params(fs: Int): Params {
        val q = geo(); val sp = RoomDefs.spk[spk]!!
        return Params().also { p ->
            p.fs = fs; p.rt = this["rt"]; p.am = when (mic) { "omni" -> 1.0; "card" -> 0.5; else -> 0.25 }
            p.vol = this["vol"]; p.noi = this["noi"]; p.norm = norm
            p.iS = this["iS"] / 100; p.iR = this["iR"] / 100; p.iN = this["iN"] / 100; p.iM = this["iM"] / 100
            p.sid = RoomDefs.spkIds.indexOf(spk); p.voice = voice; p.vw = this["vw"]; p.vb = this["vb"]
            p.ah = ah; p.ahPpm = this["ahPpm"]; p.ahDr = this["ahDr"]; p.ahFs = ahFs
            p.hp = sp[0]; p.lp = sp[1]; p.pf = sp[2]; p.pg = sp[3]; p.drv = sp[4]; p.rg = sp[5]
            p.L = q.L; p.s = q.s; p.sa = q.sa; p.m = q.m; p.mics = q.mics; p.d = q.d
        }
    }

    // Độ dài đuôi vang (giây) dùng để ước tính thời lượng đầu ra
    fun tailSec(): Double = min(4.0, this["rt"] * 1.15 + 0.12)

    fun summary(): String {
        val i = RoomDefs.spkIds.indexOf(spk)
        return "${RoomDefs.spkNames[i]} · ${RoomDefs.micNames[RoomDefs.micIds.indexOf(mic)].substringBefore(" (")} · ${"%.1f".format(java.util.Locale.US, this["dist"])} m · RT60 ${"%.2f".format(java.util.Locale.US, this["rt"])} s" +
            (if (ah) " · analog hole" else "")
    }
}
