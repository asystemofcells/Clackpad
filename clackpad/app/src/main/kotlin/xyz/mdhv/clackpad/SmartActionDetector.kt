package xyz.mdhv.clackpad

/**
 * Pure port of keyboard.html's contextual smart-action chips (~5175-5222):
 * `SMART_PATTERNS`/`detectSmartAction`/`smartActionUri`. Deliberately holds
 * no Android/view state of its own — [detect] takes exactly what the JS's
 * `detectSmartAction()` reads (`realBefore(200)`, the CFG gate, and the
 * per-session `smartChipDismissed` string) as plain arguments so this stays
 * unit-testable without Robolectric, mirroring [WordPrefixRules]'s own
 * "pure, Android-free object" shape.
 *
 * Ownership of the one piece of mutable state the JS keeps module-level
 * (`smartChipDismissed`) is the CALLER's (see [HorizKeebService]'s own
 * per-session field) — this object never remembers anything between calls,
 * so two independent callers (portrait/landscape) can never see each other's
 * dismissal, matching how keyboard.html only ever runs one ribbon at a time.
 */
object SmartActionDetector {

    /** keyboard.html's `{type,label,re}` entries (~5175-5180), byte-for-byte
     *  the same four patterns in the same priority order (first match wins —
     *  `Array.prototype.match` semantics on unanchored regexes, reproduced
     *  here by [Regex.find] over the same 200-char window). */
    private val PATTERNS: List<Triple<String, String, Regex>> = listOf(
        Triple(
            "phone", "Call",
            Regex("""(\+?\d{1,3}[-.\s]?)?\(?\d{3}\)?[-.\s]?\d{3}[-.\s]?\d{4}\b""")
        ),
        Triple(
            "email", "Email",
            Regex("""\b[\w.+-]+@[a-zA-Z0-9-]+\.[a-zA-Z]{2,}\b""")
        ),
        Triple(
            "date", "Calendar",
            Regex(
                """\b(\d{1,2}/\d{1,2}/\d{2,4}|\d{4}-\d{2}-\d{2}|(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?\s+\d{1,2}(st|nd|rd|th)?(,?\s+\d{4})?)\b""",
                RegexOption.IGNORE_CASE
            )
        ),
        Triple(
            "address", "Maps",
            Regex(
                """\d{1,5}\s+([A-Za-z]+\s){1,4}(street|st|avenue|ave|road|rd|blvd|boulevard|drive|dr|lane|ln|way|court|ct)\b""",
                RegexOption.IGNORE_CASE
            )
        ),
    )

    /** Port of `detectSmartAction()` (~5182-5192). [text] is the caller's own
     *  `realBefore(200)`-equivalent (already private-mode-gated — this
     *  object never reads a field itself); [dismissed] is the caller's
     *  remembered `smartChipDismissed`. Returns null when [smartChipsOn] is
     *  false, [text] is blank, or no LIVE pattern matches. keyboard.html's
     *  loop (~5186-5189) is `const m=text.match(p.re); if(m&&m[0]&&
     *  m[0]!==smartChipDismissed) return {...}` — the `return` sits INSIDE
     *  the inequality test, so a pattern whose match equals [dismissed] just
     *  falls through to the NEXT pattern rather than aborting the whole
     *  loop; only when every pattern is either non-matching or dismissed
     *  does detection fail. Mirrored here with `continue`, not a `return`
     *  on the dismissed branch. */
    fun detect(text: String, smartChipsOn: Boolean, dismissed: String): Match? {
        if (!smartChipsOn) return null
        if (text.isBlank()) return null
        for ((type, label, re) in PATTERNS) {
            val m = re.find(text)?.value
            if (m.isNullOrEmpty() || m == dismissed) continue
            return Match(type, label, m)
        }
        return null
    }

    /** Port of `smartActionUri(match)` (~5194-5198). */
    fun uri(match: Match): String? = when (match.type) {
        "phone" -> "tel:" + match.text.filter { it.isDigit() || it == '+' }
        "email" -> "mailto:" + match.text
        "address" -> "geo:0,0?q=" + encodeURIComponent(match.text)
        "date" -> "content://com.android.calendar/time/"
        else -> null
    }

    /** `java.net.URLEncoder` is `application/x-www-form-urlencoded` (space
     *  -> "+", `*` left unescaped as a literal), not JS's `encodeURIComponent`
     *  (space -> "%20", `*` escaped, `~` never escaped) — patched to match
     *  the JS output byte-for-byte for the address strings this ever sees. */
    private fun encodeURIComponent(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8")
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")

    /** keyboard.html's `{type,label,text}` match result. */
    data class Match(val type: String, val label: String, val text: String)

    // ── R10-11 — floating per-key app-launch icons for a SELECTED phone
    // number ──────────────────────────────────────────────────────────────
    // A NEW trigger, deliberately separate from [detect]/[dismissed]'s own
    // realBefore(200)-window machinery above: the request is explicit that
    // this fires off a text SELECTION, not the cursor-adjacent smart chip,
    // so there is no dismissal state to thread through here and no
    // "first pattern wins" priority against email/date/address — this only
    // ever asks "is the SELECTION, as a whole, one phone number?".

    /** Reuses the exact SAME "phone" [Regex] [detect] matches against
     *  (`PATTERNS[0]`, same priority-ordered list, never a duplicated
     *  pattern literal) but against a full SELECTED string with an
     *  effectively ANCHORED match — [Regex.find] still walks the string
     *  looking for the first match, but this only returns non-null when
     *  that match consumes the ENTIRE trimmed [selection], so selecting a
     *  whole sentence that merely CONTAINS a phone-shaped run of digits
     *  ("call me at 555-123-4567 ok?") does not surface the overlay; only
     *  selecting the number itself (optionally with surrounding
     *  whitespace) does. Returns the matched text, e.g. for the request's
     *  own example `"+91-8817837644"` selected verbatim, this returns that
     *  same string unchanged (leading `+`/dashes intact — [appLaunchChips]'
     *  own builders decide per-scheme whether to keep or strip them). */
    fun matchSelectedPhone(selection: String): String? {
        val trimmed = selection.trim()
        if (trimmed.isEmpty()) return null
        val phoneRegex = PATTERNS[0].third
        val m = phoneRegex.find(trimmed) ?: return null
        return if (m.value == trimmed) m.value else null
    }

    /** One floating chip's key + destination URI — [key] is the LOWER-CASE
     *  letter key [NativeAppSuggestOverlay] floats its icon above (matches
     *  the request's own "p for phone, w for whatsapp, m for sms/messages,
     *  t for telegram, s for signal"), [uri] is the exact
     *  `Intent.ACTION_VIEW`/`tel:` target [HorizKeebService] fires on a tap. */
    data class AppLaunchChip(val key: Char, val uri: String)

    /** Builds the five [AppLaunchChip]s for [phoneText] (a
     *  [matchSelectedPhone] result — this never re-validates the shape
     *  itself, same "detector decides, builder just builds" split [uri]
     *  already has with [detect]). Call's own `tel:` URI is NOT rebuilt
     *  here — it's [uri] applied to a synthetic "phone" [Match], reusing
     *  that existing builder verbatim per the R10-11 spec ("Call's tel:
     *  URI already exists — reuse it") rather than duplicating its
     *  digit-and-plus filter. The other four are new builders, each
     *  stripping punctuation exactly as their scheme needs:
     *  - WhatsApp (`wa.me`) and Telegram (`t.me`) both want BARE digits,
     *    no leading `+` (wa.me expects the country code with no `+`;
     *    t.me's own leading `+` below is a literal the scheme adds, not
     *    part of the number);
     *  - Signal (`signal.me/#p/`) wants BARE digits behind its own literal
     *    `+`, same shape as Telegram;
     *  - SMS (`sms:`) is the one scheme every dialer/messaging app already
     *    parses punctuation out of itself, so this keeps [phoneText] AS
     *    TYPED (dashes, parens, spaces and leading `+` all intact) per the
     *    R10-11 spec's own "SMS ... number as typed". */
    fun appLaunchChips(phoneText: String): List<AppLaunchChip> {
        val digits = phoneText.filter { it.isDigit() }
        return listOf(
            // uri() always returns non-null for a "phone" Match (its own
            // `when` only falls through to null for an UNKNOWN type) — the
            // !! documents that rather than silently duplicating the tel:
            // builder as a dead fallback.
            AppLaunchChip('p', uri(Match("phone", "Call", phoneText))!!),
            AppLaunchChip('w', "https://wa.me/$digits"),
            AppLaunchChip('m', "sms:$phoneText"),
            AppLaunchChip('t', "https://t.me/+$digits"),
            AppLaunchChip('s', "https://signal.me/#p/+$digits"),
        )
    }
}
