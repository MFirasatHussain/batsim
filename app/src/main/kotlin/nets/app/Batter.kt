package nets.app

import android.content.SharedPreferences
import java.util.Locale
import kotlin.math.roundToInt

/** Who is batting. Which hand decides the leg side; height is how the distance is measured. */
data class Batter(val name: String, val leftHanded: Boolean, val cm: Int) {
    val metres get() = cm / 100.0
    val hand get() = if (leftHanded) "left-handed" else "right-handed"
    fun save(p: SharedPreferences) = p.edit().putString("batter", name).putBoolean("left", leftHanded).putInt("cm", cm).apply()

    companion object {
        const val SHORT = 110
        const val TALL = 215
        fun load(p: SharedPreferences) = if (!p.contains("cm")) null else Batter(p.getString("batter", "") ?: "", p.getBoolean("left", false), p.getInt("cm", 175))
        fun feet(cm: Int): String { val i = (cm / 2.54).roundToInt(); return String.format(Locale.US, "%d cm (%d ft %d in)", cm, i / 12, i % 12) }
    }
}
