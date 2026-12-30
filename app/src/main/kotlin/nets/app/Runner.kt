package nets.app

import android.content.Context
import android.net.Uri
import nets.core.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/** Ball finders the app can use. Add a trained one here and it appears on the start screen. */
object Finders { val all: List<() -> BallFinder> = listOf({ RuleFinder() }) }

/** One answered shot. [delay] is seconds from the hit to the answer on this phone. */
class Answer(val shot: Shot, val result: Prediction, val delay: Double)

class Report(val frames: Int, val cracks: Int, val answers: List<Answer>, val perFrame: Float, val slow: Float, val find: Float, val solve: Float, val busy: Double, val behind: Double, val decode: Double)

/**
 * Plays a saved video through the predictor at normal speed, as if it were the live camera.
 * One thread reads the video, a second one does the thinking, so the thinking time is measured on its own.
 */
class Runner(
    private val context: Context, private val uri: Uri, private val camera: Camera, private val joins: Map<Int, Double>,
    private val finder: BallFinder, private val field: () -> Field, private val listener: Listener,
) {
    /** All of these arrive on background threads. */
    interface Listener {
        fun picture(rgb: IntArray, frame: Int)
        fun answer(a: Answer)
        fun finished(r: Report)
        fun failed(message: String)
    }

    private class Item(val n: Int, val frame: Frame?, val sound: FloatArray, val end: Boolean = false)

    private val queue = ArrayBlockingQueue<Item>(6)
    private val pool = FramePool()
    @Volatile private var stop = false
    @Volatile private var decodeMs = 0.0
    private val reader = Thread({ read() }, "video")
    private val thinker = Thread({ think() }, "predict")

    fun start() { thinker.priority = Thread.MAX_PRIORITY; reader.start(); thinker.start() }
    fun cancel() { stop = true }

    private fun put(i: Item) { while (!stop) if (queue.offer(i, 50, TimeUnit.MILLISECONDS)) return }

    private fun read() {
        try {
            VideoSource(context, uri).use { video ->
                SoundSource(context, uri).use { sound ->
                    var last = -1; var spent = 0L; var pictures = 0
                    val t0 = System.nanoTime()
                    while (!stop) {
                        val f = pool.take()
                        val a = System.nanoTime()
                        val t = video.next(f)
                        spent += System.nanoTime() - a; pictures++
                        decodeMs = spent / 1e6 / pictures
                        if (t == null) { f.release(); break }
                        val n = (t * FPS).roundToInt()
                        if (n <= last) { f.release(); continue }              // two pictures for one slot
                        // a slot with no picture still has sound
                        while (last + 1 < n && !stop) { last++; put(Item(last, null, sound.at(last, video.startUs))) }
                        last = n
                        val s = sound.at(n, video.startUs)
                        val wait = t0 + n * 1_000_000_000L / FPS - System.nanoTime()
                        if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                        put(Item(n, f, s))
                    }
                }
            }
            put(Item(0, null, FloatArray(0), true))
        } catch (e: BadVideo) { fail(e.message!!) } catch (e: Exception) { android.util.Log.e("NetShot", "reading", e); fail("Couldn't read that video (${e.javaClass.simpleName}).") }
    }

    private fun fail(m: String) { if (!stop) { stop = true; listener.failed(m) } }

    private fun think() {
        try {
            val p = Predictor(finder, camera)
            val answers = ArrayList<Answer>()
            var free = 0.0; var worst = 0.0; var total = 0.0; var n = 0
            while (!stop) {
                val i = queue.poll(50, TimeUnit.MILLISECONDS) ?: continue
                if (i.end) {
                    val t = p.timing
                    listener.finished(Report(n, p.cracks, answers, Timing.at(t.frame, .5), Timing.at(t.frame, .99), Timing.at(t.find, .5), Timing.at(t.solve, .5), if (n == 0) 0.0 else total / (n / FPS.toDouble()), worst, decodeMs))
                    return
                }
                joins[i.n]?.let { p.reset(i.n); p.camera = Camera(it, leftHanded = camera.leftHanded) }
                val a = System.nanoTime()
                i.frame?.keep()                                                // so it can still be shown afterwards
                val s = p.push(i.frame, i.sound)
                val r = s?.let { Ground.play(it.flight, field(), camera.leftHanded) }
                val took = (System.nanoTime() - a) / 1e9
                // when this frame would have been finished with a live camera, counting any backlog
                val came = (i.n + 1) / FPS.toDouble()
                free = max(free, came) + took; worst = max(worst, free - came); total += took; n++
                if (s != null && r != null) { val w = Answer(s, r, free - s.hitFrame / FPS); answers += w; if (!stop) listener.answer(w) }
                i.frame?.let { f -> if (i.n % 2 == 0 && !stop) listener.picture(paint(f), i.n); f.release() }
            }
        } catch (e: Exception) { android.util.Log.e("NetShot", "predicting", e); fail("The predictor stopped (${e.javaClass.simpleName}).") }
    }

    private fun paint(f: Frame): IntArray {
        val h = f.half
        return IntArray(HW * HH) { val i = 3 * it; (255 shl 24) or ((h[i].toInt() and 255) shl 16) or ((h[i + 1].toInt() and 255) shl 8) or (h[i + 2].toInt() and 255) }
    }

    companion object {
        /** First picture of a video, for the setup screen. */
        fun firstPicture(context: Context, uri: Uri): Pair<IntArray, VideoFacts> = VideoSource(context, uri).use { v ->
            val f = FramePool().take()
            v.next(f) ?: throw BadVideo("That video is empty.")
            f.makeHalf()
            val h = f.half
            IntArray(HW * HH) { val i = 3 * it; (255 shl 24) or ((h[i].toInt() and 255) shl 16) or ((h[i + 1].toInt() and 255) shl 8) or (h[i + 2].toInt() and 255) } to VideoFacts(v.rate, v.seconds)
        }
    }
}

class VideoFacts(val rate: Int, val seconds: Double)
