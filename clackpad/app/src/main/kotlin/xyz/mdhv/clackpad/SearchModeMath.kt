package xyz.mdhv.clackpad

/**
 * ROUND 5 / item 1 (extended ROUND 7 / item 4) — WHICH IN-KEYBOARD QUERY THE
 * BOARD IS CAPTURING FOR.
 *
 * Every kind behaves identically as far as [NativeKeyboardView] is concerned
 * (every key routes into a query buffer instead of the field, the strip band
 * shows the query, the trackpad-row band shows the results); the ONLY
 * differences are what a result looks like and what tapping one does, and
 * both of those are decided by the host/tab, not by the board.
 *
 * [EMOJI] and [DICT] are fully HOST-owned (see [ToolsHost.openKeyboardSearch]
 * — the host itself runs the search and applies the result). [CLIP],
 * [STICKERS], [GIF] and [TEXT] are round-7/item4's own addition: these keep
 * their existing data/loaders in the TAB that opened them (the clip
 * coverflow, the sticker grid, the GIF masonry, a plain text field), so the
 * host does no more than relay the board's events to a
 * [ToolsHost.KeyboardSearchCallback] the tab hands over when it calls
 * [ToolsHost.openKeyboardSearch] — see that method's own doc for the split.
 * [TEXT] is the generic "type into this field" kind used by more than one
 * tab (the Macro tab's naming field, the sticker editor's caption field).
 *
 * [SMART_ACTION_APPS] — reported: "it's the share sheet but made intelligent
 * and searchable." Opened by tapping "Yes" on the cursor-adjacent phone
 * smart chip ("Act on <number>?", see [SmartActionDetector] and
 * [NativeKeyboardListener.onSmartChipActOn]); the list then narrows as the
 * user types. HOST-owned like [EMOJI]/[DICT] (no tab is involved — it opens
 * straight off the suggestion strip, never from inside the Tools Panel), but
 * its own result list comes from [SmartActionApps] (which apps can actually
 * act on the detected phone number on THIS device) rather than an on-device
 * text corpus.
 */
enum class KeyboardSearchKind { EMOJI, DICT, CLIP, STICKERS, GIF, TEXT, SMART_ACTION_APPS,
    /** Jotpad quick-jot: type a NEW idea into the strip-band buffer (never the host field) and file it as a note.
     *  Host-owned like [SMART_ACTION_APPS] (opened from the Jot tab, not owned by a tab's own callback); the
     *  results row holds Save / Undo / Discard chips instead of hits, and the buffer cap is [SearchModeMath.MAX_JOT]. */
    JOT }

/**
 * ROUND 5 / item 1 — the pure arithmetic behind the in-keyboard query mode,
 * split out of [NativeKeyboardView] for the same reason [TrackpadMath] and
 * [ClipFlowMath] are: a plain-JVM unit test can pin the query-buffer rules
 * and the results-row geometry without standing up a View, a Canvas or a
 * Robolectric looper.
 *
 * NEW BEHAVIOUR, NOT A PORT. `assets/keyboard.html` has no equivalent: its
 * emoji search (`buildEmojiSearch()`, ~8787-8836) builds a SECOND, miniature
 * keyboard inside the picker and types into it with `bridge.typeKey`, and it
 * has no in-keyboard dictionary query surface at all (Define there is the
 * tools-panel tab only). The round-5 owner rejected that mini-keyboard shape
 * outright — "the actual keyboard does not engage in the emoji search, or
 * the in-keyboard dictionary — that's not correct" — so the real board stays
 * exactly as it is and merely re-points its output, which is what everything
 * below describes.
 *
 * DESIGN UNITS throughout, same 1637-wide portrait canvas as
 * [PortraitLayout]; nothing here knows about pixels or [PortraitGeometry].
 */
object SearchModeMath {

    /** A hard cap on the query buffer. Nothing useful is ever searched past
     *  this, and it keeps a stuck key from growing the string without bound
     *  (the strip ellipsizes long queries anyway — see
     *  [NativeKeyboardView]'s own `drawSearchStrip`). */
    const val MAX_QUERY = 48

    /** The quick-jot buffer's cap — an idea, not a search term, so far above [MAX_QUERY]
     *  (kept equal to [JotCapture.JOT_BUFFER_MAX]). */
    const val MAX_JOT = 2000

    /** The buffer cap for [kind]. */
    fun maxFor(kind: KeyboardSearchKind): Int = if (kind == KeyboardSearchKind.JOT) MAX_JOT else MAX_QUERY

    /** Gap between two adjacent result cells. */
    const val RESULT_GAP = 10f

    /** Leading/trailing padding inside the results row, so the first cell
     *  isn't jammed against the board edge and the last one can be scrolled
     *  fully clear of it. */
    const val ROW_PAD = 20f

    /** The placeholder shown while the query is still empty — the SAME words
     *  each surface's own in-panel search box used before this redesign
     *  (`EmojiTabView`'s "Search emoji", `DefineContentView`'s "Look up a
     *  word"), so the affordance reads as the same one that moved, not a new
     *  one. */
    fun placeholder(kind: KeyboardSearchKind): String = when (kind) {
        KeyboardSearchKind.EMOJI -> "Search emoji"
        KeyboardSearchKind.DICT -> "Look up a word"
        KeyboardSearchKind.CLIP -> "Search clips"
        KeyboardSearchKind.STICKERS -> "Search stickers"
        KeyboardSearchKind.GIF -> "Search GIFs"
        KeyboardSearchKind.TEXT -> "Type"
        KeyboardSearchKind.SMART_ACTION_APPS -> "Choose an app"
        KeyboardSearchKind.JOT -> "Jot an idea…"
    }

    /** The line drawn in the results band before anything has been typed.
     *  Never actually shown for [KeyboardSearchKind.TEXT] (its results list
     *  always holds at least the "Done" chip — see [NativeKeyboardView]'s own
     *  `drawSearchResults`), but a real branch is kept here anyway so this
     *  `when` stays exhaustive without an `else`. */
    fun emptyHint(kind: KeyboardSearchKind, query: String): String = when {
        query.isBlank() -> when (kind) {
            KeyboardSearchKind.EMOJI -> "Type to search emoji"
            KeyboardSearchKind.DICT -> "Type a word to look it up"
            KeyboardSearchKind.CLIP -> "Type to search your clips"
            KeyboardSearchKind.STICKERS -> "Type to search stickers"
            KeyboardSearchKind.GIF -> "Type to search GIFs"
            KeyboardSearchKind.TEXT -> ""
            KeyboardSearchKind.SMART_ACTION_APPS -> ""
            KeyboardSearchKind.JOT -> ""
        }
        else -> when (kind) {
            KeyboardSearchKind.EMOJI -> "No matching emoji"
            KeyboardSearchKind.DICT -> "No matching words"
            KeyboardSearchKind.CLIP -> "No clips match \"$query\""
            KeyboardSearchKind.STICKERS -> "No matching stickers"
            KeyboardSearchKind.GIF -> "No matching GIFs"
            KeyboardSearchKind.TEXT -> ""
            KeyboardSearchKind.SMART_ACTION_APPS -> "No apps match \"$query\""
            KeyboardSearchKind.JOT -> ""
        }
    }

    /**
     * Add [text] to the query. Whitespace is normalised to a single ordinary
     * space (a newline can never reach the buffer — Enter SUBMITS in query
     * mode, see [NativeKeyboardView]'s own key routing — but an alt-glyph or
     * a macro replay could hand one over), and a leading space is dropped
     * outright: "  cat" and "cat" are the same search, and a query that
     * starts with a space reads as a bug, not as a search.
     */
    fun append(query: String, text: String, max: Int = MAX_QUERY): String {
        if (text.isEmpty()) return query
        val cleaned = buildString {
            for (c in text) append(if (c.isWhitespace()) ' ' else c)
        }
        val joined = query + cleaned
        val trimmedLead = joined.trimStart(' ')
        return if (trimmedLead.length <= max) trimmedLead else trimmedLead.substring(0, max)
    }

    /** One backspace. Returns the query unchanged when it is already empty —
     *  the CALLER decides what an empty-buffer backspace means (see
     *  [NativeKeyboardView]'s own "backspace on an empty query leaves query
     *  mode" rule), so this stays a pure string operation. */
    fun backspace(query: String): String = if (query.isEmpty()) query else query.dropLast(1)

    /** The left edge of each result cell, laid out left-to-right from
     *  [ROW_PAD] with [RESULT_GAP] between neighbours. */
    fun lefts(widths: List<Float>, gap: Float = RESULT_GAP, padStart: Float = ROW_PAD): List<Float> {
        val out = ArrayList<Float>(widths.size)
        var pen = padStart
        for (w in widths) {
            out.add(pen)
            pen += w + gap
        }
        return out
    }

    /** Total scrollable width of the row: both pads, every cell and every
     *  gap between them. Zero for an empty row (there is nothing to scroll
     *  and no padding worth reserving). */
    fun totalWidth(widths: List<Float>, gap: Float = RESULT_GAP, pad: Float = ROW_PAD): Float {
        if (widths.isEmpty()) return 0f
        var sum = 2 * pad
        for (w in widths) sum += w
        sum += gap * (widths.size - 1)
        return sum
    }

    /**
     * Clamp a results-row scroll offset. The row starts at 0 (nothing to the
     * left of the first cell) and can be dragged left as far as the last
     * cell's trailing edge, never further; a row narrower than its viewport
     * cannot scroll at all. Same shape as [NativeKeyboardView]'s own
     * `stripDragRange`, minus that one's viewport-left origin (the results
     * row's layout space starts at the row's own left edge).
     */
    fun clampScroll(scroll: Float, total: Float, viewport: Float): Float {
        if (total <= viewport) return 0f
        val min = viewport - total
        return scroll.coerceIn(min, 0f)
    }
}
