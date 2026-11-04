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
 * Card geometry lives in [AiCardMath] (Android-free, unit tested).
 *
 * ROUND 22 / ITEM A — THE TONE CARDS ARE THE USER'S FIGMA DESIGN, not the CSS port above: gradient
 * cards, a 5 % ghost watermark clipped by each card, path icons and an Inter Light label, all from one
 * scale (card height / 396), painted by [AiToneCardPainter] with the glyph paths of [AiToneArt]; the
 * Translate row is a compact one-line chip above them. [AiCardMath]'s class doc and
 * `docs/ARCHITECTURE_NOTES.md` 17.2a have the numbers and the reasons (the ghost is a `Paint`-filled
 * `Path`, never a VectorDrawable, so a phone's shared vector alpha cannot touch it). `keyboard.html`'s
 * `.cpai-card` is the old look and is left alone.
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

    internal companion object {
        // ── shared empty-message style (.cpclip-empty, CSS ~1576-1577) —
        // used verbatim for the Private Mode message. ──
        const val EMPTY_FONT = 36f
        const val EMPTY_LINE_MULT = 1.42f
        const val EMPTY_PAD_V = 40f
        const val EMPTY_PAD_H = 70f

        // ── the TONE CARDS are the user's Figma design (round 22 / item A): geometry in AiCardMath,
        // painted by AiToneCardPainter (gradient, 5 % ghost, path icon, Inter Light label), one
        // uniform scale = card height / 396. Nothing about a card is sized here. ──

        // ── the compact Translate chip above the cards (a one-line row, was a full card) ──
        const val TRANS_RADIUS = 22f
        const val TRANS_ICON = 46f
        const val TRANS_ICON_GAP = 18f
        const val TRANS_FONT = 36f
        const val COL_TRANS_BG = 0xFF1B1B1F.toInt()
        /** item6-x4 — how much a pressed chip lightens toward white, the "pressed" idiom the other tabs use. */
        const val PRESS_LIGHTEN = AiToneCardPainter.PRESS_LIGHTEN

        // ── Free (non-Pro) users: the tone cards still show, dimmed, with a
        // padlock top-right; tapping one opens Settings at the Pro card
        // instead of firing the tone. A one-line hint sits under the row
        // when there is room for it without squeezing the cards. ──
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
        const val CHANGE_HIT_W = 280f
        const val CHANGE_TEXT = "CHANGE ›"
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
        const val CHIP_MIN_SCALE = AiCardMath.CHIP_MIN_SCALE
        const val CHIP_PAD = AiCardMath.CHIP_PAD
        const val CHIP_RADIUS = 26f
        const val CHIP_GAP_INNER = AiCardMath.CHIP_GAP_INNER
        const val BADGE_SIZE = AiCardMath.CHIP_BADGE
        const val BADGE_RADIUS = 28f
        const val BADGE_FONT = 54f
        const val CHIP_NAME_FONT = AiCardMath.CHIP_NAME_FONT
        const val CHIP_TAG_FONT = AiCardMath.CHIP_TAG_FONT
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

        /** `AI_TONES` (keyboard.html ~7302): key, label, glyph — in card draw order.
         *
         *  THE GLYPH COLUMN IS A GUESS from the card order in the user's design render (their four
         *  icons carry no names there): ring-with-T-and-undo-arrow = Rephrase, a circle dissolving
         *  into dashes = Shorten, a terminal = Formal, a squiggle over a wave over a line = Casual;
         *  Fix grammar keeps the app's own A-with-tick mark, redrawn in the same weight. To put a
         *  different glyph on a tone, change that tone's third value (one line). */
        val TONES: List<Triple<String, String, AiGlyph>> = listOf(
            Triple("rephrase", "Rephrase", AiGlyph.REPHRASE),
            Triple("shorten", "Shorten", AiGlyph.SHORTEN),
            Triple("formal", "Formal", AiGlyph.FORMAL),
            Triple("casual", "Casual", AiGlyph.CASUAL),
            Triple("grammar", "Fix grammar", AiGlyph.GRAMMAR),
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
    /** The sheet title's icon: a tone's [AiGlyph], or (a translation) the translate drawable. */
    private var sheetTitleGlyph: AiGlyph? = AiGlyph.REPHRASE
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
    internal fun maxTonesScrollForTest(): Float = maxTonesScroll(toDuX(width.toFloat()), toDuY(height.toFloat()))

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
    /** Only the translate icon (a drawable) is cached here: the tone glyphs are [AiToneArt] paths. */
    private val iconCache = HashMap<Long, android.graphics.drawable.Drawable?>()
    /** Test seam: how a drawable resource is loaded ([AiCardGhostTest] swaps in an emulation of a phone's shared vector alpha). */
    internal var drawableLoader: (Int) -> android.graphics.drawable.Drawable? = { ContextCompat.getDrawable(context, it) }
    private val cardPainter = AiToneCardPainter(context)
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val chipTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = AiCardFonts.label(context) }

    init {
        isClickable = true
        contentDescription = "AI"
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val locked = !host.proUnlocked && !host.capabilities.privateMode
        info.contentDescription = if (locked) "AI tools. $PRO_HINT_TEXT" else contentDescription
    }

    // ─────────────────────────────────────────────────────────────────────
    // Layout regions (design units)
    // ─────────────────────────────────────────────────────────────────────

    /** `internal`, not `private` — [ToolsTabAiTest] (same module/package,
     *  associated test compilation) derives exact tap coordinates from this
     *  rather than re-deriving the layout arithmetic a second time; same
     *  reasoning as [MacroTabView]'s own `internal` seams. */
    internal sealed class Content {
        object Private : Content()
        /** The Translate chip over one row of tone cards ([AiCardMath.layoutPanel]). [locked] (not
         *  Pro): the tone cards show padlocked and route taps to the Pro card in Settings; the
         *  layout's `hint` is the "part of Clackpad Pro" strip under the cards (null when it does
         *  not fit, and always for Pro). */
        data class Cards(val locked: Boolean, val layout: AiCardMath.PanelLayout) : Content()
        /** No model: the Translate chip over the carousel/get-models block, which starts at [belowChip]. */
        data class Empty(val chip: AiCardMath.Box, val belowChip: Float) : Content()
    }

    internal fun resolveContent(duW: Float, duH: Float): Content {
        val caps = host.capabilities
        if (caps.privateMode) return Content.Private
        if (!host.proUnlocked) {
            // keyboard.html swaps the whole tone row for one upsell card here; natively the cards
            // stay, locked, with a hint line under them when there is room for it.
            return Content.Cards(locked = true, layout = AiCardMath.layoutPanel(duW, duH, TONES.size, wantHint = true))
        }
        if (!caps.aiAvailable) {
            val chip = AiCardMath.chipOnly(duW)
            return Content.Empty(chip, chip.bottom + AiCardMath.CHIP_GAP)
        }
        return Content.Cards(locked = false, layout = AiCardMath.layoutPanel(duW, duH, TONES.size, wantHint = false))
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
        when (val c = resolveContent(duW, duH)) {
            is Content.Private -> drawPrivateMessage(canvas, duW, duH)
            is Content.Cards -> {
                drawTranslateChip(canvas, c.layout.chip)
                drawToneRow(canvas, duW, c)
            }
            is Content.Empty -> {
                drawTranslateChip(canvas, c.chip)
                drawEmptyState(canvas, duW, c.belowChip, duH - c.belowChip)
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

    /** One card as drawn: which row, which card, its box (the tab's design units, tone row
     *  unscrolled), and where its parts went (in the card's own coordinates). */
    internal class CardProbe(val row: String, val index: Int, val label: String, val box: RectF, val parts: AiCardMath.CardParts?, val glyph: AiGlyph?)

    /** Every card the current content shows, laid out exactly as [onDraw] lays it out — what the
     *  card-layout guard test checks. The Translate chip has no [CardProbe.parts] (it is a row, not a card). */
    internal fun cardProbesForTest(): List<CardProbe> {
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        val content = resolveContent(duW, duH)
        val out = ArrayList<CardProbe>()
        val tLabel = "Translate → " + host.translateTargetLabel()
        when (content) {
            is Content.Cards -> {
                out += CardProbe("translate", 0, tLabel, content.layout.chip.toRectF(), null, null)
                content.layout.cards.forEachIndexed { i, b ->
                    val (_, label, glyph) = TONES[i]
                    out += CardProbe("tone", i, label, b.toRectF(), partsOf(b, label, glyph, content.locked), glyph)
                }
            }
            is Content.Empty -> out += CardProbe("translate", 0, tLabel, content.chip.toRectF(), null, null)
            Content.Private -> Unit
        }
        return out
    }

    private fun AiCardMath.Box.toRectF() = RectF(left, top, right, bottom)

    /** [AiCardMath.cardParts] for [box] with [label] as the painter will fit and measure it. */
    private fun partsOf(box: AiCardMath.Box, label: String, glyph: AiGlyph, locked: Boolean): AiCardMath.CardParts {
        val text = cardPainter.fitLabel(label, box.height)
        return AiCardMath.cardParts(box.width, box.height, glyph, cardPainter.labelWidth(text, box.height), locked)
    }

    /** The Translate row: a compact one-line chip, `[icon] Translate → Spanish` centred with
     *  `CHANGE ›` at its right edge. Tapping the row translates; tapping CHANGE opens the picker
     *  (Settings ▸ AI). */
    private fun drawTranslateChip(canvas: Canvas, box: AiCardMath.Box) {
        val rect = box.toRectF()
        val pressed = pressedRow == CardRow.TRANSLATE
        fillPaint.color = if (pressed) AiToneCardPainter.lighten(COL_TRANS_BG, PRESS_LIGHTEN) else COL_TRANS_BG
        canvas.drawRoundRect(rect, TRANS_RADIUS, TRANS_RADIUS, fillPaint)

        // the CHANGE › affordance claims the right edge; the centred label never reaches under it
        val changeW = changeAffordanceWidth()
        val label = "Translate → " + host.translateTargetLabel()
        chipTextPaint.textSize = TRANS_FONT
        chipTextPaint.color = Color.WHITE
        val maxLabelW = (rect.width() - 2 * (changeW + CHANGE_PAD_RIGHT)).coerceAtLeast(0f) - TRANS_ICON - TRANS_ICON_GAP
        val text = TextUtils.ellipsize(label, chipTextPaint, maxLabelW.coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()
        val groupW = TRANS_ICON + TRANS_ICON_GAP + chipTextPaint.measureText(text)
        val left = rect.centerX() - groupW / 2f
        drawIconRes(canvas, R.drawable.ic_tools_ai_translate, left + TRANS_ICON / 2f, rect.centerY(), TRANS_ICON, Color.WHITE)
        chipTextPaint.textAlign = Paint.Align.LEFT
        drawBaselineCentered(canvas, text, left + TRANS_ICON + TRANS_ICON_GAP, rect.centerY(), chipTextPaint, Paint.Align.LEFT)
        drawChangeAffordance(canvas, rect)
    }

    private fun maxTonesScroll(duW: Float, duH: Float): Float =
        (resolveContent(duW, duH) as? Content.Cards)?.layout?.maxScroll ?: 0f

    private fun drawToneRow(canvas: Canvas, duW: Float, c: Content.Cards) {
        val l = c.layout
        canvas.save()
        canvas.clipRect(0f, l.rowTop, duW, l.rowBottom)
        tonesScroll = tonesScroll.coerceIn(0f, l.maxScroll)
        canvas.translate(-tonesScroll, 0f)
        for ((i, b) in l.cards.withIndex()) {
            // off screen: not worth a gradient and a ghost
            if (b.right - tonesScroll < 0f || b.left - tonesScroll > duW) continue
            val (_, label, glyph) = TONES[i]
            cardPainter.draw(
                canvas, b.left, b.top, b.width, b.height, glyph, label,
                pressed = pressedRow == CardRow.TONE && pressedCardIndex == i, locked = c.locked,
            )
        }
        canvas.restore()
        // The "part of Clackpad Pro" line under the cards is no longer drawn (owner: not needed). Its strip stays reserved in the
        // layout so the cards keep the size the free row was tuned to (four whole cards and a peeking fifth); the padlocks on
        // the cards say it, and a tap on a card still opens Pro.
    }

    private fun proHintText(duW: Float): String {
        textPaint.textSize = PRO_HINT_FONT
        val maxW = duW - 2 * AiCardMath.ROW_PAD_SIDE - PRO_HINT_LOCK - PRO_HINT_LOCK_GAP
        return TextUtils.ellipsize(PRO_HINT_TEXT, textPaint, maxW.coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()
    }

    /** The hint's padlock+text group, centred in the strip under the cards — drawn there and
     *  tappable there (not across the whole strip, so a stray tap beside it is inert). */
    private fun proHintBounds(duW: Float, strip: AiCardMath.Box): RectF {
        val groupW = PRO_HINT_LOCK + PRO_HINT_LOCK_GAP + textPaint.measureText(proHintText(duW))
        val left = duW / 2f - groupW / 2f
        return RectF(left, strip.top, left + groupW, strip.bottom)
    }

    private fun drawProHint(canvas: Canvas, duW: Float, bounds: RectF) {
        val text = proHintText(duW)
        textPaint.color = COL_PRO_HINT
        val cy = bounds.centerY()
        cardPainter.drawPadlock(canvas, bounds.left + PRO_HINT_LOCK / 2f, cy, PRO_HINT_LOCK, COL_PRO_HINT)
        drawBaselineCentered(canvas, text, bounds.left + PRO_HINT_LOCK + PRO_HINT_LOCK_GAP, cy, textPaint, Paint.Align.LEFT)
    }

    /** item6-x5 — a small "CHANGE ›" affordance at the chip's right edge, vertically centred.
     *  [hitTranslateChange] hit-tests the SAME right-hand strip. */
    private fun drawChangeAffordance(canvas: Canvas, box: RectF) {
        boldPaint.color = COL_CHANGE
        boldPaint.textSize = CHANGE_FONT
        boldPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        drawBaselineCentered(canvas, CHANGE_TEXT, box.right - CHANGE_PAD_RIGHT, box.centerY(), boldPaint, Paint.Align.RIGHT)
    }

    private fun changeAffordanceWidth(): Float {
        boldPaint.textSize = CHANGE_FONT
        boldPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        return boldPaint.measureText(CHANGE_TEXT)
    }

    /** The chip's right-hand [CHANGE_HIT_W]-wide, full-height strip: comfortably bigger than the
     *  text itself, and the one place a tap on the chip does not translate. */
    private fun changeAffordanceHitBox(chip: AiCardMath.Box): RectF =
        RectF(chip.right - CHANGE_HIT_W, chip.top, chip.right, chip.bottom)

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
        // No Paint `textAlign` here: StaticLayout's own ALIGN_CENTER already
        // centres each line, and pairing BOTH double-centres (StaticLayout
        // computes a left-edge x assuming a left-aligned draw, then a
        // CENTER-aligned Paint centres AROUND that x too). This exact bug
        // shifted the ai-empty subtitle a full half-width off its own left edge.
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
        drawnChips.clear()
        drawnCarouselClip.set(CAROUSEL_PAD_H, top, duW - CAROUSEL_PAD_H, top + h)
        for (chip in models) {
            val box = RectF(x, top + CAROUSEL_PAD_V, x + chipW, top + h - CAROUSEL_PAD_V)
            drawnChips += box
            drawChip(canvas, box, chip)
            x += chipW + AiCardMath.CHIP_GAP_X
        }
        canvas.restore()
    }

    /** What the last frame's carousel drew, in design units: each chip's tile and the carousel's clip. */
    private val drawnChips = ArrayList<RectF>()
    private val drawnCarouselClip = RectF()
    internal class CarouselProbe(val tiles: List<RectF>, val clip: RectF, val scale: Float)
    /** Test seam: the chip tiles and clip the last [onDraw] used (pixels = design units x [scale]). */
    internal fun carouselProbeForTest(): CarouselProbe = CarouselProbe(drawnChips.map { RectF(it) }, RectF(drawnCarouselClip), env.scale)
    /** Test seam: the tab's size in design units (the `KBW` canvas), as [onDraw] sees it. */
    internal fun designSizeForTest(): Pair<Float, Float> = toDuX(width.toFloat()) to toDuY(height.toFloat())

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
     * SIZE-ADAPTIVE — see [CAROUSEL_MIN_H]'s class-doc note; the geometry is [AiCardMath.chipLayout]
     * (android-free, unit tested). A [box] at least [AiCardMath.CHIP_NAME_H] tall draws the badge and
     * name at their constant sizes; a shorter one scales [CHIP_PAD]/[BADGE_SIZE]/[CHIP_GAP_INNER]/
     * [CHIP_NAME_FONT] down TOGETHER (one factor, floored at [CHIP_MIN_SCALE]) to what it can hold,
     * with a bottom padding equal to the top one inside the scaled content. The name is CENTRED in
     * its own slot (an earlier version put its centre on the slot's bottom edge, so at a short box
     * half of every model name hung out of its tile and under the get-models button); the tag and
     * the lock are drawn ONLY when they still fit at their OWN full (unscaled) size — the first
     * detail dropped, never the badge/name themselves.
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

        // Every part's position comes from AiCardMath.chipLayout (name and tag centred in their own
        // slots, bottom padding part of the scaled content), so nothing is hung off the box's edge.
        val lay = AiCardMath.chipLayout(box.width(), box.height())
        val scale = lay.scale
        val badge = RectF(box.left + lay.badge.left, box.top + lay.badge.top, box.left + lay.badge.right, box.top + lay.badge.bottom)
        fillPaint.color = withAlpha(COL_BADGE_BG, alphaMul)
        canvas.drawRoundRect(badge, BADGE_RADIUS * scale, BADGE_RADIUS * scale, fillPaint)
        boldPaint.color = withAlpha(COL_BADGE_TEXT, alphaMul)
        boldPaint.textSize = BADGE_FONT * scale
        drawBaselineCentered(canvas, chip.mono, badge.centerX(), badge.centerY(), boldPaint, Paint.Align.CENTER)

        boldPaint.color = withAlpha(COL_CHIP_NAME, alphaMul)
        boldPaint.textSize = lay.nameFont
        val nm = TextUtils.ellipsize(chip.name, boldPaint, box.width(), TextUtils.TruncateAt.END)
        drawBaselineCentered(canvas, nm.toString(), box.centerX(), box.top + lay.nameCy, boldPaint, Paint.Align.CENTER)

        // Tag/state-label + lock are the sacrificial detail below badge/name
        // — drawn only when the box has room for them at their OWN full
        // size, never scaled themselves (a scaled-down label reads as noise
        // at these sizes rather than as a legible detail).
        val tagCy = lay.tagCy
        if (tagCy != null) {
            val labelText = override?.label ?: chip.tag.uppercase()
            boldPaint.color = withAlpha(override?.color ?: COL_CHIP_TAG, alphaMul)
            boldPaint.textSize = CHIP_TAG_FONT
            val lbl = TextUtils.ellipsize(labelText, boldPaint, box.width(), TextUtils.TruncateAt.END)
            drawBaselineCentered(canvas, lbl.toString(), box.centerX(), box.top + tagCy, boldPaint, Paint.Align.CENTER)
        }
        val showLock = override?.showLock ?: true
        if (lay.lock && showLock) {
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
        val iconCx = SHEET_PAD + SHEET_TTL_ICON / 2f
        val iconCy = ttlBaselineY - SHEET_TTL_FONT / 2f
        val glyph = sheetTitleGlyph
        if (glyph == null) {
            drawIconRes(canvas, R.drawable.ic_tools_ai_translate, iconCx, iconCy, SHEET_TTL_ICON, env.theme.glowColor)
        } else {
            // a tone's own glyph: its 73.84 ring box (+ stroke) fitted to the 34-du icon slot
            val sc = SHEET_TTL_ICON / (AiCardMath.ICON_BOX + AiCardMath.STROKE)
            glyphPaint.color = env.theme.glowColor
            AiToneArt.draw(canvas, glyph, iconCx - AiCardMath.ICON_BOX / 2f * sc, iconCy - AiCardMath.ICON_BOX / 2f * sc, sc, glyphPaint)
        }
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
        // No Paint `textAlign` — see [centeredLayout]'s note on why pairing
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
            drawableLoader(resId)?.mutate()?.also {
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
                            tonesScroll = (tonesScroll - dxDu).coerceIn(0f, maxTonesScroll(toDuX(width.toFloat()), toDuY(height.toFloat())))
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
                    val duH = toDuY(height.toFloat())
                    rollingRow = null
                    when (dragRow) {
                        DragRow.TONES -> if (fling.rollFree(tonesScroll, v, 0f, maxTonesScroll(duW, duH)) { tonesScroll = it; invalidate() }) rollingRow = DragRow.TONES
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
     *  "over a card" by construction (same layout, same hit helpers). */
    private fun locateCard(duX: Float, duY: Float): Pair<CardRow, Int>? {
        if (width <= 0 || height <= 0 || sheetVisible) return null
        val c = resolveContent(toDuX(width.toFloat()), toDuY(height.toFloat())) as? Content.Cards ?: return null
        if (c.layout.chip.contains(duX, duY)) return CardRow.TRANSLATE to 0
        return toneCardAt(c, duX, duY)?.let { CardRow.TONE to it }
    }

    private fun AiCardMath.Box.contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom

    /** Index into [TONES] under ([duX],[duY]), accounting for [tonesScroll]; the strip under the cards is not a card. */
    private fun toneCardAt(c: Content.Cards, duX: Float, duY: Float): Int? {
        val l = c.layout
        if (duY < l.rowTop || duY > l.rowBottom) return null
        val x = duX + tonesScroll
        return l.cards.indexOfFirst { x >= it.left && x <= it.right }.takeIf { it >= 0 }
    }

    private fun resolveDragRow(duX: Float, duY: Float): DragRow? {
        if (width <= 0 || height <= 0) return null
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        return when (val c = resolveContent(duW, duH)) {
            is Content.Cards -> if (duY in c.layout.chip.bottom..duH) DragRow.TONES else null
            is Content.Empty -> if (duY in c.belowChip..duH) DragRow.CAROUSEL else null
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
        when (val c = resolveContent(duW, duH)) {
            is Content.Private -> Unit
            is Content.Cards -> {
                if (c.layout.chip.contains(duX, duY)) {
                    onTranslateChipTapped(c.layout.chip, duX, duY)
                } else {
                    val i = toneCardAt(c, duX, duY)
                    when {
                        c.locked && i != null -> host.openProSettings(PRO_FEATURE)
                        i != null -> onToneTapped(TONES[i].first)
                    }
                }
            }
            is Content.Empty -> {
                if (c.chip.contains(duX, duY)) {
                    onTranslateChipTapped(c.chip, duX, duY)
                } else if (duY >= c.belowChip) {
                    // Only the CTA button is interactive in the empty state today —
                    // every tap below the Translate chip (chips included) routes to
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

    /** item6-x5 — a tap on the Translate chip: its right-hand CHANGE › strip ([changeAffordanceHitBox])
     *  opens Settings ▸ AI, the rest of the chip translates. The strip is derived from the SAME chip
     *  box [drawTranslateChip] draws, so the target always matches what is drawn. */
    private fun onTranslateChipTapped(chip: AiCardMath.Box, duX: Float, duY: Float) {
        if (changeAffordanceHitBox(chip).contains(duX, duY)) host.openSettingsSection("ai")
        else onTranslateTapped()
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
        showThinking("TRANSLATE → " + host.translateTargetLabel().uppercase(), null, isTranslate = true)
        host.translateText(text)
    }

    private fun fireTone(text: String, tone: String) {
        requestInFlight = true
        requestTone = tone
        requestIsTranslate = false
        host.vibrate("action") // item6-x4 — keyboard.html's own AI_TONES loop does this too (~12664).
        val (_, label, glyph) = TONES.firstOrNull { it.first == tone } ?: Triple(tone, "AI Rewrite", AiGlyph.REPHRASE)
        showThinking(label.uppercase(), glyph, isTranslate = false)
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
    private fun showThinking(title: String, glyph: AiGlyph?, isTranslate: Boolean) {
        sheetVisible = true
        sheetTitle = title
        sheetTitleGlyph = glyph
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
