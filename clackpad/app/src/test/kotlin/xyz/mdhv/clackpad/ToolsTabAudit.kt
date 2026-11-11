package xyz.mdhv.clackpad

import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * The Tools Panel's type-scale audit, one engine for every tab ([ToolsTypeScaleTest] runs it at 1215 px xxhdpi and
 * at 288 dpi; the landscape and table tests reuse it). A case is ONE tab in ONE state; the engine draws it onto a
 * [TextCensus] and checks, from what was actually drawn rather than from constants:
 *
 *  - every BODY run is at least the floor (14 sp on the 405 dp phone = 42 px at 1215 px wide; a case may name a
 *    lower floor and must say why — never under 12 sp),
 *  - every LABEL is at most 0.83 x (+ 0.02) the smallest body of its tab and at least 11 sp, never larger than the text
 *    it labels; every CAPTION is at least 11 sp and no larger than the label (or the body, when there is no label),
 *  - nothing is clipped: each run lies inside the tab's body horizontally (and vertically unless the tab scrolls),
 *  - no two runs print over each other,
 *  - text a case fences (the Generator's preview box, say) stays wholly inside its fence, and a case that must show its
 *    text whole (the Clipboard's help cards) draws no ellipsis,
 *  - every control's touch box is at least 44 dp each way (a case lists the controls it cannot, with the reason).
 *
 * Runs a case marks EXEMPT are the ones that are not type in the scale's sense: icon glyphs (▶ ✕), emoji and symbol
 * grids, a headword (the entry's title), the language tiles (painted by [LangTilePainter]), ghost words behind the
 * Dictionary landing, and the cards of a coverflow beside the one in front (smaller by the flow's own falloff).
 */
internal enum class Role { BODY, LABEL, CAPTION, EXEMPT }

/** The panel under test and how to let it settle: a portrait board ([DeviceParityHarness]) or a landscape one. */
internal interface AuditFixture {
    val service: HorizKeebService
    val panel: NativeToolsPanel
    fun settle()
}

/** A board to audit on: builds fixtures, opens tabs, and says which floors its density allows. */
internal interface AuditEnv {
    val name: String
    /** px per dp. */
    val density: Float
    /** px per sp the floors are measured in: 3 on the 405 dp portrait phone (the du are calibrated on it, at either density). */
    val pxPerSp: Float
    /** The least a body may be, sp, on this board, and a label or caption (11 sp on the phone). */
    val bodyFloorSp: Float
    val labelFloorSp: Float
    /** The least ANY floor above may be set to (11 sp; a 640 dp landscape phone's measured state goes lower, and says so). */
    val hardFloorSp: Float
    /** The least a control's short side may be, dp (44; a 91 dp tall body cannot hold 44 dp rows twice over). */
    val hitFloorDp: Float
    val floorNote: String
    fun build(seed: (android.content.SharedPreferences.Editor) -> Unit = {}): AuditFixture
    fun open(f: AuditFixture, tab: String)
    /** A tab the Trackpad Row opens with no nav of its own (One-handed, Clipboard on a board whose row has the button). */
    fun row(f: AuditFixture, token: String, tab: String)
}

/** A text matcher: exact strings, a prefix when the string ends with `*`, or a regex when it starts with `re:`. */
internal class Texts(vararg val items: String) {
    private val regexes = items.filter { it.startsWith("re:") }.map { Regex(it.removePrefix("re:")) }
    fun matches(t: String): Boolean =
        regexes.any { it.matches(t) } || items.any { !it.startsWith("re:") && (if (it.endsWith("*")) t.startsWith(it.dropLast(1)) else it == t) }
}

internal class AuditCase(
    val name: String,
    val labels: Texts = Texts(),
    val captions: Texts = Texts(),
    val exempt: Texts = Texts(),
    /** Text runs at or under this alpha are ghosts (decoration), not type. */
    val ghostAlpha: Int = 0,
    /** Runs at least this big are titles (the Dictionary's headword): bigger than body by design, not part of the scale. */
    val titleAbovePx: Float = Float.MAX_VALUE,
    /** The tab draws no text at all in this state (the GIF grid is cells), so there is nothing to size. */
    val allowNoText: Boolean = false,
    /** A coverflow: runs of the same role smaller than 97% of the largest are the cards beside the one in front. */
    val coverflow: Boolean = false,
    /** The tab scrolls: text may run past the bottom of the body. */
    val scrolls: Boolean = false,
    /** The tab has a strip that scrolls sideways: a label may run off its right edge. */
    val hscrolls: Boolean = false,
    /** The body floor in sp where this tab must go lower than the board's (never under 12), with the reason. */
    val bodyFloorSp: Float? = null,
    val floorReason: String = "",
    /** Controls' touch boxes: name to rect in px, panel coordinates. */
    val hits: (AuditFixture) -> List<Pair<String, RectF>> = { emptyList() },
    /** Controls that cannot be 44 dp, by name prefix, with why. */
    val hitExceptions: Map<String, String> = emptyMap(),
    /** Boxes the text must stay inside: name to rect in px, panel coordinates. A run (of ANY role, an exempt one too) whose
     *  vertical middle lies in a box's band and which touches it horizontally must lie wholly inside it (a neighbour's label
     *  that does not touch the box is not its text). */
    val within: (AuditFixture) -> List<Pair<String, RectF>> = { emptyList() },
    /** The state must show its text whole: no drawn run may end in (or hold) an ellipsis. */
    val noEllipsis: Boolean = false,
    /** No assertions (another agent owns the tab), the numbers are still reported. */
    val reportOnly: Boolean = false,
    /** The tab's own pre-census step (the Dictionary draws its entry through a recording unless told not to). */
    val prepare: (AuditFixture) -> Unit = {},
)

internal object ToolsTabAudit {

    class Row(
        val case: String, val bodyMinPx: Float, val bodyMaxPx: Float, val labelPx: Float, val captionPx: Float,
        val minHitDp: Float, val bodyRuns: Int,
    )

    class Result(val rows: Row, val failures: List<String>, val dump: List<String>)

    /** [v]'s own rect in [root]'s coordinates, through every ancestor's offset and scroll (a scrolling list's rows are
     *  measured whole, not by the part of them the viewport shows). */
    fun hitRectIn(root: View, v: View): RectF {
        fun originOf(view: View): Pair<Float, Float> {
            var x = 0f; var y = 0f
            var cur: View = view
            while (cur !== root) {
                val parent = cur.parent as? View ?: break
                x += cur.left - parent.scrollX
                y += cur.top - parent.scrollY
                cur = parent
            }
            return x to y
        }
        val (x, y) = originOf(v)
        return RectF(x, y, x + v.width, y + v.height)
    }

    /** Every clickable view under [tab]: its touch box in the panel's coordinates, named by its text or description. */
    fun clickables(panel: View, tab: View): List<Pair<String, RectF>> {
        val out = ArrayList<Pair<String, RectF>>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v.isClickable && v.width > 0 && v.height > 0 && v !== tab) {
                val name = (v as? android.widget.TextView)?.text?.toString()?.takeIf { it.isNotBlank() }
                    ?: v.contentDescription?.toString() ?: v.javaClass.simpleName
                val r = hitRectIn(tab, v)
                if (!r.isEmpty) {
                    // into the panel's coordinates
                    r.offset(tab.left.toFloat(), tab.top.toFloat())
                    out += name to r
                }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(tab)
        return out
    }

    /** The scale-based role of every drawn run, with a coverflow's neighbours exempted. */
    private fun roles(runs: List<TextCensus.Run>, c: AuditCase): List<Pair<TextCensus.Run, Role>> {
        val roled = runs.map { r ->
            val role = when {
                c.ghostAlpha > 0 && r.alpha <= c.ghostAlpha -> Role.EXEMPT
                r.sizePx >= c.titleAbovePx -> Role.EXEMPT
                c.exempt.matches(r.text) -> Role.EXEMPT
                c.labels.matches(r.text) -> Role.LABEL
                c.captions.matches(r.text) -> Role.CAPTION
                else -> Role.BODY
            }
            r to role
        }
        if (!c.coverflow) return roled
        // the card in front: the biggest of each role (text of the neighbours is the same text, smaller by the falloff)
        val top = Role.values().associateWith { role -> roled.filter { it.second == role }.maxOfOrNull { it.first.sizePx } ?: 0f }
        return roled.map { (r, role) -> if (role != Role.EXEMPT && r.sizePx < top.getValue(role) * 0.97f) r to Role.EXEMPT else r to role }
    }

    /**
     * Audits [f] (the tab already open and settled) as [c]; [density] is the display density (px per dp), [widthPx] the
     * board's width. [floorPx] overrides the body floor for a landscape board (14 sp is only defined on the portrait phone).
     */
    fun audit(f: AuditFixture, c: AuditCase, env: AuditEnv, runs: List<TextCensus.Run>? = null): Result {
        val density = env.density
        val scalePxPerSp405 = env.pxPerSp
        c.prepare(f)
        f.settle()
        val scale = f.panel.scaleForTest()
        val b = f.panel.bodyBoundsForTest()
        val bodyL = b.x * scale; val bodyT = b.y * scale
        val bodyR = (b.x + b.w) * scale; val bodyB = (b.y + b.h) * scale
        val all = runs ?: TextCensus.of(f.panel).runs
        // text the canvas clip hides altogether (a wheel's item scrolled out of sight) is not on screen
        fun visible(r: TextCensus.Run): Boolean = r.clip == null || RectF(r.left, r.top, r.right, r.y).intersect(r.clip)
        val inBody = all.filter { it.x >= bodyL - 1 && it.x <= bodyR + 1 && it.y >= bodyT - 1 && it.y <= bodyB + 1 && visible(it) }
        val roled = roles(inBody, c)
        val failures = ArrayList<String>()
        val dump = ArrayList<String>()
        fun fail(m: String) { failures += "${c.name}: $m" }

        val body = roled.filter { it.second == Role.BODY }.map { it.first }
        val label = roled.filter { it.second == Role.LABEL }.map { it.first }
        val caption = roled.filter { it.second == Role.CAPTION }.map { it.first }
        val floorSp = min(c.bodyFloorSp ?: env.bodyFloorSp, env.bodyFloorSp)
        val floorPx = floorSp * scalePxPerSp405
        val minBody = body.minOfOrNull { it.sizePx } ?: 0f
        val maxBody = body.maxOfOrNull { it.sizePx } ?: 0f
        for ((r, role) in roled) dump += "%-8s %s".format(role.name, r.toString())

        if (!c.reportOnly) {
            if (!c.allowNoText && body.isEmpty() && label.isEmpty() && caption.isEmpty()) fail("no text was drawn in the body (${inBody.size} runs in it)")
            for (r in body) if (r.sizePx < floorPx - 0.3f) fail("body \"${r.text}\" is ${"%.1f".format(r.sizePx)} px = ${"%.1f".format(r.sizePx / scalePxPerSp405)} sp, under the ${floorSp} sp floor (${"%.1f".format(floorPx)} px)")
            if (c.bodyFloorSp != null && c.bodyFloorSp < env.bodyFloorSp && c.floorReason.isEmpty()) fail("a body floor under the board's needs a stated reason")
            if (floorSp < env.hardFloorSp) fail("a body floor under ${env.hardFloorSp} sp is never allowed")
            val minLabelPx = env.labelFloorSp * scalePxPerSp405
            val ref = if (body.isNotEmpty()) minBody else Float.NaN
            for (r in label) {
                if (r.sizePx < minLabelPx - 0.3f) fail("label \"${r.text}\" is ${"%.1f".format(r.sizePx / scalePxPerSp405)} sp, under ${env.labelFloorSp} sp")
                if (!ref.isNaN()) {
                    if (r.sizePx > ref * (ToolsType.LABEL_RATIO_MAX + 0.02f)) fail("label \"${r.text}\" ${"%.1f".format(r.sizePx)} px is ${"%.2f".format(r.sizePx / ref)} of the body's ${"%.1f".format(ref)} px (max ${ToolsType.LABEL_RATIO_MAX})")
                    if (r.capPx > body.minBy { it.sizePx }.capPx + 0.05f) fail("label \"${r.text}\" is taller than the body text")
                }
            }
            val captionCeil = when {
                label.isNotEmpty() -> label.maxOf { it.sizePx }
                body.isNotEmpty() -> minBody
                else -> Float.MAX_VALUE
            }
            for (r in caption) {
                if (r.sizePx < minLabelPx - 0.3f) fail("caption \"${r.text}\" is ${"%.1f".format(r.sizePx / scalePxPerSp405)} sp, under ${env.labelFloorSp} sp")
                if (r.sizePx > captionCeil + 0.3f) fail("caption \"${r.text}\" ${"%.1f".format(r.sizePx)} px is larger than the ${if (label.isNotEmpty()) "label" else "body"} ${"%.1f".format(captionCeil)} px")
            }
            // nothing clipped: horizontally inside the tab's body, vertically too unless it scrolls
            for ((r, role) in roled) {
                if (role == Role.EXEMPT) continue
                if (!c.hscrolls && (r.left < bodyL - 1.5f || r.right > bodyR + 1.5f)) fail("\"${r.text}\" runs outside the body: x ${"%.0f".format(r.left)}..${"%.0f".format(r.right)} of ${"%.0f".format(bodyL)}..${"%.0f".format(bodyR)}")
                if (!c.scrolls && (r.top < bodyT - 1.5f || r.y > bodyB + 1.5f)) fail("\"${r.text}\" runs outside the body: y ${"%.0f".format(r.top)}..${"%.0f".format(r.y)} of ${"%.0f".format(bodyT)}..${"%.0f".format(bodyB)}")
            }
            // no two runs print over each other
            val live = roled.filter { it.second != Role.EXEMPT }.map { it.first }
            for (i in live.indices) for (j in i + 1 until live.size) {
                val a = live[i]; val d = live[j]
                val ox = min(a.right, d.right) - max(a.left, d.left)
                val oy = min(a.y, d.y) - max(a.top, d.top)
                if (ox > 3f && oy > 3f) fail("\"${a.text}\" and \"${d.text}\" print over each other (${"%.0f".format(ox)} x ${"%.0f".format(oy)} px)")
            }
        }

        if (!c.reportOnly) {
            // text fenced into a box stays inside it
            for ((boxName, box) in c.within(f)) for ((r, _) in roled) {
                val mid = (r.top + r.y) / 2f
                if (mid < box.top || mid > box.bottom) continue
                if (r.right < box.left || r.left > box.right) continue
                if (r.left < box.left - 1.5f || r.right > box.right + 1.5f || r.top < box.top - 1.5f || r.y > box.bottom + 1.5f) {
                    fail("\"${r.text}\" leaves the $boxName box: x ${"%.0f".format(r.left)}..${"%.0f".format(r.right)} y ${"%.0f".format(r.top)}..${"%.0f".format(r.y)} of ${"%.0f".format(box.left)}..${"%.0f".format(box.right)} x ${"%.0f".format(box.top)}..${"%.0f".format(box.bottom)}")
                }
            }
            if (c.noEllipsis) for ((r, role) in roled) if (role != Role.EXEMPT && r.text.contains('\u2026')) fail("\"${r.text}\" is cut off by an ellipsis")
        }

        // touch boxes
        var minHit = Float.MAX_VALUE
        for ((name, r) in c.hits(f)) {
            val dp = min(r.width(), r.height()) / density
            if (r.isEmpty) continue
            val exc = c.hitExceptions.entries.firstOrNull { name.startsWith(it.key) }
            if (exc == null) minHit = min(minHit, dp)
            if (!c.reportOnly && exc == null && dp < env.hitFloorDp - 0.15f) fail("control \"$name\" is ${"%.1f".format(r.width() / density)} x ${"%.1f".format(r.height() / density)} dp, under ${env.hitFloorDp} dp")
            dump += "HIT      %-28s %5.1f x %5.1f dp%s".format(name, r.width() / density, r.height() / density, exc?.let { "   (exception: ${it.value})" } ?: "")
        }
        val row = Row(
            c.name, minBody, maxBody, label.maxOfOrNull { it.sizePx } ?: 0f, caption.maxOfOrNull { it.sizePx } ?: 0f,
            if (minHit == Float.MAX_VALUE) 0f else minHit, body.size,
        )
        return Result(row, failures, dump)
    }

    fun tsv(rows: List<Row>, sp: Float): String =
        "case\tbody_min_px\tbody_min_sp\tbody_max_px\tlabel_px\tlabel_sp\tcaption_px\tcaption_sp\tmin_hit_dp\tbody_runs\n" +
            rows.joinToString("\n") { r ->
                "%s\t%.1f\t%.1f\t%.1f\t%.1f\t%.1f\t%.1f\t%.1f\t%.1f\t%d".format(
                    r.case, r.bodyMinPx, r.bodyMinPx / sp, r.bodyMaxPx, r.labelPx, r.labelPx / sp, r.captionPx, r.captionPx / sp, r.minHitDp, r.bodyRuns,
                )
            } + "\n"

    fun write(name: String, text: String) {
        val dir = File(DeviceParityHarness.outDir, "census").apply { mkdirs() }
        File(dir, name).writeText(text)
    }
}
