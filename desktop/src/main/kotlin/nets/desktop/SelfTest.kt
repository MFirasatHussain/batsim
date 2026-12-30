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

    // the Python version measured the boundary from the batter, so it is compared on that ground
    val old = Field.standard.copy(middle = 0.0, fielders = Field.standard.fielders.map { if (it.name == "Third man" || it.name == "Fine leg") it.copy(distance = 48.0) else it })
    var same = 0; var far = 0.0; n = 0
    for (l in File(dir, "ground.csv").readLines().drop(1)) {
        val c = l.split(','); val p = Ground.path(c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), c[3].toDouble(), 55.0, 0.0)
        if ((Ground.outcome(p, old).runs?.toString() ?: "W") == c[4]) same++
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

    fun rope(degrees: Double) = Ground.path(60.0, Math.toRadians(degrees), .5, .8, 55.0).last()
    say("boundary is measured from the middle of the pitch", listOf(0.0, 90.0, 180.0).all { a -> rope(a).let { abs(hypot(it.x, it.y - 10.06) - 55) < 3 } } && rope(0.0).y > 64 && rope(180.0).y > -48, "straight %.0f m, behind %.0f m from the bat".format(rope(0.0).y, -rope(180.0).y))
    say("every named spot is inside the rope", Positions.all.all { Field.standard.inside(it) == it } && Field.standard.fielders.all { Field.standard.inside(it) == it })

    // names follow where fielders stand, and are never shared
    say("standard field keeps its names", Field.standard.named() == Field.standard)
    fun moved(who: String, angle: Double, distance: Double) = Field.standard.fielders.indexOfFirst { it.name == who }.let { i -> Field.standard.copy(fielders = Field.standard.fielders.mapIndexed { j, g -> if (j == i) g.copy(angle = angle, distance = distance) else g }).named().fielders[i].name }
    val tries = listOf(Triple("Third man", -140.0 to 24.0, "Short third"), Triple("Fine leg", 138.0 to 24.0, "Short fine leg"), Triple("Cover", -52.0 to 45.0, "Deep cover"), Triple("Mid-off", -15.0 to 52.0, "Long-off"),
        Triple("Mid-on", 16.0 to 52.0, "Long-on"), Triple("Square leg", 88.0 to 40.0, "Deep square leg"), Triple("Point", -160.0 to 8.0, "First slip"), Triple("Point", -33.0 to 28.0, "Extra cover"), Triple("Midwicket", 78.0 to 4.0, "Short leg"))
    val wrong = tries.mapNotNull { (w, to, want) -> moved(w, to.first, to.second).let { if (it == want) null else "$w became $it, not $want" } }
    say("moved fielders get the right name, ${tries.size} moves", wrong.isEmpty(), wrong.joinToString())
    val rnd = java.util.Random(3); var shared = 0; var side = 0; var order = 0; var changed = 0; var numbered = 0
    val inside = Positions.name(List(40) { Fielder("x", it * 9.0 - 180, 20.0) }).map { it.name.substringBefore(" 2") }.toSet()
    val ball = Ground.path(18.0, .7, .5, .8, 55.0)
    repeat(20000) { k ->
        // every third field is bunched up in one spot
        val a = rnd.nextDouble() * 360 - 180; val r = 5 + rnd.nextDouble() * 45
        val raw = Field(55.0, Field.standard.fielders.map { if (it.fixed) it else if (k % 3 == 0) it.copy(angle = a + rnd.nextGaussian() * 6, distance = (r + rnd.nextGaussian() * 3).coerceIn(2.0, 54.0)) else it.copy(angle = rnd.nextDouble() * 360 - 180, distance = 2 + rnd.nextDouble() * 52) })
        val g = raw.named(); val names = g.fielders.map { it.name }
        if (names.toSet().size != 11 || names.count { it == "Keeper" } != 1 || names.count { it == "Bowler" } != 1) shared++
        if (g.fielders.any { !it.fixed && it.name.contains("Deep") && Positions.inCircle(it.x, it.y) || !it.fixed && it.name in inside && !Positions.inCircle(it.x, it.y) }) side++
        if (g.named() != g) order++
        if (k % 3 != 0 && names.any { it.last().isDigit() }) numbered++
        if (Ground.outcome(ball, raw).runs != Ground.outcome(ball, g).runs) changed++
    }
    say("20,000 random fields, no name used twice", shared == 0 && order == 0 && changed == 0, "$changed changed the runs, $numbered spread-out fields needed a number")
    say("no deep names inside the circle, or close ones outside", side == 0, "$side")

    // the fielding rules, the ready-made fields and spoken moves
    fun put(vararg to: Pair<String, String>) = Field.standard.copy(fielders = Field.standard.fielders.map { f -> to.firstOrNull { it.first == f.name }?.let { Positions.spot(it.second) } ?: f }).named()
    val leg3 = put("Square leg" to "Backward square", "Deep midwicket" to "Long leg"); val leg6 = put("Cover" to "Forward midwicket"); val out6 = put("Point" to "Deep point", "Cover" to "Deep cover", "Mid-off" to "Long-off")
    say("fielding rules", Rules.entries.map { it.excess(Field.standard) } == listOf(0, 1, 0) && Rules.entries.map { it.excess(leg3) } == listOf(1, 2, 1) && Rules.T20.excess(leg6) == 1 && Rules.TEST.excess(leg6) == 0 && Rules.T20.excess(out6) == 1 && Rules.POWERPLAY.excess(out6) == 4 && Rules.TEST.excess(out6) == 0,
        "standard ${Rules.entries.map { it.excess(Field.standard) }}, behind square ${Rules.entries.map { it.excess(leg3) }}, leg ${Rules.entries.map { it.excess(leg6) }}, out ${Rules.entries.map { it.excess(out6) }}")
    val plans = Bowling.entries.flatMap { b -> listOf(true, false).flatMap { l -> Plan.all(b, l) } }
    val poor = plans.filter { it.field.fielders.size != 11 || it.field.named() != it.field || it.rules.excess(it.field) != 0 }
    say("${plans.size} ready-made fields are legal and named right", poor.isEmpty(), poor.joinToString { p -> p.title + " " + p.rules.broken(p.field).joinToString { it.words } + " " + p.field.named().fielders.map { it.name } })
    fun walk(a: Field, b: Field) = a.fielders.indices.sumOf { hypot(a.fielders[it].x - b.fielders[it].x, a.fielders[it].y - b.fielders[it].y) }
    val walks = plans.flatMap { a -> plans.map { b -> Triple(a.field, b.field, b.field.walkedFrom(a.field)) } }
    say("fielders take short walks to a new field", walks.all { (a, b, w) -> w.fielders.toSet() == b.fielders.toSet() && a.fielders.indices.all { a.fielders[it].fixed == w.fielders[it].fixed } && walk(a, w) <= walk(a, b) + 1e-6 } && plans.all { it.field.walkedFrom(it.field) == it.field }, "${walks.size} changes, %.0f m walked instead of %.0f".format(walks.sumOf { walk(it.first, it.third) } / walks.size, walks.sumOf { walk(it.first, it.second) } / walks.size))
    val talk = listOf("Move third man to short third" to "Short third", "I want a fielder at gully please" to "Gully", "put cover at extra cover" to "Extra cover", "bring 3rd man in" to "Short third", "push mid on back" to "Long-on", "Bring deep mid-wicket in" to "Forward square leg|Midwicket 2|Forward midwicket",
        "mid off to long of" to "Long-off", "can I have a slip" to "First slip", "deep mid wicket to cow corner" to "Cow corner", "point to deep backward point" to "Deep backward point", "square lag to short fine leg" to "Short fine leg")
    val misheard = talk.filter { (s, want) -> Spoken.apply(Field.standard, Rules.T20, s)?.field?.fielders?.any { it.name in want.split('|') } != true }
    val refused = listOf("move the keeper to slip", "move cover to point", "what a shot", "don't move cover to extra cover", "move point to backward square and cover to long on", "gully to slip")
    val obeyed = refused.filter { Spoken.apply(Field.standard, Rules.T20, it)?.field != null }
    val illegal = Spoken.apply(Field.standard, Rules.POWERPLAY, "push cover back")
    say("spoken moves, ${talk.size} obeyed and ${refused.size + 1} refused", misheard.isEmpty() && obeyed.isEmpty() && illegal != null && illegal.field == null, (misheard.map { it.first } + obeyed).joinToString() + (illegal?.words ?: ""))
    if (bad > 0) { println("$bad failed"); System.exit(1) }
    println("all passed")
}
