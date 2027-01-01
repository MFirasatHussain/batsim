package nets.app

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import nets.core.Frame
import nets.core.H
import nets.core.Matrix
import nets.core.W
import java.nio.ByteBuffer

/** Something about the video itself is wrong; the message is shown to the user as it is. */
class BadVideo(message: String) : Exception(message)

/** Reads a saved video one picture at a time and turns each into an upright 1080x1920 [Frame]. */
class VideoSource(context: Context, uri: Uri) : AutoCloseable {
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private val turn: Int
    private var fed = false
    private var done = false
    private var first = -1L
    private var matrix = Matrix.BT709
    /** Pictures per second as written in the file, or 0 if it does not say. */
    val rate: Int
    /** Length in seconds, or 0 if the file does not say. */
    val seconds: Double
    /** Time of the first picture, so the sound can be lined up with it. */
    val startUs get() = first

    private lateinit var upright: Upright

    init {
        extractor.setDataSource(context, uri, null)
        val i = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            ?: throw BadVideo("There's no video in that file.")
        val f = extractor.getTrackFormat(i)
        extractor.selectTrack(i)
        turn = if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0
        rate = if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) f.getInteger(MediaFormat.KEY_FRAME_RATE) else 0
        seconds = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1e6 else 0.0
        val w = f.getInteger(MediaFormat.KEY_WIDTH); val h = f.getInteger(MediaFormat.KEY_HEIGHT)
        val tall = if (turn % 180 == 0) h * 9 == w * 16 else w * 9 == h * 16
        if (!tall) throw BadVideo("The video has to be filmed upright, in the normal 16:9 shape.")
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(f, null, null, 0)
        codec.start()
        setMatrix(f)
        upright = Upright(turn)
    }

    private fun setMatrix(f: MediaFormat) {
        if (!f.containsKey(MediaFormat.KEY_COLOR_STANDARD)) return
        matrix = when (f.getInteger(MediaFormat.KEY_COLOR_STANDARD)) {
            MediaFormat.COLOR_STANDARD_BT601_PAL, MediaFormat.COLOR_STANDARD_BT601_NTSC -> Matrix.BT601
            MediaFormat.COLOR_STANDARD_BT2020 -> Matrix.BT2020
            else -> if (f.containsKey(MediaFormat.KEY_COLOR_RANGE) && f.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL) Matrix.FULL709 else Matrix.BT709
        }
    }

    /** Fills [out] with the next picture. Returns its time in seconds from the first one, or null at the end. */
    fun next(out: Frame): Double? {
        while (!done) {
            if (!fed) {
                val i = codec.dequeueInputBuffer(2000)
                if (i >= 0) {
                    val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                    else { codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { setMatrix(codec.outputFormat); continue }
            if (o < 0) continue
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
            if (info.size == 0) { codec.releaseOutputBuffer(o, false); continue }
            val image = codec.getOutputImage(o)
            if (image == null) { codec.releaseOutputBuffer(o, false); throw BadVideo("This phone can't hand over pictures from that kind of video.") }
            out.matrix = matrix; upright.copy(image, out)
            image.close()
            val t = info.presentationTimeUs
            codec.releaseOutputBuffer(o, false)
            if (first < 0) first = t
            return (t - first) / 1e6
        }
        return null
    }

    override fun close() {
        try { codec.stop() } catch (_: IllegalStateException) { }
        codec.release(); extractor.release()
    }
}

/** Copies camera or video pictures into a [Frame], turned upright by [turn] degrees. */
class Upright(private val turn: Int) {
    private var plane = arrayOf(ByteArray(0), ByteArray(0), ByteArray(0))

    fun copy(image: Image, out: Frame) {
        val c = image.cropRect
        // 10-bit video keeps the part we need in the second byte of each pair
        val high = if (image.format == ImageFormat.YCBCR_P010) 1 else 0
        val p = image.planes
        for (k in 0..2) {
            val half = if (k == 0) 1 else 2
            val target = when (k) { 0 -> out.y; 1 -> out.u; else -> out.v }
            place(p[k].buffer, p[k].rowStride, p[k].pixelStride, high, c.left / half, c.top / half, c.width() / half, c.height() / half, k, target, W / half, H / half)
        }
    }

    /** Copies one plane, turning it upright and shrinking it if the video is bigger than 1080x1920. */
    private fun place(src: ByteBuffer, row: Int, px: Int, high: Int, x0: Int, y0: Int, sw: Int, sh: Int, k: Int, out: ByteArray, w: Int, h: Int) {
        if (turn == 0 && sw == w && sh == h && px == 1) {
            for (y in 0 until h) { src.position((y0 + y) * row + x0); src.get(out, y * w, w) }
            return
        }
        src.position(0)
        val n = src.remaining()
        if (plane[k].size < n) plane[k] = ByteArray(n)
        val a = plane[k]
        src.get(a, 0, n)
        val across = if (turn % 180 == 0) sw else sh
        val scale = across / w
        if (scale < 1 || across % w != 0) throw BadVideo("The video has to be 1080p or 4K.")
        val base = y0 * row + x0 * px + high
        // one step right and one step down in the upright picture, as steps through the stored one
        val (start, right, down) = when (turn) {
            90 -> Triple(base + (sh - 1) * row, -row, px)
            180 -> Triple(base + (sh - 1) * row + (sw - 1) * px, -px, -row)
            270 -> Triple(base + (sw - 1) * px, row, -px)
            else -> Triple(base, px, row)
        }
        if (scale == 1) {
            // in small squares, because walking a whole column of a big picture keeps missing the phone's fast memory
            for (y0 in 0 until h step 32) for (x0 in 0 until w step 32) {
                val x1 = minOf(w, x0 + 32)
                for (y in y0 until minOf(h, y0 + 32)) { var i = start + y * down + x0 * right; val o = y * w; for (x in x0 until x1) { out[o + x] = a[i]; i += right } }
            }
        } else {
            val area = scale * scale
            for (y in 0 until h) for (x in 0 until w) {
                var s = 0
                for (yy in 0 until scale) for (xx in 0 until scale) s += a[start + (y * scale + yy) * down + (x * scale + xx) * right].toInt() and 255
                out[y * w + x] = (s / area).toByte()
            }
        }
    }
}
