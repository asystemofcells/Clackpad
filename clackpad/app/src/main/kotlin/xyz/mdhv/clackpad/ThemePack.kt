package xyz.mdhv.clackpad

import org.json.JSONException
import org.json.JSONObject

/**
 * THEME PACK `clackpad-theme/1` — a declarative, versioned, code-free description of a look.
 *
 * ANDROID-FREE (same discipline as [SkinTokens] / [AccentInk]): this file only parses, validates
 * and turns a pack into data. The one place a pack touches the keyboard is [toPrefOverrides], a
 * map of the SAME pref keys [KbConfig] / the views already read; [ThemedPrefs] lays that map over
 * the real SharedPreferences, so no painter changes and an inactive theme costs nothing. Format,
 * bounds and mapping tables: docs/THEMING.md.
 */
data class ThemePack(
    val id: String,
    val name: String,
    val author: String = "",
    val version: String = "1",
    val description: String = "",
    val palette: Palette = Palette(),
    val keys: Keys = Keys(),
    val board: Board = Board(),
    val glow: Glow = Glow(),
    val type: Typography = Typography(),
    val motion: Motion = Motion(),
) {
    /** All colours are opaque or translucent ARGB ints; null = "the pack does not say" (the user's own pref stays). */
    data class Palette(
        val background: Int? = null, val surface: Int? = null, val ink: Int? = null,
        val accent: Int? = null, val accentInk: Int? = null,
        val danger: Int? = null, val success: Int? = null, val warning: Int? = null, val hairline: Int? = null,
    )

    data class Parametric(val form: String, val radius: Float, val depth: Float, val bevel: Float)

    data class Roles(
        val letters: Int? = null, val alt: Int? = null, val modifiers: Int? = null,
        val cursor: Int? = null, val function: Int? = null, val space: Int? = null,
    )

    data class Keys(
        /** One of [KbConfig.KEY_STYLES], or null. Mutually exclusive with [parametric]. */
        val style: String? = null,
        val parametric: Parametric? = null,
        val colorway: String? = null,
        val fret: String? = null,
        val legend: String? = null,
        val roles: Roles = Roles(),
    )

    /** [texture] a [ThemeLimits.CHIN_TEXTURES] name, [color] a flat colour, [image] a bundled path (resolved to [imageDataUri]). */
    data class Board(
        val texture: String? = null, val color: Int? = null,
        val image: String? = null, val imageDataUri: String? = null,
    )

    data class Glow(val accent: Int? = null, val glide: Int? = null, val caps: Int? = null)

    data class Typography(val family: String? = null)

    data class Motion(
        /** true = ask for reduced motion; false/absent never turns the user's own Reduce motion OFF. */
        val reduce: Boolean = false,
        /** "reflective" | "radiant" | null (Hyle's `Finish`). */
        val finish: String? = null,
        /** Radiant emission colour (Hyle `Finish.Radiant.tint`); defaults to the accent. */
        val tint: Int? = null,
        val calmMs: Int? = null,
    )

    /** The key style this pack resolves to (a parametric spec is quantised onto an existing renderer), or null. */
    fun resolvedKeyStyle(): String? = keys.style ?: keys.parametric?.let { ThemeLimits.quantise(it) }

    /** Colour for the picker's preview chip: accent, else surface, else the colourway's case colour. */
    fun swatchColor(): Int =
        palette.accent ?: palette.surface ?: ThemeLimits.COLORWAY_SWATCH[keys.colorway] ?: 0xFF8E7BFF.toInt()

    /**
     * The prefs this pack sets, as pref-key -> value (String or Boolean), using exactly the keys and
     * value shapes [NativeKeyboardView.applyPrefs] / [KbConfig] read. Anything the pack leaves out is
     * absent, so the user's own setting shows through; an empty pack yields an empty map.
     */
    fun toPrefOverrides(): Map<String, Any> {
        val o = LinkedHashMap<String, Any>()
        fun hex(c: Int) = ThemeColor.hex(c)
        // Accent drives glow, the glide trail and (via "match glow") board lighting.
        (glow.accent ?: palette.accent)?.let { o["glow_color"] = hex(it) }
        (glow.glide ?: glow.accent ?: palette.accent)?.let { o["glide_color"] = hex(it) }
        (glow.caps ?: keys.roles.modifiers)?.let { o["caps_color"] = hex(it) }
        (keys.roles.letters ?: palette.ink)?.let { o["primary_color"] = hex(it) }
        keys.roles.alt?.let { o["alt_color"] = hex(it) }
        keys.roles.cursor?.let { o["cursor_color"] = hex(it) }
        palette.danger?.let { o["batt_low_color"] = hex(it) }
        palette.warning?.let { o["batt_mid_color"] = hex(it) }
        palette.success?.let { o["batt_high_color"] = hex(it) }
        resolvedKeyStyle()?.let { o["key_style"] = it }
        keys.colorway?.let { o["colorway"] = it }
        keys.fret?.let { o["fret_colorway"] = it }
        keys.legend?.let { o["legend_style"] = it }
        when {
            board.imageDataUri != null -> o["chin_bg"] = board.imageDataUri
            board.texture != null -> o["chin_bg"] = board.texture
            board.color != null -> o["chin_bg"] = hex(board.color)
            palette.surface != null -> o["chin_bg"] = hex(palette.surface)
        }
        when (motion.finish) {
            "radiant" -> {
                o["space_anim"] = "pulse"; o["key_light_effect"] = "breathing"
                (motion.tint ?: glow.accent ?: palette.accent)?.let { o["key_light_color"] = hex(it) }
            }
            "reflective" -> { o["space_anim"] = "none"; o["key_light_effect"] = "none" }
        }
        if (motion.reduce) o["reduced_motion"] = true
        return o
    }

    companion object {
        /** Parse a single-file pack (no bundled images). See [ThemeParser] for the zip form. */
        fun parse(json: String): ThemeResult = ThemeParser.parseJson(json)

        /**
         * Import W3C DTCG design tokens (Hyle's token files, merged into one document) through a
         * mapping file. See [ThemeDtcg].
         */
        fun fromDtcg(tokensJson: String, mapping: String): ThemeResult = ThemeDtcg.convert(tokensJson, mapping)
    }
}

/** Outcome of parsing: [pack] is null iff [errors] is non-empty. [warnings] never block (unknown keys, auto-corrections). */
data class ThemeResult(val pack: ThemePack?, val errors: List<String>, val warnings: List<String>) {
    val ok: Boolean get() = pack != null
}

/** Bounds and vocab. Every number here is documented in docs/THEMING.md; change both together. */
object ThemeLimits {
    const val FORMAT = "clackpad-theme/1"
    const val MAX_JSON_BYTES = 64 * 1024
    const val MAX_IMAGE_BYTES = 200 * 1024
    const val MAX_IMAGES = 2
    const val MAX_ZIP_ENTRIES = 8
    const val MAX_BUNDLE_BYTES = 512 * 1024
    const val MIN_RADIUS = 0f
    const val MAX_RADIUS = 16f
    const val MAX_CALM_MS = 2000
    const val MIN_INK_CONTRAST = 4.5
    val ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,47}$")
    val IMAGE_PATH_REGEX = Regex("^images/[A-Za-z0-9._-]{1,60}\\.(png|jpg|jpeg|webp)$")

    val COLORWAYS = setOf("silver", "black", "violet", "forest", "red", "grey")
    val FRETS = setOf("silver", "black", "violet", "forest", "gold")
    val CHIN_TEXTURES = setOf("leather", "carbon", "marble", "wood", "metal", "glass", "fret")
    val LEGENDS = setOf("printed", "blank", "braille", "stealth")
    val FINISHES = setOf("reflective", "radiant")
    /** Android-safe system families only: sans-serif, serif, monospace (no bundled fonts, no licence questions). */
    val FONT_FAMILIES = setOf("sans", "serif", "mono")
    val FORMS = setOf("flat", "raised")

    val COLORWAY_SWATCH = mapOf(
        "black" to 0xFF161616.toInt(), "silver" to 0xFFC9C9C9.toInt(), "violet" to 0xFF8E7BFF.toInt(),
        "forest" to 0xFF3F7D56.toInt(), "red" to 0xFFC0392B.toInt(), "grey" to 0xFF7A7A7A.toInt(),
    )

    /**
     * The renderers are a fixed set of key families, so a parametric (form, radius, depth, bevel) spec is
     * QUANTISED onto the nearest one: flat -> sharp (radius <= 3) or soft; raised -> jelly (radius > 8 and
     * depth >= .5), angled (radius <= 3 and bevel >= .5) or soft.
     */
    fun quantise(p: ThemePack.Parametric): String = when (p.form) {
        "flat" -> if (p.radius <= 3f) "sharp" else "soft"
        else -> when {
            p.radius > 8f && p.depth >= .5f -> "jelly"
            p.radius <= 3f && p.bevel >= .5f -> "angled"
            else -> "soft"
        }
    }

    /** A representative key face for the legend-ink check: pale for the light-board styles, dark otherwise. */
    fun faceFor(style: String?): Int =
        if (style != null && style in KbConfig.LIGHT_BOARD_STYLES) 0xFFF5F3ED.toInt() else 0xFF1A1A1C.toInt()
}

/** Colour parsing + the little maths the validator needs. Accepts #rgb #rgba #rrggbb #rrggbbaa rgb() rgba(). */
object ThemeColor {
    fun parse(s: String): Int? {
        val t = s.trim().lowercase()
        if (t.startsWith("#")) {
            val h = t.substring(1)
            if (!h.all { it in '0'..'9' || it in 'a'..'f' }) return null
            val x = when (h.length) {
                3 -> "ff" + h.map { "$it$it" }.joinToString("")
                4 -> h.substring(3) .let { a -> a + a } + h.substring(0, 3).map { "$it$it" }.joinToString("")
                6 -> "ff$h"
                8 -> h.substring(6) + h.substring(0, 6)
                else -> return null
            }
            return x.toLong(16).toInt()
        }
        val m = Regex("^rgba?\\(\\s*(\\d{1,3})\\s*[, ]\\s*(\\d{1,3})\\s*[, ]\\s*(\\d{1,3})\\s*(?:[,/]\\s*([0-9]*\\.?[0-9]+)\\s*)?\\)$").matchEntire(t)
            ?: return null
        val (r, g, b) = m.groupValues.drop(1).take(3).map { it.toInt() }
        if (r > 255 || g > 255 || b > 255) return null
        val a = m.groupValues[4].takeIf { it.isNotEmpty() }?.toFloat() ?: 1f
        if (a < 0f || a > 1f) return null
        return (Math.round(a * 255f) shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** `#RRGGBB` of the colour's RGB (alpha dropped: callers composite first). */
    fun hex(argb: Int): String = String.format("#%06X", argb and 0xFFFFFF)

    /** [fg] composited over opaque [bg]; result opaque. */
    fun over(fg: Int, bg: Int): Int {
        val a = (fg ushr 24) / 255f
        fun ch(shift: Int): Int {
            val f = (fg shr shift) and 0xFF; val b = (bg shr shift) and 0xFF
            return Math.round(f * a + b * (1 - a))
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** Strict parser/validator. Unknown keys are ignored with a warning; any out-of-bound or malformed known value rejects. */
object ThemeParser {

    /**
     * A `.cptheme` zip (`theme.json` + optional files under `images`) or a bare theme JSON. Never writes to disk: entry names are
     * only looked up, so there is no zip-slip; entry count, per-entry and total decompressed sizes are capped (zip bombs).
     */
    fun parseBundle(bytes: ByteArray): ThemeResult {
        if (bytes.size > ThemeLimits.MAX_BUNDLE_BYTES) return ThemeResult(null, listOf("file is larger than ${ThemeLimits.MAX_BUNDLE_BYTES / 1024} KB"), emptyList())
        val isZip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        if (!isZip) return parseJson(String(bytes, Charsets.UTF_8))
        val warnings = ArrayList<String>()
        var json: String? = null
        val images = HashMap<String, ByteArray>()
        var total = 0
        try {
            java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zin ->
                var n = 0
                while (true) {
                    val e = zin.nextEntry ?: break
                    if (++n > ThemeLimits.MAX_ZIP_ENTRIES) return ThemeResult(null, listOf("too many files in the theme (max ${ThemeLimits.MAX_ZIP_ENTRIES})"), warnings)
                    if (e.isDirectory) continue
                    val name = e.name
                    val cap = when {
                        name == "theme.json" -> ThemeLimits.MAX_JSON_BYTES
                        ThemeLimits.IMAGE_PATH_REGEX.matches(name) && images.size < ThemeLimits.MAX_IMAGES -> ThemeLimits.MAX_IMAGE_BYTES
                        else -> { warnings += "file '$name' ignored"; continue }
                    }
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val r = zin.read(buf); if (r < 0) break
                        out.write(buf, 0, r); total += r
                        if (out.size() > cap) return ThemeResult(null, listOf("'$name' is larger than ${cap / 1024} KB"), warnings)
                        if (total > ThemeLimits.MAX_BUNDLE_BYTES) return ThemeResult(null, listOf("theme expands past ${ThemeLimits.MAX_BUNDLE_BYTES / 1024} KB"), warnings)
                    }
                    if (name == "theme.json") json = String(out.toByteArray(), Charsets.UTF_8) else images[name] = out.toByteArray()
                }
            }
        } catch (e: java.io.IOException) {
            return ThemeResult(null, listOf("not a readable .cptheme archive"), warnings)
        } catch (e: IllegalArgumentException) {
            return ThemeResult(null, listOf("not a readable .cptheme archive"), warnings)   // an entry name that is not valid UTF-8
        }
        val j = json ?: return ThemeResult(null, listOf("theme.json missing from the archive"), warnings)
        val r = parseJson(j, images)
        return ThemeResult(r.pack, r.errors, warnings + r.warnings)
    }

    /** [images] maps bundle paths (`images/chin.png`) to bytes, already size-limited by the caller or checked here. */
    fun parseJson(text: String, images: Map<String, ByteArray> = emptyMap()): ThemeResult {
        val errors = ArrayList<String>()
        val warnings = ArrayList<String>()
        if (text.toByteArray(Charsets.UTF_8).size > ThemeLimits.MAX_JSON_BYTES) {
            return ThemeResult(null, listOf("theme.json is larger than ${ThemeLimits.MAX_JSON_BYTES / 1024} KB"), warnings)
        }
        val root = try { JSONObject(text) } catch (e: JSONException) {
            return ThemeResult(null, listOf("not valid JSON"), warnings)
        } catch (e: StackOverflowError) {
            return ThemeResult(null, listOf("nested too deeply"), warnings)
        }
        val c = Ctx(errors, warnings)
        c.known(root, "", setOf("format", "id", "name", "author", "version", "description", "palette", "keys", "board", "glow", "type", "motion"))
        val fmt = root.optString("format", "")
        if (fmt != ThemeLimits.FORMAT) {
            // A future major version is not guessed at; the reader must be taught it.
            return ThemeResult(null, listOf("unsupported format '${fmt}', expected ${ThemeLimits.FORMAT}"), warnings)
        }
        val id = c.str(root, "id", 48, required = true)
        if (id != null && !ThemeLimits.ID_REGEX.matches(id)) errors += "id: must match ${ThemeLimits.ID_REGEX.pattern}"
        val name = c.str(root, "name", 40, required = true)?.trim()
        if (name != null && name.isEmpty()) errors += "name: empty"
        val author = c.str(root, "author", 60) ?: ""
        val version = c.str(root, "version", 16) ?: "1"
        val description = c.str(root, "description", 140) ?: ""

        // palette
        var pal = ThemePack.Palette()
        root.optJSONObject("palette")?.let { o ->
            c.known(o, "palette.", setOf("background", "surface", "ink", "accent", "accent-ink", "danger", "success", "warning", "hairline"))
            pal = ThemePack.Palette(
                background = c.color(o, "palette.background", "background"), surface = c.color(o, "palette.surface", "surface"),
                ink = c.color(o, "palette.ink", "ink"), accent = c.color(o, "palette.accent", "accent"),
                accentInk = c.color(o, "palette.accent-ink", "accent-ink"),
                danger = c.color(o, "palette.danger", "danger"), success = c.color(o, "palette.success", "success"),
                warning = c.color(o, "palette.warning", "warning"), hairline = c.color(o, "palette.hairline", "hairline"),
            )
        } ?: c.expectObjectOrAbsent(root, "palette")

        // keys
        var keys = ThemePack.Keys()
        root.optJSONObject("keys")?.let { o ->
            c.known(o, "keys.", setOf("style", "colorway", "fret", "legend", "roles"))
            var style: String? = null
            var param: ThemePack.Parametric? = null
            when (val s = o.opt("style")) {
                null, JSONObject.NULL -> {}
                is String -> if (s in KbConfig.KEY_STYLES) style = s else errors += "keys.style: '$s' is not one of ${KbConfig.KEY_STYLES.sorted()}"
                is JSONObject -> {
                    c.known(s, "keys.style.", setOf("type", "form", "radius", "depth", "bevel"))
                    if (s.optString("type") != "parametric") errors += "keys.style.type: must be \"parametric\""
                    val form = s.optString("form", "")
                    if (form !in ThemeLimits.FORMS) errors += "keys.style.form: must be flat or raised"
                    val r = c.num(s, "keys.style.radius", "radius", ThemeLimits.MIN_RADIUS, ThemeLimits.MAX_RADIUS)
                    val d = c.num(s, "keys.style.depth", "depth", 0f, 1f) ?: 0f
                    val b = c.num(s, "keys.style.bevel", "bevel", 0f, 1f) ?: 0f
                    if (r == null && !s.has("radius")) errors += "keys.style.radius: required"
                    if (form in ThemeLimits.FORMS && r != null) param = ThemePack.Parametric(form, r, d, b)
                }
                else -> errors += "keys.style: expected a name or a parametric object"
            }
            val roles = o.optJSONObject("roles")?.let { r ->
                c.known(r, "keys.roles.", setOf("letters", "alt", "modifiers", "cursor", "function", "space"))
                ThemePack.Roles(
                    letters = c.color(r, "keys.roles.letters", "letters"), alt = c.color(r, "keys.roles.alt", "alt"),
                    modifiers = c.color(r, "keys.roles.modifiers", "modifiers"), cursor = c.color(r, "keys.roles.cursor", "cursor"),
                    function = c.color(r, "keys.roles.function", "function"), space = c.color(r, "keys.roles.space", "space"),
                )
            } ?: ThemePack.Roles()
            keys = ThemePack.Keys(
                style = style, parametric = param,
                colorway = c.enum(o, "keys.colorway", "colorway", ThemeLimits.COLORWAYS),
                fret = c.enum(o, "keys.fret", "fret", ThemeLimits.FRETS),
                legend = c.enum(o, "keys.legend", "legend", ThemeLimits.LEGENDS),
                roles = roles,
            )
        } ?: c.expectObjectOrAbsent(root, "keys")

        // board
        var board = ThemePack.Board()
        root.optJSONObject("board")?.let { o ->
            c.known(o, "board.", setOf("texture", "color", "image"))
            val texture = c.enum(o, "board.texture", "texture", ThemeLimits.CHIN_TEXTURES)
            val color = c.color(o, "board.color", "color")
            val image = c.str(o, "image", 80, path = "board.image")
            var uri: String? = null
            if (image != null) {
                if (!ThemeLimits.IMAGE_PATH_REGEX.matches(image)) {
                    errors += "board.image: must be a bundled path like images/chin.png (no URLs, no '..')"
                } else {
                    val bytes = images[image]
                    if (bytes == null) errors += "board.image: '$image' is not in the bundle"
                    else if (bytes.size > ThemeLimits.MAX_IMAGE_BYTES) errors += "board.image: ${bytes.size / 1024} KB exceeds ${ThemeLimits.MAX_IMAGE_BYTES / 1024} KB"
                    else {
                        val mime = sniffImage(bytes)
                        if (mime == null) errors += "board.image: not a PNG/JPEG/WebP file"
                        else uri = "url(data:$mime;base64," + java.util.Base64.getEncoder().encodeToString(bytes) + ")"
                    }
                }
            }
            if (listOfNotNull(texture, color, image).size > 1) warnings += "board: texture, color and image are alternatives; the image wins, then texture, then color"
            board = ThemePack.Board(texture, color, image, uri)
        } ?: c.expectObjectOrAbsent(root, "board")

        // glow
        var glow = ThemePack.Glow()
        root.optJSONObject("glow")?.let { o ->
            c.known(o, "glow.", setOf("accent", "glide", "caps"))
            glow = ThemePack.Glow(c.color(o, "glow.accent", "accent"), c.color(o, "glow.glide", "glide"), c.color(o, "glow.caps", "caps"))
        } ?: c.expectObjectOrAbsent(root, "glow")

        var type = ThemePack.Typography()
        root.optJSONObject("type")?.let { o ->
            c.known(o, "type.", setOf("family"))
            type = ThemePack.Typography(c.enum(o, "type.family", "family", ThemeLimits.FONT_FAMILIES))
        } ?: c.expectObjectOrAbsent(root, "type")

        var motion = ThemePack.Motion()
        root.optJSONObject("motion")?.let { o ->
            c.known(o, "motion.", setOf("reduce", "finish", "tint", "calm-ms"))
            val reduce = if (o.has("reduce")) (o.opt("reduce") as? Boolean ?: run { errors += "motion.reduce: expected true/false"; false }) else false
            val calm = if (o.has("calm-ms")) {
                val n = (o.opt("calm-ms") as? Number)?.toDouble()
                if (n == null || n < 0 || n > ThemeLimits.MAX_CALM_MS) { errors += "motion.calm-ms: 0..${ThemeLimits.MAX_CALM_MS}"; null } else n.toInt()
            } else null
            motion = ThemePack.Motion(reduce, c.enum(o, "motion.finish", "finish", ThemeLimits.FINISHES), c.color(o, "motion.tint", "tint"), calm)
        } ?: c.expectObjectOrAbsent(root, "motion")

        if (errors.isNotEmpty()) return ThemeResult(null, errors, warnings)

        // ── contrast: auto-correct what can be corrected, say so ─────────────────────────────────
        val resolvedStyle = keys.style ?: keys.parametric?.let { ThemeLimits.quantise(it) }
        // A translucent surface is judged over the background (else near-black), ink over that surface.
        val canvas = ThemeColor.over(pal.background ?: 0xFF000000.toInt(), 0xFF000000.toInt())
        val surfaceOpaque = pal.surface?.let { ThemeColor.over(it, canvas) }
        if (pal.ink != null && surfaceOpaque != null) {
            val ink = ThemeColor.over(pal.ink!!, surfaceOpaque)
            val cr = AccentInk.contrast(ink, surfaceOpaque)
            if (cr < ThemeLimits.MIN_INK_CONTRAST) {
                val fixed = AccentInk.onAccentSmallText(surfaceOpaque)
                warnings += "palette.ink: ${fmt1(cr)}:1 on palette.surface is under ${ThemeLimits.MIN_INK_CONTRAST}:1; auto-corrected to ${ThemeColor.hex(fixed)}"
                pal = pal.copy(ink = fixed)
            }
        }
        // Legend ink on the key face the style actually paints (pale for chalk/katli, dark otherwise).
        val legendInk = keys.roles.letters ?: pal.ink
        if (legendInk != null) {
            val face = ThemeLimits.faceFor(resolvedStyle)
            val ink = ThemeColor.over(legendInk, face)
            val cr = AccentInk.contrast(ink, face)
            if (cr < AccentInk.MIN_CONTRAST) {
                val fixed = AccentInk.onAccentSmallText(face)
                warnings += "legend ink ${ThemeColor.hex(legendInk)}: ${fmt1(cr)}:1 on the ${resolvedStyle ?: "default"} key face is under ${AccentInk.MIN_CONTRAST}:1; auto-corrected to ${ThemeColor.hex(fixed)}"
                if (keys.roles.letters != null) keys = keys.copy(roles = keys.roles.copy(letters = fixed)) else pal = pal.copy(ink = fixed)
            }
        }
        // Ink painted ON the accent (locked-shift arrow, lit chip): the engine derives it, a pack may only agree.
        val accent = glow.accent ?: pal.accent
        if (accent != null) {
            val opaque = ThemeColor.over(accent, canvas)
            val given = pal.accentInk?.let { ThemeColor.over(it, opaque) }
            if (given != null && AccentInk.contrast(given, opaque) < AccentInk.MIN_CONTRAST) {
                val fixed = AccentInk.onAccent(opaque)
                warnings += "palette.accent-ink: under ${AccentInk.MIN_CONTRAST}:1 on the accent; auto-corrected to ${ThemeColor.hex(fixed)}"
                pal = pal.copy(accentInk = fixed)
            }
        }
        // Overrides are written as opaque #RRGGBB, so fold translucent colours over the canvas now.
        fun solid(c: Int?) = c?.let { ThemeColor.over(it, canvas) }
        pal = pal.copy(ink = pal.ink?.let { ThemeColor.over(it, surfaceOpaque ?: canvas) }, surface = surfaceOpaque,
            accent = solid(pal.accent), danger = solid(pal.danger), success = solid(pal.success), warning = solid(pal.warning))
        glow = ThemePack.Glow(solid(glow.accent), solid(glow.glide), solid(glow.caps))
        keys = keys.copy(roles = ThemePack.Roles(
            solid(keys.roles.letters), solid(keys.roles.alt), solid(keys.roles.modifiers),
            solid(keys.roles.cursor), solid(keys.roles.function), solid(keys.roles.space)))
        board = board.copy(color = solid(board.color))
        motion = motion.copy(tint = solid(motion.tint))

        val pack = ThemePack(id!!, name!!, author, version, description, pal, keys, board, glow, type, motion)
        return ThemeResult(pack, emptyList(), warnings)
    }

    private fun fmt1(d: Double) = String.format("%.2f", d)

    private fun sniffImage(b: ByteArray): String? = when {
        b.size > 8 && b[0] == 0x89.toByte() && b[1] == 0x50.toByte() && b[2] == 0x4E.toByte() && b[3] == 0x47.toByte() -> "image/png"
        b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() -> "image/jpeg"
        b.size > 12 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "image/webp"
        else -> null
    }

    /** Field accessors that record into errors/warnings with the full dotted path. */
    private class Ctx(val errors: MutableList<String>, val warnings: MutableList<String>) {
        fun known(o: JSONObject, prefix: String, keys: Set<String>) {
            val it = o.keys()
            while (it.hasNext()) { val k = it.next(); if (k !in keys) warnings += "unknown key '$prefix$k' ignored" }
        }

        /** `key` present but not an object -> error. */
        fun expectObjectOrAbsent(root: JSONObject, key: String) {
            if (root.has(key) && root.opt(key) !is JSONObject) errors += "$key: expected an object"
        }

        fun str(o: JSONObject, key: String, max: Int, required: Boolean = false, path: String = key): String? {
            if (!o.has(key) || o.isNull(key)) { if (required) errors += "$path: required"; return null }
            val v = o.opt(key) as? String ?: run { errors += "$path: expected a string"; return null }
            if (v.length > max) { errors += "$path: longer than $max characters"; return null }
            if (v.any { it.isISOControl() }) { errors += "$path: control characters"; return null }
            return v
        }

        fun color(o: JSONObject, path: String, key: String): Int? {
            if (!o.has(key) || o.isNull(key)) return null
            val s = o.opt(key) as? String ?: run { errors += "$path: expected a colour string"; return null }
            return ThemeColor.parse(s) ?: run { errors += "$path: '$s' is not a colour (#rgb, #rrggbb, #rrggbbaa, rgb(), rgba())"; null }
        }

        fun enum(o: JSONObject, path: String, key: String, allowed: Set<String>): String? {
            if (!o.has(key) || o.isNull(key)) return null
            val s = o.opt(key) as? String
            if (s == null || s !in allowed) { errors += "$path: must be one of ${allowed.sorted()}"; return null }
            return s
        }

        fun num(o: JSONObject, path: String, key: String, lo: Float, hi: Float): Float? {
            if (!o.has(key) || o.isNull(key)) return null
            val n = (o.opt(key) as? Number)?.toFloat()
            if (n == null || n.isNaN() || n < lo || n > hi) { errors += "$path: number in $lo..$hi"; return null }
            return n
        }
    }
}
