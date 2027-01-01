package nets.app

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import nets.core.FPS
import nets.core.H
import nets.core.RATE
import nets.core.W
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** A short video of one shot. [startNs] is when it begins, known once it has been written; 0 until then. */
class Clip(val file: File, internal val hitNs: Long) { @Volatile var startNs = 0L }

/**
 * Keeps the last few seconds of camera and sound in memory, already compressed, and writes out a short video around each shot.
 * After [filmTo] it also writes everything to one long video as it goes. All times are System.nanoTime.
 */
class Recorder(private val turn: Int) {
    private class Pack(val data: ByteArray, val at: Long, val key: Boolean)                     // at is in microseconds

    private val thread = HandlerThread("recorder").apply { start() }
    private val hand = Handler(thread.looper)
    private val video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val audio = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    /** The camera draws straight into this. */
    val surface: Surface
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private val pictures = ArrayDeque<Pack>()
    private val sounds = ArrayDeque<Pack>()
    private val waiting = ArrayList<Clip>()
    private var film: MediaMuxer? = null
    private var filmVideo = -1
    private var filmAudio = -1
    private var filmStart = -1L
    private var closed = false

    init {
        val v = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, H, W).apply {        // the camera's own way up, which is on its side
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 20_000_000); setInteger(MediaFormat.KEY_FRAME_RATE, FPS); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0); setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        video.setCallback(Taker(true), hand)
        video.configure(v, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = video.createInputSurface()
        val a = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC); setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        }
        audio.setCallback(Taker(false), hand)
        audio.configure(a, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        video.start(); audio.start()
    }

    /** Also keep the whole thing, from now on. */
    fun filmTo(f: FileDescriptor) { hand.post { if (!closed) try { film = MediaMuxer(f, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4); begin() } catch (e: Exception) { Log.e("BatSim", "film", e) } } }

    private class Talk(val data: ShortArray, val at: Long)
    private val talk = ArrayDeque<Talk>()
    private val rooms = ArrayDeque<Int>()

    /** Sound from the microphone. [atNs] is when its first sample was heard. */
    fun hear(s: ShortArray, atNs: Long) { hand.post { if (!closed) { talk.addLast(Talk(s, atNs / 1000)); if (talk.size > 200) talk.removeFirst(); feed() } } }

    private fun feed() {
        while (talk.isNotEmpty() && rooms.isNotEmpty()) {
            val t = talk.removeFirst(); val i = rooms.removeFirst()
            val b = audio.getInputBuffer(i)!!
            b.clear(); b.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(t.data)
            audio.queueInputBuffer(i, 0, 2 * t.data.size, t.at, 0)
        }
    }

    /** Asks for a video of the shot hit at [hitNs]. It is written about a second and a half after the hit. */
    fun clip(file: File, hitNs: Long) = Clip(file, hitNs).also { c -> hand.post { if (!closed) waiting += c } }

    private inner class Taker(val seen: Boolean) : MediaCodec.Callback() {
        override fun onInputBufferAvailable(c: MediaCodec, i: Int) { if (!seen && !closed) { rooms.addLast(i); feed() } }
        override fun onOutputBufferAvailable(c: MediaCodec, i: Int, info: MediaCodec.BufferInfo) {
            if (closed) return
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val d = ByteArray(info.size)
                c.getOutputBuffer(i)!!.apply { position(info.offset); get(d) }
                take(Pack(d, if (seen) steady(info.presentationTimeUs) else info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0))
            }
            c.releaseOutputBuffer(i, false)
        }
        override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) { if (seen) videoFormat = f else audioFormat = f; begin() }
        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { Log.e("BatSim", "recorder", e) }
        private fun take(p: Pack) {
            val q = if (seen) pictures else sounds
            q.addLast(p)
            while (q.isNotEmpty() && p.at - q.first().at > KEEP) q.removeFirst()
            filmed(p, seen)
            if (seen) { val w = waiting.iterator(); while (w.hasNext()) { val k = w.next(); if (p.at > k.hitNs / 1000 + AFTER) { w.remove(); cut(k) } } }
        }
    }

    /** Some phones stamp pictures with time since start-up including sleep, others without it. */
    private fun steady(us: Long): Long {
        val now = System.nanoTime() / 1000; val other = us - (SystemClock.elapsedRealtimeNanos() / 1000 - now)
        return if (abs(other - now) < abs(us - now)) other else us
    }

    private fun begin() {
        val m = film ?: return; val v = videoFormat ?: return; val a = audioFormat ?: return
        if (filmVideo >= 0) return
        m.setOrientationHint(turn); filmVideo = m.addTrack(v); filmAudio = m.addTrack(a); m.start()
    }
    private fun filmed(p: Pack, seen: Boolean) {
        val m = film ?: return
        if (filmVideo < 0) return
        if (filmStart < 0) { if (!seen || !p.key) return; filmStart = p.at }
        if (p.at >= filmStart) try { write(m, if (seen) filmVideo else filmAudio, p, filmStart) } catch (e: Exception) { Log.e("BatSim", "filming", e) }
    }

    private fun write(m: MediaMuxer, track: Int, p: Pack, from: Long) =
        m.writeSampleData(track, ByteBuffer.wrap(p.data), MediaCodec.BufferInfo().apply { set(0, p.data.size, p.at - from, if (p.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) })

    private fun cut(c: Clip) {
        val v = videoFormat ?: return
        val hit = c.hitNs / 1000
        val from = pictures.lastOrNull { it.key && it.at <= hit - BEFORE }?.at ?: pictures.firstOrNull { it.key }?.at ?: return
        try {
            c.file.parentFile?.mkdirs()
            val m = MediaMuxer(c.file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            m.setOrientationHint(turn)
            val tv = m.addTrack(v); val ta = audioFormat?.let(m::addTrack)
            m.start()
            for (p in pictures) if (p.at >= from) write(m, tv, p, from)
            if (ta != null) for (p in sounds) if (p.at >= from) write(m, ta, p, from)
            m.stop(); m.release()
            c.startNs = from * 1000
        } catch (e: Exception) { Log.e("BatSim", "clip", e); c.file.delete() }
    }

    /** Writes whatever is still waiting and lets go of everything. Blocks for a moment. */
    fun close() {
        val done = CountDownLatch(1)
        hand.post {
            try {
                waiting.forEach(::cut); waiting.clear(); closed = true
                try { film?.let { if (filmStart >= 0) it.stop(); it.release() } } catch (e: Exception) { Log.e("BatSim", "film", e) }
                video.release(); audio.release(); surface.release()
            } finally { done.countDown() }
        }
        done.await(5, TimeUnit.SECONDS); thread.quitSafely()
    }

    private companion object { const val KEEP = 6_000_000L; const val BEFORE = 800_000L; const val AFTER = 1_400_000L }
}
