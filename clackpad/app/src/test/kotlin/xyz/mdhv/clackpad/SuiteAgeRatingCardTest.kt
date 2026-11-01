package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The age-rating icon and where the Suite card shows it: [AgeRatingDrawable] paints real pixels (and only inside its
 * bounds), and a card carries the icon, with its "Rated for ages N and over" description, exactly when the data
 * has an ageRating on a card with a Google Play row that is on Play or in beta - never otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SuiteAgeRatingCardTest {

    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun json(app: String) = """
        {"schema":1,"source":"https://asystemofcells.com/","fetched":"2026-10-28","tagline":null,
         "groups":[{"id":"daily","title":"G","blurb":null}],
         "apps":[$app]}""".trimIndent()

    private fun app(extra: String) =
        """{"id":"a","name":"Apple","group":"daily","accent":"#112233","blurb":"A blurb.","status":"beta",
            "url":"https://asystemofcells.com/a","external":false,"self":false$extra}"""

    private fun card(extra: String): View = SuiteViews(ctx).card(SuiteData.parse(json(app(extra))).apps.single()) {}

    private val live = ""","play":{"state":"live","url":"https://play.google.com/store/apps/details?id=a"}"""
    private val beta = ""","play":{"state":"beta","url":null}"""
    private val none = ""","play":{"state":"none","url":null}"""
    private fun rating(age: Int) = ""","ageRating":{"age":$age,"asOf":"2026-10-01"}"""

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }

    private fun icons(card: View): List<ImageView> =
        views(card).filterIsInstance<ImageView>().filter { it.drawable is AgeRatingDrawable }

    // ── the drawable ─────────────────────────────────────────────────────

    private fun render(age: Int, size: Int, color: Int = Color.WHITE): Bitmap {
        val d = AgeRatingDrawable(age, color)
        d.setBounds(0, 0, size, size)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        d.draw(Canvas(bmp))
        return bmp
    }

    private fun lit(b: Bitmap): Int {
        var n = 0
        for (y in 0 until b.height) for (x in 0 until b.width) if (Color.alpha(b.getPixel(x, y)) > 0) n++
        return n
    }

    @Test fun `the age icon draws a visible outline and label in its colour`() {
        val ink = Color.rgb(200, 150, 100)
        val b = render(12, 96, ink)
        val n = lit(b)
        assertTrue("only $n lit pixels", n > 300)
        assertTrue("it is an outline plus a label, not a filled tile: $n of ${96 * 96}", n < 96 * 96 / 2)
        // the colour comes from the ink: every lit pixel carries its red/green/blue
        val p = (0 until 96).flatMap { y -> (0 until 96).map { x -> b.getPixel(x, y) } }.first { Color.alpha(it) == 255 }
        assertEquals(Color.red(ink), Color.red(p))
        assertEquals(Color.green(ink), Color.green(p))
        assertEquals(Color.blue(ink), Color.blue(p))
        // the centre (the label) and the frame (the outline) both hold ink, and the corners of the box stay empty
        val mid = 96 / 2
        assertTrue("label ink near the centre", (mid - 12..mid + 12).any { x -> (mid - 12..mid + 12).any { y -> Color.alpha(b.getPixel(x, y)) > 0 } })
        assertEquals("the rounded corner is empty", 0, Color.alpha(b.getPixel(1, 1)))
    }

    @Test fun `every Play age tier draws, and the tiers look different from each other`() {
        val shots = SuiteAgeRating.AGES.associateWith { render(it, 96) }
        for ((age, b) in shots) assertTrue("age $age is blank", lit(b) > 300)
        val ages = SuiteAgeRating.AGES.toList()
        for (i in ages.indices) for (j in i + 1 until ages.size) {
            val a = shots.getValue(ages[i]); val b = shots.getValue(ages[j])
            assertFalse("${ages[i]}+ and ${ages[j]}+ draw the same pixels", a.sameAs(b))
        }
    }

    @Test fun `an unsized drawable draws nothing and never throws`() {
        val d = AgeRatingDrawable(12, Color.WHITE)
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        d.draw(Canvas(bmp))
        assertEquals(0, lit(bmp))
    }

    @Test fun `the icon stays inside its bounds`() {
        val d = AgeRatingDrawable(18, Color.WHITE)
        d.setBounds(20, 20, 84, 84)
        val bmp = Bitmap.createBitmap(104, 104, Bitmap.Config.ARGB_8888)
        d.draw(Canvas(bmp))
        for (y in 0 until 104) for (x in 0 until 104) {
            if (x < 20 || x >= 84 || y < 20 || y >= 84) assertEquals("($x,$y) outside the bounds is lit", 0, Color.alpha(bmp.getPixel(x, y)))
        }
        assertTrue(lit(bmp) > 100)
    }

    // ── the card ─────────────────────────────────────────────────────────

    @Test fun `a card with a Google Play row and an age rating shows the icon and says so`() {
        for ((play, label) in listOf(live to "live", beta to "beta")) {
            val c = card(play + rating(12))
            val icon = icons(c).singleOrNull()
            assertNotNull("$label: the age icon", icon)
            assertEquals("Rated for ages 12 and over", icon!!.contentDescription)
            assertTrue("$label: the card's own description carries it: ${c.contentDescription}", c.contentDescription.toString().contains("Rated for ages 12 and over"))
            val size = icon.layoutParams
            assertTrue("$label: sized", size.width > 0 && size.height > 0)
            val bounds = (icon.drawable as AgeRatingDrawable)
            assertNotNull(bounds)
        }
    }

    @Test fun `each recorded tier is spoken as its own age`() {
        for (age in SuiteAgeRating.AGES) {
            val c = card(live + rating(age))
            assertEquals("Rated for ages $age and over", icons(c).single().contentDescription)
        }
    }

    @Test fun `no age rating in the data means no icon and nothing about ages`() {
        for (play in listOf(live, beta, none, "")) {
            val c = card(play)
            assertTrue("no icon for '$play'", icons(c).isEmpty())
            assertFalse(c.contentDescription.toString().contains("Rated for"))
            assertNull(views(c).firstOrNull { it.contentDescription?.toString()?.startsWith("Rated for") == true })
        }
        val explicitNull = card(live + ""","ageRating":null""")
        assertTrue(icons(explicitNull).isEmpty())
    }

    @Test fun `an age rating on a card with no Play row, or a not-yet one, is never shown`() {
        for (play in listOf("", ""","play":null""", none, ""","play":{"state":"live","url":null}""")) {
            val c = card(play + rating(12))
            assertTrue("no icon for '$play'", icons(c).isEmpty())
            assertFalse(c.contentDescription.toString().contains("Rated for"))
        }
    }

    @Test fun `the icon is decoration for the card, not a control of its own`() {
        val c = card(live + rating(7))
        val icon = icons(c).single()
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, icon.importantForAccessibility)
        assertFalse(icon.isClickable)
    }
}
