package nets.core

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** Every frame is turned into this size before anything else sees it. */
const val W = 1080
const val H = 1920
const val FPS = 60
const val RATE = 48000
/** Sound samples that go with one frame. */
const val HOP = RATE / FPS

/** Rows of the picture that are searched, and the size of the half-scale copy of them. */
const val TOP = 150
const val BOTTOM = 1650
const val HW = W / 2
const val HH = (BOTTOM - TOP) / 2

/** How the camera packed colour. Phones and most videos use BT.709 at HD sizes. A live camera hands over JPEG-style colour, where black is 0 instead of 16. */
enum class Matrix(val rv: Int, val gu: Int, val gv: Int, val bu: Int, internal val gain: Int = 298, internal val black: Int = 16) {
    BT709(1836, 218, 546, 2163), BT601(1634, 401, 832, 2066), BT2020(1719, 192, 666, 2193), JPEG(1436, 352, 731, 1815, 256, 0), FULL709(1613, 192, 479, 1900, 256, 0)
}

/**
 * One upright 1080x1920 picture as the camera delivers it: full-size brightness, half-size colour.
 * Frames are pooled, because making 60 new ones a second would keep the phone busy cleaning up memory.
 */
class Frame internal constructor(private val pool: FramePool?) {
    val y = ByteArray(W * H)
    val u = ByteArray(W / 2 * (H / 2))
    val v = ByteArray(W / 2 * (H / 2))
    var matrix = Matrix.BT709

    /** Half-scale colour copy of the searched rows, 3 bytes per pixel: red, green, blue. */
    val half = ByteArray(HW * HH * 3)
    private val refs = AtomicInteger(1)

    fun keep(): Frame { refs.incrementAndGet(); return this }
    fun release() { if (refs.decrementAndGet() == 0) { refs.set(1); pool?.give(this) } }

    /** Colour is already stored at half size, so the half-scale copy only needs brightness averaged in fours. */
    fun makeHalf() {
        val m = matrix; val gain = m.gain; val black = 4 * m.black
        var o = 0
        for (r in 0 until HH) {
            val y0 = (TOP + 2 * r) * W
            val c0 = (TOP / 2 + r) * HW
            for (x in 0 until HW) {
                val a = y0 + 2 * x
                val sum = (y[a].toInt() and 255) + (y[a + 1].toInt() and 255) + (y[a + W].toInt() and 255) + (y[a + W + 1].toInt() and 255)
                val l = gain * (sum - black)                   // 4 pixels x 1.164 x 256
                val cu = (u[c0 + x].toInt() and 255) - 128
                val cv = (v[c0 + x].toInt() and 255) - 128
                half[o++] = clamp((l + m.rv * cv + 512) shr 10)
                half[o++] = clamp((l - m.gu * cu - m.gv * cv + 512) shr 10)
                half[o++] = clamp((l + m.bu * cu + 512) shr 10)
            }
        }
    }

    /** Full-size colour of one pixel, packed as 0xRRGGBB. */
    fun rgb(x: Int, yy: Int): Int {
        val m = matrix
        val l = (if (m.gain == 298) 1192 else 4 * m.gain) * ((y[yy * W + x].toInt() and 255) - m.black)
        val c = (yy shr 1) * HW + (x shr 1)
        val cu = (u[c].toInt() and 255) - 128
        val cv = (v[c].toInt() and 255) - 128
        val r = clampI((l + m.rv * cv + 512) shr 10)
        val g = clampI((l - m.gu * cu - m.gv * cv + 512) shr 10)
        val b = clampI((l + m.bu * cu + 512) shr 10)
        return (r shl 16) or (g shl 8) or b
    }

    private fun clampI(i: Int) = if (i < 0) 0 else if (i > 255) 255 else i
    private fun clamp(i: Int) = clampI(i).toByte()
}

class FramePool {
    private val free = ConcurrentLinkedQueue<Frame>()
    fun take(): Frame = free.poll() ?: Frame(this)
    internal fun give(f: Frame) { free.offer(f) }
}
