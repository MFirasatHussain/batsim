package nets.core

import java.util.Random
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Angle in degrees: 0 is straight past the bowler, plus is leg side, minus is off side, 180 is behind the batter. */
data class Fielder(val name: String, val angle: Double, val distance: Double) {
    /** The keeper and bowler are part of every field, so they stay where they are. */
    val fixed get() = name == "Keeper" || name == "Bowler"
    val x get() = distance * sin(Math.toRadians(angle))
    val y get() = distance * cos(Math.toRadians(angle))
}

/** [boundary] is measured from the middle of the pitch, which is [middle] metres up the pitch from the batter. */
data class Field(val boundary: Double, val fielders: List<Fielder>, val middle: Double = Positions.PITCH / 2) {
    /** The same field with its fielders listed so that each one in [from] has the shortest walk, and nobody's paths cross. */
    fun walkedFrom(from: Field): Field {
        if (from.fielders.size != fielders.size) return this
        val list = from.fielders.map { f -> if (f.fixed) fielders.firstOrNull { it.name == f.name } ?: return this else null }.toMutableList()
        val rest = fielders.filter { !it.fixed }.iterator()
        for (i in list.indices) if (list[i] == null) { if (!rest.hasNext()) return this; list[i] = rest.next() }
        fun far(i: Int, f: Fielder) = hypot(from.fielders[i].x - f.x, from.fielders[i].y - f.y)
        var again = true
        while (again) {
            again = false
            for (i in list.indices) for (j in 0 until i) {
                val a = list[i]!!; val b = list[j]!!
                if (!a.fixed && !b.fixed && far(i, b) + far(j, a) < far(i, a) + far(j, b) - 1e-6) { list[i] = b; list[j] = a; again = true }
            }
        }
        return copy(fielders = list.map { it!! })
    }

    /** How far a spot is from the middle of the ground. */
    fun out(x: Double, y: Double) = hypot(x, y - middle)

    /** Brings a fielder back inside the rope if they're beyond it. */
    fun inside(f: Fielder): Fielder {
        val far = out(f.x, f.y); val most = boundary - 1
        if (far <= most) return f
        val x = f.x * most / far; val y = middle + (f.y - middle) * most / far
        return f.copy(angle = Math.toDegrees(atan2(x, y)), distance = hypot(x, y))
    }

    /** The same field with every position called what it is. */
    fun named() = copy(fielders = Positions.name(fielders))

    companion object {
        val standard = Field(55.0, listOf(
            Fielder("Keeper", -178.0, 7.0), Fielder("Bowler", 4.0, 17.0), Fielder("Point", -85.0, 24.0), Fielder("Cover", -50.0, 26.0),
            Fielder("Mid-off", -16.0, 30.0), Fielder("Mid-on", 18.0, 30.0), Fielder("Midwicket", 52.0, 26.0), Fielder("Square leg", 88.0, 25.0),
            Fielder("Third man", -140.0, 43.0), Fielder("Fine leg", 138.0, 43.0), Fielder("Deep midwicket", 62.0, 51.0)))
    }
}

/** Ball position over time on the ground: x plus is leg, y plus is towards the bowler. */
class Step(val t: Double, val x: Double, val y: Double, val z: Double, val bounces: Int)

/** [runs] is null when the batter is out. */
class Outcome(val runs: Int?, val fielder: Fielder?, val x: Double, val y: Double)

/** Everything the screen needs to show for one shot. */
class Prediction(
    val outcome: Outcome, val speedKmh: Double, val angle: Double, val lift: Double, val region: String,
    val landX: Double, val landY: Double,
    /** Typical miss of the landing spot in metres, and how often re-runs with the measuring error mixed in agree. */
    val spread: Double, val agree: Double,
    val path: List<Step>,
) { val carry get() = hypot(landX, landY) }

object Ground {
    private const val BOUNCE = .45; private const val GRIP = .5; private const val ROLL = 2.2
    private const val RUN = 6.5; private const val ACCEL = 4.0; private const val REACT = .35
    private const val PICKUP = .9; private const val THROW = 22.0; private const val FIRST = 3.8; private const val NEXT = 3.3
    private const val DT = .05

    fun path(speed: Double, az: Double, el: Double, z0: Double, boundary: Double, middle: Double = Positions.PITCH / 2): List<Step> {
        var vx = speed * cos(el) * sin(az); var vy = speed * cos(el) * cos(az); var vz = speed * sin(el)
        var x = 0.0; var y = 0.0; var z = max(z0, BALL / 2); var b = 0; var t = 0.0; var rolling = false
        val out = ArrayList<Step>(80)
        out += Step(0.0, x, y, z, 0)
        while (t < 14) {
            if (rolling) {
                val h = hypot(vx, vy)
                if (h < .3) break
                val q = max(0.0, 1 - (ROLL + DRAG * h * h) * DT / h)
                vx *= q; vy *= q; x += vx * DT; y += vy * DT
            } else {
                val s = sqrt(vx * vx + vy * vy + vz * vz)
                val ax = -DRAG * s * vx; val ay = -DRAG * s * vy; val az2 = -DRAG * s * vz - GRAVITY
                x += vx * DT + .5 * ax * DT * DT; y += vy * DT + .5 * ay * DT * DT; z += vz * DT + .5 * az2 * DT * DT
                vx += ax * DT; vy += ay * DT; vz += az2 * DT
                if (z <= BALL / 2) {
                    z = BALL / 2; b++
                    val k = max(.65, 1 - GRIP * (1 + BOUNCE) * abs(vz) / max(hypot(vx, vy), .1))
                    vx *= k; vy *= k; vz *= -BOUNCE
                    if (vz < .6) { rolling = true; vz = 0.0 }
                }
            }
            t += DT
            out += Step(t, x, y, z, b)
            if (hypot(x, y - middle) >= boundary) break
        }
        return out
    }

    private fun covered(t0: Double): Double { val t = max(0.0, t0 - REACT); val a = RUN / ACCEL; return if (t < a) .5 * ACCEL * t * t else RUN * (t - a / 2) }
    private fun runs(t: Double) = if (t < FIRST) 0 else min(3, 1 + floor((t - FIRST) / NEXT).toInt())

    fun outcome(p: List<Step>, field: Field): Outcome {
        val fx = DoubleArray(field.fielders.size) { field.fielders[it].x }; val fy = DoubleArray(fx.size) { field.fielders[it].y }
        for (i in 1 until p.size) {
            val s = p[i]
            if (s.z < 2.4) {
                val reach = covered(s.t) + if (s.t > .25) 1.0 else .3
                var who = -1; var near = 1e9
                for (j in fx.indices) { val r = hypot(fx[j] - s.x, fy[j] - s.y); if (r <= reach && r < near) { near = r; who = j } }
                if (who >= 0) {
                    val f = field.fielders[who]
                    if (s.bounces == 0) return Outcome(null, f, s.x, s.y)
                    return Outcome(runs(s.t + PICKUP + min(hypot(s.x, s.y), hypot(s.x, s.y - 20)) / THROW), f, s.x, s.y)
                }
            }
            if (field.out(s.x, s.y) >= field.boundary) return Outcome(if (s.bounces == 0) 6 else 4, null, s.x, s.y)
        }
        val s = p.last()
        var who = -1; var near = 1e9
        for (j in fx.indices) { val r = hypot(fx[j] - s.x, fy[j] - s.y); if (r < near) { near = r; who = j } }
        if (who < 0) return Outcome(3, null, s.x, s.y)
        return Outcome(runs(s.t + REACT + near / RUN + PICKUP + hypot(s.x, s.y) / THROW), field.fielders[who], s.x, s.y)
    }

    fun landing(p: List<Step>) = p.firstOrNull { it.bounces >= 1 } ?: p.last()

    fun region(degrees: Double): String {
        val a = abs(degrees); val leg = degrees > 0
        return when {
            a < 9 -> "straight"
            a < 32 -> if (leg) "mid-on" else "mid-off"
            a < 68 -> if (leg) "midwicket" else "cover"
            a < 108 -> if (leg) "square leg" else "point"
            a < 155 -> if (leg) "fine leg" else "third man"
            else -> "behind the keeper"
        }
    }

    /** Carries a flight on into open ground, then repeats it [reruns] times with the measuring error mixed in. Leg side is on the left of the picture for a left-hander. */
    fun play(f: Flight, field: Field, leftHanded: Boolean = true, reruns: Int = 60, seed: Long = 1): Prediction {
        val leg = if (leftHanded) -1.0 else 1.0
        fun speed(v: DoubleArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        fun go(v: DoubleArray): List<Step> { val s = speed(v); return path(s, atan2(leg * v[0], -v[1]), asin(v[2] / s), max(.05, f.p[2]), field.boundary, field.middle) }
        val v = doubleArrayOf(f.p[3], f.p[4], f.p[5])
        val p = go(v); val o = outcome(p, field); val l = landing(p)
        // square root of the 3x3 error table, so random numbers can be shaped by it
        val c = Array(3) { DoubleArray(3) }
        for (i in 0..2) for (j in 0..i) {
            var s = f.cov[3 + i][3 + j]
            for (k in 0 until j) s -= c[i][k] * c[j][k]
            c[i][j] = if (i == j) sqrt(max(s, 1e-12)) else s / c[j][j]
        }
        val rnd = Random(seed); var same = 0; val miss = DoubleArray(reruns)
        for (r in 0 until reruns) {
            val g = DoubleArray(3) { rnd.nextGaussian() }; val m = 1 + .1 * rnd.nextGaussian()
            val q = go(DoubleArray(3) { i -> var s = v[i]; for (k in 0..i) s += c[i][k] * g[k]; s * m })
            if (outcome(q, field).runs == o.runs) same++
            val e = landing(q); miss[r] = hypot(e.x - l.x, e.y - l.y)
        }
        val s = speed(v); val az = Math.toDegrees(atan2(leg * v[0], -v[1]))
        return Prediction(o, s * 3.6, az, Math.toDegrees(asin(v[2] / s)), region(az), l.x, l.y, median(miss), same.toDouble() / reruns, p)
    }
}
