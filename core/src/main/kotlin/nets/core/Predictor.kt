package nets.core

import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/** One finished shot. Frame numbers count from the first frame pushed. */
class Shot(val hitFrame: Double, val answeredAt: Int, val flight: Flight, val track: List<Seen>, val firstFrame: Int, val score: Double,
           /** Frames since the ball was bowled, or null if that was not seen. */ val sinceBowled: Double? = null,
           /** Where the ball was seen after its free flight, usually held by the net. */ val after: List<Seen> = emptyList())

/** Where the time goes, in milliseconds, so finders can be compared on a real phone. */
class Timing {
    val frame = ArrayList<Float>(); val find = ArrayList<Float>(); val solve = ArrayList<Float>()
    companion object { fun at(a: List<Float>, share: Double) = if (a.isEmpty()) 0f else a.sorted()[((a.size - 1) * share).toInt()] }
}

/**
 * The live predictor. Give it one frame and its slice of sound at a time; it never sees anything later.
 * Not thread-safe: always call it from the same thread.
 */
class Predictor(private val finder: BallFinder = RuleFinder(), var camera: Camera, private val rest: Int = 180) {
    private class Job(val hit: Double, val offset: Int, val ready: Any, val background: List<Frame>, val loud: Double, val soft: Boolean, val seenBowled: Boolean) {
        val spots = arrayOfNulls<List<Spot>>(80)
        val patches = HashMap<Spot, Ruler.Patch>()
        val sizes = HashMap<Spot, Size?>()
        var tried = 22
    }

    val timing = Timing()
    var cracks = 0; private set
    /** Sounds ignored because the ball had already gone past the batter, or had not been bowled yet. */
    var ignored = 0; private set
    internal val bowled = Bowled()
    fun watch(f: (String) -> Unit) { bowled.log = { f("bowled $it") }; log = f }
    private val ear = Ear()
    private val ruler = Ruler()
    private var n = -1
    private val recent = ArrayDeque<Pair<Int, Frame>>()       // last 10 frames
    private val still = ArrayDeque<Pair<Int, Frame>>()        // every 6th frame, last 10 of them
    private val jobs = ArrayList<Job>()
    private val heard = ArrayList<Ear.Crack>()                // sounds from moments with no picture, waiting for the next one
    private var log: ((String) -> Unit)? = null
    private var small: IntArray? = null
    private var since = 0
    private var until = -1
    private var answered = -1.0

    /** Forget everything seen so far. Also happens by itself if the phone gets knocked. */
    fun reset(at: Int = n + 1) {
        recent.forEach { it.second.release() }; recent.clear()
        still.forEach { it.second.release() }; still.clear()
        jobs.forEach(::drop); jobs.clear(); bowled.reset()
        small = null; since = at; until = -1
    }

    /** True if another ball has been bowled since the last answer, so the wait is over. */
    private fun fresh(frame: Double) = bowled.since(frame)?.let { frame - it > answered } ?: false

    private fun drop(j: Job) = j.background.forEach { it.release() }

    /** Pass null for [frame] if the camera skipped one. The frame is released when it is no longer needed. */
    fun push(frame: Frame?, sound: FloatArray): Shot? {
        n++
        val t0 = System.nanoTime()
        heard += ear.push(sound)
        if (frame == null) return null
        val cracks = heard.toList(); heard.clear()
        frame.makeHalf()
        val s = thumb(frame.half)
        val old = small
        if (old != null && meanAbs(s, old) > 9) reset(n)
        small = s
        bowled.push(n, frame.half)
        recent.addLast(n to frame)
        if (recent.size > 10) recent.removeFirst().second.release()
        if (still.isEmpty() || still.last().first / 6 != n / 6) { still.addLast(n to frame.keep()); if (still.size > 10) still.removeFirst().second.release() }

        for (c in cracks) {
            log?.invoke("crack %.1f loud %.0f rise %.0f since bowled %s%s".format(c.frame, c.loud, c.rise, bowled.since(c.frame)?.toInt(), if (n < until) " resting" else ""))
            if (n - since < 45) continue
            val ago = bowled.since(c.frame)?.takeIf { it <= Bowled.OLD }
            val due = ago != null && ago > Bowled.EARLY && ago <= Bowled.LATE
            if (c.soft) {
                // a quiet knock only matters while the ball is at the bat, and only the loudest one
                if (!due || ago!! < Bowled.BOUNCE || n < until && !fresh(c.frame) || jobs.any { !it.soft || it.loud > c.loud - 3 }) continue
            } else {
                if (n < until && !(due && fresh(c.frame))) continue
                this.cracks++
                if (ago != null && !due || ago == null && jobs.size >= 2) { ignored++; continue }
            }
            if (due) { jobs.filter { it.soft }.forEach(::drop); jobs.removeAll { it.soft } }
            val b = still.filter { it.first < c.frame - 3 }.takeLast(9).map { it.second }.toMutableList()
            if (b.size < 5) continue
            while (b.size < 9) b += b.take(9 - b.size)
            b.forEach { it.keep() }
            val bg = ByteArray(HW * HH * 3)
            median9(Array(9) { b[it].half }, bg)
            val j = Job(c.frame, floor(17.6 - c.frame + .5).toInt(), finder.prepare(bg), b, c.loud, c.soft, ago != null)
            jobs += j
            for ((m, f) in recent) if (m != n) look(j, m, f)
        }
        var out: Shot? = null
        val it = jobs.iterator()
        while (it.hasNext() && out == null) {
            val j = it.next()
            look(j, n, frame)
            if (bowled.after(j.hit)) { ignored++; drop(j); it.remove(); continue }
            val k = n + j.offset
            // a louder knock may still come, so a quiet one waits until the ball must have gone past
            if (j.soft && k < 60 && (bowled.since(n.toDouble()) ?: 99.0) <= Bowled.LATE) continue
            if ((k >= 24 && k - j.tried >= 2) || k >= 60) {
                j.tried = k
                out = finish(j, k)
                if (log != null && (out != null || k >= 60)) log?.invoke("seen " + (13..minOf(k, 45)).filter { j.spots[it] != null }.joinToString(" ") { m -> "$m:" + j.spots[m]!!.filter { camera.nearBat(it.x, it.y) && it.area >= 20 }.joinToString("+") { "%.0f,%.0f/%.0f/%.0f".format(it.x, it.y, it.minor, it.area) } })
                if (out != null || k >= 60) { drop(j); it.remove() }
            }
        }
        if (out != null) { jobs.forEach(::drop); jobs.clear(); until = n + rest; answered = out.hitFrame }     // nobody bowls again within 3 seconds
        timing.frame += ms(t0)
        return out
    }

    private fun ms(t0: Long) = (System.nanoTime() - t0) / 1e6f

    /** A tiny copy of the picture, only used to notice the phone being knocked. */
    private fun thumb(p: ByteArray): IntArray {
        val w = 34; val h = 47
        val out = IntArray(w * h * 3)
        for (y in 0 until h) for (x in 0 until w) {
            val x0 = x * HW / w; val x1 = (x + 1) * HW / w; val y0 = y * HH / h; val y1 = (y + 1) * HH / h
            var r = 0; var g = 0; var b = 0; var c = 0
            var yy = y0
            while (yy < y1) {
                var i = 3 * (yy * HW + x0)
                for (xx in x0 until x1) { r += p[i].toInt() and 255; g += p[i + 1].toInt() and 255; b += p[i + 2].toInt() and 255; i += 3 }
                c += x1 - x0; yy++
            }
            val o = 3 * (y * w + x)
            out[o] = r / c; out[o + 1] = g / c; out[o + 2] = b / c
        }
        return out
    }

    private fun look(j: Job, frameNo: Int, f: Frame) {
        val k = frameNo + j.offset
        if (k < 13 || k >= j.spots.size || j.spots[k] != null) return
        val t0 = System.nanoTime()
        val s = finder.find(f, j.ready)
        j.spots[k] = s
        for (q in s) j.patches[q] = ruler.cut(f, q.x, q.y)
        timing.find += ms(t0)
    }

    private fun size(j: Job, s: Spot): Size? {
        if (!j.sizes.containsKey(s)) j.sizes[s] = ruler.measure(j.patches.getValue(s), j.background, s.x, s.y)
        return j.sizes[s]
    }

    private fun finish(j: Job, k: Int): Shot? {
        val l = Linker.link(j.spots, k, camera)
        // a long path that joins up well is a shot; otherwise see if the ball went behind
        val back = if (j.seenBowled && !j.soft && (l == null || l.spots.size < 5)) Linker.behind(j.spots, k, camera) else null
        val b = back ?: l ?: return null
        if (!b.finished && k < 60) return null
        if (!j.seenBowled && b.score < 3.6) return null              // nobody seen bowling, so it has to look very much like a shot
        if (!b.away && b.score < 5 && k < 36) return null                       // not sure yet: look a little longer
        val e = b.spots.size - 1; val t = b.frames
        val vx = (b.spots[e].x - b.spots[e - 2].x) / (t[e] - t[e - 2]); val vy = (b.spots[e].y - b.spots[e - 2].y) / (t[e] - t[e - 2])
        var lx = b.spots[e].x; var ly = b.spots[e].y; var lt = t[e]
        val widths = ArrayList<Double>(); val after = ArrayList<Seen>()
        for (m in t[e] + 1 until min(t[e] + 22, k + 1)) {
            val l = j.spots[m] ?: continue
            val go = if (widths.isEmpty()) .5 * (m - lt) else 0.0
            val s = l.minByOrNull { hypot(it.x - lx - vx * go, it.y - ly - vy * go) - .03 * min(it.area, 600.0) } ?: continue
            if (hypot(s.x - lx - vx * go, s.y - ly - vy * go) > 70) continue
            val z = size(j, s)
            lx = s.x; ly = s.y; lt = m
            after += Seen(m.toDouble(), s.x, s.y, z?.minor ?: Double.NaN)
            if (z != null && z.major / z.minor < 1.6 && z.fill > .88 && z.minor > 7) widths += sqrt(z.minor * z.major)
        }
        if (widths.size < 8 && k < min(60, t[e] + 16)) return null   // give the net a moment to stop the ball
        val t0 = System.nanoTime()
        val net = if (widths.size >= 3) NetHit(median(widths.toDoubleArray()), widths.size) else null
        val seen = b.spots.mapIndexed { i, s -> Seen(t[i].toDouble(), s.x, s.y, size(j, s)?.minor ?: Double.NaN) }
        val f = Physics.solve(seen, net, camera, b.away && b.finished)
        timing.solve += ms(t0)
        return Shot(j.hit, n, f, seen, t[0] - j.offset, b.score, bowled.since(j.hit), after)
    }
}
