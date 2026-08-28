package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Leitner flashcard review over the Wordbook — a dedicated Activity rather
 * than a mode folded into DictionaryActivity, because the two screens want
 * opposite interaction shapes: Dictionary is a search/browse surface you skim
 * (type, tap a synonym, skim history), Review is a linear one-card-at-a-time
 * flow (recall, reveal, grade, next) with its own back-stack semantics — the
 * system Back button should just leave a review session, not walk a thesaurus
 * trail. Splitting them keeps both simple, and matches how this app already
 * gives every distinct task its own Activity (GameActivity, TypingGameActivity,
 * SettingsActivity, DictionaryActivity) rather than multiplexing modes.
 *
 * Five boxes, five intervals (1/3/7/14/30 days) — see Wordbook.kt for the
 * scheduling itself; this screen only walks the due queue it hands back and
 * reports Got it / Missed.
 */
class ReviewActivity : Activity() {

    private val BG     = Color.parseColor("#000000")
    private val CARD   = Color.parseColor("#101018")
    private val SEG    = Color.parseColor("#15131D")
    private val FG     = Color.parseColor("#F2F2F2")
    private val SUB    = Color.parseColor("#8b8ba0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val GREEN  = Color.parseColor("#3DD68C")
    private val RED    = Color.parseColor("#E5484D")
    private val BORDER = Color.parseColor("#23202F")

    private var density = 1f
    private val main = Handler(Looper.getMainLooper())

    // The due queue for this session, most-overdue first. Popped from the
    // front as cards are graded — not re-queried from Wordbook mid-session, so
    // grading one card can't reshuffle the position of the ones after it.
    private val queue = ArrayDeque<Wordbook.Entry>()
    private var revealed = false
    private var lookupEpoch = 0

    private lateinit var root: LinearLayout
    private lateinit var cardHolder: LinearLayout
    private lateinit var remainingLabel: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        density = resources.displayMetrics.density
        val d = density

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((18*d).toInt(), (16*d).toInt(), (18*d).toInt(), (4*d).toInt())
        }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 28f; setTextColor(FG)
            setPadding(0, 0, (16*d).toInt(), 0); isClickable = true
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = "Review"; textSize = 19f; setTextColor(FG)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL); letterSpacing = 0.02f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        remainingLabel = TextView(this).apply { textSize = 13.5f; setTextColor(SUB) }
        header.addView(remainingLabel)
        root.addView(header)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18*d).toInt(), (12*d).toInt(), (18*d).toInt(), (18*d).toInt())
        }
        cardHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(cardHolder)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // targetSdk 36 draws edge-to-edge; same nav-bar padding fix as
        // DictionaryActivity/SettingsActivity so the grade buttons never sit
        // flush under the gesture bar.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bars.bottom)
            insets
        }

        setContentView(root)
        loadQueue()
    }

    private fun loadQueue() {
        queue.clear()
        queue.addAll(Wordbook.dueEntries(applicationContext))
        revealed = false
        renderCurrent()
    }

    private fun renderCurrent() {
        val n = queue.size
        remainingLabel.text = if (n > 0) "$n due" else ""
        val entry = queue.firstOrNull()
        if (entry == null) {
            renderEmpty()
        } else {
            renderCard(entry)
        }
    }

    // ── empty state ──────────────────────────────────────────────────────────
    private fun renderEmpty() {
        cardHolder.removeAllViews()
        val d = density
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (36*d).toInt(), 0, 0)
        }
        val imgId = resources.getIdentifier("empty_bowl", "drawable", packageName)
        if (imgId != 0) wrap.addView(ImageView(this).apply {
            setImageResource(imgId); scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams((160*d).toInt(), (160*d).toInt()).apply { bottomMargin = (14*d).toInt() }
        })
        wrap.addView(TextView(this).apply {
            text = "All caught up"; textSize = 17f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        wrap.addView(TextView(this).apply {
            text = "Nothing due right now. Look up more words in the Dictionary, " +
                "or come back once your next box is due."
            textSize = 13.5f; setTextColor(SUB); gravity = Gravity.CENTER
            setPadding((10*d).toInt(), (6*d).toInt(), (10*d).toInt(), 0)
        })
        cardHolder.addView(wrap)
    }

    // ── one card ─────────────────────────────────────────────────────────────
    private fun renderCard(entry: Wordbook.Entry) {
        cardHolder.removeAllViews()
        val d = density
        revealed = false

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = 18*d; setStroke((1*d).toInt(), BORDER) }
            setPadding((20*d).toInt(), (28*d).toInt(), (20*d).toInt(), (24*d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (18*d).toInt() }
        }
        card.addView(TextView(this).apply {
            text = "BOX ${entry.box} OF ${Wordbook.BOX_COUNT}"; textSize = 11f; setTextColor(SUB)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.10f
        })
        card.addView(TextView(this).apply {
            text = entry.word; textSize = 28f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, (14*d).toInt(), 0, (14*d).toInt())
        })

        val revealHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        card.addView(revealHolder)

        val revealBtn = pillButton("Tap to reveal", ACCENT, SEG, d)
        revealHolder.addView(revealBtn)
        revealBtn.setOnClickListener {
            revealBtn.visibility = View.GONE
            revealDefinition(entry.word, revealHolder, d)
        }
        cardHolder.addView(card)

        val gradeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            tag = "gradeRow"
        }
        val missed = pillButton("Missed", RED, SEG, d).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = (8*d).toInt() }
            setOnClickListener { grade(entry, correct = false) }
        }
        val gotIt = pillButton("Got it", GREEN, SEG, d).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = (8*d).toInt() }
            setOnClickListener { grade(entry, correct = true) }
        }
        gradeRow.addView(missed)
        gradeRow.addView(gotIt)
        cardHolder.addView(gradeRow)

        // Reveal wires up the buttons once the definition is in — stash the
        // row so revealDefinition can flip it visible without a second lookup.
        revealHolder.setTag(gradeRow)
    }

    private fun revealDefinition(word: String, holder: LinearLayout, d: Float) {
        val epoch = ++lookupEpoch
        holder.addView(TextView(this).apply {
            text = "Looking up…"; textSize = 13f; setTextColor(SUB)
        })
        val ctx = applicationContext
        Thread {
            val entry = Dict.lookup(ctx, word)
            main.post {
                if (epoch != lookupEpoch) return@post
                holder.removeAllViews()
                val sense = entry?.senses?.firstOrNull()
                if (sense != null) {
                    holder.addView(TextView(this).apply {
                        text = posLabel(sense.pos).uppercase(); textSize = 11f; setTextColor(ACCENT)
                        setTypeface(null, Typeface.BOLD); letterSpacing = 0.08f
                        setPadding(0, 0, 0, (4*d).toInt())
                    })
                    holder.addView(TextView(this).apply {
                        text = sense.gloss; textSize = 15.5f; setTextColor(FG); setLineSpacing(0f, 1.15f)
                        gravity = Gravity.CENTER
                    })
                } else {
                    holder.addView(TextView(this).apply {
                        text = "No definition on file for this entry."; textSize = 13.5f; setTextColor(SUB)
                    })
                }
                holder.addView(TextView(this).apply {
                    text = "Full entry ›"; textSize = 13f; setTextColor(ACCENT)
                    setPadding(0, (10*d).toInt(), 0, 0); isClickable = true
                    setOnClickListener {
                        startActivity(Intent(this@ReviewActivity, DictionaryActivity::class.java).putExtra("word", word))
                    }
                })
                revealed = true
                (holder.tag as? LinearLayout)?.visibility = View.VISIBLE
            }
        }.start()
    }

    private fun grade(entry: Wordbook.Entry, correct: Boolean) {
        if (!revealed) return   // buttons are hidden until revealed anyway; guards a stray double-tap
        Wordbook.markResult(applicationContext, entry.word, correct)
        ClackpadWidgetProvider.refreshAllAsync(applicationContext)
        queue.removeFirstOrNull()
        renderCurrent()
    }

    private fun posLabel(pos: String): String = when (pos) {
        "n" -> "noun"; "v" -> "verb"; "adj" -> "adjective"; "adv" -> "adverb"; else -> pos
    }

    private fun pillButton(label: String, fg: Int, bg: Int, d: Float): TextView =
        TextView(this).apply {
            text = label; textSize = 15f; setTextColor(fg); gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply { cornerRadius = 22*d; setColor(bg) }
            setPadding((18*d).toInt(), (12*d).toInt(), (18*d).toInt(), (12*d).toInt())
            isClickable = true
        }
}
