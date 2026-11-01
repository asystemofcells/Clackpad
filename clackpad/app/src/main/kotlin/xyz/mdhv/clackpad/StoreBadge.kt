package xyz.mdhv.clackpad

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * What a suite card says about Google Play, decided from the bundled data and nothing else.
 *
 * Pure and Android-free so the rules are unit-testable. The honest limits, in code:
 *  - The app has no network, so it cannot look an age rating up. One exists only if somebody wrote
 *    it (the age Play shows, with an as-of date) into assets/suite.json, and it is shown, as an age
 *    icon ("12+"), only on a card with a Google Play row. It is never computed, estimated or defaulted.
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
    /** The age on the rating icon, e.g. 12 for "12+"; null unless the data holds an age rating for this card. */
    val ageRating: Int?,
    /** TalkBack text for the whole badge, age rating included when shown. */
    val description: String,
)

object StoreBadges {

    /** Null when the card should show no store row at all (state unknown or not a Play product). */
    fun resolve(app: SuiteApp): StoreBadge? {
        val play = app.play ?: return null
        return when {
            play.state == PlayState.LIVE && !play.url.isNullOrBlank() -> {
                StoreBadge(
                    StoreState.ON_PLAY, "On Google Play", play.url, age(app),
                    "Google Play: on Google Play" + ageSpeech(app),
                )
            }
            play.state == PlayState.BETA ->
                // The site's join-the-beta call to action carries no URL, so unless the data
                // records one the badge falls back to the app's own page on the site.
                StoreBadge(StoreState.BETA, "Beta", play.url?.takeIf { it.isNotBlank() } ?: app.url, age(app),
                    "Google Play: beta" + ageSpeech(app))
            else ->
                StoreBadge(StoreState.NOT_YET, "Not yet", null, null, "Google Play: not available yet")
        }
    }

    private fun age(app: SuiteApp): Int? = app.ageRating?.takeIf { it.age in SuiteAgeRating.AGES && it.asOf.isNotBlank() }?.age

    private fun ageSpeech(app: SuiteApp): String = age(app)?.let { ". Rated for ages $it and over" }.orEmpty()
}
