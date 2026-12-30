package nets.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.util.Log
import android.util.Size
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import com.google.mlkit.vision.common.InputImage
import nets.core.*
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What the camera check knows right now. [ready] only turns true once everything has held for a moment. */
class Sighting(val held: String?, val batter: String?, val distance: Double?, val fast: Boolean, val ready: Boolean, val body: Body?)

/** Watches the camera and the phone's own tilt until the view is one the predictor can work with. */
class CameraCheck(private val activity: ComponentActivity, private val batter: Batter, private val tell: (Sighting) -> Unit, private val broke: (String) -> Unit) : SensorEventListener {
    val view = FrameLayout(activity)
    private val preview = PreviewView(activity).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    private val guide = GuideView(activity, batter.metres)
    private val sensors = activity.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val worker = Executors.newSingleThreadExecutor()
    private val people = People(true)
    private var provider: ProcessCameraProvider? = null
    @Volatile private var closed = false
    @Volatile private var held: String? = "Checking the phone is still"
    private var shake = 1.0
    private var goodSince = 0L
    private var fast = false
    var lens = VideoCheck.LENS; private set

    init { view.addView(preview); view.addView(guide) }

    fun start() {
        for (t in intArrayOf(Sensor.TYPE_GRAVITY, Sensor.TYPE_GYROSCOPE)) sensors.getDefaultSensor(t)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        if (sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE) == null) shake = 0.0
        if (sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) == null) held = null
        val f = ProcessCameraProvider.getInstance(activity)
        f.addListener({ if (!closed) try { bind(f.get()) } catch (e: Exception) { Log.e("NetShot", "camera", e); broke("Couldn't open the camera. Close anything else using it and try again.") } }, activity.mainExecutor)
    }

    private fun bind(p: ProcessCameraProvider) {
        provider = p
        val shape = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
        val show = Preview.Builder().setResolutionSelector(shape.build()).build().apply { surfaceProvider = preview.surfaceProvider }
        val read = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(shape.setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()).build()
        read.setAnalyzer(worker, ::look)
        p.unbindAll()
        about(p.bindToLifecycle(activity, CameraSelector.DEFAULT_BACK_CAMERA, show, read).cameraInfo)
    }

    /** Focal length in full-size pixels: the picture's long side covers the sensor's long side. */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun about(i: CameraInfo) {
        val c = Camera2CameraInfo.from(i)
        val size = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val focal = c.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        if (size != null && focal != null) lens = focal / max(size.width, size.height).toDouble() * H
        fast = c.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.any { it.upper >= FPS } == true
        guide.lens = lens
        Log.i("NetShot", "camera lens $lens px, 60 fps $fast")
    }

    @OptIn(ExperimentalGetImage::class)
    private fun look(p: ImageProxy) {
        try {
            if (closed) return
            val image = p.image ?: return
            val turn = p.imageInfo.rotationDegrees
            val across = if (turn % 180 == 0) p.width else p.height
            val body = people.find(InputImage.fromMediaImage(image, turn), W / across.toDouble())
            val wrong = Ready.problem(body, batter.metres, lens)
            val now = System.nanoTime()
            if (wrong != null || held != null) goodSince = 0 else if (goodSince == 0L) goodSince = now
            val v = Sighting(held, wrong, body?.let { Ready.distance(it, batter.metres, lens) }, fast, goodSince != 0L && now - goodSince > 1_500_000_000, body)
            activity.runOnUiThread { if (!closed) { guide.show(v); tell(v) } }
        } catch (e: Exception) { if (!closed) Log.e("NetShot", "looking", e) } finally { p.close() }
    }

    override fun onSensorChanged(e: SensorEvent) {
        val (x, y, z) = e.values
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) { shake = .9 * shake + .1 * sqrt((x * x + y * y + z * z).toDouble()); return }
        val lean = Math.toDegrees(atan2(x.toDouble(), y.toDouble()))
        val tip = Math.toDegrees(asin((z / 9.81).coerceIn(-1.0, 1.0)))
        held = when {
            abs(tip) > 20 || abs(lean) > 45 -> "Stand the phone upright"
            abs(lean) > 4 -> if (lean > 0) "Level the phone: turn it clockwise a little" else "Level the phone: turn it anticlockwise a little"
            shake > .06 -> "Hold the phone still, or use a stand"
            else -> null
        }
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    fun stop() {
        closed = true
        sensors.unregisterListener(this); provider?.unbindAll()
        worker.execute { people.close() }; worker.shutdown()
    }
}

/** Shows where the batter should stand, and where one was found. */
private class GuideView(context: Context, private val tall: Double) : View(context) {
    var lens = VideoCheck.LENS; set(v) { field = v; invalidate() }
    private var now: Sighting? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val dashes = DashPathEffect(floatArrayOf(24f, 16f), 0f)

    fun show(v: Sighting) { now = v; invalidate() }

    override fun onDraw(c: Canvas) {
        val k = min(width / W.toFloat(), height / H.toFloat()); val x0 = (width - W * k) / 2; val y0 = (height - H * k) / 2
        val d = resources.displayMetrics.density
        fun box(x: Double, top: Double, bottom: Double) { val w = (bottom - top) * .22; c.drawRoundRect(x0 + ((x - w) * k).toFloat(), y0 + (top * k).toFloat(), x0 + ((x + w) * k).toFloat(), y0 + (bottom * k).toFloat(), 12 * d, 12 * d, paint) }
        paint.strokeWidth = 2.5f * d; paint.color = Ink.text; paint.pathEffect = dashes
        box(W / 2.0, 1090 - lens * tall / 7.1, 1090.0)
        val b = now?.body ?: return
        paint.pathEffect = null; paint.color = if (now?.batter == null) Ink.ball else Ink.gold
        box(b.x, b.nose - (b.ankles - b.nose) * .1, Ready.feet(b))
    }
}
