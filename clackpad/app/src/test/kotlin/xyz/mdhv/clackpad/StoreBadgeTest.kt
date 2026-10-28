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

    private fun app(play: SuitePlay?, rating: SuiteRating? = null, url: String = "https://asystemofcells.com/x") =
        SuiteApp("x", "X", "daily", 0xFF112233.toInt(), "blurb", "beta", url, false, false, play, rating)

    private val rating = SuiteRating(4.6, 1200, "2026-10-01")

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

    @Test fun `no rating is shown when the data has none`() {
        val b = StoreBadges.resolve(app(SuitePlay(PlayState.LIVE, "https://play.google.com/store/apps/details?id=x"), null))!!
        assertNull(b.ratingText)
        assertFalse("no star glyph anywhere in the description", b.description.contains("Rating"))
    }

    @Test fun `a recorded rating is formatted, not computed`() {
        val live = SuitePlay(PlayState.LIVE, "https://play.google.com/store/apps/details?id=x")
        val b = StoreBadges.resolve(app(live, rating))!!
        assertEquals("★ 4.6 · 1.2k", b.ratingText)
        assertTrue(b.description, b.description.contains("Rating 4.6 out of 5, 1200 ratings, as of 2026-10-01"))
        assertEquals("★ 4.6", StoreBadges.ratingText(SuiteRating(4.6, null, "2026-10-01")))
    }

    @Test fun `a rating never shows on a card that is not on Play`() {
        for (state in listOf(PlayState.NONE, PlayState.BETA)) {
            assertNull(StoreBadges.resolve(app(SuitePlay(state, null), rating))!!.ratingText)
        }
        assertNull(StoreBadges.resolve(app(SuitePlay(PlayState.LIVE, null), rating))!!.ratingText)
    }

    @Test fun `out of range or undated ratings are dropped, not clamped`() {
        assertNull(StoreBadges.ratingText(null))
        assertNull(StoreBadges.ratingText(SuiteRating(5.5, 10, "2026-10-01")))
        assertNull(StoreBadges.ratingText(SuiteRating(-0.1, 10, "2026-10-01")))
        assertNull(StoreBadges.ratingText(SuiteRating(Double.NaN, 10, "2026-10-01")))
        assertNull(StoreBadges.ratingText(SuiteRating(4.0, 10, "")))
        assertNotNull(StoreBadges.ratingText(SuiteRating(5.0, 0, "2026-10-01")))
        assertNotNull(StoreBadges.ratingText(SuiteRating(0.0, 0, "2026-10-01")))
    }

    @Test fun `values round half up to one decimal`() {
        assertEquals("4.6", StoreBadges.formatValue(4.55))
        assertEquals("4.0", StoreBadges.formatValue(4.0))
        assertEquals("4.4", StoreBadges.formatValue(4.449))
        assertEquals("5.0", StoreBadges.formatValue(4.96))
    }

    @Test fun `counts abbreviate and truncate, never round up`() {
        assertEquals("0", StoreBadges.formatCount(0))
        assertEquals("950", StoreBadges.formatCount(950))
        assertEquals("1k", StoreBadges.formatCount(1000))
        assertEquals("1.2k", StoreBadges.formatCount(1234))
        assertEquals("9.9k", StoreBadges.formatCount(9999))
        assertEquals("10k", StoreBadges.formatCount(10_000))
        assertEquals("12k", StoreBadges.formatCount(12_400))
        assertEquals("999k", StoreBadges.formatCount(999_999))
        assertEquals("1M", StoreBadges.formatCount(1_000_000))
        assertEquals("1.5M", StoreBadges.formatCount(1_550_000))
    }
}
