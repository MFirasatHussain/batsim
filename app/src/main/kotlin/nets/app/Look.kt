package nets.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The few building blocks every screen is made from. */
class Look(private val c: Context) {
    fun dp(v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun text(s: String, size: Float, color: Int = Ink.text, bold: Boolean = false) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun shape(fill: Int, edge: Int? = null) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(14).toFloat(); if (edge != null) setStroke(dp(2), edge) }

    /** [main] is the one thing most people should tap on a screen. */
    fun button(s: String, main: Boolean = false, go: () -> Unit = {}) = Button(c).apply {
        text = s; isAllCaps = false; textSize = 17f; minHeight = dp(54); stateListAnimator = null; setPadding(dp(12), 0, dp(12), 0)
        paint(this, main); setOnClickListener { go() }
    }

    fun paint(b: Button, main: Boolean) {
        b.background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape(if (main) Ink.ball else Ink.panel, if (main) null else Ink.edge), null)
        b.setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_enabled), intArrayOf()), intArrayOf(if (main) Ink.ground else Ink.text, Ink.soft)))
        b.typeface = if (main) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    /** Greys a button out as well as switching it off. */
    fun allow(b: Button, on: Boolean) { if (b.isEnabled != on) { b.isEnabled = on; paint(b, on) } }

    /** The same for a button that is never the main one. */
    fun allowPlain(b: Button, on: Boolean) { b.isEnabled = on; b.alpha = if (on) 1f else .5f }

    /** A big tappable panel: what it does, and a line about it. */
    fun card(head: String, line: String, go: () -> Unit) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(14), dp(18), dp(14))
        background = RippleDrawable(ColorStateList.valueOf(0x30FFFFFF), shape(Ink.panel, Ink.edge), null)
        addView(text(head, 19f, bold = true)); addView(text(line, 15f, Ink.soft).apply { setPadding(0, dp(2), 0, 0) })
        isClickable = true; isFocusable = true; contentDescription = "$head. $line"; setOnClickListener { go() }
    }

    fun panel() = column().apply { setPadding(dp(14), dp(12), dp(14), dp(12)); background = shape(Ink.panel) }

    /** Icon over a word, for the tabs and the small home buttons. */
    fun icon(picture: Int, word: String, color: Int = Ink.text, boxed: Boolean = false, go: () -> Unit) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; minimumHeight = dp(56); setPadding(dp(8), dp(8), dp(8), dp(8))
        background = RippleDrawable(ColorStateList.valueOf(0x30FFFFFF), if (boxed) shape(Ink.panel, Ink.edge) else null, shape(-1))
        addView(ImageView(c).apply { setImageResource(picture); setColorFilter(if (boxed) Ink.ball else color) }, LinearLayout.LayoutParams(dp(24), dp(24)))
        addView(text(word, if (boxed) 15f else 13f, color).apply { gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) })
        isClickable = true; isFocusable = true; contentDescription = word; setOnClickListener { go() }
    }

    /** One shot in the results: its number, small, and what it was worth. */
    fun tile(n: Int, s: SavedShot, go: () -> Unit) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; minimumHeight = dp(54)
        background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape(Ink.panel), null)
        addView(text("$n", 12f, Ink.soft).apply { gravity = Gravity.CENTER }); addView(text(s.runs?.toString() ?: "W", 19f, shade(s), true).apply { gravity = Gravity.CENTER })
        isClickable = true; isFocusable = true; contentDescription = "Shot $n, ${s.call}"; setOnClickListener { go() }
    }

    fun row(vararg v: View) = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL
        v.forEachIndexed { i, x -> addView(x, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(10) }) }
    }

    fun column() = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
}

fun LinearLayout.put(v: View, top: Int = 0, height: Int = LinearLayout.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
    addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height, weight).apply { topMargin = (top * resources.displayMetrics.density).toInt() })
