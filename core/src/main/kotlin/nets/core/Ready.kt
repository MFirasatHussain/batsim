package nets.core

/** A standing person in full-size picture pixels: the row of the nose, the row of the ankles, and the column between the feet. */
data class Body(val nose: Double, val ankles: Double, val x: Double)

/**
 * Is this a view the predictor can work with? It was built for one set-up: phone upright and chest high,
 * the batter about 7 m away in the middle of the picture. Everything here is measured against that.
 */
object Ready {
    /** Share of a person's height between nose and ankles, and from the ankles down to the ground. */
    private const val SPAN = .87
    private const val BELOW = .04
    const val NEAR = 6.3
    const val FAR = 8.0

    /** Metres to the person, from how tall they look. Only right when they stand up straight. */
    fun distance(b: Body, tall: Double, lens: Double) = lens * SPAN * tall / (b.ankles - b.nose)

    /** Row where the feet meet the ground, which is a little under the ankles. */
    fun feet(b: Body) = b.ankles + (b.ankles - b.nose) * BELOW / SPAN

    /** What to change, in words for the screen, or null if the batter is in the right place. */
    fun problem(b: Body?, tall: Double, lens: Double, near: Double = NEAR, far: Double = FAR): String? {
        if (b == null || b.ankles - b.nose < 60) return "Can't see a batter from head to feet"
        val d = distance(b, tall, lens)
        return when {
            d < near -> "Too close, move the phone back"
            d > far -> "Too far, move the phone closer"
            b.x < 330 -> "Turn the phone left, so the batter is in the middle"
            b.x > 750 -> "Turn the phone right, so the batter is in the middle"
            feet(b) < 900 -> "Tilt the phone up a little"
            feet(b) > 1400 -> "Tilt the phone down a little"
            else -> null
        }
    }
}
