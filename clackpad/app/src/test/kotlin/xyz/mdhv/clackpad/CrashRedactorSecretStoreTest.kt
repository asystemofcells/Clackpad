package xyz.mdhv.clackpad

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Round 30 cross-lane guard: the API keys moved out of `clackpad_prefs` into `clackpad_secrets` ([SecretPrefs]), so the
 * crash sanitizer has to read that file too, or a key that sits only there would reach a report verbatim.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashRedactorSecretStoreTest {
    private val key = "zzcustom-secret-value-0042"

    @Test fun `a key that lives only in the secret store is removed from a crash report`() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences(SecretPrefs.FILE, Context.MODE_PRIVATE).edit().putString("byo_key", key).commit()
        ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().remove("byo_key").commit()
        val out = CrashRedactor.sanitizer(ctx)("java.lang.IllegalStateException: bad credential $key at host")
        assertFalse(out, out.contains(key))
        assertTrue(out, out.contains(CrashRedactor.MASK))
    }

    @Test fun `a legacy copy still in clackpad_prefs is removed too`() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().putString("tenor_key", key).commit()
        val out = CrashRedactor.sanitizer(ctx)("failed with $key")
        assertFalse(out, out.contains(key))
    }
}
