package com.clackpad.ime

import android.app.Application
import dev.aarso.crashrecovery.CrashRecovery

/**
 * Installs crash capture as early as possible. Covers both the config UI (SettingsActivity /
 * game activities) and HorizKeebService (the IME itself, same process — no android:process
 * isolation) since all share one Application. A device-only crash (which CI never sees — CI
 * runs unit tests, never launches the app) is then diagnosable next time Settings opens,
 * instead of the system silently disabling the keyboard with no trace. See
 * [SettingsActivity.onCreate].
 */
class ClackpadApplication : Application() {
    override fun onCreate() {
        CrashRecovery.install(this, appLabel = "Clackpad")
        super.onCreate()
    }
}
