package nets.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import nets.core.*
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

fun shade(s: SavedShot) = when (s.runs) { null -> Ink.out; 0 -> Ink.soft; 4, 6 -> Ink.gold; else -> Ink.ball }

/** Every shot on the ground, seen from behind the bowler. [picked] stands out; tapping near the end of a line picks it. */
class ShotMap(context: Context, private val shots: List<SavedShot>, private val boundary: Double, leftHanded: Boolean, private val picked: Int = -1) : View(context) {
    var onPick: ((Int) -> Unit)? = null; set(v) { field = v; isClickable = v != null }
    private val leg = if (leftHanded) 1 else -1
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var downX = 0f; private var downY = 0f

    private val r get() = min(width, height) / 2f * .97f
    private fun sx(x: Double) = width / 2f - leg * (x / boundary).toFloat() * r
    private fun sy(y: Double) = height / 2f + ((y - Positions.PITCH / 2) / boundary).toFloat() * r

    override fun onDraw(c: Canvas) {
        val u = r / 100; val cx = width / 2f; val cy = height / 2f
        paint.style = Paint.Style.FILL
        for (i in 0 until 5) { paint.color = if (i % 2 == 0) Ink.turf else Ink.turf2; c.drawCircle(cx, cy, r * (5 - i) / 5, paint) }
        paint.color = Ink.pitch; c.drawRect(min(sx(1.4), sx(-1.4)), sy(-1.0), max(sx(1.4), sx(-1.4)), sy(21.0), paint)
        paint.style = Paint.Style.STROKE; paint.color = Color.WHITE; paint.strokeWidth = 1.2f * u; c.drawCircle(cx, cy, r, paint)
        shots.indices.sortedBy { it == picked }.forEach { i ->
            val s = shots[i]; val on = i == picked || shots.size == 1
            paint.color = shade(s); if (picked >= 0 && !on) paint.alpha = 90
            paint.style = Paint.Style.STROKE; paint.strokeWidth = (if (on) 3.4f else 1.5f) * u
            c.drawLine(sx(0.0), sy(0.0), sx(s.endX), sy(s.endY), paint)
            paint.style = Paint.Style.FILL; c.drawCircle(sx(s.endX), sy(s.endY), (if (on) 5f else 2.6f) * u, paint)
        }
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (onPick != null && e.actionMasked == android.view.MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y }
        return super.onTouchEvent(e)
    }
    override fun performClick(): Boolean {
        super.performClick()
        val i = shots.indices.minByOrNull { hypot(sx(shots[it].endX) - downX, sy(shots[it].endY) - downY) } ?: return true
        if (hypot(sx(shots[i].endX) - downX, sy(shots[i].endY) - downY) < 32 * resources.displayMetrics.density) onPick?.invoke(i)
        return true
    }
}

/** Plays one shot over and over in slow motion, drawing the ball's path as it goes. */
class ReplayView(context: Context, private val uri: Uri, private val shot: SavedShot, private val broke: () -> Unit) : ViewGroup(context), TextureView.SurfaceTextureListener {
    private val from = max(0.0, shot.hit - .6)
    private val to = shot.hit + 1.2
    private val video = TextureView(context).apply { surfaceTextureListener = this@ReplayView }
    private val path = PathView()
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var ready = false
    private var seeking = true
    private var length = Double.MAX_VALUE
    var slow = true; set(v) { field = v; if (playing) speed() }
    var playing = true; private set

    init {
        addView(video); addView(path); setBackgroundColor(Ink.panel)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, 14 * resources.displayMetrics.density) }
    }

    /** As big as fits, keeping the shape of the rows the tracker looks at. */
    override fun onMeasure(w: Int, h: Int) {
        val s = min(MeasureSpec.getSize(w) / W.toFloat(), MeasureSpec.getSize(h) / (BOTTOM - TOP).toFloat())
        val a = (W * s).toInt(); val b = ((BOTTOM - TOP) * s).toInt()
        video.measure(MeasureSpec.makeMeasureSpec(a, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((H * s).toInt(), MeasureSpec.EXACTLY))
        path.measure(MeasureSpec.makeMeasureSpec(a, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(b, MeasureSpec.EXACTLY))
        setMeasuredDimension(a, b)
    }
    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val up = -(TOP * (r - l) / W.toFloat()).toInt()
        video.layout(0, up, video.measuredWidth, up + video.measuredHeight); path.layout(0, 0, r - l, b - t)
    }

    override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) {
        seeking = true
        try {
            surface = Surface(t)
            player = MediaPlayer().apply {
                setDataSource(context, uri); setSurface(surface); setVolume(0f, 0f)
                setOnPreparedListener { ready = true; if (duration > 0) length = duration / 1000.0; back() }
                setOnSeekCompleteListener { seeking = false; if (playing) speed(); path.invalidate() }
                setOnCompletionListener { back() }
                setOnErrorListener { _, a, b -> Log.e("NetShot", "replay $a $b"); fail(); true }
                prepareAsync()
            }
        } catch (e: Exception) { Log.e("NetShot", "replay", e); fail() }                  // moved, deleted, or no longer allowed
    }
    private fun fail() { stop(); post { broke() } }

    private fun back() { seeking = true; player?.seekTo((from * 1000).toLong(), MediaPlayer.SEEK_CLOSEST) }
    /** Setting a speed also starts it. */
    private fun speed() {
        val p = player ?: return
        if (!ready || seeking) return
        try { p.playbackParams = PlaybackParams().setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_MUTE).setSpeed(if (slow) .25f else 1f); if (!p.isPlaying) p.start() }
        catch (e: Exception) { Log.e("NetShot", "speed", e); try { p.start() } catch (_: IllegalStateException) { } }
        path.invalidate()
    }
    fun play(on: Boolean) { playing = on; if (on) speed() else if (ready) player?.pause(); path.invalidate() }

    /** Seconds into the video, smoother than the player's own position, which only moves in steps. */
    private fun now(): Double {
        val p = player ?: return from
        val t = p.timestamp
        return if (t == null || t.mediaClockRate == 0f) p.currentPosition / 1000.0 else t.anchorMediaTimeUs / 1e6 + (System.nanoTime() - t.anchorSystemNanoTime) / 1e9 * t.mediaClockRate
    }

    fun stop() { ready = false; player?.release(); player = null; surface?.release(); surface = null }

    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { stop(); return true }

    private inner class PathView : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        override fun onDraw(c: Canvas) {
            if (!ready || seeking) return
            val t = now(); val k = width / W.toFloat(); val d = resources.displayMetrics.density
            var px = 0f; var py = 0f
            for ((i, p) in shot.track.withIndex()) {
                if (p.at > t + .008) break
                val x = p.x.toFloat() * k; val y = (p.y.toFloat() - TOP) * k
                if (i > 0) { paint.color = Ink.ball; paint.strokeWidth = 3.5f * d; c.drawLine(px, py, x, y, paint) }
                px = x; py = y
            }
            paint.color = Color.WHITE
            for (p in shot.track) { if (p.at > t + .008) break; c.drawCircle(p.x.toFloat() * k, (p.y.toFloat() - TOP) * k, 2.2f * d, paint) }
            if (playing) { if (t >= min(to, length - .05)) back() else postInvalidateOnAnimation() }
        }
    }
}
