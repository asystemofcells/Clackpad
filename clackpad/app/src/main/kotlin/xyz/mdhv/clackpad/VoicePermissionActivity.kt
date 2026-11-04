package xyz.mdhv.clackpad

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.content.ContextCompat

/**
 * VOICE-PERMISSION TRAMPOLINE (R5 items 7/8) — the only way an
 * [android.inputmethodservice.InputMethodService] can put the OS RECORD_AUDIO
 * dialog on screen. `Service.requestPermissions()` does not exist; only an
 * `Activity` can call it. Before this, [HorizKeebService.beginVoice] hit a
 * dead end when the mic wasn't granted: a Toast pointing at Clackpad Config →
 * Voice, with no way to grant it without leaving the app being typed into
 * (see the R5 voice investigation for the full trace). This Activity is
 * launched from that same dead-end branch instead, so tapping/holding the
 * mic while ungranted now shows the real system permission screen directly.
 *
 * Transparent/translucent, no UI of its own — it exists purely to host the
 * permission dialog and then get out of the way. `excludeFromRecents` +
 * `noHistory` (manifest) keep it out of the task switcher and off the back
 * stack; `exported=false` matches [FarewellActivity]'s precedent for an
 * internal-only activity only ever launched by this app's own IME process.
 *
 * RETRY: deliberately no broadcast/callback plumbing back into
 * [HorizKeebService] — the system permission dialog is modal over the
 * keyboard, so the moment it's dismissed the user is looking at the same mic
 * button and naturally taps/holds it again; `hasMic()` then returns true and
 * `beginVoice()` proceeds normally. Keeps this fix to exactly what item 8
 * asked for (tapping opens the permission screen) without adding IPC for a
 * retry the next tap already gives for free.
 */
class VoicePermissionActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Idempotent: also covers the race where the user granted it (e.g. via
        // system Settings) a moment before this landed.
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            finish()
            return
        }
        requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_CODE)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        // Grant/deny both just finish() — the retry-on-next-tap design above
        // means neither outcome needs any further handling here.
        finish()
    }

    private companion object {
        const val REQ_CODE = 4808 // distinct from SettingsActivity's REQ_MIC (4807)
    }
}
