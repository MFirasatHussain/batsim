package nets.app

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import nets.core.*
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity(), Runner.Listener {
    private lateinit var root: LinearLayout
    private lateinit var picture: PictureView
    private lateinit var ground: FieldView
    private lateinit var title: TextView
    private lateinit var detail: TextView
    private lateinit var score: TextView
    @Volatile private var field = Field.standard
    private var finder = 0
    private var runner: Runner? = null
    private var uri: Uri? = null
    private var name = ""
    private val answers = ArrayList<Answer>()
    private var report: Report? = null
    private var auto = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val prefs get() = getSharedPreferences("netshot", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        loadField()
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ink.ground) }
        root.setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(b.left + dp(16), b.top + dp(12), b.right + dp(16), b.bottom + dp(12)); i
        }
        setContentView(root)
        home(null)
        // used by the emulator check: runs a clip from the app's own folder without any tapping
        intent.getStringExtra("clip")?.let { c -> auto = true; open(Uri.fromFile(File(getExternalFilesDir(null), c)), c) }
    }

    override fun onDestroy() { runner?.cancel(); super.onDestroy() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (runner != null || report != null || uri != null) { stop(); home(null) } else @Suppress("DEPRECATION") super.onBackPressed() }

    // ---------- small building blocks ----------
    private fun text(s: String, size: Float, color: Int = Ink.text, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun button(s: String, go: () -> Unit) = Button(this).apply { text = s; isAllCaps = false; textSize = 16f; minHeight = dp(48); setOnClickListener { go() } }
    private fun add(v: View, height: Int = LinearLayout.LayoutParams.WRAP_CONTENT, weight: Float = 0f, top: Int = 0) =
        root.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height, weight).apply { topMargin = dp(top) })
    private fun row(vararg v: View) = LinearLayout(this).apply { v.forEach { addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) } }

    // ---------- screens ----------
    private fun home(problem: String?) {
        uri = null; report = null
        root.removeAllViews()
        add(text("Net Shot", 34f, bold = true), top = 8)
        add(text("Pick a net session filmed from behind the bowler. It plays at normal speed and calls every shot against the field below.", 16f, Ink.soft), top = 4)
        if (problem != null) add(text(problem, 16f, Ink.out), top = 12)
        val f = FieldView(this).apply { ground = field; editable = true; onMoved = { field = it; saveField() } }
        add(f, 0, 1f, 12)
        add(text("Drag a fielder to move them.", 14f, Ink.soft).apply { gravity = Gravity.CENTER })
        if (Finders.all.size > 1) {
            val b = button("") {}
            fun show() { b.text = "Ball finder: " + Finders.all[finder]().name }
            show(); b.setOnClickListener { finder = (finder + 1) % Finders.all.size; show() }
            add(b, top = 8)
        }
        add(row(button("Reset field") { field = Field.standard; saveField(); f.ground = field }, button("Pick a video", ::pick)), top = 8)
    }

    private fun pick() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*"), 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val u = data?.data ?: return
        if (code != 1 || result != RESULT_OK) return
        var n = "video"
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) n = it.getString(0) ?: n }
        open(u, n)
    }

    /** The test reel is 36 clips joined together, so its joins and camera positions come from a small table. */
    private fun reel(): Map<Int, Double> = if (!name.startsWith("reel1080")) emptyMap() else
        assets.open("reel_setup.csv").bufferedReader().readLines().drop(1).associate { l -> l.split(',').let { it[0].toInt() to it[1].toDouble() } }

    private fun open(u: Uri, n: String) {
        uri = u; name = n
        val joins = reel()
        if (joins.isNotEmpty()) { run(Camera(joins.getValue(0)), joins); return }
        root.removeAllViews()
        add(text("Opening the video...", 18f), top = 24)
        thread {
            try {
                val (first, facts) = Runner.firstPicture(this, u)
                runOnUiThread { if (uri == u) setup(first, facts) }
            } catch (e: Exception) {
                Log.e("NetShot", "opening", e)
                val m = (e as? BadVideo)?.message ?: "Couldn't open that video."
                runOnUiThread { if (uri == u) home(m) }
            }
        }
    }

    private fun setup(first: IntArray, facts: VideoFacts) {
        root.removeAllViews()
        add(text("Line up the camera", 26f, bold = true))
        add(text("Drag the flat line to where the batter's feet touch the ground, and the upright line to the middle of the pitch. This expects the phone chest high, about 7 metres from the batter.", 15f, Ink.soft), top = 4)
        if (facts.rate in 1..50) add(text("This video is ${facts.rate} frames a second. It needs 60, so expect missed shots.", 15f, Ink.out), top = 6)
        val v = PictureView(this).apply {
            setup = true; feet = prefs.getFloat("feet", 1090f); middle = prefs.getFloat("middle", 480f); show(first)
        }
        add(v, 0, 1f, 10)
        add(row(button("Back") { home(null) }, button("Start") {
            prefs.edit().putFloat("feet", v.feet).putFloat("middle", v.middle).apply()
            run(Camera.fromFeet(v.feet.toDouble(), v.middle.toDouble()), emptyMap())
        }), top = 10)
    }

    private fun run(camera: Camera, joins: Map<Int, Double>) {
        answers.clear(); report = null
        root.removeAllViews()
        picture = PictureView(this); ground = FieldView(this).apply { ground = field }
        title = text("Watching...", 24f, Ink.soft, true); detail = text("", 15f); score = text("", 14f, Ink.soft)
        add(picture, 0, 1f)
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0); addView(title); addView(detail); addView(score) }
        add(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ground, LinearLayout.LayoutParams(dp(168), dp(168))); addView(side, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }, top = 10)
        add(button("Stop") { stop(); home(null) }, top = 8)
        val r = Runner(applicationContext, uri!!, camera, joins, Finders.all[finder](), { field }, this)
        runner = r                                           // before starting, or its first messages would be dropped
        r.start()
    }

    private fun stop() { runner?.cancel(); runner = null }

    /** Drops anything still arriving from a run that was stopped. */
    private fun ui(f: () -> Unit) { val r = runner; runOnUiThread { if (r != null && runner === r) f() } }

    // ---------- from the runner ----------
    private var hideAt = 0
    override fun picture(rgb: IntArray, frame: Int) = ui { picture.show(rgb); if (frame > hideAt) picture.track = emptyList() }

    override fun answer(a: Answer) = ui {
        answers += a
        val p = a.result
        hideAt = a.shot.answeredAt + 75
        picture.track = a.shot.track; ground.result = p
        title.text = headline(p); title.setTextColor(if (p.outcome.runs == null) Ink.out else Ink.gold)
        detail.text = String.format(Locale.US, "%.0f km/h towards %s\n%s about %.0f m from the bat", p.speedKmh, p.region, if (p.outcome.runs == null) "would have landed" else "first bounce", maxOf(1.0, p.carry))
        score.text = String.format(Locale.US, "Shot %d, answered in %.2f s\n%.0f%% of re-runs agree", answers.size, a.delay, p.agree * 100)
    }

    override fun failed(message: String) = ui { runner = null; Log.i("NetShot", "FAILED $message"); home(message) }

    override fun finished(r: Report) = ui {
        runner = null; report = r
        Log.i("NetShot", "DONE shots=${r.answers.size} frames=${r.frames}")
        if (auto) File(getExternalFilesDir(null), "result.txt").writeText(log(r))
        done(r)
    }

    private fun headline(p: Prediction): String {
        val o = p.outcome; val f = o.fielder?.name?.lowercase(Locale.US)
        return when (o.runs) {
            null -> if (f == "keeper" || f == "bowler") "Out, caught by the $f" else "Out, caught at $f"
            0 -> "Dot ball"; 1 -> "1 run"; 4 -> "Four"; 6 -> "Six"; else -> "${o.runs} runs"
        }
    }

    private fun log(r: Report) = buildString {
        val waits = r.answers.map { it.delay.toFloat() }
        appendLine("Net Shot 0.1 on ${android.os.Build.MODEL}, ${Finders.all[finder]().name}, $name")
        appendLine(String.format(Locale.US, "hit to answer: middle %.2f s, longest %.2f s", Timing.at(waits, .5), waits.maxOrNull() ?: 0f))
        appendLine(String.format(Locale.US, "per frame: middle %.1f ms, slowest 1%% %.1f ms; search %.1f ms; flight fit %.1f ms", r.perFrame, r.slow, r.find, r.solve))
        appendLine(String.format(Locale.US, "busy %.0f%%, most it fell behind %.2f s, reading the video %.1f ms a frame", r.busy * 100, r.behind, r.decode))
        appendLine("${r.frames} frames, ${r.cracks} cracks heard, ${r.answers.size} shots")
        appendLine("shot,time_s,result,speed_kmh,angle,lift,region,lands_m,points,score,delay_s")
        r.answers.forEachIndexed { i, a ->
            val p = a.result
            appendLine(String.format(Locale.US, "%d,%.2f,%s,%.0f,%.1f,%.1f,%s,%.1f,%d,%.1f,%.2f", i + 1, a.shot.hitFrame / FPS, p.outcome.runs?.toString() ?: "W", p.speedKmh, p.angle, p.lift, p.region, p.carry, a.shot.track.size, a.shot.score, a.delay))
        }
    }

    private fun done(r: Report) {
        root.removeAllViews()
        val runs = r.answers.sumOf { it.result.outcome.runs ?: 0 }; val outs = r.answers.count { it.result.outcome.runs == null }
        add(text(if (r.answers.isEmpty()) "No shots found" else "$runs runs, $outs out", 32f, bold = true))
        add(text("${r.answers.size} shots found", 16f, Ink.soft), top = 2)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        r.answers.forEachIndexed { i, a ->
            list.addView(text(String.format(Locale.US, "%d.  %s  (%.0f km/h, %s)", i + 1, headline(a.result), a.result.speedKmh, a.result.region), 16f, if (a.result.outcome.runs == null) Ink.out else Ink.text).apply { setPadding(0, dp(5), 0, dp(5)) })
        }
        val waits = r.answers.map { it.delay.toFloat() }
        val keeps = r.behind < 1.0
        list.addView(text(String.format(Locale.US, "Speed on this phone\nHit to answer: usually %.2f s, longest %.2f s\nThinking time per frame: %.1f ms (16.7 is the limit for live)\n%s",
            Timing.at(waits, .5), waits.maxOrNull() ?: 0f, r.perFrame, if (keeps) "It keeps up with a live camera." else String.format(Locale.US, "It fell %.1f s behind, so it isn't ready for a live camera.", r.behind)), 15f, Ink.soft).apply { setPadding(0, dp(16), 0, dp(8)) })
        add(ScrollView(this).apply { addView(list) }, 0, 1f, 10)
        add(row(button("Share results") { share(r) }, button("Done") { home(null) }), top = 8)
    }

    private fun share(r: Report) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Net Shot results").putExtra(Intent.EXTRA_TEXT, log(r)), "Share results"))

    // ---------- remembering the field ----------
    private fun saveField() = prefs.edit().putString("field", field.fielders.joinToString(";") { "${it.name},${it.angle},${it.distance}" }).apply()
    private fun loadField() {
        val s = prefs.getString("field", null) ?: return
        try { field = Field(55.0, s.split(';').map { l -> l.split(',').let { Fielder(it[0], it[1].toDouble(), it[2].toDouble()) } }) } catch (_: Exception) { field = Field.standard }
    }
}
