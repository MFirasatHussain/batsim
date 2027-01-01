package nets.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.DataSpace
import android.hardware.camera2.*
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import nets.core.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** The microphone. Keeps the last few seconds and knows when each sample was heard, on System.nanoTime. */
@SuppressLint("MissingPermission")
class Mic(private val also: (ShortArray, Long) -> Unit) : AutoCloseable {
    private val ring = ShortArray(RATE * 8)
    private val lock = Object()
    private var count = 0L
    private var markAt = 0L; private var markNs = 0L
    @Volatile private var closed = false
    private val record = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        max(RATE * 2, AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)))
    private val thread = Thread({ listen() }, "mic").apply { priority = Thread.MAX_PRIORITY }

    init {
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); throw BadVideo("Couldn't open the microphone. Close anything else using it and try again.") }
        record.startRecording(); thread.start()
    }

    private fun listen() {
        val stamp = AudioTimestamp()
        while (!closed) {
            val b = ShortArray(960)
            val n = record.read(b, 0, b.size)
            if (n <= 0) { if (!closed) Log.e("BatSim", "mic $n"); return }
            val first: Long
            synchronized(lock) {
                first = count
                for (i in 0 until n) ring[((count + i) % ring.size).toInt()] = b[i]
                count += n
                if (record.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) { markAt = stamp.framePosition; markNs = stamp.nanoTime }
                else if (markNs == 0L) { markAt = count; markNs = System.nanoTime() }
                lock.notifyAll()
            }
            also(if (n == b.size) b else b.copyOf(n), markNs + (first - markAt) * 1_000_000_000L / RATE)
        }
    }

    /** Number of the sample heard at [ns]. */
    fun sampleAt(ns: Long): Long = synchronized(lock) { while (markNs == 0L && !closed) lock.wait(20); markAt + (ns - markNs) * RATE / 1_000_000_000L }

    /** One picture's worth from sample [from]. Waits a moment if it hasn't been heard yet; silence if it never comes. */
    fun get(from: Long): FloatArray {
        val out = FloatArray(HOP)
        synchronized(lock) {
            val until = System.nanoTime() + 300_000_000
            while (count < from + HOP && !closed) { val left = (until - System.nanoTime()) / 1_000_000; if (left <= 0) break; lock.wait(left) }
            for (i in 0 until HOP) { val k = from + i; if (k >= 0 && k < count && k >= count - ring.size) out[i] = ring[(k % ring.size).toInt()] / 32768f }
        }
        return out
    }

    override fun close() { closed = true; synchronized(lock) { lock.notifyAll() }; try { record.stop() } catch (_: IllegalStateException) { }; thread.join(500); record.release() }
}

/**
 * The back camera at 60 pictures a second with the microphone, for scoring live.
 * It fills [Frame]s the same way [VideoSource] does, so everything after this can't tell the difference.
 */
@SuppressLint("MissingPermission")
class LiveSource(private val context: Context, private val broke: (String) -> Unit) : AutoCloseable {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val id = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
        ?: throw BadVideo("This phone has no back camera.")
    private val facts = manager.getCameraCharacteristics(id)
    private val turn = facts.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    private val boot = facts.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
    private val zoom: Float
    /** Focal length in full-size pixels. Zoomed in to match the one the rules were made with, if this camera sees wider. */
    val lens: Double
    val pool = FramePool()
    val recorder = Recorder(turn)
    val mic: Mic
    private val upright = Upright(turn)
    private val thread = HandlerThread("camera", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val hand = Handler(thread.looper)
    private val reader = ImageReader.newInstance(H, W, ImageFormat.YUV_420_888, 8)
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var request: CaptureRequest.Builder? = null
    @Volatile private var closed = false
    private var matrix: Matrix? = null

    /** Gets every picture and when it was taken, on the camera's thread. It must release the frame and be quick. */
    @Volatile var sink: ((Frame, Long) -> Unit)? = null
    /** Pictures that arrived, and the time spent turning them upright. */
    @Volatile var pictures = 0; private set
    @Volatile var copyNs = 0L; private set

    init {
        val size = facts.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE); val f = facts.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val own = if (size != null && f != null) f / max(size.width, size.height).toDouble() * H else VideoCheck.LENS
        zoom = max(1.0, VideoCheck.LENS / own).toFloat(); lens = own * zoom
        mic = try { Mic { s, ns -> recorder.hear(s, ns) } } catch (e: Exception) { recorder.close(); reader.close(); thread.quitSafely(); throw e }
        Log.i("BatSim", "LIVE camera=$id turn=$turn lens=${lens.toInt()} zoom=$zoom boot=$boot fastest=${facts.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputMinFrameDuration(ImageFormat.YUV_420_888, android.util.Size(H, W))}")
        reader.setOnImageAvailableListener(::arrive, hand)
        manager.openCamera(id, context.mainExecutor, object : CameraDevice.StateCallback() {
            override fun onOpened(c: CameraDevice) { if (closed) c.close() else { camera = c; try { begin(c) } catch (e: Exception) { Log.e("BatSim", "camera", e); fail() } } }
            override fun onDisconnected(c: CameraDevice) { c.close(); fail("Another app took the camera.") }
            override fun onError(c: CameraDevice, e: Int) { Log.e("BatSim", "camera error $e"); c.close(); fail() }
        })
    }

    private fun fail(m: String = "Couldn't open the camera. Close anything else using it and try again.") { if (!closed) broke(m) }

    private fun begin(c: CameraDevice) {
        val r = c.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(reader.surface); addTarget(recorder.surface)
            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(FPS, FPS))
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            // the phone is on a stand, and steadying would shift the picture under the tracker
            set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            if (zoom > 1f) set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        }
        request = r
        c.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(reader.surface), OutputConfiguration(recorder.surface)), context.mainExecutor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) { if (closed) return; session = s; try { s.setRepeatingRequest(r.build(), results, hand) } catch (e: Exception) { Log.e("BatSim", "camera", e); fail() } }
                override fun onConfigureFailed(s: CameraCaptureSession) = fail("This phone's camera can't film 1080p at 60 frames a second for apps.")
            }).apply { sessionParameters = r.build() })
    }

    // ---------- light ----------
    // Left alone, the camera exposes for the whole scene and lets the shutter stay open up to a 60th of a second, which smears the ball.
    // This sets it by the light around the batter, with the fastest shutter that light allows.
    private val shutters = facts.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
    private val gains = facts.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
    private val byHand = shutters != null && gains != null && facts.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
    @Volatile private var feet = 1090f
    @Volatile private var held = false
    private var total = 0.0                 // shutter time x sensitivity now in use; 0 while the phone decides
    private var shutter = 0L; private var gain = 0
    private var checked = 0
    /** What to tell the user about the light. */
    @Volatile var light = ""; private set

    fun meter(row: Float) { feet = row }

    private val results = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) {
            if (total != 0.0 || !byHand || r.frameNumber < 45) return
            val e = r.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return; val g = r.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
            val b = (r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100.0
            if (r.get(CaptureResult.CONTROL_AE_STATE) != CaptureResult.CONTROL_AE_STATE_SEARCHING) expose(e.toDouble() * g * b)
        }
    }

    /** Shares the light needed between a fast shutter and the sensor's sensitivity. */
    private fun expose(want: Double) {
        val r = request ?: return; val s = session ?: return
        val most = gains!!.upper.toDouble(); val clean = minOf(most, 1600.0)
        var e = FAST.coerceAtLeast(shutters!!.lower.toDouble())
        if (want / e > clean) e = (want / clean).coerceAtMost(SLOW)
        val g = (want / e).coerceIn(gains.lower.toDouble(), most)
        if (want / e < gains.lower) e = (want / gains.lower).coerceAtLeast(shutters.lower.toDouble())
        total = e * g; shutter = e.toLong(); gain = g.toInt()
        r.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        r.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutter); r.set(CaptureRequest.SENSOR_SENSITIVITY, gain); r.set(CaptureRequest.SENSOR_FRAME_DURATION, 1_000_000_000L / FPS)
        try { s.setRepeatingRequest(r.build(), results, hand) } catch (x: Exception) { Log.w("BatSim", "light", x) }
    }

    /** Looks at how bright the batter's part of the picture is, once or twice a second, and corrects it. */
    private fun balance(f: Frame) {
        if (total == 0.0 || ++checked % (if (held) 60 else 20) != 0) return
        var sum = 0L; var n = 0; var burnt = 0
        val y1 = feet.toInt().coerceIn(700, H - 1)
        for (y in y1 - 600 until y1 step 12) for (x in 200 until 880 step 12) { val v = f.y[y * W + x].toInt() and 255; sum += v; n++; if (v > 250) burnt++ }
        val mean = max(1.0, sum.toDouble() / n); val share = burnt.toDouble() / n
        // burnt-out white hides the ball's colour, so it's worth going a little darker to avoid it
        val aim = if (share > .03) minOf(105.0, mean * .92) else 105.0
        val off = Math.pow(aim / mean, 2.0)
        val step = if (held) .08 else .5
        if (off < .85 || off > 1.18) expose(total * off.coerceIn(1 - step, 1 + step))
        val dim = mean < 60 && gain >= gains!!.upper * .95
        light = when {
            dim -> "It's too dark to see the ball well."
            shutter > 4_200_000 -> "Light is low, so fast shots will smear."
            share > .1 -> "Part of the picture is glaring. Turn the phone away from the sun if you can."
            else -> "Light is good."
        }
        if (checked % 300 == 0 || !held && checked % 60 == 0) Log.i("BatSim", "LIGHT mean=${mean.roundToInt()} burnt=${(share * 100).roundToInt()}% shutter=1/${1_000_000_000L / max(1L, shutter)} gain=$gain")
    }

    /** Stops the focus hunting and the colours shifting when a ball flies past the lens. */
    fun hold() {
        held = true
        val r = request ?: return; val s = session ?: return
        try {
            r.set(CaptureRequest.CONTROL_AWB_LOCK, true)
            s.setRepeatingRequest(r.build(), results, hand)
            r.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START); s.capture(r.build(), null, hand)
            r.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
        } catch (e: Exception) { Log.w("BatSim", "focus", e) }
    }

    private fun arrive(r: ImageReader) {
        val i = try { r.acquireNextImage() } catch (e: IllegalStateException) { null } ?: return
        try {
            val to = sink
            if (closed || to == null) return
            val t = System.nanoTime()
            val f = pool.take()
            f.matrix = matrix ?: colours(i).also { matrix = it }
            upright.copy(i, f); balance(f)
            val at = if (boot) i.timestamp - (SystemClock.elapsedRealtimeNanos() - System.nanoTime()) else i.timestamp
            copyNs += System.nanoTime() - t; pictures++
            to(f, at)
        } catch (e: Exception) { Log.e("BatSim", "picture", e) } finally { i.close() }
    }

    private fun colours(i: android.media.Image): Matrix {
        val d = if (Build.VERSION.SDK_INT >= 33) i.dataSpace else DataSpace.DATASPACE_JFIF
        val wide = Build.VERSION.SDK_INT < 33 || d == DataSpace.DATASPACE_UNKNOWN || DataSpace.getRange(d) == DataSpace.RANGE_FULL
        val m = if (wide) Matrix.JPEG else if (DataSpace.getStandard(d) == DataSpace.STANDARD_BT709) Matrix.BT709 else Matrix.BT601
        Log.i("BatSim", "LIVE colours=$d $m")
        return m
    }

    private companion object { const val FAST = 1e9 / 1000; const val SLOW = 1e9 / 120 }

    /** Blocks for a moment while the last clip is written. */
    override fun close() {
        if (closed) return
        closed = true; sink = null
        try { session?.close() } catch (_: Exception) { }
        camera?.close(); mic.close(); recorder.close()
        hand.post { reader.close() }; thread.quitSafely()
    }
}

/** Somewhere pictures and sound come from. */
interface Feed {
    val live: Boolean
    /** Hands over picture after picture until there are no more or [stopped]. A null frame is one that was missed. */
    fun run(stopped: () -> Boolean, put: (Int, Frame?, FloatArray) -> Unit)
    /** When frame [n] was taken, on System.nanoTime. */
    fun time(n: Double): Long = 0
    /** Milliseconds to get one picture ready. */
    val each: Double
}

/** Live pictures, numbered as if they came from a 60 a second video, each with the sound heard while it was taken. */
class LiveFeed(private val source: LiveSource) : Feed {
    override val live = true
    @Volatile private var t0 = 0L
    private val wait = ArrayBlockingQueue<Pair<Frame, Long>>(30)
    /** Pictures thrown away because the phone couldn't keep up, and ones the camera never delivered. */
    @Volatile var dropped = 0; private set
    @Volatile var missing = 0; private set
    override val each get() = if (source.pictures == 0) 0.0 else source.copyNs / 1e6 / source.pictures
    override fun time(n: Double) = t0 + (n * 1e9 / FPS).toLong()

    override fun run(stopped: () -> Boolean, put: (Int, Frame?, FloatArray) -> Unit) {
        source.sink = { f, at -> if (!wait.offer(f to at)) { f.release(); dropped++ } }
        var last = -1; var start = 0L
        fun sound(n: Int): FloatArray {
            // the camera's and the microphone's clocks drift apart slowly, so line them up again now and then
            val due = source.mic.sampleAt(time(n.toDouble()))
            if (n == 0 || abs(due - (start + n.toLong() * HOP)) > RATE / 250) start = due - n.toLong() * HOP
            return source.mic.get(start + n.toLong() * HOP)
        }
        var heard = System.nanoTime()
        while (!stopped()) {
            val (f, at) = wait.poll(50, TimeUnit.MILLISECONDS) ?: if (System.nanoTime() - heard > 4_000_000_000) throw BadVideo("The camera stopped sending pictures.") else continue
            heard = System.nanoTime()
            if (t0 == 0L) t0 = at
            val n = ((at - t0) * FPS / 1e9).roundToInt()
            if (n <= last) { f.release(); continue }
            while (last + 1 < n && !stopped()) { last++; missing++; put(last, null, sound(last)) }
            last = n
            put(n, f, sound(n))
        }
        source.sink = null
        while (true) (wait.poll() ?: break).first.release()
    }
}

/** A saved video, played at normal speed as if it were the live camera. */
class VideoFeed(private val context: Context, private val uri: android.net.Uri) : Feed {
    override val live = false
    @Volatile override var each = 0.0; private set
    private val pool = FramePool()
    override fun run(stopped: () -> Boolean, put: (Int, Frame?, FloatArray) -> Unit) {
        VideoSource(context, uri).use { video ->
            SoundSource(context, uri).use { sound ->
                var last = -1; var spent = 0L; var pictures = 0
                val t0 = System.nanoTime()
                while (!stopped()) {
                    val f = pool.take()
                    val a = System.nanoTime()
                    val t = video.next(f)
                    spent += System.nanoTime() - a; pictures++
                    each = spent / 1e6 / pictures
                    if (t == null) { f.release(); break }
                    val n = (t * FPS).roundToInt()
                    if (n <= last) { f.release(); continue }              // two pictures for one slot
                    // a slot with no picture still has sound
                    while (last + 1 < n && !stopped()) { last++; put(last, null, sound.at(last, video.startUs)) }
                    last = n
                    val s = sound.at(n, video.startUs)
                    val wait = t0 + n * 1_000_000_000L / FPS - System.nanoTime()
                    if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                    put(n, f, s)
                }
            }
        }
    }
}
