package xyz.mdhv.clackpad

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Not exported. Redraws every Clackpad widget when the boundary alarm fires
 * (midnight or the next card falling due, see [ClackpadWidgets.scheduleBoundary])
 * and when the clock, time zone or language changes, since all three move what
 * the widgets print (the day's word, "due" vs "coming up", day names, times).
 * The system may deliver those three to a non-exported receiver; nothing else
 * outside the app can reach it. Any other action is ignored.
 */
class WidgetRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ClackpadWidgets.ACTION_REFRESH,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_LOCALE_CHANGED -> ClackpadWidgets.refreshAll(context)
        }
    }
}
