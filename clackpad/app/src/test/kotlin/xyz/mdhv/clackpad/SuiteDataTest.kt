package xyz.mdhv.clackpad

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The bundled house list (assets/suite.json): parse, grouping and order exactly as
 * asystemofcells.com has them, and that the hand-maintained Play/age-rating fields never carry
 * anything that was not recorded. Robolectric only for org.json and the asset manager.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SuiteDataTest {

    private val suite: Suite by lazy { SuiteData.load(RuntimeEnvironment.getApplication()) }

    @Test fun `groups are the four cell types in the site's order`() {
        assertEquals(
            listOf("Daily cells", "Ambient cells", "Maker cells", "Connective tissue"),
            suite.groups.map { it.title },
        )
        assertEquals(listOf("daily", "ambient", "maker", "connective"), suite.groups.map { it.id })
        assertTrue("every cell type carries the site's one-line description", suite.groups.all { !it.blurb.isNullOrBlank() })
    }

    @Test fun `apps are grouped and ordered as the site's roster`() {
        assertEquals(listOf("Clackpad", "Nooz", "Odyssey", "Crocodyl"), suite.appsIn("daily").map { it.name })
        assertEquals(listOf("Animalcules", "Globe", "Timely"), suite.appsIn("ambient").map { it.name })
        assertEquals(listOf("Fonebrew", "Haptics Workbench", "Figma Suite", "Ebbflow", "Tools"), suite.appsIn("maker").map { it.name })
        assertEquals(listOf("Hyle", "Hyle Deco", "Asom"), suite.appsIn("connective").map { it.name })
        assertEquals(15, suite.apps.size)
        assertEquals("no app outside a group", 15, suite.groups.sumOf { suite.appsIn(it.id).size })
    }

    @Test fun `accents are the site's, and Clackpad's card is amber`() {
        val byName = suite.apps.associateBy { it.name }
        assertEquals(Color.parseColor("#E8A33D"), byName.getValue("Clackpad").accent)
        assertEquals(Color.parseColor("#3A4A5A"), byName.getValue("Nooz").accent)
        assertEquals(Color.parseColor("#E6398C"), byName.getValue("Animalcules").accent)
        assertEquals(Color.parseColor("#8E7BFF"), byName.getValue("Tools").accent)
        assertEquals(Color.parseColor("#7C5CFC"), byName.getValue("Asom").accent)
    }

    @Test fun `exactly one card is this app`() {
        val selves = suite.apps.filter { it.self }
        assertEquals(listOf("clackpad"), selves.map { it.id })
        assertEquals(BrandingUrls.CLACKPAD, selves.single().url)
    }

    @Test fun `statuses are the site's own words and links are https`() {
        assertTrue(suite.apps.all { it.status == null || it.status in setOf("beta", "soon", "live") })
        val byName = suite.apps.associateBy { it.name }
        assertEquals("beta", byName.getValue("Clackpad").status)
        assertEquals("soon", byName.getValue("Odyssey").status)
        assertEquals("live", byName.getValue("Hyle").status)
        assertNull("the site states no status for Tools", byName.getValue("Tools").status)
        assertTrue(suite.apps.all { it.url.startsWith("https://") })
        // In-house apps open their page on the site; external ones keep the domain the site links to.
        assertTrue(suite.apps.filter { !it.external }.all { it.url.startsWith(HouseBrand.SITE + "/") })
        assertEquals(setOf("Animalcules", "Fonebrew"), suite.apps.filter { it.external }.map { it.name }.toSet())
    }

    @Test fun `every in-house app carries the site's one-liner`() {
        assertTrue(suite.apps.filter { !it.external }.all { !it.blurb.isNullOrBlank() })
    }

    @Test fun `the list is dated and says where it came from`() {
        assertTrue(suite.fetched, Regex("""\d{4}-\d{2}-\d{2}""").matches(suite.fetched))
        assertEquals("${HouseBrand.SITE}/", suite.source)
        assertEquals(HouseBrand.TAGLINE, suite.tagline)
    }

    @Test fun `no card shows an age rating that the data does not hold`() {
        assertTrue(suite.apps.all { StoreBadges.resolve(it)?.ageRating == (if (it.play == null) null else it.ageRating?.age) })
    }

    @Test fun `nothing is claimed to be on Google Play without a recorded listing`() {
        for (a in suite.apps) {
            val p = a.play ?: continue
            if (p.state == PlayState.LIVE) assertFalse("${a.id}: live needs a listing url", p.url.isNullOrBlank())
        }
        // Today none is on Play: the site records no Play link for any app.
        assertTrue(suite.apps.none { StoreBadges.resolve(it)?.state == StoreState.ON_PLAY })
    }

    @Test fun `this app's own state follows what the repo knows`() {
        // docs: closed-testing track on Play (clackpad/LAUNCH.md); the site says beta.
        val b = StoreBadges.resolve(suite.apps.first { it.self })
        assertNotNull(b)
        assertEquals(StoreState.BETA, b!!.state)
    }

    @Test fun `apps that are not Play products show no store row`() {
        val byId = suite.apps.associateBy { it.id }
        for (id in listOf("figma-suite", "hyle", "hyle-deco", "tools", "animalcules", "fonebrew")) {
            assertNull("$id has no store row", StoreBadges.resolve(byId.getValue(id)))
        }
    }

    @Test fun `monograms are the app's initial`() {
        assertEquals("H", suite.apps.first { it.id == "hyle" }.monogram)
        assertEquals("H", suite.apps.first { it.id == "hyle-deco" }.monogram)
        assertEquals("F", suite.apps.first { it.id == "figma-suite" }.monogram)
    }

    // ── the parser's own strictness ──────────────────────────────────────────

    private fun json(app: String, group: String = "daily") = """
        {"schema":1,"source":"https://asystemofcells.com/","fetched":"2026-10-28","tagline":null,
         "groups":[{"id":"$group","title":"G","blurb":null}],
         "apps":[$app]}""".trimIndent()

    private fun app(extra: String = "", url: String = "https://asystemofcells.com/a", status: String = "\"beta\"", group: String = "daily") =
        """{"id":"a","name":"A","group":"$group","accent":"#112233","blurb":null,"status":$status,"url":"$url",
            "external":false,"self":false$extra}"""

    @Test fun `the parser reads play and age rating when present`() {
        val s = SuiteData.parse(json(app(""","play":{"state":"live","url":"https://play.google.com/store/apps/details?id=a"},
            "ageRating":{"age":12,"asOf":"2026-10-01"}""")))
        val a = s.apps.single()
        assertEquals(PlayState.LIVE, a.play!!.state)
        assertEquals(SuiteAgeRating(12, "2026-10-01"), a.ageRating)
        assertEquals(12, StoreBadges.resolve(a)!!.ageRating)
    }

    @Test fun `a missing or null play and age rating parse to null`() {
        val a = SuiteData.parse(json(app())).apps.single()
        assertNull(a.play); assertNull(a.ageRating)
        val b = SuiteData.parse(json(app(""","play":null,"ageRating":null"""))).apps.single()
        assertNull(b.play); assertNull(b.ageRating)
    }

    @Test fun `the parser refuses bad data instead of rendering half a screen`() {
        fun bad(label: String, body: String) = try { SuiteData.parse(body); fail("$label should be refused") } catch (_: Exception) { }
        bad("http link", json(app(url = "http://asystemofcells.com/a")))
        bad("unknown status", json(app(status = "\"gold\"")))
        bad("unknown group", json(app(group = "nope")))
        bad("age rating without a date", json(app(""","ageRating":{"age":12,"asOf":""}""")))
        bad("age rating that is not a Play tier", json(app(""","ageRating":{"age":13,"asOf":"2026-10-01"}""")))
        bad("unknown play state", json(app(""","play":{"state":"maybe","url":null}""")))
    }
}

/** Test-local so the URL under test is spelled once. */
private object BrandingUrls { const val CLACKPAD = "https://asystemofcells.com/clackpad" }
