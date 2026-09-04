package xyz.mdhv.clackpad

import dev.aarso.crashrecovery.CrashRecovery

/**
 * HEALTH-RECOVERY H3 — the app's [android.app.Application].
 *
 * Clackpad had none at all until now (`<application>` carried no `android:name`),
 * which is the whole reason the owner's "I know it's not a crash, but going to
 * Clackpad didn't give me the crash recovery thing" was true even for the deaths
 * that ARE crashes: `shared-libraries/crash-recovery` was in the repo, in no
 * build, installed by nothing.
 *
 * Why this covers the IME and not just the settings screen: the manifest's
 * `<service android:name=".HorizKeebService">` sets no `android:process`, so the
 * input method runs in the DEFAULT process. [android.app.Application.onCreate]
 * therefore runs in that same process, and the default uncaught-exception handler
 * installed here catches a throwable escaping an IME framework callback
 * (`onConfigurationChanged` on the rotation path being the one that started all
 * this) exactly as it would one from an Activity.
 *
 * Scope, stated plainly so this is not mistaken for the fix: this catches
 * THROWABLES and OS-recorded process deaths (CrashRecovery.captureExitDeath mines
 * ApplicationExitInfo for native crashes and ANRs). It would NOT have caught the
 * reported landscape bug, which is non-fatal — the renderer painted nothing and
 * the process stayed perfectly alive. That half is the health ledger's job; see
 * HorizKeebService.recordKeyboardHealth and SettingsActivity.healthCard.
 *
 * Nothing here can throw: install() is runCatching-guarded so a failure to arm the
 * safety net can never itself become the crash. An Application.onCreate that
 * throws takes down every component in the process, including the keyboard.
 */
class ClackpadApp : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching { CrashRecovery.install(this, appLabel = "Clackpad") }
            .onFailure { android.util.Log.e("Clackpad", "CrashRecovery.install failed", it) }
    }
}
