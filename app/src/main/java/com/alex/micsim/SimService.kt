package com.alex.micsim

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.*
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.IOException

enum class St { WAIT, RUN, SAVE, DONE, ERR }

class Job(val uri: Uri?, val name: String, val demo: Boolean) {
    // Cài đặt chốt lúc bấm "Bắt đầu"
    var codec = "aac"
    var level = 1               // mức nén
    var capKbps = 0.0           // giới hạn bitrate tối đa, 0 = không giới hạn
    var outRate = 0             // tần số lấy mẫu đầu ra, 0 = theo nguồn
    var cbr = false             // false = VBR (chuẩn), true = CBR (nhanh)
    var enc = 0                 // 0 tự động, 1 phần cứng, 2 phần mềm
    var room = Room()
    var outDir: Uri? = null
    var deleteOriginal = false
    var keepTime = true

    @Volatile var state = St.WAIT
    @Volatile var progress = 0
    @Volatile var phase = ""
    @Volatile var detail = ""
    @Volatile var encFrac = 0.0
    var msg = ""
    var t0 = 0L; var wallStart = 0L
    var durSec = 0.0
    var srcBytes = 0L; var estBytes = 0L; var outBytes = 0L
    var srcFs = 0
    var outUri: Uri? = null
    var outMime = ""
    var tCreate = 0L; var tMod = 0L
    var savePct = 0; var saveEta = -1.0; var saveSpeed = 0.0
    val eta = Eta()
    val szp = SizePred()
    @Volatile var thumb: Bitmap? = null
    fun reset() {
        state = St.WAIT; progress = 0; msg = ""; phase = ""; detail = ""; encFrac = 0.0
        savePct = 0; saveEta = -1.0; saveSpeed = 0.0
        eta.reset(SystemClock.elapsedRealtime()); szp.reset(estBytes)
    }
}

fun clockText(ms: Long): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))

class SimService : Service() {
    companion object {
        val jobs = mutableListOf<Job>()
        var onChange: (() -> Unit)? = null
        @Volatile var active = false
        const val CH = "simulate"
        const val CH_DONE = "done"
        const val ACT_STOP = "com.alex.micsim.STOP"
        const val ACCENT = 0xFF4F6BFF.toInt()
    }

    private val main = Handler(Looper.getMainLooper())
    private var current: Job? = null
    private var tmpFile: File? = null
    private val session = ArrayList<Job>()
    @Volatile private var runId = 0
    private var wake: PowerManager.WakeLock? = null
    private lateinit var nm: NotificationManager

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        CrashGuard.install(applicationContext)
        cacheDir.listFiles()?.filter { it.name.startsWith("out_") }?.forEach { it.delete() }
        nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Đang mô phỏng", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Tiến độ mô phỏng mic thu loa"; setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "Hoàn tất", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Báo kết quả khi mô phỏng xong"
        })
        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "micsim:wake").apply { acquire(6 * 60 * 60 * 1000L) }
        startForeground(1, notifFor(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == ACT_STOP) { stopAll(); return START_NOT_STICKY }
        if (current == null) next()
        return START_NOT_STICKY
    }

    // ---------- Thông báo ----------
    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    private fun stopPi() = PendingIntent.getService(this, 1, Intent(this, SimService::class.java).setAction(ACT_STOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notifFor(j: Job?): Notification {
        val b = NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat).setColor(ACCENT)
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp()).addAction(0, "Dừng", stopPi())
        if (j == null) return b.setContentTitle("Mic Thu Loa").setContentText("Đang chuẩn bị…").setProgress(0, 0, true).build()
        b.setSubText("File ${jobs.indexOf(j) + 1}/${jobs.size} · ${Codecs.byId(j.codec).label}")
        b.setLargeIcon(j.thumb)
        if (j.wallStart > 0) b.setUsesChronometer(true).setWhen(j.wallStart).setShowWhen(true)
        if (j.state == St.SAVE) {
            val sp = "%.0f MB/s".format(j.saveSpeed) + (if (j.saveEta >= 0) " · còn ${fmtDur(j.saveEta)}" else "")
            b.setContentTitle("Đang lưu · ${j.savePct}%").setContentText(j.name).setProgress(100, j.savePct, false)
                .setStyle(NotificationCompat.BigTextStyle().bigText("${j.name}\n$sp"))
        } else {
            val e = j.eta.text()
            val etaPart = when { j.progress >= 98 -> "sắp xong"; j.eta.disp < 0 -> "đang đo tốc độ…"; else -> "còn ${e.t}" }
            val sz = j.szp.est()
            val szLine = if (sz != null) "≈ ${humanSize(sz[1])}" else ""
            val big = buildString {
                append(j.name); append("\n${j.phase.lowercase().replaceFirstChar { it.uppercase() }} · $etaPart")
                if (e.atMs > 0) append(" · xong lúc ${clockText(e.atMs)}")
                if (szLine.isNotEmpty()) append("\nDung lượng dự đoán $szLine")
            }
            b.setContentTitle("${j.progress}% · $etaPart")
                .setContentText(if (szLine.isNotEmpty()) "${j.name} · $szLine" else j.name)
                .setProgress(100, j.progress, j.progress == 0)
                .setStyle(NotificationCompat.BigTextStyle().bigText(big))
        }
        return b.build()
    }

    // Luôn chạy trên luồng chính
    private fun update(j: Job) {
        main.post {
            if (j.state == St.RUN || j.state == St.SAVE) nm.notify(1, notifFor(j))
            onChange?.invoke()
        }
    }

    // ---------- Dừng / kết thúc ----------
    private fun stopAll() {
        runId++
        current?.let { if (it.state == St.RUN || it.state == St.SAVE) it.reset() }
        CrashGuard.clear(this)
        tmpFile?.delete(); tmpFile = null
        current = null; active = false
        onChange?.invoke()
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private fun endAll() {
        current = null; active = false
        val done = session.filter { it.state == St.DONE }
        val err = session.count { it.state == St.ERR }
        if (done.isNotEmpty() || err > 0) {
            val out = done.sumOf { it.outBytes }
            val total = if (out > 0) "Tổng dung lượng ${humanSize(out)}" else ""
            val title = if (err == 0) "Hoàn tất ${done.size} file" else "Xong ${done.size}/${session.size} file · $err lỗi"
            val lines = session.take(6).joinToString("\n") {
                if (it.state == St.DONE) "✓ ${it.name} · ${humanSize(it.outBytes)}" else "✕ ${it.name} · ${it.msg.take(60)}"
            } + (if (session.size > 6) "\n… và ${session.size - 6} file khác" else "")
            nm.notify(2, NotificationCompat.Builder(this, CH_DONE)
                .setSmallIcon(R.drawable.ic_stat).setColor(ACCENT)
                .setContentTitle(title).setContentText(total.ifEmpty { "Bấm để xem kết quả" })
                .setStyle(NotificationCompat.BigTextStyle().bigText(if (total.isNotEmpty()) "$total\n$lines" else lines))
                .setCategory(NotificationCompat.CATEGORY_STATUS).setAutoCancel(true).setContentIntent(openApp())
                .build())
        }
        onChange?.invoke()
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    // ---------- Chạy từng file ----------
    private fun next() {
        val j = jobs.firstOrNull { it.state == St.WAIT }
        if (j == null) { endAll(); return }
        current = j
        val now = SystemClock.elapsedRealtime()
        j.state = St.RUN; j.progress = 0; j.msg = ""; j.t0 = now; j.wallStart = System.currentTimeMillis()
        j.phase = "ĐANG KIỂM TRA"; j.detail = ""; j.encFrac = 0.0
        j.eta.reset(now)
        if (!session.contains(j)) session.add(j)
        update(j)
        val my = runId
        Thread { work(j, my) }.start()
        poll(j, my)
    }

    private fun failJ(j: Job, my: Int, m: String, tmp: File?) {
        tmp?.delete(); CrashGuard.clear(this)
        main.post {
            if (runId != my) return@post
            j.state = St.ERR; j.msg = m; tmpFile = null
            update(j); current = null; next()
        }
    }

    private fun work(j: Job, my: Int) {
        val cancelled = { runId != my }
        var tmp: File? = null
        try {
            if (!j.demo) readOrigTimes(j)
            val c = Codecs.byId(j.codec)
            val pr = if (j.demo) Probe(44100, 1, 7.0, "demo", 0L) else Planner.probe(this, j.uri!!)
            if (pr == null) { failJ(j, my, "Không đọc được âm thanh trong file này.", null); return }
            j.durSec = pr.durSec; j.srcBytes = pr.bytes; j.srcFs = pr.fs
            if (!j.demo && !Enc.canDecode(pr.mime)) { failJ(j, my, "Máy không có bộ giải mã cho định dạng ${pr.mime}.", null); return }
            val maxS = Planner.maxSeconds(pr.fs, j.room)
            if (pr.durSec > maxS) {
                failJ(j, my, "File dài ${fmtDur(pr.durSec)}, vượt mức máy xử lý được (khoảng ${fmtDur(maxS)} ở ${pr.fs / 1000.0} kHz). Hãy cắt ngắn file.", null); return
            }
            // Kiểm tra encoder trước khi chạy để tránh mất công mô phỏng rồi mới báo lỗi
            val want = if (j.outRate > 0) j.outRate else if (j.room.ah && j.room.ahFs > 0) j.room.ahFs else pr.fs
            val br = Planner.bitrate(c, j.level, j.capKbps)
            val chk = Enc.preflight(c, j.enc, want, 2, br, j.cbr)
            if (!chk.ok) { failJ(j, my, chk.msg, null); return }
            if (chk.rate != want) j.msg += "Encoder ${c.label} không nhận ${want} Hz, dùng ${chk.rate} Hz. "
            j.estBytes = Planner.estimate(c, j.level, j.capKbps, pr.durSec, pr.fs, j.room, j.outRate)
            main.post { j.szp.reset(j.estBytes) }
            update(j)

            // 1. Giải mã
            j.phase = "ĐANG ĐỌC FILE"; j.detail = if (j.demo) "Tạo âm thử" else "Giải mã ${pr.mime}"
            var pair: Pair<FloatArray, Int>? =
                if (j.demo) AudioIO.demo()
                else AudioIO.decode(this, j.uri!!, pr.durSec, { j.progress = (it * 3).toInt() }, cancelled)
            val fs = pair!!.second
            val box = Box(pair.first); pair = null
            j.srcFs = fs

            // 2. Mô phỏng phòng
            j.phase = "ĐANG MÔ PHỎNG PHÒNG"
            val res = Dsp.run(box, j.room.params(fs)) { v, s ->
                if (cancelled()) throw StopEx()
                j.progress = (3 + v / 0.92 * 77).toInt().coerceIn(0, 80); j.detail = s
            }
            var chs = arrayOf(res.l, res.r)
            if (chk.rate != res.fs) {
                j.detail = "Đổi tần số lấy mẫu ${res.fs} → ${chk.rate} Hz"
                chs = Dsp.resample(chs, res.fs, chk.rate, 0.0, 0.0, 0.0)
            }
            if (chk.ch == 1) chs = AudioIO.mixMono(chs)

            // 3. Mã hoá
            val f = File(cacheDir, "out_${System.nanoTime()}.${c.ext}")
            tmp = f; tmpFile = f
            j.phase = "ĐANG MÃ HOÁ ${c.label.uppercase()}"; j.detail = chk.name ?: "Bộ ghi WAV tích hợp"
            val onEnc = { p: Double -> j.encFrac = p; j.progress = (80 + p * 17).toInt().coerceIn(80, 97) }
            if (c.mime == null) AudioIO.writeWav(f, chs, chk.rate, if (j.level == 0) 24 else 16, onEnc, cancelled)
            else {
                CrashGuard.mark(this, c.id)      // nếu app chết ngay trong encoder, lần sau sẽ báo đúng nguyên nhân
                AudioIO.encode(c, chk, chs, f, chk.bitrate, j.level, onEnc, cancelled)
                CrashGuard.clear(this)
            }
            if (cancelled()) throw StopEx()

            // 4. Lưu
            saveFile(j, f, c, my)
            main.post {
                if (runId == my) { tmpFile = null; update(j); current = null; next() }
            }
        } catch (e: StopEx) {
            tmp?.delete()
        } catch (e: OutOfMemoryError) {
            failJ(j, my, "Hết bộ nhớ khi xử lý. Hãy dùng file ngắn hơn hoặc tần số lấy mẫu thấp hơn.", tmp)
        } catch (e: Throwable) {
            failJ(j, my, e.message?.takeIf { it.isNotEmpty() } ?: "Lỗi: ${e.javaClass.simpleName}", tmp)
        }
    }

    private fun saveFile(j: Job, tmp: File, c: Codec, my: Int) {
        j.state = St.SAVE; j.progress = 100; j.phase = "ĐANG LƯU FILE"; j.savePct = 0; j.saveEta = -1.0; j.saveSpeed = 0.0
        update(j)
        var u: Uri? = null
        try {
            u = createTarget(j, c)
            var copied = 0L
            val total = tmp.length(); val ts = SystemClock.elapsedRealtime(); var lastUi = 0L
            contentResolver.openOutputStream(u, "w")!!.use { o ->
                tmp.inputStream().use { ins ->
                    val buf = ByteArray(1 shl 20)
                    while (true) {
                        if (runId != my) throw StopEx()
                        val n = ins.read(buf); if (n < 0) break
                        o.write(buf, 0, n); copied += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUi >= 300) {
                            lastUi = now
                            val el = (now - ts) / 1000.0
                            val sp = if (el > 0.5) copied / el else 0.0
                            j.savePct = if (total > 0) (copied * 100 / total).toInt() else 0
                            j.saveSpeed = sp / 1048576.0
                            j.saveEta = if (sp > 0) (total - copied) / sp else -1.0
                            update(j)
                        }
                    }
                }
            }
            if (runId != my) throw StopEx()
            j.savePct = 100
            if (copied <= 0 || copied != tmp.length()) throw IOException("File ghi ra không đầy đủ.")
            j.outBytes = copied
            finalizeOk(j, u, c)
        } catch (e: StopEx) {
            u?.let { deleteDoc(it) }; throw e
        } catch (e: Exception) {
            u?.let { deleteDoc(it) }
            throw IOException(
                if ((e.message ?: "").let { it.contains("ENOSPC") || it.contains("No space", true) })
                    "Hết bộ nhớ khi lưu. Hãy dọn thêm chỗ trống hoặc chọn thư mục ở thẻ nhớ."
                else "Lỗi lưu: ${e.message}")
        } finally { tmp.delete() }
    }

    private fun finalizeOk(j: Job, u: Uri, c: Codec) {
        val keep = j.keepTime && j.tMod > 0
        if (keep) setMtime(u, j.tMod)
        if (u.authority == MediaStore.AUTHORITY) {
            try {
                contentResolver.update(u, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                    if (keep) put(MediaStore.MediaColumns.DATE_MODIFIED, j.tMod / 1000)
                }, null, null)
            } catch (_: Exception) {
                try { contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) } catch (_: Exception) {}
            }
        }
        j.state = St.DONE; j.progress = 100; j.outUri = u; j.outMime = c.outMime
        j.msg += "Đã lưu ${nameOfUri(u)}"
        if (j.deleteOriginal && !j.demo && j.uri != null) {
            val od = outDurMs(u); val sd = (j.durSec * 1000).toLong()
            val ok = od > 0 && sd > 0 && od >= sd - Math.max(1000L, sd / 50)
            j.msg += if (!ok) " · giữ file gốc (không xác minh được file mới)"
                     else if (deleteDoc(j.uri)) " · đã xoá file gốc" else " · không xoá được file gốc"
        }
    }

    private fun poll(j: Job, my: Int) {
        if (runId != my || current !== j || (j.state != St.RUN && j.state != St.SAVE)) return
        val now = SystemClock.elapsedRealtime()
        if (j.state == St.RUN) {
            j.eta.push((now - j.t0) / 1000.0, j.progress / 100.0)
            if (j.phase.startsWith("ĐANG MÃ HOÁ")) j.szp.push(j.encFrac, tmpFile?.length() ?: 0L)
        }
        j.eta.tick(now)
        update(j)
        main.postDelayed({ poll(j, my) }, 500)
    }

    // ---------- Mốc thời gian gốc ----------
    private fun readOrigTimes(j: Job) {
        val u = j.uri ?: return
        var mod = 0L
        try {
            contentResolver.query(u, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) mod = it.getLong(0)
            }
        } catch (_: Exception) {}
        var create = 0L
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(this, u)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.let { create = parseMetaDate(it) }
        } catch (_: Exception) {} finally { try { r.release() } catch (_: Exception) {} }
        val min = 631152000000L
        if (mod < min) mod = 0L
        if (create < min) create = 0L
        if (create == 0L) create = mod
        if (mod == 0L) mod = create
        j.tCreate = create; j.tMod = mod
    }

    private fun parseMetaDate(s: String): Long = try {
        val f = java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        f.parse(s.substring(0, 15))?.time ?: 0L
    } catch (_: Exception) { 0L }

    private fun setMtime(u: Uri, ms: Long) {
        try { contentResolver.openFileDescriptor(u, "rw")?.use { p -> File("/proc/self/fd/${p.fd}").setLastModified(ms) } } catch (_: Exception) {}
    }

    // ---------- File đích ----------
    private fun createTarget(j: Job, c: Codec): Uri {
        val base = j.name.substringBeforeLast('.')
        val fileName = "${base}_mic.${c.ext}"
        j.outDir?.let { dir ->
            try {
                val parent = DocumentsContract.buildDocumentUriUsingTree(dir, DocumentsContract.getTreeDocumentId(dir))
                DocumentsContract.createDocument(contentResolver, parent, c.outMime, fileName)?.let { return it }
            } catch (_: Exception) {}
            if (!j.msg.contains("Music/MicSim")) j.msg += "Không ghi được vào thư mục đã chọn, đã lưu ở Music/MicSim. "
        }
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, c.outMime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/MicSim")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v)
            ?: throw IOException("Không tạo được file đầu ra.")
    }

    private fun nameOfUri(u: Uri): String = try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file"
    } catch (_: Exception) { "file" }

    private fun outDurMs(u: Uri): Long {
        val r = MediaMetadataRetriever()
        return try { r.setDataSource(this, u); r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L }
        catch (_: Exception) { 0L } finally { try { r.release() } catch (_: Exception) {} }
    }

    private fun deleteDoc(u: Uri): Boolean {
        try { if (DocumentsContract.isDocumentUri(this, u) && DocumentsContract.deleteDocument(contentResolver, u)) return true } catch (_: Exception) {}
        return try { contentResolver.delete(u, null, null) > 0 } catch (_: Exception) { false }
    }

    override fun onDestroy() {
        runId++
        tmpFile?.delete(); active = false
        wake?.takeIf { it.isHeld }?.release(); super.onDestroy()
    }
}
