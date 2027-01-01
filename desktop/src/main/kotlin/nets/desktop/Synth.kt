package nets.desktop

import nets.core.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.Random
import java.util.concurrent.Executors
import kotlin.math.*

/**
 * Random balls with known answers, drawn over quiet stretches of real video with real bat sounds.
 *   SynthKt <folder made by prep.py> <out.csv> [--hits 5] [--misses 3] [--seed 1] [--threads 3] [--show folder]
 * The flight here is deliberately not the one the app assumes: its own drag, swerve, net and camera errors.
 */
private class Level(val name: String, val speed: ClosedFloatingPointRange<Double>, val bowl: ClosedFloatingPointRange<Double>, val shutter: ClosedFloatingPointRange<Double>,
                    val bats: ClosedFloatingPointRange<Double>, val every: Int, val slip: Double, val swerve: Double, val drag: Double, val bangs: Double, val dim: Double, val hiss: Double)

private val levels = listOf(
    Level("easy", 5.0..13.0, 36.0..46.0, .001..1.0 / 500, 0.0..0.5, 1, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0),
    Level("moderate", 6.0..20.0, 33.0..50.0, .001..1.0 / 250, 0.0..1.0, 1, 1.0, 1.5, .2, 0.0, .3, 1.0),
    Level("hard", 12.0..30.0, 27.0..58.0, 1.0 / 250..1.0 / 120, 0.5..1.0, 2, 2.5, 4.0, .3, .4, 1.0, 2.0))

private class Back(dir: File, val id: Int, val frames: Int, val leftHanded: Boolean, val horizon: Double, val centre: Double) {
    val y = Array(frames) { ByteArray(W * H) }; val u = Array(frames) { ByteArray(W * H / 4) }; val v = Array(frames) { ByteArray(W * H / 4) }
    val sound = floats(File(dir, "bg$id.f32"))
    init { RandomAccessFile(File(dir, "bg$id.yuv"), "r").use { f -> for (i in 0 until frames) { f.readFully(y[i]); f.readFully(u[i]); f.readFully(v[i]) } } }
}

private fun floats(f: File): FloatArray { val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer(); return FloatArray(b.remaining()).also { b.get(it) } }
private fun Random.within(r: ClosedFloatingPointRange<Double>) = r.start + nextDouble() * (r.endInclusive - r.start)

private const val STEP = 1.0 / 1920  // a 32nd of a frame
private const val SUB = 32
private const val SNIP = 5760

/** [Level.bowl] is frames from first coming into view (about 1.3 m away) to the bat; 33 to 48 in the real videos. */
/** One ball from hand to net. Positions every 32nd of a frame, from frame 0; NaN when it can't be seen. */
private class Ball(val level: Level, val back: Back, val hit: Boolean, r: Random) {
    val app = Camera(back.horizon, back.centre, leftHanded = back.leftHanded)
    val cam = app.copy(horizon = back.horizon + level.slip * 4 * r.nextGaussian(), centre = back.centre + level.slip * 4 * r.nextGaussian(),
        lens = app.lens * (1 + .01 * level.slip * r.nextGaussian()), height = app.height + .02 * level.slip * r.nextGaussian())
    val drag = .01369 * (1 + level.drag * (2 * r.nextDouble() - 1))
    private val at = app.batter + .15 * level.slip * r.nextGaussian()
    private val left = app.netLeft + .08 * level.slip * r.nextGaussian(); private val right = app.netRight + .08 * level.slip * r.nextGaussian()
    val release = 76 + r.nextDouble() * 6
    val contact: Double
    val thud: Double
    val truth: DoubleArray
    val total: Int
    /** What the camera gets to see between bat and net: whole frames with the ball in view, and how far it moves on screen. */
    fun view(every: Int): Pair<Int, Double> {
        val end = if (thud > 0) thud else total.toDouble(); var k = 0; var far = 0.0; val o = DoubleArray(3); var x = 0.0; var y = 0.0
        for (n in ceil(contact).toInt() until min(end.toInt() + 1, total)) { val a = path[n * SUB]; if (a[0].isNaN()) continue; cam.see(a[0], a[1], a[2], o, 0); if (o[1] < TOP || o[1] > BOTTOM || o[0] !in 0.0..W.toDouble()) continue
            if (k++ == 0) { x = o[0]; y = o[1] } else far = max(far, hypot(o[0] - x, o[1] - y)) }
        return k / every to far
    }
    val path: Array<DoubleArray>
    init {
        // bowled from beside the phone, aimed to reach the batter at a playable height, full or off one bounce
        val x0 = (if (r.nextBoolean()) 1 else -1) * (.45 + .35 * r.nextDouble()); val z0 = 1.6 + .5 * r.nextDouble(); val y0 = .5
        val tx = .45 * (2 * r.nextDouble() - 1); val tz = .35 + .75 * r.nextDouble(); val want = r.within(level.bowl); var vy = 8.0
        var best = doubleArrayOf(0.0, 0.0, 0.0); var bd = 1e9; var when_ = 0.0
        for (turn in 0 until 5) {
            bd = 1e9; var seen = 0.0
            for (i in 0..120) {
                val up = -6 + i * .1; val s = doubleArrayOf(x0, y0, z0, vy * (tx - x0) / (at - y0), vy, up); var t = 0.0; var b = 0; var from = 0.0
                while (s[1] < at && t < 2) { if (step(s, 0.0, 1.0)) b++; t += STEP; if (s[1] < 1.3) from = t }
                if (abs(s[2] - tz) < bd && b <= 1) { bd = abs(s[2] - tz); best = doubleArrayOf(vy * (tx - x0) / (at - y0), vy, up); when_ = t; seen = (t - from) * 60 }
            }
            if (turn < 4) vy *= seen / want
        }
        contact = release + when_ * 60
        val speed = r.within(level.speed); val az = r.nextDouble() * 2 * PI; val up = Math.toRadians(-20 + 65 * r.nextDouble())
        total = contact.toInt() + 78
        path = Array(total * SUB) { doubleArrayOf(Double.NaN, 0.0, 0.0) }
        val s = doubleArrayOf(x0, y0, z0, best[0], best[1], best[2]); var struck = false; var held = false; var bang = -1.0; var t0 = doubleArrayOf()
        val side = level.swerve * (2 * r.nextDouble() - 1)
        for (i in (release * SUB).toInt() until path.size) {
            if (!struck && s[1] >= at) { struck = true
                if (hit) { s[3] = speed * cos(up) * sin(az); s[4] = -speed * cos(up) * cos(az); s[5] = speed * sin(up) }
                t0 = s.copyOf() }
            step(s, if (struck && !held) side else 0.0, if (held) .6 else 1.0)
            if (struck && !held && (s[0] < -left || s[0] > right || s[2] > app.roof || s[1] > at + 1.6)) { held = true; bang = i / SUB.toDouble(); for (k in 3..5) s[k] *= .08 }
            if (held) { s[3] *= .99; s[4] *= .99; s[0] = s[0].coerceIn(-left - .1, right + .1) }
            val body = s[1] > at + .05 && abs(s[0]) < .22 && s[2] < 1.75                      // hidden behind the batter
            if (s[1] > .25 && !body) path[i] = doubleArrayOf(s[0], s[1], s[2])
        }
        thud = bang; truth = t0
    }
    /** Moves the ball on by a 32nd of a frame. True if it bounced. */
    private fun step(s: DoubleArray, side: Double, pull: Double): Boolean {
        val v = sqrt(s[3] * s[3] + s[4] * s[4] + s[5] * s[5]); val k = drag * v; val h = max(.1, hypot(s[3], s[4]))
        val ax = -k * s[3] - side * s[4] / h; val ay = -k * s[4] + side * s[3] / h
        s[3] += ax * STEP; s[4] += ay * STEP; s[5] += (-k * s[5] - 9.81 * pull) * STEP
        for (i in 0..2) s[i] += s[i + 3] * STEP
        if (s[2] < .0335 && s[5] < 0) { s[2] = .0335; s[3] *= .8; s[4] *= .8; s[5] *= -.6; return s[5] > .5 }
        return false
    }
}

/** Draws the ball as the camera would: light gathered for as long as the shutter is open, soft edges, lit from above. */
private fun draw(f: Frame, b: Ball, n: Int, open: Double, c: DoubleArray, r: Random) {
    val m = max(1, (open * 60 * SUB).roundToInt()); val o = DoubleArray(3); val p = ArrayList<DoubleArray>()
    for (i in 0 until m) { val a = b.path.getOrNull(n * SUB + i) ?: continue; if (a[0].isNaN()) continue; b.cam.see(a[0], a[1], a[2], o, 0); if (o[2] in 1.0..400.0) p += o.copyOf() }
    if (p.isEmpty()) return
    val x0 = max(0, p.minOf { it[0] - it[2] / 2 }.toInt() - 2) and 1.inv(); val x1 = min(W - 1, p.maxOf { it[0] + it[2] / 2 }.toInt() + 2) or 1
    val y0 = max(0, p.minOf { it[1] - it[2] / 2 }.toInt() - 2) and 1.inv(); val y1 = min(H - 1, p.maxOf { it[1] + it[2] / 2 }.toInt() + 2) or 1
    if (x1 <= x0 || y1 <= y0) return
    val w = x1 - x0 + 1; val cu = DoubleArray((w / 2 + 1) * ((y1 - y0) / 2 + 2)); 
    for (y in y0..y1) for (x in x0..x1) {
        var a = 0.0; var l = 0.0
        for (q in p) { val rad = q[2] / 2; val dx = x - q[0]; val dy = y - q[1]; val k = ((rad - hypot(dx, dy)) / 1.5 + .5).coerceIn(0.0, 1.0); a += k; l += k * (.92 - .22 * dy / rad) }
        if (a == 0.0) continue
        val light = l / a; a /= m
        val i = y * W + x; val ny = 16 + .859 * (.2126 * c[0] + .7152 * c[1] + .0722 * c[2]) * light
        f.y[i] = ((f.y[i].toInt() and 255) * (1 - a) + a * ny + r.nextGaussian() * 1.5 * a).roundToInt().coerceIn(0, 255).toByte()
        cu[(y - y0) / 2 * (w / 2 + 1) + (x - x0) / 2] += a / 4
    }
    val lum = .2126 * c[0] + .7152 * c[1] + .0722 * c[2]; val nu = 128 + .879 * (c[2] - lum) / 1.8556; val nv = 128 + .879 * (c[0] - lum) / 1.5748
    for (y in y0 / 2..y1 / 2) for (x in x0 / 2..x1 / 2) {
        val a = cu[(y - y0 / 2) * (w / 2 + 1) + x - x0 / 2]; if (a == 0.0) continue; val i = y * W / 2 + x
        f.u[i] = ((f.u[i].toInt() and 255) * (1 - a) + a * nu).roundToInt().toByte(); f.v[i] = ((f.v[i].toInt() and 255) * (1 - a) + a * nv).roundToInt().toByte()
    }
}

private fun mix(s: FloatArray, from: FloatArray, k: Int, at: Double) { val o = (at * HOP).toInt(); for (i in 0 until SNIP) if (o + i in s.indices) s[o + i] += from[k * SNIP + i] }

fun main(args: Array<String>) {
    fun opt(n: String, d: Int) = args.indexOf(n).let { if (it >= 0) args[it + 1].toInt() else d }
    val dir = File(args[0]); val bats = floats(File(dir, "bat.f32")); val thuds = floats(File(dir, "thud.f32"))
    val nb = bats.size / SNIP; val nt = thuds.size / SNIP; val hits = opt("--hits", 5); val misses = opt("--misses", 3); val seed = opt("--seed", 1)
    val show = args.indexOf("--show").let { if (it >= 0) File(args[it + 1]) else null }
    val trace = "--trace" in args
    val only = args.indexOf("--behind") >= 0
    val out = java.util.Collections.synchronizedList(ArrayList<String>()); val work = Executors.newFixedThreadPool(opt("--threads", 3)); val t0 = System.nanoTime()
    val jobs = File(dir, "bg.csv").readLines().map { it.split(',') }.map { q -> work.submit {
        val back = Back(dir, q[0].toInt(), q[1].toInt(), q[2] == "L", q[3].toDouble(), q[4].toDouble()); val pool = FramePool()
        for ((li, lv) in levels.withIndex()) for (i in 0 until hits + misses) {
            val r = Random(seed * 1_000_003L + back.id * 1009L + li * 101L + i); val b = Ball(lv, back, i < hits, r)
            if (only && (!b.hit || b.truth[4] < .8 * hypot(b.truth[3], b.truth[4]))) continue
            val open = r.within(min(lv.shutter.start, lv.shutter.endInclusive)..max(lv.shutter.start, lv.shutter.endInclusive)); val g = r.nextDouble()
            // from a ball in shade to one in full sun; the hard ones are nearer white or duller
            val shade = doubleArrayOf(160.0, 215.0, 85.0); val sun = doubleArrayOf(235.0, 235.0, 165.0)
            val pale = doubleArrayOf(250.0, 250.0, 210.0); val dull = doubleArrayOf(150.0, 160.0, 105.0); val to = if (r.nextBoolean()) pale else dull; val d = lv.dim * r.nextDouble()
            val c = DoubleArray(3) { val a = shade[it] + g * (sun[it] - shade[it]); a + d * (to[it] - a) }
            val sound = FloatArray(b.total * HOP) { (back.sound[it % back.sound.size] * lv.hiss).toFloat() }
            val lag = 1.2                                                                   // sound takes a moment to get to the phone
            if (b.hit) mix(sound, bats, (r.within(lv.bats) * (nb - 1)).roundToInt(), b.contact + lag)
            else if (b.thud > 0) mix(sound, thuds, r.nextInt(nt), b.thud + lag)
            if (r.nextDouble() < lv.bangs) mix(sound, bats, r.nextInt(nb), 60 + r.nextDouble() * (b.total - 70))
            val app = Predictor(RuleFinder(), b.app); val say = ArrayList<String>(); if (trace) app.watch { say += it }; val slice = FloatArray(HOP); var s: Shot? = null; var extra = 0; val odd = r.nextInt(2)
            for (n in 0 until b.total) {
                System.arraycopy(sound, n * HOP, slice, 0, HOP)
                if (n % lv.every != odd % lv.every) { app.push(null, slice); continue }
                val k = (n % (2 * back.frames - 2)).let { if (it < back.frames) it else 2 * back.frames - 2 - it }       // forwards, then backwards, so it never jumps
                val f = pool.take(); back.y[k].copyInto(f.y); back.u[k].copyInto(f.u); back.v[k].copyInto(f.v)
                draw(f, b, n, open, c, r)
                if (show != null && i < 2 && back.id % 4 == 1 && n - b.contact.toInt() in -24..10 step 2) File(show, "${lv.name}_${back.id}_${i}.yuv").appendBytes(f.y + f.u + f.v)
                val a = app.push(f, slice)
                if (a != null) { if (s == null) s = a else extra++ }
            }
            if (trace && b.hit) { val o = DoubleArray(3)
                println("== ${lv.name} ${back.id} $i contact %.1f stop %.1f\n  true ".format(b.contact, b.thud) + (b.contact.toInt() - 3..b.contact.toInt() + 24).joinToString(" ") { n -> val a = b.path[n * SUB]; if (a[0].isNaN()) "${n - b.contact.toInt() + 17}:-" else { b.cam.see(a[0], a[1], a[2], o, 0); "%d:%.0f,%.0f/%.0f".format(n - b.contact.toInt() + 17, o[0], o[1], o[2]) } } +
                    "\n  " + say.joinToString("\n  ") + "\n  used " + s?.track?.joinToString(" ") { "%.0f:%.0f,%.0f/%.1f".format(it.t, it.x, it.y, it.width) }) }
            val real = Ground.play(Flight(b.truth, Array(6) { DoubleArray(6) }), Field.standard, back.leftHanded); val p = s?.let { Ground.play(it.flight, Field.standard, back.leftHanded) }
            fun o(x: Prediction?) = if (x == null) "" else String.format(Locale.US, "%.1f,%.1f,%.1f,%s,%s", x.angle, x.speedKmh, x.lift, x.outcome.runs?.toString() ?: "W", x.region)
            val blank = ",,,,"
            out += "${lv.name},${if (b.hit) "hit" else "miss"},${back.id},$i," + String.format(Locale.US, "%.2f,%.1f,", b.contact, b.contact - b.release) + o(real) + "," + (if (p == null) blank else o(p)) +
                "," + (if (s == null) ",,," else String.format(Locale.US, "%.2f,%d,%.2f,%d", s.hitFrame, s.track.size, p!!.agree, s.answeredAt - s.hitFrame.toInt())) + ",$extra,${app.cracks},${app.ignored}," + b.view(lv.every).let { "${it.first},${it.second.toInt()}" }
        }
    } }
    jobs.forEach { it.get() }; work.shutdown()
    File(args[1]).writeText("level,kind,back,i,contact,bowl_frames,t_angle,t_speed,t_lift,t_runs,t_region,angle,speed,lift,runs,region,heard_at,points,agree,wait,extra,cracks,ignored,view_frames,view_px\n" + out.sorted().joinToString("\n"))
    println("${out.size} balls in ${(System.nanoTime() - t0) / 1_000_000_000} s")
}
