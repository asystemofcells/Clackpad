package xyz.mdhv.clackpad

/**
 * LAYER 2 PROTECTION — the AI dialect-erasure guard and the deterministic
 * repeated-word collapse, native Kotlin ports of two blocks in
 * `assets/keyboard.html`:
 *
 *  - `AI dialect-erasure guard (_diffWords/aiVernacularGuard)`, starting at
 *    the comment "── Layer 2 protection — AI: dialect-erasure guard" (a block
 *    comment opener in the source, not reproduced literally here — Kotlin
 *    block comments don't nest).
 *  - `deterministicProofread (repeated-word collapse + layer-2 exception)`,
 *    starting `function deterministicProofread(text,isAttestedPair,capitalise){`.
 *    Round 22: the same JS block also carries `proofreadWouldChange` / `proofProbe`, the WebView keyboard's port of
 *    [proofreadWouldChange] below (the labelled "Fix typos" chip's gate); `tests/proofread-chip.test.js` pins it
 *    case for case against `ProofreadChipGateTest`.
 *
 * Both blocks are extracted by `scripts/extract_logic.mjs` (Region H) into
 * `tests/generated/logic.generated.cjs`; [VernacularGuardTest] mirrors
 * `tests/vernacular-layer2.test.js`'s "protection" sections case for case.
 *
 * WHY THIS EXISTS (kept from the JS header, verbatim in spirit): we cannot
 * stop an AI grammar model normalizing dialect toward "standard" English —
 * that is what these models are trained to do, and there is no flag that
 * turns it off. What we CAN do is refuse to apply the parts of that
 * normalization that land on the user's own attested vernacular: word-diff
 * the model's OUTPUT against the INPUT we actually sent it, and wherever a
 * changed span REMOVED or REWROTE a promoted vernacular word or pair, revert
 * just that span back to what the user typed. Everything the model changed
 * elsewhere (real typos, punctuation, capitalization) still applies — this is
 * not "reject the whole rewrite", it's span-level.
 *
 * Deliberately word-level LCS, not a real NLP diff — "keep it simple and
 * conservative" per the design brief. When a changed span is ambiguous
 * (touches ANY attested vernacular at all, even alongside an unrelated real
 * fix), this favours the user's own input over the model's rewrite.
 *
 * NO GLOBALS, matching [Autocorrect] / [GlideDecoder]: in keyboard.html both
 * `aiVernacularGuard(input,output,isVern)` and
 * `deterministicProofread(text,isAttestedPair)` fall back to the module-global
 * `vernAttested()` when their predicate argument is omitted
 * (`isVern||vernAttested`, `isAttestedPair||(w=>vernAttested(w+' '+w))`).
 * `vernAttested`/`vernObserve`/`VERN_PAIRS` belong to a DIFFERENT source block
 * (the `VERN_PROMOTE.. setFieldApp` sweep, folded into Region D's autocorrect
 * extraction — see extract_logic.mjs's Region H note) and are out of scope
 * for this port. Here the predicate is always an explicit function parameter
 * — never a fallback to a shared learned-word store — exactly per this port's
 * brief. [VernacularGuardTest] documents, at each affected case, the two JS
 * tests that specifically exercise the *omitted-argument* default-to-real-
 * vernAttested wiring and cannot be reproduced verbatim without that other
 * module; those cases are ported with an explicit predicate that reproduces
 * the same decision instead of silently changing behaviour.
 */
object VernacularGuard {

    /** One entry of a word-level diff's edit script, in OUTPUT order. */
    enum class DiffOpType { SAME, DEL, INS }

    /**
     * `SAME` carries the (equal) token on both sides, `DEL` an input-only
     * token (`a`), `INS` an output-only token (`b`).
     */
    data class DiffOp(val type: DiffOpType, val a: String? = null, val b: String? = null)

    /**
     * Word-level LCS diff. Mirrors `_diffWords(a,b)`: a plain O(n·m) dynamic
     * program, then a greedy left-to-right walk that prefers `same` whenever
     * the current tokens match, and otherwise breaks ties toward `del` (JS:
     * `dp[i+1][j]>=dp[i][j+1]` — `>=`, not `>`, so a tie favours consuming the
     * input side first).
     */
    fun diffWords(a: List<String>, b: List<String>): List<DiffOp> {
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1
                else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val ops = mutableListOf<DiffOp>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { ops.add(DiffOp(DiffOpType.SAME, a[i], b[j])); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { ops.add(DiffOp(DiffOpType.DEL, a = a[i])); i++ }
                else -> { ops.add(DiffOp(DiffOpType.INS, b = b[j])); j++ }
            }
        }
        while (i < n) { ops.add(DiffOp(DiffOpType.DEL, a = a[i])); i++ }
        while (j < m) { ops.add(DiffOp(DiffOpType.INS, b = b[j])); j++ }
        return ops
    }

    /**
     * [words] split on whitespace, PLUS the exact original whitespace run
     * that preceded each one (`gaps[i]` precedes `words[i]`; `gaps[words.size]`
     * is whatever trails the last word, possibly empty). `gaps.size` is
     * always `words.size + 1`. Mirrors `_tokenizeWS(s)` — this is how the
     * guard restores the source's real formatting (newlines, blank lines,
     * tabs, multi-space runs) instead of assuming single-space joins.
     */
    data class TokenizedWs(val words: List<String>, val gaps: List<String>)

    private val WS_TOKEN_RE = Regex("(\\s*)(\\S+)")

    fun tokenizeWs(s: String): TokenizedWs {
        val words = mutableListOf<String>()
        val gaps = mutableListOf<String>()
        var lastEnd = 0
        for (match in WS_TOKEN_RE.findAll(s)) {
            gaps.add(match.groupValues[1])
            words.add(match.groupValues[2])
            lastEnd = match.range.last + 1
        }
        gaps.add(s.substring(lastEnd))
        return TokenizedWs(words, gaps)
    }

    /**
     * Word-diffs [input] (what we sent the model) against [output] (what it
     * gave back) and reverts any changed span that touches attested
     * vernacular. [isVern] takes one or two space-joined words — the same
     * shape `vernAttested()` accepts in the JS — and answers "has the user
     * attested this as their own vernacular?"; it is always an explicit
     * parameter here (see this file's header note).
     *
     * Returns [output] unchanged when either side is empty or the two are
     * already equal — there is nothing to diff, and an empty model reply is
     * an error case handled elsewhere, not a guard concern. Mirrors
     * `aiVernacularGuard(input,output,isVern)`
     * exactly, including reconstructing each emitted token from whichever
     * side it was sourced from (never a fixed single-space join, so line
     * breaks / blank lines / multi-space runs the model left untouched
     * survive).
     */
    fun aiVernacularGuard(input: String, output: String, isVern: (String) -> Boolean): String {
        if (input.isEmpty() || output.isEmpty() || input == output) return output
        val aTok = tokenizeWs(input)
        val bTok = tokenizeWs(output)
        val a = aTok.words
        val b = bTok.words
        if (a.isEmpty() || b.isEmpty()) return output

        val ops = diffWords(a, b)

        // Each accepted output token: which side it was sourced from, and its
        // index into that side's words/gaps.
        data class OutTok(val fromInput: Boolean, val idx: Int)

        val outTokens = mutableListOf<OutTok>()
        var aPos = 0
        var bPos = 0
        var hunkStart = -1
        val hunkDel = mutableListOf<String>()
        val hunkDelIdx = mutableListOf<Int>()
        val hunkIns = mutableListOf<String>()
        val hunkInsIdx = mutableListOf<Int>()

        fun wordAt(list: List<String>, idx: Int): String = if (idx in list.indices) list[idx] else ""

        fun flush() {
            if (hunkDel.isEmpty() && hunkIns.isEmpty()) return
            var revert = false
            if (hunkDel.isNotEmpty()) {
                val prevWord = wordAt(a, hunkStart - 1)
                val nextWord = wordAt(a, hunkStart + hunkDel.size)
                var k = 0
                while (k < hunkDel.size && !revert) {
                    val w = hunkDel[k]
                    revert = isVern(w) ||
                        (k == 0 && prevWord.isNotEmpty() && isVern("$prevWord $w")) ||
                        (k == hunkDel.size - 1 && nextWord.isNotEmpty() && isVern("$w $nextWord")) ||
                        (k < hunkDel.size - 1 && isVern("$w ${hunkDel[k + 1]}"))
                    k++
                }
            }
            if (revert) hunkDelIdx.forEach { outTokens.add(OutTok(true, it)) }
            else hunkInsIdx.forEach { outTokens.add(OutTok(false, it)) }
            hunkDel.clear(); hunkIns.clear(); hunkDelIdx.clear(); hunkInsIdx.clear(); hunkStart = -1
        }

        for (op in ops) {
            when (op.type) {
                DiffOpType.SAME -> { flush(); outTokens.add(OutTok(false, bPos)); aPos++; bPos++ }
                DiffOpType.DEL -> {
                    if (hunkStart < 0) hunkStart = aPos
                    hunkDel.add(op.a!!); hunkDelIdx.add(aPos); aPos++
                }
                DiffOpType.INS -> {
                    if (hunkStart < 0) hunkStart = aPos
                    hunkIns.add(op.b!!); hunkInsIdx.add(bPos); bPos++
                }
            }
        }
        flush()
        if (outTokens.isEmpty()) return output

        val sb = StringBuilder()
        for (t in outTokens) {
            val tok = if (t.fromInput) aTok else bTok
            sb.append(tok.gaps[t.idx]).append(tok.words[t.idx])
        }
        val last = outTokens.last()
        val lastTok = if (last.fromInput) aTok else bTok
        sb.append(lastTok.gaps[last.idx + 1])
        return sb.toString()
    }

    // Same character classes as the JS: \w is [A-Za-z0-9_] in both engines,
    // and (verified against the real JVM regex engine, not assumed) a
    // backreference under CASE_INSENSITIVE compares case-insensitively too —
    // "The the" collapses via \1 exactly as it does in V8.
    private val REPEATED_WORD_RE = Regex("\\b(\\w+)([ \\t]+)\\1\\b", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_RE = Regex("[ \\t]{2,}")
    private val SPACE_BEFORE_PUNCT_RE = Regex("[ \\t]+([,.;:!?])")
    private val SENTENCE_START_RE = Regex("(^\\s*|[.!?]\\s+)([a-z])")

    /**
     * Deterministic (non-AI) proofreading pass: collapses double spaces,
     * collapses an immediately-repeated word ("the the" → "the") UNLESS
     * [isAttestedPair] says the repetition is the user's own attested
     * vernacular (reduplication, e.g. "different different"), tightens space
     * before punctuation, and — unless [codeMode] is set or [capitalise] is
     * false — capitalizes the first letter of the string and of each sentence.
     * ([capitalise] is round 20's: a search box, an address bar or any field
     * whose app asked for no capitals must not have its lower-case text
     * "fixed" into capitals — see `HorizKeebService.proofreadCapitalises`.) Mirrors
     * `deterministicProofread(text,isAttestedPair)`; `CFG.codeMode` in the JS
     * becomes the explicit [codeMode] parameter here (see this file's header
     * note on why no CFG global is read).
     *
     * The repeated-word collapse repeats to a fixed point (JS: a
     * `do { … } while(out!==prev)`), so "the the the" fully collapses to "the"
     * rather than leaving one pair behind from non-overlapping regex matches.
     */
    fun deterministicProofread(
        text: String,
        isAttestedPair: (String) -> Boolean,
        codeMode: Boolean = false,
        capitalise: Boolean = true,
    ): String {
        if (text.isEmpty()) return text
        var out = text
        out = MULTI_SPACE_RE.replace(out, " ")
        var prev: String
        do {
            prev = out
            out = REPEATED_WORD_RE.replace(out) { m ->
                val word = m.groupValues[1]
                if (isAttestedPair(word)) m.value else word
            }
        } while (out != prev)
        out = SPACE_BEFORE_PUNCT_RE.replace(out) { it.groupValues[1] }
        if (!codeMode && capitalise) {
            out = SENTENCE_START_RE.replace(out) { m -> m.groupValues[1] + m.groupValues[2].uppercase() }
        }
        return out
    }

    /**
     * Round 20 — "would the Fix typos chip actually fix anything in what was just typed?" The question the
     * strip asks to decide whether to offer the chip AT ALL, instead of showing a bare ✓ whenever the field
     * had any text. Kotlin-only (the JS has no such gate), and deliberately the SAME [deterministicProofread] the
     * chip's tap runs, so the chip is offered exactly when tapping it changes something.
     *
     * [recent] is the tail of the field the typing engine ALREADY holds (its per-keystroke context read — see
     * `NativeTypingEngine.candidates`), minus the half-typed word, so asking costs no extra InputConnection
     * round trip and does not flicker while a word is being typed. When [atFieldStart] is false that window begins
     * somewhere in the middle of the text, so its first (possibly cut) word is dropped and an "A" is put in front
     * of what is left: the window's first word must not read as the start of a sentence and be reported as
     * "needs a capital".
     *
     * [PROBE_TAIL] — only the last [PROBE_TAIL] characters are judged, so the chip answers for what was JUST typed
     * and withdraws a few words after the fault instead of lingering for the whole 100-character read window.
     * [capitalise] false (a field that asked for no capitals, an address / search box) takes the sentence-capital
     * rule out of the question, exactly as the tap itself does.
     *
     * Superset property (why the chip never lies): anything this reports is a fault the full-field pass the tap
     * runs finds too, because every rule is local (a repeated pair, a doubled space, a space before punctuation,
     * a sentence start) and the window is cut at a word boundary.
     */
    fun proofreadWouldChange(
        recent: String,
        atFieldStart: Boolean,
        isAttestedPair: (String) -> Boolean,
        codeMode: Boolean = false,
        capitalise: Boolean = true,
    ): Boolean {
        if (recent.isBlank()) return false
        var text = recent
        var fromStart = atFieldStart
        if (text.length > PROBE_TAIL) {
            text = text.substring(text.length - PROBE_TAIL)
            fromStart = false
        }
        if (!fromStart) {
            val cut = text.indexOfFirst { it.isWhitespace() }
            if (cut < 0) return false
            text = "A" + text.substring(cut)
        }
        return deterministicProofread(text, isAttestedPair, codeMode, capitalise) != text
    }

    /** How much of the field's tail [proofreadWouldChange] judges: about the last ten words. */
    const val PROBE_TAIL = 60
}
