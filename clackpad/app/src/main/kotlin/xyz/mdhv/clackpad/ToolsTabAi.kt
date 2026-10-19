package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * WAVE D — THE AI TAB. Register once (e.g. from the host's own init):
 * `ToolsTabAi.register()`.
 */
object ToolsTabAi {
    const val ID = "ai"

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> AiTabView(ctx, host, env) }
    }
}

/**
 * item6-b — ONE MODEL CHIP, as [AiTabView]'s no-model carousel actually
 * draws it: a monogram [mono], a display [name], a default fallback [tag]
 * (used verbatim when [state] is `"locked"` — today's only behaviour, kept
 * unchanged), and the live [state] [AiModelsJson.parse] read off
 * [ToolsHost.aiModels]. [state] is one of:
 *  - `"locked"` (default/fallback) — dimmed, [tag] uppercased, padlock. The
 *    ENTIRE pre-item6-b behaviour; every literal [ToolsTabAi]-companion
 *    `MODELS` entry (and anything a parse failure falls back to) renders
 *    exactly like this, unchanged.
 *  - `"downloaded_off"` — a catalogue model's file is on disk
 *    ([LocalGgufAi.isDownloaded]/`LocalModelAi.isDownloaded`) but
 *    `localmodel_enabled` is off: full brightness, no padlock, "DOWNLOADED —
 *    TAP TO TURN ON" in the theme's glow colour.
 *  - `"downloading"` (+ [pct]) — a live Nooz row with `state=="downloading"`:
 *    full brightness, no padlock, "DOWNLOADING NN%".
 *  - `"key_off"` — a BYO remote key is saved but `byo_enabled` is off: full
 *    brightness, no padlock, "KEY SAVED — TURN ON".
 *  - `"needs_key"` — no BYO key saved at all: amber, padlock kept, "NEEDS
 *    KEY".
 */
data class AiModelChip(val mono: String, val name: String, val tag: String, val state: String = "locked", val pct: Int = 0)

/**
 * item6-b — PURE JSON→[AiModelChip] parsing, deliberately split out of
 * [AiTabView] (which needs `Context`/`Canvas`) so [ToolsTabAiModelsTest] can
 * exercise it on the plain JVM (this project's test classpath already
 * carries a real `org.json` — see `app/build.gradle.kts`'s own comment on
 * `testImplementation("org.json:json:...")` — so no Robolectric is needed
 * here, unlike [ModelCatalogue.parseTiles]). Shape produced by
 * `HorizKeebService.buildAiModelsJson()` (see that function's own doc for
 * where each field comes from):
 * ```
 * [{"mono":String,"name":String,"tag":String,"state":String?,"pct":Int?}, ...]
 * ```
 * `state`/`pct` are optional — a missing `state` parses as `"locked"`
 * (today's only behaviour), a missing `pct` as `0`. Never throws: malformed
 * input (or blank/`""`, [ToolsHost.aiModels]'s own default) yields an empty
 * list, which [AiTabView] treats as "use the literal fallback".
 */
object AiModelsJson {
    fun parse(json: String): List<AiModelChip> {
        if (json.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            val out = ArrayList<AiModelChip>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val mono = o.optString("mono"); val name = o.optString("name")
                if (mono.isEmpty() && name.isEmpty()) continue
                out += AiModelChip(
                    mono = mono, name = name, tag = o.optString("tag"),
                    state = o.optString("state", "locked").ifBlank { "locked" },
                    pct = o.optInt("pct", 0).coerceIn(0, 100),
                )
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }
}

/**
 * Native port of `assets/keyboard.html`'s `renderAiTab()`/`renderAiEmpty()`
 * (~12357-12666), the Translate/tone action cards (`.cpai-cards`/`.cpai-card`,
 * CSS ~1698-1708), the no-model carousel
 * (`.cpai-empty*`/`.cpai-chipm*`, CSS ~1766-1783), and the shared preview
 * sheet `showAiSheet`/`insertAiResult` (~7538-7629, CSS `.cpai-sheet` ~2805-
 * 2815). EVERYTHING IS DRAWN ON CANVAS, IN DESIGN UNITS, exactly like
 * [ClipTabView] — [onDraw] wraps its body in one
 * `canvas.scale(env.scale, env.scale)`; every constant is the literal CSS
 * pixel value; touch is converted back to design units before hit-testing.
 * Flex-row card geometry lives in [AiCardMath] (Android-free, unit tested).
 *
 * ONE DELIBERATE DEPARTURE FROM THE REAL RENDER — WHERE THE PREVIEW SHEET
 * LIVES: in `keyboard.html`, tapping a Translate/tone card calls
 * `hideClipboard()` FIRST (closing the whole tools panel) and only then
 * `doTranslate()`/`doAiRewrite()`, because `aiSheetEl` is a SIBLING of the
 * panel inside the shared `kb` root — it keeps rendering, full-keyboard-
 * height, on top of the now-revealed normal keyboard, independent of the
 * panel's own visibility (~7538-7548). [NativeToolsPanel] gives a tab ONLY
 * its own body rect and stops drawing that rect's subtree entirely once
 * [NativeToolsPanel.close] runs (`visibility=GONE`) — there is no way for a
 * tab (forbidden from touching `NativeToolsPanel.kt`) to keep painting once
 * the panel itself is hidden. So this view does NOT call
 * [ToolsTabEnv.closePanel] before firing a request: the panel stays OPEN,
 * and the sheet is drawn as an overlay filling this tab's OWN body rect
 * instead of the whole keyboard. Functionally equivalent (the user still
 * previews and inserts the same result) with one visible difference: the
 * real keyboard's own keys stay hidden behind the (still-open) tools panel
 * while the request is in flight, rather than being revealed under a
 * translucent sheet — see this wave's report for the same trade-off's
 * write-up.
 *
 * ANOTHER DELIBERATE DEPARTURE — THE NO-MODEL EMPTY STATE'S TIGHT BRANCH IS
 * THE SHIPPED DEFAULT, NOT AN EDGE CASE: at the real geometry this state
 * renders at (a Pro user with no chin — see [ToolsTabAiRenderTest]'s
 * "ai-empty" case), the heading+subtitle+CTA already consume nearly all the
 * space below the Translate card, leaving no room for [CAROUSEL_H]'s full
 * natural carousel height. `scripts/tools_panel_ref_ai.mjs --tab ai-empty`
 * itself renders this exact geometry as a ~5px sliver of chip tops — the
 * JS/CSS reference is ITSELF broken here, not a spec this file should chase
 * back to parity with. So `tab_ai-empty.png` intentionally does NOT (and
 * should never be made to) match that reference: this file instead makes
 * the carousel and its chips size-adaptive (floored at [CAROUSEL_MIN_H] /
 * [CHIP_MIN_SCALE] — see those constants' own docs) so the CTA is never
 * clipped and at least a few chips (badge + name, full-size detail
 * permitting) are always visible. A future parity pass must NOT "fix" this
 * back to match the broken JS sliver.
 *
 * ALSO DEPARTS ON `commitText` VS `commitPastedText` — DELIBERATELY NOT A
 * DEPARTURE, an exact mirror: `insertAiResult()` uses `bridge.commitText`
 * (~7626), not `commitPastedText`, unlike every other tab in this wave that
 * inserts stored/foreign text. The AI rewrite/translation is standing in for
 * text the user is credited with having "typed" (it replaces the exact
 * context the user authored), so P8.1 recovery should treat it the same way
 * — this view calls [ToolsHost.commitText] for Insert, matching the JS
 * exactly, even though every other tab's insert path in this wave uses
 * [ToolsHost.commitPastedText].
 */
class AiTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context), ToolsHostCallbacks {

    private companion object {
        // ── shared empty-message style (.cpclip-empty, CSS ~1576-1577) —
        // used verbatim for the Private Mode message. ──
        const val EMPTY_FONT = 36f
        const val EMPTY_LINE_MULT = 1.42f
        const val EMPTY_PAD_V = 40f
        const val EMPTY_PAD_H = 70f

        // ── .cpai-card content (CSS ~1701-1708) ──
        const val CARD_RADIUS = 30f
        // Icon / gap / label placement is AiCardMath.cardParts' — one icon per card, sized from the
        // card (never past 45 % of its height), the label under it, nothing overlapping. There is
        // no watermark copy of the icon any more: see the note above AiCardMath.cardParts.
        const val CARD_CONTENT_GAP = AiCardMath.CONTENT_GAP // flex column gap between icon and label
        const val ICON_SIZE = AiCardMath.ICON_MAX
        const val LABEL_FONT = 46f
        const val LABEL_LINE_MULT = 1.15f
        const val COL_CARD_BG = 0xFF1B1B1F.toInt()
        /** item6-x4 — how much a pressed card's [COL_CARD_BG] lightens
         *  toward white, the same "pressed" idiom [ToolsTabStickers]/
         *  [ToolsTabSymbols] use for their own cards. */
        const val CARD_PRESS_LIGHTEN = 0.06f
        /** A card with room for a full-size icon, the closed-up gap and the label,
         *  with [CARD_PAD_MIN_V] above and below ([cardMinH]). Shorter cards still work —
         *  [AiCardMath.cardParts] shrinks the icon — but the Pro hint gives way first. */
        const val CARD_GAP_MIN = AiCardMath.CONTENT_GAP_MIN
        const val CARD_PAD_MIN_V = AiCardMath.CONTENT_PAD_V

        // ── Free (non-Pro) users: the tone cards still show, dimmed, with a
        // padlock top-right; tapping one opens Settings at the Pro card
        // instead of firing the tone. A one-line hint sits under the row
        // when there is room for it without squeezing the cards. ──
        const val LOCKED_CONTENT_ALPHA = 0.7f
        const val CARD_LOCK_SIZE = AiCardMath.LOCK_SIZE
        const val CARD_LOCK_INSET = AiCardMath.LOCK_INSET
        const val COL_CARD_LOCK = 0xFF8A8A8A.toInt()
        const val PRO_HINT_H = 36f
        const val PRO_HINT_FONT = 34f
        const val PRO_HINT_LOCK = 30f
        const val PRO_HINT_LOCK_GAP = 12f
        const val COL_PRO_HINT = 0xFF9A9AA2.toInt()
        const val PRO_HINT_TEXT = "Tone & rewrite tools are part of Clackpad Pro"
        /** Names the perk in Settings' "… is part of Clackpad Pro" toast. */
        const val PRO_FEATURE = "AI rewriting"

        // ── item6-x5 — the Translate card's "change target language"
        // affordance: a small chevron + uppercase label at the card's right
        // edge, sized to match the Pro hint's text. Tapping
        // it opens Settings ▸ AI instead of firing a translation — see
        // [drawChangeAffordance]/[hitTranslateChange]. ──
        const val CHANGE_FONT = 30f
        const val CHANGE_PAD_RIGHT = 34f
        const val CHANGE_HIT_W = 240f
        const val COL_CHANGE = 0xFFB9B5D6.toInt()

        // ── .cpai-empty* (no model, CSS ~1766-1783) ──
        const val EMPTY2_GAP = 32f
        const val EMPTY2_PAD_V = 20f
        const val EMPTYH_FONT = 46f
        const val EMPTYSUB_FONT = 30f
        const val EMPTYSUB_LINE_MULT = 1.4f
        const val EMPTYSUB_PAD_H = 90f
        const val CAROUSEL_PAD_V = 10f
        const val CAROUSEL_PAD_H = 44f
        // Chip content height (badge + gap + name + the drawChip's own 10-unit
        // name/tag gap + tag + the chip's own top/bottom padding) PLUS the
        // carousel's own outer vertical padding (CAROUSEL_PAD_V, both sides)
        // — the space [drawEmptyState] must actually reserve for the row,
        // not just the chip's own content (an earlier version of this
        // constant omitted the name/tag gap and the outer padding, so the
        // chip's tag line clipped against its own carousel row).
        const val CAROUSEL_H = 112f + 16f + 30f + 10f + 22f + 28f * 2 + CAROUSEL_PAD_V * 2

        // ── item6-a — THE SHIPPED-DEFAULT TIGHT BRANCH ──
        // At the real geometry this state actually renders at (a Pro user,
        // no chin — see [ToolsTabAiRenderTest]'s own "ai-empty" case, kbw
        // 1637×kbh 800 -> a 586-du tab body), the fixed heading+subtitle+
        // button block alone (measured: 62+92+82=236du) already leaves only
        // ~88du of the ~324du below the Translate card for the WHOLE rest
        // of the empty state — not enough room for a full [CAROUSEL_H]
        // (266du) carousel even at zero gap. That is true in the real
        // browser too (this file's own class doc already documents the JS
        // reference as broken here — a ~5px sliver of chip tops) so this is
        // not a native regression to chase back to parity with keyboard.html;
        // it is the one geometry this tab ships at for every Pro user with
        // no model, and the ORIGINAL formula (floor-to-0) rendered it with
        // an invisible carousel AND a clipped CTA (both cut by
        // [drawEmptyState]'s own row clip). THE FIX: (1) a dedicated pair of
        // tight gap/padding constants (kept separate from [EMPTY2_GAP]/
        // [EMPTY2_PAD_V] so the generous — non-tight — layout is completely
        // untouched) shrink the spacing between heading/subtitle/carousel/
        // button toward zero before anything else gives; (2) the leftover
        // is never allowed to floor all the way to 0 — [CAROUSEL_MIN_H] is
        // the least a chip row is allowed to claim; (3) [drawChip] itself
        // becomes size-ADAPTIVE (badge/name scale down together to whatever
        // the box it's actually given can hold, tag/lock drawn only when
        // they still fit unscaled) rather than assuming its own constants'
        // full natural size always fits — see that function's own doc. The
        // net effect at THIS geometry: badge+name are always shown in full
        // (no clipping) at a reduced size; tag/lock are the first casualty,
        // exactly mirroring [CAROUSEL_H]'s own doc on the carousel being the
        // sacrificial element, just one level deeper (chip DETAIL is now
        // sacrificial before chip PRESENCE is).
        const val CAROUSEL_MIN_H = 64f
        const val EMPTY2_GAP_TIGHT = 6f
        const val EMPTY2_PAD_V_TIGHT = 4f
        /** [drawChip]'s absolute floor on the badge/name scale factor —
         *  purely defensive (a near-zero box would otherwise divide down to
         *  an invisible sliver); at every geometry this file actually ships
         *  at, the computed scale stays comfortably above this. Deliberately
         *  NOT tuned as a "still legible" floor: a scale that leaves the
         *  computed value BELOW this constant would make [drawChip]'s
         *  content taller than the box it was given, and the badge/name
         *  would then be clipped by [drawCarousel]'s own clipRect instead of
         *  shrinking to fit — worse than small-but-whole text. */
        const val CHIP_MIN_SCALE = 0.2f
        const val CHIP_PAD = 28f
        const val CHIP_RADIUS = 26f
        const val CHIP_GAP_INNER = 16f
        const val BADGE_SIZE = 112f
        const val BADGE_RADIUS = 28f
        const val BADGE_FONT = 54f
        const val CHIP_NAME_FONT = 30f
        const val CHIP_TAG_FONT = 22f
        const val LOCK_SIZE = 32f
        const val COL_CHIP_BG = 0xFF141418.toInt()
        const val COL_CHIP_BORDER = 0x14FFFFFF
        const val COL_BADGE_BG = 0xFF26262C.toInt()
        const val COL_BADGE_TEXT = 0xFFD8D8E0.toInt()
        const val COL_CHIP_NAME = 0xFFE6E6EE.toInt()
        const val COL_CHIP_TAG = 0xFF9A95B4.toInt()
        const val COL_LOCK = 0xB3CFCBE6.toInt() // rgba(207,203,230,.7)
        const val CHIP_DIM_ALPHA = 0.55f // filter:grayscale(1) is NOT simulated — see class doc.
        /** item6-b — `"needs_key"`'s colour. Same literal SettingsActivity's
         *  AMBER uses (item6-d's shared state vocabulary — see that class
         *  doc's `stateColor()` note), kept as a plain literal here rather
         *  than a cross-file constant reference since this file may not
         *  depend on SettingsActivity. */
        const val COL_AMBER = 0xFFFFA43D.toInt()

        const val GETBTN_FONT = 34f
        // `.cpai-getbtn{padding:24px 46px}` — a FLAT 24px, unlike the sheet's
        // Cancel/Insert buttons (`calc(26px*var(--keyh,1))`, CSS ~2813): no
        // `calc()`/`--keyh` on this one. Confirmed against a real browser's
        // `getComputedStyle` (`scripts/tools_panel_ref_ai.mjs --tab
        // ai-empty`'s own `btnStyle.padding` dump: `"24px 46px"`, and
        // `btnRect.h`=88 = 24*2 + the ~40px line box a 34px font renders at).
        const val GETBTN_PAD_V = 24f
        const val GETBTN_PAD_H = 46f
        const val GETBTN_RADIUS = 38f
        const val GETBTN_GAP = 16f
        const val GETBTN_ICON = 38f

        // ── .cpai-sheet (CSS ~2805-2815) ──
        const val SHEET_PAD = 40f
        const val SHEET_TTL_FONT = 30f
        const val SHEET_TTL_MARGIN_B = 18f
        const val SHEET_BODY_FONT = 36f
        const val SHEET_BODY_LINE_MULT = 1.42f
        const val SHEET_BODY_PAD = 26f
        const val SHEET_BODY_RADIUS = 18f
        const val SHEET_ROW_GAP = 18f
        const val SHEET_ROW_MARGIN_T = 24f
        const val SHEET_ACT_PAD_V = 26f * 1.2f
        const val SHEET_ACT_RADIUS = 18f
        const val SHEET_ACT_FONT = 34f
        const val COL_SHEET_BG = 0xEE06050D.toInt() // rgba(6,5,13,.93)
        const val COL_SHEET_BODY_BG = 0x0DFFFFFF
        const val COL_SHEET_BODY_BORDER = 0x14FFFFFF
        const val COL_SHEET_BODY_TEXT = 0xFFF2F2F5.toInt()
        const val COL_CXL_BG = 0x14FFFFFF
        const val COL_CXL_TEXT = 0xFFCFCDD8.toInt()
        const val COL_DIM = 0xFF8E89A8.toInt()
        /** item6-i — the tone icon left of the sheet title, and the gap
         *  before the title text. */
        const val SHEET_TTL_ICON = 34f
        const val SHEET_TTL_ICON_GAP = 14f
        /** item6-i — the right-aligned engine-attribution line
         *  ([ToolsHost.aiEngineLabel]), same row as the title. */
        const val SHEET_ATTR_FONT = 22f
        /** item6-i/item6-x3 — the error state's body colour (`#E5484D`). */
        const val COL_SHEET_ERROR = 0xFFE5484D.toInt()

        /** `MODELS` (renderAiEmpty, keyboard.html ~12358-12363): monogram,
         *  name, tag — in carousel draw order. item6-b: this literal list is
         *  now ONLY the fallback [AiTabView] renders when
         *  [ToolsHost.aiModels] is blank or fails to parse (a fresh/stubbed
         *  host, or a real one that hasn't populated its cache yet) — see
         *  [FALLBACK_MODELS]. */
        val MODELS: List<Triple<String, String, String>> = listOf(
            Triple("Ge", "Gemini Nano", "On-device"),
            Triple("Gm", "Gemma", "Download"),
            Triple("Ph", "Phi", "Download"),
            Triple("Ll", "Llama", "Download"),
            Triple("Qw", "Qwen", "Download"),
            Triple("Mi", "Mistral", "Download"),
            Triple("Ai", "OpenAI", "API key"),
            Triple("An", "Anthropic", "API key"),
            Triple("GA", "Google AI", "API key"),
            Triple("Gr", "Groq", "API key"),
            Triple("OR", "OpenRouter", "API key"),
        )

        /** [MODELS], converted to [AiModelChip] (all `state="locked"`, i.e.
         *  today's only rendering) — the fallback [AiTabView.currentModels]
         *  uses whenever the live [ToolsHost.aiModels] feed is empty. */
        val FALLBACK_MODELS: List<AiModelChip> = MODELS.map { (mono, name, tag) -> AiModelChip(mono, name, tag) }

        /** `AI_TONES` (keyboard.html ~7302): key, label, icon drawable — in
         *  card draw order. */
        val TONES: List<Triple<String, String, Int>> = listOf(
            Triple("rephrase", "Rephrase", R.drawable.ic_tools_ai_rephrase),
            Triple("shorten", "Shorten", R.drawable.ic_tools_ai_shorten),
            Triple("formal", "Formal", R.drawable.ic_tools_ai_formal),
            Triple("casual", "Casual", R.drawable.ic_tools_ai_casual),
            Triple("grammar", "Fix grammar", R.drawable.ic_tools_ai_grammar),
        )

        // Layer 2 — same thresholds as VernacularGuard's JS counterpart
        // (VERN_PROMOTE/PAIR_PROMOTE, keyboard.html ~6723-6724). See
        // [isVernAttestedLite]'s own doc for why this is a documented
        // simplification of the real `vernAttested()`, not a full port.
        const val VERN_PROMOTE = 3
        const val PAIR_PROMOTE = 3
    }

    // ── state ──────────────────────────────────────────────────────────
    private var pendingTone: String? = null // null while a translate is in flight
    private var pendingContext: String = "" // aiPending — the context text sent, for Insert's delete-back count
    private var requestInFlight = false

    // item6-i — Redo's own memory of "what was this request", independent
    // of [pendingTone] (which [onAiRewrite] nulls out right after a
    // successful grammar-tone rewrite for the vernacular-guard check — see
    // [redoRequest]'s own doc for why that makes it unsafe to reuse here).
    private var requestTone: String? = null
    private var requestIsTranslate = false

    private var sheetVisible = false
    private var sheetTitle = "AI REWRITE"
    private var sheetTitleIcon: Int = R.drawable.ic_tools_ai_rephrase
    private var sheetWaiting = true
    private var sheetIsError = false // item6-i — RED body text + "Try again" on the redo cell, instead of the DIM waiting colour.
    private var sheetBodyText = ""
    private var sheetResult = "" // dataset.result — "" makes Insert a no-op, same as the JS

    private var carouselScroll = 0f
    private var tonesScroll = 0f

    /** Release velocity + coast for the tone row / model carousel's horizontal scroll
     *  (round 21 / item B). */
    private val fling = FlingScroller(this) { 1f / env.scale }
    /** A touch whose DOWN caught a row mid-roll: it only stops the row, never taps a card. */
    private var caughtRoll = false
    /** Which row the live coast belongs to (only a touch on THAT row catches it). */
    private var rollingRow: DragRow? = null
    /** Test seams: the coast's clock/frame hooks, and the tone row's scroll (design units). */
    internal val flingForTest: FlingScroller get() = fling
    internal fun tonesScrollForTest(): Float = tonesScroll
    internal fun maxTonesScrollForTest(): Float = maxTonesScroll(toDuX(width.toFloat()))

    // item6-b — parsed ONCE per identity change of [ToolsHost.aiModels]'s
    // string (never per-frame/per-drag — see [currentModels]'s own doc for
    // why calling the host's live accessor from inside onDraw would be
    // wrong even though this parse itself is cheap).
    private var modelsCacheSrc: String? = null
    private var modelsCache: List<AiModelChip> = FALLBACK_MODELS

    /** [ToolsHost.aiModels] read once per distinct string it returns
     *  (`===`-style identity/equality check, not a timer) — parsing itself
     *  is cheap, but [AiTabView] follows the same "don't touch the host on
     *  every frame" discipline as [drawCarousel]'s caller either way, and a
     *  cache means a no-op re-open of this tab doesn't even re-parse.
     *  [AiModelsJson.parse] returning an empty list (blank string, or a
     *  parse failure) falls back to [FALLBACK_MODELS] — the same literal
     *  11-entry list this tab always rendered before item6-b, so a
     *  [ToolsHost] fake that doesn't override [ToolsHost.aiModels] (every
     *  wave-D-and-earlier test fixture) keeps rendering exactly what it did
     *  before this change. */
    private fun currentModels(): List<AiModelChip> {
        val src = host.aiModels()
        if (src != modelsCacheSrc) {
            modelsCacheSrc = src
            modelsCache = AiModelsJson.parse(src).ifEmpty { FALLBACK_MODELS }
        }
        return modelsCache
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d
    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val boldPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val iconCache = HashMap<Long, android.graphics.drawable.Drawable?>()

    init {
        isClickable = true
        contentDescription = "AI"
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val locked = !host.proUnlocked && !host.capabilities.privateMode
        info.contentDescription = if (locked) "AI tools. $PRO_HINT_TEXT" else contentDescription
    }

    /** One label line's real [StaticLayout] height: font padding included,
     *  so ~1.33× [LABEL_FONT] in Roboto rather than [LABEL_LINE_MULT]'s
     *  1.15× (which a single, last line never gets). A card sized from it
     *  doesn't clip its label's descenders. */
    private val labelLineH: Float by lazy {
        max(LABEL_FONT * LABEL_LINE_MULT, buildLabelLayout("Ag", 1000f).height.toFloat())
    }

    /** icon + gap + one label line, at the gap's natural size. */
    private val cardContentH: Float get() = ICON_SIZE + CARD_CONTENT_GAP + labelLineH

    /** The shortest card that still holds its icon and label unclipped
     *  (gap closed to [CARD_GAP_MIN]) — see [drawCard]. */
    private val cardMinH: Float get() = ICON_SIZE + CARD_GAP_MIN + labelLineH + 2 * CARD_PAD_MIN_V

    // ─────────────────────────────────────────────────────────────────────
    // Layout regions (design units)
    // ─────────────────────────────────────────────────────────────────────

    /** `internal`, not `private` — [ToolsTabAiTest] (same module/package,
     *  associated test compilation) derives exact tap coordinates from this
     *  rather than re-deriving the row-split arithmetic a second time; same
     *  reasoning as [MacroTabView]'s own `internal` seams. */
    internal sealed class Content {
        object Private : Content()
        /** Translate row over the tone-card row. [locked] (not Pro): the
         *  tone cards show padlocked and route taps to the Pro card in
         *  Settings; [hintH] is the "part of Clackpad Pro" strip reserved at
         *  the bottom of the tone row (0 when it doesn't fit, and always for
         *  Pro). */
        data class Cards(val translateRowH: Float, val toneRowH: Float, val locked: Boolean, val hintH: Float = 0f) : Content()
        /** No model: Translate over the carousel/get-models block. */
        data class Empty(val rowH: Float) : Content()
    }

    internal fun resolveContent(bodyH: Float): Content {
        val caps = host.capabilities
        if (caps.privateMode) return Content.Private
        val rowPadV = AiCardMath.ROW_PAD_TOP + AiCardMath.ROW_PAD_BOTTOM
        if (!host.proUnlocked) {
            // keyboard.html swaps the whole tone row for one upsell card
            // here; natively the cards stay, locked. Pro's even split, but
            // of the CARD heights: the hint strip comes out of the body
            // first, then both rows get equally tall cards. The hint is
            // dropped when keeping it would squeeze the cards below
            // [cardMinH].
            val withHint = (bodyH - 2 * rowPadV - PRO_HINT_H) / 2f
            val hintH = if (withHint >= cardMinH) PRO_HINT_H else 0f
            val cardH = max(0f, (bodyH - 2 * rowPadV - hintH) / 2f)
            val translateH = rowPadV + cardH
            return Content.Cards(translateRowH = translateH, toneRowH = max(0f, bodyH - translateH), locked = true, hintH = hintH)
        }
        // transCards flex:'0 0 auto' — natural height (icon+gap+label+pad).
        if (!caps.aiAvailable) return Content.Empty(rowH = rowPadV + cardContentH)
        // Both rows default flex:1 — split the body evenly.
        val half = bodyH / 2f
        return Content.Cards(translateRowH = half, toneRowH = bodyH - half, locked = false)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        when (val c = resolveContent(duH)) {
            is Content.Private -> drawPrivateMessage(canvas, duW, duH)
            is Content.Cards -> {
                drawTranslateRow(canvas, duW, 0f, c.translateRowH)
                drawToneRow(canvas, duW, c.translateRowH, c.toneRowH, c.locked, c.hintH)
            }
            is Content.Empty -> {
                drawTranslateRow(canvas, duW, 0f, c.rowH)
                drawEmptyState(canvas, duW, c.rowH, duH - c.rowH)
            }
        }
        if (sheetVisible) drawSheet(canvas, duW, duH)
        canvas.restore()
    }

    private fun drawPrivateMessage(canvas: Canvas, duW: Float, duH: Float) {
        drawWrappedCentered(
            canvas, "AI tools are off for this private/incognito field.",
            RectF(0f, 0f, duW, duH), COL_DIM, EMPTY_FONT, EMPTY_LINE_MULT, EMPTY_PAD_H, EMPTY_PAD_V,
        )
    }

    /** The cards of one row, unscrolled, in the tab's design units. */
    private fun cardBoxes(duW: Float, top: Float, rowH: Float, count: Int): List<RectF> {
        val availW = duW - 2 * AiCardMath.ROW_PAD_SIDE
        return AiCardMath.cardRects(count, availW).map { r ->
            RectF(
                AiCardMath.ROW_PAD_SIDE + r.x, top + AiCardMath.ROW_PAD_TOP,
                AiCardMath.ROW_PAD_SIDE + r.x + r.width, top + rowH - AiCardMath.ROW_PAD_BOTTOM,
            )
        }
    }

    private fun cardRow(canvas: Canvas, duW: Float, top: Float, rowH: Float, count: Int, draw: (index: Int, box: RectF) -> Unit) {
        for ((i, box) in cardBoxes(duW, top, rowH, count).withIndex()) draw(i, box)
    }

    /** One card as drawn: which row, which card, its box, and where its parts went. */
    internal class CardProbe(val row: String, val index: Int, val label: String, val box: RectF, val layout: CardLayout)

    /** Every card the current content shows, laid out exactly as [onDraw] lays it out (design
     *  units, the tone row unscrolled) — what the card-layout guard test checks. */
    internal fun cardProbesForTest(): List<CardProbe> {
        val duW = toDuX(width.toFloat())
        val content = resolveContent(toDuY(height.toFloat()))
        val c = content as? Content.Cards
        val translateRowH = when (content) {
            is Content.Cards -> content.translateRowH
            is Content.Empty -> content.rowH
            else -> return emptyList()
        }
        val out = ArrayList<CardProbe>()
        val tLabel = "Translate → " + host.translateTargetLabel()
        cardBoxes(duW, 0f, translateRowH, 1).forEachIndexed { i, box ->
            out += CardProbe("translate", i, tLabel, box, layoutCard(box, tLabel, locked = false))
        }
        if (c != null) {
            cardBoxes(duW, c.translateRowH, c.toneRowH - c.hintH, TONES.size).forEachIndexed { i, box ->
                val label = TONES[i].second
                out += CardProbe("tone", i, label, box, layoutCard(box, label, c.locked))
            }
        }
        return out
    }

    private fun drawTranslateRow(canvas: Canvas, duW: Float, top: Float, rowH: Float) {
        canvas.save()
        canvas.clipRect(0f, top, duW, top + rowH)
        cardRow(canvas, duW, top, rowH, 1) { i, box ->
            drawCard(
                canvas, box, R.drawable.ic_tools_ai_translate, "Translate → " + host.translateTargetLabel(),
                pressed = pressedRow == CardRow.TRANSLATE && pressedCardIndex == i,
            )
            drawChangeAffordance(canvas, box)
        }
        canvas.restore()
    }

    private fun maxTonesScroll(duW: Float): Float =
        AiCardMath.maxScroll(TONES.size, duW - 2 * AiCardMath.ROW_PAD_SIDE)

    private fun drawToneRow(canvas: Canvas, duW: Float, top: Float, rowH: Float, locked: Boolean, hintH: Float) {
        canvas.save()
        canvas.clipRect(0f, top, duW, top + rowH)
        tonesScroll = tonesScroll.coerceIn(0f, maxTonesScroll(duW))
        canvas.save()
        canvas.translate(-tonesScroll, 0f)
        cardRow(canvas, duW, top, rowH - hintH, TONES.size) { i, box ->
            val (_, label, iconRes) = TONES[i]
            drawCard(canvas, box, iconRes, label, pressed = pressedRow == CardRow.TONE && pressedCardIndex == i, locked = locked)
        }
        canvas.restore()
        if (hintH > 0f) drawProHint(canvas, duW, proHintBounds(duW, top, rowH, hintH))
        canvas.restore()
    }

    private fun proHintText(duW: Float): String {
        textPaint.textSize = PRO_HINT_FONT
        val maxW = duW - 2 * AiCardMath.ROW_PAD_SIDE - PRO_HINT_LOCK - PRO_HINT_LOCK_GAP
        return TextUtils.ellipsize(PRO_HINT_TEXT, textPaint, maxW.coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()
    }

    /** The hint's padlock+text group, centred in the strip between the
     *  cards' bottom edge and the row's bottom — drawn there and tappable
     *  there (not across the whole strip, so a stray tap beside it is
     *  inert). */
    private fun proHintBounds(duW: Float, rowTop: Float, rowH: Float, hintH: Float): RectF {
        val groupW = PRO_HINT_LOCK + PRO_HINT_LOCK_GAP + textPaint.measureText(proHintText(duW))
        val left = duW / 2f - groupW / 2f
        return RectF(left, rowTop + rowH - hintH - AiCardMath.ROW_PAD_BOTTOM, left + groupW, rowTop + rowH)
    }

    private fun drawProHint(canvas: Canvas, duW: Float, bounds: RectF) {
        val text = proHintText(duW)
        textPaint.color = COL_PRO_HINT
        val cy = bounds.centerY()
        drawPadlock(canvas, bounds.left + PRO_HINT_LOCK / 2f, cy, PRO_HINT_LOCK, COL_PRO_HINT)
        drawBaselineCentered(canvas, text, bounds.left + PRO_HINT_LOCK + PRO_HINT_LOCK_GAP, cy, textPaint, Paint.Align.LEFT)
    }

    /** One card's parts as [AiCardMath.cardParts] placed them (in the card's own coordinates, design
     *  units) and the one-line label layout they were placed for. [drawCard] paints exactly
     *  these, and [cardLayoutsForTest] hands them to the guard test. */
    internal class CardLayout(val parts: AiCardMath.CardParts, val label: StaticLayout)

    private fun layoutCard(box: RectF, label: String, locked: Boolean, color: Int = Color.WHITE): CardLayout {
        val layout = buildLabelLayout(label, box.width() - 2 * AiCardMath.LABEL_PAD_H, color)
        val parts = AiCardMath.cardParts(box.width(), box.height(), layout.getLineWidth(0), layout.height.toFloat(), locked)
        return CardLayout(parts, layout)
    }

    /** ONE icon per card — sized from the card (at most 98 du and 45 % of its height), centred in
     *  the upper part — with the label under it, and the padlock badge top-right when locked.
     *  Nothing else is drawn on the card: there used to be a second, card-wide copy of the icon
     *  behind the label (keyboard.html's 5.5 %-opacity `.wm`); on a phone it came out opaque and
     *  taller than the card — see the note above [AiCardMath.cardParts]. */
    private fun drawCard(
        canvas: Canvas, box: RectF, iconRes: Int, label: String,
        pressed: Boolean = false, locked: Boolean = false,
    ) {
        fillPaint.color = if (pressed) blendWhite(COL_CARD_BG, CARD_PRESS_LIGHTEN) else COL_CARD_BG
        canvas.drawRoundRect(box, CARD_RADIUS, CARD_RADIUS, fillPaint)
        canvas.save()
        canvas.clipRect(box)
        val contentAlpha = if (locked) LOCKED_CONTENT_ALPHA else 1f
        val card = layoutCard(box, label, locked, withAlpha(Color.WHITE, contentAlpha))
        card.parts.icon?.let { ic ->
            drawIconRes(canvas, iconRes, box.left + (ic.left + ic.right) / 2f, box.top + (ic.top + ic.bottom) / 2f, ic.width, withAlpha(Color.WHITE, contentAlpha))
        }
        canvas.save()
        canvas.translate(box.left + AiCardMath.LABEL_PAD_H, box.top + card.parts.label.top)
        card.label.draw(canvas)
        canvas.restore()
        card.parts.lock?.let { lk ->
            drawPadlock(canvas, box.left + (lk.left + lk.right) / 2f, box.top + (lk.top + lk.bottom) / 2f, lk.width, COL_CARD_LOCK)
        }
        canvas.restore()
    }

    /** A solid padlock (Material `lock` proportions on a 24-unit grid:
     *  body 14×11 at y=10, shackle r=4 stroked at 2) centred on [cx],[cy]. */
    private fun drawPadlock(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val s = size / 24f
        val left = cx - size / 2f
        val top = cy - size / 2f
        fillPaint.color = color
        canvas.drawRoundRect(RectF(left + 5 * s, top + 10 * s, left + 19 * s, top + 21 * s), 2.2f * s, 2.2f * s, fillPaint)
        strokePaint.color = color
        strokePaint.strokeWidth = 2.2f * s
        strokePaint.strokeCap = Paint.Cap.BUTT
        val shackle = android.graphics.Path().apply {
            moveTo(left + 8 * s, top + 10.5f * s)
            lineTo(left + 8 * s, top + 7 * s)
            arcTo(RectF(left + 8 * s, top + 3 * s, left + 16 * s, top + 11 * s), 180f, 180f, false)
            lineTo(left + 16 * s, top + 10.5f * s)
        }
        canvas.drawPath(shackle, strokePaint)
    }

    /** item6-x5 — a small "CHANGE ›" affordance at [box]'s right edge,
     *  vertically centred, drawn AFTER (so on top of) the card's own
     *  centred icon/label block — [CHANGE_HIT_W] is comfortably narrower
     *  than half the card, so it never overlaps that centred content on any
     *  card width [AiCardMath] produces. [hitTranslateChange] hit-tests the
     *  SAME right-hand strip. */
    private fun drawChangeAffordance(canvas: Canvas, box: RectF) {
        boldPaint.color = COL_CHANGE
        boldPaint.textSize = CHANGE_FONT
        boldPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val text = "CHANGE ›"
        drawBaselineCentered(canvas, text, box.right - CHANGE_PAD_RIGHT, box.top + 44f, boldPaint, Paint.Align.RIGHT)
    }

    /** [box]'s right-hand [CHANGE_HIT_W]-wide strip, the same region
     *  [drawChangeAffordance] draws its label into — kept a full-height
     *  strip (not just the label's own small glyph box) so the tap target
     *  is comfortably bigger than the text itself. */
    private fun changeAffordanceHitBox(box: RectF): RectF =
        RectF(box.right - CHANGE_HIT_W, box.top, box.right, box.top + 88f)

    private fun buildLabelLayout(label: String, boxW: Float, color: Int = Color.WHITE): StaticLayout {
        // NOTE: no `textAlign = CENTER` on this Paint — StaticLayout's own
        // `Alignment.ALIGN_CENTER` below already centres each line; pairing
        // BOTH double-centres (StaticLayout computes a left-edge x assuming
        // a left-aligned draw, then a CENTER-aligned Paint centres AROUND
        // that x too, shifting the whole line left by half its own width).
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = LABEL_FONT
        }
        val w = boxW.coerceAtLeast(1f).roundToInt()
        // ONE line, cut with an ellipsis rather than wrapped: a second line would make the label
        // taller than the room AiCardMath.cardParts left for it ("Translate → <a long language
        // name>" is the one label that can be that long).
        return StaticLayout.Builder.obtain(label, 0, label.length, tp, w)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, LABEL_LINE_MULT)
            .setMaxLines(1)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setEllipsizedWidth(w)
            .build()
    }

    private fun drawEmptyState(canvas: Canvas, duW: Float, top: Float, rowH: Float) {
        canvas.save()
        canvas.clipRect(0f, top, duW, top + rowH)
        // justify-content:center — vertically centre heading+sub+carousel+btn as one block.
        val hLayout = centeredLayout("Add on-device AI", duW, EMPTYH_FONT, 1.2f, Typeface.BOLD)
        val subLayout = centeredLayout(
            "Rewrite, proofread and smart-reply run right on your phone. Pick a model it can handle, or connect your own API key.",
            duW - 2 * EMPTYSUB_PAD_H, EMPTYSUB_FONT, EMPTYSUB_LINE_MULT, Typeface.NORMAL,
        )
        val btnH = GETBTN_PAD_V * 2 + GETBTN_FONT
        // Real flexbox behaviour, confirmed against a live browser
        // (`scripts/tools_panel_ref_ai.mjs --tab ai-empty`'s measured-layout
        // dump): heading/subtitle/button are ordinary text/content boxes —
        // their "automatic minimum size" for flex-shrink purposes is their
        // own content height, so they NEVER shrink below it. `.cpai-
        // carousel{overflow-x:auto}` is the one child whose automatic
        // minimum is effectively 0 (any axis with non-`visible` overflow
        // drops out of the min-content-size floor per the flexbox spec), so
        // on a tight geometry it alone absorbs the whole deficit — mirrored
        // here: give the fixed three their full natural height always.
        val naturalCarH = CAROUSEL_H
        val fixedH = hLayout.height + EMPTY2_GAP + subLayout.height + EMPTY2_GAP + btnH + EMPTY2_GAP + 2 * EMPTY2_PAD_V
        val naturalBlockH = fixedH + naturalCarH
        val carH: Float
        val gap: Float
        val padV: Float
        var y: Float
        if (naturalBlockH <= rowH) {
            // Room to spare — centre the whole (natural-height) block, same as CSS justify-content:center.
            carH = naturalCarH; gap = EMPTY2_GAP; padV = EMPTY2_PAD_V
            y = top + (rowH - naturalBlockH) / 2f + padV
        } else {
            // TIGHT — THE SHIPPED DEFAULT for every Pro user with no model
            // (see [CAROUSEL_MIN_H]'s own doc for the exact geometry that
            // makes this the common case, not an edge case). Heading/
            // subtitle/button keep their full natural size (unchanged); the
            // gaps around them compress toward [EMPTY2_GAP_TIGHT]/
            // [EMPTY2_PAD_V_TIGHT] first, and only once THAT concession is
            // fully spent does the carousel itself shrink below
            // [CAROUSEL_H] — with [CAROUSEL_MIN_H] as its own floor, so it
            // is never fully sacrificed the way the pre-fix formula
            // (`max(0f, rowH - fixedH)`) let it be.
            val fixedContentOnly = hLayout.height + subLayout.height + btnH
            val fullTightSpacing = 3 * EMPTY2_GAP_TIGHT + 2 * EMPTY2_PAD_V_TIGHT
            val available = rowH - fixedContentOnly
            val spacingScale = if (fullTightSpacing > 0f) ((available - CAROUSEL_MIN_H) / fullTightSpacing).coerceIn(0f, 1f) else 0f
            gap = EMPTY2_GAP_TIGHT * spacingScale
            padV = EMPTY2_PAD_V_TIGHT * spacingScale
            carH = max(CAROUSEL_MIN_H, available - (3 * gap + 2 * padV))
            y = top + padV
        }
        canvas.save(); canvas.translate(0f, y); hLayout.draw(canvas); canvas.restore()
        y += hLayout.height + gap
        canvas.save(); canvas.translate(EMPTYSUB_PAD_H, y); subLayout.draw(canvas); canvas.restore()
        y += subLayout.height + gap
        if (carH > 0f) drawCarousel(canvas, duW, y, carH)
        y += carH + gap
        drawGetButton(canvas, duW, y, btnH)
        canvas.restore()
    }

    private fun centeredLayout(text: String, w: Float, fontSize: Float, lineMult: Float, style: Int): StaticLayout {
        // No Paint `textAlign` here either — see [buildLabelLayout]'s doc on
        // why pairing it with StaticLayout's own ALIGN_CENTER double-centres
        // (this exact bug shifted the ai-empty subtitle a full half-width
        // off its own left edge).
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = fontSize
            typeface = Typeface.create(Typeface.SANS_SERIF, style)
        }
        if (style == Typeface.NORMAL) tp.color = COL_DIM
        return StaticLayout.Builder.obtain(text, 0, text.length, tp, w.coerceAtLeast(1f).roundToInt())
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, lineMult)
            .build()
    }

    private fun drawCarousel(canvas: Canvas, duW: Float, top: Float, h: Float) {
        canvas.save()
        canvas.clipRect(CAROUSEL_PAD_H, top, duW - CAROUSEL_PAD_H, top + h)
        val chipW = AiCardMath.CHIP_W
        val models = currentModels()
        carouselScroll = carouselScroll.coerceIn(0f, AiCardMath.chipMaxScroll(models.size, duW - 2 * CAROUSEL_PAD_H))
        var x = CAROUSEL_PAD_H - carouselScroll
        for (chip in models) {
            drawChip(canvas, RectF(x, top + CAROUSEL_PAD_V, x + chipW, top + h - CAROUSEL_PAD_V), chip)
            x += chipW + AiCardMath.CHIP_GAP
        }
        canvas.restore()
    }

    /** item6-b — the four LIVE states [AiModelChip.state] can carry, each
     *  with its own label/colour/lock rule (see [AiModelChip]'s own doc for
     *  what feeds each one); `null` for `"locked"` (today's only behaviour,
     *  the [drawChip] fallback below). */
    private data class ChipOverride(val label: String, val color: Int, val showLock: Boolean)

    private fun chipOverride(chip: AiModelChip): ChipOverride? = when (chip.state) {
        "downloaded_off" -> ChipOverride("DOWNLOADED — TAP TO TURN ON", env.theme.glowColor, showLock = false)
        "downloading" -> ChipOverride("DOWNLOADING ${chip.pct}%", COL_CHIP_TAG, showLock = false)
        "key_off" -> ChipOverride("KEY SAVED — TURN ON", COL_CHIP_NAME, showLock = false)
        "needs_key" -> ChipOverride("NEEDS KEY", COL_AMBER, showLock = true)
        else -> null
    }

    /**
     * SIZE-ADAPTIVE — see [CAROUSEL_MIN_H]'s class-doc note. When [box] is
     * tall enough for the full natural chip ([BADGE_SIZE]/[CHIP_NAME_FONT]
     * at scale 1), this renders byte-for-byte what the old fixed-size
     * version did (badge, name, tag, lock, all at their constant sizes) —
     * the non-tight (room-to-spare) empty-state layout never sees anything
     * else. When [box] is shorter than that (the shipped tight branch),
     * [CHIP_PAD]/[BADGE_SIZE]/[CHIP_GAP_INNER]/[CHIP_NAME_FONT] scale down
     * TOGETHER (one factor, so the badge and its monogram stay
     * proportionate) to whatever the box can hold — floored at
     * [CHIP_MIN_SCALE] so the monogram stays legible rather than shrinking
     * to nothing; tag and lock are drawn ONLY when they still fit at their
     * OWN full (unscaled) size afterward — the first detail dropped, never
     * the badge/name themselves.
     *
     * item6-b — [chipOverride] swaps the bottom line's text/colour and the
     * lock's visibility for a live [AiModelChip.state]; a `"locked"` chip
     * (every [FALLBACK_MODELS] entry, and any live one with no special
     * state) renders EXACTLY as before this wave — dimmed
     * ([CHIP_DIM_ALPHA]), [AiModelChip.tag] uppercased, padlock shown once
     * full-size. A special state instead renders at FULL brightness (no
     * grayscale dimming) since it describes something the user can act on
     * right now, not something merely locked away.
     */
    private fun drawChip(canvas: Canvas, box: RectF, chip: AiModelChip) {
        val override = chipOverride(chip)
        val alphaMul = if (override != null) 1f else CHIP_DIM_ALPHA
        fillPaint.color = withAlpha(COL_CHIP_BG, alphaMul)
        canvas.drawRoundRect(box, CHIP_RADIUS, CHIP_RADIUS, fillPaint)
        strokePaint.strokeWidth = 1f
        strokePaint.color = withAlpha(COL_CHIP_BORDER, alphaMul)
        canvas.drawRoundRect(box, CHIP_RADIUS, CHIP_RADIUS, strokePaint)

        val naturalContent = CHIP_PAD + BADGE_SIZE + CHIP_GAP_INNER + CHIP_NAME_FONT
        val scale = (box.height() / naturalContent).coerceIn(CHIP_MIN_SCALE, 1f)
        val pad = CHIP_PAD * scale
        val badgeSize = BADGE_SIZE * scale
        val gapInner = CHIP_GAP_INNER * scale
        val nameFont = CHIP_NAME_FONT * scale

        var y = box.top + pad
        val badge = RectF(box.centerX() - badgeSize / 2f, y, box.centerX() + badgeSize / 2f, y + badgeSize)
        fillPaint.color = withAlpha(COL_BADGE_BG, alphaMul)
        canvas.drawRoundRect(badge, BADGE_RADIUS * scale, BADGE_RADIUS * scale, fillPaint)
        boldPaint.color = withAlpha(COL_BADGE_TEXT, alphaMul)
        boldPaint.textSize = BADGE_FONT * scale
        drawBaselineCentered(canvas, chip.mono, badge.centerX(), badge.centerY(), boldPaint, Paint.Align.CENTER)
        y += badgeSize + gapInner

        boldPaint.color = withAlpha(COL_CHIP_NAME, alphaMul)
        boldPaint.textSize = nameFont
        val nm = TextUtils.ellipsize(chip.name, boldPaint, box.width(), TextUtils.TruncateAt.END)
        drawBaselineCentered(canvas, nm.toString(), box.centerX(), y + nameFont, boldPaint, Paint.Align.CENTER)
        y += nameFont

        // Tag/state-label + lock are the sacrificial detail below badge/name
        // — drawn only when the box has room for them at their OWN full
        // size, never scaled themselves (a scaled-down label reads as noise
        // at these sizes rather than as a legible detail).
        if (box.bottom - y >= 10f + CHIP_TAG_FONT) {
            y += 10f
            val labelText = override?.label ?: chip.tag.uppercase()
            boldPaint.color = withAlpha(override?.color ?: COL_CHIP_TAG, alphaMul)
            boldPaint.textSize = CHIP_TAG_FONT
            val lbl = TextUtils.ellipsize(labelText, boldPaint, box.width(), TextUtils.TruncateAt.END)
            drawBaselineCentered(canvas, lbl.toString(), box.centerX(), y + CHIP_TAG_FONT, boldPaint, Paint.Align.CENTER)
        }
        val showLock = override?.showLock ?: true
        if (scale >= 1f && showLock) {
            // Lock badge, top-right (CSS ~1778: top:14,right:16).
            val lockCx = box.right - 16f - LOCK_SIZE / 2f
            val lockCy = box.top + 14f + LOCK_SIZE / 2f
            strokePaint.strokeWidth = 1.6f
            strokePaint.color = withAlpha(COL_LOCK, alphaMul)
            canvas.drawRoundRect(RectF(lockCx - LOCK_SIZE * 0.32f, lockCy - LOCK_SIZE * 0.02f, lockCx + LOCK_SIZE * 0.32f, lockCy + LOCK_SIZE * 0.42f), 3f, 3f, strokePaint)
            canvas.drawArc(RectF(lockCx - LOCK_SIZE * 0.22f, lockCy - LOCK_SIZE * 0.5f, lockCx + LOCK_SIZE * 0.22f, lockCy + LOCK_SIZE * 0.02f), 180f, 180f, false, strokePaint)
        }
    }

    private fun drawGetButton(canvas: Canvas, duW: Float, top: Float, h: Float) {
        val text = "Get models for your phone"
        boldPaint.textSize = GETBTN_FONT
        boldPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val textW = boldPaint.measureText(text)
        val contentW = textW + GETBTN_GAP + GETBTN_ICON
        val btnW = contentW + 2 * GETBTN_PAD_H
        val box = RectF(duW / 2f - btnW / 2f, top, duW / 2f + btnW / 2f, top + h)
        fillPaint.color = env.theme.glowColor
        canvas.drawRoundRect(box, GETBTN_RADIUS, GETBTN_RADIUS, fillPaint)
        boldPaint.color = Color.WHITE
        val textLeft = box.centerX() - contentW / 2f
        drawBaselineCentered(canvas, text, textLeft, box.centerY(), boldPaint, Paint.Align.LEFT)
        drawRightArrow(canvas, textLeft + textW + GETBTN_GAP + GETBTN_ICON / 2f, box.centerY(), GETBTN_ICON)
    }

    /** `.cpai-getbtn`'s own inline SVG (keyboard.html ~12377-12378):
     *  `<path d="M4 12h15M13 6l6 6-6 6"/>` — a rightward arrow, stroke-width
     *  2, round joins. [R.drawable.ic_tools_back] (used elsewhere in this
     *  wave) points the OTHER way, so this draws the two-segment path
     *  directly rather than reusing it or adding a dedicated one-off asset. */
    private fun drawRightArrow(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        // 24-unit viewBox scaled to [size]; original path spans x:4..21, y:6..18.
        val s = size / 24f
        val left = cx - size / 2f
        val top = cy - size / 2f
        strokePaint.strokeWidth = 2f * s
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        strokePaint.color = Color.WHITE
        canvas.drawLine(left + 4 * s, top + 12 * s, left + 19 * s, top + 12 * s, strokePaint)
        val path = android.graphics.Path().apply {
            moveTo(left + 13 * s, top + 6 * s)
            lineTo(left + 19 * s, top + 12 * s)
            lineTo(left + 13 * s, top + 18 * s)
        }
        canvas.drawPath(path, strokePaint)
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.MITER
    }

    /** One layout pass for the whole sheet — a PURE function of [duW]/[duH]
     *  (no drawing side effects), so [handleTap] can hit-test Cancel/Redo/
     *  Insert without requiring a prior [onDraw] call to have populated
     *  anything. [drawSheet] below computes the SAME rects to draw into.
     *  [redoBox] is item6-i's third action cell — added as a fourth,
     *  LAST field (rather than reordering the first three) so every
     *  existing `val (bodyBox, cxlBox, insBox) = computeSheetLayout(...)`
     *  destructuring site (this file's own [drawSheet], and
     *  [ToolsTabAiTest]'s coordinate assertions) keeps compiling and
     *  behaving unchanged. */
    internal data class SheetLayout(val bodyBox: RectF, val cxlBox: RectF, val insBox: RectF, val redoBox: RectF)

    internal fun computeSheetLayout(duW: Float, duH: Float): SheetLayout {
        val ttlY = SHEET_PAD
        val actH = SHEET_ACT_PAD_V * 2 + SHEET_ACT_FONT
        val bodyTop = ttlY + SHEET_TTL_FONT + SHEET_TTL_MARGIN_B
        val bodyBottom = duH - SHEET_PAD - actH - SHEET_ROW_MARGIN_T
        val bodyBox = RectF(SHEET_PAD, bodyTop, duW - SHEET_PAD, max(bodyTop, bodyBottom))
        val rowTop = bodyBox.bottom + SHEET_ROW_MARGIN_T
        val rowW = duW - 2 * SHEET_PAD
        // Three equal cells now (Cancel | Redo | Insert), same two gaps' worth of SHEET_ROW_GAP.
        val actW = (rowW - 2 * SHEET_ROW_GAP) / 3f
        val cxlBox = RectF(SHEET_PAD, rowTop, SHEET_PAD + actW, rowTop + actH)
        val redoBox = RectF(cxlBox.right + SHEET_ROW_GAP, rowTop, cxlBox.right + SHEET_ROW_GAP + actW, rowTop + actH)
        val insBox = RectF(redoBox.right + SHEET_ROW_GAP, rowTop, duW - SHEET_PAD, rowTop + actH)
        return SheetLayout(bodyBox, cxlBox, insBox, redoBox)
    }

    private fun drawSheet(canvas: Canvas, duW: Float, duH: Float) {
        fillPaint.color = COL_SHEET_BG
        canvas.drawRect(0f, 0f, duW, duH, fillPaint)

        // item6-i — tone/translate icon + gap, left of the title.
        val ttlY = SHEET_PAD
        val ttlBaselineY = ttlY + SHEET_TTL_FONT
        drawIconRes(canvas, sheetTitleIcon, SHEET_PAD + SHEET_TTL_ICON / 2f, ttlBaselineY - SHEET_TTL_FONT / 2f, SHEET_TTL_ICON, env.theme.glowColor)
        boldPaint.color = env.theme.glowColor
        boldPaint.textSize = SHEET_TTL_FONT
        boldPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(sheetTitle, SHEET_PAD + SHEET_TTL_ICON + SHEET_TTL_ICON_GAP, ttlBaselineY, boldPaint)

        // item6-i — right-aligned engine attribution, same row as the title.
        val engineLabel = host.aiEngineLabel()
        if (engineLabel.isNotEmpty()) {
            val attrPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_DIM; textSize = SHEET_ATTR_FONT }
            drawBaselineCentered(canvas, engineLabel, duW - SHEET_PAD, ttlY + SHEET_TTL_FONT / 2f, attrPaint, Paint.Align.RIGHT)
        }

        val (bodyBox, cxlBox, insBox, redoBox) = computeSheetLayout(duW, duH)
        fillPaint.color = COL_SHEET_BODY_BG
        canvas.drawRoundRect(bodyBox, SHEET_BODY_RADIUS, SHEET_BODY_RADIUS, fillPaint)
        strokePaint.strokeWidth = 1f
        strokePaint.color = COL_SHEET_BODY_BORDER
        canvas.drawRoundRect(bodyBox, SHEET_BODY_RADIUS, SHEET_BODY_RADIUS, strokePaint)
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when { sheetIsError -> COL_SHEET_ERROR; sheetWaiting -> COL_DIM; else -> COL_SHEET_BODY_TEXT }
            textSize = SHEET_BODY_FONT
        }
        val availW = (bodyBox.width() - 2 * SHEET_BODY_PAD).coerceAtLeast(1f).roundToInt()
        val layout = StaticLayout.Builder.obtain(sheetBodyText, 0, sheetBodyText.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, SHEET_BODY_LINE_MULT)
            .build()
        canvas.save()
        canvas.clipRect(bodyBox)
        canvas.translate(bodyBox.left + SHEET_BODY_PAD, bodyBox.top + SHEET_BODY_PAD)
        layout.draw(canvas)
        canvas.restore()

        fillPaint.color = COL_CXL_BG
        canvas.drawRoundRect(cxlBox, SHEET_ACT_RADIUS, SHEET_ACT_RADIUS, fillPaint)
        // item6-i — the Redo cell doubles as the error state's "Try again"
        // (same cell, relabelled + painted red) rather than a second,
        // separate error-only control.
        fillPaint.color = if (sheetIsError) COL_SHEET_ERROR else COL_CXL_BG
        canvas.drawRoundRect(redoBox, SHEET_ACT_RADIUS, SHEET_ACT_RADIUS, fillPaint)
        fillPaint.color = env.theme.glowColor
        canvas.drawRoundRect(insBox, SHEET_ACT_RADIUS, SHEET_ACT_RADIUS, fillPaint)
        boldPaint.textSize = SHEET_ACT_FONT
        boldPaint.color = COL_CXL_TEXT
        drawBaselineCentered(canvas, "Cancel", cxlBox.centerX(), cxlBox.centerY(), boldPaint, Paint.Align.CENTER)
        boldPaint.color = Color.WHITE
        drawBaselineCentered(canvas, if (sheetIsError) "Try again" else "Redo", redoBox.centerX(), redoBox.centerY(), boldPaint, Paint.Align.CENTER)
        drawBaselineCentered(canvas, "Insert", insBox.centerX(), insBox.centerY(), boldPaint, Paint.Align.CENTER)
    }

    // ── small drawing helpers ──────────────────────────────────────────

    private fun withAlpha(color: Int, mul: Float): Int {
        val a = ((color ushr 24) and 0xFF) * mul.coerceIn(0f, 1f)
        return (a.roundToInt() shl 24) or (color and 0x00FFFFFF)
    }

    /** item6-x4 — lighten [color] toward white by [amount] (0..1), same
     *  "pressed card" treatment [ToolsTabStickers]/[ToolsTabSymbols] use.
     *  Alpha channel is left untouched. */
    private fun blendWhite(color: Int, amount: Float): Int {
        val a = (color ushr 24) and 0xFF
        val r = (color ushr 16) and 0xFF
        val g = (color ushr 8) and 0xFF
        val b = color and 0xFF
        val f = amount.coerceIn(0f, 1f)
        val nr = (r + (255 - r) * f).roundToInt().coerceIn(0, 255)
        val ng = (g + (255 - g) * f).roundToInt().coerceIn(0, 255)
        val nb = (b + (255 - b) * f).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (nr shl 16) or (ng shl 8) or nb
    }

    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val prev = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        canvas.drawText(text, x, y - (fm.ascent + fm.descent) / 2f, p)
        p.textAlign = prev
    }

    private fun drawWrappedCentered(canvas: Canvas, message: String, rect: RectF, color: Int, font: Float, lineMult: Float, padH: Float, padV: Float) {
        // No Paint `textAlign` — see [buildLabelLayout]'s doc on why pairing
        // it with StaticLayout's own ALIGN_CENTER double-centres.
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; textSize = font }
        val availW = (rect.width() - 2 * padH).coerceAtLeast(1f).roundToInt()
        val layout = StaticLayout.Builder.obtain(message, 0, message.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, lineMult)
            .build()
        val top = rect.top + ((rect.height() - 2 * padV - layout.height) / 2f).coerceAtLeast(padV)
        canvas.save()
        canvas.translate(rect.left + padH, top)
        layout.draw(canvas)
        canvas.restore()
    }

    /** Draws icon [resId] in [color] (alpha included), [sizeDu] square, centred on [cx],[cy].
     *
     *  Every (icon, colour+alpha) pair gets its OWN mutated drawable, set up once. A vector drawable's
     *  alpha lives in a tree that all copies of the resource share, and a hardware-accelerated canvas
     *  reads it when the frame is RENDERED, not when the draw is recorded — so one drawable drawn
     *  twice in a frame with two alphas draws both with the last one. That is what made the card's
     *  faint watermark copy come out as bold as its icon on a phone (see [AiCardMath.cardParts]);
     *  no software render (every unit test here) can show it. */
    private fun drawIconRes(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizeDu: Float, color: Int) {
        val key = (resId.toLong() shl 32) or (color.toLong() and 0xFFFFFFFFL)
        val dw = iconCache.getOrPut(key) {
            ContextCompat.getDrawable(context, resId)?.mutate()?.also {
                it.setTint(color or (0xFF shl 24))
                it.alpha = (color ushr 24) and 0xFF
            }
        } ?: return
        val half = sizeDu / 2f
        dw.setBounds((cx - half).roundToInt(), (cy - half).roundToInt(), (cx + half).roundToInt(), (cy + half).roundToInt())
        dw.draw(canvas)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private var trackingPointerId = -1
    private var downXpx = 0f
    private var downYpx = 0f
    private var lastXpx = 0f
    private var horizontalDrag = false
    private var moved = false
    private var dragRow: DragRow? = null

    private enum class DragRow { TONES, CAROUSEL }

    // item6-x4 — which card (row + index) is currently under a live,
    // not-yet-lifted-or-dragged-away finger; `null`/`-1` otherwise. Cleared
    // the moment a drag actually starts (ACTION_MOVE) so a scroll gesture
    // never leaves a card looking permanently pressed.
    private var pressedRow: CardRow? = null
    private var pressedCardIndex: Int = -1

    private enum class CardRow { TRANSLATE, TONE }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        fling.track(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downXpx = event.x; downYpx = event.y; lastXpx = event.x
                horizontalDrag = false; moved = false
                dragRow = resolveDragRow(toDuX(downXpx), toDuY(downYpx))
                // Catch a coast where it is: this touch stops the row, it taps no card. Only a
                // touch on the row that is coasting catches: the other row, the translate cards
                // and the sheet answer on their first tap, and a coast down to its last few dp
                // counts as at rest.
                caughtRoll = fling.catchRoll(dragRow != null && dragRow == rollingRow)
                setPressedCard(if (caughtRoll) null else locateCard(toDuX(downXpx), toDuY(downYpx)))
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx); val y = event.getY(idx)
                if (!moved && (abs(x - downXpx) > dp(8f) || abs(y - downYpx) > dp(8f))) {
                    moved = true
                    horizontalDrag = abs(x - downXpx) >= abs(y - downYpx) && dragRow != null
                    if (horizontalDrag) setPressedCard(null)
                }
                if (horizontalDrag) {
                    val dxDu = toDuX(x) - toDuX(lastXpx)
                    when (dragRow) {
                        DragRow.TONES -> {
                            tonesScroll = (tonesScroll - dxDu).coerceIn(0f, maxTonesScroll(toDuX(width.toFloat())))
                            invalidate()
                        }
                        DragRow.CAROUSEL -> { carouselScroll -= dxDu; invalidate() }
                        null -> Unit
                    }
                }
                lastXpx = x
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) {
                    if (!caughtRoll) handleTap(toDuX(downXpx), toDuY(downYpx))
                } else if (horizontalDrag) {
                    // Released with speed: the row keeps scrolling, stopping at its ends.
                    val v = fling.scrollVelocityDu(horizontal = true, pointerId = trackingPointerId)
                    val duW = toDuX(width.toFloat())
                    rollingRow = null
                    when (dragRow) {
                        DragRow.TONES -> if (fling.rollFree(tonesScroll, v, 0f, maxTonesScroll(duW)) { tonesScroll = it; invalidate() }) rollingRow = DragRow.TONES
                        DragRow.CAROUSEL -> {
                            val max = AiCardMath.chipMaxScroll(currentModels().size, duW - 2 * CAROUSEL_PAD_H)
                            if (fling.rollFree(carouselScroll.coerceIn(0f, max), v, 0f, max) { carouselScroll = it; invalidate() }) rollingRow = DragRow.CAROUSEL
                        }
                        null -> Unit
                    }
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun setPressedCard(hit: Pair<CardRow, Int>?) {
        if (pressedRow == hit?.first && pressedCardIndex == (hit?.second ?: -1)) return
        pressedRow = hit?.first; pressedCardIndex = hit?.second ?: -1
        invalidate()
    }

    private fun reset() {
        trackingPointerId = -1; horizontalDrag = false; moved = false; dragRow = null
        caughtRoll = false
        fling.endTracking()
        setPressedCard(null)
    }

    /** Which card (if any) a design-unit point sits over, for the pressed-
     *  state highlight only — [handleTap] keeps its own separate dispatch
     *  logic (Empty-state/locked semantics differ enough that sharing one
     *  function would obscure both), but the two agree on what counts as
     *  "over a card" by construction (same [AiCardMath]/[hitCard] calls). */
    private fun locateCard(duX: Float, duY: Float): Pair<CardRow, Int>? {
        if (width <= 0 || height <= 0 || sheetVisible) return null
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        val c = resolveContent(duH) as? Content.Cards ?: return null
        return if (duY < c.translateRowH) {
            hitCard(duW, 0f, c.translateRowH, 1, duX, duY)?.let { CardRow.TRANSLATE to it }
        } else {
            toneCardAt(duW, c, duX, duY)?.let { CardRow.TONE to it }
        }
    }

    /** Index into [TONES] under ([duX],[duY]), accounting for [tonesScroll]
     *  and leaving out [Content.Cards.hintH]'s strip below the cards. */
    private fun toneCardAt(duW: Float, c: Content.Cards, duX: Float, duY: Float): Int? =
        hitCard(duW, c.translateRowH, c.toneRowH - c.hintH, TONES.size, duX + tonesScroll, duY)

    private fun resolveDragRow(duX: Float, duY: Float): DragRow? {
        if (width <= 0 || height <= 0) return null
        val duH = toDuY(height.toFloat())
        val c = resolveContent(duH)
        return when (c) {
            is Content.Cards -> if (duY in c.translateRowH..duH) DragRow.TONES else null
            is Content.Empty -> if (duY in c.rowH..duH) DragRow.CAROUSEL else null
            else -> null
        }
    }

    private fun handleTap(duX: Float, duY: Float) {
        if (width <= 0 || height <= 0) return
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        if (sheetVisible) {
            val sheet = computeSheetLayout(duW, duH)
            if (sheet.cxlBox.contains(duX, duY)) { hideSheet(); return }
            if (sheet.redoBox.contains(duX, duY)) { redoRequest(); return }
            if (sheet.insBox.contains(duX, duY)) { insertResult(); return }
            return
        }
        val c = resolveContent(duH)
        when (c) {
            is Content.Private -> Unit
            is Content.Cards -> {
                if (duY < c.translateRowH) {
                    if (hitCard(duW, 0f, c.translateRowH, 1, duX, duY) == 0) {
                        if (hitTranslateChange(duW, 0f, c.translateRowH, duX, duY)) host.openSettingsSection("ai")
                        else onTranslateTapped()
                    }
                } else {
                    val i = toneCardAt(duW, c, duX, duY)
                    val onHint = c.hintH > 0f && proHintBounds(duW, c.translateRowH, c.toneRowH, c.hintH).contains(duX, duY)
                    when {
                        c.locked && (i != null || onHint) -> host.openProSettings(PRO_FEATURE)
                        i != null -> onToneTapped(TONES[i].first)
                    }
                }
            }
            is Content.Empty -> {
                if (duY < c.rowH) {
                    if (hitCard(duW, 0f, c.rowH, 1, duX, duY) == 0) {
                        if (hitTranslateChange(duW, 0f, c.rowH, duX, duY)) host.openSettingsSection("ai")
                        else onTranslateTapped()
                    }
                } else {
                    // Only the CTA button is interactive in the empty state today —
                    // every tap below the Translate card (chips included) routes to
                    // Settings ▸ AI, same destination the CTA itself opens, so no tap
                    // here is dead even though the chips aren't yet their own targets.
                    // This is deliberate, not an oversight: item6-b is where real
                    // per-chip hit-testing (against live model state) lands, once
                    // item6-a (this fix) has made the chips visible to tap at all.
                    onGetModelsTapped()
                }
            }
        }
    }

    private fun hitCard(duW: Float, top: Float, rowH: Float, count: Int, duX: Float, duY: Float): Int? {
        if (duY < top || duY > top + rowH) return null
        val availW = duW - 2 * AiCardMath.ROW_PAD_SIDE
        val rects = AiCardMath.cardRects(count, availW)
        val localX = duX - AiCardMath.ROW_PAD_SIDE
        for ((i, r) in rects.withIndex()) if (localX in r.x..(r.x + r.width)) return i
        return null
    }

    /** item6-x5 — true when ([duX],[duY]) (already known, by the caller, to
     *  be somewhere inside the single translate card spanning [top]..[top]+
     *  [rowH]) falls within that card's [changeAffordanceHitBox] specifically
     *  — i.e. its right-edge "CHANGE ›" strip rather than the rest of the
     *  card. Re-derives the card's own box with the SAME [AiCardMath] call
     *  [cardRow] draws it with, so the hit target always matches what's
     *  actually drawn. */
    private fun hitTranslateChange(duW: Float, top: Float, rowH: Float, duX: Float, duY: Float): Boolean {
        val availW = duW - 2 * AiCardMath.ROW_PAD_SIDE
        val r = AiCardMath.cardRects(1, availW).firstOrNull() ?: return false
        val box = RectF(
            AiCardMath.ROW_PAD_SIDE + r.x, top + AiCardMath.ROW_PAD_TOP,
            AiCardMath.ROW_PAD_SIDE + r.x + r.width, top + rowH - AiCardMath.ROW_PAD_BOTTOM,
        )
        return changeAffordanceHitBox(box).contains(duX, duY)
    }

    private fun onGetModelsTapped() {
        host.openSettingsSection("ai")
    }

    private fun onTranslateTapped() {
        if (requestInFlight) return
        val text = aiContextText()
        if (text.isEmpty()) return
        pendingContext = text
        pendingTone = null
        fireTranslate(text)
    }

    private fun onToneTapped(tone: String) {
        if (!host.capabilities.aiAvailable || requestInFlight) return
        val text = aiContextText()
        if (text.isEmpty()) return
        pendingContext = text
        pendingTone = tone
        fireTone(text, tone)
    }

    /** item6-i — the third "Redo" cell (and the error state's "Try again"):
     *  re-fires the SAME request [pendingContext]/[requestTone] describe,
     *  without re-reading the cursor (the user is looking at a sheet, not
     *  the field — re-sampling `textBeforeCursor` here could silently
     *  redo a DIFFERENT request than the one they're looking at). Tracks
     *  its own [requestTone]/[requestIsTranslate] rather than reusing
     *  [pendingTone] — [onAiRewrite] nulls that one out right after a
     *  successful grammar-tone rewrite for the vernacular guard, which
     *  would otherwise make a post-success Redo look like a translate. */
    private fun redoRequest() {
        if (requestInFlight) return
        val text = pendingContext
        if (text.isEmpty()) { hideSheet(); return }
        if (requestIsTranslate) fireTranslate(text) else fireTone(text, requestTone ?: return)
    }

    private fun fireTranslate(text: String) {
        requestInFlight = true
        requestTone = null
        requestIsTranslate = true
        host.vibrate("action") // item6-x4 — keyboard.html's own Translate-card listener does this too (~12628).
        showThinking("TRANSLATE → " + host.translateTargetLabel().uppercase(), R.drawable.ic_tools_ai_translate, isTranslate = true)
        host.translateText(text)
    }

    private fun fireTone(text: String, tone: String) {
        requestInFlight = true
        requestTone = tone
        requestIsTranslate = false
        host.vibrate("action") // item6-x4 — keyboard.html's own AI_TONES loop does this too (~12664).
        val (_, label, iconRes) = TONES.firstOrNull { it.first == tone } ?: Triple(tone, "AI Rewrite", R.drawable.ic_tools_ai_rephrase)
        showThinking(label.uppercase(), iconRes, isTranslate = false)
        host.aiRewrite(text, tone)
    }

    /** Selected text, else recent text before the cursor (≤500 chars).
     *  Mirrors `aiContextText()` (keyboard.html ~7408-7414); the
     *  `typedBuffer` JS-side fallback has no native equivalent (no in-
     *  memory "everything typed this session" buffer on this side), so an
     *  empty [ToolsHost.textBeforeCursor] simply yields no context here —
     *  matching, at minimum, Private Mode's own "" result. */
    private fun aiContextText(): String = host.textBeforeCursor(500).trim()

    /** item6-x3/item6-i — the waiting copy is no longer a hardcoded lie for
     *  the one state where it matters most: [ToolsHost.aiEngineLabel]
     *  returning `"Your endpoint"` means [HorizKeebService.doAiRewrite]/
     *  `doTranslateText` check `RemoteAi.enabled(p)` FIRST and route this
     *  exact text over HTTPS — so THIS state says so, instead of "on-
     *  device", which every other state in this app is scrupulous about
     *  (NetworkAudit, NetworkIndicator, Settings' own BYO copy). */
    private fun showThinking(title: String, icon: Int, isTranslate: Boolean) {
        sheetVisible = true
        sheetTitle = title
        sheetTitleIcon = icon
        sheetWaiting = true
        sheetIsError = false
        sheetBodyText = when {
            host.aiEngineLabel() == "Your endpoint" -> "Sending to your endpoint…"
            // item6-x1 — the pack fetch is a visible, named wait, not a
            // "Translating…" that silently sits there for however long a
            // ~30MB language-pair model takes.
            isTranslate && !host.translateTargetPackReady() ->
                "Downloading ${host.translateTargetLabel()} language pack…"
            isTranslate -> "Translating on-device…"
            else -> "Thinking on-device…"
        }
        sheetResult = ""
        invalidate()
    }

    private fun hideSheet() {
        sheetVisible = false
        sheetResult = ""
        invalidate()
    }

    private fun insertResult() {
        val out = sheetResult
        if (out.isEmpty()) { hideSheet(); return }
        repeat(pendingContext.length) { host.deleteBack() }
        host.commitText(out)
        host.vibrate("action")
        hideSheet()
    }

    // ─────────────────────────────────────────────────────────────────────
    // ToolsHostCallbacks — shared channel for BOTH aiRewrite and
    // translateText, see [ToolsHost.translateText]'s own doc.
    // ─────────────────────────────────────────────────────────────────────

    override fun onAiRewrite(text: String) {
        requestInFlight = false
        var out = text
        // Layer 2 — grammar tone only, mirrors window.onAiRewrite (keyboard.html
        // ~8176-8180): `if(out&&aiPendingTone==='grammar'&&CFG.vernacular!==false&&aiPending)`.
        if (out.isNotEmpty() && pendingTone == "grammar" && pendingContext.isNotEmpty()) {
            out = VernacularGuard.aiVernacularGuard(pendingContext, out, ::isVernAttestedLite)
        }
        pendingTone = null
        sheetVisible = true
        sheetWaiting = false
        sheetIsError = false
        sheetBodyText = out
        sheetResult = out
        invalidate()
    }

    override fun onAiError(message: String) {
        requestInFlight = false
        pendingTone = null
        sheetVisible = true
        sheetWaiting = true
        sheetIsError = true
        val verb = if (requestIsTranslate) "translate" else "rewrite"
        sheetBodyText = "Couldn’t $verb: ${message.ifEmpty { "try again" }}"
        sheetResult = ""
        invalidate()
    }

    /**
     * A DOCUMENTED SIMPLIFICATION of `vernAttested()` (keyboard.html
     * ~6822-6835): the real function checks the ACTIVE typing language's
     * own learned map plus this specific app's usage map, gated on
     * `CFG.vernacular`/`vernAppOff()`. [ToolsHost] exposes neither "the
     * active language" nor "is vernacular learning paused for this app" —
     * only the raw [ToolsHost.learnedWords] JSON blob (see that method's
     * doc for its shape) — so this checks presence across EVERY language
     * key the store has (a superset of the real single-language check: a
     * word promoted only in a language the user isn't currently typing
     * would incorrectly count as attested here). Same [VERN_PROMOTE]/
     * [PAIR_PROMOTE]=3 thresholds as the JS. Out of scope for a full port
     * per [VernacularGuard]'s own header note; ported here only far enough
     * to make the grammar tone's dialect-erasure guard do SOMETHING
     * meaningful rather than never reverting anything.
     */
    private fun isVernAttestedLite(text: String): Boolean {
        val raw = text.lowercase().trim()
        if (raw.isEmpty()) return false
        val words = raw.split(Regex("\\s+")).map { it.replace(Regex("^[^a-z']+|[^a-z']+$"), "") }.filter { it.isNotEmpty() }
        val json = try { JSONObject(host.learnedWords()) } catch (e: Exception) { return false }
        return when (words.size) {
            1 -> countAcross(json, words[0], "_pairs") >= VERN_PROMOTE
            2 -> countAcross(json.optJSONObject("_pairs") ?: JSONObject(), "${words[0]} ${words[1]}", null) >= PAIR_PROMOTE
            else -> false
        }
    }

    /** Sums [key]'s count across every top-level string-keyed object in
     *  [root] except `"_offApps"` and [skipKey] (e.g. `"_pairs"`, which is
     *  itself a nested map-of-maps handled by the caller's second branch). */
    private fun countAcross(root: JSONObject, key: String, skipKey: String?): Int {
        var total = 0
        val names = root.keys()
        while (names.hasNext()) {
            val k = names.next()
            if (k == "_offApps" || k == skipKey) continue
            val sub = root.optJSONObject(k) ?: continue
            total += sub.optInt(key, 0)
        }
        return total
    }
}
