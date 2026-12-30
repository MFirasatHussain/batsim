package nets.core

import kotlin.math.abs

/**
 * Where fielders may stand when the ball is bowled, from clause 28 of the ICC playing conditions.
 * [out] is the most allowed outside the 30-yard circle, [leg] the most on the leg side; null means no limit.
 */
enum class Rules(val title: String, val out: Int?, val leg: Int?) {
    T20("T20", 5, 5), POWERPLAY("Powerplay", 2, 5), TEST("Test match", null, null);

    /** One broken rule: what to tell the captain, by how many players, and which ones are involved. */
    class Broken(val words: String, val over: Int, val who: Set<String>)

    fun broken(field: Field): List<Broken> {
        val f = field.fielders.filter { !it.fixed }
        val list = ArrayList<Broken>()
        fun most(n: Int?, who: List<Fielder>, words: String) { if (n != null && who.size > n) list += Broken(words, who.size - n, who.map { it.name }.toSet()) }
        most(2, f.filter { it.x > 0 && it.y < CREASE }, "Only 2 fielders can be behind square on the leg side")
        most(leg, f.filter { it.x > 0 }, "Only $leg fielders can be on the leg side")
        most(out, f.filter { !Positions.inCircle(it.x, it.y) }, "Only $out fielders can be outside the circle")
        most(0, f.filter { abs(it.x) < PITCH_HALF && it.y in 0.0..Positions.PITCH }, "Fielders can't stand on the pitch")
        return list
    }

    /** How far a field is from legal; 0 is legal. */
    fun excess(field: Field) = broken(field).sumOf { it.over }

    companion object {
        /** The ground is measured from where the bat meets the ball, which is about on the popping crease. */
        private const val CREASE = .3
        private const val PITCH_HALF = 1.53
    }
}
