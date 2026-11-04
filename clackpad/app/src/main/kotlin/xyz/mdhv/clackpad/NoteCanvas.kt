package xyz.mdhv.clackpad

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** The two looks a note card can have on the board. */
enum class CardStyle(val key: String, val w: Float, val h: Float) {
    /** A square sticky note. */
    POSTIT("postit", 150f, 150f),
    /** A small sheet of paper: title line, ruled excerpt. */
    PAGE("page", 200f, 250f);

    companion object { fun of(key: String?) = values().firstOrNull { it.key == key } ?: POSTIT }
}

/** The board's backdrop. */
enum class BoardBg(val key: String) {
    DARK("dark"), PAPER("paper"), GRID("grid"), DOTS("dots");

    companion object { fun of(key: String?) = values().firstOrNull { it.key == key } ?: DARK }
}

/**
 * One note's place on the board. World units are dp at zoom 1. [color] is an ARGB int, 0 = "the default for this
 * style" (post-it yellow, or the board's page colour). [z] orders drawing (higher = in front). [hidden] is
 * "Delete from canvas": the note is untouched but is no longer shown and is not auto-placed again.
 */
data class CanvasCard(
    val id: String,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val style: CardStyle,
    val color: Int = 0,
    val z: Int = 0,
    val hidden: Boolean = false,
) {
    val right get() = x + w
    val bottom get() = y + h
    val centerX get() = x + w / 2
    val centerY get() = y + h / 2
}

/** Board settings: backdrop, the default page colour and the ink colour (0 = pick black or white for contrast). */
data class CanvasConfig(
    val bg: BoardBg = BoardBg.DARK,
    val pageColor: Int = CanvasPalette.CREAM,
    val ink: Int = 0,
)

/** Camera: [tx]/[ty] are screen pixels of the world origin, [zoom] is the user-facing 0.25x..3x. */
data class CanvasCamera(val tx: Float = 0f, val ty: Float = 0f, val zoom: Float = 1f)

/** The whole sidecar: every card, the board settings and the camera that was last used. */
data class CanvasState(
    val cards: Map<String, CanvasCard> = emptyMap(),
    val config: CanvasConfig = CanvasConfig(),
    val camera: CanvasCamera = CanvasCamera(),
)

object CanvasPalette {
    const val CREAM = 0xFFFBF6E9.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()

    /** Name resource-free key to colour; the UI maps [keys] to translated names. */
    val POSTIT = intArrayOf(
        0xFFFFE680.toInt(), // yellow
        0xFFFFB3C7.toInt(), // pink
        0xFFA8D8FF.toInt(), // blue
        0xFFB8F0B0.toInt(), // green
        0xFFFFC799.toInt(), // orange
        0xFFD6C2FF.toInt(), // lilac
    )

    /** Post-it palette plus the two paper tones: what the colour picker offers. */
    val ALL = POSTIT + intArrayOf(CREAM, WHITE)

    val INKS = intArrayOf(0, 0xFF1E1B16.toInt(), 0xFF1F3A8A.toInt(), 0xFF7A1F2B.toInt(), 0xFF1F5B3A.toInt(), 0xFFF2F2F2.toInt())

    fun hex(c: Int): String = "#%06X".format(c and 0xFFFFFF)

    /** `#RGB`, `RGB`, `#RRGGBB` or `RRGGBB` -> opaque ARGB, else null. */
    fun parseHex(s: String): Int? {
        var t = s.trim().removePrefix("#")
        if (t.length == 3) t = t.map { "$it$it" }.joinToString("")
        if (t.length != 6 || t.any { Character.digit(it, 16) < 0 }) return null
        return (0xFF000000.toInt()) or t.toInt(16)
    }

    fun luminance(c: Int): Float {
        val r = (c shr 16 and 255) / 255f; val g = (c shr 8 and 255) / 255f; val b = (c and 255) / 255f
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

    /** Near-black on a light card, near-white on a dark one. */
    fun autoInk(background: Int): Int = if (luminance(background) > 0.55f) 0xFF1E1B16.toInt() else 0xFFF2F2F2.toInt()
}

/** Pure board geometry: no Android, so every rule is unit-tested on the JVM. */
object CanvasMath {
    const val MIN_ZOOM = 0.25f
    const val MAX_ZOOM = 3f
    private const val FIT_MAX_ZOOM = 1.25f
    /** Pitch of the auto-placement grid (card plus gap). */
    const val CELL = 190f
    const val COLUMNS = 4

    fun clampZoom(z: Float) = z.coerceIn(MIN_ZOOM, MAX_ZOOM)

    /** Pixels per world unit. */
    fun k(cam: CanvasCamera, density: Float) = cam.zoom * density

    fun toWorldX(cam: CanvasCamera, density: Float, sx: Float) = (sx - cam.tx) / k(cam, density)
    fun toWorldY(cam: CanvasCamera, density: Float, sy: Float) = (sy - cam.ty) / k(cam, density)
    fun toScreenX(cam: CanvasCamera, density: Float, wx: Float) = wx * k(cam, density) + cam.tx
    fun toScreenY(cam: CanvasCamera, density: Float, wy: Float) = wy * k(cam, density) + cam.ty

    /** Topmost visible card under the world point, or null. */
    fun hitTest(cards: Collection<CanvasCard>, wx: Float, wy: Float): CanvasCard? =
        cards.filter { !it.hidden && wx >= it.x && wx <= it.right && wy >= it.y && wy <= it.bottom }
            .maxWithOrNull(compareBy<CanvasCard> { it.z }.thenBy { it.id })

    /** Change zoom to [newZoom] (clamped) keeping the world point under screen ([fx],[fy]) where it is. */
    fun zoomAbout(cam: CanvasCamera, density: Float, fx: Float, fy: Float, newZoom: Float): CanvasCamera {
        val z = clampZoom(newZoom)
        val wx = toWorldX(cam, density, fx); val wy = toWorldY(cam, density, fy)
        val k2 = z * density
        return CanvasCamera(fx - wx * k2, fy - wy * k2, z)
    }

    /** Camera that shows every visible card centred in a [viewW] x [viewH] pixel view. */
    fun fitAll(cards: Collection<CanvasCard>, density: Float, viewW: Float, viewH: Float, padDp: Float = 24f): CanvasCamera {
        val shown = cards.filter { !it.hidden }
        if (shown.isEmpty() || viewW <= 0f || viewH <= 0f) return CanvasCamera(viewW / 2, viewH / 2, 1f)
        val l = shown.minOf { it.x }; val t = shown.minOf { it.y }
        val r = shown.maxOf { it.right }; val b = shown.maxOf { it.bottom }
        val pad = padDp * density
        val zx = (viewW - 2 * pad) / ((r - l) * density)
        val zy = (viewH - 2 * pad) / ((b - t) * density)
        val z = min(min(zx, zy), FIT_MAX_ZOOM).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val k = z * density
        return CanvasCamera(viewW / 2 - (l + r) / 2 * k, viewH / 2 - (t + b) / 2 * k, z)
    }

    /** World rectangle the view currently shows: left, top, right, bottom. */
    fun visibleWorld(cam: CanvasCamera, density: Float, viewW: Float, viewH: Float): FloatArray =
        floatArrayOf(toWorldX(cam, density, 0f), toWorldY(cam, density, 0f), toWorldX(cam, density, viewW), toWorldY(cam, density, viewH))

    fun isVisible(c: CanvasCard, vis: FloatArray, margin: Float = 24f) =
        c.right + margin >= vis[0] && c.x - margin <= vis[2] && c.bottom + margin >= vis[1] && c.y - margin <= vis[3]

    private fun overlaps(a: CanvasCard, x: Float, y: Float, w: Float, h: Float, gap: Float = 8f) =
        x < a.right + gap && x + w + gap > a.x && y < a.bottom + gap && y + h + gap > a.y

    /**
     * Auto-place [ids] (oldest first) on a [COLUMNS]-wide grid, each in the first free cell (row-major from the
     * origin) that overlaps no card in [existing] and none placed before it. Deterministic.
     */
    fun autoPlace(existing: Collection<CanvasCard>, ids: List<String>, style: CardStyle = CardStyle.POSTIT, firstZ: Int = 0): List<CanvasCard> {
        val occupied = ArrayList<CanvasCard>(existing.filter { !it.hidden })
        val out = ArrayList<CanvasCard>()
        var cell = 0
        for ((n, id) in ids.withIndex()) {
            var x: Float; var y: Float
            while (true) {
                x = (cell % COLUMNS) * CELL; y = (cell / COLUMNS) * CELL
                cell++
                if (occupied.none { overlaps(it, x, y, style.w, style.h) }) break
            }
            val c = CanvasCard(id, x, y, style.w, style.h, style, 0, firstZ + n)
            occupied += c; out += c
        }
        return out
    }

    /** A new card centred on a world point (double-tap). */
    fun cardAt(id: String, wx: Float, wy: Float, style: CardStyle, z: Int) =
        CanvasCard(id, wx - style.w / 2, wy - style.h / 2, style.w, style.h, style, 0, z)

    /** Which way a screen drag of [dx],[dy] moves, for the accessibility "Move left/right/up/down" actions. */
    val NUDGE = 40f

    /** Card moved by the screen-free amount [dx],[dy] world units. */
    fun moved(c: CanvasCard, dx: Float, dy: Float) = c.copy(x = c.x + dx, y = c.y + dy)

    /** Top z plus one. */
    fun frontZ(cards: Collection<CanvasCard>) = (cards.maxOfOrNull { it.z } ?: 0) + 1

    /** Deterministic slight tilt for a post-it, -1.8..+1.8 degrees. */
    fun tilt(id: String): Float = (((id.hashCode() % 5) + 5) % 5 - 2) * 0.9f
}

/** A connection between two notes drawn on the board. */
data class CanvasLink(val a: String, val b: String, val kind: Kind) {
    enum class Kind { LINK, TAG }
}

object CanvasLinks {
    /** `[[wikilink]]` and split-from edges between real notes (solid), plus shared `#tag` hubs chained by id (faint). */
    fun compute(notes: List<Note>): List<CanvasLink> {
        val graph = NoteGraph.build(notes)
        val out = LinkedHashSet<CanvasLink>()
        val tagMembers = HashMap<Int, MutableList<String>>()
        for (e in graph.edges) {
            val na = graph.node(e.a) ?: continue
            val nb = graph.node(e.b) ?: continue
            when (e.rel) {
                NoteRel.LINK, NoteRel.FROM -> {
                    val ia = na.noteId; val ib = nb.noteId
                    if (ia != null && ib != null) {
                        val (p, q) = if (ia < ib) ia to ib else ib to ia
                        out += CanvasLink(p, q, CanvasLink.Kind.LINK)
                    }
                }
                NoteRel.TAG -> if (nb.kind == NoteNodeKind.TAG && na.noteId != null) tagMembers.getOrPut(e.b) { ArrayList() } += na.noteId
            }
        }
        val linked = out.map { it.a to it.b }.toSet()
        for (ids in tagMembers.values) {
            val sorted = ids.sorted()
            for (i in 0 until sorted.size - 1) {
                val p = sorted[i]; val q = sorted[i + 1]
                if ((p to q) !in linked) out += CanvasLink(p, q, CanvasLink.Kind.TAG)
            }
        }
        return out.toList()
    }
}

/** The `.canvas.json` sidecar: schema, parse and write. Hand-rolled and tolerant: any damage reads as less, never as a crash. */
object CanvasJson {
    const val VERSION = 1

    fun write(s: CanvasState): String {
        val root = JSONObject()
        root.put("version", VERSION)
        root.put("bg", s.config.bg.key)
        root.put("pageColor", CanvasPalette.hex(s.config.pageColor))
        root.put("ink", if (s.config.ink == 0) "" else CanvasPalette.hex(s.config.ink))
        root.put("tx", s.camera.tx.toDouble()); root.put("ty", s.camera.ty.toDouble()); root.put("zoom", s.camera.zoom.toDouble())
        val arr = JSONArray()
        for (c in s.cards.values.sortedBy { it.id }) {
            arr.put(JSONObject().apply {
                put("id", c.id); put("x", c.x.toDouble()); put("y", c.y.toDouble())
                put("w", c.w.toDouble()); put("h", c.h.toDouble()); put("style", c.style.key)
                put("color", if (c.color == 0) "" else CanvasPalette.hex(c.color))
                put("z", c.z); if (c.hidden) put("hidden", true)
            })
        }
        root.put("cards", arr)
        return root.toString(1)
    }

    /** Null when [text] is not a canvas document at all. Unknown keys and newer versions are read as far as they go. */
    fun parse(text: String): CanvasState? {
        val root = try { JSONObject(text) } catch (e: JSONException) { return null } catch (e: StackOverflowError) { return null }
        val cards = LinkedHashMap<String, CanvasCard>()
        val arr = root.optJSONArray("cards") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            if (id.isEmpty()) continue
            val style = CardStyle.of(o.optString("style", ""))
            val x = o.optDouble("x", Double.NaN); val y = o.optDouble("y", Double.NaN)
            if (x.isNaN() || y.isNaN() || abs(x) > 1e7 || abs(y) > 1e7) continue
            cards[id] = CanvasCard(
                id, x.toFloat(), y.toFloat(),
                o.optDouble("w", style.w.toDouble()).toFloat().coerceIn(40f, 2000f),
                o.optDouble("h", style.h.toDouble()).toFloat().coerceIn(40f, 2000f),
                style, CanvasPalette.parseHex(o.optString("color", "")) ?: 0, o.optInt("z", 0), o.optBoolean("hidden", false),
            )
        }
        val cfg = CanvasConfig(
            BoardBg.of(root.optString("bg", "")),
            CanvasPalette.parseHex(root.optString("pageColor", "")) ?: CanvasPalette.CREAM,
            CanvasPalette.parseHex(root.optString("ink", "")) ?: 0,
        )
        val cam = CanvasCamera(
            root.optDouble("tx", 0.0).toFloat().takeIf { it.isFinite() } ?: 0f,
            root.optDouble("ty", 0.0).toFloat().takeIf { it.isFinite() } ?: 0f,
            CanvasMath.clampZoom(root.optDouble("zoom", 1.0).toFloat().takeIf { it.isFinite() } ?: 1f),
        )
        return CanvasState(cards, cfg, cam)
    }
}

/** What to show for [notes] given [state]: new notes auto-placed (not hidden ones), vanished notes dropped. Pure. */
object CanvasReconcile {
    /**
     * Cards for every note in [notes]: its saved card, or a freshly auto-placed one (oldest first) when it has none.
     * [pendingAt] puts the NEWEST unplaced note centred on that world point instead (a double-tap that created it).
     * Returns the reconciled state and whether anything changed (so the caller knows to save).
     */
    fun apply(state: CanvasState, notes: List<Note>, pendingAt: Pair<Float, Float>? = null): Pair<CanvasState, Boolean> {
        val ids = notes.map { it.id }.toSet()
        // A card whose note is gone stays on file (Undo from the trash brings the note back to the same spot),
        // unless a lot pile up.
        val orphans = state.cards.keys.count { it !in ids }
        val kept = if (orphans > MAX_ORPHANS) state.cards.filterKeys { it in ids } else state.cards
        var changed = kept.size != state.cards.size
        val unplaced = notes.filter { it.id !in kept }.sortedWith(compareBy<Note> { it.created }.thenBy { it.id })
        if (unplaced.isEmpty()) return state.copy(cards = kept) to changed
        changed = true
        val out = LinkedHashMap(kept)
        var z = CanvasMath.frontZ(kept.values)
        var rest = unplaced
        if (pendingAt != null) {
            val n = unplaced.last()
            out[n.id] = CanvasMath.cardAt(n.id, pendingAt.first, pendingAt.second, CardStyle.POSTIT, z++)
            rest = unplaced.dropLast(1)
        }
        val live = out.values.filter { it.id in ids }
        for (c in CanvasMath.autoPlace(live, rest.map { it.id }, CardStyle.POSTIT, z)) out[c.id] = c
        return state.copy(cards = out) to changed
    }

    const val MAX_ORPHANS = 500
}
