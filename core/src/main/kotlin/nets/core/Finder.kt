package nets.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max

/** Something in one frame that could be the ball. Positions and sizes are in full-size pixels. */
class Spot(
    val x: Double, val y: Double,
    /** Pixels covered. */
    val area: Double,
    /** Short and long axis; a fast ball smears into an oval, so the short one is its true width. */
    val minor: Double, val major: Double,
    /** How strongly it stands out, 0 to about 70. A trained model would put its confidence x 70 here. */
    val strength: Double,
    /** 0 to 180. Use 30 (tennis-ball yellow) if the finder does not measure it. */
    val hue: Double,
)

/**
 * The part that looks for the ball in a single frame. This is the slot for a trained model:
 * write another class with these two functions and pass it to [Predictor].
 */
interface BallFinder {
    val name: String
    /** Called once per hit with the still background from just before it (same layout as [Frame.half]). */
    fun prepare(background: ByteArray): Any
    fun find(frame: Frame, prepared: Any): List<Spot>
}

/** The hand-written rules: yellow-green, and not there a moment ago. */
class RuleFinder : BallFinder {
    override val name = "Rules v1"
    private class Ready(val bg: ByteArray, val yellow9: IntArray)

    private val n = HW * HH
    private val a = IntArray(n)
    private val b = IntArray(n)
    private val c = IntArray(n)
    private val mask = ByteArray(n)
    private val closer = Closer(HW, HH)
    private val blobs = Blobs(HW, HH)

    private fun yellow9(p: ByteArray, out: IntArray) {
        var i = 0
        for (o in 0 until n) {
            a[o] = yellow(p[i].toInt() and 255, p[i + 1].toInt() and 255, p[i + 2].toInt() and 255)
            i += 3
        }
        box3(a, HW, HH, out, b)
    }

    override fun prepare(background: ByteArray): Any {
        val y = IntArray(n)
        yellow9(background, c)
        max3(c, HW, HH, y)
        return Ready(background, y)
    }

    override fun find(frame: Frame, prepared: Any): List<Spot> {
        prepared as Ready
        val p = frame.half
        val bg = prepared.bg
        yellow9(p, c)
        for (o in 0 until n) {
            val d = c[o] - prepared.yellow9[o]
            c[o] = d
            if (d > 22 * 9) {
                val i = 3 * o
                val mo = max(abs((p[i].toInt() and 255) - (bg[i].toInt() and 255)),
                    max(abs((p[i + 1].toInt() and 255) - (bg[i + 1].toInt() and 255)), abs((p[i + 2].toInt() and 255) - (bg[i + 2].toInt() and 255))))
                mask[o] = if (mo > 10) 1 else 0
            } else mask[o] = 0
        }
        closer.close(mask)
        val out = ArrayList<Spot>()
        val px = blobs.px
        blobs.each(mask) { m, x0, y0, x1, y1 ->
            if (m in 4..1500 && max(x1 - x0, y1 - y0) < 80) {
                val e = axes(px, m, HW, .08, 8.0)
                var s = 0.0
                val hues = DoubleArray(m)
                for (k in 0 until m) {
                    s += c[px[k]] / 9.0
                    val i = 3 * px[k]
                    hues[k] = hue(p[i].toInt() and 255, p[i + 1].toInt() and 255, p[i + 2].toInt() and 255).toDouble()
                }
                out += Spot(2 * e[0] + .5, 2 * e[1] + .5 + TOP, 4.0 * m, e[2], e[3], s / m, median(hues))
            }
        }
        return out
    }
}

/** A careful full-size measurement of one ball. */
class Size(val x: Double, val y: Double, val minor: Double, val major: Double, val fill: Double)

/** Measures a spot against the background at full size. Ball width is what tells us distance from the camera. */
internal class Ruler {
    /** Small full-size square around a spot, stored as yellowness only. */
    class Patch(val x0: Int, val y0: Int, val w: Int, val h: Int, val yel: IntArray)

    fun cut(f: Frame, x: Double, y: Double): Patch {
        val xi = x.toInt(); val yi = y.toInt()
        val x0 = max(0, xi - 45); val x1 = minOf(W, xi + 45); val y0 = max(0, yi - 45); val y1 = minOf(H, yi + 45)
        val w = x1 - x0; val h = y1 - y0
        val out = IntArray(w * h)
        for (r in 0 until h) for (c in 0 until w) {
            val p = f.rgb(x0 + c, y0 + r)
            out[r * w + c] = yellow(p shr 16, (p shr 8) and 255, p and 255)
        }
        return Patch(x0, y0, w, h, out)
    }

    fun measure(p: Patch, background: List<Frame>, x: Double, y: Double): Size? {
        val w = p.w; val h = p.h
        val d = DoubleArray(w * h)
        val r = IntArray(9); val g = IntArray(9); val b = IntArray(9)
        for (yy in 0 until h) for (xx in 0 until w) {
            for (k in 0 until 9) { val q = background[k].rgb(p.x0 + xx, p.y0 + yy); r[k] = q shr 16; g[k] = (q shr 8) and 255; b[k] = q and 255 }
            d[yy * w + xx] = (p.yel[yy * w + xx] - yellow(median9(r), median9(g), median9(b))).toDouble()
        }
        smooth(d, w, h)
        val cx = Math.rint(x - p.x0).toInt(); val cy = Math.rint(y - p.y0).toInt()
        val near = ArrayList<Double>()
        for (yy in max(0, cy - 6) until minOf(h, cy + 7)) for (xx in max(0, cx - 6) until minOf(w, cx + 7)) near += d[yy * w + xx]
        if (near.isEmpty()) return null
        near.sort()
        val at = .85 * (near.size - 1); val lo = at.toInt()
        val peak = near[lo] + (at - lo) * (near[minOf(lo + 1, near.size - 1)] - near[lo])
        if (peak < 18) return null
        val m = ByteArray(w * h) { if (d[it] > .5 * peak) 1 else 0 }
        Closer(w, h).close(m)
        val blobs = Blobs(w, h)
        var best = 1e9
        var out: Size? = null
        blobs.each(m) { n, _, _, _, _ ->
            val e = axes(blobs.px, n, w, 1.0 / 12, 4.0)
            val far = Math.hypot(e[0] - cx, e[1] - cy) - .02 * n
            if (far < best) { best = far; out = if (n < 25) null else Size(e[0] + p.x0, e[1] + p.y0, e[2], e[3], n / (PI / 4 * e[2] * e[3])) }
        }
        return out
    }

    private fun smooth(d: DoubleArray, w: Int, h: Int) {
        val t = DoubleArray(w * h)
        for (y in 0 until h) for (x in 0 until w)
            t[y * w + x] = .5 * d[y * w + x] + .25 * (d[y * w + (if (x == 0) 1 else x - 1)] + d[y * w + (if (x == w - 1) w - 2 else x + 1)])
        for (y in 0 until h) for (x in 0 until w)
            d[y * w + x] = .5 * t[y * w + x] + .25 * (t[(if (y == 0) 1 else y - 1) * w + x] + t[(if (y == h - 1) h - 2 else y + 1) * w + x])
    }
}
