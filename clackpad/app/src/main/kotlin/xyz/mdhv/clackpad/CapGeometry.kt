package xyz.mdhv.clackpad

/**
 * KEYCAP GEOMETRY — Android-free pure-math helpers for [KeycapPainter], ported
 * number-for-number from `assets/keyboard.html`'s per-style keycap CSS/JS.
 *
 * Kept separate from `KeycapPainter.kt` (which needs `android.graphics.Canvas`/
 * `Path` and so cannot be unit tested on a plain JVM) for the same reason
 * `PortraitGeometry.kt` / `SkinTokens.kt` are Android-free: this is the part of
 * the port that DOES admit a JUnit test, so it gets one (see
 * `CapGeometryTest.kt`), same discipline as `GlideDecoder.kt`.
 */
object CapGeometry {

    /** One "jelly" keycap's per-column skew + vertical drop, keyboard.html 867-877. */
    data class JellySkew(val skewDeg: Float, val offsetY: Float)

    // .cpkb.jelly .cpk.letterkey[data-col="N"]{--cpk-sk:...;--cpk-oy:...;} for N=0..9,
    // plus col 9's values reused by .cpkb.jelly .cpk.cpbksp/.cpenter (877).
    private val JELLY_SKEW_TABLE: Map<Int, JellySkew> = mapOf(
        0 to JellySkew(10.5f, 0f),
        1 to JellySkew(8.2f, 15f),
        2 to JellySkew(5.8f, 27f),
        3 to JellySkew(3.5f, 35f),
        4 to JellySkew(1.2f, 39f),
        5 to JellySkew(-1.2f, 39f),
        6 to JellySkew(-3.5f, 35f),
        7 to JellySkew(-5.8f, 27f),
        8 to JellySkew(-8.2f, 15f),
        9 to JellySkew(-10.5f, 0f),
    )

    /** Column 9's skew/drop is also what bksp/enter use (867-877's last rule, 877). */
    private val JELLY_SKEW_FALLBACK = JELLY_SKEW_TABLE.getValue(9)

    /** `col == null` (bksp/enter carry no `data-col`) resolves to column 9's values,
     *  exactly like the CSS selector list at 876-877 groups them together. */
    fun jellySkew(col: Int?): JellySkew =
        if (col == null) JELLY_SKEW_FALLBACK else JELLY_SKEW_TABLE[col] ?: JELLY_SKEW_FALLBACK

    // keyboard.html ~4534: const STONE_PIPS=[...] — 19-colour muted LED palette.
    val STONE_PIPS: List<String> = listOf(
        "#8a3f3f", "#7a7a42", "#8a7d40", "#3f7a68", "#40507a", "#8a4040", "#8a6540",
        "#6f7a40", "#7a8a42", "#3f7a75", "#8a7040", "#8a8245", "#6f8a45", "#3f7a7a", "#7a7540",
        "#3f7a5f", "#3f7570", "#8a8040", "#3f7580",
    )

    /** keyboard.html ~4537: function stonePip(ch){ return STONE_PIPS[(ch.toLowerCase().charCodeAt(0)*7)%STONE_PIPS.length]; } */
    fun stonePip(ch: Char): String {
        val code = ch.lowercaseChar().code
        val idx = ((code * 7) % STONE_PIPS.size + STONE_PIPS.size) % STONE_PIPS.size
        return STONE_PIPS[idx]
    }

    /**
     * showKeyPopup()'s per-style popup size, keyboard.html 10022-10036:
     * candy pw=w*1.12,ph=h*1.26; jelly pw=w*1.26,ph=h*1.18; everything else
     * (including stone, which keeps the wider default bubble) pw=w*1.3,ph=h*1.1.
     * `st` is CFG.keyStyle (the shape actually in effect), not a [CapKind] —
     * the JS keys this purely off the global key style, never the key kind.
     */
    fun popupSize(st: String, w: Float, h: Float): Pair<Float, Float> = when (st) {
        "candy" -> Math.round(w * 1.12f).toFloat() to Math.round(h * 1.26f).toFloat()
        "jelly" -> Math.round(w * 1.26f).toFloat() to Math.round(h * 1.18f).toFloat()
        else -> Math.round(w * 1.3f).toFloat() to Math.round(h * 1.1f).toFloat()
    }

    /**
     * Resolves a CSS `inset: top% right% bottom% left%` shorthand (as used by
     * `.cpk.letterkey::before` 758, `.cpk.cpspace::before` 787 and `.cpcaps::after`
     * 502) against a `w`×`h` box into local px `[left, top, right, bottom]`.
     */
    fun cssInset(w: Float, h: Float, topPct: Float, rightPct: Float, bottomPct: Float, leftPct: Float): FloatArray =
        floatArrayOf(w * leftPct, h * topPct, w * (1f - rightPct), h * (1f - bottomPct))

    /**
     * Maps one point of the jelly space-bar's bowed-cap SVG
     * (`viewBox="0 -8 702 452" preserveAspectRatio="none"`, keyboard.html 891)
     * into the local (0,0)-(w,h) space of a destination rect of that size —
     * the non-uniform (`preserveAspectRatio="none"`) viewBox-to-rect mapping:
     * `local = (v - viewBoxOrigin) * (destSize / viewBoxSize)`.
     */
    fun jellySpaceMapPoint(vx: Float, vy: Float, w: Float, h: Float): FloatArray {
        val sx = w / 702f
        val sy = h / 452f
        return floatArrayOf(vx * sx, (vy + 8f) * sy)
    }

    /**
     * Effective on-canvas width of the jelly space bar's outline stroke
     * (`stroke-width='16'` in the 702x452 SVG viewBox, keyboard.html 895) once
     * that SVG is stretched non-uniformly (`preserveAspectRatio="none"`) onto a
     * `w`×`h` box: a browser scales stroke width by the LOCAL transform, so a
     * horizontal segment's thickness follows the Y scale and a vertical
     * segment's follows the X scale — there is no single correct width once
     * `w`×`h` isn't a 702:452 rectangle. [jellySpaceMapPoint]'s own path is
     * mostly horizontal top/bottom runs with short vertical sides, so the
     * average of the two axis scales is the closest single-width approximation
     * a plain `Paint.strokeWidth` (which can't vary by segment) can offer.
     */
    fun jellySpaceStrokeWidth(w: Float, h: Float): Float {
        val sx = w / 702f
        val sy = h / 452f
        return 16f * (sx + sy) / 2f
    }
}
