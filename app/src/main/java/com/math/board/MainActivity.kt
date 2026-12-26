package com.math.board

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.*
import android.os.Bundle
import android.util.AtomicFile
import android.view.*
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// كل نقطة: x, y, زمن — تُحفظ كاملة لتدريب التعرف لاحقاً
class Stroke(val color: Int, val width: Float, val pts: MutableList<FloatArray> = mutableListOf()) {
    val path = Path()
    fun build() {
        path.reset()
        path.moveTo(pts[0][0], pts[0][1])
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            path.quadTo(a[0], a[1], (a[0] + b[0]) / 2, (a[1] + b[1]) / 2)
        }
        path.lineTo(pts.last()[0], pts.last()[1])
    }
}

class BoardView(c: Context) : View(c) {
    private val d = resources.displayMetrics.density
    private val file = AtomicFile(File(c.filesDir, "pages.json"))
    val pages = mutableListOf<MutableList<Stroke>>()
    private val undo = mutableListOf<List<Stroke>>()
    var page = 0
    var color = Color.BLACK
    var penW = 3f
    var eraser = false
    var grid = true
    private var current: Stroke? = null
    private var stylusSeen = false
    private var active = -1
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    init { load(); if (pages.isEmpty()) pages.add(mutableListOf()) }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.WHITE)
        if (grid) {
            pen.color = 0xFFDDE5EE.toInt(); pen.strokeWidth = d
            var x = 0f
            while (x < width.toFloat()) { canvas.drawLine(x, 0f, x, height.toFloat(), pen); x += 32 * d }
            var y = 0f
            while (y < height) { canvas.drawLine(0f, y, width.toFloat(), y, pen); y += 32 * d }
        }
        for (s in pages[page]) { pen.color = s.color; pen.strokeWidth = s.width * d; canvas.drawPath(s.path, pen) }
    }


    fun snapshot() { undo.add(pages[page].toList()); if (undo.size > 50) undo.removeAt(0) }

    fun undo() {
        if (undo.isEmpty()) return
        pages[page].clear(); pages[page].addAll(undo.removeAt(undo.lastIndex)); save(); invalidate()
    }

    fun go(n: Int) { page = n.coerceIn(0, pages.lastIndex); undo.clear(); invalidate() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val stylus = e.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS
                if (stylus) stylusSeen = true
                // بعد استخدام القلم نتجاهل لمس الكف
                if (active != -1 || (stylusSeen && !stylus)) return true
                active = e.getPointerId(i); snapshot()
                if (!eraser) current = Stroke(color, penW).also { pages[page].add(it) }
                add(e.getX(i), e.getY(i), e.eventTime)
            }
            MotionEvent.ACTION_MOVE -> {
                val k = e.findPointerIndex(active)
                if (k < 0) return true
                for (h in 0 until e.historySize) add(e.getHistoricalX(k, h), e.getHistoricalY(k, h), e.getHistoricalEventTime(h))
                add(e.getX(k), e.getY(k), e.eventTime)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                if (e.getPointerId(i) != active && e.actionMasked != MotionEvent.ACTION_CANCEL) return true
                active = -1; current = null; save()
            }
        }
        return true
    }

    private fun add(x: Float, y: Float, t: Long) {
        if (eraser) pages[page].removeAll { s -> s.pts.any { Math.hypot((it[0] - x).toDouble(), (it[1] - y).toDouble()) < 18 * d } }
        else current?.let { it.pts.add(floatArrayOf(x, y, (t % 10_000_000).toFloat())); it.build() }
        invalidate()
    }

    fun save() {
        val all = JSONArray()
        for (p in pages) all.put(JSONArray().also { arr ->
            for (s in p) arr.put(JSONObject().put("c", s.color).put("w", s.width.toDouble())
                .put("p", JSONArray().also { a -> s.pts.forEach { q -> q.forEach { a.put(it.toDouble()) } } }))
        })
        val out = file.startWrite()
        try { out.write(all.toString().toByteArray()); file.finishWrite(out) }
        catch (x: Exception) { file.failWrite(out) }
    }

    private fun load() {
        try {
            val all = JSONArray(String(file.readFully()))
            for (i in 0 until all.length()) {
                val arr = all.getJSONArray(i)
                pages.add(MutableList(arr.length()) { j ->
                    val o = arr.getJSONObject(j); val a = o.getJSONArray("p")
                    Stroke(o.getInt("c"), o.getDouble("w").toFloat()).apply {
                        for (k in 0 until a.length() step 3) pts.add(FloatArray(3) { a.getDouble(k + it).toFloat() })
                        build()
                    }
                })
            }
        } catch (x: Exception) { pages.clear() }
    }
}

class MainActivity : Activity() {
    private lateinit var board: BoardView
    private lateinit var label: Button

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        board = BoardView(this)
        val bar = LinearLayout(this)
        fun button(text: String, action: (Button) -> Unit) = Button(this).also { b ->
            b.text = text; b.setOnClickListener { action(b); refresh() }; bar.addView(b)
        }
        button("ممحاة") { board.eraser = !board.eraser; it.text = if (board.eraser) "قلم" else "ممحاة" }
        button("تراجع") { board.undo() }
        for ((name, c) in listOf("أسود" to Color.BLACK, "أحمر" to Color.RED, "أزرق" to Color.BLUE))
            button(name) { board.color = c }.setTextColor(c)
        button("السمك") { board.penW = if (board.penW >= 7f) 2f else board.penW + 2f; it.text = "السمك ${board.penW.toInt()}" }
        button("حوّل") { Recognizer.convert(this, board.pages[board.page]) }
        button("الشبكة") { board.grid = !board.grid; board.invalidate() }
        button("السابقة") { board.go(board.page - 1) }
        label = button("") {}
        button("التالية") { board.go(board.page + 1) }
        button("صفحة +") { board.pages.add(mutableListOf()); board.go(board.pages.lastIndex); board.save() }
        button("مسح") {
            AlertDialog.Builder(this).setMessage("مسح الصفحة؟")
                .setPositiveButton("مسح") { _, _ -> board.snapshot(); board.pages[board.page].clear(); board.save(); board.invalidate() }
                .setNegativeButton("إلغاء", null).show()
        }
        button("حوّل") { convert() }
        refresh()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
        root.fitsSystemWindows = true
        root.addView(HorizontalScrollView(this).apply { addView(bar) })
        root.addView(board, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private var busy = false

    private fun picture(strokes: List<Stroke>): Bitmap {
        val box = RectF(); val r = RectF()
        strokes.forEach { it.path.computeBounds(r, true); r.inset(-2f, -2f); box.union(r) }
        box.inset(-24f, -24f)
        val k = minOf(1f, 1200f / maxOf(box.width(), box.height()))
        val bmp = Bitmap.createBitmap((box.width() * k).toInt().coerceAtLeast(1), (box.height() * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(Color.WHITE); c.scale(k, k); c.translate(-box.left, -box.top)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; color = Color.BLACK; strokeCap = Paint.Cap.ROUND
            strokeWidth = maxOf(box.width(), box.height()) / 150f
        }
        strokes.forEach { c.drawPath(it.path, p) }
        return bmp
    }

    private fun convert() {
        val strokes = board.pages[board.page].toList()
        if (busy || strokes.isEmpty()) return
        val engine = Recognizer(filesDir)
        if (engine.ready()) run(engine, strokes)
        else AlertDialog.Builder(this).setMessage("تنزيل النموذج مرة واحدة (حوالي 370 ميجا). يفضل Wi-Fi.")
            .setPositiveButton("تنزيل") { _, _ -> run(engine, strokes) }.setNegativeButton("إلغاء", null).show()
    }

    private fun run(engine: Recognizer, strokes: List<Stroke>) {
        busy = true
        val wait = AlertDialog.Builder(this).setMessage("جاري العمل…").setCancelable(false).show()
        val image = picture(strokes)
        Thread {
            val result = try {
                engine.download { m -> runOnUiThread { wait.setMessage(m) } }
                runOnUiThread { wait.setMessage("جاري قراءة المعادلة…") }
                Result.success(engine.recognize(image))
            } catch (x: Throwable) { Result.failure(x) }
            runOnUiThread {
                wait.dismiss(); busy = false
                result.onSuccess { show(it, strokes) }
                    .onFailure { AlertDialog.Builder(this).setMessage("خطأ: ${it.message}").setPositiveButton("حسناً", null).show() }
            }
        }.start()
    }

    // كل تصحيح يُحفظ مع ضرباته في ملف الخبرة
    private fun show(latex: String, strokes: List<Stroke>) {
        val input = EditText(this).apply { setText(latex); textDirection = View.TEXT_DIRECTION_LTR }
        AlertDialog.Builder(this).setTitle("LaTeX").setView(input)
            .setPositiveButton("حفظ التصحيح") { _, _ ->
                val ink = JSONArray()
                strokes.forEach { s -> ink.put(JSONArray().also { a -> s.pts.forEach { q -> q.forEach { a.put(it.toDouble()) } } }) }
                val row = JSONObject().put("predicted", latex).put("correct", input.text.toString()).put("strokes", ink)
                File(filesDir, "my-model.jsonl").appendText(row.toString() + "\n")
            }
            .setNegativeButton("إغلاق", null).show()
    }

    private fun refresh() { label.text = "${board.page + 1}/${board.pages.size}" }
}
