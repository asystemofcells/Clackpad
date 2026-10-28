package xyz.mdhv.clackpad

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * A small typing-speed game so users can feel out how well Clackpad works for
 * them. Pick a prompt, type it, and we report words-per-minute and accuracy.
 * Fully offline; nothing typed here leaves the device.
 */
class TypingGameActivity : Activity() {

    private val BG     = Color.parseColor("#0C0B14")
    private val FG     = Color.parseColor("#E9E9EC")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val DIM    = Color.parseColor("#9A93C0")

    private val PROMPTS = listOf(
        "the quick brown fox jumps over the lazy dog",
        "pack my box with five dozen liquor jugs",
        "how vexingly quick daft zebras jump",
        "the five boxing wizards jump quickly at dawn",
        "sphinx of black quartz judge my vow",
        "a tactile keyboard makes typing feel effortless and precise",
        "nothing you type ever leaves your phone with clackpad"
    )

    private var prompt = ""
    private var startedAt = 0L
    private var finished = false

    private lateinit var promptView: TextView
    private lateinit var statView: TextView
    private lateinit var input: EditText
    private lateinit var resultView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(pad, pad, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "Typing Speed Test"; textSize = 22f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Type the line below as fast and accurately as you can. The timer starts on your first keystroke."
            textSize = 13f; setTextColor(DIM); setPadding(0, (8*d).toInt(), 0, (16*d).toInt())
        })

        promptView = TextView(this).apply {
            textSize = 22f; setTextColor(FG); setLineSpacing(0f, 1.15f)
            setPadding((14*d).toInt(), (14*d).toInt(), (14*d).toInt(), (14*d).toInt())
            setBackgroundColor(Color.parseColor("#16141F"))
        }
        root.addView(promptView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (14*d).toInt() })

        statView = TextView(this).apply {
            text = "Ready."; textSize = 15f; setTextColor(ACCENT)
            setPadding(0, 0, 0, (10*d).toInt())
        }
        root.addView(statView)

        input = EditText(this).apply {
            hint = "Start typing here…"
            setTextColor(FG); setHintTextColor(Color.parseColor("#666677")); textSize = 18f
            setBackgroundColor(Color.parseColor("#16141F"))
            setPadding((14*d).toInt(), (14*d).toInt(), (14*d).toInt(), (14*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 2
        }
        root.addView(input, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (14*d).toInt() })

        resultView = TextView(this).apply {
            textSize = 16f; setTextColor(FG); setLineSpacing(0f, 1.2f)
        }
        root.addView(resultView)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (18*d).toInt(), 0, 0)
        }
        btnRow.addView(Button(this).apply {
            text = "New line"; isAllCaps = false; setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2A2350"))
            setOnClickListener { newRound() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = (8*d).toInt() }
        })
        btnRow.addView(Button(this).apply {
            text = "Done"; isAllCaps = false; setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2A2350"))
            setOnClickListener { finish() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = (8*d).toInt() }
        })
        root.addView(btnRow)

        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = onTyped(s?.toString() ?: "")
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        setContentView(ScrollView(this).apply { setBackgroundColor(BG); addView(root) })
        // Edge-to-edge (mandatory from targetSdk 36 — see SystemBarInsets.kt).
        // Padded on the inner column rather than the ScrollView so the BG still
        // fills under the bars and the content merely starts below them.
        // includeIme is essential HERE specifically: this is one of the two
        // screens that deliberately raise the system keyboard (FarewellActivity,
        // whose notes field is the other), and with the
        // decor no longer fitting system windows the window stops resizing for
        // it — without the IME inset the keyboard would sit on top of the very
        // EditText being typed into.
        root.padForSystemBars(includeIme = true)
        newRound()
    }

    private fun newRound() {
        // pick a prompt that isn't the current one
        var p = PROMPTS[(SystemClock.uptimeMillis() % PROMPTS.size).toInt()]
        if (p == prompt && PROMPTS.size > 1) p = PROMPTS[((PROMPTS.indexOf(p) + 1) % PROMPTS.size)]
        prompt = p
        promptView.text = prompt
        input.setText("")
        resultView.text = ""
        statView.text = "Ready."
        startedAt = 0L
        finished = false
    }

    private fun onTyped(text: String) {
        if (finished) return
        if (text.isEmpty()) { startedAt = 0L; statView.text = "Ready."; return }
        if (startedAt == 0L) startedAt = SystemClock.uptimeMillis()

        val elapsedMs = SystemClock.uptimeMillis() - startedAt
        val mins = elapsedMs / 60000.0
        val wpm = if (mins > 0) ((text.length / 5.0) / mins).toInt() else 0
        statView.text = "${"%.1f".format(elapsedMs / 1000.0)}s   ·   ~$wpm WPM"

        // Finished when they've typed at least the full prompt length.
        if (text.length >= prompt.length) finishRound(text, elapsedMs)
    }

    private fun finishRound(text: String, elapsedMs: Long) {
        finished = true
        val typed = text.trimEnd()
        val n = Math.min(typed.length, prompt.length)
        var correct = 0
        for (i in 0 until n) if (typed[i] == prompt[i]) correct++
        val accuracy = if (prompt.isNotEmpty()) (correct * 100.0 / prompt.length) else 0.0
        val mins = elapsedMs / 60000.0
        val grossWpm = if (mins > 0) (typed.length / 5.0) / mins else 0.0
        val netWpm = (grossWpm * accuracy / 100.0).coerceAtLeast(0.0)

        // Analytics & Trends: keep the result (only while analytics is on; the collector checks the master switch).
        runCatching {
            AnalyticsCollector.get(this).testResult("speedtest", netWpm, grossWpm, accuracy, elapsedMs / 1000.0, prompt.length.toLong())
        }
        statView.text = "Done in ${"%.1f".format(elapsedMs / 1000.0)}s"
        resultView.text = buildString {
            append("⌨  ${netWpm.toInt()} WPM  (net)\n")
            append("⚡  ${grossWpm.toInt()} WPM  (gross)\n")
            append("🎯  ${"%.0f".format(accuracy)}% accuracy\n")
            append(when {
                netWpm >= 60 -> "Blazing — your thumbs are on fire."
                netWpm >= 40 -> "Solid pace. Clackpad suits you."
                netWpm >= 25 -> "Nice. A little practice and you'll fly."
                else -> "Warming up — give it another go."
            })
        }
        resultView.setTextColor(ACCENT)
    }
}
