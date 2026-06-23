package com.mdhv.horizkeeb

/**
 * Phase 2 — Shizuku-based system pointer control for DeX / desktop mode.
 *
 * What to add when ready:
 *
 * 1. Gradle dependencies (app/build.gradle.kts):
 *        implementation("dev.rikka.shizuku:api:13.1.5")
 *        implementation("dev.rikka.shizuku:provider:13.1.5")
 *
 * 2. AndroidManifest.xml — add the Shizuku provider:
 *        <provider
 *            android:name="rikka.shizuku.ShizukuProvider"
 *            android:authorities="${applicationId}.shizuku"
 *            android:multiprocess="false"
 *            android:enabled="true"
 *            android:exported="true"
 *            android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />
 *
 * 3. Request INJECT_EVENTS via Shizuku shell before calling moveCursor/performClick.
 *    Use Shizuku.newProcess(arrayOf("sh"), null, null) to run:
 *        pm grant com.mdhv.horizkeeb android.permission.INJECT_EVENTS
 *
 * 4. Inject MotionEvents via IWindowManager or InputManager obtained through
 *    ShizukuBinderWrapper + reflection on the hidden API surface.
 *
 * Reference implementations:
 *   - https://github.com/RikkaApps/Shizuku-API
 *   - android.hardware.input.InputManager#injectInputEvent (hidden)
 */
object ShizukuMouseController {

    private var accX = 0f
    private var accY = 0f

    /** Accumulate and inject relative cursor movement (CSS-pixel deltas from WebView). */
    fun moveCursor(dx: Int, dy: Int) {
        // TODO: scale dx/dy to screen density, accumulate, inject MotionEvent.ACTION_HOVER_MOVE
    }

    /** Inject a primary (left) or secondary (right) button click at current pointer position. */
    fun performClick(secondary: Boolean = false) {
        // TODO: inject MotionEvent.ACTION_DOWN + ACTION_UP at current pointer coords
    }

    /** Call once from HorizKeebService.onCreate or Application.onCreate. */
    fun init() {
        // TODO: Shizuku.addBinderReceivedListenerSticky { ... }
    }
}
