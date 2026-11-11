package xyz.mdhv.clackpad

import android.content.SharedPreferences
import org.json.JSONObject

/**
 * "My corrections": the typo -> fix rules the USER controls, kept in `clackpad_prefs` under [KEY] as one JSON object
 * (`{"teh":"the","definately":"definitely"}`). The rules are consulted by [Autocorrect.fixFor] BEFORE the built-in typo
 * maps and the noisy channel, so an edited fix beats Clackpad's own, and a pair the user adds fires like a built-in one.
 * They never beat the Never Correct list ([Autocorrect.isProtected]) or the engine's gates (password / incognito /
 * no-suggestion fields, words glued to URLs, handles or numbers): those run first, in the engine and in `fixFor`.
 *
 * Pure (no Android types beyond the prefs interface, no clock): validation, parsing and the small edit operations are
 * unit-tested on a plain JVM. A rule is typed lower-case; [Autocorrect] and the engine apply it to the Capitalised and
 * ALL CAPS forms of the typo and keep that shape on the fix, the way the built-in maps do.
 *
 * Validated like every other pref ([PrefSanitizer] calls [sanitize] once per process start, so a restored backup or a
 * hand-edited import cannot leave garbage in the engine): letters, apostrophes and hyphens only, 1-[MAX_LEN] characters,
 * at least one letter, typo != fix, at most [MAX_ENTRIES] rules. Words are never logged.
 */
object UserCorrections {
    const val KEY = "user_corrections"
    const val MAX_ENTRIES = 500
    const val MAX_LEN = 32

    /** [raw] typed by the user (or read from a file) as a rule side: trimmed, lower-cased, curly apostrophe straightened; null if it is not a valid word. */
    fun clean(raw: String?): String? {
        val w = raw?.trim()?.lowercase()?.replace('’', '\'') ?: return null
        if (w.isEmpty() || w.length > MAX_LEN) return null
        var letters = 0
        for (c in w) {
            if (c.isLetter()) letters++
            else if (c != '\'' && c != '-') return null
        }
        return if (letters > 0) w else null
    }

    /** The cleaned pair, or null when either side is invalid or both are the same word. */
    fun pair(typo: String?, fix: String?): Pair<String, String>? {
        val t = clean(typo) ?: return null
        val f = clean(fix) ?: return null
        return if (t == f) null else t to f
    }

    /** Parses a stored value into valid rules, in stored order; anything malformed (or past the cap) is dropped. Never throws. */
    fun parse(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext() && out.size < MAX_ENTRIES) {
            val k = keys.next()
            val v = obj.opt(k) as? String ?: continue
            val p = pair(k, v) ?: continue
            out[p.first] = p.second
        }
        return out
    }

    fun toJson(rules: Map<String, String>): String {
        val o = JSONObject()
        for ((t, f) in rules) o.put(t, f)
        return o.toString()
    }

    /** The canonical stored form of [raw]: valid rules only. `{}` for nothing usable. */
    fun sanitize(raw: String?): String = toJson(parse(raw))

    fun isCanonical(raw: String?): Boolean = raw != null && sanitize(raw) == raw

    fun load(p: SharedPreferences): Map<String, String> = parse(runCatching { p.getString(KEY, "") }.getOrNull())

    fun save(p: SharedPreferences, rules: Map<String, String>) {
        if (rules.isEmpty()) p.edit().remove(KEY).apply() else p.edit().putString(KEY, toJson(rules)).apply()
    }

    /** Why a rule was not stored; the screen maps each to a message. */
    enum class Problem { BAD_TYPO, BAD_FIX, SAME, FULL }

    sealed class Result {
        class Ok(val typo: String, val fix: String) : Result()
        class Rejected(val problem: Problem) : Result()
    }

    /** Validates a typed pair against the current [rules] (a changed fix for a typo already held does not count against the cap). */
    fun check(rules: Map<String, String>, typo: String?, fix: String?): Result {
        val t = clean(typo) ?: return Result.Rejected(Problem.BAD_TYPO)
        val f = clean(fix) ?: return Result.Rejected(Problem.BAD_FIX)
        if (t == f) return Result.Rejected(Problem.SAME)
        if (t !in rules && rules.size >= MAX_ENTRIES) return Result.Rejected(Problem.FULL)
        return Result.Ok(t, f)
    }

    /** Adds or replaces the rule for [typo]; the updated map, or the reason it was refused. */
    fun with(rules: Map<String, String>, typo: String?, fix: String?): Pair<Map<String, String>?, Problem?> =
        when (val r = check(rules, typo, fix)) {
            is Result.Ok -> LinkedHashMap(rules).also { it[r.typo] = r.fix } to null
            is Result.Rejected -> null to r.problem
        }

    fun without(rules: Map<String, String>, typo: String): Map<String, String> =
        LinkedHashMap(rules).also { it.remove(typo.trim().lowercase()) }

    // ── the Never Correct list (`no_correct`, a CSV), the other half of Delete ──

    /** The `no_correct` words, as Settings reads them. */
    fun neverWords(p: SharedPreferences): List<String> =
        (p.getString("no_correct", "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** Puts [word] on the Never Correct list. True only if it was not there already (so an Undo knows whether to take it off again). */
    fun addNever(p: SharedPreferences, word: String): Boolean {
        val w = word.trim().lowercase()
        if (!w.matches(NEVER_WORD)) return false
        val have = neverWords(p)
        if (w in have) return false
        p.edit().putString("no_correct", (have + w).joinToString(",")).apply()
        return true
    }

    /** Takes [word] off the Never Correct list, and drops its usage counter like Settings' own remove button does. */
    fun removeNever(p: SharedPreferences, word: String) {
        val w = word.trim().lowercase()
        val have = neverWords(p)
        if (w !in have) return
        p.edit().putString("no_correct", have.filterNot { it == w }.joinToString(",")).apply()
        val stats = NeverCorrectStats.load(p)
        NeverCorrectStats.remove(stats, w)
        NeverCorrectStats.save(p, stats)
    }

    /** What `no_correct` and the engine's own add path accept. */
    private val NEVER_WORD = Regex("[a-z']{1,32}")
}
