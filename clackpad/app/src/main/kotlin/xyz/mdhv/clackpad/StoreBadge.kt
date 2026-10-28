package xyz.mdhv.clackpad

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * What a suite card says about Google Play, decided from the bundled data and nothing else.
 *
 * Pure and Android-free so the rules are unit-testable. The honest limits, in code:
 *  - The app has no network, so there is no live rating. A rating exists only if somebody wrote
 *    one (with a count and an as-of date) into assets/suite.json, and it is shown only on a card
 *    whose Google Play listing is recorded. It is formatted, never computed, estimated or defaulted.
 *  - "On Google Play" needs a recorded listing URL. A LIVE state without one is shown as "not
 *    yet" rather than claimed.
 *  - The glyph is a neutral play triangle labelled "Google Play", not the official badge artwork
 *    (whose terms require it unmodified, with set clear space). See docs/BRANDING.md.
 */
enum class StoreState { ON_PLAY, BETA, NOT_YET }

data class StoreBadge(
    val state: StoreState,
    /** The short state text, e.g. "On Google Play", "Beta", "Not yet". */
    val label: String,
    /** Where tapping the badge goes; null for NOT_YET (greyed, inert). */
    val linkUrl: String?,
    /** "★ 4.6 · 1.2k"; null unless the data holds a rating for a card that is on Play. */
    val ratingText: String?,
    /** TalkBack text for the whole badge, rating included when shown. */
    val description: String,
)

object StoreBadges {

    /** Null when the card should show no store row at all (state unknown or not a Play product). */
    fun resolve(app: SuiteApp): StoreBadge? {
        val play = app.play ?: return null
        return when {
            play.state == PlayState.LIVE && !play.url.isNullOrBlank() -> {
                val rating = ratingText(app.rating)
                StoreBadge(
                    StoreState.ON_PLAY, "On Google Play", play.url, rating,
                    "Google Play: on Google Play" + ratingSpeech(app.rating),
                )
            }
            play.state == PlayState.BETA ->
                // The site's join-the-beta call to action carries no URL, so unless the data
                // records one the badge falls back to the app's own page on the site.
                StoreBadge(StoreState.BETA, "Beta", play.url?.takeIf { it.isNotBlank() } ?: app.url, null,
                    "Google Play: beta")
            else ->
                StoreBadge(StoreState.NOT_YET, "Not yet", null, null, "Google Play: not available yet")
        }
    }

    /** "★ 4.6 · 1.2k", or "★ 4.6" without a count; null for a null or out-of-range rating. */
    fun ratingText(r: SuiteRating?): String? {
        if (r == null || !valid(r)) return null
        val v = formatValue(r.value)
        return if (r.count != null && r.count >= 0) "★ $v · ${formatCount(r.count)}" else "★ $v"
    }

    private fun ratingSpeech(r: SuiteRating?): String {
        if (r == null || !valid(r)) return ""
        val count = if (r.count != null && r.count >= 0) ", ${r.count} ratings" else ""
        return ". Rating ${formatValue(r.value)} out of 5$count, as of ${r.asOf}"
    }

    private fun valid(r: SuiteRating) = r.value in 0.0..5.0 && !r.value.isNaN() && r.asOf.isNotBlank()

    /** One decimal, half-up on the decimal text (so 4.55 reads 4.6, not 4.5 from float noise). */
    fun formatValue(v: Double): String =
        BigDecimal(v.toString()).setScale(1, RoundingMode.HALF_UP).toPlainString()

    /** 950 -> "950", 1200 -> "1.2k", 12400 -> "12k", 1_500_000 -> "1.5M" (truncated, never rounded up). */
    fun formatCount(n: Int): String = when {
        n < 1_000 -> n.toString()
        n < 10_000 -> tenths(n / 100) + "k"
        n < 1_000_000 -> (n / 1_000).toString() + "k"
        else -> tenths(n / 100_000) + "M"
    }

    /** [t] tenths of a unit as "1.2", or "1" when the tenth is zero. */
    private fun tenths(t: Int): String = if (t % 10 == 0) (t / 10).toString() else "${t / 10}.${t % 10}"
}
