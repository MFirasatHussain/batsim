package nets.app

import android.content.Context
import android.util.Log
import nets.core.FPS
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot

/** Where the ball was in the picture, [at] seconds into the video. */
class Dot(val at: Double, val x: Double, val y: Double)

/** One shot as it is kept: the call, where the ball went on the ground, and its path in the video. [runs] is null when out. */
class SavedShot(
    val hit: Double, val runs: Int?, val fielder: String?, val speed: Double, val angle: Double, val lift: Double, val region: String,
    val landX: Double, val landY: Double, val endX: Double, val endY: Double, val spread: Double, val agree: Double, val track: List<Dot>,
    /** Live shots have a short video each; the times above are then seconds into that. */ val clip: String? = null,
) {
    val bounce get() = hypot(landX, landY)
    val call get() = call(runs, fielder)
    /**
     * How often the same call came back when the shot was replayed with the measuring error mixed in.
     * With only a few points of the path, starting the video one frame later often gives another direction, so those are always shaky.
     */
    val sure get() = when { track.size <= FEW -> "Shaky"; agree >= .8 -> "Sure"; agree >= .6 -> "Likely"; else -> "Shaky" }

    fun json() = JSONObject().put("hit", hit).put("runs", runs ?: -1).put("fielder", fielder ?: "").put("speed", speed).put("angle", angle).put("lift", lift)
        .put("region", region).put("landX", landX).put("landY", landY).put("endX", endX).put("endY", endY).put("spread", spread).put("agree", agree)
        .put("clip", clip ?: "").put("track", JSONArray().also { a -> track.forEach { a.put(JSONArray().put(it.at).put(it.x).put(it.y)) } })

    companion object {
        const val FEW = 4
        fun call(runs: Int?, fielder: String?): String {
            val f = fielder?.lowercase(Locale.US)
            return when (runs) {
                null -> if (f == "keeper" || f == "bowler") "Out, caught by the $f" else "Out, caught at $f"
                0 -> "Dot ball"; 1 -> "1 run"; 4 -> "Four"; 6 -> "Six"; else -> "$runs runs"
            }
        }

        fun of(a: Answer): SavedShot {
            val p = a.result; val o = p.outcome; val t0 = a.shot.track.first().t
            val c = a.clip?.takeIf { it.startNs != 0L }
            val shift = if (c == null) 0.0 else (a.hitNs - c.startNs) / 1e9 - a.shot.hitFrame / FPS
            return SavedShot(a.shot.hitFrame / FPS + shift, o.runs, o.fielder?.name, p.speedKmh, p.angle, p.lift, p.region, p.landX, p.landY, o.x, o.y, p.spread, p.agree,
                a.shot.track.map { Dot((a.shot.firstFrame + it.t - t0) / FPS + shift, it.x, it.y) }, c?.file?.path)
        }

        fun of(j: JSONObject): SavedShot {
            val t = j.getJSONArray("track")
            return SavedShot(j.getDouble("hit"), j.getInt("runs").takeIf { it >= 0 }, j.getString("fielder").ifEmpty { null }, j.getDouble("speed"), j.getDouble("angle"), j.getDouble("lift"),
                j.getString("region"), j.getDouble("landX"), j.getDouble("landY"), j.getDouble("endX"), j.getDouble("endY"), j.getDouble("spread"), j.getDouble("agree"),
                List(t.length()) { i -> t.getJSONArray(i).let { Dot(it.getDouble(0), it.getDouble(1), it.getDouble(2)) } }, j.optString("clip").ifEmpty { null })
        }
    }
}

/** One scored video. [id] is when it was scored. The video itself is only linked to, not copied. */
class Session(val id: Long, val video: String, val uri: String, val leftHanded: Boolean, val batter: String, val field: String, val boundary: Double, val shots: List<SavedShot>) {
    val runs get() = shots.sumOf { it.runs ?: 0 }
    val outs get() = shots.count { it.runs == null }
    val score get() = "$runs for $outs"
    val count get() = if (shots.size == 1) "1 shot" else "${shots.size} shots"
    val date: String get() = SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(Date(id))

    /** Plain words, for sending to someone. */
    fun words() = buildString {
        appendLine("BatSim: $score from $count" + if (batter.isEmpty()) "" else " ($batter)")
        appendLine(date); appendLine()
        shots.forEachIndexed { i, s -> appendLine(String.format(Locale.US, "%d. %s, %.0f km/h towards %s (%s)", i + 1, s.call, s.speed, s.region, s.sure.lowercase(Locale.US))) }
        append("\nEstimates from one phone camera.")
    }
}

/** Keeps each session as a small file in the app's own folder. */
class Sessions(context: Context) {
    private val dir = File(context.filesDir, "sessions").apply { mkdirs() }

    fun save(s: Session) {
        val j = JSONObject().put("id", s.id).put("video", s.video).put("uri", s.uri).put("left", s.leftHanded).put("batter", s.batter).put("field", s.field).put("boundary", s.boundary)
            .put("shots", JSONArray().also { a -> s.shots.forEach { a.put(it.json()) } })
        // written beside the real one first, so a crash halfway can't leave a broken session
        val part = File(dir, "${s.id}.part")
        part.writeText(j.toString())
        if (!part.renameTo(File(dir, "${s.id}.json"))) throw java.io.IOException("rename")
    }

    /** Newest first. A file that can't be read is skipped, not deleted. */
    fun all(): List<Session> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
        try {
            val j = JSONObject(f.readText()); val a = j.getJSONArray("shots")
            Session(j.getLong("id"), j.getString("video"), j.getString("uri"), j.getBoolean("left"), j.getString("batter"), j.getString("field"), j.getDouble("boundary"), List(a.length()) { SavedShot.of(a.getJSONObject(it)) })
        } catch (e: Exception) { Log.e("BatSim", "session ${f.name}", e); null }
    }.sortedByDescending { it.id }

    /** Live clips are the app's own, so they go too. Videos picked from the phone are left alone. */
    fun delete(s: Session) {
        File(dir, "${s.id}.json").delete()
        s.shots.mapNotNull { it.clip }.map(::File).forEach { it.delete(); it.parentFile?.delete() }
    }
}
