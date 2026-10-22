package xyz.mdhv.clackpad

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import org.json.JSONArray

/**
 * WAVE D / TOOLS TAB CLIPBOARD — ANDROID-FREE LOGIC. Pure-JVM port of the
 * math and data-shaping `renderClipTab()` (and everything it calls) does in
 * `assets/keyboard.html` (~12013-12290): parsing/sorting/filtering the clip
 * list, the P2.3 category classifier, the SAMPLES empty-state fallback, and
 * the coverflow's own geometry (`centerFlowPad`/`applyFlowMag`/
 * `wireLoopingCoverflow`, ~13410-13515). NO ANDROID TYPES — same discipline
 * as [PortraitGeometry.kt]/[ToolsNavLayout] — so every formula here is
 * unit-testable on a plain JVM ([ClipFlowMathTest]) with values pinned
 * against the real browser render (`scripts/tools_panel_ref.mjs --tab
 * clip`).
 *
 * `org.json` (not a hand-rolled parser) is used for [parseClipHistory] only
 * — same call [AppPrivacyRules.kt]/[KbConfig.kt] already make; it is
 * provided by the Android platform at runtime and by
 * `testImplementation("org.json:json:...")` in unit tests (see
 * `app/build.gradle.kts`), so this file still compiles and runs with no
 * Android runtime.
 *
 * UNITS: every geometry constant here is a DESIGN UNIT on the fixed
 * `KBW=1637` canvas (same convention as [PortraitLayout]/[ToolsNavLayout]) —
 * a caller multiplies by `scale = viewWidthPx / KBW` at draw time.
 */
object ClipFlowMath {

    // ─────────────────────────────────────────────────────────────────────
    // Data + parsing — mirrors [ToolsHost.clipHistory]'s exact JSON shape:
    // {"id":String,"text":String,"at":Long,"sensitive":Boolean,"pinned":Boolean}
    // ─────────────────────────────────────────────────────────────────────

    /** One clip, as returned by [ToolsHost.clipHistory]. */
    data class ClipItem(
        val id: String,
        val text: String,
        val at: Long,
        val sensitive: Boolean,
        val pinned: Boolean,
    )

    /**
     * Parse [ToolsHost.clipHistory]'s JSON array, tolerating malformed
     * entries exactly like `renderClipTab()`'s own guard does
     * (`raw.filter(it=>it&&typeof it==='object'&&typeof it.text==='string')`)
     * — a non-object entry, or one missing a string `text`, is skipped
     * rather than crashing the whole parse. Any top-level parse failure
     * (not valid JSON at all) returns an empty list, same as the JS's
     * `try{...}catch(e){clips=[]}`.
     */
    fun parseClipHistory(json: String): List<ClipItem> {
        val arr = try {
            JSONArray(json)
        } catch (e: Exception) {
            return emptyList()
        }
        val out = ArrayList<ClipItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.opt("text") as? String ?: continue
            out += ClipItem(
                id = o.optString("id", ""),
                text = text,
                at = o.optLong("at", 0L),
                sensitive = o.optBoolean("sensitive", false),
                pinned = o.optBoolean("pinned", false),
            )
        }
        return out
    }

    /**
     * Pinned items float to the top, newest-first order preserved within
     * each group. Mirrors `clips.slice().sort((a,b)=>(b.pinned?1:0)-
     * (a.pinned?1:0))` (renderClipTab, ~12030) — JS's `Array.sort` has been
     * spec-guaranteed stable since ES2019, and Kotlin's [sortedByDescending]
     * (a stable `Collections.sort` under the hood) matches that exactly.
     */
    fun sortPinnedFirst(clips: List<ClipItem>): List<ClipItem> = clips.sortedByDescending { it.pinned }

    // ─────────────────────────────────────────────────────────────────────
    // P2.3 category classifier — mirrors classifyClip() (~12272) EXACTLY,
    // same regexes, same check order (link, then email, then number, then
    // the "text" catch-all).
    // ─────────────────────────────────────────────────────────────────────

    private val LINK_RE = Regex("^(https?://|www\\.)\\S+$", RegexOption.IGNORE_CASE)
    private val EMAIL_RE = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
    private val NUMBER_RE = Regex("^[+]?[0-9()\\-.\\s]+$")

    /** One of `"link"|"email"|"number"|"text"` — never persisted, derived
     *  fresh from [text] every render, exactly like the JS. */
    fun classifyClip(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return "text"
        if (LINK_RE.matches(t)) return "link"
        if (EMAIL_RE.matches(t)) return "email"
        if (NUMBER_RE.matches(t) && t.any { it.isDigit() }) return "number"
        return "text"
    }

    /** `CLIP_CATS` (~12280): id/label pairs, in the chip row's own draw order. */
    val CLIP_CATS: List<Pair<String, String>> = listOf(
        "all" to "All",
        "link" to "Link",
        "number" to "Number",
        "email" to "Email",
        "text" to "Text",
    )

    /** Mirrors `if(clipCategoryFilter!=='all') clips=clips.filter(...)`. */
    fun filterByCategory(clips: List<ClipItem>, category: String): List<ClipItem> =
        if (category == "all") clips else clips.filter { classifyClip(it.text) == category }

    /** Mirrors the case-insensitive substring search
     *  (`it.text.toLowerCase().includes(q)`). Blank [query] is a no-op,
     *  matching JS's `if(clipSearchQuery){...}` guard. */
    fun filterBySearch(clips: List<ClipItem>, query: String): List<ClipItem> =
        if (query.isEmpty()) clips else clips.filter { it.text.lowercase().contains(query.lowercase()) }

    // ─────────────────────────────────────────────────────────────────────
    // round-7/item4 — `CLIP_SEARCH_KEYS` (the a-z0-9 in-panel search
    // "keyboard" every tab's own search/text-entry used to draw, mirroring
    // `buildClipSearchKeys()` ~12252) is DELETED: every one of those mini
    // keyboards now hands off to the REAL keyboard instead (see
    // [ToolsHost.openKeyboardSearch] and [KeyboardSearchKind]'s own doc for
    // the full list — CLIP/STICKERS/GIF/TEXT), and nothing in this module
    // draws an on-canvas key grid any more.
    // ─────────────────────────────────────────────────────────────────────
    // Empty-state SAMPLES fallback — the exact five (header, tip) pairs
    // renderClipTab() shows when clipHistory() has never returned anything
    // (~12033-12039).
    // ─────────────────────────────────────────────────────────────────────

    val SAMPLES: List<Pair<String, String>> = listOf(
        "How it works" to "Copy text in any app and it lands here automatically, newest first.",
        "Paste" to "Tap a card, or swipe it up, to drop that text into what you're typing.",
        "Tidy up" to "Swipe a card down to forget it. Everything stays on your device.",
        "Stay hidden" to "Card numbers, one-time codes and long token-looking pastes show as •••• until you tap to reveal them. Nothing is captured at all while a password/incognito field is focused.",
        "Find fast" to "Search the box above, filter by Link / Number / Email / Text, or tap the pin to keep a card forever (once it's not hidden).",
    )

    /**
     * The same five tips, short: what a help card says where the full tip does not fit its height whole (the landscape
     * board's short body, three lines of body text at most) — a tip that ends in an ellipsis is content lost, so the card
     * says less rather than less of it. Keyed by the [SAMPLES] header.
     */
    val SAMPLES_COMPACT: Map<String, String> = mapOf(
        "How it works" to "Copy text in any app: it lands here, newest first.",
        "Paste" to "Tap a card, or swipe it up, to paste it.",
        "Tidy up" to "Swipe a card down to forget it.",
        "Stay hidden" to "Card numbers and codes show as •••• until you tap.",
        "Find fast" to "Filter with the tabs, or pin a card to keep it.",
    )

    // ─────────────────────────────────────────────────────────────────────
    // Coverflow geometry. The slot/scroll model still mirrors
    // centerFlowPad()/applyFlowMag()/wireLoopingCoverflow() (~13410-13515):
    // slots sit [PITCH] apart in a linear scroll space, and a card's scale
    // falls off geometrically with its distance (in slots) from the
    // viewport centre. The SIZES and where each card is drawn come from the
    // user's edited reference (refs/ref_clip.png, 1216 px wide, so
    // 1 du = 0.7428 px there), not from keyboard.html's `.cpclip-card` CSS
    // — see each constant's own doc.
    // ─────────────────────────────────────────────────────────────────────

    /** The centred card's width — 477 px in the reference. (Was
     *  `.cpclip-card{width:573px}`; the reference scales the whole card,
     *  content included, up by ~1.12 — see [ClipTabView]'s
     *  `CARD_CONTENT_W`.) */
    const val CARD_W = 642f

    /** `.cpclip-card{height:88%}` (~1597) of the flow's own height. */
    const val CARD_HEIGHT_FRAC = 0.88f

    /** Each slot further from centre multiplies a card's scale by this —
     *  the reference's card heights step 433 -> 382 -> 340 px. (Was
     *  keyboard.html's `FLOW_FALLOFF=0.70`.) */
    const val FLOW_FALLOFF = 0.886f

    /** `FLOW_MINSCALE` (~13425): the floor a very-distant card's scale
     *  never drops below. */
    const val FLOW_MINSCALE = 0.34f

    /** Cards stay opaque out to this many slots from centre, then fade out
     *  over one more slot — so at rest five show (the centred one and two
     *  each side, as in the reference), and the backmost one never pops in
     *  or out mid-drag. */
    const val VISIBLE_SLOTS = 2f

    /**
     * The slot pitch — and so the distance between the centred card's
     * centre and each immediate neighbour's (~250 px in the reference).
     * A drag moves the flow 1:1 in this slot space, so the centred card
     * tracks the finger exactly.
     *
     * The cards OVERLAP (the neighbour's inner part tucks under the centred
     * card, which is painted on top), like a classic Cover Flow — this
     * deliberately replaces round-12/item4's no-overlap `CARD_GAP` spacing:
     * the newest edited reference shows overlapping cards.
     */
    const val PITCH = 337f

    /** Centre-to-centre distance between consecutive cards BEYOND the
     *  immediate neighbours — the outer cards stack tighter behind each
     *  other (the reference's second card out sits ~396 px from centre, not
     *  2 x 250). See [cardOffset]. */
    const val SIDE_PITCH = 196f

    /** Where a card [signedSlots] slots from the viewport centre is drawn,
     *  relative to that centre: linear at [PITCH] per slot out to the
     *  immediate neighbours, then [SIDE_PITCH] per slot beyond. Continuous,
     *  so a drag never makes a card jump. */
    fun cardOffset(signedSlots: Float): Float {
        val t = abs(signedSlots)
        val mag = if (t <= 1f) t * PITCH else PITCH + (t - 1f) * SIDE_PITCH
        return if (signedSlots < 0f) -mag else mag
    }

    /** Symmetric end-padding so the first/last card can reach dead-centre.
     *  Mirrors `centerFlowPad()` (~13410-13414):
     *  `Math.max(24, Math.round((flow.clientWidth-cardW)/2))` — JS's
     *  `Math.round` rounds half toward `+Infinity`, same as
     *  [kotlin.math.roundToInt] for the non-negative values a flow width
     *  ever produces here. */
    fun centerPad(flowWidth: Float): Float = max(24f, ((flowWidth - PITCH) / 2f).roundToInt().toFloat())

    /** One rendered card frame: [centerX] is where this card's centre sits
     *  in the flow's OWN viewport (i.e. already resolved for the given
     *  `scrollLeft` — a caller draws at `centerX ± width/2`, never adds
     *  `scrollLeft` itself again). [distance] is in PITCHES (a float — 0 at
     *  the centred card, growing continuously while the user drags, unlike
     *  [isCenter] which is only ever true for the single nearest slot).
     *  [opacity] is 1 out to [VISIBLE_SLOTS], then fades to 0 over one more
     *  slot: the cards overlap, so only the backmost card on either side —
     *  with nothing but background behind it — is ever translucent. */
    data class CardFrame(
        val index: Int,
        val centerX: Float,
        val width: Float,
        val height: Float,
        val opacity: Float,
        val distance: Float,
        val isCenter: Boolean,
    )

    /**
     * The coverflow magnifier: geometric falloff by distance-in-slots from
     * the viewport's own centre (`scrollLeft + flowWidth/2`), floored at
     * [FLOW_MINSCALE] — same rule as `applyFlowMag()` (~13426-13458) — with
     * each card drawn at [cardOffset] from that centre. [itemCount] is the
     * FLAT render-list length (already tripled by the caller for a looping
     * coverflow — this function itself knows nothing about looping, same as
     * `applyFlowMag` itself, which just iterates `flow.children`). Returns
     * one [CardFrame] per index, in the same order.
     */
    fun computeCardFrames(itemCount: Int, flowWidth: Float, flowHeight: Float, scrollLeft: Float): List<CardFrame> {
        if (itemCount <= 0) return emptyList()
        val pad = centerPad(flowWidth)
        val vc = scrollLeft + flowWidth / 2f
        var centerIndex = 0
        var bestD = Float.MAX_VALUE
        val signed = FloatArray(itemCount)
        for (i in 0 until itemCount) {
            val slotCenter = pad + i * PITCH + PITCH / 2f
            signed[i] = (slotCenter - vc) / PITCH
            val d = abs(slotCenter - vc)
            if (d < bestD) {
                bestD = d
                centerIndex = i
            }
        }
        val baseH = flowHeight * CARD_HEIGHT_FRAC
        return (0 until itemCount).map { i ->
            val dist = abs(signed[i])
            val scale = max(FLOW_MINSCALE, FLOW_FALLOFF.pow(dist))
            CardFrame(
                index = i,
                centerX = flowWidth / 2f + cardOffset(signed[i]),
                width = CARD_W * scale,
                height = baseH * scale,
                opacity = (1f - (dist - VISIBLE_SLOTS)).coerceIn(0f, 1f),
                distance = dist,
                isCenter = i == centerIndex,
            )
        }
    }

    /** The `scrollLeft` that puts slot [index] exactly dead-centre. Mirrors
     *  `centerStripOn()` (~4993-4996): `el.offsetLeft + el.offsetWidth/2 -
     *  strip.clientWidth/2`, with `el.offsetLeft` = `centerPad + index*PITCH`
     *  and `el.offsetWidth` = [PITCH] (every slot is the same fixed
     *  width). */
    fun scrollLeftForCenteredIndex(index: Int, flowWidth: Float): Float =
        centerPad(flowWidth) + index * PITCH + PITCH / 2f - flowWidth / 2f

    /** [computeCardFrames] pre-centred on [centerIndex] — the "at rest,
     *  fully snapped" frame a static render (no finger on the glass) always
     *  shows. Equivalent to calling [computeCardFrames] with
     *  `scrollLeft = `[scrollLeftForCenteredIndex]`(centerIndex, flowWidth)`,
     *  which is exactly what this does. */
    fun cardFramesAtRest(itemCount: Int, flowWidth: Float, flowHeight: Float, centerIndex: Int): List<CardFrame> =
        computeCardFrames(itemCount, flowWidth, flowHeight, scrollLeftForCenteredIndex(centerIndex, flowWidth))

    // ─────────────────────────────────────────────────────────────────────
    // Looping (3-copy) coverflow — mirrors renderClipTab()'s `loop`
    // construction (~12093-12094, ~12051) and wireLoopingCoverflow()'s wrap
    // rule (~13472-13514), minus the runaway-wrap-guard/touch bookkeeping
    // (that's an interactive-View concern, not math).
    // ─────────────────────────────────────────────────────────────────────

    /** `loop=clips.length>1` (~12093) — a single item can't meaningfully
     *  loop. [setLen] is the UNIQUE item count (clips, or [SAMPLES]'s 5). */
    fun shouldLoop(setLen: Int): Boolean = setLen > 1

    /** The FLAT render-list length: three copies while [shouldLoop], the
     *  bare list otherwise. Mirrors `loop?clips.concat(clips,clips):clips`
     *  (~12094) / `SAMPLES.concat(SAMPLES,SAMPLES)` (~12051). */
    fun renderCount(setLen: Int): Int = if (shouldLoop(setLen)) setLen * 3 else setLen

    /** The index (into the FLAT render list) a fresh render starts centred
     *  on: the first slot of the MIDDLE copy while looping, else the true
     *  first slot. Mirrors `slots[loop?clips.length:0]` (~12185) /
     *  `sampleSlots[SAMPLES.length]` (~12062). */
    fun startIndex(setLen: Int): Int = if (shouldLoop(setLen)) setLen else 0

    /**
     * Given the current `scrollLeft` of a [setLen]-item-per-copy, 3-copy
     * looping flow, the `scrollLeft` to silently jump to instead — or
     * [scrollLeft] itself unchanged if the centred card is still within the
     * middle copy and no wrap is needed. Mirrors `wireLoopingCoverflow`'s
     * per-scroll check (~13491-13513): once the viewport centre drifts
     * outside slots `[setLen, 2*setLen-1]`, jump back by exactly one copy's
     * width (`oneSet`) so browsing past either end wraps instead of hitting
     * the true (padded) edge of the tripled list.
     */
    fun wrappedScrollLeft(scrollLeft: Float, flowWidth: Float, setLen: Int): Float {
        if (!shouldLoop(setLen)) return scrollLeft
        val oneSet = setLen * PITCH
        if (oneSet <= 0f) return scrollLeft
        val pad = centerPad(flowWidth)
        val midStart = pad + setLen * PITCH
        val midEnd = pad + (2 * setLen) * PITCH
        val center = scrollLeft + flowWidth / 2f
        return when {
            center < midStart -> scrollLeft + oneSet
            center > midEnd -> scrollLeft - oneSet
            else -> scrollLeft
        }
    }
}
