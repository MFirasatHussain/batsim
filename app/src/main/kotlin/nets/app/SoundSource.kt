package nets.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import nets.core.HOP
import nets.core.RATE
import java.nio.ByteOrder

/** Reads the video's sound as mono at 48,000 samples a second, one picture's worth at a time. */
class SoundSource(context: Context, uri: Uri) : AutoCloseable {
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var fed = false
    private var done = false
    private var channels: Int
    private var rate: Int
    private var firstUs = -1L

    private var store = FloatArray(RATE)            // decoded, waiting to be used
    private var size = 0
    private var base = 0L                           // how many samples came before store[0]

    init {
        extractor.setDataSource(context, uri, null)
        val i = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?: throw BadVideo("That video has no sound. The app listens for the bat, so it needs it.")
        val f = extractor.getTrackFormat(i)
        extractor.selectTrack(i)
        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT); rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(f, null, null, 0)
        codec.start()
    }

    /** Decodes a bit more. Returns false when there is nothing left. */
    private fun more(): Boolean {
        while (!done) {
            if (!fed) {
                val i = codec.dequeueInputBuffer(2000)
                if (i >= 0) {
                    val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                    else { codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 5000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT); rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                continue
            }
            if (o < 0) continue
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
            val n = info.size / 2 / channels
            if (n > 0) {
                if (firstUs < 0) firstUs = info.presentationTimeUs
                val b = codec.getOutputBuffer(o)!!
                b.position(info.offset); b.limit(info.offset + info.size)
                val s = b.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                if (size + n > store.size) store = store.copyOf(maxOf(store.size * 2, size + n))
                for (k in 0 until n) { var v = 0f; for (c in 0 until channels) v += s.get(k * channels + c); store[size++] = v / channels / 32768f }
            }
            codec.releaseOutputBuffer(o, false)
            if (n > 0) return true
        }
        return false
    }

    /** The sound that goes with picture number [n]; silence where the file has none. */
    fun at(n: Int, videoStartUs: Long): FloatArray {
        val out = FloatArray(HOP)
        if (firstUs < 0 && !more()) return out
        val shift = (videoStartUs - firstUs) / 1e6 * rate
        val step = rate.toDouble() / RATE
        val from = shift + n.toDouble() * HOP * step
        while (base + size <= from + HOP * step + 1 && more()) Unit
        for (i in 0 until HOP) {
            val p = from + i * step
            val k = Math.floor(p).toLong(); val a = (k - base).toInt()
            if (k < base || a + 1 >= size) continue
            val r = (p - k).toFloat()
            out[i] = store[a] * (1 - r) + store[a + 1] * r
        }
        val used = (from.toLong() - 2 - base).coerceIn(0, size.toLong()).toInt()
        if (used > RATE) { System.arraycopy(store, used, store, 0, size - used); size -= used; base += used }
        return out
    }

    override fun close() {
        try { codec.stop() } catch (_: IllegalStateException) { }
        codec.release(); extractor.release()
    }
}
