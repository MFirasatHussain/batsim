package nets.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import nets.core.*
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

/** Finds the batter in a picture, on the phone itself. */
class People(live: Boolean) : AutoCloseable {
    private val detector = PoseDetection.getClient(PoseDetectorOptions.Builder()
        .setDetectorMode(if (live) PoseDetectorOptions.STREAM_MODE else PoseDetectorOptions.SINGLE_IMAGE_MODE).build())

    /** Call off the main thread. [scale] takes this picture's pixels to full-size ones. */
    fun find(image: InputImage, scale: Double): Body? = body(look(image), scale)

    private fun look(image: InputImage) = Tasks.await(detector.process(image), 5, TimeUnit.SECONDS)

    /** The same, with which way the batter faces: -1 to 1, plus for the right of the picture. */
    fun facing(image: InputImage, scale: Double): Pair<Body, Double>? { val p = look(image); return body(p, scale)?.let { it to toes(p) } }

    /** How far the toes are ahead of the heels, as a share of height. On a single picture this is right about 4 times in 5. */
    private fun toes(p: Pose): Double {
        fun at(k: Int) = p.getPoseLandmark(k)!!.position
        val tall = (at(PoseLandmark.LEFT_ANKLE).y + at(PoseLandmark.RIGHT_ANKLE).y) / 2 - at(PoseLandmark.NOSE).y
        if (tall <= 0) return 0.0
        val ahead = (at(PoseLandmark.LEFT_FOOT_INDEX).x - at(PoseLandmark.LEFT_HEEL).x + at(PoseLandmark.RIGHT_FOOT_INDEX).x - at(PoseLandmark.RIGHT_HEEL).x) / 2
        return (ahead / tall / .08).coerceIn(-1.0, 1.0)
    }

    private fun body(p: Pose, scale: Double): Body? {
        val nose = p.getPoseLandmark(PoseLandmark.NOSE) ?: return null
        val feet = listOfNotNull(p.getPoseLandmark(PoseLandmark.LEFT_ANKLE), p.getPoseLandmark(PoseLandmark.RIGHT_ANKLE))
        if (feet.size < 2 || (feet + nose).any { it.inFrameLikelihood < .6f }) return null
        // the lower foot is the one nearer the camera, on the ground
        return Body(nose.position.y * scale, max(feet[0].position.y, feet[1].position.y) * scale, (feet[0].position.x + feet[1].position.x) / 2 * scale)
    }

    override fun close() = detector.close()
}

/** One picture from a video to line the camera up with, the batter in it if there is one, and whether they bat [left]-handed, null if that isn't clear. */
class Glimpse(val rgb: IntArray, val body: Body?, val left: Boolean? = null)

object VideoCheck {
    /** Batters crouch, so their height only gives a rough distance here. */
    const val NEAR = 5.0
    const val FAR = 10.5

    /** Moments looked at, the fewest with a batter in them that count, and how one-sided the vote has to be. */
    private const val LOOKS = 20
    private const val VOTES = 6
    private const val CLEAR = .2

    /**
     * Looks through the video for a batter where one should be, and which way they bat. From behind the bowler a left-hander's
     * toes point to the right of the picture. They turn as they swing, so it goes by a vote. Null if no picture could be read.
     */
    fun look(context: Context, uri: Uri, seconds: Double, batter: Batter): Glimpse? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            People(false).use { people ->
                var any: IntArray? = null; var first: Pair<IntArray, Body>? = null
                val votes = ArrayList<Double>()
                for (k in 0 until LOOKS) {
                    if (k == 8 && first == null) break                              // nobody there: don't keep them waiting
                    // hops around the video, so the first few looks already cover all of it
                    val share = .02 + .94 * ((k * 7) % LOOKS) / (LOOKS - 1)
                    val big = r.getFrameAtTime((seconds * share * 1e6).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                    val b = Bitmap.createScaledBitmap(big.copy(Bitmap.Config.ARGB_8888, false), HW, H / 2, true)
                    fun rgb() = IntArray(HW * HH).also { b.getPixels(it, 0, HW, 0, TOP / 2, HW, HH) }
                    if (any == null) any = rgb()
                    val (body, turn) = people.facing(InputImage.fromBitmap(b, 0), 2.0) ?: continue
                    if (Ready.problem(body, batter.metres, LENS, NEAR, FAR) != null) continue
                    if (first == null) first = rgb() to body
                    votes += turn
                }
                val f = first ?: return any?.let { Glimpse(it, null) }
                val lean = votes.average()
                android.util.Log.i("BatSim", "HAND lean=${"%.2f".format(java.util.Locale.US, lean)} from ${votes.size}")
                return Glimpse(f.first, f.second, if (votes.size < VOTES || abs(lean) < CLEAR) null else lean > 0)
            }
        } finally { r.release() }
    }

    /** The lens the predictor was tuned with, for videos that don't say. */
    const val LENS = 1333.0
}
