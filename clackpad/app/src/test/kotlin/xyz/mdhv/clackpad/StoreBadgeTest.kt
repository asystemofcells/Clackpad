package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The store-badge rules (StoreBadges), as plain JVM: what a card may claim about Google Play, and
 * the guarantee that a rating is only ever formatted from a recorded one, never invented.
 */
class StoreBadgeTest {

    private fun app(play: SuitePlay?, ageRating: SuiteAgeRating? = null, url: String = "https://asystemofcells.com/x") =
        SuiteApp("x", "X", "daily", 0xFF112233.toInt(), "blurb", "beta", url, false, false, play, ageRating)

    private val rating = SuiteAgeRating(12, "2026-10-01")

    @Test fun `no play record means no badge at all`() {
        assertNull(StoreBadges.resolve(app(null)))
        assertNull(StoreBadges.resolve(app(null, rating)))
    }

    @Test fun `none is greyed and inert`() {
        val b = StoreBadges.resolve(app(SuitePlay(PlayState.NONE, null)))!!
        assertEquals(StoreState.NOT_YET, b.state)
        assertEquals("Not yet", b.label)
        assertNull(b.linkUrl)
        assertNull(b.ratingText)
    }

    @Test fun `beta links to the recorded page, else the app page on the site`() {
        val site = "https://asystemofcells.com/x"
        val fallback = StoreBadges.resolve(app(SuitePlay(PlayState.BETA, null), url = site))!!
        assertEquals(StoreState.BETA, fallback.state)
        assertEquals("Beta", fallback.label)
        assertEquals(site, fallback.linkUrl)
        val own = StoreBadges.resolve(app(SuitePlay(PlayState.BETA, "https://play.google.com/apps/testing/x"), url = site))!!
        assertEquals("https://play.google.com/apps/testing/x", own.linkUrl)
    }

    @Test fun `on Google Play needs a recorded listing url`() {
        val live = StoreBadges.resolve(app(SuitePlay(PlayState.LIVE, "https://play.google.com/store/apps/details?id=x")))!!
        assertEquals(StoreState.ON_PLAY, live.state)
        assertEquals("On Google Play", live.label)
        assertEquals("https://play.google.com/store/apps/details?id=x", live.linkUrl)
        // A LIVE record with no listing is not a claim the app can make.
        assertEquals(StoreState.NOT_YET, StoreBadges.resolve(app(SuitePlay(PlayState.LIVE, null)))!!.state)
        assertEquals(StoreState.NOT_YET, StoreBadges.resolve(app(SuitePlay(PlayState.LIVE, "  ")))!!.state)
    }

    @Test fun `no age rating is shown when the data has none`() {
        val b = StoreBadges.resolve(app(SuitePlay(PlayState.LIVE, "https://play.google.com/store/apps/details?id=x"), null))!!
        assertNull(b.ageRating)
        assertFalse("nothing about ages in the description", b.description.contains("Rated for"))
    }

    @Test fun `a recorded age rating is carried through as recorded`() {
        val live = SuitePlay(PlayState.LIVE, "https://play.google.com/store/apps/details?id=x")
        val b = StoreBadges.resolve(app(live, rating))!!
        assertEquals(12, b.ageRating)
        assertTrue(b.description, b.description.contains("Rated for ages 12 and over"))
        assertEquals(7, StoreBadges.resolve(app(SuitePlay(PlayState.BETA, null), SuiteAgeRating(7, "2026-10-01")))!!.ageRating)
    }

    @Test fun `an age rating never shows on a card with no Play row or a not-yet listing`() {
        assertNull(StoreBadges.resolve(app(null, rating)))
        assertNull(StoreBadges.resolve(app(SuitePlay(PlayState.LIVE, null), rating))!!.ageRating)
        assertNull(StoreBadges.resolve(app(SuitePlay(PlayState.NONE, null), rating))!!.ageRating)
    }

    @Test fun `an age that is not a Play tier or an undated one is dropped, not rounded`() {
        assertNull(StoreBadges.resolve(app(SuitePlay(PlayState.BETA, null), SuiteAgeRating(13, "2026-10-01")))!!.ageRating)
        assertNull(StoreBadges.resolve(app(SuitePlay(PlayState.BETA, null), SuiteAgeRating(12, "")))!!.ageRating)
        for (age in SuiteAgeRating.AGES) assertEquals(age, StoreBadges.resolve(app(SuitePlay(PlayState.BETA, null), SuiteAgeRating(age, "2026-10-01")))!!.ageRating)
    }
}
