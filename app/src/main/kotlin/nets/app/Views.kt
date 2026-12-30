package nets.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import nets.core.*
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

object Ink {
    val ground = Color.rgb(16, 32, 15); val turf = Color.rgb(35, 92, 45); val turf2 = Color.rgb(40, 102, 51); val text = Color.rgb(238, 245, 228)
    val soft = Color.rgb(169, 187, 160); val ball = Color.rgb(228, 255, 61); val gold = Color.rgb(255, 196, 61); val out = Color.rgb(255, 138, 117)
    val pitch = Color.rgb(217, 194, 142); val panel = Color.rgb(26, 48, 24); val edge = Color.rgb(62, 92, 58)
}

/** Shows the video as the tracker sees it, with the ball's path on top. In setup it also holds two lines to drag. */
class PictureView(context: Context) : View(context) {
    private val bitmap = Bitmap.createBitmap(HW, HH, Bitmap.Config.ARGB_8888)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()
    private var filled = false
    var track: List<Seen> = emptyList(); set(v) { field = v; invalidate() }
    var setup = false; set(v) { field = v; invalidate() }
    /** Row of the batter's feet and column of the middle of the pitch, in full-size pixels. */
    var feet = 1090f; var middle = 480f
    private var grabbed = 0

    fun show(rgb: IntArray) { bitmap.setPixels(rgb, 0, HW, 0, 0, HW, HH); filled = true; invalidate() }
    fun clear() { filled = false; track = emptyList(); invalidate() }

    private val k get() = box.width() / W
    private fun px(x: Double) = box.left + x.toFloat() * k
    private fun py(y: Double) = box.top + (y.toFloat() - TOP) * k

    override fun onDraw(canvas: Canvas) {
        val s = min(width / HW.toFloat(), height / HH.toFloat())
        val w = HW * s; val h = HH * s
        box.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        if (filled) canvas.drawBitmap(bitmap, null, box, paint)
        val d = resources.displayMetrics.density
        paint.strokeWidth = 3 * d; paint.color = Ink.ball; paint.strokeCap = Paint.Cap.ROUND
        for (i in 1 until track.size) canvas.drawLine(px(track[i - 1].x), py(track[i - 1].y), px(track[i].x), py(track[i].y), paint)
        paint.color = Color.WHITE
        for (p in track) canvas.drawCircle(px(p.x), py(p.y), 2.2f * d, paint)
        if (setup) {
            paint.strokeWidth = 2 * d; paint.color = Ink.ball
            val y = py(feet.toDouble()); val x = px(middle.toDouble())
            canvas.drawLine(box.left, y, box.right, y, paint); canvas.drawLine(x, box.top, x, box.bottom, paint)
            canvas.drawCircle(box.right - 28 * d, y, 12 * d, paint); canvas.drawCircle(x, box.bottom - 28 * d, 12 * d, paint)
            paint.textSize = 14 * d; paint.typeface = Typeface.DEFAULT_BOLD; paint.setShadowLayer(4 * d, 0f, 0f, Color.BLACK)
            canvas.drawText("Batter's feet", box.left + 10 * d, y - 8 * d, paint); canvas.drawText("Middle of the pitch", x + 8 * d, box.top + 22 * d, paint)
            paint.clearShadowLayer()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!setup) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> grabbed = if (abs(e.y - py(feet.toDouble())) < abs(e.x - px(middle.toDouble()))) 1 else 2
            MotionEvent.ACTION_MOVE -> {
                if (grabbed == 1) feet = ((e.y - box.top) / k + TOP).coerceIn(800f, 1500f) else middle = ((e.x - box.left) / k).coerceIn(250f, 830f)
                invalidate()
            }
            MotionEvent.ACTION_UP -> performClick()
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}

/** The ground seen from the camera: bowler at the bottom, leg side on the left for a left-hander and on the right for a right-hander. Fielders can be dragged. */
class FieldView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Path()
    var leftHanded = true; set(v) { field = v; invalidate() }
    private val leg get() = if (leftHanded) 1 else -1
    var ground = Field.standard; set(v) { field = v; invalidate() }
    var result: Prediction? = null; set(v) { field = v; invalidate() }
    var editable = false; set(v) { field = v; invalidate() }
    var onMoved: ((Field) -> Unit)? = null
    private var held = -1

    private val r get() = min(width, height) / 2f - 6 * resources.displayMetrics.density
    private fun sx(x: Double) = width / 2f - leg * (x / ground.boundary).toFloat() * r
    private fun sy(y: Double) = height / 2f + (y / ground.boundary).toFloat() * r

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density; val cx = width / 2f; val cy = height / 2f
        paint.style = Paint.Style.FILL
        for (i in 0 until 5) { paint.color = if (i % 2 == 0) Ink.turf else Ink.turf2; canvas.drawCircle(cx, cy, r * (5 - i) / 5, paint) }
        paint.style = Paint.Style.STROKE; paint.color = Color.WHITE; paint.strokeWidth = 1.5f * d; canvas.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.FILL; paint.color = Ink.pitch
        canvas.drawRect(sx(1.4), sy(-1.0), sx(-1.4), sy(21.0), paint)
        val p = result
        if (p != null) {
            val o = p.outcome
            val n = p.path.indices.minByOrNull { hypot(p.path[it].x - o.x, p.path[it].y - o.y) } ?: 0
            line.reset(); line.moveTo(sx(0.0), sy(0.0))
            for (i in 1..n) line.lineTo(sx(p.path[i].x), sy(p.path[i].y))
            paint.style = Paint.Style.STROKE; paint.color = Ink.ball; paint.strokeWidth = 2.5f * d; canvas.drawPath(line, paint)
            paint.strokeWidth = 1.2f * d
            canvas.drawCircle(sx(p.landX), sy(p.landY), max(5 * d, (p.spread / ground.boundary).toFloat() * r), paint)
            paint.style = Paint.Style.FILL; canvas.drawCircle(sx(o.x), sy(o.y), 3.5f * d, paint)
        }
        paint.style = Paint.Style.FILL; paint.textSize = 11 * d; paint.textAlign = Paint.Align.CENTER
        ground.fielders.forEachIndexed { i, f ->
            val hot = p?.outcome?.fielder?.name == f.name
            paint.color = if (hot) Ink.gold else Color.WHITE
            canvas.drawCircle(sx(f.x), sy(f.y), (if (i == held) 9f else if (editable) 6.5f else if (hot) 5f else 3.5f) * d, paint)
            if (editable) { paint.color = Color.WHITE; canvas.drawText(f.name, sx(f.x), sy(f.y) + 19 * d, paint) }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editable) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val near = ground.fielders.indices.minByOrNull { hypot(sx(ground.fielders[it].x) - e.x, sy(ground.fielders[it].y) - e.y) } ?: return false
                val f = ground.fielders[near]
                if (hypot(sx(f.x) - e.x, sy(f.y) - e.y) > 36 * resources.displayMetrics.density) return false
                held = near
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (held >= 0) {
                val x = leg * (width / 2f - e.x) / r * ground.boundary; val y = (e.y - height / 2f) / r * ground.boundary
                val f = ground.fielders[held].copy(angle = Math.toDegrees(atan2(x, y)), distance = hypot(x, y).coerceIn(2.0, ground.boundary - 1))
                ground = ground.copy(fielders = ground.fielders.mapIndexed { i, g -> if (i == held) f else g })
                onMoved?.invoke(ground)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { held = -1; invalidate(); if (e.actionMasked == MotionEvent.ACTION_UP) performClick() }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}
