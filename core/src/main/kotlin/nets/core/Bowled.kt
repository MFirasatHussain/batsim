package nets.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Notices each ball being bowled: a yellow blob that shows up large, right by the phone, then shrinks as it flies away
 * down the pitch. The sound of a real hit follows a set time after that. The same ball thudding into the back net,
 * or being tapped or thrown back, makes its noise much later, and that is how the two are told apart.
 * Works on a quarter-size picture, so it is cheap enough to run on every frame.
 */
internal class Bowled {
    private class Point(val t: Int, val x: Double, val y: Double, val far: Double, val wide: Double)
    private class Path(p: Point) { val at = arrayListOf(p); var ball = false }

    private val w = HW / 2
    private val h = HH / 2
    private val raw = IntArray(w * h)
    private val now = IntArray(w * h)
    private val tmp = IntArray(w * h)
    private val still = IntArray(w * h)
    private val mask = ByteArray(w * h)
    private val blobs = Blobs(w, h)
    private var fresh = true
    private val paths = ArrayList<Path>()
    private val starts = ArrayList<Int>()

    var log: ((String) -> Unit)? = null
    fun reset() { fresh = true; paths.clear(); starts.clear() }

    /** Frames between the latest ball being bowled and [frame], or null if none was seen. */
    fun since(frame: Double): Double? = starts.filter { it <= frame + SLACK }.maxOrNull()?.let { frame - it }

    /** True if a ball was bowled after [frame], so whatever was heard then was not this ball being hit. */
    fun after(frame: Double) = starts.any { it > frame + SLACK }

    fun push(n: Int, half: ByteArray) {
        for (y in 0 until h) for (x in 0 until w) {
            val a = 3 * (2 * y * HW + 2 * x); val b = a + 3 * HW
            fun sum(c: Int) = (half[a + c].toInt() and 255) + (half[a + 3 + c].toInt() and 255) + (half[b + c].toInt() and 255) + (half[b + 3 + c].toInt() and 255)
            raw[y * w + x] = yellow(sum(0), sum(1), sum(2))                       // four times the usual scale
        }
        box3(raw, w, h, now, tmp)
        if (fresh) { now.copyInto(still); fresh = false; return }
        for (i in now.indices) {
            val d = now[i] - still[i]
            mask[i] = if (d > 22 * 36) 1 else 0
            still[i] += if (d > 36) 36 else if (d < -36) -36 else d               // creeps towards what is usually there
        }
        paths.removeAll { n - it.at.last().t > 4 }
        blobs.each(mask) { m, _, _, _, _ ->
            if (m in 4..600) {
                val e = axes(blobs.px, m, w, .08, 4.0)
                val wide = 4 * e[2]
                if (wide > 10 && wide < 90) add(Point(n, 4 * e[0], 4 * e[1], LENS * BALL / wide, wide))
            }
        }
        for (p in paths) if (!p.ball && p.at.last().t == n && flies(p.at)) { p.ball = true
            if (starts.any { p.at[0].t - it in 0..25 }) continue                       // the same ball after its bounce
            starts += p.at[0].t; log?.invoke(p.at.joinToString(" ") { "%d:%.0f,%.0f/%.0f".format(it.t, it.x, it.y, it.wide) }) }
        starts.removeAll { n - it > 600 }
    }

    private fun add(p: Point) {
        var best: Path? = null; var bd = 1e9
        for (q in paths) {
            val l = q.at.last(); val g = p.t - l.t
            if (g < 1 || p.wide / l.wide !in .6..1.25) continue
            var x = l.x; var y = l.y; var room = 75.0 * g
            if (q.at.size > 1) {
                val o = q.at[q.at.size - 2]; val k = g.toDouble() / (l.t - o.t)
                x += (l.x - o.x) * k; y += (l.y - o.y) * k
                room = 10 + .3 * hypot(l.x - o.x, l.y - o.y) * k + 4 * g
            }
            val d = hypot(p.x - x, p.y - y)
            if (d < room && d < bd) { bd = d; best = q }
        }
        if (best != null) best.at += p else paths += Path(p)
    }

    /** Comes in from the edge of the picture, close to the phone, and gets steadily further away. An arm or a leg stays put. */
    private fun flies(a: List<Point>): Boolean {
        if (a.size < 6 || a[0].far > 3.2 || a.last().far < 1.5 * a[0].far) return false
        val s = a[0]; val e = a.last()
        if (s.x in 260.0..W - 260.0 && s.y > 150 || hypot(e.x - s.x, e.y - s.y) < 120) return false
        if (abs(e.x - W / 2) > abs(s.x - W / 2)) return false                        // heading out of the picture: a hit ball in the side net
        val mt = a.sumOf { it.t.toDouble() } / a.size; val mf = a.sumOf { it.far } / a.size
        val v = a.sumOf { (it.t - mt) * (it.far - mf) } / a.sumOf { (it.t - mt) * (it.t - mt) }
        val off = sqrt(a.sumOf { val d = it.far - mf - v * (it.t - mt); d * d } / a.size)
        return v * FPS > 4 && off < .8
    }

    companion object {
        /** A hit comes 33 to 48 frames after the ball is bowled in the videos seen so far; other noises 57 or later. */
        const val LATE = 53
        /** Any sooner and the ball can't have got there: it's the bowler's feet, or the batter tapping the bat. */
        const val EARLY = 28
        /** A quiet knock sooner than this is the ball bouncing. */
        const val BOUNCE = 34
        /** After this long, a sound has nothing to do with that ball any more. */
        const val OLD = 240
        private const val SLACK = 3
        private const val LENS = 1333.0
    }
}
