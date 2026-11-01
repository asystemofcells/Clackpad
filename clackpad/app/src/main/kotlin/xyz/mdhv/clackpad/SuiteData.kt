package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import org.json.JSONObject

/**
 * The bundled list of the asystemofcells house (assets/suite.json), as the site groups it.
 *
 * Static data, never fetched: it is regenerated at development time by
 * `scripts/refresh_suite.mjs` (see docs/BRANDING.md) and the file carries its own `fetched`
 * date, which the screen prints so nobody mistakes it for live data. The two hand-maintained
 * fields, [SuiteApp.play] and [SuiteApp.ageRating], are preserved by that script.
 */
enum class PlayState { LIVE, BETA, NONE }

/** A Google Play listing state; [url] is the listing (LIVE) or a join-the-beta page (BETA), if known. */
data class SuitePlay(val state: PlayState, val url: String?)

/** A Google Play content (age) rating exactly as recorded on [asOf]: the minimum age Play shows, one of [AGES]. Never inferred or defaulted. */
data class SuiteAgeRating(val age: Int, val asOf: String) {
    companion object { val AGES = setOf(3, 7, 12, 16, 18) }
}

data class SuiteGroup(val id: String, val title: String, val blurb: String?)

data class SuiteApp(
    val id: String,
    val name: String,
    val group: String,
    val accent: Int,
    /** The site's one-line description; null when the site does not carry one (apps on their own domain). */
    val blurb: String?,
    /** The site's own status word, lower-case: beta, soon or live; null when the site states none. */
    val status: String?,
    val url: String,
    /** True when the site links out to the app's own domain instead of an /<app> page. */
    val external: Boolean,
    /** This app. */
    val self: Boolean,
    /** Null = nothing to show (state unknown, or not a Play product such as a Figma plugin or a web tool). */
    val play: SuitePlay?,
    val ageRating: SuiteAgeRating?,
) {
    /** One letter for the logo tile placeholder. */
    val monogram: String get() = name.first().uppercaseChar().toString()
}

data class Suite(
    val schema: Int,
    val source: String,
    /** ISO date the list was last regenerated from the site. */
    val fetched: String,
    val tagline: String?,
    val groups: List<SuiteGroup>,
    val apps: List<SuiteApp>,
) {
    /** Apps of one cell type, in the site's own roster order. */
    fun appsIn(groupId: String): List<SuiteApp> = apps.filter { it.group == groupId }
}

object SuiteData {
    const val ASSET = "suite.json"

    fun load(context: Context): Suite =
        parse(context.assets.open(ASSET).bufferedReader().use { it.readText() })

    /** Strict on purpose: a malformed bundled list should fail a test, not render a half-empty screen. */
    fun parse(json: String): Suite {
        val root = JSONObject(json)
        val groups = root.getJSONArray("groups").let { a ->
            (0 until a.length()).map { i ->
                val g = a.getJSONObject(i)
                SuiteGroup(g.getString("id"), g.getString("title"), g.optStringOrNull("blurb"))
            }
        }
        require(groups.map { it.id }.toSet().size == groups.size) { "duplicate group id" }
        val groupIds = groups.map { it.id }.toSet()
        val apps = root.getJSONArray("apps").let { a ->
            (0 until a.length()).map { i -> parseApp(a.getJSONObject(i), groupIds) }
        }
        require(apps.map { it.id }.toSet().size == apps.size) { "duplicate app id" }
        return Suite(
            schema = root.getInt("schema"),
            source = root.getString("source"),
            fetched = root.getString("fetched"),
            tagline = root.optStringOrNull("tagline"),
            groups = groups,
            apps = apps,
        )
    }

    private fun parseApp(o: JSONObject, groupIds: Set<String>): SuiteApp {
        val id = o.getString("id")
        val group = o.getString("group")
        require(group in groupIds) { "$id: unknown group $group" }
        val url = o.getString("url")
        require(url.startsWith("https://")) { "$id: url must be https ($url)" }
        val status = o.optStringOrNull("status")
        require(status == null || status in STATUSES) { "$id: unknown status $status" }
        return SuiteApp(
            id = id,
            name = o.getString("name"),
            group = group,
            accent = Color.parseColor(o.getString("accent")),
            blurb = o.optStringOrNull("blurb"),
            status = status,
            url = url,
            external = o.optBoolean("external", false),
            self = o.optBoolean("self", false),
            play = if (o.isNull("play") || !o.has("play")) null else parsePlay(id, o.getJSONObject("play")),
            ageRating = if (o.isNull("ageRating") || !o.has("ageRating")) null else parseAgeRating(id, o.getJSONObject("ageRating")),
        )
    }

    private fun parsePlay(id: String, p: JSONObject): SuitePlay {
        val state = when (val s = p.getString("state")) {
            "live" -> PlayState.LIVE
            "beta" -> PlayState.BETA
            "none" -> PlayState.NONE
            else -> throw IllegalArgumentException("$id: unknown play state $s")
        }
        return SuitePlay(state, p.optStringOrNull("url"))
    }

    private fun parseAgeRating(id: String, r: JSONObject): SuiteAgeRating =
        SuiteAgeRating(age = r.getInt("age"), asOf = r.getString("asOf")).also {
            require(it.age in SuiteAgeRating.AGES) { "$id: age rating ${it.age} is not one of ${SuiteAgeRating.AGES}" }
            require(it.asOf.isNotBlank()) { "$id: age rating needs an asOf date" }
        }

    val STATUSES = setOf("beta", "soon", "live")

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (!has(key) || isNull(key)) null else getString(key).takeIf { it.isNotBlank() }
}
