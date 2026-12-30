package nets.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Works out what each fielder's position is called from where they stand, never using the same name twice. Names have no effect on scoring. */
object Positions {
    /** The 30-yard circle: this far from the line between the two sets of stumps. */
    const val CIRCLE = 27.43
    const val PITCH = 20.12
    private const val DEEP = 49.0
    /** How far, in metres, a name may stretch when a better one is taken. */
    private const val STRETCH = 14.0
    private val slips = listOf("First slip", "Second slip", "Third slip")

    private val table = listOf(
        // close in
        Fielder("First slip", -162.0, 9.0), Fielder("Second slip", -149.0, 10.5), Fielder("Third slip", -137.0, 12.0), Fielder("Gully", -115.0, 13.0),
        Fielder("Silly point", -78.0, 4.0), Fielder("Silly mid-off", -25.0, 7.0), Fielder("Silly mid-on", 25.0, 7.0), Fielder("Short leg", 78.0, 4.0),
        Fielder("Leg slip", 157.0, 9.0), Fielder("Leg gully", 125.0, 11.0),
        Fielder("Short point", -85.0, 13.0), Fielder("Short cover", -50.0, 15.0), Fielder("Short mid-off", -20.0, 20.0),
        Fielder("Short mid-on", 24.0, 20.0), Fielder("Short midwicket", 52.0, 15.0), Fielder("Short square leg", 88.0, 13.0),
        // in the circle
        Fielder("Short third", -140.0, 22.0), Fielder("Backward point", -108.0, 23.0), Fielder("Point", -85.0, 24.0), Fielder("Cover point", -67.0, 25.0),
        Fielder("Cover", -50.0, 26.0), Fielder("Extra cover", -33.0, 28.0), Fielder("Mid-off", -16.0, 30.0), Fielder("Mid-on", 18.0, 30.0),
        Fielder("Forward midwicket", 35.0, 28.0), Fielder("Midwicket", 52.0, 26.0), Fielder("Forward square leg", 70.0, 25.0), Fielder("Square leg", 88.0, 25.0),
        Fielder("Backward square", 110.0, 23.0), Fielder("Short fine leg", 140.0, 22.0),
        // outside it
        Fielder("Third man", -140.0, DEEP), Fielder("Deep backward point", -111.0, DEEP), Fielder("Deep point", -88.0, DEEP), Fielder("Deep cover point", -70.0, DEEP),
        Fielder("Deep cover", -52.0, DEEP), Fielder("Deep extra cover", -34.0, DEEP), Fielder("Long-off", -15.0, DEEP), Fielder("Straight long-on", 1.0, DEEP),
        Fielder("Long-on", 17.0, DEEP), Fielder("Cow corner", 39.0, DEEP), Fielder("Deep midwicket", 62.0, DEEP), Fielder("Deep square leg", 87.0, DEEP),
        Fielder("Deep backward square", 107.0, DEEP), Fielder("Long leg", 122.0, DEEP), Fielder("Fine leg", 138.0, DEEP),
        Fielder("Long stop", 180.0, DEEP), Fielder("Fine third", -160.0, DEEP))

    /** Every named spot, with the deep ones 4 m in from the rope, which is further from the batter straight than behind. */
    val all = table.map { f ->
        if (f.distance != DEEP) f else {
            val a = Math.toRadians(f.angle); val m = PITCH / 2; val r = 55.0 - 4
            f.copy(distance = m * cos(a) + sqrt(r * r - m * m * sin(a) * sin(a)))
        }
    }
    val names get() = all.map { it.name }
    fun spot(name: String) = all.first { it.name == name }

    fun inCircle(x: Double, y: Double) = hypot(x, y - y.coerceIn(0.0, PITCH)) <= CIRCLE
    private val inner = table.filter { it.distance < DEEP }
    private val outer = table.filter { it.distance == DEEP }

    /** Metres from a fielder to a named spot. In the deep only the direction counts, so 35 m and the rope are the same place. */
    private fun gap(f: Fielder, spot: Fielder): Double {
        val g = if (spot.distance == DEEP) f.copy(distance = DEEP) else f
        return hypot(g.x - spot.x, g.y - spot.y)
    }

    fun name(fielders: List<Fielder>): List<Fielder> {
        val names = arrayOfNulls<Fielder>(fielders.size)
        for (spots in listOf(inner, outer)) {
            val who = fielders.indices.filter { !fielders[it].fixed && inCircle(fielders[it].x, fielders[it].y) == (spots === inner) }
            // the closest fielder to a spot gets its name first
            val free = spots.toMutableList(); val left = who.toMutableList()
            val best = who.associateWith { i -> spots.minByOrNull { gap(fielders[i], it) }!! }
            while (left.isNotEmpty()) {
                var bi = -1; var bs: Fielder? = null; var near = 1e9
                for (i in left) for (s in free) { val d = gap(fielders[i], s); if (d < near && (d <= STRETCH || s == best[i])) { near = d; bi = i; bs = s } }
                if (bs == null) break
                names[bi] = bs; left -= bi; free -= bs
            }
            // then neighbours swap if that suits them better together, so the squarer of two gets the squarer name
            val got = who.filter { names[it] != null }
            var again = true; var turns = 0
            while (again && turns++ < 20) {
                again = false
                for (i in got) for (j in got) if (i < j) {
                    fun c(a: Int, s: Fielder) = gap(fielders[a], s).let { it * it }
                    val a = names[i]!!; val b = names[j]!!
                    if (c(i, b) + c(j, a) < c(i, a) + c(j, b) - 1e-6) { names[i] = b; names[j] = a; again = true }
                }
            }
        }
        // slips are counted out from the keeper
        val cordon = fielders.indices.filter { names[it]?.name in slips }.sortedByDescending { abs(fielders[it].angle) }
        val called = Array(fielders.size) { if (fielders[it].fixed) fielders[it].name else names[it]?.name }
        cordon.forEachIndexed { k, i -> called[i] = slips[k] }
        // too many in one place: number the extras
        for (i in called.indices) if (called[i] == null) {
            val f = fielders[i]
            val base = (if (inCircle(f.x, f.y)) inner else outer).minByOrNull { gap(f, it) }!!.name
            var k = 2
            while ("$base $k" in called) k++
            called[i] = "$base $k"
        }
        return fielders.mapIndexed { i, f -> f.copy(name = called[i]!!) }
    }
}
