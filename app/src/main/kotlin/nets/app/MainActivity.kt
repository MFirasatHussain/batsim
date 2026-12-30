package nets.app

import android.Manifest
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import nets.core.*
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : ComponentActivity(), Runner.Listener {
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
    private var testLeft = true
    /** For tests: starts on the standard field and leaves the saved one alone. */
    private var trial = false
    private var trialRules = Rules.T20
    private val look by lazy { Look(this) }
    private var batter: Batter? = null
    private var check: CameraCheck? = null
    private var replay: ReplayView? = null
    private var voice: Voice? = null
    private var listenNow: (() -> Unit)? = null
    private val sessions by lazy { Sessions(this) }
    private var askingCamera = false
    private var wasPlaying = false
    private var back: (() -> Unit)? = null
    /** The test reel's batter is left-handed, whoever the app is set up for. */
    private val leftHanded get() = if (auto) testLeft else name.startsWith("reel1080") && uri != null || batter?.leftHanded ?: true

    private fun dp(v: Int) = look.dp(v)
    private val prefs get() = getSharedPreferences("netshot", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        loadField(); batter = Batter.load(prefs)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ink.ground) }
        root.setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(b.left + dp(16), b.top + dp(12), b.right + dp(16), b.bottom + dp(12)); i
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) { val b = back; if (b != null) b() else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true } }
        home(null)
        if (intent.hasExtra("trial")) { trial = true; field = Field.standard; fielders() }
        // used by the phone and emulator tests: runs a clip from the app's own folder without any tapping, always on the standard field
        intent.getStringExtra("clip")?.let { c -> auto = true; testLeft = intent.getStringExtra("hand") != "right"; field = Field.standard; open(Uri.fromFile(File(getExternalFilesDir(null), c)), c) }
    }

    override fun onDestroy() { runner?.cancel(); check?.stop(); replay?.stop(); voice?.stop(); super.onDestroy() }

    override fun onPause() { super.onPause(); wasPlaying = replay?.playing == true; replay?.play(false); voice?.cut() }

    // ---------- screens ----------
    /** Clears the screen for the next one. [back] is where the phone's back button goes; null leaves the app. */
    private fun page(back: (() -> Unit)?): LinearLayout {
        check?.stop(); check = null; askingCamera = false
        replay?.stop(); replay = null
        voice?.stop(); voice = null; listenNow = null
        this.back = back
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
        root.removeAllViews()
        return root
    }

    private fun welcome() {
        val c = page(null)
        val s = look.column()
        s.put(ImageView(this).apply { setImageResource(R.drawable.icon); scaleType = ImageView.ScaleType.FIT_START }, 24, look.dp(96))
        s.put(look.text("BatSim", 40f, bold = true), 16)
        s.put(look.text("See what your net shots would have scored on a real ground.", 20f), 6)
        for ((head, line) in listOf(
            "Film from behind the bowler" to "Phone upright on a stand, chest high, about 7 metres from the batter.",
            "Set your field" to "Put your fielders where you want them.",
            "Get a call for every shot" to "Where it went, how fast, and the runs. These are estimates, not umpiring.",
        )) { s.put(look.text(head, 18f, Ink.ball, true), 22); s.put(look.text(line, 16f, Ink.soft), 2) }
        s.put(look.text("No account needed. Your videos stay on this phone.", 15f, Ink.soft), 26)
        c.put(ScrollView(this).apply { addView(s) }, height = 0, weight = 1f)
        c.put(look.button("Get started", true) { who(true) }, 12)
    }

    private fun who(first: Boolean) {
        val c = page { if (first) welcome() else home(null) }
        val old = batter
        var left: Boolean? = old?.leftHanded
        var cm = old?.cm ?: 175
        val s = look.column()
        s.put(look.text("Who's batting?", 30f, bold = true), 8)
        s.put(look.text("Name (optional)", 16f, Ink.soft), 20)
        val name = EditText(this).apply {
            setText(old?.name.orEmpty()); textSize = 18f; setTextColor(Ink.text); isSingleLine = true; filters = arrayOf(InputFilter.LengthFilter(24))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_DONE; contentDescription = "Batter's name, optional"; minHeight = look.dp(52)
        }
        s.put(name, 2)
        s.put(look.text("Which way do they bat?", 18f, bold = true), 22)
        s.put(look.text("This decides which side is leg.", 15f, Ink.soft), 2)
        lateinit var next: Button
        val l = look.button("Left-handed"); val r = look.button("Right-handed")
        fun show() {
            look.paint(l, left == true); look.paint(r, left == false)
            l.isSelected = left == true; r.isSelected = left == false
            look.allow(next, left != null)
        }
        l.setOnClickListener { left = true; show() }; r.setOnClickListener { left = false; show() }
        s.put(look.row(l, r), 10)
        s.put(look.text("How tall are they?", 18f, bold = true), 26)
        s.put(look.text("Used to work out how far the phone is from the batter.", 15f, Ink.soft), 2)
        val shown = look.text(Batter.feet(cm), 22f, Ink.ball, true)
        s.put(shown, 10)
        s.put(SeekBar(this).apply {
            min = Batter.SHORT; max = Batter.TALL; progress = cm; minimumHeight = look.dp(48); contentDescription = "Height in centimetres"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, v: Int, user: Boolean) { cm = v; shown.text = Batter.feet(v) }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) {}
            })
        }, 4)
        c.put(ScrollView(this).apply { addView(s) }, height = 0, weight = 1f)
        next = look.button(if (first) "Continue" else "Save", true) {
            batter = Batter(name.text.toString().trim(), left!!, cm).also { it.save(prefs) }
            home(null)
        }
        c.put(next, 12)
        if (!first) tabs(c, 2)
        show()
    }

    /** The three places you can always get to. */
    private fun tabs(c: LinearLayout, on: Int) {
        fun tab(i: Int, picture: Int, word: String, go: () -> Unit) = look.icon(picture, word, if (i == on) Ink.ball else Ink.soft) { if (i != on) go() }.apply { isSelected = i == on }
        c.put(look.row(tab(0, R.drawable.ic_home, "Home") { home(null) }, tab(1, R.drawable.ic_sessions, "Sessions", ::past), tab(2, R.drawable.ic_batter, "Batter") { who(false) }), 8)
    }

    private fun home(problem: String?) {
        uri = null; report = null
        val b = batter ?: return welcome()
        val c = page(null)
        c.put(look.text(if (b.name.isEmpty()) "BatSim" else "Hi ${b.name}", 32f, bold = true), 4)
        if (problem != null) c.put(look.text(problem, 16f, Ink.out), 10)
        val s = look.column()
        val all = sessions.all()
        val last = all.firstOrNull()
        if (last != null) {
            val words = look.column().apply {
                put(look.text("Last session", 14f, Ink.soft)); put(look.text(last.score, 32f, bold = true)); put(look.text("${last.count}, ${last.date}", 14f, Ink.soft), 2)
            }
            s.put(look.card("", "") { results(last) { home(null) } }.apply {
                removeAllViews(); contentDescription = "Last session, ${last.score}, ${last.count}, ${last.date}"
                addView(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(words, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(ShotMap(this@MainActivity, last.shots, last.boundary, last.leftHanded), LinearLayout.LayoutParams(dp(116), dp(116)))
                })
            }, 14)
        } else s.put(look.panel().apply {
            put(look.text("No sessions yet", 19f, bold = true)); put(look.text("Score a video you've filmed from behind the bowler and it'll show up here.", 15f, Ink.soft), 2)
        }, 14)
        s.put(look.button("Score a video", true, ::pick), 14)
        s.put(look.row(look.icon(R.drawable.ic_camera, "Check camera", boxed = true, go = ::camera), look.icon(R.drawable.ic_field, "Set the field", boxed = true, go = { fielders() })), 12)
        if (all.size > 1) {
            s.put(look.text("Earlier", 18f, bold = true), 22)
            all.drop(1).take(3).forEach { e -> s.put(entry(e) { home(null) }, 10) }
        }
        if (Finders.all.size > 1) {
            val f = look.button("")
            fun show() { f.text = "Ball finder: " + Finders.all[finder]().name }
            show(); f.setOnClickListener { finder = (finder + 1) % Finders.all.size; show() }
            s.put(f, 12)
        }
        s.put(look.text("Live scoring isn't in this version yet.", 14f, Ink.soft), 18)
        c.put(ScrollView(this).apply { addView(s) }, height = 0, weight = 1f)
        tabs(c, 0)
    }

    private fun entry(e: Session, back: () -> Unit) = look.card("${e.score}   ${e.count}", "${e.date}\n${e.video}") { results(e, back) }

    private fun past() {
        val c = page { home(null) }
        c.put(look.text("Sessions", 32f, bold = true), 4)
        val s = look.column()
        val all = sessions.all()
        if (all.isEmpty()) s.put(look.text("Nothing here yet. Every video you score is kept here.", 16f, Ink.soft), 10)
        all.forEach { e -> s.put(entry(e, ::past), 12) }
        c.put(ScrollView(this).apply { addView(s) }, 4, 0, 1f)
        tabs(c, 1)
    }

    // ---------- results ----------
    private fun results(e: Session, back: () -> Unit) {
        val c = page(back)
        c.put(look.text(if (e.shots.isEmpty()) "No shots found" else e.score, 36f, bold = true))
        c.put(look.text("${e.count}, ${e.date}", 15f, Ink.soft), 2)
        val s = look.column()
        if (e.shots.isNotEmpty()) {
            val open = { i: Int -> shot(e, i, back) }
            val side = minOf(resources.displayMetrics.widthPixels - dp(32), resources.displayMetrics.heightPixels * 2 / 5)
            s.addView(ShotMap(this, e.shots, e.boundary, e.leftHanded).apply { onPick = open; contentDescription = "Shot map: ${e.score} from ${e.count}" }, LinearLayout.LayoutParams(side, side).apply { gravity = Gravity.CENTER; topMargin = dp(10) })
            s.put(key(e), 8)
            s.put(look.text("Tap a shot to watch it", 15f, Ink.soft), 12)
            e.shots.chunked(6).forEachIndexed { k, some ->
                val row = LinearLayout(this)
                for (i in 0 until 6) {
                    val v = if (i < some.size) look.tile(k * 6 + i + 1, some[i]) { open(k * 6 + i) } else View(this)
                    row.addView(v, LinearLayout.LayoutParams(0, dp(54), 1f).apply { if (i > 0) leftMargin = dp(6) })
                }
                s.put(row, if (k == 0) 8 else 6)
            }
            if (!auto) s.put(look.button("Delete this session") { remove(e, back) }, 24)
        } else s.put(look.text("I couldn't hear and see a clear hit in that video. It needs sound, 60 frames a second, and the ball in view.", 16f, Ink.soft), 12)
        c.put(ScrollView(this).apply { addView(s) }, 8, 0, 1f)
        val done = look.button("Done", true) { back() }
        c.put(if (e.shots.isEmpty()) done else look.row(look.button("Share") { share(e) }, done), 10)
    }

    private fun key(e: Session) = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        fun mark(color: Int, word: String) = addView(look.text("\u25CF $word", 14f, color).apply { setPadding(dp(9), 0, dp(9), 0) })
        if (e.shots.any { it.runs != null && it.runs in listOf(1, 2, 3) }) mark(Ink.ball, "Runs")
        if (e.shots.any { it.runs == 4 || it.runs == 6 }) mark(Ink.gold, "Boundary")
        if (e.shots.any { it.runs == 0 }) mark(Ink.soft, "Dot")
        if (e.shots.any { it.runs == null }) mark(Ink.out, "Out")
    }

    private fun remove(e: Session, back: () -> Unit) {
        AlertDialog.Builder(this).setTitle("Delete this session?").setMessage("The scores and shot map will be gone for good. Your video stays where it is.")
            .setNegativeButton("Keep it", null).setPositiveButton("Delete") { _, _ -> sessions.delete(e); back() }.show()
    }

    /** One shot: the replay, the call, and how much to trust it. */
    private fun shot(e: Session, i: Int, back: () -> Unit) {
        val c = page { results(e, back) }
        val s = e.shots[i]
        val box = FrameLayout(this)
        val slow = look.button("Slow"); val hold = look.button("Pause")
        val r = ReplayView(this, Uri.parse(e.uri), s) {
            box.removeAllViews()
            box.addView(look.text("Can't replay this one. The video has been moved or deleted.", 16f, Ink.soft).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
            box.addView(ShotMap(this, listOf(s), e.boundary, e.leftHanded), FrameLayout.LayoutParams(dp(110), dp(110), Gravity.TOP or Gravity.END))
            slow.visibility = View.GONE; hold.visibility = View.GONE
        }
        replay = r
        fun show() { slow.text = if (r.slow) "Full speed" else "Slow motion"; hold.text = if (r.playing) "Pause" else "Play" }
        slow.setOnClickListener { r.slow = !r.slow; show() }; hold.setOnClickListener { r.play(!r.playing); show() }; show()
        r.contentDescription = "Replay of shot ${i + 1}"
        // the map sits on the corner of the picture, whatever size the picture ends up
        val stage = object : FrameLayout(this) {
            override fun onLayout(ch: Boolean, l: Int, t: Int, rr: Int, b: Int) { super.onLayout(ch, l, t, rr, b); val m = getChildAt(1); m.layout(r.right - m.width - dp(8), r.top + dp(8), r.right - dp(8), r.top + dp(8) + m.height) }
        }
        stage.addView(r, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)); stage.addView(ShotMap(this, listOf(s), e.boundary, e.leftHanded), FrameLayout.LayoutParams(dp(92), dp(92)))
        box.addView(stage, FrameLayout.LayoutParams(-1, -1))

        c.put(look.text("Shot ${i + 1} of ${e.shots.size}", 16f, Ink.soft).apply { gravity = Gravity.CENTER })
        c.put(box, 8, 0, 1f)
        c.put(look.row(hold, slow), 8)
        c.put(look.text(s.call, 26f, shade(s), true), 10)
        c.put(look.text("Towards ${s.region}", 16f, Ink.soft))
        fun fact(name: String, value: String) = look.panel().apply { put(look.text(name, 13f, Ink.soft)); put(look.text(value, 19f, bold = true)) }
        c.put(look.row(fact("Speed", String.format(Locale.US, "%.0f km/h", s.speed)), fact(if (s.runs == null) "Would land" else "First bounce", String.format(Locale.US, "%.0f m", maxOf(1.0, s.bounce))), fact("This call", s.sure)), 8)
        c.put(look.row(look.button("Previous") { shot(e, i - 1, back) }.apply { look.allowPlain(this, i > 0) }, look.button("Next") { shot(e, i + 1, back) }.apply { look.allowPlain(this, i < e.shots.lastIndex) }), 8)
    }

    private fun share(e: Session) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "BatSim results").putExtra(Intent.EXTRA_TEXT, e.words()), "Share results"))

    /** Keeps what was found and shows it. Test runs are shown but not kept. */
    private fun conclude() {
        val shots = answers.map { SavedShot.of(it) }
        val fielders = if (field.fielders.toSet() == Field.standard.fielders.toSet()) "standard" else field.fielders.joinToString(";") { String.format(Locale.US, "%s,%.1f,%.1f", it.name, it.angle, it.distance) }
        val e = Session(System.currentTimeMillis(), name, uri.toString(), leftHanded, batter?.name.orEmpty(), fielders, field.boundary, shots)
        var kept = true
        if (!auto && shots.isNotEmpty()) try { sessions.save(e) } catch (x: Exception) { Log.e("BatSim", "saving", x); kept = false }
        results(e) { home(null) }
        if (!kept) Toast.makeText(this, "Couldn't save this session. The phone may be full.", Toast.LENGTH_LONG).show()
    }

    /** Stopping early still keeps the shots found so far. */
    private fun quit() { stop(); if (answers.isEmpty()) home(null) else conclude() }

    private var rules: Rules
        get() = if (trial) trialRules else Rules.entries.firstOrNull { it.name == prefs.getString("rules", null) } ?: Rules.T20
        set(v) = if (trial) trialRules = v else prefs.edit().putString("rules", v.name).apply()

    /** [note] is shown first, in place of whether the field is legal. */
    private fun fielders(note: String? = null, from: Field? = null) {
        val c = page { home(null) }
        c.put(look.text("Set the field", 30f, bold = true), 8)
        c.put(look.text("Drag a fielder to move them. Leg side is on the ${if (leftHanded) "left" else "right"}.", 16f, Ink.soft), 2)
        val says = look.text("", 16f).apply { minLines = 2; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val f = FieldView(this).apply { leftHanded = this@MainActivity.leftHanded; ground = from ?: field; rules = this@MainActivity.rules; editable = true }
        if (from != null) f.postDelayed({ f.walkTo(field) }, 180)               // once the page has settled, so the move is seen
        fun say(s: String, color: Int = Ink.text) { says.text = s; says.setTextColor(color) }
        fun state() = rules.broken(field).let { b -> if (b.isEmpty()) say("Legal under ${rules.title} rules", Ink.soft) else say(b.joinToString("\n") { it.words }, Ink.out) }
        fun use(g: Field, walk: Boolean = false) { field = g; if (walk) f.walkTo(g) else if (f.ground != g) f.ground = g; saveField() }
        f.onDropped = { g, why -> if (why != null) say("Sent back. $why", Ink.out) else { use(g); state() } }
        c.put(f, 8, 0, 1f)
        c.put(says, 8)

        val law = look.button("Rules: ${rules.title}")
        law.setOnClickListener {
            AlertDialog.Builder(this).setTitle("Which rules?").setSingleChoiceItems(Rules.entries.map { r ->
                r.title + when (r) { Rules.T20 -> ": 5 outside the circle"; Rules.POWERPLAY -> ": 2 outside the circle"; Rules.TEST -> ": anywhere, but 2 behind square on the leg side" }
            }.toTypedArray(), rules.ordinal) { d, i -> rules = Rules.entries[i]; f.rules = rules; law.text = "Rules: ${rules.title}"; state(); d.dismiss() }.show()
        }
        val mic = look.button("Speak")
        val v = Voice(this, { guesses ->
            mic.text = "Speak"; Log.i("BatSim", "heard $guesses")
            val a = Spoken.best(field, rules, guesses)
            if (a?.field != null) { use(a.field!!.walkedFrom(field).let { g -> if (a.words == "Standard field") g else a.field!! }, true); say(a.words, Ink.ball) }
            else say("\u201C${guesses[0]}\u201D\n" + (a?.words ?: "Try \u201Cmove cover to extra cover\u201D."), Ink.out)
        }, { say("\u201C$it\u201D", Ink.soft) }, { words, pack ->
            mic.text = "Speak"; say(words, Ink.out)
            if (pack) AlertDialog.Builder(this).setTitle("Get offline speech?").setMessage("Android needs to download its English speech pack once. After that, voice works without the internet.")
                .setNegativeButton("Not now", null).setPositiveButton("Download") { _, _ -> voice?.fetch(); say("Downloading. Try Speak again in a few minutes.", Ink.soft) }.show()
        })
        voice = v
        fun listen(sound: File? = null) { mic.text = "Stop"; say("Listening. Try \u201Cthird man to short third\u201D or \u201Ca fielder at gully\u201D.", Ink.ball); v.start(sound) }
        mic.setOnClickListener {
            if (v.listening) { v.stop(); mic.text = "Speak"; state() }
            else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen()
            else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
        }
        listenNow = { listen() }
        c.put(look.row(look.button("Ready-made") { plans() }, law), 8)
        c.put(look.row(mic, look.button("Done", true) { home(null) }), 8)
        if (note != null) say(note, Ink.ball) else state()
        // used by tests: a recording in the app's own folder stands in for the microphone
        intent.getStringExtra("speech")?.let { n -> intent.removeExtra("speech"); listen(File(getExternalFilesDir(null), n)) }
    }

    /** The menu of ready-made fields, for whoever is bowling and the batter's hand. */
    private fun plans() {
        val c = page { fielders() }
        c.put(look.text("Ready-made fields", 30f, bold = true), 8)
        c.put(look.text("For a ${if (leftHanded) "left" else "right"}-handed batter. Change that under Batter.", 16f, Ink.soft), 2)
        val list = look.column()
        val picks = ArrayList<Pair<Bowling, Button>>()
        fun use(g: Field, r: Rules, title: String) { val old = field; field = g.walkedFrom(old); rules = r; saveField(); fielders("$title set, with ${r.title} rules", old) }
        fun entry(title: String, about: String, g: Field, r: Rules) = look.card("", "") { use(g, r, title) }.apply {
            removeAllViews(); contentDescription = "$title. $about"
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(look.column().apply { put(look.text(title, 19f, bold = true)); put(look.text(about, 15f, Ink.soft), 2); put(look.text("${r.title} rules", 14f, Ink.soft), 2) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(FieldView(this@MainActivity).apply { leftHanded = this@MainActivity.leftHanded; ground = g }, LinearLayout.LayoutParams(dp(104), dp(104)))
            })
        }
        fun show(b: Bowling) {
            if (!trial) prefs.edit().putString("bowling", b.name).apply()
            picks.forEach { (k, v) -> look.paint(v, k == b); v.isSelected = k == b }
            list.removeAllViews()
            Plan.all(b, leftHanded).forEach { p -> list.put(entry(p.title, p.about, p.field, p.rules), 10) }
            list.put(entry("Standard field", "The all-round field the app starts with", Field.standard, Rules.T20), 10)
        }
        Bowling.entries.forEach { b -> picks += b to look.button(b.title).apply { textSize = 15f; setOnClickListener { show(b) } } }
        c.put(look.row(picks[0].second, picks[1].second), 12)
        c.put(look.row(picks[2].second, picks[3].second, picks[4].second), 8)
        c.put(ScrollView(this).apply { addView(list) }, 4, 0, 1f)
        show(Bowling.entries.firstOrNull { it.name == prefs.getString("bowling", null) } ?: Bowling.FAST_RIGHT)
    }

    // ---------- the camera check ----------
    private fun allowed() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun camera() { if (allowed()) checking() else askCamera() }

    /** Says why before the system asks. [blocked] means Android has stopped asking, so only Settings can turn it on. */
    private fun askCamera(blocked: Boolean = false) {
        val c = page { home(null) }
        askingCamera = true
        c.put(look.text("Let BatSim see the net", 30f, bold = true), 8)
        c.put(look.text("The camera check looks for the batter and measures how far away they are. It doesn't record or save anything.", 17f), 10)
        if (blocked) c.put(look.text("Camera access is off. In Settings, open Permissions, then Camera, and allow it.", 17f, Ink.gold), 16)
        c.put(View(this), height = 0, weight = 1f)
        c.put(look.button(if (blocked) "Open Settings" else "Allow camera", true) {
            if (blocked) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            else requestPermissions(arrayOf(Manifest.permission.CAMERA), 2)
        })
        c.put(look.button("Not now") { home(null) }, 10)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(code: Int, names: Array<String>, results: IntArray) {
        @Suppress("DEPRECATION") super.onRequestPermissionsResult(code, names, results)
        if (code == 3 && results.isNotEmpty()) {
            if (results[0] == PackageManager.PERMISSION_GRANTED) listenNow?.invoke()
            else Toast.makeText(this, "Voice needs the microphone. You can allow it in the phone's Settings, under Apps.", Toast.LENGTH_LONG).show()
        }
        if (code != 2 || results.isEmpty()) return                             // empty means it was interrupted, not refused
        // refused, and Android won't let us explain and ask again: that only happens once it has stopped asking
        if (askingCamera) { if (allowed()) checking() else askCamera(!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) }
    }

    override fun onResume() { super.onResume(); if (wasPlaying) replay?.play(true); wasPlaying = false; if (askingCamera && allowed()) checking() }

    private fun checking() {
        val b = batter ?: return welcome()
        val c = page { home(null) }
        c.put(look.text("Camera check", 26f, bold = true))
        c.put(look.text("Ask the batter to stand up straight at the crease, inside the dashed box.", 15f, Ink.soft), 2)
        val phone = look.text("", 16f); val person = look.text("", 16f); val speed = look.text("", 16f)
        var last: Sighting? = null
        lateinit var watcher: CameraCheck
        val save = look.button("Not ready yet", true) {
            val v = last
            if (v?.body != null && v.distance != null) {
                prefs.edit().putFloat("cam_metres", v.distance.toFloat()).putFloat("cam_feet", Ready.feet(v.body).toFloat()).putFloat("cam_lens", watcher.lens.toFloat()).apply()
                home(null)
            }
        }
        look.allow(save, false)
        fun line(t: TextView, good: Boolean, s: String) { val n = (if (good) "\u2713  " else "\u2022  ") + s; if (t.text.toString() != n) { t.text = n; t.setTextColor(if (good) Ink.ball else Ink.gold) } }
        watcher = CameraCheck(this, b, { v ->
            line(phone, v.held == null, v.held ?: "Phone is upright and still")
            val far = v.distance?.let { String.format(Locale.US, " (%.1f m)", it) }.orEmpty()
            line(person, v.batter == null, (v.batter ?: "Batter is in the right place") + far)
            line(speed, v.fast, if (v.fast) "Camera can film at 60 frames a second" else "This camera doesn't offer 60 frames a second, so expect missed shots")
            if (v.ready) last = v
            look.allow(save, v.ready); save.text = if (v.ready) "Ready, save this spot" else "Not ready yet"
        }, { home(it) })
        check = watcher
        line(phone, false, "Starting the camera"); line(person, false, "Looking for the batter")
        c.put(watcher.view, 10, 0, 1f)
        c.put(phone, 10); c.put(person, 4); c.put(speed, 4)
        c.put(look.row(look.button("Back") { home(null) }, save), 12)
        watcher.start()
    }

    // ---------- scoring a video ----------
    private fun pick() {
        @Suppress("DEPRECATION")
        try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*"), 1) }
        catch (e: ActivityNotFoundException) { home("This phone has no way to pick a video.") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(code, result, data)
        val u = data?.data ?: return
        if (code != 1 || result != RESULT_OK) return
        var n = "video"
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) n = it.getString(0) ?: n }
        // lets saved sessions replay this video after the app is closed
        try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: SecurityException) { Log.w("BatSim", "can't keep access to the video", e) }
        open(u, n)
    }

    /** The test reel is 36 clips joined together, so its joins and camera positions come from a small table. */
    private fun reel(): Map<Int, Camera> {
        // a test run can bring its own table, named after the clip
        val own = File(getExternalFilesDir(null), "$name.csv")
        return if (auto && own.exists()) Camera.joins(own.readLines(), leftHanded)
        else if (!name.startsWith("reel1080")) emptyMap() else assets.open("reel_setup.csv").bufferedReader().use { Camera.joins(it.readLines(), leftHanded) }
    }

    private fun open(u: Uri, n: String) {
        uri = u; name = n
        val joins = reel()
        if (joins.isNotEmpty()) { run(joins.getValue(0), joins); return }  // the batter in the reel is left-handed
        val c = page { home(null) }
        c.put(look.text("Looking for the batter...", 24f, bold = true), 24)
        c.put(look.text("Checking this is filmed from behind the bowler, and which way they bat.", 16f, Ink.soft), 4)
        c.put(ProgressBar(this), 32)
        val who = batter ?: Batter("", true, 175)
        thread {
            try {
                val (first, facts) = Runner.firstPicture(this, u)              // also turns down videos that can't be read
                val g = try { VideoCheck.look(this, u, facts.seconds, who) } catch (e: Exception) { Log.e("BatSim", "looking for a batter", e); null }
                Log.i("BatSim", "CHECK batter=${g?.body != null} left=${g?.left} feet=${g?.body?.let { Ready.feet(it).toInt() }} metres=${g?.body?.let { "%.1f".format(Locale.US, Ready.distance(it, who.metres, VideoCheck.LENS)) }}")
                runOnUiThread { if (uri == u && !isDestroyed) { if (g?.body != null) setup(g.rgb, facts, g.body, g.left) else unsure(g?.rgb ?: first, facts) } }
            } catch (e: Exception) {
                Log.e("BatSim", "opening", e)
                val m = (e as? BadVideo)?.message ?: "Couldn't open that video."
                runOnUiThread { if (uri == u && !isDestroyed) home(m) }
            }
        }
    }

    /** The gate for videos that don't look like a net session. */
    private fun unsure(picture: IntArray, facts: VideoFacts) {
        val c = page { home(null) }
        c.put(look.text("This doesn't look like a net session", 26f, Ink.gold, true), 4)
        c.put(look.text("I couldn't find a batter about 7 metres away in the middle of the picture. Scoring only works on video filmed upright from behind the bowler, so any calls here would be made up.", 16f), 6)
        c.put(PictureView(this).apply { show(picture) }, 12, 0, 1f)
        c.put(look.button("Pick another video", true, ::pick), 12)
        c.put(look.button("It is a net session, carry on") { setup(picture, facts, null) }, 10)
    }

    /** [seen] is the hand the app worked out from the video, or null if it couldn't tell. */
    private fun setup(picture: IntArray, facts: VideoFacts, body: Body?, seen: Boolean? = null) {
        val c = page { home(null) }
        c.put(look.text(if (body != null) "Found the batter" else "Line up the camera", 26f, bold = true))
        c.put(look.text((if (body != null) "Check the flat line is where their feet touch the ground. " else "Drag the flat line to where the batter's feet touch the ground. ") + "Then drag the upright line to the middle of the pitch.", 15f, Ink.soft), 4)
        if (facts.rate in 1..50) c.put(look.text("This video is ${facts.rate} frames a second. It needs 60, so expect missed shots.", 15f, Ink.out), 6)
        val v = PictureView(this).apply {
            setup = true; feet = body?.let { Ready.feet(it).toFloat() } ?: prefs.getFloat("feet", 1090f)
            middle = prefs.getFloat("middle", 480f); show(picture)
        }
        c.put(v, 10, 0, 1f)
        var left = seen ?: leftHanded
        c.put(look.text(if (seen != null) "Looks like a ${if (seen) "left" else "right"}-hander. Tap the other one if that's wrong." else "I couldn't tell which way they bat. Check this is right.", 15f, if (seen != null) Ink.soft else Ink.gold), 8)
        val l = look.button("Left-handed"); val r = look.button("Right-handed")
        fun show() { look.paint(l, left); look.paint(r, !left); l.isSelected = left; r.isSelected = !left }
        l.setOnClickListener { left = true; show() }; r.setOnClickListener { left = false; show() }; show()
        c.put(look.row(l, r), 6)
        c.put(look.row(look.button("Back") { home(null) }, look.button("Start scoring", true) {
            prefs.edit().putFloat("feet", v.feet).putFloat("middle", v.middle).apply()
            // the field pages and the results follow this batter too
            batter = (batter ?: Batter("", left, 175)).copy(leftHanded = left).also { it.save(prefs) }
            run(Camera.fromFeet(v.feet.toDouble(), v.middle.toDouble()).copy(leftHanded = leftHanded), emptyMap())
        }), 10)
    }

    private fun run(camera: Camera, joins: Map<Int, Camera>) {
        answers.clear(); report = null
        val c = page(::quit)
        picture = PictureView(this); ground = FieldView(this).apply { leftHanded = camera.leftHanded; ground = field }
        title = look.text("Watching...", 24f, Ink.soft, true); detail = look.text("", 15f); score = look.text("", 14f, Ink.soft)
        c.put(picture, height = 0, weight = 1f)
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0); addView(title); addView(detail); addView(score) }
        c.put(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ground, LinearLayout.LayoutParams(dp(168), dp(168))); addView(side, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }, 10)
        c.put(look.button("Stop", go = ::quit), 8)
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
        title.text = SavedShot.call(p.outcome.runs, p.outcome.fielder?.name); title.setTextColor(if (p.outcome.runs == null) Ink.out else Ink.gold)
        detail.text = String.format(Locale.US, "%.0f km/h towards %s\n%s about %.0f m from the bat", p.speedKmh, p.region, if (p.outcome.runs == null) "would have landed" else "first bounce", maxOf(1.0, p.carry))
        score.text = String.format(Locale.US, "Shot %d, answered in %.2f s\n%s", answers.size, a.delay,
            if (a.shot.track.size <= SavedShot.FEW) "Shaky: too fast to follow well" else "%.0f%% of re-runs agree".format(Locale.US, p.agree * 100))
    }

    override fun failed(message: String) = ui { runner = null; Log.i("BatSim", "FAILED $message"); if (answers.isEmpty()) home(message) else { conclude(); Toast.makeText(this, message, Toast.LENGTH_LONG).show() } }

    override fun finished(r: Report) = ui {
        runner = null; report = r
        Log.i("BatSim", "DONE shots=${r.answers.size} frames=${r.frames}")
        if (auto) File(getExternalFilesDir(null), "result.txt").writeText(log(r))
        conclude()
    }

    private fun log(r: Report) = buildString {
        val waits = r.answers.map { it.delay.toFloat() }
        appendLine("BatSim 0.6 on ${android.os.Build.MODEL}, ${Finders.all[finder]().name}, $name")
        appendLine(String.format(Locale.US, "hit to answer: middle %.2f s, longest %.2f s", Timing.at(waits, .5), waits.maxOrNull() ?: 0f))
        appendLine(String.format(Locale.US, "per frame: middle %.1f ms, slowest 1%% %.1f ms; search %.1f ms; flight fit %.1f ms", r.perFrame, r.slow, r.find, r.solve))
        appendLine(String.format(Locale.US, "busy %.0f%%, most it fell behind %.2f s, reading the video %.1f ms a frame", r.busy * 100, r.behind, r.decode))
        appendLine("batter ${if (leftHanded) "left" else "right"}-handed, field: " + if (field.fielders.toSet() == Field.standard.fielders.toSet()) "standard" else field.fielders.joinToString { String.format(Locale.US, "%s %.0f deg %.0f m", it.name, it.angle, it.distance) })
        appendLine("${r.frames} frames, ${r.cracks} cracks heard, ${r.answers.size} shots")
        appendLine("shot,time_s,result,speed_kmh,angle,lift,region,lands_m,points,score,delay_s")
        r.answers.forEachIndexed { i, a ->
            val p = a.result
            appendLine(String.format(Locale.US, "%d,%.2f,%s,%.0f,%.1f,%.1f,%s,%.1f,%d,%.1f,%.2f", i + 1, a.shot.hitFrame / FPS, p.outcome.runs?.toString() ?: "W", p.speedKmh, p.angle, p.lift, p.region, p.carry, a.shot.track.size, a.shot.score, a.delay))
        }
    }

    // ---------- remembering the field ----------
    private fun saveField() = if (trial) Unit else prefs.edit().putString("field", field.fielders.joinToString(";") { "${it.name},${it.angle},${it.distance}" }).apply()
    private fun loadField() {
        val s = prefs.getString("field", null) ?: return
        try { field = Field(55.0, s.split(';').map { l -> l.split(',').let { Fielder(it[0], it[1].toDouble(), it[2].toDouble()) } }
            // older versions let these two be moved, so put them back
            .map { f -> if (f.fixed) Field.standard.fielders.first { it.name == f.name } else f }).let { g -> g.copy(fielders = g.fielders.map(g::inside)).named() } } catch (_: Exception) { field = Field.standard }
    }
}
