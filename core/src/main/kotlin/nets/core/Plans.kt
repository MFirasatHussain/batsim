package nets.core

/** Who is bowling. [spin] bowlers turn the ball; [away] says whether it goes away from a batter of the given hand. */
enum class Bowling(val title: String, val spin: Boolean) {
    FAST_RIGHT("Right-arm fast", false), FAST_LEFT("Left-arm fast", false), OFF_SPIN("Off spin", true), LEG_SPIN("Leg spin", true), LEFT_SPIN("Left-arm spin", true);

    /** For spin, the ball turns away. For pace, the ball is angled across, which brings the slips in. */
    fun away(leftHanded: Boolean) = when (this) { FAST_RIGHT, OFF_SPIN -> leftHanded; else -> !leftHanded }
}

/** A ready-made field. */
class Plan(val title: String, val about: String, val rules: Rules, names: String) {
    val field = Field(Field.standard.boundary, Field.standard.fielders.filter { it.fixed } + names.split(", ").map { Positions.spot(it) })

    companion object {
        /** The spin fields follow crictoday.com's guides for off and leg spinners, except the midwicket in the last one. The pace fields are common practice, not taken from one source. */
        fun all(b: Bowling, leftHanded: Boolean): List<Plan> {
            val away = b.away(leftHanded)
            return if (!b.spin) listOf(
                if (away) Plan("New ball", "Three slips and a gully for the edge", Rules.POWERPLAY, "First slip, Second slip, Third slip, Gully, Cover, Mid-off, Mid-on, Midwicket, Fine leg")
                else Plan("New ball", "Two slips and a gully for the edge", Rules.POWERPLAY, "First slip, Second slip, Gully, Point, Cover, Mid-off, Mid-on, Midwicket, Fine leg"),
                Plan("Powerplay", "One slip, two on the rope", Rules.POWERPLAY, "First slip, Point, Cover, Mid-off, Mid-on, Midwicket, Square leg, Third man, Fine leg"),
                Plan("Middle overs", "Four on the rope, singles on offer", Rules.T20, "Third man, Backward point, Cover, Deep cover, Mid-off, Mid-on, Midwicket, Deep square leg, Fine leg"),
                Plan("Death overs", "Five on the rope for yorkers", Rules.T20, "Short third, Point, Cover, Deep cover, Long-off, Long-on, Deep midwicket, Deep square leg, Short fine leg"),
                Plan("Short ball", "Catchers for the pull and the fend", Rules.T20, "First slip, Gully, Point, Cover, Mid-off, Mid-on, Short leg, Deep square leg, Fine leg"))
            else listOf(
                if (away) Plan("Powerplay", "Slip in for the ball turning away", Rules.POWERPLAY, "First slip, Backward point, Point, Cover, Mid-off, Short fine leg, Square leg, Deep midwicket, Long-on")
                else Plan("Powerplay", "Leg side covered for the ball turning in", Rules.POWERPLAY, "Short third, Backward point, Point, Cover, Mid-off, Short fine leg, Square leg, Deep midwicket, Long-on"),
                if (away) Plan("Middle overs", "Slip, with four on the rope", Rules.T20, "First slip, Short third, Point, Cover, Deep cover, Mid-off, Long-on, Deep midwicket, Deep square leg")
                else Plan("Middle overs", "Four on the rope", Rules.T20, "Short third, Point, Cover, Deep cover, Mid-off, Midwicket, Long-on, Deep midwicket, Deep square leg"),
                Plan("Death overs", "Five on the rope", Rules.T20, "Short third, Point, Cover, Deep cover, Long-off, Long-on, Deep midwicket, Deep square leg, Short fine leg"),
                if (away) Plan("Attack", "Slip, silly point and short leg", Rules.TEST, "First slip, Silly point, Short leg, Backward point, Cover point, Short third, Mid-off, Mid-on, Deep square leg")
                else Plan("Attack", "Slip, leg slip and short leg", Rules.TEST, "First slip, Leg slip, Short leg, Point, Cover, Mid-off, Mid-on, Midwicket, Deep square leg"))
        }
    }
}
