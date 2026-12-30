package nets.core

import kotlin.math.log10
import kotlin.math.sqrt

/** Listens for the crack of the bat, 5 milliseconds at a time. */
class Ear(private val jump: Double = 14.0, private val floor: Double = -46.0) {
    /** Time of the crack in frames since the start, and how loud it was in dB. */
    class Crack(val frame: Double, val loud: Double)

    // keeps 1.5 to 10 kHz, where a bat is loud and voices and wind are not
    private val sos = arrayOf(
        doubleArrayOf(0.03165869589183301, 0.06331739178366602, 0.03165869589183301, -0.5300087320816897, 0.14298830672714147),
        doubleArrayOf(1.0, 2.0, 1.0, -0.43649274054700327, 0.5515723046446451),
        doubleArrayOf(1.0, -2.0, 1.0, -1.604696443569098, 0.6555185910591691),
        doubleArrayOf(1.0, -2.0, 1.0, -1.8484526884591614, 0.8864861474449234))
    private val z = Array(4) { DoubleArray(2) }
    private val past = DoubleArray(160)
    private var seen = 0
    private var quiet = 0
    private var sum = 0.0
    private var count = 0

    /** [sound] is one frame's worth of mono samples between -1 and 1. */
    fun push(sound: FloatArray): List<Crack> {
        var out: ArrayList<Crack>? = null
        for (s in sound) {
            var x = s.toDouble()
            for (i in 0 until 4) {
                val c = sos[i]; val q = z[i]
                val y = c[0] * x + q[0]
                q[0] = c[1] * x - c[3] * y + q[1]
                q[1] = c[2] * x - c[4] * y
                x = y
            }
            sum += x * x
            if (++count < 240) continue
            val e = 20 * log10(sqrt(sum / 240) + 1e-9)
            sum = 0.0; count = 0
            val n = minOf(seen, 160)
            if (n > 20 && seen >= quiet && e > floor && e > median(past.copyOf(n)) + jump) {
                (out ?: ArrayList<Crack>().also { out = it }) += Crack(seen * 240.0 / RATE * FPS, e)
                quiet = seen + 24                       // ignore the next 0.12 s
            }
            past[seen % 160] = e
            seen++
        }
        return out ?: emptyList()
    }
}
