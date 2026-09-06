package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * SKIN PARITY — NATIVE RENDERER. Rasterises [CasePainter] + [KeycapPainter]
 * for every (keyStyle, colorway, fretColorway) combo the owner asked to be
 * checked against `keyboard.html`, at exactly 1 design unit = 1 px on the
 * fixed `KBW=1637` portrait canvas, with the DEFAULT [PortraitGeometryInput]
 * (keyH 1.2, fretH 28, rowGap 8, suggSize 1.0, chin shown at 64, caps tab on)
 * — so a sibling browser-side renderer using the same canvas size can be
 * diffed against these PNGs region-by-region.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>` (see
 * `Assume.assumeTrue` below) so `./gradlew test` is unaffected —
 * see the app module's `build.gradle.kts` `testOptions.unitTests.all` block,
 * which forwards the property into this JVM only when it is actually set.
 *
 * OUTPUT PATH: the task brief asked for `/home/user/Clackpad/build/skin-parity/
 * native`, on the assumption that top-level `build/` is git-ignored the same
 * way `clackpad/build/` is. It is not — `git check-ignore build/skin-parity`
 * (run from the repo root) returns nothing, i.e. NOT ignored — so per the
 * house rule this writes under the scratchpad instead. See [OUTPUT_DIR].
 *
 * JSON SHAPE per combo (mirrors the ref [keyboard.html] renderer's fields):
 * `{ letters:[{row,col,ch,rect:{x,y,w,h}}], bksp:{x,y,w,h}, enter:{...},
 *   space:{...}, frets:[{x,y,w,h}], capsTab:{...}|null, chin:{...},
 *   bezel:{...}, fstrip:{...}, ribbon:{...}, kbh:Int }` — all rects in
 * DESIGN UNITS (scale=1), `{x,y,w,h}` objects rather than 4-tuples so a diff
 * tool can address fields by name.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkinParityRenderTest {

    companion object {
        // See the class doc's OUTPUT PATH note: top-level build/ turned out not
        // to be git-ignored, so this targets the scratchpad instead of
        // /home/user/Clackpad/build/skin-parity/native.
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/native"

        private val QWERTY = KeyLayouts.LAYOUTS.getValue("qwerty").rows() // [row1(10), row2(9), row3(7)]

        /**
         * The owner's combo list, literally as specified:
         *   soft × {silver,black,violet,forest,red,grey} × silver
         *   {sharp,angled,jellybean,blocky,holo,stone,candy,jelly} × {black,silver} × silver
         *   soft × black × {black,violet,forest,gold}
         * A LinkedHashSet dedupes soft/black/silver, which the first and third
         * lines would otherwise both name — 6 + 16 + 4 listed, 26 distinct
         * (Triple(keyStyle, colorway, fretColorway)) after the one overlap.
         */
        fun combos(): List<Triple<String, String, String>> {
            val set = LinkedHashSet<Triple<String, String, String>>()
            for (cw in listOf("silver", "black", "violet", "forest", "red", "grey")) set += Triple("soft", cw, "silver")
            for (style in listOf("sharp", "angled", "jellybean", "blocky", "holo", "stone", "candy", "jelly")) {
                for (cw in listOf("black", "silver")) set += Triple(style, cw, "silver")
            }
            for (fret in listOf("black", "violet", "forest", "gold")) set += Triple("soft", "black", fret)
            return set.toList()
        }

        /**
         * keyboard.html ~4165-4176: `STYLE_ALTS` + `altFor(letter,def)` — candy and
         * jelly replace the digit/symbol alt map with their own per-LETTER remap
         * ("Candy / Jelly recreate their reference art as-is, and that includes
         * WHICH alt symbol each keycap carries" — 4159-4164), applied on top of
         * [KeyLayouts.altFor]'s positional default. [KeyLayouts.altFor]'s own KDoc
         * says this override "stays wherever the caller already applies key-style
         * theming" — that's here, since this test constructs exactly what a real
         * caller would hand to [KeycapPainter.draw] for a given `keyStyle`.
         */
        private val STYLE_ALTS: Map<String, Map<Char, String>> = mapOf(
            "candy" to mapOf(
                'Q' to "1", 'W' to "2", 'E' to "3", 'R' to "4", 'T' to "5", 'Y' to "6", 'U' to "7", 'I' to "8", 'O' to "9", 'P' to "0",
                'A' to "'", 'S' to "/", 'D' to "+", 'F' to "–", 'G' to "*", 'H' to ":", 'J' to "\"", 'K' to ";", 'L' to "@",
                'Z' to "\"", 'X' to "/", 'C' to "(", 'V' to ")", 'B' to "!", 'N' to "'", 'M' to "?",
            ),
            "jelly" to mapOf(
                'Q' to "#", 'W' to "1", 'E' to "2", 'R' to "3", 'T' to "(", 'Y' to ")", 'U' to "_", 'I' to "-", 'O' to "*", 'P' to "@",
                'A' to "*", 'S' to "4", 'D' to "5", 'F' to "6", 'G' to "/", 'H' to ":", 'J' to ";", 'K' to "'", 'L' to "\"",
                'Z' to "7", 'X' to "8", 'C' to "9", 'V' to "0", 'B' to "!", 'N' to ",", 'M' to ".",
            ),
        )

        /** `function altFor(letter,def){ const m=STYLE_ALTS[CFG.keyStyle]; return (m&&m[letter.toUpperCase()])||def; }` (4173-4176). */
        private fun styledAlt(keyStyle: String, letter: Char, default: String?): String? =
            STYLE_ALTS[keyStyle]?.get(letter.uppercaseChar()) ?: default

        /** keyboard.html `const LIP=20` (~4494) / [NativeKeyboardView.LIP] — kept as a
         *  literal here rather than a cross-file reference since this test targets
         *  the painters directly, not the View that owns that constant. */
        private const val POPUP_LIP = 20f
    }

    private fun rectJson(x: Number, y: Number, w: Number, h: Number): JSONObject =
        JSONObject().put("x", x).put("y", y).put("w", w).put("h", h)

    private fun rectJson(a: IntArray): JSONObject = rectJson(a[0], a[1], a[2], a[3])

    @Test
    fun `render every owner-requested combo`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        val failures = mutableListOf<String>()
        for ((keyStyle, colorway, fretColorway) in combos()) {
            val stem = "${keyStyle}_${colorway}_${fretColorway}"
            try {
                renderOne(keyStyle, colorway, fretColorway, stem, outDir)
            } catch (t: Throwable) {
                failures += "$stem: ${t::class.simpleName}: ${t.message}"
            }
        }
        if (failures.isNotEmpty()) {
            throw AssertionError("skin-parity render failed for ${failures.size}/${combos().size} combos:\n" + failures.joinToString("\n"))
        }
    }

    private fun renderOne(keyStyle: String, colorway: String, fretColorway: String, stem: String, outDir: File) {
        // legendStyle 'printed', altGlyphs on (drawn whenever alt != null), capsOnKeys on
        // (QWERTY is already upper-case here), shift off, caps-lock off (pressed=false,
        // shiftLegendOn=false everywhere below; drawCapsTab's `on` is false).
        val theme = SkinTheme(colorway = colorway, fretColorway = fretColorway, keyStyle = keyStyle, legendStyle = "printed")
        // P8: chin text defaults to theme.chinLabel ("BALIGA") — keyboard.html never
        // applies .cpwatermark (dead CSS; chinLabel() always returns 'BALIGA').

        val g = PortraitLayout.compute(PortraitGeometryInput(keyStyle = keyStyle))

        val context = RuntimeEnvironment.getApplication()
        val casePainter = CasePainter(context, theme).apply { setScale(1f) }
        val keycapPainter = KeycapPainter(context, theme).apply { setScale(1f) }

        val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        casePainter.drawBoard(canvas, g)
        casePainter.drawRibbonBg(canvas, g)
        casePainter.drawFunctionStripBg(canvas, g)
        casePainter.drawFrets(canvas, g)
        casePainter.drawBezelAndChin(canvas, g, chinText = null)

        val json = JSONObject()
        val lettersJson = JSONArray()

        // H1: key placement must go through PortraitKeyPlan.plan(g, rows) — the single
        // source of truth for row 3's physical-column straddle around the space-bar gap
        // (staggered geometry: physical cols [0,1,2,3,6,7,8]) — rather than a naive
        // 0..6 walk that (pre-fix) drew B/N under the space bar and M on column 6.
        val rows = arrayOf(
            QWERTY[0].map { it.toString() },
            QWERTY[1].map { it.toString() },
            QWERTY[2].map { it.toString() },
        )
        val slots = PortraitKeyPlan.plan(g, rows, ortho = false)
        for (slot in slots) {
            val rect = RectF(slot.x, slot.y, slot.x + slot.w, slot.y + slot.h)
            when (slot.kind) {
                PortraitKeyPlan.Kind.LETTER -> {
                    val ch = slot.label
                    val alt = styledAlt(keyStyle, ch[0], KeyLayouts.altFor(slot.row, slot.idxInRow))
                    keycapPainter.draw(canvas, rect, CapKind.LETTER, col = slot.col, right = slot.right, pressed = false, legend = ch, alt = alt)
                    // row is reported 1-based in the JSON (matches the ref renderer's own
                    // convention and skin_parity_diff.py's find_letter(letters, row, col) calls).
                    lettersJson.put(JSONObject().put("row", slot.row + 1).put("col", slot.col).put("ch", ch)
                        .put("right", slot.right)
                        .put("rect", rectJson(slot.x, slot.y, slot.w, slot.h)))
                }
                PortraitKeyPlan.Kind.BKSP -> {
                    keycapPainter.draw(canvas, rect, CapKind.BKSP, col = slot.col, right = slot.right, pressed = false, legend = null, alt = null)
                    json.put("bksp", rectJson(slot.x, slot.y, slot.w, slot.h))
                }
                PortraitKeyPlan.Kind.ENTER -> {
                    keycapPainter.draw(canvas, rect, CapKind.ENTER, col = slot.col, right = slot.right, pressed = false, legend = null, alt = null)
                    json.put("enter", rectJson(slot.x, slot.y, slot.w, slot.h))
                }
                PortraitKeyPlan.Kind.SPACE -> {
                    // jelly's per-column skew never applies to renderJellySpace (see
                    // KeycapPainter.renderJelly's isSpace branch) — col is irrelevant here.
                    keycapPainter.draw(canvas, rect, CapKind.SPACE, col = 0, right = false, pressed = false, legend = null, alt = null)
                    json.put("space", rectJson(slot.x, slot.y, slot.w, slot.h))
                }
                else -> {}
            }
        }

        // caps tab, off state (caps-lock off).
        json.put("capsTab", g.capsTab?.let { rectJson(it) } ?: JSONObject.NULL)
        g.capsTab?.let {
            val capsRect = RectF(it[0].toFloat(), it[1].toFloat(), (it[0] + it[2]).toFloat(), (it[1] + it[3]).toFloat())
            keycapPainter.drawCapsTab(canvas, capsRect, on = false, capsColor = theme.capsColor)
        }

        val fretsJson = JSONArray()
        for (fr in g.fretRects) fretsJson.put(rectJson(fr))
        json.put("frets", fretsJson)
        json.put("letters", lettersJson)
        json.put("chin", rectJson(0, g.bezelY + g.bezel, g.kbw, g.kbh - (g.bezelY + g.bezel)))
        json.put("bezel", rectJson(0, g.bezelY, g.kbw, g.bezel))
        json.put("fstrip", rectJson(0, g.funcY, g.kbw, g.funcH))
        json.put("ribbon", rectJson(0, 0, g.kbw, g.suggH))
        json.put("kbh", g.kbh)

        File(outDir, "$stem.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
        File(outDir, "$stem.json").writeText(json.toString(2))

        renderPressed(keyStyle, stem, outDir, theme, g, casePainter, keycapPainter, slots)
    }

    /**
     * P2 — pressed variant: same board chrome, but the 'F' letter key and the
     * space bar drawn `pressed=true`, plus 'F's press-popup via
     * [KeycapPainter.popupSize] + [KeycapPainter.drawPopup] placed by the exact
     * same rule `showKeyPopup`/[NativeKeyboardView.drawPopup] use — `top =
     * max(caseTop+LIP, y-ph+16)`, x centred on the key (LIP=20f, keyboard.html
     * `const LIP=20` ~4494 / NativeKeyboardView.LIP) — so the ref (P1) and
     * native renders of the pressed state are directly diffable.
     */
    private fun renderPressed(
        keyStyle: String, stem: String, outDir: File, theme: SkinTheme, g: PortraitGeometry,
        casePainter: CasePainter, keycapPainter: KeycapPainter, slots: List<PortraitKeyPlan.KeySlot>,
    ) {
        val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        casePainter.drawBoard(canvas, g)
        casePainter.drawRibbonBg(canvas, g)
        casePainter.drawFunctionStripBg(canvas, g)
        casePainter.drawFrets(canvas, g)
        casePainter.drawBezelAndChin(canvas, g, chinText = null)

        var fSlot: PortraitKeyPlan.KeySlot? = null
        var spaceSlot: PortraitKeyPlan.KeySlot? = null
        for (slot in slots) {
            val rect = RectF(slot.x, slot.y, slot.x + slot.w, slot.y + slot.h)
            val isF = slot.kind == PortraitKeyPlan.Kind.LETTER && slot.label.equals("F", ignoreCase = true)
            val isSpace = slot.kind == PortraitKeyPlan.Kind.SPACE
            val pressed = isF || isSpace
            when (slot.kind) {
                PortraitKeyPlan.Kind.LETTER -> {
                    val ch = slot.label
                    val alt = styledAlt(keyStyle, ch[0], KeyLayouts.altFor(slot.row, slot.idxInRow))
                    keycapPainter.draw(canvas, rect, CapKind.LETTER, col = slot.col, right = slot.right, pressed = pressed, legend = ch, alt = alt)
                }
                PortraitKeyPlan.Kind.BKSP ->
                    keycapPainter.draw(canvas, rect, CapKind.BKSP, col = slot.col, right = slot.right, pressed = false, legend = null, alt = null)
                PortraitKeyPlan.Kind.ENTER ->
                    keycapPainter.draw(canvas, rect, CapKind.ENTER, col = slot.col, right = slot.right, pressed = false, legend = null, alt = null)
                PortraitKeyPlan.Kind.SPACE ->
                    keycapPainter.draw(canvas, rect, CapKind.SPACE, col = 0, right = false, pressed = pressed, legend = null, alt = null)
                else -> {}
            }
            if (isF) fSlot = slot
            if (isSpace) spaceSlot = slot
        }

        g.capsTab?.let {
            val capsRect = RectF(it[0].toFloat(), it[1].toFloat(), (it[0] + it[2]).toFloat(), (it[1] + it[3]).toFloat())
            keycapPainter.drawCapsTab(canvas, capsRect, on = false, capsColor = theme.capsColor)
        }

        val json = JSONObject()
        fSlot?.let { f ->
            json.put("pressedF", rectJson(f.x, f.y, f.w, f.h))
            val (pw, ph) = keycapPainter.popupSize(CapKind.LETTER, f.w, f.h)
            val cx = (f.x + f.w / 2f).coerceIn(pw / 2f, g.kbw - pw / 2f)
            val top = maxOf(g.caseTop + POPUP_LIP, f.y - ph + 16f)
            val popupRect = RectF(cx - pw / 2f, top, cx + pw / 2f, top + ph)
            keycapPainter.drawPopup(canvas, popupRect, "F")
            json.put("popup", rectJson(popupRect.left, popupRect.top, popupRect.width(), popupRect.height()))
        }
        spaceSlot?.let { sp -> json.put("pressedSpace", rectJson(sp.x, sp.y, sp.w, sp.h)) }

        File(outDir, "${stem}__pressed.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
        File(outDir, "${stem}__pressed.json").writeText(json.toString(2))
    }
}
