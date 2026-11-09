package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * ROUND 30 (crash recovery) — the crash-loop safe-mode screen.
 *
 * Shown by [SettingsActivity] in front of the ordinary recovery screen when [SafeMode] has just switched things
 * off after a crash loop (see [CrashLoopGuard]). It lists only what was ACTUALLY switched off, says in one line what
 * was not touched, and offers three things: Continue, turn safe mode off again, and the crash history. Deliberately
 * the plainest screen in the app: platform views, no images, no dependency on anything Settings builds, every string a
 * resource (so it follows the in-app language) and no state of its own beyond [SafeMode]'s.
 */
class SafeModeActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    private val BG = Color.parseColor("#000000")
    private val CARD = Color.parseColor("#101018")
    private val FG = Color.parseColor("#F2F2F2")
    private val SUB = Color.parseColor("#8b8ba0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val AMBER = Color.parseColor("#FFA43D")

    private var density = 1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        density = resources.displayMetrics.density
        val d = density
        val result = runCatching { SafeMode.lastResult(this) }.getOrNull()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22*d).toInt(), (28*d).toInt(), (22*d).toInt(), (24*d).toInt())
        }
        col.addView(TextView(this).apply {
            text = getString(R.string.safe_title); textSize = 26f; setTextColor(AMBER)
            setTypeface(null, Typeface.BOLD)
            // Read as a heading by TalkBack, so the screen announces itself.
            accessibilityHeading(this)
        })
        col.addView(TextView(this).apply {
            text = getString(R.string.safe_intro); textSize = 15f; setTextColor(FG)
            setPadding(0, (12*d).toInt(), 0, (12*d).toInt())
        })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = 14*d }
            setPadding((16*d).toInt(), (10*d).toInt(), (16*d).toInt(), (10*d).toInt())
        }
        fun item(label: String) = card.addView(TextView(this).apply {
            text = "•  $label"; textSize = 15f; setTextColor(FG)
            gravity = Gravity.CENTER_VERTICAL; minHeight = (44*d).toInt()
        })
        if (result?.extensionsOff == true) item(getString(R.string.safe_item_ext))
        if (result?.themeReset == true) item(getString(R.string.safe_item_theme))
        if (result?.analyticsOff == true) item(getString(R.string.safe_item_analytics))
        col.addView(card)

        col.addView(TextView(this).apply {
            text = getString(R.string.safe_untouched); textSize = 13f; setTextColor(SUB)
            setPadding(0, (14*d).toInt(), 0, (20*d).toInt())
        })

        col.addView(button(getString(R.string.safe_continue), filled = true) { continueOn() })
        col.addView(button(getString(R.string.safe_undo), filled = false) { undo() })
        col.addView(button(getString(R.string.safe_history), filled = false) {
            startActivity(Intent(this, CrashHistoryActivity::class.java))
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(BG); isFillViewport = true; addView(col)
        })
    }

    private fun accessibilityHeading(v: View) {
        if (android.os.Build.VERSION.SDK_INT >= 28) v.isAccessibilityHeading = true
    }

    private fun button(label: String, filled: Boolean, onTap: () -> Unit): Button =
        Button(this).apply {
            text = label; isAllCaps = false; textSize = 16f
            setTextColor(if (filled) Color.BLACK else ACCENT)
            background = GradientDrawable().apply {
                cornerRadius = 14*density
                if (filled) setColor(ACCENT) else { setColor(Color.TRANSPARENT); setStroke((1*density).toInt().coerceAtLeast(1), ACCENT) }
            }
            minHeight = (52*density).toInt()
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (10*density).toInt() }
            setOnClickListener { onTap() }
        }

    /** Back to Settings; the notice is marked seen first so it is never shown twice for one application. */
    private fun continueOn() {
        runCatching { SafeMode.markNoticeSeen(this) }
        startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    private fun undo() {
        runCatching { SafeMode.undo(this) }
        Toast.makeText(this, R.string.safe_undone, Toast.LENGTH_LONG).show()
        startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    // test-only accessor, mirroring the *ForTest convention elsewhere in the app
    internal fun rootForTest(): View = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
}
