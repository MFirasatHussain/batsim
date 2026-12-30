package nets.desktop

import nets.core.*
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** Checks the maths against answers worked out separately in Python. Run: SelfTestKt <testdata folder> */
fun main(args: Array<String>) {
    val dir = args.getOrElse(0) { "testdata" }
    var bad = 0
    fun say(name: String, ok: Boolean, note: String = "") { println((if (ok) "ok    " else "FAIL  ") + name + (if (note.isEmpty()) "" else "  ($note)")); if (!ok) bad++ }

    var worst = 0.0; var n = 0
    for (l in File(dir, "flights.csv").readLines().drop(1)) {
        val c = l.split(';')
        val pts = c[4].split(' ').map { p -> p.split(',').map { if (it == "nan") Double.NaN else it.toDouble() }.let { Seen(it[0], it[1], it[2], it[3]) } }
        val net = if (c[3].toInt() > 0) NetHit(c[2].toDouble(), c[3].toInt()) else null
        val f = Physics.solve(pts, net, Camera(c[1].toDouble())); val want = c[5].split(' ').map { it.toDouble() }
        val d = sqrt((3..5).sumOf { (f.p[it] - want[it]) * (f.p[it] - want[it]) })
        if (d > .3) println("      shot ${c[0]}: ${f.p.map { "%.2f".format(it) }} vs $want")
        worst = maxOf(worst, d); n++
    }
    say("flight fit, $n shots", worst < .3, "largest speed difference %.3f m/s".format(worst))

    var same = 0; var far = 0.0; n = 0
    for (l in File(dir, "ground.csv").readLines().drop(1)) {
        val c = l.split(','); val p = Ground.path(c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), c[3].toDouble(), 55.0)
        if ((Ground.outcome(p, Field.standard).runs?.toString() ?: "W") == c[4]) same++
        val e = Ground.landing(p); far = maxOf(far, hypot(e.x - c[5].toDouble(), e.y - c[6].toDouble())); n++
    }
    say("runs and landing spot, $n random shots", same == n && far < .001, "$same same result, landing within %.5f m".format(far))

    // a ball flown by hand and seen through the camera must come back out of the fit
    val cam = Camera(852.0); val truth = doubleArrayOf(.1, 6.7, .9, -9.0, -7.0, 5.0); val ts = DoubleArray(11) { it / 60.0 }; val o = DoubleArray(33); val s = DoubleArray(3)
    Physics.fly(truth, ts, o)
    val seen = List(11) { cam.see(o[3 * it], o[3 * it + 1], o[3 * it + 2], s, 0); Seen(it.toDouble(), s[0], s[1], s[2] * 1.04) }
    val f = Physics.solve(seen, null, cam)
    say("made-up shot comes back out", (3..5).all { abs(f.p[it] - truth[it]) < 1.5 }, "speed " + f.p.drop(3).joinToString { "%.1f".format(it) } + " from -9.0, -7.0, 5.0")

    fun flip(g: Flight) = Flight(DoubleArray(6) { if (it % 3 == 0) -g.p[it] else g.p[it] }, Array(6) { i -> DoubleArray(6) { j -> if ((i % 3 == 0) != (j % 3 == 0)) -g.cov[i][j] else g.cov[i][j] } })
    val lefty = Ground.play(f, Field.standard); val righty = Ground.play(flip(f), Field.standard, false)
    say("right-hander's mirrored shot gives the same answer", abs(lefty.angle - righty.angle) < 1e-9 && lefty.outcome.runs == righty.outcome.runs && lefty.region == righty.region, "${lefty.region} and ${righty.region}")

    // a 1.75 m person stood at a known distance must be measured there, and only a sensible view may pass
    fun stood(d: Double, x: Double = 540.0, feet: Double = 1090.0) = (1333 * 1.75 / d).let { Body(feet - .91 * it, feet - .04 * it, x) }
    val gone = Ready.distance(stood(7.0), 1.75, 1333.0)
    say("distance from height", abs(gone - 7) < .01 && abs(Ready.feet(stood(7.0)) - 1090) < .5, "%.2f m, stood at 7".format(gone))
    fun ok(b: Body?) = Ready.problem(b, 1.75, 1333.0) == null
    say("only a good view is ready", ok(stood(7.0)) && !ok(null) && !ok(stood(4.0)) && !ok(stood(12.0)) && !ok(stood(7.0, 150.0)) && !ok(stood(7.0, 900.0)) && !ok(stood(7.0, 540.0, 1600.0)))

    val up = Camera.fromFeet(1125.0)
    say("feet row gives the horizon", abs(up.horizon - 887) < 12, "%.0f, typed in as 887".format(up.horizon))
    val ear = Ear(); val quiet = java.util.Random(1); var heard = 0
    repeat(120) { k -> heard += ear.push(FloatArray(HOP) { i -> (quiet.nextGaussian() * .0005 + if (k == 90 && i in 100..200) quiet.nextGaussian() * .3 else 0.0).toFloat() }).size }
    say("one bang in quiet sound is heard once", heard == 1, "$heard")
    if (bad > 0) { println("$bad failed"); System.exit(1) }
    println("all passed")
}
