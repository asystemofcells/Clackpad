package xyz.mdhv.clackpad

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * Reported: "if you want to act on this <number>, and if someone types yes,
 * the suggestion row should show suggestions that get filtered as a user
 * types — it's the share sheet but made intelligent and searchable." This is
 * the part [SmartActionDetector] deliberately doesn't do itself (that object
 * is "pure... Android/view-free" — see its own class doc): deciding which of
 * [SmartActionDetector.appLaunchChips]' five candidate apps are actually
 * INSTALLED on this device right now, so the list [KeyboardSearchKind.
 * SMART_ACTION_APPS] shows never offers an app that would just fail to
 * launch.
 *
 * Call (`tel:`) and Messages (`sms:`) are always offered unconditionally —
 * every Android device ships a dialer and an SMS handler, the same
 * assumption [HorizKeebService.onSmartChipOpen]'s own bare `runCatching`
 * already makes for the cursor-adjacent chip's primary action. WhatsApp/
 * Telegram/Signal are each checked via [PackageManager.resolveActivity] —
 * which needs the manifest's own `<queries>` block (see
 * `AndroidManifest.xml`) to see past Android 11+'s package-visibility
 * restrictions for those three specific packages; without it, `resolveActivity`
 * would return null indistinguishably whether the app is genuinely absent or
 * merely invisible to this query, undercounting on every modern device.
 */
object SmartActionApps {

    /** One filterable entry: what the results row shows ([label], searched
     *  against as the user types after "yes") and what tapping it opens
     *  ([uri] — already [SmartActionDetector.appLaunchChips]'s own final
     *  `tel:`/`https://wa.me/`/`sms:`/`https://t.me/`/`https://signal.me/`
     *  target, never rebuilt here). */
    data class Entry(val label: String, val uri: String)

    private val LABELS = mapOf(
        'p' to "Call",
        'w' to "WhatsApp",
        'm' to "Messages",
        't' to "Telegram",
        's' to "Signal",
    )

    /** Keys [SmartActionDetector.appLaunchChips] always has a chip for
     *  regardless of what [PackageManager] reports — see this object's own
     *  class doc. */
    private val ALWAYS_AVAILABLE = setOf('p', 'm')

    /** Every app that can actually act on [phoneText] on THIS device right
     *  now, in [SmartActionDetector.appLaunchChips]' own order (Call,
     *  WhatsApp, Messages, Telegram, Signal — filtered). */
    fun availableFor(phoneText: String, pm: PackageManager): List<Entry> =
        SmartActionDetector.appLaunchChips(phoneText).mapNotNull { chip ->
            val label = LABELS[chip.key] ?: return@mapNotNull null
            if (chip.key !in ALWAYS_AVAILABLE && !resolvable(chip.uri, pm)) return@mapNotNull null
            Entry(label, chip.uri)
        }

    /** Live-filters [all] by [query] — case-insensitive substring match
     *  against each entry's own [Entry.label], same "type to narrow" rule
     *  every other [KeyboardSearchKind] search already uses (keyword-only,
     *  no fuzzy scoring — there are at most 5 entries to begin with). An
     *  empty [query] (fresh into the mode, nothing typed past "yes" yet)
     *  returns every available entry, unfiltered — "a searchable share
     *  sheet" still shows the full sheet before you've typed anything into
     *  it. */
    fun filter(all: List<Entry>, query: String): List<Entry> {
        if (query.isBlank()) return all
        val q = query.trim().lowercase()
        return all.filter { it.label.lowercase().contains(q) }
    }

    private fun resolvable(uri: String, pm: PackageManager): Boolean = runCatching {
        Intent(Intent.ACTION_VIEW, Uri.parse(uri)).resolveActivity(pm) != null
    }.getOrDefault(false)
}
