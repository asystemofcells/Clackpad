package xyz.mdhv.clackpad

import org.json.JSONArray
import org.json.JSONObject

/**
 * RecoveryHelpers — the native Kotlin port of keyboard.html's P8.1 pure UI
 * helpers for the typed-content recovery tab.
 *
 * Source of truth: the `P8.1 recovery UI helpers` block in
 * `app/src/main/assets/keyboard.html` — `parseRecoveryPayload` /
 * `recoveryCardState` / `recoveryEmptyText` / `recoveryEnabled`, the exact
 * span `scripts/extract_logic.mjs` carves out as Region G into
 * `tests/generated/logic.generated.cjs`. Behaviour here is a case-for-case
 * port of that block, verified against `tests/recovery-ui.test.js` in
 * RecoveryHelpersTest.
 *
 * What this file is deliberately NOT: the buffer itself (capture eligibility —
 * never pasted/autofilled/pre-existing text, nothing from password/incognito
 * fields — plus coalescing, bounding and eviction) lives in
 * `HorizKeebService.kt` by design, because that gate has to be enforced in
 * Kotlin at the point of capture, not here (see
 * `docs/ARCHITECTURE_NOTES.md` §11.7 and `tests/recovery-source.test.js`,
 * which guards THAT half by scanning `HorizKeebService.kt` directly). Every
 * function below is DOM-free, buffer-free and privacy-decision-free — it only
 * decides what an already-fetched, already-gated payload renders as. The one
 * privacy property that genuinely lives here is masking: while [RecoveryCardState.masked]
 * is true, neither `body` nor `label` may contain any character of the
 * item's text — see [recoveryCardState].
 *
 * No Android types, no I/O, no clock, no globals: every input is passed in,
 * so this runs unchanged on a plain JVM under JUnit — except for JSON
 * parsing, which uses `org.json` (available on both the JVM test classpath
 * and Android) in place of JS's `JSON.parse`.
 */
object RecoveryHelpers {

    /** The ten-bullet mask body, matching the JS literal exactly (character
     *  count is not itself load-bearing, but changing it changes what ships). */
    private const val MASK = "••••••••••"

    /**
     * One recovered-text entry, as `recoveryHistory()`'s JSON payload shapes
     * it (see `HorizKeebService.recoveryHistoryJson()`): `id`, `text`, the
     * capture timestamp `at`, and the trigger `kind` ("delete" or "leave").
     * Only `id` and `text` are read by the helpers below; `at`/`kind` are
     * carried through for whatever eventually renders the tab.
     */
    data class RecoveryItem(
        val id: String,
        val text: String,
        val at: Long = 0L,
        val kind: String = "",
    )

    /**
     * Everything a recovery card renders, decided in one place — the Kotlin
     * mirror of the JS helper's returned object literal.
     */
    data class RecoveryCardState(
        val masked: Boolean,
        val body: String,
        val foot: String,
        val label: String,
    )

    /**
     * Defensively turn `recoveryHistory()`'s payload into a clean list. A
     * malformed or hostile payload degrades to empty, never throws — same
     * contract as the JS (and as `AppPrivacyRules.loadRules`'s clip-history
     * parse). Port of `parseRecoveryPayload(raw)`.
     *
     * The JS is `JSON.parse(raw||'[]')` followed by an `Array.isArray` check;
     * here, feeding a non-array top-level JSON value (an object, a bare
     * string, `null`, …) to `org.json.JSONArray`'s String constructor throws
     * rather than returning something to type-check, so the single catch
     * below covers both "invalid JSON" and "valid JSON that isn't an array" —
     * the same end result as the JS's two-step check.
     */
    @JvmStatic
    fun parseRecoveryPayload(raw: String?): List<RecoveryItem> {
        val text = if (raw.isNullOrEmpty()) "[]" else raw
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        val out = ArrayList<RecoveryItem>(arr.length())
        for (i in 0 until arr.length()) {
            // Only a genuine object entry can carry the required fields — this
            // also rejects a JSON `null` element (org.json represents it as
            // the JSONObject.NULL sentinel, not a JSONObject) exactly as the
            // JS's `it&&typeof it==='object'` does.
            val obj = arr.opt(i) as? JSONObject ?: continue
            // typeof it.text==='string' && it.text.length — a numeric/boolean/
            // missing/null `text` fails the `as? String` cast below, and an
            // empty string fails isNullOrEmpty() the same way an empty JS
            // string fails `.length`.
            val itemText = obj.opt("text") as? String
            val id = obj.opt("id") as? String
            if (itemText.isNullOrEmpty()) continue
            if (id.isNullOrEmpty()) continue
            out.add(
                RecoveryItem(
                    id = id,
                    text = itemText,
                    at = obj.optLong("at", 0L),
                    kind = obj.optString("kind", ""),
                )
            )
        }
        return out
    }

    /**
     * Everything a recovery card renders, decided in one place. Port of
     * `recoveryCardState(item, revealedIds)`.
     *
     * THE INVARIANT THIS EXISTS TO PROTECT: while `masked` is true, neither
     * `body` nor `label` may contain any character of `item.text`. `label` is
     * the screen-reader string — a masked card that reads its contents aloud
     * would defeat masking for exactly the user who most depends on it. There
     * is deliberately no "sensitive" input consulted anywhere below: every
     * entry is masked until revealed, because every entry is text the user
     * typed and did not choose to save.
     *
     * The JS guards `revealedIds` with `revealedIds && revealedIds.has &&
     * revealedIds.has(item.id)` because it is untyped and may be handed
     * anything (including a plain object with no `.has`). [revealedIds] is
     * statically typed here, so `null` — the one case with a real Kotlin
     * caller — reproduces that guard exactly (nothing revealed); the JS
     * tests' other defensive inputs (a bare `{}` with no `.has` method) have
     * no equivalent to reproduce because Kotlin's type system already rules
     * them out.
     */
    @JvmStatic
    fun recoveryCardState(item: RecoveryItem, revealedIds: Set<String>?): RecoveryCardState {
        val masked = revealedIds?.contains(item.id) != true
        return RecoveryCardState(
            masked = masked,
            body = if (masked) MASK else item.text,
            foot = if (masked) "tap to reveal · swipe up restores" else "up restores · down deletes",
            label = if (masked) "hidden recovered text, tap to reveal"
            else "restore text: " + item.text.take(60),
        )
    }

    /**
     * Wording for the "on, but nothing captured yet" state. Port of
     * `recoveryEmptyText(win)`. `.take(60)` above and the ternary here both
     * operate on UTF-16 code units on both sides of the port (JS strings and
     * JVM `String` are both UTF-16), so this is exact even for astral-plane
     * text that happens to split a surrogate pair.
     */
    @JvmStatic
    fun recoveryEmptyText(win: String?): String =
        "Nothing to recover. Text you type here and then delete shows up for " +
            (if (win == "5m") "5 minutes" else "60 seconds") + "."

    /**
     * Is the feature switched on? `"off"`, missing, or any unrecognized value
     * reads as OFF — deliberately mirroring Kotlin's `refreshRecoveryTtl()`,
     * which fails to disabled rather than to a default retention (see
     * `tests/recovery-source.test.js`'s "inverting the clip convention" test
     * on that function). Port of `recoveryEnabled(win)`.
     */
    @JvmStatic
    fun recoveryEnabled(win: String?): Boolean = win == "60s" || win == "5m"
}
