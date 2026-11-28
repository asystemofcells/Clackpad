package xyz.mdhv.clackpad

import kotlin.math.PI
import kotlin.math.sin

/**
 * ANDROID-FREE math for the chin dot-matrix (keyboard.html:4687-4919, CSS 438-493)
 * — the bitmap font, the per-glyph/per-frame grid layout, and every mode's
 * per-cell brightness function. Kept separate from [ChinDotMatrix] (which owns the
 * `Canvas`/`Paint` side) so all of it runs as plain JVM unit tests.
 *
 * Ported number-for-number from the `DOT_FONT` table and the `textDotsGrid`/
 * `chinDrawDots`/`renderChin*Frame`/`chinKeyActivityPing` functions at the cited
 * JS line range — see each function's doc for its JS counterpart.
 */
object ChinDotMatrixMath {

    /** `DOT_FONT_W`/`DOT_FONT_H` (keyboard.html ~4706). */
    const val FONT_W = 5
    const val FONT_H = 7

    /** `chinDrawDots`'s `P=7, R=2.1` (keyboard.html ~4788) — both DESIGN px. */
    const val PITCH = 7f
    const val RADIUS = 2.1f

    /**
     * `DOT_FONT` (keyboard.html ~4707-4757): a 5x7 bitmap glyph per character,
     * `'#'` lit / `'.'` unlit, top row first. Unknown characters fall back to
     * `' '` (an all-blank glyph) at the call site, exactly like the JS's
     * `DOT_FONT[ch]||DOT_FONT[' ']`.
     */
    val DOT_FONT: Map<Char, List<String>> = mapOf(
        ' ' to listOf(".....", ".....", ".....", ".....", ".....", ".....", "....."),
        'A' to listOf(".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"),
        'B' to listOf("####.", "#...#", "#...#", "####.", "#...#", "#...#", "####."),
        'C' to listOf(".####", "#....", "#....", "#....", "#....", "#....", ".####"),
        'D' to listOf("###..", "#..#.", "#...#", "#...#", "#...#", "#..#.", "###.."),
        'E' to listOf("#####", "#....", "#....", "####.", "#....", "#....", "#####"),
        'F' to listOf("#####", "#....", "#....", "####.", "#....", "#....", "#...."),
        'G' to listOf(".####", "#....", "#....", "#.###", "#...#", "#...#", ".####"),
        'H' to listOf("#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"),
        'I' to listOf("#####", "..#..", "..#..", "..#..", "..#..", "..#..", "#####"),
        'J' to listOf("..###", "...#.", "...#.", "...#.", "...#.", "#..#.", ".##.."),
        'K' to listOf("#...#", "#..#.", "#.#..", "##...", "#.#..", "#..#.", "#...#"),
        'L' to listOf("#....", "#....", "#....", "#....", "#....", "#....", "#####"),
        'M' to listOf("#...#", "##.##", "#.#.#", "#...#", "#...#", "#...#", "#...#"),
        'N' to listOf("#...#", "##..#", "#.#.#", "#..##", "#...#", "#...#", "#...#"),
        'O' to listOf(".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."),
        'P' to listOf("####.", "#...#", "#...#", "####.", "#....", "#....", "#...."),
        'Q' to listOf(".###.", "#...#", "#...#", "#...#", "#.#.#", "#..#.", ".##.#"),
        'R' to listOf("####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#"),
        'S' to listOf(".####", "#....", "#....", ".###.", "....#", "....#", "####."),
        'T' to listOf("#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."),
        'U' to listOf("#...#", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."),
        'V' to listOf("#...#", "#...#", "#...#", "#...#", "#...#", ".#.#.", "..#.."),
        'W' to listOf("#...#", "#...#", "#...#", "#.#.#", "#.#.#", "##.##", "#...#"),
        'X' to listOf("#...#", "#...#", ".#.#.", "..#..", ".#.#.", "#...#", "#...#"),
        'Y' to listOf("#...#", "#...#", ".#.#.", "..#..", "..#..", "..#..", "..#.."),
        'Z' to listOf("#####", "....#", "...#.", "..#..", ".#...", "#....", "#####"),
        '0' to listOf(".###.", "#...#", "#..##", "#.#.#", "##..#", "#...#", ".###."),
        '1' to listOf("..#..", ".##..", "..#..", "..#..", "..#..", "..#..", "#####"),
        '2' to listOf(".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####"),
        '3' to listOf(".###.", "#...#", "....#", "..##.", "....#", "#...#", ".###."),
        '4' to listOf("...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."),
        '5' to listOf("#####", "#....", "####.", "....#", "....#", "#...#", ".###."),
        '6' to listOf("..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###."),
        '7' to listOf("#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#..."),
        '8' to listOf(".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###."),
        '9' to listOf(".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##.."),
        '.' to listOf(".....", ".....", ".....", ".....", ".....", ".....", "..#.."),
        ',' to listOf(".....", ".....", ".....", ".....", ".....", "..#..", ".#..."),
        '!' to listOf("..#..", "..#..", "..#..", "..#..", "..#..", ".....", "..#.."),
        '?' to listOf(".###.", "#...#", "....#", "..##.", "..#..", ".....", "..#.."),
        ':' to listOf(".....", "..#..", ".....", ".....", "..#..", ".....", "....."),
        '\'' to listOf("..#..", "..#..", ".....", ".....", ".....", ".....", "....."),
        '-' to listOf(".....", ".....", ".....", "#####", ".....", ".....", "....."),
    )

    /** [DOT_FONT] lookup with the JS's `DOT_FONT[ch]||DOT_FONT[' ']` fallback. */
    fun glyphOf(ch: Char): List<String> = DOT_FONT[ch] ?: DOT_FONT.getValue(' ')

    /**
     * `textDotsGrid` (keyboard.html ~4759-4767): uppercases [text], lays every
     * character's glyph side by side with one blank column between glyphs (not
     * after the last one), and returns it row-major — `FONT_H` rows, each
     * `chars.size * FONT_W + (chars.size - 1)` columns wide (0 for an empty
     * string, matching the JS's `(text||' ')` — an empty/blank input still
     * produces one space glyph's width).
     */
    fun textDotsGrid(text: String): List<List<Int>> {
        val chars = (text.ifEmpty { " " }).uppercase().toList()
        val rows = MutableList(FONT_H) { mutableListOf<Int>() }
        chars.forEachIndexed { i, ch ->
            val g = glyphOf(ch)
            for (r in 0 until FONT_H) for (c in 0 until FONT_W) rows[r].add(if (g[r][c] == '#') 1 else 0)
            if (i < chars.size - 1) for (r in 0 until FONT_H) rows[r].add(0)
        }
        return rows
    }

    /** `chinGridDims` (keyboard.html ~4787): `w`/`h` are DESIGN px (the chin canvas
     *  is `KBW x chinH`, un-scaled design units — see [ChinDotMatrix.draw]). */
    fun gridDims(w: Float, h: Float): Pair<Int, Int> =
        Math.floor((w / PITCH).toDouble()).toInt() to Math.floor((h / PITCH).toDouble()).toInt()

    /** The centred grid's pixel offset to its first dot's centre — `chinDrawDots`'s
     *  `offX=(w-cols*P)/2+P/2, offY=(h-rows*P)/2+P/2`. */
    fun gridOffset(w: Float, h: Float, cols: Int, rows: Int): Pair<Float, Float> =
        (w - cols * PITCH) / 2f + PITCH / 2f to (h - rows * PITCH) / 2f + PITCH / 2f

    /**
     * `chinDrawDots`'s per-dot brightness→alpha rule: `b<=0.03` renders the
     * "unlit" dim always-on dot at alpha `0.08`; otherwise the dot's own
     * brightness IS its alpha. [raw] is clamped to `0..1` first, exactly like the
     * JS's own `Math.max(0,Math.min(1,onSet(c,r)))` before the threshold check.
     */
    fun dotAlpha(raw: Double): Double {
        val b = raw.coerceIn(0.0, 1.0)
        return if (b <= 0.03) 0.08 else b
    }

    /** `text` mode's breathing brightness — `0.72+0.28*Math.sin((t-start)*0.0016)`
     *  (keyboard.html ~4897), `elapsedMs` already being `t-start`. */
    fun textBreathBrightness(elapsedMs: Double): Double = 0.72 + 0.28 * sin(elapsedMs * 0.0016)

    /**
     * `marquee` mode's per-frame scroll advance — the JS increments
     * `chinMarqueeX+=0.28` once per `requestAnimationFrame` (~16.6667ms), so this
     * takes the elapsed time since the LAST draw call and scales that same
     * 0.28px/16.6667ms rate by it, then wraps into `0..gw` (mirrors the JS's
     * `if(chinMarqueeX>=gw) chinMarqueeX-=gw`, generalised to also handle a
     * negative wrap since this is now continuous-time rather than a fixed +0.28
     * step). `gw<=0` returns the unmodified [prevOffset] rather than dividing by
     * zero (an empty grid never happens in practice — `textDotsGrid` always
     * returns at least one glyph's width — but this keeps the function total).
     */
    fun marqueeAdvance(prevOffset: Double, deltaMs: Double, gw: Int): Double {
        if (gw <= 0) return prevOffset
        val pxPerMs = 0.28 / 16.6667
        var x = (prevOffset + deltaMs * pxPerMs) % gw
        if (x < 0) x += gw
        return x
    }

    /** `renderChinClockFrame` (keyboard.html ~4874-4879): `HH` + a colon that
     *  blinks to a space on odd seconds + `MM`. */
    fun clockString(hour: Int, minute: Int, second: Int): String {
        val hh = hour.coerceIn(0, 99).toString().padStart(2, '0')
        val mm = minute.coerceIn(0, 99).toString().padStart(2, '0')
        val sep = if (second % 2 == 0) ":" else " "
        return hh + sep + mm
    }

    /** `chinKeyActivityPing`'s per-press spike, made pure by taking the spike
     *  centre column and a `[0,1)` random sample per affected column instead of
     *  reaching for `Math.random()` itself (keyboard.html ~4884-4892) — the
     *  caller ([ChinDotMatrix.keyPing]) supplies both from its own `Random`.
     *  Mutates [cols] in place, exactly like the JS mutating `chinMeterCols`. */
    fun meterPing(cols: DoubleArray, center: Int, randomSample: (Int) -> Double) {
        val n = cols.size
        if (n == 0) return
        val spread = maxOf(2, (n * 0.12).toInt())
        for (i in -spread..spread) {
            val idx = center + i
            if (idx < 0 || idx >= n) continue
            val amt = (1.0 - kotlin.math.abs(i).toDouble() / spread) * (0.6 + randomSample(idx) * 0.4)
            cols[idx] = minOf(1.0, cols[idx] + amt)
        }
    }

    /** `renderChinMeterFrame`'s per-frame decay — `chinMeterCols[i]*=0.90`
     *  (keyboard.html ~4907). */
    fun meterDecay(cols: DoubleArray): DoubleArray = DoubleArray(cols.size) { cols[it] * 0.90 }

    /** `renderChinMeterFrame`'s bar height in rows for a column's level. */
    fun meterBarRows(level: Double, rows: Int): Int = Math.round(level * rows).toInt()

    /** `renderChinEqFrame`'s per-column ambient level (keyboard.html ~4915-4918):
     *  `v=(sin(t*0.0022+phase)+sin(t*0.0037+phase*1.7)*0.6+1.3)/2.9`,
     *  `phase=col*0.55`, clamped to `0..1`. */
    fun eqLevel(elapsedMs: Double, col: Int): Double {
        val phase = col * 0.55
        val v = (sin(elapsedMs * 0.0022 + phase) + sin(elapsedMs * 0.0037 + phase * 1.7) * 0.6 + 1.3) / 2.9
        return v.coerceIn(0.0, 1.0)
    }
}
