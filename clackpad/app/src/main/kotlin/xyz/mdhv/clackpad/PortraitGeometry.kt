package xyz.mdhv.clackpad

/**
 * PORTRAIT CANVAS GEOMETRY — native Kotlin port of `computeLayout()` plus the
 * chrome-placement arithmetic inside `buildPortrait()` in
 * `assets/keyboard.html` (search `function computeLayout()`, ~line 4539, and
 * the DOM-building code from `buildPortrait()`, ~line 10329+).
 *
 * PARITY IS THE CONTRACT: every formula here is the JS's, in the JS's order,
 * with a same-line comment naming the JS variable or rule it mirrors. All
 * values are DESIGN UNITS on the fixed `KBW=1637` canvas (keyboard.html
 * ~line 4483) — never dp. A later integration step multiplies every RectF
 * built from this geometry by a single `scale = viewWidthPx / KBW` at draw
 * time.
 *
 * NO ANDROID TYPES, NO I/O — same discipline as `GlideDecoder.kt`: pure
 * integer/float math on a plain JVM, so it can be unit tested without a
 * device or emulator.
 */

/** Mirrors the subset of the JS global `CFG` object that `computeLayout()` reads. */
data class PortraitGeometryInput(
    val keyStyle: String = "soft",     // CFG.keyStyle — fretsOn() = keyStyle !in {candy,jelly,jellybean,blocky,holo,stone}
    val fretH: Int = 28,                // CFG.fretH
    val rowGap: Int = 8,                // CFG.rowGap
    val keyH: Float = 1.2f,             // CFG.keyH
    val suggRow: Boolean = true,        // CFG.suggRow
    val suggSize: Float = 1.0f,         // CFG.suggSize
    val rails: Boolean = false,         // CFG.rails
    val oneHandMult: Int = 0,           // CFG.oneHandMult
    val oneHandSide: String = "right",  // CFG.oneHandSide
    val floatMode: Boolean = false,     // CFG.floatMode
    val padGapTop: Int = 0,             // CFG.padGapTop
    val padGapBottom: Int = 0,          // CFG.padGapBottom
    val adaptiveRow: Boolean = false,   // CFG.adaptiveRow
    val symRow: Boolean = false,        // CFG.symRow
    val puncRow: Boolean = false,       // CFG.puncRow
    val layoutGeometry: String = "staggered",   // CFG.layoutGeometry — staggered | ortho | custom
    val chinShown: Boolean = true,      // chinShown() result (CFG.chin || !CFG.proUnlocked), precomputed by the caller
    val chinH: Int = 64,                // CFG.chinH
    val capsBar: Boolean = true,        // CFG.capsBar !== false
    val chinMode: String = "off"        // CFG.chinMode
)

/** Every field is a JS global from `computeLayout()`/`buildPortrait()`, same name, DESIGN UNITS. */
data class PortraitGeometry(
    val kbw: Int, val suggH: Int, val funcH: Int, val funcY: Int, val lipY: Int, val caseTop: Int,
    val railCur: Int, val ohW: Int, val keyW: Int, val colX: IntArray, val keyAreaL: Int, val keyAreaW: Int,
    val fh: Int,
    val adpRowH: Int, val symRowH: Int, val frAdpY: Int, val adpY: Int, val frSymY: Int, val symY: Int,
    val fr1Y: Int, val r1Y: Int, val r1H: Int, val fr2Y: Int, val r2Y: Int, val r2H: Int,
    val fr3Y: Int, val r3Y: Int, val r3H: Int,
    val spX: Int, val spY: Int, val spW: Int, val spH: Int,
    val fr4Y: Int, val puncY: Int, val puncRowH: Int, val bezelY: Int, val bezel: Int, val kbh: Int,
    val capsTab: IntArray?,
    val fretRects: List<IntArray>
) {
    // IntArray has no structural equals/hashCode; needed for the value-equality the tests rely on.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PortraitGeometry) return false
        return kbw == other.kbw && suggH == other.suggH && funcH == other.funcH && funcY == other.funcY &&
            lipY == other.lipY && caseTop == other.caseTop && railCur == other.railCur && ohW == other.ohW &&
            keyW == other.keyW && colX.contentEquals(other.colX) && keyAreaL == other.keyAreaL &&
            keyAreaW == other.keyAreaW && fh == other.fh && adpRowH == other.adpRowH && symRowH == other.symRowH &&
            frAdpY == other.frAdpY && adpY == other.adpY && frSymY == other.frSymY && symY == other.symY &&
            fr1Y == other.fr1Y && r1Y == other.r1Y && r1H == other.r1H && fr2Y == other.fr2Y && r2Y == other.r2Y &&
            r2H == other.r2H && fr3Y == other.fr3Y && r3Y == other.r3Y && r3H == other.r3H && spX == other.spX &&
            spY == other.spY && spW == other.spW && spH == other.spH && fr4Y == other.fr4Y && puncY == other.puncY &&
            puncRowH == other.puncRowH && bezelY == other.bezelY && bezel == other.bezel && kbh == other.kbh &&
            (capsTab?.contentEquals(other.capsTab ?: IntArray(0)) ?: (other.capsTab == null)) &&
            fretRects.size == other.fretRects.size &&
            fretRects.indices.all { fretRects[it].contentEquals(other.fretRects[it]) }
    }

    /**
     * The horizontal centre of the key area, design units: the x the trackpad / joystick orb stands on
     * ([NativeFunctionRow]'s pad slot) AND the x the suggestion strip's typed-word / suggestion divider
     * stands on ([NativeKeyboardView]'s strip). One definition for both, so the divider can never
     * drift off the orb: see [PortraitLayout.padCenterX].
     */
    val padCenterX: Float get() = PortraitLayout.padCenterX(colX, keyW)

    override fun hashCode(): Int {
        var result = kbw
        result = 31 * result + suggH
        result = 31 * result + colX.contentHashCode()
        result = 31 * result + kbh
        return result
    }
}

object PortraitLayout {
    const val KBW = 1637       // keyboard.html: const KBW=1637
    const val BEZEL = 40       // keyboard.html: const BEZEL=40
    const val RAIL = 62        // keyboard.html: const RAIL=62
    const val OH_UNIT = 120    // keyboard.html: const OH_UNIT=120
    const val COL_GAP = 14     // keyboard.html computeLayout(): const COL_GAP=14
    const val MIN_POP_CLEARANCE = 140   // keyboard.html computeLayout(): const MIN_POP_CLEARANCE=140
    const val FUNC_H = 138     // keyboard.html computeLayout(): FUNC_H=138 — unconditional, not input-dependent

    // R8-10: "chalk"/"slate" join this set — their own `.tallkey`/`.gridkey` grids
    // have plain gaps and no separate fret bar, same shape as candy/jelly/holo/
    // stone's frameless decks (slate's reference `.gridkeys{gap:8px}` is exactly
    // the `row_gap` default this set already falls back to below). "katli" joins
    // for the same reason: [PortraitKeyPlan.planDiamond]'s lattice is its own
    // bespoke rendering (no row1/2/3 concept at all) — a fret bar drawn at the
    // ordinary FR1_Y/FR2_Y/FR3_Y positions would just bisect the diamond bed.
    // Duplicated from KbConfig.NO_FRET_STYLES for the same reason the rest of this
    // file re-derives JS constants locally rather than importing them — keep both
    // in sync.
    private val NO_FRET_STYLES = setOf("candy", "jelly", "jellybean", "blocky", "holo", "stone", "chalk", "slate", "katli")

    /** keyboard.html: function fretsOn(){ return ['candy','jelly','jellybean','blocky','holo','stone'].indexOf(CFG.keyStyle)<0; } */
    private fun fretsOn(keyStyle: String) = keyStyle !in NO_FRET_STYLES

    /**
     * R8-10 — chalk's row 3 must always land Z/X/C/V | SPACE | B/N/M/ENTER (the
     * space bar under T-G/Y-H, physical columns [0,1,2,3,6,7,8] — see
     * [PortraitKeyPlan]'s own ROW 3 doc) regardless of the user's stored
     * `layout_geometry` pref, matching the reference prototype's own `.stagger`
     * markup (preview/index.html) one-for-one. That is Clackpad's `"staggered"`
     * row-3 shape, NOT `"ortho"` (`layoutGeometry=="ortho"` instead straightens
     * row 3 to contiguous columns [0..6] and moves the space bar to the RIGHT,
     * under columns 8-9 — see [PortraitKeyPlanTest]'s own `ortho geometry...`
     * test) — so chalk's job here is to force the flag AWAY from "ortho", not
     * onto it. A user's own `"custom"` grid still wins (this only ever flips
     * `"ortho"` to `false`; `"custom"`/anything else was already `false`).
     *
     * R8-10 — slate's own reference geometry (preview/index.html `.gridkeys`) is
     * a fully aligned ten-column grid with NO stagger at all, on every row, not
     * just row 3 — Clackpad's existing `"ortho"` preset already renders exactly
     * that (row 1/2 are aligned regardless of this flag either way — see
     * [PortraitKeyPlan]'s own doc — so only row 3 + the space bar actually move).
     * Slate therefore forces the flag the OPPOSITE way from chalk: ALWAYS
     * `"ortho"`'s row 3/space-bar shape, regardless of the user's stored
     * `layout_geometry` pref, same "this keyStyle owns its own geometry"
     * precedent, just pointed the other direction. A user's own `"custom"` grid
     * still wins here too — [PortraitKeyPlan.plan]'s `customRows` branch is
     * checked before this flag is ever consulted for the letters.
     */
    fun isOrtho(keyStyle: String, layoutGeometry: String): Boolean = when (keyStyle) {
        "chalk" -> false
        "slate" -> true
        else -> layoutGeometry == "ortho"
    }

    /**
     * Round 21 — THE trackpad orb's centre, design units: the middle of the ten-column key area
     * (`.cporbpad` is "centred on the whole key area", keyboard.html ~10508-10531). Not `KBW / 2`: a
     * one-hand rail or side bar narrows the key area to one side, and the orb goes with it. The orb
     * ([NativeFunctionRow.computeGeometry]) and the strip's divider ([NativeKeyboardView]'s
     * `stripCenterX`) both read it from here.
     */
    fun padCenterX(colX: IntArray, keyW: Int): Float = (colX[0] + colX[9] + keyW) / 2f

    fun compute(i: PortraitGeometryInput): PortraitGeometry {
        // computeLayout(): const fh=fretsOn()?CFG.fretH:Math.max(0,Math.min(60,(CFG.rowGap!=null?CFG.rowGap:8))), kh=CFG.keyH||1.0;
        val fretsOn = fretsOn(i.keyStyle)
        val fh = if (fretsOn) i.fretH else i.rowGap.coerceIn(0, 60)
        val kh = i.keyH

        // computeLayout(): const ss=Math.max(1,Math.min(1.7,CFG.suggSize||1.0));
        val ss = i.suggSize.coerceIn(1f, 1.7f)
        // computeLayout(): SUGG_H=(CFG.suggRow===false)?0:Math.round(62*ss)+44;
        val suggH = if (!i.suggRow) 0 else Math.round(62f * ss) + 44
        // computeLayout(): FUNC_H=138; TH=SUGG_H; RIBBON_H=FUNC_H;
        val funcH = FUNC_H
        val th = suggH

        // computeLayout(): RAIL_CUR = CFG.rails ? RAIL : 0;
        val railCur = if (i.rails) RAIL else 0
        // computeLayout(): OH_W = (CFG.oneHandMult>0 && !CFG.floatMode) ? CFG.oneHandMult*OH_UNIT : 0;
        val ohW = if (i.oneHandMult > 0 && !i.floatMode) i.oneHandMult * OH_UNIT else 0
        // computeLayout(): const leftPad = RAIL_CUR + (OH_W && CFG.oneHandSide==='left' ? OH_W : 0);
        val leftPad = railCur + (if (ohW != 0 && i.oneHandSide == "left") ohW else 0)
        // computeLayout(): const rightPad = RAIL_CUR + (OH_W && CFG.oneHandSide==='right' ? OH_W : 0);
        val rightPad = railCur + (if (ohW != 0 && i.oneHandSide == "right") ohW else 0)
        // computeLayout(): const usable = KBW - leftPad - rightPad;
        val usable = KBW - leftPad - rightPad
        // computeLayout(): KEY_W_CUR = Math.floor((usable - 9*COL_GAP) / 10);
        val keyW = Math.floor((usable - 9 * COL_GAP) / 10.0).toInt()
        // computeLayout(): COL_X_CUR = Array.from({length:10},(_,i)=>leftPad + i*(KEY_W_CUR+COL_GAP));
        val colX = IntArray(10) { idx -> leftPad + idx * (keyW + COL_GAP) }
        val keyAreaL = leftPad     // computeLayout(): KEY_AREA_L = leftPad;
        val keyAreaW = usable      // computeLayout(): KEY_AREA_W = usable;

        // computeLayout(): R1H_CUR = Math.round(112*kh); R2H_CUR = Math.round(108*kh); R3H_CUR = Math.round(112*kh);
        val r1H = Math.round(112f * kh)
        val r2H = Math.round(108f * kh)
        val r3H = Math.round(112f * kh)

        // computeLayout(): const padTop=Math.max(0,CFG.padGapTop||0), padBot=Math.max(0,CFG.padGapBottom||0);
        val padTop = i.padGapTop.coerceAtLeast(0)
        val padBot = i.padGapBottom.coerceAtLeast(0)
        // computeLayout(): FUNC_Y = Math.max(TH + padTop, MIN_POP_CLEARANCE);
        val funcY = maxOf(th + padTop, MIN_POP_CLEARANCE)
        // computeLayout(): LIP_Y=FUNC_Y+RIBBON_H+padBot; CASE_TOP=LIP_Y;
        val lipY = funcY + funcH + padBot
        val caseTop = lipY

        // computeLayout(): ADP_ROW_H = CFG.adaptiveRow ? Math.round(84*kh) : 0;
        val adpRowH = if (i.adaptiveRow) Math.round(84f * kh) else 0
        // computeLayout(): SYM_ROW_H = CFG.symRow ? Math.round(88*kh) : 0;
        val symRowH = if (i.symRow) Math.round(88f * kh) else 0

        // computeLayout(): let topY = LIP_Y;
        var topY = lipY
        // computeLayout(): FR_ADP_Y = topY;
        val frAdpY = topY
        // computeLayout(): ADP_Y = topY + (CFG.adaptiveRow ? fh : 0);
        val adpY = topY + (if (i.adaptiveRow) fh else 0)
        // computeLayout(): topY = ADP_Y + ADP_ROW_H;
        topY = adpY + adpRowH
        // computeLayout(): FR_SYM_Y = topY;
        val frSymY = topY
        // computeLayout(): SYM_Y = topY + (CFG.symRow ? fh : 0);
        val symY = topY + (if (i.symRow) fh else 0)
        // computeLayout(): topY = SYM_Y + SYM_ROW_H;
        topY = symY + symRowH
        // computeLayout(): FR1_Y = topY;
        val fr1Y = topY
        // computeLayout(): R1_Y=FR1_Y+fh;
        val r1Y = fr1Y + fh
        // computeLayout(): FR2_Y=R1_Y+R1H_CUR;
        val fr2Y = r1Y + r1H
        // computeLayout(): R2_Y=FR2_Y+fh;
        val r2Y = fr2Y + fh
        // computeLayout(): FR3_Y=R2_Y+R2H_CUR;
        val fr3Y = r2Y + r2H
        // computeLayout(): R3_Y=FR3_Y+fh;
        val r3Y = fr3Y + fh

        // computeLayout(): const halfGap=Math.round(COL_GAP*1.3);
        val halfGap = Math.round(COL_GAP * 1.3f)
        val spX: Int
        val spW: Int
        if (isOrtho(i.keyStyle, i.layoutGeometry)) {
            // computeLayout(): SP_X=COL_X_CUR[7]; SP_W=COL_X_CUR[9]-Math.round(COL_GAP*0.6)-SP_X;
            spX = colX[7]
            spW = colX[9] - Math.round(COL_GAP * 0.6f) - spX
        } else {
            // computeLayout(): SP_X=COL_X_CUR[3]+KEY_W_CUR+halfGap; SP_W=COL_X_CUR[6]-Math.round(COL_GAP*0.6)-SP_X;
            spX = colX[3] + keyW + halfGap
            spW = colX[6] - Math.round(COL_GAP * 0.6f) - spX
        }
        // computeLayout(): SP_Y=R3_Y+4; SP_H=R3H_CUR-8;
        val spY = r3Y + 4
        val spH = r3H - 8

        // computeLayout(): PUNC_ROW_H = CFG.puncRow ? Math.round(80*kh) : 0;
        val puncRowH = if (i.puncRow) Math.round(80f * kh) else 0
        // computeLayout(): FR4_Y = R3_Y + R3H_CUR;
        val fr4Y = r3Y + r3H
        // computeLayout(): PUNC_Y = FR4_Y + (CFG.puncRow ? fh : 0);
        val puncY = fr4Y + (if (i.puncRow) fh else 0)

        // computeLayout(): BEZEL_Y = PUNC_Y + PUNC_ROW_H;
        val bezelYNormal = puncY + puncRowH
        // R8-10 follow-up — NEW, no keyboard.html equivalent. [PortraitKeyPlan.
        // planDiamond]'s six-row diamond lattice needs `7*half` of vertical room
        // below r1Y (half=keyAreaW/20, driven by width, NEVER by CFG.keyH/`kh`
        // the way r1H/r2H/r3H above are) — the ordinary three-row calc's own
        // bezelY was sized for `kh`-scaled rows, not the lattice, so it almost
        // never reserves enough and the lattice's lower rows ran under the
        // bezel/chin band (planDiamond's own former "KNOWN GAP" doc). Grow
        // (never shrink) the band to the lattice's own height, mirroring below
        // r1Y the same `fh` gap already spent above it.
        val bezelY = if (i.keyStyle == "katli") {
            val half = keyAreaW / 20f
            val bezelYKatli = Math.ceil((r1Y + 7f * half + fh).toDouble()).toInt()
            maxOf(bezelYNormal, bezelYKatli)
        } else {
            bezelYNormal
        }
        // computeLayout(): KBH = BEZEL_Y + BEZEL + (chinShown() ? CFG.chinH : 0);
        val kbh = bezelY + BEZEL + (if (i.chinShown) i.chinH else 0)

        // buildPortrait() ~10775: 'silver fret bars' — only built at all when fretsOn().
        // fretRows=[FR1_Y,FR2_Y,FR3_Y]; +FR_ADP_Y if adaptiveRow; +FR_SYM_Y if symRow; +FR4_Y if puncRow.
        // Frets run edge-to-edge in the JS ('left:0;width:'+KBW), but the ported painter draws them
        // clipped to the live key area (rails/one-hand rail render over the sides as their own layer),
        // so x=keyAreaL, w=keyAreaW per the contract; height is CFG.fretH (== fh here, since fretsOn).
        val fretRects: List<IntArray> = if (fretsOn) {
            buildList {
                add(intArrayOf(keyAreaL, fr1Y, keyAreaW, i.fretH))
                add(intArrayOf(keyAreaL, fr2Y, keyAreaW, i.fretH))
                add(intArrayOf(keyAreaL, fr3Y, keyAreaW, i.fretH))
                if (i.adaptiveRow) add(intArrayOf(keyAreaL, frAdpY, keyAreaW, i.fretH))
                if (i.symRow) add(intArrayOf(keyAreaL, frSymY, keyAreaW, i.fretH))
                if (i.puncRow) add(intArrayOf(keyAreaL, fr4Y, keyAreaW, i.fretH))
            }
        } else {
            emptyList()
        }

        // buildPortrait() ~10880-10895: caps-lock LED tab, flush under the spacebar.
        // Auto-hidden whenever a dot-matrix chin mode is active, without touching CFG.capsBar itself.
        val capsTab: IntArray? = if (i.capsBar && (i.chinMode.isEmpty() || i.chinMode == "off")) {
            // const spDrop=CFG.keyStyle==='jelly'?38:0;
            val spDrop = if (i.keyStyle == "jelly") 38 else 0
            // const cw=Math.round(SP_W*0.34), cx=Math.round(SP_X+(SP_W-cw)/2);
            val cw = Math.round(spW * 0.34f)
            val cx = Math.round(spX + (spW - cw) / 2f)
            // const cy=SP_Y+SP_H+spDrop
            val cy = spY + spH + spDrop
            // ch=Math.min(26, Math.max(14, BEZEL+SP_Y+SP_H<BEZEL_Y? BEZEL : 22));
            val ternary = if (BEZEL + spY + spH < bezelY) BEZEL else 22
            val ch = ternary.coerceIn(14, 26)
            intArrayOf(cx, cy, cw, ch)
        } else {
            null
        }

        return PortraitGeometry(
            kbw = KBW, suggH = suggH, funcH = funcH, funcY = funcY, lipY = lipY, caseTop = caseTop,
            railCur = railCur, ohW = ohW, keyW = keyW, colX = colX, keyAreaL = keyAreaL, keyAreaW = keyAreaW,
            fh = fh,
            adpRowH = adpRowH, symRowH = symRowH, frAdpY = frAdpY, adpY = adpY, frSymY = frSymY, symY = symY,
            fr1Y = fr1Y, r1Y = r1Y, r1H = r1H, fr2Y = fr2Y, r2Y = r2Y, r2H = r2H,
            fr3Y = fr3Y, r3Y = r3Y, r3H = r3H,
            spX = spX, spY = spY, spW = spW, spH = spH,
            fr4Y = fr4Y, puncY = puncY, puncRowH = puncRowH, bezelY = bezelY, bezel = BEZEL, kbh = kbh,
            capsTab = capsTab,
            fretRects = fretRects
        )
    }
}
