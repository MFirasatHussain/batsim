package nets.core

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** The best chain of spots that flies like a ball. Frame numbers count so that the hit is at 17.6. */
class Track(val frames: IntArray, val spots: List<Spot>, val score: Double, val finished: Boolean,
            /** Went behind the batter, towards the back net. */ val away: Boolean = false)

/** Joins spots from separate frames into one flight. */
object Linker {
    private class Best { var score = -1.0; var t = IntArray(0); var s: List<Spot> = emptyList(); var done = false }

    /** Least-squares line (deg 1) or curve (deg 2); returns the value at time [at], with the last seen point at 0. */
    private fun guess(t: DoubleArray, y: DoubleArray, n: Int, deg: Int, at: Double): Double {
        var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var s4 = 0.0; var y0 = 0.0; var y1 = 0.0; var y2 = 0.0
        for (i in 0 until n) {
            val a = t[i]; val b = a * a
            s1 += a; s2 += b; s3 += a * b; s4 += b * b; y0 += y[i]; y1 += a * y[i]; y2 += b * y[i]
        }
        val s0 = n.toDouble()
        if (deg == 1) {
            val d = s0 * s2 - s1 * s1
            return (y0 * s2 - s1 * y1) / d + (s0 * y1 - s1 * y0) / d * at
        }
        val d = s0 * (s2 * s4 - s3 * s3) - s1 * (s1 * s4 - s3 * s2) + s2 * (s1 * s3 - s2 * s2)
        val a = y0 * (s2 * s4 - s3 * s3) - s1 * (y1 * s4 - s3 * y2) + s2 * (y1 * s3 - s2 * y2)
        val b = s0 * (y1 * s4 - s3 * y2) - y0 * (s1 * s4 - s3 * s2) + s2 * (s1 * y2 - y1 * s2)
        val c = s0 * (s2 * y2 - y1 * s3) - s1 * (s1 * y2 - y1 * s2) + y0 * (s1 * s3 - s2 * s2)
        return (a + b * at + c * at * at) / d
    }

    /** 1 for a clean curve, falling towards 0 the more the points jump about. A ball flies smoothly; an arm or a shadow does not. */
    private fun steady(t: IntArray, s: List<Spot>, step: Double): Double {
        val n = s.size
        if (n < 5) return 1.0
        val at = DoubleArray(n) { (t[it] - t[0]).toDouble() }; val x = DoubleArray(n) { s[it].x }; val y = DoubleArray(n) { s[it].y }
        val off = DoubleArray(n) { hypot(guess(at, x, n, 2, at[it]) - x[it], guess(at, y, n, 2, at[it]) - y[it]) }
        val r = 4 * median(off) / step
        return 1 / (1 + r * r)
    }

    /**
     * A ball knocked behind the batter. The back net is so close that it only moves a little on screen, so [link] passes it over.
     * It has to set off at the sound, move steadily without growing, and turn from the way it was coming in: a miss just carries on.
     * It often goes out of sight behind the batter first, so it may also start later if the speed across the gap matches.
     */
    fun behind(spots: Array<List<Spot>?>, last: Int, camera: Camera): Track? {
        val end = min(last, 45); var best: Track? = null
        fun ball(s: Spot) = s.area in 50.0..420.0 && s.minor in 8.0..18.0 && s.major < 2.2 * s.minor
        for (k in 16..29) for (a in spots[k].orEmpty()) {
            if (!ball(a) || !camera.nearBat(a.x, a.y)) continue
            for (b in spots.getOrNull(k + 1).orEmpty()) {
                val first = hypot(b.x - a.x, b.y - a.y)
                if (k + 1 > end || !ball(b) || first < 4 || first > 40) continue
                val t = arrayListOf(k, k + 1); val q = arrayListOf(a, b); var stopped = false; var miss = 0; var m = k + 2
                while (m <= end && miss < 3 && q.size < 16) {
                    val l = spots[m]
                    if (l == null) { m++; continue }
                    val n = q.size; val i = max(0, n - 4); val g = (t[n - 1] - t[i]).toDouble()
                    val vx = (q[n - 1].x - q[i].x) / g; val vy = (q[n - 1].y - q[i].y) / g; val v = hypot(vx, vy); val d = m - t[n - 1]
                    val s = l.filter(::ball).minByOrNull { hypot(it.x - q[n - 1].x - vx * d, it.y - q[n - 1].y - vy * d) }
                    if (s != null && hypot(s.x - q[n - 1].x - vx * d, s.y - q[n - 1].y - vy * d) < 2.5 + .25 * v * d) { t += m; q += s; miss = 0 }
                    else if (s != null && hypot(s.x - q[n - 1].x, s.y - q[n - 1].y) < .55 * v * d + 1.5) { stopped = true; break }     // the net has it
                    else miss++
                    m++
                }
                val n = q.size
                if (n < 5) continue
                val len = hypot(q[n - 1].x - a.x, q[n - 1].y - a.y); val h = min(n - 1, 5); val each = hypot(q[h].x - a.x, q[h].y - a.y) / (t[h] - k)
                var along = 0.0
                for (i in 1 until n) along += hypot(q[i].x - q[i - 1].x, q[i].y - q[i - 1].y)
                if (len < 40 || each < 4 || len / along < .94 || steady(t.toIntArray(), q, along / (t[n - 1] - k)) < .5) continue
                if (median(DoubleArray(3) { q[n - 1 - it].area }) > 1.05 * median(DoubleArray(3) { q[it].area })) continue           // growing: it's coming this way
                // where it was going before: follow it back from the first point
                val ox = (q[2].x - a.x) / (t[2] - k); val oy = (q[2].y - a.y) / (t[2] - k); val o = hypot(ox, oy)
                val back = ArrayList<Pair<Int, Spot>>(); var l = a; var lt = k
                if (k > 20) {
                    // last sight of it before it went behind the batter
                    for (p in min(k - 2, 20) downTo 15) { val s = spots[p]?.filter { ball(it) && camera.nearBat(it.x, it.y) && hypot((a.x - it.x) / (k - p) - ox, (a.y - it.y) / (k - p) - oy) < 1.5 + .25 * o }
                        ?.minByOrNull { hypot((a.x - it.x) / (k - p) - ox, (a.y - it.y) / (k - p) - oy) } ?: continue
                        back += p to s; l = s; lt = p; break }
                    if (back.isEmpty()) continue
                }
                for (p in lt - 1 downTo 13) { val s = spots[p]?.filter(::ball)?.minByOrNull { hypot(it.x - l.x, it.y - l.y) } ?: continue
                    if (hypot(s.x - l.x, s.y - l.y) > 30.0 * (lt - p)) continue; back += p to s; l = s; lt = p }
                if (back.size < 2) continue
                val f = back[back.size - 1]; val e = back[0]; val g = (e.first - f.first).toDouble()
                val ix = (e.second.x - f.second.x) / g; val iy = (e.second.y - f.second.y) / g
                if (hypot(ox - ix, oy - iy) < 3 + .3 * max(hypot(ix, iy), o)) continue
                if (k > 20) { t.add(0, back[0].first); q.add(0, back[0].second) }
                val score = .5 * n + len / 60
                if (best == null || score > best!!.score) best = Track(t.toIntArray(), q.toList(), score, stopped || miss >= 3 || n >= 16 || last > end, true)
            }
        }
        return best
    }

    fun link(spots: Array<List<Spot>?>, last: Int, camera: Camera): Track? {
        val best = Best()
        var rival = 0.0
        val end = min(last, 63)
        // at 30 pictures a second a hard hit may only be seen three times
        val few = if ((13 until 40).count { it <= end && spots[it] == null } > 9) 3 else 4
        val t = IntArray(64); val q = arrayOfNulls<Spot>(64)
        val ft = DoubleArray(6); val fx = DoubleArray(6); val fy = DoubleArray(6)
        for (k in 13 until 22) for (a in spots[k].orEmpty()) {
            if (a.area < 20 || !camera.nearBat(a.x, a.y)) continue
            // the next two pictures, even if the camera skipped some in between
            var tries = 0
            for (dk in 1..4) {
                if (k + dk > end || spots[k + dk] == null) continue
                if (++tries > 2) break
                for (b in spots[k + dk].orEmpty()) {
                    val sp = hypot(b.x - a.x, b.y - a.y) / dk
                    if (sp < 4 || sp > 150) continue
                    t[0] = k; t[1] = k + dk; q[0] = a; q[1] = b
                    var n = 2; var miss = 0; var m = k + dk + 1
                    while (m <= end && miss < 4) {
                        if (spots[m] == null) { m++; continue }
                        val i0 = max(0, n - 6); val tl = t[n - 1]; val l = q[n - 1]!!; val f = q[i0]!!
                        val px: Double; val py: Double
                        if (n < 4) {
                            val g = (m - tl).toDouble() / (tl - t[i0])
                            px = l.x + (l.x - f.x) * g; py = l.y + (l.y - f.y) * g
                        } else {
                            for (i in i0 until n) { ft[i - i0] = (t[i] - tl).toDouble(); fx[i - i0] = q[i]!!.x; fy[i - i0] = q[i]!!.y }
                            val deg = if (n < 5) 1 else 2
                            px = guess(ft, fx, n - i0, deg, (m - tl).toDouble()); py = guess(ft, fy, n - i0, deg, (m - tl).toDouble())
                        }
                        val p = q[n - 2]!!
                        val now = max(sp, hypot(l.x - p.x, l.y - p.y) / (tl - t[n - 2]))     // it speeds up on screen as it nears the camera
                        var hit: Spot? = null; var bd = 1e9; var dd = 0.0
                        for (c in spots[m].orEmpty()) {
                            val d = hypot(c.x - px, c.y - py); val z = d - .02 * min(c.area, 300.0)
                            if (z < bd) { bd = z; hit = c; dd = d }
                        }
                        if (hit != null && dd < (if (now < 15) 9 else 6) + .16 * now * (m - tl)) { t[n] = m; q[n] = hit; n++; miss = 0 } else miss++
                        m++
                    }
                    if (n < few) continue
                    // keep free flight only: a sudden turn or stop is the net or a bounce
                    val vx = DoubleArray(n - 1) { (q[it + 1]!!.x - q[it]!!.x) / (t[it + 1] - t[it]) }
                    val vy = DoubleArray(n - 1) { (q[it + 1]!!.y - q[it]!!.y) / (t[it + 1] - t[it]) }
                    var stopped = false
                    for (i in 2 until n - 1) {
                        val r0 = median(vx.copyOfRange(max(0, i - 4), i)); val r1 = median(vy.copyOfRange(max(0, i - 4), i))
                        val x = hypot(r0, r1); val y = hypot(vx[i], vy[i])
                        if (x > 14 && (y < .62 * x || (r0 * vx[i] + r1 * vy[i]) / (x * y + 1e-6) < .9)) { n = i + 1; stopped = true; break }
                    }
                    val s = List(n) { q[it]!! }
                    val e = s[n - 1]
                    val len = hypot(e.x - a.x, e.y - a.y)
                    if (n < 3 || len < 130 || len / (t[n - 1] - k) < 7 || (n < 4 && len < 200)) continue
                    var along = 0.0; var w = 0.0
                    for (i in 0 until n) {
                        w += min(s[i].strength, 70.0) / 70 * min(s[i].area, 150.0) / 150
                        if (i > 0) along += hypot(s[i].x - s[i - 1].x, s[i].y - s[i - 1].y)
                    }
                    if (camera.onBody(e.x, e.y) && median(DoubleArray(n) { s[it].hue }) < 28) continue
                    val size = median(DoubleArray(n) { s[it].minor })
                    if (size <= 7 || size >= 30) continue                                    // a bat or an arm, not a ball
                    val score = (w + .35 * n) * (len / along).pow(4) * min(1.0, len / 160) * (1 - .06 * max(0, k - 17)) * steady(t, s, along / (t[n - 1] - k))
                    val done = stopped || miss >= 4
                    if (!done) rival = max(rival, score)
                    if (score > best.score) { best.score = score; best.t = t.copyOf(n); best.s = s; best.done = done }
                }
            }
        }
        if (best.t.isEmpty()) return null
        // if something else is still flying, wait for it
        return Track(best.t, best.s, best.score, best.done && rival <= .5 * best.score)
    }
}
