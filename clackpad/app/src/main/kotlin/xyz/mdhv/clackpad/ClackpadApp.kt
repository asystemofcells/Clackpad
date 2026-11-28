package xyz.mdhv.clackpad

import com.asystemofcells.crashrecovery.CrashRecovery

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
 * POST-MORTEM P1 — and it would not have caught the death the owner hit either.
 * CrashRecovery.captureExitDeath accepts REASON_CRASH_NATIVE, REASON_ANR and
 * REASON_CRASH only; it says so in its own kdoc, and ignoring background
 * low-memory kills is the right default for a generic app. An IME is not a
 * generic app: it hosts a WebView plus a renderer process, which makes it a fat
 * target for the low-memory killer, and REASON_LOW_MEMORY / REASON_SIGNALED
 * carries no throwable for the handler above to see. That death produced exactly
 * what was reported — the keyboard gone, the recovery screen absent, the health
 * card silent. [KeyboardPostMortem.recordPreviousDeath] is the third leg: it runs
 * here, on the next process start, and turns such a death into the same
 * `kb_health_*` record the Settings card already knows how to read.
 *
 * Nothing here can throw: every call is runCatching-guarded so a failure to arm
 * the safety net can never itself become the crash. An Application.onCreate that
 * throws takes down every component in the process, including the keyboard.
 */
class ClackpadApp : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        // ROUND 30: the sanitizer redacts keys, folders, paths and quoted text BEFORE a report is written (see
        // CrashRedactor); the context wrapper gives the recovery screen the in-app language below Android 13.
        runCatching {
            CrashRecovery.install(this, appLabel = "Clackpad", sanitizer = CrashRedactor.sanitizer(this), contextWrapper = AppLocale::wrap)
        }.onFailure { android.util.Log.e("Clackpad", "CrashRecovery.install failed", it) }
        // API keys live in their own preferences file (see SecretPrefs); this moves any legacy value out of clackpad_prefs.
        runCatching { SecretPrefs.init(this, getSharedPreferences("clackpad_prefs", MODE_PRIVATE)) }
            .onFailure { android.util.Log.e("Clackpad", "SecretPrefs.init failed", it) }
        // A value of the wrong type (a restored backup, an import) would make getInt/getBoolean throw on the keyboard's
        // first read; drop those before any component reads a pref.
        runCatching { PrefSanitizer.sanitize(getSharedPreferences("clackpad_prefs", MODE_PRIVATE)) }
        // Chained in front of the module's handler: marks a crash that came from an extension or a theme, so the NEXT
        // start can switch that one off (see CrashAttribution). A marker-file check and a directory listing of names
        // are the whole cost of the two calls below on an ordinary start.
        runCatching { CrashAttribution.install(this) }
            .onFailure { android.util.Log.e("Clackpad", "CrashAttribution.install failed", it) }
        runCatching { CrashAttribution.applyPending(this) }
            .onFailure { android.util.Log.e("Clackpad", "applying a crash attribution failed", it) }
        runCatching { SafeMode.applyIfLooping(this) }
            .onFailure { android.util.Log.e("Clackpad", "crash-loop guard failed", it) }
        // POST-MORTEM P1 — before anything else can run, ask the OS what killed us
        // last time. Cheap: with no liveness stamp (the ordinary case) it returns
        // after a single prefs read, without touching ActivityManager at all.
        // Synchronous on purpose — SettingsActivity builds its health card during
        // this same launch, and the whole point is that the user who opens the app
        // after a death finds the explanation already there.
        runCatching { KeyboardPostMortem.recordPreviousDeath(this) }
            .onFailure { android.util.Log.e("Clackpad", "post-mortem recording failed", it) }
    }
}
