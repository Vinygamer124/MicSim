package com.alex.micsim

import android.Manifest
import android.animation.LayoutTransition
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.animation.LinearInterpolator
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale
import kotlin.math.*

// Chọn nhiều file âm thanh / video, xin quyền ghi để còn xoá được file gốc
class PickAudio : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        )
}

// Thanh tiến trình: chạy mượt giữa các lần cập nhật, gradient, có chế độ "đang khởi động"
class Bar(ctx: Context, private val track: Int, private val c1: Int, private val c2: Int) : View(ctx) {
    private var shown = 0f
    private var anim: ValueAnimator? = null
    private var shim: ValueAnimator? = null
    private var phase = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()

    var indeterminate = false
        set(v) {
            if (field == v) return
            field = v
            shim?.cancel()
            if (v) shim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
                addUpdateListener { phase = it.animatedValue as Float; invalidate() }; start()
            }
            invalidate()
        }

    fun set(v: Float, animate: Boolean = true) {
        val t = v.coerceIn(0f, 1f)
        anim?.cancel()
        if (!animate || width == 0 || t < shown) { shown = t; invalidate(); return }
        anim = ValueAnimator.ofFloat(shown, t).apply {
            duration = 500; interpolator = LinearInterpolator()
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }; start()
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val r = h / 2f
        p.shader = null; p.color = track
        c.drawRoundRect(0f, 0f, w, h, r, r, p)
        if (indeterminate) {
            clip.reset(); clip.addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW)
            c.save(); c.clipPath(clip)
            val seg = w * 0.35f; val x = (w + seg) * phase - seg
            p.shader = LinearGradient(x, 0f, x + seg, 0f, c1, c2, Shader.TileMode.CLAMP)
            c.drawRoundRect(x, 0f, x + seg, h, r, r, p)
            c.restore()
        } else if (shown > 0f) {
            val fw = Math.max(h, w * shown)
            p.shader = LinearGradient(0f, 0f, fw, 0f, c1, c2, Shader.TileMode.CLAMP)
            c.drawRoundRect(0f, 0f, fw, h, r, r, p)
        }
        p.shader = null
    }

    override fun onDetachedFromWindow() { anim?.cancel(); shim?.cancel(); super.onDetachedFromWindow() }
}

// ScrollView có chiều cao tối đa (dùng cho bảng cài đặt)
class MaxScroll(ctx: Context, private val maxH: Int) : ScrollView(ctx) {
    override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
}

// Sơ đồ nhìn từ trên xuống: loa, mic và các đường phản xạ lần 1
class PlanView(ctx: Context, private val room: () -> Room, private val cBg: Int, private val cWall: Int, private val cMu: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val amber = 0xFFFFB340.toInt()
    private val teal = 0xFF4FD1C5.toInt()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (190 * resources.displayMetrics.density).toInt())

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        c.scale(d, d)
        val r = room(); val q = r.geo()
        val W = width / d; val H = 190f
        val Lx = q.L[0].toFloat(); val Ly = q.L[1].toFloat()
        val sc = min((W - 28f) / Lx, (H - 28f) / Ly); val ox = (W - Lx * sc) / 2; val oy = (H - Ly * sc) / 2
        fun X(x: Double) = ox + x.toFloat() * sc
        fun Y(y: Double) = oy + y.toFloat() * sc
        val sx = q.s[0]; val sy = q.s[1]; val mx = q.m[0]; val my = q.m[1]
        p.style = Paint.Style.FILL; p.color = cBg
        c.drawRect(X(0.0), Y(0.0), X(0.0) + Lx * sc, Y(0.0) + Ly * sc, p)
        p.style = Paint.Style.STROKE; p.color = cWall; p.strokeWidth = 2f
        c.drawRect(X(0.0), Y(0.0), X(0.0) + Lx * sc, Y(0.0) + Ly * sc, p)
        p.strokeWidth = 1f; p.color = (amber and 0x00FFFFFF) or (0x59 shl 24)
        val Lxd = q.L[0]; val Lyd = q.L[1]
        // ảnh phản xạ qua 4 tường: [ix, iy, trục, vị trí tường]
        val imgs = listOf(doubleArrayOf(-sx, sy, 0.0, 0.0), doubleArrayOf(2 * Lxd - sx, sy, 0.0, Lxd), doubleArrayOf(sx, -sy, 1.0, 0.0), doubleArrayOf(sx, 2 * Lyd - sy, 1.0, Lyd))
        for (im in imgs) {
            val ix = im[0]; val iy = im[1]; val k = im[3]
            val hx: Double; val hy: Double
            if (im[2] == 0.0) { val t = (k - ix) / (mx - ix); hx = k; hy = iy + t * (my - iy) }
            else { val t = (k - iy) / (my - iy); hx = ix + t * (mx - ix); hy = k }
            c.drawLine(X(sx), Y(sy), X(hx), Y(hy), p); c.drawLine(X(hx), Y(hy), X(mx), Y(my), p)
        }
        p.color = teal; p.strokeWidth = 1.5f
        c.drawLine(X(sx), Y(sy), X(mx), Y(my), p)
        val an = Math.toDegrees(atan2(q.sa[1], q.sa[0])).toFloat()
        p.style = Paint.Style.FILL; p.color = (amber and 0x00FFFFFF) or (0x4D shl 24)
        c.drawArc(RectF(X(sx) - 26, Y(sy) - 26, X(sx) + 26, Y(sy) + 26), an - 40f, 80f, true, p)
        p.color = amber; c.drawCircle(X(sx), Y(sy), 6f, p)
        for (m in q.mics) {
            val px = X(m.p[0]); val py = Y(m.p[1])
            p.style = Paint.Style.STROKE; p.color = teal; p.strokeWidth = 2f
            c.drawLine(px, py, px + m.ax[0].toFloat() * 14, py + m.ax[1].toFloat() * 14, p)
            p.style = Paint.Style.FILL; c.drawCircle(px, py, 4f, p)
        }
        p.style = Paint.Style.FILL; p.color = cMu; p.textSize = 12f
        c.drawText(if (r.voice) "người nói" else "loa", X(sx) - 8, Y(sy) + 20, p)
        c.drawText("mic", X(mx) - 8, Y(my) - 9, p)
        c.drawText(String.format(Locale.US, "%.1f m", q.d), 8f, H - 6, p)
    }
}

class MainActivity : ComponentActivity() {
    private val speeds = listOf("Chuẩn", "Nhanh")
    private val encs = listOf("Tự động", "Phần cứng", "Phần mềm")
    private val rateVals = intArrayOf(0, 48000, 44100, 16000, 8000)
    private val rateNames = listOf("Gốc", "48k", "44,1k", "16k", "8k")

    private val night by lazy { (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES }
    private val cBg by lazy { if (night) 0xFF0B0D11.toInt() else 0xFFF3F4F8.toInt() }
    private val cSf by lazy { if (night) 0xFF161A21.toInt() else 0xFFFFFFFF.toInt() }
    private val cSv by lazy { if (night) 0xFF1F242D.toInt() else 0xFFE9ECF4.toInt() }
    private val cTrack by lazy { if (night) 0xFF2B313C.toInt() else 0xFFDDE1EB.toInt() }
    private val cTx by lazy { if (night) 0xFFECEFF4.toInt() else 0xFF14161A.toInt() }
    private val cMu by lazy { if (night) 0xFF8E97A6.toInt() else 0xFF6B7280.toInt() }
    private val cAc by lazy { if (night) 0xFF7B8FFF.toInt() else 0xFF4F6BFF.toInt() }
    private val cAc2 by lazy { if (night) 0xFFB79CFF.toInt() else 0xFF8B5CF6.toInt() }
    private val cOk by lazy { if (night) 0xFF4ADE80.toInt() else 0xFF16A34A.toInt() }
    private val cEr by lazy { if (night) 0xFFF87171.toInt() else 0xFFDC2626.toInt() }
    private val cWarn by lazy { if (night) 0xFFFBBF24.toInt() else 0xFFD97706.toInt() }
    private val cRip by lazy { if (night) 0x33FFFFFF else 0x1F000000 }

    private lateinit var prefs: android.content.SharedPreferences
    private var codecId = "aac"
    private var speedIdx = 0
    private var levelIdx = 1
    private var encIdx = 0
    private var capKbps = 0.0
    private var rateIdx = 0
    private var room = Room()
    private var battDlg: AlertDialog? = null
    private var report: CrashGuard.Verdict? = null
    private var delOrig = false
    private var keepTime = true
    private var outDir: Uri? = null

    private lateinit var chip: TextView
    private lateinit var chipRoom: TextView
    private lateinit var sumCard: LinearLayout
    private lateinit var sumPhase: TextView
    private lateinit var sumPct: TextView
    private lateinit var sumEtaLbl: TextView
    private lateinit var sumEta: TextView
    private lateinit var sumBar: Bar
    private lateinit var sumSize: TextView
    private lateinit var sumStats: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var emptyView: LinearLayout
    private lateinit var btnAdd: TextView
    private lateinit var btnMain: TextView
    private var hwTv: TextView? = null
    private var swTv: TextView? = null
    private var folderTv: TextView? = null
    private val cards = LinkedHashMap<Job, Card>()
    private var btnKey = ""

    private val pick = registerForActivityResult(PickAudio()) { uris ->
        uris.forEach { u ->
            try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            catch (_: Exception) { try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {} }
            SimService.jobs.add(newJob(u, nameOf(u), false))
        }
        refreshEstimates(); render()   // chỉ thêm vào hàng đợi, bấm "Bắt đầu" mới chạy
    }
    private val pickDir = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
            outDir = u; prefs.edit().putString("outDir", u.toString()).apply(); updateFolder(); updateChip()
        }
    }
    private val perm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    // ---------- Tiện ích giao diện ----------
    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()
    private fun nameOf(u: Uri): String =
        contentResolver.query(u, null, null, null, null)?.use {
            if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        } ?: "audio"

    private fun shape(fill: Int, radius: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(radius).toFloat() }
    private fun rip(fill: Int, radius: Int): Drawable =
        RippleDrawable(ColorStateList.valueOf(cRip), shape(fill, radius), shape(Color.WHITE, radius))
    private fun ripOval(fill: Int): Drawable = RippleDrawable(ColorStateList.valueOf(cRip),
        GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) },
        GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) })

    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun bar(v: Float) = Bar(this, cTrack, cAc, cAc2).apply { set(v, false) }
    private fun fmtNum(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()
    private fun codec() = Codecs.byId(codecId)

    private fun newJob(u: Uri?, name: String, demo: Boolean) = Job(u, name, demo).also {
        applySettings(it); it.thumb = makeThumb(name)
    }

    private fun applySettings(j: Job) {
        j.codec = codecId; j.level = levelIdx; j.capKbps = capKbps; j.outRate = rateVals[rateIdx]; j.cbr = speedIdx == 1
        j.enc = encIdx; j.room = room.copy(); j.outDir = outDir; j.deleteOriginal = delOrig; j.keepTime = keepTime
    }

    // Ảnh nhỏ cho thẻ: hình sóng âm tạo từ tên file
    private fun makeThumb(name: String): Bitmap {
        val s = 192; val bm = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); val c = Canvas(bm)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, s.toFloat(), s.toFloat(), cAc, cAc2, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, s.toFloat(), s.toFloat(), p); p.shader = null
        p.color = Color.WHITE; p.alpha = 225
        val rnd = java.util.Random(name.hashCode().toLong()); val n = 11
        val slot = s * 0.76f / n; val w = slot * 0.55f
        for (i in 0 until n) {
            val h = s * (0.16f + 0.56f * rnd.nextFloat()); val x = s * 0.12f + i * slot
            c.drawRoundRect(x, s / 2f - h / 2, x + w, s / 2f + h / 2, w / 2, w / 2, p)
        }
        return bm
    }

    private fun seg(labels: List<String>, sel: Int, on: (Int) -> Unit): LinearLayout {
        val box = LinearLayout(this).apply { background = shape(cSv, 14); setPadding(dp(3), dp(3), dp(3), dp(3)) }
        val views = ArrayList<TextView>()
        fun paint(s: Int) = views.forEachIndexed { i, t ->
            t.background = if (i == s) shape(cAc, 11) else null
            t.setTextColor(if (i == s) Color.WHITE else cTx)
        }
        labels.forEachIndexed { i, l ->
            val t = tv(l, 13f, cTx, true).apply {
                gravity = Gravity.CENTER; setPadding(dp(2), dp(10), dp(2), dp(10)); maxLines = 1
                setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); paint(i); on(i) }
            }
            views.add(t); box.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        paint(sel); return box
    }

    private fun switchRow(title: String, sub: String, checked: Boolean, onChange: (android.widget.CompoundButton, Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val txt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        txt.addView(tv(title, 15f, cTx, true))
        txt.addView(tv(sub, 12f, cMu), lp(top = 1))
        row.addView(txt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Switch(this).apply { isChecked = checked; setOnCheckedChangeListener { b, on -> onChange(b, on) } })
        return row
    }

    private fun section(text: String) = tv(text.uppercase(), 11f, cMu, true).apply { letterSpacing = 0.08f }

    private fun note(text: String) = tv(text, 12f, cMu).apply { setLineSpacing(0f, 1.2f) }

    private fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top); bottomMargin = dp(bottom) }

    // Dòng chọn một mục: dấu tròn + tên + mô tả (+ dòng trạng thái tuỳ chọn)
    private class ChoiceRow(val root: LinearLayout, val status: TextView?)

    private fun choiceRow(title: String, sub: String, withStatus: Boolean): ChoiceRow {
        val root = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(11), dp(14), dp(11)) }
        val dot = View(this)
        val txt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        txt.addView(tv(title, 15f, cTx, true))
        txt.addView(tv(sub, 12f, cMu), lp(top = 1))
        var st: TextView? = null
        if (withStatus) { st = tv("", 12f, cMu).apply { setLineSpacing(0f, 1.15f) }; txt.addView(st, lp(top = 3)) }
        root.addView(dot, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(12) })
        root.addView(txt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.tag = dot
        return ChoiceRow(root, st)
    }

    private fun paintChoice(r: ChoiceRow, selected: Boolean, enabled: Boolean = true) {
        r.root.background = RippleDrawable(ColorStateList.valueOf(cRip),
            shape(cSv, 14).apply { if (selected) setStroke(dp(2), cAc) }, shape(Color.WHITE, 14))
        r.root.alpha = if (enabled) 1f else 0.6f
        (r.root.tag as View).background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (selected) { setColor(cAc); setStroke(dp(4), cSv) } else { setColor(Color.TRANSPARENT); setStroke(dp(2), cMu) }
        }
    }

    // ---------- Màn hình chính ----------
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        prefs = getSharedPreferences("settings", MODE_PRIVATE)
        CrashGuard.install(applicationContext)
        if (!SimService.active)
            cacheDir.listFiles()?.filter { it.name.startsWith("out_") }?.forEach { it.delete() }
        codecId = prefs.getString("codec", "aac") ?: "aac"
        if (Codecs.all.none { it.id == codecId }) codecId = "aac"
        speedIdx = prefs.getInt("speed", 0); levelIdx = prefs.getInt("level", 1)
        encIdx = prefs.getInt("enc", 0); capKbps = prefs.getFloat("cap", 0f).toDouble(); rateIdx = prefs.getInt("rate", 0).coerceIn(0, rateVals.size - 1)
        delOrig = prefs.getBoolean("del", false); keepTime = prefs.getBoolean("keep", true)
        outDir = prefs.getString("outDir", null)?.let { Uri.parse(it) }
        room = loadRoom()
        // Lần trước app chết giữa lúc mã hoá? Nếu do codec crash thì đánh dấu codec đó và tự đổi sang codec khác
        if (!SimService.active) report = CrashGuard.check(this)?.also {
            if (it.kind == 1 && Codecs.all.any { c -> c.id == it.mime && c.mime != null }) {
                CrashGuard.setBad(this, it.mime, true)
                if (codecId == it.mime) { codecId = if (it.mime == "aac") "wav" else "aac"; prefs.edit().putString("codec", codecId).apply() }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) perm.launch(Manifest.permission.POST_NOTIFICATIONS)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = FrameLayout(this).apply { setBackgroundColor(cBg) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars())
            col.setPadding(0, b.top, 0, b.bottom); ins
        }

        // Thanh tiêu đề
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" }
        val appBar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(10), dp(12), dp(6)) }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(tv("Mic Thu Loa", 26f, cTx, true))
        titles.addView(tv("Nghe lại như mic trong phòng đang ghi · v$ver", 12f, cMu))
        appBar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        appBar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_room); setColorFilter(cTx); setPadding(dp(12), dp(12), dp(12), dp(12))
            background = ripOval(cSv); contentDescription = "Phòng"
            setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); openRoom() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
        appBar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_tune); setColorFilter(cTx); setPadding(dp(12), dp(12), dp(12), dp(12))
            background = ripOval(cSv); contentDescription = "Cài đặt"
            setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); openSettings() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        col.addView(appBar)

        // Dải tóm tắt cài đặt (bấm để mở bảng cài đặt) và dải tóm tắt phòng
        chip = tv("", 13f, cTx, true).apply {
            background = rip(cSv, 18); setPadding(dp(16), dp(11), dp(16), dp(11)); maxLines = 2
            setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); openSettings() }
        }
        col.addView(chip, lp(top = 6).apply { marginStart = dp(16); marginEnd = dp(16) })
        chipRoom = tv("", 13f, cTx, true).apply {
            background = rip(cSv, 18); setPadding(dp(16), dp(11), dp(16), dp(11)); maxLines = 2
            setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); openRoom() }
        }
        col.addView(chipRoom, lp(top = 8).apply { marginStart = dp(16); marginEnd = dp(16) })

        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)) }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(content) }
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Thẻ tiến trình đang chạy
        sumCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = shape(cSf, 26); setPadding(dp(20), dp(18), dp(20), dp(18))
            elevation = dp(2).toFloat(); visibility = View.GONE
        }
        sumPhase = tv("", 11f, cAc, true).apply { letterSpacing = 0.1f }
        val head = LinearLayout(this).apply { gravity = Gravity.BOTTOM }
        sumPct = tv("0%", 44f, cTx, true)
        val etaCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        sumEtaLbl = tv("", 11f, cMu, true).apply { gravity = Gravity.END; letterSpacing = 0.08f }
        sumEta = tv("", 16f, cTx, true).apply { gravity = Gravity.END }
        etaCol.addView(sumEtaLbl); etaCol.addView(sumEta)
        head.addView(sumPct, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        head.addView(etaCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12); bottomMargin = dp(6) })
        sumBar = Bar(this, cTrack, cAc, cAc2)
        sumSize = tv("", 14f, cTx, true)
        sumStats = tv("", 12.5f, cMu).apply { setLineSpacing(0f, 1.25f) }
        sumCard.addView(sumPhase); sumCard.addView(head, lp(top = 2))
        sumCard.addView(sumBar, lp(h = dp(12), top = 8))
        sumCard.addView(sumSize, lp(top = 14)); sumCard.addView(sumStats, lp(top = 6))
        content.addView(sumCard, lp(bottom = 0))

        // Hàng đợi
        val qh = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        qh.addView(tv("Hàng đợi", 17f, cTx, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        qh.addView(tv("Xoá mục đã xong", 13f, cAc, true).apply {
            background = rip(Color.TRANSPARENT, 12); setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener { SimService.jobs.removeAll { it.state == St.DONE || it.state == St.ERR }; render() }
        })
        content.addView(qh, lp(top = 14))
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutTransition = LayoutTransition().apply { setDuration(180) } }
        content.addView(listBox, lp(top = 4))
        emptyView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, dp(48), 0, dp(48)) }
        emptyView.addView(tv("Chưa có âm thanh nào", 16f, cTx, true).apply { gravity = Gravity.CENTER })
        emptyView.addView(tv("Bấm “Thêm âm thanh”, chỉnh phòng rồi bấm “Bắt đầu”", 13f, cMu).apply { gravity = Gravity.CENTER }, lp(top = 4))
        emptyView.addView(tv("Hoặc dùng âm thử", 13f, cAc, true).apply {
            gravity = Gravity.CENTER; background = rip(Color.TRANSPARENT, 12); setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { SimService.jobs.add(newJob(null, "am-thu", true)); refreshEstimates(); render() }
        }, lp(top = 8))
        content.addView(emptyView)

        // Hàng nút dưới cùng
        val bottom = LinearLayout(this).apply { setPadding(dp(16), dp(8), dp(16), dp(14)) }
        btnAdd = tv("+  Thêm âm thanh", 15f, cAc, true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(17), 0, dp(17)); elevation = dp(2).toFloat()
            setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); pick.launch(arrayOf("audio/*", "video/*")) }
        }
        btnMain = tv("", 15f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(17), 0, dp(17)); visibility = View.GONE; elevation = dp(3).toFloat()
            setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); onMainClick() }
        }
        bottom.addView(btnAdd, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(btnMain, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f).apply { marginStart = dp(10) })
        col.addView(bottom)

        setContentView(root)
        try {
            WindowCompat.getInsetsController(window, root).apply {
                isAppearanceLightStatusBars = !night; isAppearanceLightNavigationBars = !night
            }
        } catch (_: Exception) {}
        updateChip(); refreshEstimates()
    }

    private fun updateChip() {
        val cap = (if (capKbps > 0) "≤ ${fmtNum(capKbps)} kbps · " else "") + (if (rateVals[rateIdx] > 0) "${rateNames[rateIdx]} Hz · " else "")
        chip.text = "${codec().label} · ${Levels.names[levelIdx]} · $cap${speeds[speedIdx]} · ${encs[encIdx]}\n" +
            (outDir?.let { folderName(it) } ?: "Music/MicSim")
        chipRoom.text = room.summary()
    }

    private fun folderName(d: Uri): String {
        val id = try { android.provider.DocumentsContract.getTreeDocumentId(d) } catch (_: Exception) { d.lastPathSegment ?: "" }
        return id.substringAfter(':', id).ifEmpty { "Bộ nhớ trong" }
    }

    private fun updateFolder() { folderTv?.text = outDir?.let { folderName(it) } ?: "Music/MicSim (mặc định)" }

    private fun updateEnc() {
        val c = codec()
        if (c.mime == null) {
            hwTv?.text = "WAV dùng bộ ghi tích hợp, không cần bộ mã hoá"; hwTv?.setTextColor(cOk); swTv?.text = ""
            return
        }
        val info = Enc.list(c.mime)
        fun line(t: TextView?, label: String, names: List<String>) {
            if (t == null) return
            if (names.isEmpty()) { t.text = "$label: ✗ không hỗ trợ ${c.label}"; t.setTextColor(cEr) }
            else { t.text = "$label: ✓ ${names.first()}" + (if (names.size > 1) " (+${names.size - 1})" else ""); t.setTextColor(cOk) }
        }
        line(hwTv, "Phần cứng", info.hw); line(swTv, "Phần mềm", info.sw)
    }

    // Tính lại thời lượng + dung lượng ước tính cho các file đang chờ
    private fun refreshEstimates() {
        val c = codec(); val lv = levelIdx; val cap = capKbps; val rate = rateVals[rateIdx]; val rm = room.copy()
        val waiting = SimService.jobs.filter { it.state == St.WAIT }
        if (waiting.isEmpty()) return
        Thread {
            waiting.forEach { j ->
                if (j.state != St.WAIT) return@forEach
                if (j.durSec <= 0) {
                    if (j.demo) { j.durSec = 7.0; j.srcFs = 44100 }
                    else Planner.probe(this, j.uri!!)?.let { j.durSec = it.durSec; j.srcFs = it.fs; j.srcBytes = it.bytes }
                }
                if (j.durSec > 0) j.estBytes = Planner.estimate(c, lv, cap, j.durSec, if (j.srcFs > 0) j.srcFs else 44100, rm, rate)
                runOnUiThread { render() }
            }
        }.start()
    }

    // ---------- Bảng cuộn từ dưới lên ----------
    private fun showSheet(title: String, onDismiss: () -> Unit, build: (LinearLayout, ScrollView) -> Unit): Dialog {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val r = dp(28).toFloat()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), dp(16))
            background = GradientDrawable().apply { setColor(cSf); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        }
        sheet.addView(View(this).apply { background = shape(cTrack, 3) }, LinearLayout.LayoutParams(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        sheet.addView(tv(title, 20f, cTx, true), lp(top = 14))
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(8)) }
        val sc = MaxScroll(this, (resources.displayMetrics.heightPixels * 0.70).toInt()).apply { isVerticalScrollBarEnabled = false; addView(body) }
        sheet.addView(sc, lp(top = 4))
        build(body, sc)
        sheet.addView(tv("Xong", 15f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; background = rip(cAc, 28); setPadding(0, dp(16), 0, dp(16))
            setOnClickListener { d.dismiss() }
        }, lp(top = 8))
        d.setContentView(sheet)
        d.setOnDismissListener { onDismiss() }
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        d.show()
        return d
    }

    // ---------- Bảng cài đặt chuyển đổi ----------
    private fun openSettings() {
        showSheet("Cài đặt chuyển đổi", { hwTv = null; swTv = null; folderTv = null; updateChip(); refreshEstimates() }) { body, _ ->
            // Codec đầu ra kèm trạng thái hỗ trợ của từng codec
            body.addView(section("Codec đầu ra"), lp(top = 14))
            val rows = LinkedHashMap<String, ChoiceRow>()
            fun paintCodecs() = Codecs.all.forEach { c ->
                val r = rows[c.id]!!; val st = Enc.status(this, c, encIdx)
                paintChoice(r, c.id == codecId, st.ok)
                r.status?.text = st.text
                r.status?.setTextColor(if (!st.ok) cEr else if (st.warn) cWarn else cOk)
            }
            Codecs.all.forEach { c ->
                val r = choiceRow(c.label, c.sub, true)
                r.root.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val st = Enc.status(this, c, encIdx)
                    if (!st.ok) { Toast.makeText(this, st.text.removePrefix("✗ "), Toast.LENGTH_LONG).show(); return@setOnClickListener }
                    codecId = c.id; prefs.edit().putString("codec", c.id).apply(); paintCodecs(); updateEnc()
                }
                rows[c.id] = r; body.addView(r.root, lp(top = 8))
            }
            paintCodecs()

            body.addView(section("Mức nén"), lp(top = 18))
            body.addView(seg(Levels.names, levelIdx) { levelIdx = it; prefs.edit().putInt("level", it).apply() }, lp(top = 8))
            body.addView(note("Càng nhỏ gọn file càng nhẹ, đổi lại mất chi tiết. Với WAV: “Giữ chất lượng” ghi 24-bit, hai mức còn lại 16-bit. FLAC luôn không mất dữ liệu."), lp(top = 6))

            body.addView(section("Giới hạn bitrate tối đa"), lp(top = 18))
            val capEt = EditText(this).apply {
                setText(if (capKbps > 0) fmtNum(capKbps) else ""); hint = "Không giới hạn"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setTextColor(cTx); setHintTextColor(cMu); textSize = 15f; background = shape(cSv, 14)
                setPadding(dp(16), dp(12), dp(16), dp(12)); maxLines = 1
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        capKbps = s.toString().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 } ?: 0.0
                        prefs.edit().putFloat("cap", capKbps.toFloat()).apply()
                    }
                })
            }
            val capRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            capRow.addView(capEt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            capRow.addView(tv("kbps", 14f, cMu, true).apply { setPadding(dp(12), 0, 0, 0) })
            body.addView(capRow, lp(top = 8))
            val quick = LinearLayout(this)
            listOf("32", "64", "128", "192", "Không").forEach { q ->
                quick.addView(tv(q, 13f, cTx, true).apply {
                    gravity = Gravity.CENTER; background = rip(cSv, 12); setPadding(0, dp(9), 0, dp(9))
                    setOnClickListener { capEt.setText(if (q == "Không") "" else q); capEt.setSelection(capEt.text.length) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            }
            body.addView(quick, lp(top = 8))
            val autoNote = tv("", 12f, cAc).apply { setLineSpacing(0f, 1.2f) }
            body.addView(tv("⚡  Tự chọn kbps", 14f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER; background = rip(cAc, 14); setPadding(0, dp(12), 0, dp(12))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val rec = Planner.recommendKbps(codec(), levelIdx)
                    if (rec > 0) {
                        capEt.setText(fmtNum(rec)); capEt.setSelection(capEt.text.length)
                        autoNote.text = "Đề xuất ${fmtNum(rec)} kbps cho ${codec().label} · ${Levels.names[levelIdx]}"
                    } else autoNote.text = "${codec().label} không dùng bitrate cố định nên không cần giới hạn."
                }
            }, lp(top = 10))
            body.addView(autoNote, lp(top = 6))
            body.addView(note("Để trống = dùng bitrate mặc định của mức nén. Mức này chỉ là trần, encoder vẫn có thể chỉnh lại cho nằm trong khoảng nó nhận."), lp(top = 6))

            body.addView(section("Tần số lấy mẫu đầu ra"), lp(top = 18))
            body.addView(seg(rateNames, rateIdx) { rateIdx = it; prefs.edit().putInt("rate", it).apply() }, lp(top = 8))
            body.addView(note("Gốc = giữ theo file nguồn (hoặc theo máy thu nếu bật analog hole). AMR chỉ nhận 8/16 kHz, Opus 8–48 kHz: app tự chọn mức gần nhất mà encoder nhận."), lp(top = 6))

            body.addView(section("Chế độ"), lp(top = 18))
            body.addView(seg(speeds, speedIdx) { speedIdx = it; prefs.edit().putInt("speed", it).apply() }, lp(top = 8))
            body.addView(note("Chuẩn: bitrate thay đổi theo nội dung (VBR), ưu tiên chất lượng · Nhanh: bitrate cố định (CBR), dung lượng dễ đoán hơn."), lp(top = 6))

            body.addView(section("Bộ mã hoá"), lp(top = 18))
            body.addView(seg(encs, encIdx) { encIdx = it; prefs.edit().putInt("enc", it).apply(); paintCodecs(); updateEnc() }, lp(top = 8))
            hwTv = tv("", 12.5f, cMu); swTv = tv("", 12.5f, cMu)
            body.addView(hwTv, lp(top = 8)); body.addView(swTv, lp(top = 2))

            // Giải mã: máy đọc được những định dạng nguồn nào
            body.addView(section("Giải mã file nguồn"), lp(top = 18))
            Enc.decoderList.forEach { (label, mime) ->
                val names = Enc.decoders(mime)
                body.addView(tv(if (names.isEmpty()) "$label: ✗ máy không giải mã được" else "$label: ✓ ${names.first()}" + (if (names.size > 1) " (+${names.size - 1})" else ""),
                    12.5f, if (names.isEmpty()) cEr else cOk), lp(top = 3))
            }
            body.addView(note("Cũng đọc được tiếng của file video (MP4, MKV…) nếu máy giải mã được đường tiếng."), lp(top = 6))

            body.addView(section("Thư mục lưu"), lp(top = 18))
            val fRow = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; background = rip(cSv, 14); setPadding(dp(16), dp(13), dp(16), dp(13))
                setOnClickListener { pickDir.launch(null) }
            }
            folderTv = tv("", 14f, cTx).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
            fRow.addView(folderTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            fRow.addView(tv("Đổi", 13f, cAc, true).apply { setPadding(dp(10), 0, 0, 0) })
            body.addView(fRow, lp(top = 8))
            body.addView(tv("Dùng mặc định (Music/MicSim)", 12.5f, cAc, true).apply {
                setPadding(0, dp(10), 0, dp(4))
                setOnClickListener { outDir = null; prefs.edit().remove("outDir").apply(); updateFolder(); updateChip() }
            })

            body.addView(switchRow("Tự xoá file gốc", "Chỉ xoá sau khi kiểm tra file mới đủ thời lượng", delOrig) { b, on ->
                if (on) {
                    AlertDialog.Builder(this).setTitle("Bật tự xoá file gốc?")
                        .setMessage("File gốc sẽ bị xoá vĩnh viễn sau khi mô phỏng xong. Áp dụng khi bấm Bắt đầu.")
                        .setPositiveButton("Bật") { _, _ -> delOrig = true; prefs.edit().putBoolean("del", true).apply() }
                        .setNegativeButton("Huỷ") { _, _ -> b.isChecked = false }
                        .setOnCancelListener { b.isChecked = false }.show()
                } else { delOrig = false; prefs.edit().putBoolean("del", false).apply() }
            }, lp(top = 16))
            body.addView(switchRow("Giữ mốc thời gian gốc", "Ngày sửa của file mới trùng file gốc", keepTime) { _, on ->
                keepTime = on; prefs.edit().putBoolean("keep", on).apply()
            }, lp(top = 14))

            updateEnc(); updateFolder()
        }
    }

    // ---------- Bảng mô phỏng phòng ----------
    private var roomBody: LinearLayout? = null
    private var roomScroll: ScrollView? = null
    private var roomPlan: PlanView? = null
    private val openGroups = hashSetOf("room", "pos")

    private fun loadRoom(): Room {
        val r = Room()
        RoomDefs.groups.flatMap { it.specs }.forEach { s ->
            if (prefs.contains("r_${s.id}")) r[s.id] = prefs.getFloat("r_${s.id}", s.def.toFloat()).toDouble()
        }
        r.spk = prefs.getString("r_spk", "bt") ?: "bt"; r.mic = prefs.getString("r_mic", "card") ?: "card"
        if (r.spk !in RoomDefs.spkIds) r.spk = "bt"
        if (r.mic !in RoomDefs.micIds) r.mic = "card"
        r.ah = prefs.getBoolean("r_ah", false); r.ahFs = prefs.getInt("r_ahfs", 0); r.norm = prefs.getBoolean("r_norm", true)
        r.clampAh()
        return r
    }

    private fun saveRoom() {
        prefs.edit().apply {
            RoomDefs.groups.flatMap { it.specs }.forEach { putFloat("r_${it.id}", room[it.id].toFloat()) }
            putString("r_spk", room.spk); putString("r_mic", room.mic); putBoolean("r_ah", room.ah); putInt("r_ahfs", room.ahFs); putBoolean("r_norm", room.norm)
        }.apply()
    }

    private fun fmtSpec(s: Spec, v: Double): String {
        val t = if (s.step >= 1.0) Math.round(v).toString() else if (s.step >= 0.1) String.format(Locale.US, "%.1f", v) else String.format(Locale.US, "%.2f", v)
        return t + s.unit
    }

    private fun openRoom() {
        showSheet("Mô phỏng phòng", { roomBody = null; roomScroll = null; roomPlan = null; saveRoom(); updateChip(); refreshEstimates() }) { body, sc ->
            roomScroll = sc
            roomPlan = PlanView(this, { room }, if (night) 0xFF121A23.toInt() else 0xFFE6EAF2.toInt(), 0xFF4A5F75.toInt(), cMu)
            body.addView(roomPlan, lp(top = 8))
            body.addView(note("Nhìn từ trên xuống. Vàng: loa và các đường phản xạ lần 1. Xanh: cặp mic."), lp(top = 4))
            roomBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            body.addView(roomBody, lp())
            rebuildRoom()
        }
    }

    private fun rebuildRoom() {
        val b = roomBody ?: return
        val y = roomScroll?.scrollY ?: 0
        b.removeAllViews()
        buildRoom(b)
        roomPlan?.invalidate()
        roomScroll?.post { roomScroll?.scrollTo(0, y) }
    }

    private fun group(parent: LinearLayout, key: String, title: String): LinearLayout {
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = rip(cSv, 14); setPadding(dp(16), dp(13), dp(16), dp(13)) }
        val arrow = tv(if (key in openGroups) "▾" else "▸", 15f, cMu, true)
        head.addView(tv(title, 15f, cTx, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(arrow)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(2), dp(4), dp(4)); visibility = if (key in openGroups) View.VISIBLE else View.GONE }
        head.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (key in openGroups) { openGroups.remove(key); box.visibility = View.GONE; arrow.text = "▸" }
            else { openGroups.add(key); box.visibility = View.VISIBLE; arrow.text = "▾" }
        }
        parent.addView(head, lp(top = 12)); parent.addView(box, lp())
        return box
    }

    private fun addSlider(parent: LinearLayout, s: Spec, label: String = s.label) {
        val mx = if (s.id == "rt") room.rtMax() else s.max
        val steps = Math.round((mx - s.min) / s.step).toInt()
        val cur = room[s.id].coerceIn(s.min, mx)
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val vt = tv(fmtSpec(s, cur), 13f, cAc, true)
        head.addView(tv(label, 14f, cTx), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(vt)
        val sb = SeekBar(this).apply {
            max = steps; progress = Math.round((cur - s.min) / s.step).toInt().coerceIn(0, steps)
            progressTintList = ColorStateList.valueOf(cAc); thumbTintList = ColorStateList.valueOf(cAc)
            progressBackgroundTintList = ColorStateList.valueOf(cTrack)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, p: Int, user: Boolean) {
                    val v = Math.round((s.min + p * s.step) * 1000.0) / 1000.0
                    room[s.id] = v; vt.text = fmtSpec(s, v); roomPlan?.invalidate()
                }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) { saveRoom() }
            })
        }
        parent.addView(head, lp(top = 12)); parent.addView(sb, lp())
    }

    private fun chips(parent: LinearLayout, labels: List<String>, on: (Int) -> Unit) {
        val row = LinearLayout(this)
        labels.forEachIndexed { i, l ->
            row.addView(tv(l, 13f, cTx, true).apply {
                gravity = Gravity.CENTER; background = rip(cSv, 18); setPadding(dp(16), dp(10), dp(16), dp(10)); maxLines = 1
                setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); on(i) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        parent.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, lp(top = 8))
    }

    private fun choiceList(parent: LinearLayout, ids: List<String>, names: List<String>, subs: List<String>, sel: String, on: (String) -> Unit) {
        ids.forEachIndexed { i, id ->
            val r = choiceRow(names[i], subs[i], false)
            paintChoice(r, id == sel)
            r.root.setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); on(id) }
            parent.addView(r.root, lp(top = 8))
        }
    }

    private fun buildRoom(b: LinearLayout) {
        b.addView(section("Mẫu có sẵn"), lp(top = 14))
        chips(b, RoomDefs.presets.map { it.name }) { room.applyPreset(RoomDefs.presets[it]); saveRoom(); rebuildRoom() }

        fun spec(id: String) = RoomDefs.spec(id)

        group(b, "room", "Căn phòng").also { g -> listOf("rw", "rd", "rh", "rt").forEach { addSlider(g, spec(it)) } }
        group(b, "pos", "Vị trí loa và mic").also { g ->
            listOf("dist", "ang", "mh").forEach { addSlider(g, spec(it)) }
            addSlider(g, spec("sy"), if (room.voice) "Người quay mặt lệch khỏi mic" else "Loa quay lệch khỏi mic")
            addSlider(g, spec("my"))
        }
        group(b, "spk", "Loa").also { g ->
            choiceList(g, RoomDefs.spkIds, RoomDefs.spkNames, RoomDefs.spkSubs, room.spk) { room.spk = it; saveRoom(); rebuildRoom() }
            if (!room.voice) addSlider(g, spec("vol"))
        }
        if (room.voice) group(b, "voice", "Giọng tùy chỉnh").also { g ->
            chips(g, RoomDefs.voicePresets.map { it.first }) { i -> RoomDefs.voicePresets[i].second.forEach { (k, v) -> room[k] = v }; saveRoom(); rebuildRoom() }
            listOf("vh", "vw", "vb").forEach { addSlider(g, spec(it)) }
            g.addView(note("Người nói thay cho loa: không có méo, rè hay nóng của loa. Quay mặt đi thì giọng tối lại."), lp(top = 8))
        }
        group(b, "mic", "Micro").also { g ->
            choiceList(g, RoomDefs.micIds, RoomDefs.micNames, RoomDefs.micSubs, room.mic) { room.mic = it; saveRoom(); rebuildRoom() }
            listOf("sp", "noi", "iM").forEach { addSlider(g, spec(it)) }
        }
        group(b, "imp", "Độ không hoàn hảo (thực tế)").also { g ->
            listOf("iS", "iR", "iN").forEach { addSlider(g, spec(it)) }
            g.addView(note("Loa rè, méo lệch, tụt tiếng khi nóng; hai mic không giống hệt nhau; tường hút âm không đều, bass dội chỗ này hụt chỗ kia; tiếng ù điện 50 Hz và tiếng động bất chợt. Kéo về 0% để nghe bản lý tưởng. “Micro không thu hết”: mic lệch trục mất cao tần, tiền khuếch đại nén và bão hoà khi có tiếng lớn, lượng tử hoá nuốt đuôi vang nhỏ."), lp(top = 10))
        }
        group(b, "ah", "Chế độ analog hole").also { g ->
            g.addView(switchRow("Bật analog hole", "Phòng khô (RT60 tối đa 0,35 s), mic đặt gần loa, máy thu có đồng hồ lấy mẫu riêng", room.ah) { _, on ->
                room.enableAh(on); saveRoom(); rebuildRoom()
            }, lp(top = 10))
            if (room.ah) {
                addSlider(g, spec("ahPpm")); addSlider(g, spec("ahDr"))
                g.addView(tv("Tần số lấy mẫu của máy thu", 14f, cTx), lp(top = 12))
                g.addView(seg(RoomDefs.ahFsNames, RoomDefs.ahFsList.indexOf(room.ahFs).coerceAtLeast(0)) { room.ahFs = RoomDefs.ahFsList[it]; saveRoom() }, lp(top = 6))
                g.addView(note("100 ppm tương đương lệch khoảng 6 ms sau mỗi phút. Hai đồng hồ không bao giờ khớp hẳn nên bản thu luôn bị kéo giãn nhẹ so với âm gốc."), lp(top = 8))
            }
        }
        b.addView(switchRow("Chuẩn hoá âm lượng", "Đưa đỉnh bản thu lên mức vừa phải", room.norm) { _, on -> room.norm = on; saveRoom() }, lp(top = 16))
    }

    // ---------- Bắt đầu / Dừng ----------
    private fun onMainClick() {
        if (SimService.active) {
            AlertDialog.Builder(this).setTitle("Dừng mô phỏng?")
                .setMessage("File đang chạy sẽ bị huỷ và quay về hàng đợi. File đã xong được giữ nguyên.")
                .setPositiveButton("Dừng") { _, _ ->
                    startService(Intent(this, SimService::class.java).setAction(SimService.ACT_STOP))
                }
                .setNegativeButton("Tiếp tục", null).show()
        } else {
            SimService.jobs.filter { it.state == St.WAIT }.forEach { applySettings(it) }   // áp cài đặt hiện tại cho các file đang chờ
            SimService.active = true
            ContextCompat.startForegroundService(this, Intent(this, SimService::class.java))
            render()
        }
    }

    override fun onResume() { super.onResume(); SimService.onChange = { runOnUiThread { render() } }; render(); checkBattery() }

    // ---------- Bắt buộc tắt tối ưu pin để app không bị hệ thống kill khi đang chạy ----------
    private fun ignoringBattery(): Boolean =
        try { (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName) } catch (_: Exception) { true }

    private fun checkBattery() {
        if (ignoringBattery()) { battDlg?.dismiss(); battDlg = null; showReport(); return }
        if (battDlg?.isShowing == true) return
        val d = AlertDialog.Builder(this).setTitle("Cho phép app chạy nền")
            .setMessage("Mô phỏng file dài mất nhiều phút. Nếu bật tối ưu pin, hệ thống có thể tắt app giữa chừng.\n\n" +
                "Bấm “Mở cài đặt” rồi chọn “Cho phép” (hoặc Pin → Không hạn chế / Không tối ưu hoá). Cần làm bước này để dùng app.")
            .setCancelable(false)
            .setPositiveButton("Mở cài đặt", null)
            .setNegativeButton("Thoát") { _, _ -> finishAffinity() }
            .create()
        d.setOnShowListener { d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { requestBattery() } }
        battDlg = d; d.show()
    }

    private fun requestBattery() {
        val pkg = Uri.parse("package:$packageName")
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)); return } catch (_: Exception) {}
        try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); return } catch (_: Exception) {}
        try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)) } catch (_: Exception) {}
    }

    // ---------- Báo cáo khi lần trước app chết giữa lúc mã hoá ----------
    private fun showReport() {
        val r = report ?: return
        report = null
        val cn = Codecs.all.firstOrNull { it.id == r.mime }?.label ?: "âm thanh"
        val msg = when (r.kind) {
            1 -> "Lần trước app dừng đột ngột (crash) khi đang mã hoá $cn.\n\nMình đã đánh dấu codec này là không ổn định trên máy bạn" +
                (if (codecId != r.mime) " và chuyển sang ${codec().label}" else "") + ". Có thể thử lại bằng bộ mã hoá “Phần mềm” trong Cài đặt."
            2 -> "Lần trước app bị hệ thống tắt khi đang mã hoá $cn (thiếu RAM hoặc bị giới hạn nền), không phải lỗi codec.\n\nHãy giữ nguyên quyền chạy nền và khoá app trong màn hình đa nhiệm."
            else -> "Lần trước app dừng giữa lúc mã hoá $cn, chưa rõ nguyên nhân."
        } + (if (r.detail.isNotEmpty()) "\n\nChi tiết: ${r.detail}" else "")
        AlertDialog.Builder(this).setTitle("App đã dừng bất thường").setMessage(msg).setPositiveButton("Đã hiểu", null).show()
        updateChip()
    }

    override fun onPause() { super.onPause(); SimService.onChange = null }

    private fun openOut(u: Uri, mime: String) {
        try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(u, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Nghe bằng"))
        } catch (_: Exception) { Toast.makeText(this, "Không có app nào mở được file này", Toast.LENGTH_SHORT).show() }
    }

    // ---------- Thẻ file trong hàng đợi (cập nhật tại chỗ, không dựng lại) ----------
    private inner class Card(val j: Job) {
        val img = ImageView(this@MainActivity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(cSv); clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(14).toFloat()) }
            }
        }
        val title = tv(j.name, 14.5f, cTx, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val sub = tv("", 12.5f, cMu).apply { setLineSpacing(0f, 1.2f) }
        val pb = bar(0f)
        val x = tv("✕", 16f, cMu).apply {
            gravity = Gravity.CENTER; background = ripOval(Color.TRANSPARENT)
            setOnClickListener { SimService.jobs.remove(j); render() }
        }
        val root = LinearLayout(this@MainActivity).apply {
            gravity = Gravity.CENTER_VERTICAL; background = shape(cSf, 22); setPadding(dp(12), dp(12), dp(10), dp(12))
            elevation = if (night) 0f else dp(1).toFloat()
            setOnClickListener { if (j.state == St.DONE) j.outUri?.let { openOut(it, j.outMime) } }
        }
        init {
            val txt = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            txt.addView(title); txt.addView(sub, lp(top = 2)); txt.addView(pb, lp(h = dp(5), top = 8))
            root.addView(img, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(12) })
            root.addView(txt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            root.addView(x, LinearLayout.LayoutParams(dp(40), dp(40)))
        }

        fun bind(running: Boolean) {
            val t = j.thumb
            if (img.tag !== t) { img.setImageBitmap(t); img.tag = t }
            val saving = j.state == St.SAVE
            val pct = if (saving) j.savePct else j.progress
            when (j.state) {
                St.WAIT -> {
                    val est = if (j.durSec > 0 && j.estBytes > 0) "${fmtDur(j.durSec)} → ≈ ${humanSize(j.estBytes)} (${codec().label})"
                              else if (j.durSec > 0) fmtDur(j.durSec) else ""
                    sub.text = (if (running) "Trong hàng đợi" else "Sẵn sàng") + (if (est.isNotEmpty()) "\n$est" else "")
                    sub.setTextColor(cMu)
                }
                St.RUN -> {
                    val e = j.eta.text()
                    sub.text = "${j.phase.lowercase().replaceFirstChar { it.uppercase() }} · $pct%" + (if (j.progress < 98 && j.eta.disp >= 0) " · còn ${e.t}" else "")
                    sub.setTextColor(cAc)
                }
                St.SAVE -> {
                    sub.text = "Đang lưu · $pct%" + (if (j.saveSpeed > 0) " · %.0f MB/s".format(j.saveSpeed) else "") +
                        (if (j.saveEta >= 0) " · còn ${fmtDur(j.saveEta)}" else "")
                    sub.setTextColor(cAc)
                }
                St.DONE -> {
                    sub.text = "✓ ${humanSize(j.outBytes)} · bấm để nghe" + (if (j.msg.isNotEmpty()) "\n${j.msg}" else "")
                    sub.setTextColor(cOk)
                }
                St.ERR -> { sub.text = j.msg; sub.setTextColor(cEr) }
            }
            val busy = j.state == St.RUN || saving
            pb.visibility = if (busy) View.VISIBLE else View.GONE
            if (busy) pb.set(pct / 100f, false)
            x.visibility = if (busy) View.GONE else View.VISIBLE
        }
    }

    private fun render() {
        val jobs = SimService.jobs.toList()
        val running = SimService.active
        val waiting = jobs.count { it.state == St.WAIT }

        // Nút chính
        fun pill(t: TextView, fill: Int, text: String, fg: Int) { t.background = rip(fill, 28); t.text = text; t.setTextColor(fg) }
        val key = if (running) "run" else if (waiting > 0) "wait$waiting" else "idle"
        if (key != btnKey) {
            btnKey = key
            if (running) {
                btnMain.visibility = View.VISIBLE; pill(btnMain, cEr, "■  Dừng", Color.WHITE)
                pill(btnAdd, cSf, "+  Thêm âm thanh", cAc)
            } else if (waiting > 0) {
                btnMain.visibility = View.VISIBLE; pill(btnMain, cAc, "▶  Bắt đầu ($waiting)", Color.WHITE)
                pill(btnAdd, cSf, "+  Thêm âm thanh", cAc)
            } else {
                btnMain.visibility = View.GONE; pill(btnAdd, cAc, "+  Thêm âm thanh", Color.WHITE)
            }
        }

        // Thẻ tiến trình
        val cur = jobs.firstOrNull { it.state == St.RUN || it.state == St.SAVE }
        if (cur == null) { sumCard.visibility = View.GONE; sumBar.indeterminate = false } else {
            sumCard.visibility = View.VISIBLE
            val saving = cur.state == St.SAVE
            val pct = if (saving) cur.savePct else cur.progress
            sumPhase.text = cur.phase
            sumPct.text = "$pct%"
            sumBar.indeterminate = cur.state == St.RUN && cur.progress == 0
            sumBar.set(pct / 100f)
            val e = cur.eta.text()
            val plain = !saving && (cur.progress >= 98 || cur.eta.disp < 0)
            sumEtaLbl.text = if (plain) "" else "CÒN LẠI"
            sumEta.text = if (saving) (if (cur.saveEta >= 0) fmtDur(cur.saveEta) else "…") else e.t

            val est = cur.szp.est()
            if (est == null || saving) {
                sumSize.visibility = View.GONE
            } else {
                sumSize.visibility = View.VISIBLE
                sumSize.text = "Dung lượng dự đoán ≈ ${humanSize(est[1])}  (${humanSize(est[0])} – ${humanSize(est[2])})"
            }

            val el = (SystemClock.elapsedRealtime() - cur.t0) / 1000.0
            val parts = ArrayList<String>()
            parts.add("Đã chạy ${fmtDur(el)}")
            if (!saving && e.atMs > 0) { parts.add("xong lúc ${clockText(e.atMs)}"); if (e.conf != "–") parts.add("tin cậy ${e.conf.lowercase()}") }
            if (saving) parts.add("%.0f MB/s".format(cur.saveSpeed))
            else if (cur.detail.isNotEmpty()) parts.add(cur.detail)
            if (!saving && cur.szp.now > 0) parts.add("đã ghi ${humanSize(cur.szp.now)}")
            sumStats.text = "File ${jobs.indexOf(cur) + 1}/${jobs.size} · ${cur.name}\n" + parts.joinToString(" · ") +
                (if (waiting > 0) "\n$waiting file đang chờ" else "")
        }

        // Danh sách thẻ
        cards.keys.filter { it !in jobs }.forEach { k -> cards.remove(k)?.let { listBox.removeView(it.root) } }
        jobs.forEachIndexed { i, j ->
            val c = cards.getOrPut(j) {
                Card(j).also { listBox.addView(it.root, Math.min(i, listBox.childCount), lp(top = 8)) }
            }
            c.bind(running)
        }
        emptyView.visibility = if (jobs.isEmpty()) View.VISIBLE else View.GONE
    }
}
