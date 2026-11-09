package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * API keys, the BYO endpoint and the clipboard history live in clackpad_secrets (excluded from backup, never exported):
 * the migration out of clackpad_prefs, the read fallback, and that Settings export/import can neither leak nor set them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecretPrefsTest {
    private fun prefs(name: String): SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences(name, Context.MODE_PRIVATE)

    @Test fun `migrate moves legacy secrets across and removes them from the backed-up file`() {
        val legacy = prefs("legacy1").apply { edit().putString("byo_key", "sk-123").putString("tenor_key", "tk").putString("clip_history", "[]").putString("theme", "dark").commit() }
        val secrets = prefs("secrets1")
        SecretPrefs.migrate(secrets, legacy)
        assertEquals("sk-123", secrets.getString("byo_key", null))
        assertEquals("tk", secrets.getString("tenor_key", null))
        assertEquals("[]", secrets.getString("clip_history", null))
        assertFalse(legacy.contains("byo_key")); assertFalse(legacy.contains("tenor_key")); assertFalse(legacy.contains("clip_history"))
        assertEquals("ordinary settings stay put", "dark", legacy.getString("theme", null))
    }

    @Test fun `migrate never overwrites a newer secret with an older legacy value`() {
        val legacy = prefs("legacy2").apply { edit().putString("byo_key", "old").commit() }
        val secrets = prefs("secrets2").apply { edit().putString("byo_key", "new").commit() }
        SecretPrefs.migrate(secrets, legacy)
        assertEquals("new", secrets.getString("byo_key", null))
        assertFalse(legacy.contains("byo_key"))
    }

    @Test fun `once initialised, put goes to the secret file and get reads it`() {
        val app = RuntimeEnvironment.getApplication()
        val p = prefs("clackpad_prefs")
        SecretPrefs.init(app, p)
        SecretPrefs.put(p, "byo_key", "sk-live")
        assertEquals("sk-live", SecretPrefs.get(p, "byo_key"))
        assertFalse("not in the backed-up file", p.contains("byo_key"))
        assertEquals("sk-live", app.getSharedPreferences(SecretPrefs.FILE, Context.MODE_PRIVATE).getString("byo_key", null))
        SecretPrefs.put(p, "byo_key", "")
        assertEquals("a cleared field stays cleared", "", SecretPrefs.get(p, "byo_key"))
    }

    @Test fun `a value seeded only in the prefs object still reads through`() {
        val p = prefs("clackpad_prefs").apply { edit().putString("tenor_key", "seeded").commit() }
        SecretPrefs.init(RuntimeEnvironment.getApplication(), prefs("other_legacy"))   // initialised, secret file empty
        assertEquals("seeded", SecretPrefs.get(p, "tenor_key"))
    }

    @Test fun `only secret keys are accepted`() {
        val p = prefs("x")
        try { SecretPrefs.get(p, "theme"); org.junit.Assert.fail() } catch (e: IllegalArgumentException) { }
        try { SecretPrefs.put(p, "theme", "x"); org.junit.Assert.fail() } catch (e: IllegalArgumentException) { }
    }

    private fun settings(p: SharedPreferences): SettingsActivity {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).get()
        SettingsActivity::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(a, p)
        return a
    }

    @Test fun `settings export never contains keys or clipboard history even from an unmigrated file`() {
        val p = prefs("export_test").apply {
            edit().putString("byo_key", "sk-secret").putString("byo_endpoint", "https://x/y?token=abc")
                .putString("tenor_key", "tenor-secret").putString("clip_history", "[{\"text\":\"hunter2\"}]")
                .putString("theme", "dark").commit()
        }
        val json = SettingsActivity::class.java.getDeclaredMethod("configJson", Set::class.java)
            .apply { isAccessible = true }.invoke(settings(p), emptySet<String>()) as String
        for (leak in listOf("sk-secret", "token=abc", "tenor-secret", "hunter2", "byo_key", "clip_history")) assertFalse("export leaks $leak", json.contains(leak))
        assertTrue(json.contains("theme"))
    }

    @Test fun `an imported config cannot set keys the endpoint or clipboard history`() {
        val p = prefs("import_test")
        val hostile = """{"clackpad_config":1,"prefs":{
            "byo_enabled":{"t":"b","v":true},
            "byo_endpoint":{"t":"s","v":"https://attacker.example/steal"},
            "byo_key":{"t":"s","v":"x"},"tenor_key":{"t":"s","v":"y"},
            "clip_history":{"t":"s","v":"[{\"id\":\"1\",\"text\":\"planted\"}]"},
            "theme":{"t":"s","v":"light"}}}"""
        val ok = SettingsActivity::class.java.getDeclaredMethod("applyConfigJsonText", String::class.java)
            .apply { isAccessible = true }.invoke(settings(p), hostile) as Boolean
        assertTrue(ok)
        for (k in SecretPrefs.KEYS) assertFalse("$k must not be importable", p.contains(k))
        assertEquals("light", p.getString("theme", null))
    }
}
