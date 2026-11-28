package xyz.mdhv.clackpad

import android.app.LocaleManager
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Android 13+: the choice goes through LocaleManager (so the system "App languages" screen agrees) and the pref mirrors it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InterfaceLanguageApi33Test {
    @Test fun `set writes LocaleManager and the pref, and system changes flow back`() {
        val app = RuntimeEnvironment.getApplication()
        AppLocale.set(app, "hi")
        val lm = app.getSystemService(LocaleManager::class.java)
        assertEquals("hi", lm.applicationLocales[0].language)
        assertEquals("hi", AppLocale.chosen(app))
        // changed from the system screen
        lm.applicationLocales = android.os.LocaleList.forLanguageTags("de")
        AppLocale.wrap(app)
        assertEquals("de", AppLocale.chosen(app))
        AppLocale.set(app, "")
        assertTrue(lm.applicationLocales.isEmpty)
        assertEquals("", app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).getString(AppLocale.KEY, "x"))
    }
}
