package nets.core

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

internal const val BALL = .067                                                 // width, metres
internal const val GRAVITY = 9.81
/** Air drag for an 85 g hard tennis ball. */
internal val DRAG = .5 * 1.2 * .55 * Math.PI / 4 * BALL * BALL / .085

/**
 * Where the phone is. [horizon] is the picture row level with the lens, [centre] the column the pitch runs along.
 * The rest was worked out for this net: lens, height off the ground, distance to the batter and to the side nets.
 */
data class Camera(
    val horizon: Double, val centre: Double = 480.0, val lens: Double = 1333.0, val height: Double = 1.27,
    val batter: Double = 6.7, val netLeft: Double = 1.65, val netRight: Double = 1.95, val roof: Double = 3.1,
    val leftHanded: Boolean = true,
) {
    private val pitch = atan((horizon - H / 2) / lens)
    private val yaw = atan((centre - W / 2) / lens)
    private val cp = cos(pitch); private val sp = sin(pitch); private val cy = cos(yaw); private val sy = sin(yaw)
    // the search zone was drawn for horizons between 768 and 887; anything outside that moves it
    private val dx = centre - 480
    private val dy = horizon - horizon.coerceIn(768.0, 887.0)

    /** The zones were drawn for a left-hander, so a right-hander's are flipped about the middle of the pitch. */
    private fun across(x: Double) = if (leftHanded) x - dx else 960 - (x - dx)

    fun nearBat(x: Double, y: Double) = across(x) > 330 && across(x) < 770 && y - dy > 680 && y - dy < 1200
    fun onBody(x: Double, y: Double) = across(x) > 400 && across(x) < 620 && y - dy > 700 && y - dy < 1100

    /** Point in metres (x right, y away from the camera, z up) to picture x, picture y and ball width in pixels. */
    fun see(x: Double, y: Double, z: Double, out: DoubleArray, o: Int) {
        val a = x * cy + y * sy; val d = -x * sy + y * cy; val h = z - height
        val far = d * cp + h * sp; val up = h * cp - d * sp
        out[o] = W / 2 + lens * a / far; out[o + 1] = H / 2 - lens * up / far; out[o + 2] = lens * BALL / far
    }

    companion object {
        /** Reads a table of joined clips: first frame, horizon and, if the phone also pointed a different way, centre. */
        fun joins(lines: List<String>, leftHanded: Boolean): Map<Int, Camera> = lines.drop(1).filter { it.isNotBlank() }.associate { l ->
            val c = l.trim().split(','); c[0].toInt() to Camera(c[1].toDouble(), if (c.size > 2) c[2].toDouble() else 480.0, leftHanded = leftHanded)
        }

        /** Works the horizon out from the row where the batter's feet meet the ground, [distance] metres away. */
        fun fromFeet(row: Double, centre: Double = 480.0, distance: Double = 7.1, height: Double = 1.27, lens: Double = 1333.0): Camera {
            val down = atan((row - H / 2) / lens) - atan(height / distance)
            return Camera(H / 2 + lens * tan(down), centre, lens, height)
        }
    }
}

/** One tracked point: time in frames, position, and ball width (NaN if it could not be measured). */
class Seen(val t: Double, val x: Double, val y: Double, val width: Double)
/** Ball resting in the net: its typical width and how many frames that came from. */
class NetHit(val width: Double, val frames: Int)
/** Start position and speed off the bat (metres, metres per second), with how sure we are of each. */
class Flight(val p: DoubleArray, val cov: Array<DoubleArray>)

object Physics {
    /** From the batter to the back net. Judged from the picture of this one net. */
    private const val BACK = 1.3

    /** Flies a ball from [p] (position then speed) and writes where it is at each time in [ts]. */
    fun fly(p: DoubleArray, ts: DoubleArray, out: DoubleArray) {
        var x = p[0]; var y = p[1]; var z = p[2]; var vx = p[3]; var vy = p[4]; var vz = p[5]
        var t = 0.0
        for (i in ts.indices) {
            while (t < ts[i] - 1e-9) {
                val s = min(1.0 / 240, ts[i] - t)
                val k = -DRAG * sqrt(vx * vx + vy * vy + vz * vz)
                val ax = k * vx; val ay = k * vy; val az = k * vz - GRAVITY
                x += vx * s + .5 * ax * s * s; y += vy * s + .5 * ay * s * s; z += vz * s + .5 * az * s * s
                vx += ax * s; vy += ay * s; vz += az * s
                t += s
                if (z < BALL / 2 && vz < 0) { z = BALL / 2; vx *= .85; vy *= .85; vz *= -.55 }
            }
            out[3 * i] = x; out[3 * i + 1] = y; out[3 * i + 2] = z
        }
    }

    /** Large misses count less than they would if squared, so one bad point cannot drag the whole fit. */
    private fun soft(s: Double) = sign(s) * sqrt(2 * (sqrt(1 + s * s) - 1))

    /** Finds the one real flight that best explains everything that was seen. */
    fun solve(all: List<Seen>, net: NetHit?, cam: Camera, away: Boolean = false): Flight {
        val full = all.last()
        val v = DoubleArray(all.size - 1) { hypot(all[it + 1].x - all[it].x, all[it + 1].y - all[it].y) / (all[it + 1].t - all[it].t) }
        var n = all.size
        while (n > 4 && v[n - 2] < .72 * median(v.copyOf(n - 2)) && median(v) > 25) n--          // already slowing in the net
        var o = all.subList(0, n)
        if (n > 5 && o[1].t - o[0].t > 1 && !away) o = o.subList(1, n)                                      // a lone first point can be the ball coming in
        n = o.size
        val ts = DoubleArray(n) { (o[it].t - o[0].t) / FPS }
        val mid = W / 2.0
        val side = if (abs(full.x - mid) > 300) sign(full.x - mid) else 0.0
        val far = cam.batter
        val useNet = side != 0.0 && cam.height + (cam.horizon - full.y) / cam.lens * far < cam.roof
        val useBack = away && side == 0.0                                                         // the back net stopped it
        val tn = doubleArrayOf((full.t - o[0].t + .5) / FPS)
        val useDepth = useNet && net != null && net.frames >= 5
        val m = 3 * n + 2 + (if (useNet) 1 else 0) + (if (useDepth) 1 else 0) + (if (useBack) 1 else 0) + 3
        val pos = DoubleArray(3 * n); val at = DoubleArray(3); val see = DoubleArray(3)

        fun miss(p: DoubleArray, r: DoubleArray) {
            fly(p, ts, pos)
            var k = 0
            for (i in 0 until n) {
                cam.see(pos[3 * i], pos[3 * i + 1], pos[3 * i + 2], see, 0)
                r[k++] = soft((see[0] - o[i].x) / 6); r[k++] = soft((see[1] - o[i].y) / 6)
                r[k++] = if (o[i].width.isNaN()) 0.0 else soft((see[2] * 1.04 - o[i].width) / 2.6)
            }
            r[k++] = (p[1] - far) / .5
            r[k++] = min(0.0, p[2] - .03) / .05
            if (useNet) {
                fly(p, tn, at)
                r[k++] = (side * at[0] - (if (side < 0) cam.netLeft else cam.netRight)) / .2
                if (useDepth) r[k++] = (at[1] - cam.lens * BALL / net!!.width) / (.8 + 2.0 / net.frames)
            }
            if (useBack) { fly(p, tn, at); r[k++] = (at[1] - far - BACK) / .35 }
            for (i in 3..5) r[k++] = p[i] / 25
        }
        var best: DoubleArray? = null; var cost = 0.0; var bestJ: Array<DoubleArray>? = null
        val dt = ts[n - 1]
        for (vy in doubleArrayOf(-12.0, 0.0, 8.0)) {
            val p = doubleArrayOf((o[0].x - cam.centre) / cam.lens * far, far, cam.height + (cam.horizon - o[0].y) / cam.lens * far,
                (o[n - 1].x - o[0].x) / cam.lens * far / dt, vy, -(o[n - 1].y - o[0].y) / cam.lens * far / dt)
            val (c, j) = Solver.run(p, m, ::miss)
            if (best == null || c < cost) { best = p; cost = c; bestJ = j }
        }
        return Flight(best!!, Solver.invert(bestJ!!))
    }
}

/** Levenberg-Marquardt: nudges the numbers downhill until the misses stop shrinking. */
internal object Solver {
    fun run(p: DoubleArray, m: Int, f: (DoubleArray, DoubleArray) -> Unit): Pair<Double, Array<DoubleArray>> {
        val n = p.size
        val r = DoubleArray(m); val r2 = DoubleArray(m); val jac = Array(n) { DoubleArray(m) }
        fun sum(a: DoubleArray): Double { var s = 0.0; for (x in a) s += x * x; return s / 2 }
        fun normal(): Array<DoubleArray> = Array(n) { a -> DoubleArray(n) { b -> var s = 0.0; for (i in 0 until m) s += jac[a][i] * jac[b][i]; s } }
        fun slopes() {
            for (a in 0 until n) {
                val old = p[a]; val e = 1.5e-7 * max(1.0, abs(old))
                p[a] = old + e; f(p, r2); p[a] = old
                for (i in 0 until m) jac[a][i] = (r2[i] - r[i]) / e
            }
        }
        f(p, r)
        var c = sum(r); var damp = 1e-3
        slopes()
        var a = normal()
        var turn = 0
        while (turn++ < 200) {
            val g = DoubleArray(n) { k -> var s = 0.0; for (i in 0 until m) s += jac[k][i] * r[i]; -s }
            var better = false
            while (damp < 1e12) {
                val b = Array(n) { i -> a[i].copyOf().also { it[i] += damp * max(a[i][i], 1e-9) } }
                val s = lin(b, g)
                if (s != null) {
                    val q = DoubleArray(n) { p[it] + s[it] }
                    f(q, r2)
                    val c2 = sum(r2)
                    if (c2 < c) {
                        val small = c - c2 < 1e-10 * c
                        q.copyInto(p); r2.copyInto(r); c = c2; damp = max(damp / 5, 1e-12); better = !small
                        break
                    }
                }
                damp *= 4
            }
            slopes(); a = normal()
            if (!better) break
        }
        return c to a
    }

    private fun lin(a: Array<DoubleArray>, g: DoubleArray): DoubleArray? {
        val n = g.size; val x = g.copyOf()
        for (i in 0 until n) {
            var p = i
            for (k in i + 1 until n) if (abs(a[k][i]) > abs(a[p][i])) p = k
            if (abs(a[p][i]) < 1e-14) return null
            val t = a[i]; a[i] = a[p]; a[p] = t; val u = x[i]; x[i] = x[p]; x[p] = u
            for (k in i + 1 until n) {
                val f = a[k][i] / a[i][i]
                if (f != 0.0) { for (j in i until n) a[k][j] -= f * a[i][j]; x[k] -= f * x[i] }
            }
        }
        for (i in n - 1 downTo 0) { for (j in i + 1 until n) x[i] -= a[i][j] * x[j]; x[i] /= a[i][i] }
        return x
    }

    fun invert(a: Array<DoubleArray>): Array<DoubleArray> {
        val n = a.size
        val cols = Array(n) { k ->
            val b = Array(n) { i -> a[i].copyOf().also { it[i] += 1e-12 } }
            lin(b, DoubleArray(n) { if (it == k) 1.0 else 0.0 }) ?: DoubleArray(n)
        }
        return Array(n) { i -> DoubleArray(n) { j -> (cols[j][i] + cols[i][j]) / 2 } }
    }
}
