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
import kotlin.math.max

/** Finds the batter in a picture, on the phone itself. */
class People(live: Boolean) : AutoCloseable {
    private val detector = PoseDetection.getClient(PoseDetectorOptions.Builder()
        .setDetectorMode(if (live) PoseDetectorOptions.STREAM_MODE else PoseDetectorOptions.SINGLE_IMAGE_MODE).build())

    /** Call off the main thread. [scale] takes this picture's pixels to full-size ones. */
    fun find(image: InputImage, scale: Double): Body? = body(Tasks.await(detector.process(image), 5, TimeUnit.SECONDS), scale)

    private fun body(p: Pose, scale: Double): Body? {
        val nose = p.getPoseLandmark(PoseLandmark.NOSE) ?: return null
        val feet = listOfNotNull(p.getPoseLandmark(PoseLandmark.LEFT_ANKLE), p.getPoseLandmark(PoseLandmark.RIGHT_ANKLE))
        if (feet.size < 2 || (feet + nose).any { it.inFrameLikelihood < .6f }) return null
        // the lower foot is the one nearer the camera, on the ground
        return Body(nose.position.y * scale, max(feet[0].position.y, feet[1].position.y) * scale, (feet[0].position.x + feet[1].position.x) / 2 * scale)
    }

    override fun close() = detector.close()
}

/** One picture from a video to line the camera up with, and the batter in it if there is one. */
class Glimpse(val rgb: IntArray, val body: Body?)

object VideoCheck {
    /** Batters crouch, so their height only gives a rough distance here. */
    const val NEAR = 5.0
    const val FAR = 10.5

    /** Looks at up to six moments in the video for a batter where one should be. Null if no picture could be read. */
    fun look(context: Context, uri: Uri, seconds: Double, batter: Batter): Glimpse? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            People(false).use { people ->
                var any: Glimpse? = null
                for (share in doubleArrayOf(.02, .2, .4, .6, .8, .95)) {
                    val big = r.getFrameAtTime((seconds * share * 1e6).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                    val b = Bitmap.createScaledBitmap(big.copy(Bitmap.Config.ARGB_8888, false), HW, H / 2, true)
                    val body = people.find(InputImage.fromBitmap(b, 0), 2.0)
                    val rgb = IntArray(HW * HH); b.getPixels(rgb, 0, HW, 0, TOP / 2, HW, HH)
                    if (Ready.problem(body, batter.metres, LENS, NEAR, FAR) == null) return Glimpse(rgb, body)
                    if (any == null) any = Glimpse(rgb, null)
                }
                return any
            }
        } finally { r.release() }
    }

    /** The lens the predictor was tuned with, for videos that don't say. */
    const val LENS = 1333.0
}
