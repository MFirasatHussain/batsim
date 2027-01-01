package nets.desktop

import nets.core.*
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Runs the same core as the phone app over a video on a computer.
 *   desktop <video> --feet <row of the batter's feet>      any 60 fps upright 1080x1920 video
 *   desktop <video> --reel <reel_setup.csv> [--check <expected.csv>]
 * --mirror flips the picture and treats the batter as right-handed; the answers should stay the same.
 * --part 288-576 runs only those frames, so a long video can be split between several copies.
 * --rate 30 reads a 30 fps video the way the phone does, with every second picture missing.
 * --right means the batter really is right-handed (no flipping).
 * Needs ffmpeg. Prints one line per shot; --check compares with the Python version.
 */
fun main(args: Array<String>) {
    fun opt(n: String) = args.indexOf(n).let { if (it >= 0) args[it + 1] else null }
    val video = args[0]
    val joins = opt("--reel")?.let { f -> Camera.joins(File(f).readLines(), "--right" !in args) }.orEmpty()
    val cam = opt("--feet")?.let { Camera.fromFeet(it.toDouble()).copy(leftHanded = "--right" !in args) } ?: joins[0] ?: Camera(852.0)
    val mirror = "--mirror" in args
    fun turned(c: Camera) = if (mirror) c.copy(centre = W - c.centre, netLeft = c.netRight, netRight = c.netLeft, leftHanded = false) else c
    val pre = Predictor(RuleFinder(), turned(cam), opt("--rest")?.toInt() ?: 180)
    val part = opt("--part")?.split('-')?.map { it.toInt() } ?: listOf(0, Int.MAX_VALUE)
    val from = part[0]
    // --seek jumps straight to the part, which is only exact if every clip was cut and joined cleanly; otherwise it reads up to it
    val jump = "--seek" in args && from > 0
    val seek = if (jump) arrayOf("-ss", "%.6f".format(Locale.US, from / 60.0)) else emptyArray()
    val skip = if (jump) 0 else from
    val half = opt("--rate") == "30"                                                        // every second picture never comes, as the phone sees a 30 fps video
    /** ffmpeg sends the raw data over a local socket: Windows pipes are many times slower. */
    fun read(vararg a: String): DataInputStream {
        val door = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
        val p = ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", *seek, "-i", video, *a, "tcp://127.0.0.1:${door.localPort}").inheritIO().start()
        door.soTimeout = 1000
        while (true) try { return DataInputStream(BufferedInputStream(door.accept().also { door.close() }.getInputStream(), 1 shl 20)) }
        catch (e: java.net.SocketTimeoutException) { check(p.isAlive) { "ffmpeg could not read $video" } }
    }
    val vid = read("-an", "-vf", (if (half) "fps=30" else "fps=60") + ",trim=start_frame=$skip,setpts=PTS-STARTPTS" + if (mirror) ",hflip" else "", "-pix_fmt", "yuv420p", "-f", "rawvideo")
    val snd = read("-vn", "-af", "aresample=48000,atrim=start_sample=${skip * 800L},asetpts=PTS-STARTPTS", "-ac", "1", "-ar", "48000", "-f", "s16le")
    val pool = FramePool(); val raw = ByteArray(HOP * 2); val sound = FloatArray(HOP)
    val shots = ArrayList<Pair<Shot, Prediction>>(); val took = ArrayList<Double>()
    if ("--points" in args) pre.watch { println("     [$from] $it") }
    var n = 0
    val spots = opt("--spots")?.let { File(it).printWriter() }      // everything that could be the ball, frame by frame, for working out rules
    val watch = RuleFinder(); val stills = ArrayDeque<ByteArray>(); var ready: Any? = null; var since = 0
    while (n + from < part[1]) {
        val blank = half && n % 2 == 1
        val f = pool.take()
        if (!blank) try { vid.readFully(f.y); vid.readFully(f.u); vid.readFully(f.v) } catch (e: EOFException) { break }
        raw.fill(0)
        var got = 0
        while (got < raw.size) { val r = snd.read(raw, got, raw.size - got); if (r < 0) break; got += r }
        for (i in sound.indices) sound[i] = ((raw[2 * i].toInt() and 255) or (raw[2 * i + 1].toInt() shl 8)) / 32768f
        joins[n + from]?.let { pre.reset(n); pre.camera = turned(it); stills.clear(); ready = null; since = n }
        val t0 = System.nanoTime()
        val s = pre.push(if (blank) { f.release(); null } else f, sound)
        val p = s?.let { Ground.play(it.flight, Field.standard, pre.camera.leftHanded) }
        took += (System.nanoTime() - t0) / 1e9
        if (spots != null && !blank) {
            if ((n - since) % 6 == 0) {
                stills.addLast(f.half.copyOf()); if (stills.size > 9) stills.removeFirst()
                if (stills.size >= 5) ready = watch.prepare(middle(stills))
            }
            ready?.let { r -> watch.find(f, r).forEach { spots.println("${n + from},%.1f,%.1f,%.0f,%.1f,%.1f,%.1f,%.0f".format(Locale.US, it.x, it.y, it.area, it.minor, it.major, it.strength, it.hue)) } }
        }
        if (s != null && p != null) {
            if ("--points" in args) println("     score %.1f  since bowled %s  ".format(s.score, s.sinceBowled?.toInt()) + s.track.joinToString(" ") { "%d:%.1f,%.1f/%.2f".format(Locale.US, it.t.toInt(), it.x, it.y, it.width) } + "  after " + s.after.joinToString(" ") { "%d:%.1f,%.1f/%.2f".format(Locale.US, it.t.toInt(), it.x, it.y, it.width) } + "  hit %.2f".format(Locale.US, s.hitFrame))
            shots += s to p
            println(String.format(Locale.US, "%3d  %6.2fs  %-3s %5.0f km/h  %6.1f deg  lift %5.1f  %-17s lands %4.1f m  (%d points, answered %.2f s after)",
                shots.size, (s.hitFrame + from) / 60, p.outcome.runs?.toString() ?: "OUT", p.speedKmh, p.angle, p.lift, p.region, p.carry, s.track.size, (s.answeredAt - s.hitFrame) / 60))
        }
        n++
    }
    spots?.close()
    var free = 0.0; var worst = 0.0; val wait = ArrayList<Double>(); var k = 0
    took.forEachIndexed { i, d ->
        free = max(free, (i + 1) / 60.0) + d; worst = max(worst, free - (i + 1) / 60.0)
        while (k < shots.size && shots[k].first.answeredAt == i) wait += free - shots[k++].first.hitFrame / 60
    }
    wait.sort()
    println("$n frames, ${pre.cracks} cracks heard, ${pre.ignored} ignored, ${shots.size} shots")
    println(String.format(Locale.US, "per frame: middle %.1f ms, slowest 1%% %.1f ms | per search %.1f ms | per flight fit %.1f ms | busy %.0f%%",
        Timing.at(pre.timing.frame, .5), Timing.at(pre.timing.frame, .99), Timing.at(pre.timing.find, .5), Timing.at(pre.timing.solve, .5), took.sum() / (n / 60.0) * 100))
    if (wait.isNotEmpty()) println(String.format(Locale.US, "hit to answer: middle %.2f s, longest %.2f s, most it fell behind %.2f s", wait[wait.size / 2], wait.last(), worst))
    opt("--check")?.let { f ->
        var ok = 0; val rows = File(f).readLines().drop(1).map { it.split(',') }
        for (r in rows) {
            val m = shots.firstOrNull { abs(it.first.hitFrame - r[1].toDouble()) < 3 }
            if (m == null) { println("shot ${r[0]}: MISSED"); continue }
            val p = m.second; val turn = abs((p.angle - r[2].toDouble() + 540) % 360 - 180); val res = p.outcome.runs?.toString() ?: "W"
            val same = turn < 5 && abs(p.speedKmh - r[3].toDouble()) < 4
            if (same) ok++ else println(String.format(Locale.US, "shot %s: angle %.0f vs %s, speed %.0f vs %s, result %s vs %s, points %d vs %s", r[0], p.angle, r[2], p.speedKmh, r[3], res, r[5], m.first.track.size, r[6]))
        }
        println("$ok of ${rows.size} match the Python version; ${shots.size - rows.size} extra")
        if (ok < rows.size * .9 || shots.size != rows.size) System.exit(1)
    }
}

private fun middle(l: Collection<ByteArray>): ByteArray {
    val a = l.toList(); val k = a.size
    val out = ByteArray(a[0].size)
    java.util.stream.IntStream.range(0, 16).parallel().forEach { c ->
        val v = IntArray(k)
        for (i in out.size * c / 16 until out.size * (c + 1) / 16) { for (j in 0 until k) v[j] = a[j][i].toInt() and 255; v.sort(); out[i] = v[k / 2].toByte() }
    }
    return out
}
