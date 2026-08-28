package xyz.mdhv.clackpad

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Per-app privacy rules — CLACKPAD_BUILD_PLAN.md P2.4.
 *
 * Lets the user mark specific apps (by package name) as "never learn from"
 * and/or "force incognito" (no clipboard capture, no AI context, no voice
 * dictation — the exact gating is P2.1's job; this file only stores the rule
 * and answers "does this rule apply to this package?"). Nothing here reads or
 * writes anything except the one `SharedPreferences` key below — it does not
 * touch `EditorInfo`, the clipboard, or any bridge method itself.
 *
 * All storage lives in the app's existing `"clackpad_prefs"` SharedPreferences
 * file, so it's automatically covered by SettingsActivity's existing raw
 * backup/restore (`configJson()`/`importConfigFrom()`) with no extra work.
 */

/** One user-configured privacy rule for a specific app package (and, per
 *  [packageMatchesRule], every sub-package under it). */
data class AppPrivacyRule(
    val packageName: String,
    val neverLearn: Boolean,
    val forceIncognito: Boolean
)

/**
 * Whole-dot-segment package match: true if every segment of [rulePkg] equals
 * the segment at the same position in [pkg] — i.e. [pkg] IS [rulePkg], or is a
 * sub-package of it. This is NOT a substring match.
 *
 * Examples (rulePkg = "com.example"):
 *   packageMatchesRule("com.example", "com.example")        -> true  (exact)
 *   packageMatchesRule("com.example.app", "com.example")    -> true  (sub-pkg)
 *   packageMatchesRule("com.example2.app", "com.example")   -> false (segment "example2" != "example")
 *   packageMatchesRule("notcom.example.evil", "com.example")-> false (segment "notcom" != "com")
 *   packageMatchesRule("com.exam", "com.example")            -> false (rule has more segments than pkg)
 *
 * Deliberately a fresh implementation — NOT reusing HorizKeebService's
 * `CODE_PACKAGES.any { pkg.contains(it) }` matcher, which is a plain substring
 * match built for the unrelated code-aware-mode feature and is unsuitable for
 * privacy-sensitive matching (see docs/ARCHITECTURE_NOTES.md §7.6).
 */
fun packageMatchesRule(pkg: String, rulePkg: String): Boolean {
    if (pkg.isBlank() || rulePkg.isBlank()) return false
    val pkgSegs = pkg.split(".")
    val ruleSegs = rulePkg.split(".")
    if (ruleSegs.size > pkgSegs.size) return false
    return ruleSegs.indices.all { i -> ruleSegs[i] == pkgSegs[i] }
}

object AppPrivacyRules {
    private const val PREFS = "clackpad_prefs"
    private const val KEY_RULES = "app_privacy_rules"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** All stored rules, in no particular order. Never throws — a corrupt/missing
     *  pref value just yields an empty list. */
    fun loadRules(ctx: Context): List<AppPrivacyRule> {
        val raw = prefs(ctx).getString(KEY_RULES, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val pkg = o.optString("pkg", "")
                if (pkg.isBlank()) null
                else AppPrivacyRule(
                    packageName = pkg,
                    neverLearn = o.optBoolean("neverLearn", false),
                    forceIncognito = o.optBoolean("forceIncognito", false)
                )
            }
        }.getOrDefault(emptyList())
    }

    /** Overwrites the entire rule set with [rules]. */
    fun saveRules(ctx: Context, rules: List<AppPrivacyRule>) {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(JSONObject()
                .put("pkg", r.packageName)
                .put("neverLearn", r.neverLearn)
                .put("forceIncognito", r.forceIncognito))
        }
        prefs(ctx).edit().putString(KEY_RULES, arr.toString()).apply()
    }

    /** Adds [rule], replacing any existing rule for the same exact package name. */
    fun addOrUpdateRule(ctx: Context, rule: AppPrivacyRule) {
        val rules = loadRules(ctx).filterNot { it.packageName == rule.packageName } + rule
        saveRules(ctx, rules)
    }

    /** Removes the rule for the exact package name [packageName], if any. */
    fun removeRule(ctx: Context, packageName: String) {
        saveRules(ctx, loadRules(ctx).filterNot { it.packageName == packageName })
    }

    /**
     * True if any stored rule has `neverLearn = true` and matches [pkg] (whole
     * dot-segment match — see [packageMatchesRule]). Meant to be called from
     * HorizKeebService, e.g. `AppPrivacyRules.isNeverLearnApp(this, pkg)`.
     */
    fun isNeverLearnApp(ctx: Context, pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return loadRules(ctx).any { it.neverLearn && packageMatchesRule(pkg, it.packageName) }
    }

    /**
     * True if any stored rule has `forceIncognito = true` and matches [pkg]
     * (whole dot-segment match — see [packageMatchesRule]). Meant to be called
     * from HorizKeebService, e.g. `AppPrivacyRules.isForceIncognitoApp(this, pkg)`.
     */
    fun isForceIncognitoApp(ctx: Context, pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return loadRules(ctx).any { it.forceIncognito && packageMatchesRule(pkg, it.packageName) }
    }

    /**
     * A short, curated, ILLUSTRATIVE-ONLY list of well-known authenticator and
     * password-manager package names. This is NOT comprehensive and NOT kept
     * up to date automatically — it exists purely as a convenience starting
     * point the user can opt into (see SettingsActivity's "Check for known
     * sensitive apps" button), never applied automatically. Extend it freely,
     * but don't treat its absence of an app as a signal that app is safe.
     *
     * Banking apps are deliberately NOT included here: there are far too many,
     * they're heavily regional, and package names/publishers churn — there is
     * no realistic way for a short in-app list like this to stay current, and
     * a stale "looks complete" list would be worse than no list. Users can
     * always add banking (or any other) apps themselves via the app picker.
     */
    val CURATED_PRESET: List<String> = listOf(
        // Authenticator apps
        "com.google.android.apps.authenticator2", // Google Authenticator
        "com.azure.authenticator",                 // Microsoft Authenticator
        "com.authy.authy",                         // Authy
        // Password managers
        "com.lastpass.lpandroid",                  // LastPass
        "com.x8bit.bitwarden",                      // Bitwarden
        "com.onepassword.android",                   // 1Password
        "com.dashlane",                              // Dashlane
    )
}
