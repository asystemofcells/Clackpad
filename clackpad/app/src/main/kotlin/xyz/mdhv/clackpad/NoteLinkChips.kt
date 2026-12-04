package xyz.mdhv.clackpad

/** One chip of the editor's links strip: pure data, so the strip can tell "nothing changed" without touching views. */
data class LinkChip(
    val label: String,
    val desc: String,
    val stub: Boolean,
    /** The note the chip opens, or null for a not-yet-written title. */
    val noteId: String?,
    /** For a stub chip: the title to write. */
    val stubTitle: String?,
)

object LinkChips {
    /** The chips for [note] (outgoing first, then incoming), exactly as the strip shows them. */
    fun build(index: NoteIndex, note: Note): List<LinkChip> {
        val chips = ArrayList<LinkChip>()
        for (t in index.outgoing(note)) {
            val target = t.note
            chips += LinkChip("→ " + t.title, "Links to ${t.title}", target == null, target?.id, if (target == null) t.title else null)
        }
        for (n in index.incoming(note)) chips += LinkChip("← " + n.displayTitle, "Linked from ${n.displayTitle}", false, n.id, null)
        return chips
    }
}

/** Remembers the last change stamp it saw, so a screen can skip a rebuild when nothing changed. */
class ChangeGate {
    private var last = Long.MIN_VALUE

    /** True when [stamp] differs from the previous call's (always true the first time). */
    fun changed(stamp: Long): Boolean {
        if (stamp == last) return false
        last = stamp
        return true
    }
}
