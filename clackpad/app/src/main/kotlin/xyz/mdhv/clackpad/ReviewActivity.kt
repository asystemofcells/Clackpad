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
 * FSRS flashcard review over the Wordbook — a dedicated Activity rather than a
 * mode folded into DictionaryActivity, because the two screens want opposite
 * interaction shapes: Dictionary is a search/browse surface you skim (type, tap
 * a synonym, skim history), Review is a linear one-card-at-a-time flow (recall,
 * reveal, grade, next) with its own back-stack semantics — the system Back
 * button should just leave a review session, not walk a thesaurus trail.
 * Splitting them keeps both simple, and matches how this app already gives every
 * distinct task its own Activity (GameActivity, TypingGameActivity,
 * SettingsActivity, DictionaryActivity) rather than multiplexing modes.
 *
 * Scheduling is FSRS-6 (see `Fsrs.kt`); this screen only walks the due queue
 * `Wordbook` hands back and reports one of the four real grades. The four
 * buttons carry the interval each would schedule ("Good · 4d"), computed
 * fuzz-free so the labels don't shuffle while the user is reading them.
 */
class ReviewActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))


    private val BG     = Color.parseColor("#000000")
    private val CARD   = Color.parseColor("#101018")
    private val SEG    = Color.parseColor("#15131D")
    private val FG     = Color.parseColor("#F2F2F2")
    private val SUB    = Color.parseColor("#8b8ba0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val GREEN  = Color.parseColor("#3DD68C")
    private val RED    = Color.parseColor("#E5484D")
    // Hard needs its own colour between "missed" and "got it"; amber sits in
    // the existing dark palette without introducing a new hue family.
    private val AMBER  = Color.parseColor("#E8A33D")
    private val BORDER = Color.parseColor("#23202F")

    private var density = 1f
    private val main = Handler(Looper.getMainLooper())

    /**
     * Cards graded into a learning/relearning step land only minutes away.
     * Rather than end the session and make the user come back in 60 seconds,
     * anything falling due inside this window is pushed to the back of the
     * queue and seen again in the same sitting — the standard "learn ahead"
     * behaviour. Anything further out leaves the session properly scheduled.
     */
    private val learnAheadMs = 20L * 60 * 1000

    // The session queue. Popped from the front as cards are graded, and never
    // re-queried from Wordbook mid-session, so grading one card can't reshuffle
    // the position of the ones after it.
    private val queue = ArrayDeque<Wordbook.Entry>()
    private var revealed = false
    private var lookupEpoch = 0
    private var gradedThisSession = 0
    private var startingCount = 0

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
        // Off the main thread would be nicer, but this is one indexed SQLite
        // query bounded by the daily review limit (200 rows by default) — the
        // old code read and parsed the whole JSON deck here synchronously.
        queue.addAll(Wordbook.dueEntries(applicationContext))
        startingCount = queue.size
        gradedThisSession = 0
        revealed = false
        renderCurrent()
    }

    private fun renderCurrent() {
        val n = queue.size
        remainingLabel.text = if (n > 0) "$n left" else ""
        val entry = queue.firstOrNull()
        when {
            entry != null -> renderCard(entry)
            gradedThisSession > 0 -> renderComplete()
            else -> renderEmpty()
        }
    }

    // ── empty state ──────────────────────────────────────────────────────────

    /** Nothing was due when the screen opened. */
    private fun renderEmpty() {
        val waiting = Wordbook.dueIgnoringLimits(applicationContext)
        val deck = Wordbook.size(applicationContext)
        val body = when {
            // Distinguish "you're actually finished" from "your daily limit
            // stopped you" — they call for completely different next actions,
            // and silently implying the deck is empty when it isn't is a lie.
            waiting > 0 -> "You've hit today's review limit. $waiting more " +
                (if (waiting == 1) "card is" else "cards are") +
                " waiting — raise the limit in Settings, or come back tomorrow."
            deck == 0 -> "Nothing in your Wordbook yet. Look up any word in the " +
                "Dictionary and it joins the deck automatically."
            else -> "Nothing due right now. Look up more words in the Dictionary, " +
                "or come back when the next card falls due."
        }
        renderMessage("All caught up", body)
    }

    /** The session was worked all the way through. */
    private fun renderComplete() {
        val waiting = Wordbook.dueIgnoringLimits(applicationContext)
        val n = gradedThisSession
        val body = buildString {
            append("You reviewed $n card")
            append(if (n == 1) "" else "s")
            append(". ")
            append(
                if (waiting > 0) "$waiting more still waiting — today's limit is reached."
                else "Nothing else is due; the schedule will bring these back when it's time.",
            )
        }
        renderMessage("Session complete", body)
    }

    private fun renderMessage(title: String, body: String) {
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
            text = title; textSize = 17f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        wrap.addView(TextView(this).apply {
            text = body
            textSize = 13.5f; setTextColor(SUB); gravity = Gravity.CENTER
            setPadding((10*d).toInt(), (6*d).toInt(), (10*d).toInt(), 0)
        })
        wrap.addView(pillButton("Open Dictionary", ACCENT, SEG, d).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (20*d).toInt() }
            setOnClickListener {
                // CLEAR_TOP so arriving here *from* the Dictionary and tapping
                // this brings that screen forward rather than stacking a second
                // copy of it behind this one.
                startActivity(
                    Intent(this@ReviewActivity, DictionaryActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
                )
            }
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
            text = statusLabel(entry); textSize = 11f
            setTextColor(if (entry.isNew) ACCENT else SUB)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.10f
        })
        card.addView(TextView(this).apply {
            text = entry.word; textSize = 28f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, (14*d).toInt(), 0, (14*d).toInt())
        })

        val revealHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        card.addView(revealHolder)

        val gradeRow = buildGradeRow(entry, d)

        val revealBtn = pillButton("Tap to reveal", ACCENT, SEG, d)
        revealHolder.addView(revealBtn)
        revealBtn.setOnClickListener {
            revealBtn.visibility = View.GONE
            revealDefinition(entry.word, revealHolder, d)
        }
        // Tapping anywhere on the card reveals it too — by the time you've
        // decided you know the word, aiming at a pill is friction.
        card.isClickable = true
        card.setOnClickListener { if (!revealed) revealBtn.performClick() }

        cardHolder.addView(card)
        cardHolder.addView(gradeRow)

        // revealDefinition flips the grade row visible once the gloss is in;
        // stash it on the holder so it needs no second lookup to find it.
        revealHolder.setTag(gradeRow)
    }

    /** "NEW" for an unseen card, otherwise its progress bucket and lapse count. */
    private fun statusLabel(entry: Wordbook.Entry): String {
        if (entry.isNew) return "NEW"
        val stage = when (entry.card.state) {
            CardState.LEARNING -> "LEARNING"
            CardState.RELEARNING -> "RELEARNING"
            CardState.REVIEW -> "LEVEL ${entry.box} OF ${Wordbook.BOX_COUNT}"
        }
        return if (entry.lapses > 0) "$stage · ${entry.lapses} lapse${if (entry.lapses == 1) "" else "s"}" else stage
    }

    // ── the four grades ──────────────────────────────────────────────────────

    /**
     * Again / Hard / Good / Easy, each labelled with the interval it would
     * schedule. Hidden until the answer is revealed — grading a card you
     * haven't tried to recall is not a review.
     */
    private fun buildGradeRow(entry: Wordbook.Entry, d: Float): LinearLayout {
        val now = System.currentTimeMillis()
        val projections = Wordbook.projectionsFor(entry.card, now)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        val spec = listOf(
            Grade.AGAIN to ("Again" to RED),
            Grade.HARD to ("Hard" to AMBER),
            Grade.GOOD to ("Good" to GREEN),
            Grade.EASY to ("Easy" to ACCENT),
        )
        for ((i, s) in spec.withIndex()) {
            val (grade, look) = s
            val (label, colour) = look
            val ivl = projections[grade]?.let { Wordbook.formatInterval(it) } ?: ""
            row.addView(
                gradeButton(label, ivl, colour, d).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (i > 0) leftMargin = (6*d).toInt()
                    }
                    setOnClickListener { grade(entry, grade) }
                },
            )
        }
        return row
    }

    /** A grade pill: the grade on top, the interval it buys underneath. */
    private fun gradeButton(label: String, interval: String, colour: Int, d: Float): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = 16*d; setColor(SEG); setStroke((1*d).toInt(), BORDER)
            }
            setPadding((4*d).toInt(), (11*d).toInt(), (4*d).toInt(), (10*d).toInt())
            isClickable = true
            addView(TextView(context).apply {
                text = label; textSize = 14f; setTextColor(colour); setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
            })
            addView(TextView(context).apply {
                text = interval; textSize = 11f; setTextColor(SUB); gravity = Gravity.CENTER
                setPadding(0, (2*d).toInt(), 0, 0)
            })
        }

    // ── reveal ───────────────────────────────────────────────────────────────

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
                        // item2-c: same serif/line-height treatment as
                        // DictionaryActivity's sense cards, so Review and
                        // Dictionary read as one product.
                        text = sense.gloss; textSize = 16.5f; setTextColor(FG)
                        typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
                        setLineSpacing(0f, 1.30f)
                        gravity = Gravity.CENTER
                    })
                    // Synonyms are the other half of "did I actually know this
                    // word" and cost nothing extra — the sense is already read.
                    val syn = sense.syn.filter { !it.equals(word, ignoreCase = true) }.take(6)
                    if (syn.isNotEmpty()) holder.addView(TextView(this).apply {
                        text = syn.joinToString(" · "); textSize = 13f; setTextColor(SUB)
                        gravity = Gravity.CENTER
                        setPadding(0, (8*d).toInt(), 0, 0)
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

    // ── grading ──────────────────────────────────────────────────────────────

    private fun grade(entry: Wordbook.Entry, grade: Grade) {
        if (!revealed) return   // buttons are hidden until revealed anyway; guards a stray double-tap
        val now = System.currentTimeMillis()
        val next = Wordbook.grade(applicationContext, entry.word, grade, now)
        ClackpadWidgetProvider.refreshAllAsync(applicationContext)
        gradedThisSession++
        queue.removeFirstOrNull()
        // A card scheduled into a learning step comes back this sitting rather
        // than ending the session over a one-minute wait; anything further out
        // is properly scheduled and leaves the queue.
        if (next != null && next.due - now <= learnAheadMs) {
            queue.addLast(entry.copy(card = next, dueAt = next.due))
        }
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
