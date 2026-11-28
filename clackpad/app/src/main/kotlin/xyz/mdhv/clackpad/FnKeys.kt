package xyz.mdhv.clackpad

import android.view.KeyEvent

/**
 * The Fn tab's keys: F1 to F12 plus the navigation and editing keys that terminals and editors want and a phone keyboard
 * lacks. Pure data (Android's [KeyEvent] key codes are plain ints), shared by the tab, the row's flick-up and the tests.
 * Each key is sent as a real key event through the input connection, never as text.
 */
object FnKeys {
    data class Key(val id: String, val label: String, val keyCode: Int)

    val KEYS: List<Key> = listOf(
        Key("esc", "Esc", KeyEvent.KEYCODE_ESCAPE),
        Key("f1", "F1", KeyEvent.KEYCODE_F1), Key("f2", "F2", KeyEvent.KEYCODE_F2), Key("f3", "F3", KeyEvent.KEYCODE_F3),
        Key("f4", "F4", KeyEvent.KEYCODE_F4), Key("f5", "F5", KeyEvent.KEYCODE_F5), Key("f6", "F6", KeyEvent.KEYCODE_F6),
        Key("f7", "F7", KeyEvent.KEYCODE_F7), Key("f8", "F8", KeyEvent.KEYCODE_F8), Key("f9", "F9", KeyEvent.KEYCODE_F9),
        Key("f10", "F10", KeyEvent.KEYCODE_F10), Key("f11", "F11", KeyEvent.KEYCODE_F11), Key("f12", "F12", KeyEvent.KEYCODE_F12),
        Key("tab", "Tab", KeyEvent.KEYCODE_TAB), Key("ins", "Ins", KeyEvent.KEYCODE_INSERT), Key("del", "Del", KeyEvent.KEYCODE_FORWARD_DEL),
        Key("home", "Home", KeyEvent.KEYCODE_MOVE_HOME), Key("end", "End", KeyEvent.KEYCODE_MOVE_END),
        Key("pgup", "PgUp", KeyEvent.KEYCODE_PAGE_UP), Key("pgdn", "PgDn", KeyEvent.KEYCODE_PAGE_DOWN),
    )

    fun byId(id: String): Key? = KEYS.firstOrNull { it.id == id }
}
