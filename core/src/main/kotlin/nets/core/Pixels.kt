package nets.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** How yellow-green a colour is. A tennis ball scores high, grass and bat much lower. */
internal fun yellow(r: Int, g: Int, b: Int) = 2 * g - 2 * b - r + min(g, r)

/** Middle value of nine pictures, byte by byte. */
internal fun median9(a: Array<ByteArray>, out: ByteArray) {
    // the one slow step in the whole thing, so it's shared between four cores
    java.util.stream.IntStream.range(0, 4).parallel().forEach { c ->
        val p = IntArray(9)
        for (i in (out.size.toLong() * c / 4).toInt() until (out.size.toLong() * (c + 1) / 4).toInt()) {
            for (k in 0 until 9) p[k] = a[k][i].toInt() and 255
            out[i] = median9(p).toByte()
        }
    }
}

internal fun median9(p: IntArray): Int {
    // insertion sort is quick here because a still background is nearly sorted already
    for (i in 1 until 9) {
        val v = p[i]
        var j = i - 1
        while (j >= 0 && p[j] > v) { p[j + 1] = p[j]; j-- }
        p[j + 1] = v
    }
    return p[4]
}

/** Sum over a 3x3 square around every pixel; the picture is mirrored at its edges. */
internal fun box3(src: IntArray, w: Int, h: Int, out: IntArray, tmp: IntArray) {
    for (y in 0 until h) {
        val o = y * w
        tmp[o] = src[o] + 2 * src[o + 1]
        for (x in 1 until w - 1) tmp[o + x] = src[o + x - 1] + src[o + x] + src[o + x + 1]
        tmp[o + w - 1] = src[o + w - 1] + 2 * src[o + w - 2]
    }
    for (y in 0 until h) {
        val a = (if (y == 0) 1 else y - 1) * w
        val b = y * w
        val c = (if (y == h - 1) h - 2 else y + 1) * w
        for (x in 0 until w) out[b + x] = tmp[a + x] + tmp[b + x] + tmp[c + x]
    }
}

/** Largest value in a 3x3 square around every pixel. */
internal fun max3(src: IntArray, w: Int, h: Int, out: IntArray) {
    val t = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        val o = y * w + x
        t[o] = max(src[o], max(if (x > 0) src[o - 1] else src[o], if (x < w - 1) src[o + 1] else src[o]))
    }
    for (y in 0 until h) for (x in 0 until w) {
        val o = y * w + x
        out[o] = max(t[o], max(if (y > 0) t[o - w] else t[o], if (y < h - 1) t[o + w] else t[o]))
    }
}

/** Fills pin-holes in a yes/no picture (grow by one pixel, then shrink by one). Only touches cells near a yes. */
internal class Closer(private val w: Int, private val h: Int) {
    private val grown = ByteArray(w * h)
    fun close(m: ByteArray) {
        java.util.Arrays.fill(grown, 0)
        for (y in 0 until h) for (x in 0 until w) if (m[y * w + x].toInt() != 0)
            for (yy in max(0, y - 1)..min(h - 1, y + 1)) for (xx in max(0, x - 1)..min(w - 1, x + 1)) grown[yy * w + xx] = 1
        for (y in 0 until h) for (x in 0 until w) {
            val o = y * w + x
            if (grown[o].toInt() == 0) { m[o] = 0; continue }
            var all = true
            var yy = max(0, y - 1)
            while (all && yy <= min(h - 1, y + 1)) {
                for (xx in max(0, x - 1)..min(w - 1, x + 1)) if (grown[yy * w + xx].toInt() == 0) { all = false; break }
                yy++
            }
            m[o] = if (all) 1 else 0
        }
    }
}

/** Finds separate blobs in a yes/no picture. Clears the picture as it goes. */
internal class Blobs(private val w: Int, private val h: Int) {
    val px = IntArray(w * h)                 // pixels of the current blob
    inline fun each(m: ByteArray, f: (n: Int, x0: Int, y0: Int, x1: Int, y1: Int) -> Unit) {
        for (s in 0 until w * h) {
            if (m[s].toInt() == 0) continue
            var n = 1
            var i = 0
            px[0] = s; m[s] = 0
            var x0 = w; var x1 = 0; var y0 = h; var y1 = 0
            while (i < n) {
                val p = px[i++]
                val x = p % w
                val y = p / w
                if (x < x0) x0 = x
                if (x > x1) x1 = x
                if (y < y0) y0 = y
                if (y > y1) y1 = y
                for (yy in max(0, y - 1)..min(h - 1, y + 1)) for (xx in max(0, x - 1)..min(w - 1, x + 1)) {
                    val q = yy * w + xx
                    if (m[q].toInt() != 0) { m[q] = 0; px[n++] = q }
                }
            }
            f(n, x0, y0, x1, y1)
        }
    }
}

/** Short and long axis of a blob, from how its pixels spread. */
internal fun axes(px: IntArray, n: Int, w: Int, extra: Double, scale: Double): DoubleArray {
    var mx = 0.0; var my = 0.0
    for (i in 0 until n) { mx += px[i] % w; my += px[i] / w }
    mx /= n; my /= n
    var a = 0.0; var b = 0.0; var c = 0.0
    for (i in 0 until n) { val x = px[i] % w - mx; val y = px[i] / w - my; a += x * x; b += y * y; c += x * y }
    val d = max(1, n - 1)
    a = a / d + extra; b = b / d + extra; c /= d
    val m = (a + b) / 2
    val r = sqrt((a - b) * (a - b) / 4 + c * c)
    return doubleArrayOf(mx, my, scale * sqrt(max(0.0, m - r)), scale * sqrt(m + r))
}

/** Hue from 0 to 180, the same scale OpenCV uses. */
internal fun hue(r: Int, g: Int, b: Int): Int {
    val v = max(r, max(g, b))
    val d = v - min(r, min(g, b))
    if (d == 0) return 0
    val h = when (v) {
        r -> 60.0 * (g - b) / d
        g -> 120 + 60.0 * (b - r) / d
        else -> 240 + 60.0 * (r - g) / d
    }
    return Math.rint((if (h < 0) h + 360 else h) / 2).toInt() % 180
}

internal fun median(a: DoubleArray): Double {
    val s = a.copyOf().also { it.sort() }
    val n = s.size
    return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
}

internal fun meanAbs(a: IntArray, b: IntArray): Double {
    var s = 0L
    for (i in a.indices) s += abs(a[i] - b[i])
    return s.toDouble() / a.size
}
