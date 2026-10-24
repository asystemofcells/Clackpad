package xyz.mdhv.clackpad

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The chronological view's day grouping, pure so it is testable with a fixed clock and zone.
 * Notes are grouped by the day they were CREATED (in [zone], the device's by default), newest day first and
 * newest note first within a day; the heading reads "Today", "Yesterday", or a date such as "Mon, 21 Oct 2026".
 */
object NoteDays {
    data class Group(val label: String, val notes: List<Note>)

    fun group(
        notes: List<Note>,
        now: Long = System.currentTimeMillis(),
        zone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
    ): List<Group> {
        val fmt = SimpleDateFormat("EEE, d MMM yyyy", locale).apply { timeZone = zone }
        val today = dayNumber(now, zone)
        val groups = LinkedHashMap<Int, MutableList<Note>>()
        for (n in notes.sortedWith(compareByDescending<Note> { it.created }.thenByDescending { it.id })) {
            groups.getOrPut(dayNumber(n.created, zone)) { ArrayList() } += n
        }
        return groups.map { (day, list) ->
            val label = when (today - day) {
                0 -> "Today"
                1 -> "Yesterday"
                else -> fmt.format(Date(list.first().created))
            }
            Group(label, list)
        }
    }

    /** Days since the epoch in [zone] — the unit "same day" is judged in. */
    internal fun dayNumber(ms: Long, zone: TimeZone): Int {
        // The zone-adjusted epoch day: consecutive local days differ by exactly 1, DST included.
        return Math.floorDiv(ms + zone.getOffset(ms), 86_400_000L).toInt()
    }

    /** Short clock/date text for a row: the time today, otherwise the day-month. */
    fun stamp(ms: Long, now: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault(), locale: Locale = Locale.getDefault()): String {
        val sameDay = dayNumber(ms, zone) == dayNumber(now, zone)
        val f = SimpleDateFormat(if (sameDay) "HH:mm" else "d MMM", locale).apply { timeZone = zone }
        return f.format(Date(ms))
    }
}
