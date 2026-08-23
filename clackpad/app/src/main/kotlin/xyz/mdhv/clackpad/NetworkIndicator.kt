package xyz.mdhv.clackpad

/**
 * CLACKPAD_BUILD_PLAN.md P2.5 (second half) — Kotlin -> JS push for the
 * small on-keyboard network-activity dot (`window.setNetworkActive(on)` in
 * `keyboard.html`; see `docs/BRIDGE.md`'s "Kotlin -> JS pushes" table).
 *
 * Lit ONLY while one of the four real, teammate-audited egress paths from
 * P2.5a (see `NetworkAudit.kt`'s kdoc for the authoritative list) is
 * actively in flight:
 *   - `RemoteAi.chat`'s BYO-AI HTTP request
 *   - `SettingsActivity.downloadModel`'s `DownloadManager` fetch
 *   - `AiEngine`'s ML Kit GenAI on-device feature download
 *   - `InkRecognizer`'s ML Kit Digital Ink model download
 * Never lit for on-device-only AI inference, glide/dictation/translation, or
 * normal typing — none of those call [start].
 *
 * Decoupled from `HorizKeebService` (whose docked `WebView` is the actual
 * push target) via a tiny attach/detach + reference-counted on/off, because
 * three of the four call sites above never hold a `HorizKeebService`
 * instance: `RemoteAi.chat` and `SettingsActivity.downloadModel` receive
 * whatever plain [android.content.Context] their caller passed (sometimes
 * literally `SettingsActivity`, a different Android component from the IME
 * service), and `AiEngine` only keeps an application [android.content.Context].
 * [HorizKeebService.onCreate] calls [attach] once with a small callback that
 * performs the actual `jsCall("setNetworkActive", …)` push (the same
 * `evaluateJavascript` mechanism `setPrivateMode` uses); `onDestroy` calls
 * [detach]. Any [start]/[stop] that happens while nothing is attached — e.g.
 * a model download kicked off from Settings while the keyboard isn't
 * currently shown, or after the IME has been torn down — is a harmless
 * no-op: there is no WebView to light up, and the reference count still
 * updates correctly for whenever a WebView does attach.
 *
 * Reference-counted rather than a plain boolean so two overlapping egress
 * calls (e.g. a BYO-AI request still in flight when a one-time model
 * download also kicks off) don't let the first call's completion turn the
 * indicator off while the second is still running.
 */
object NetworkIndicator {
    @Volatile private var push: ((Boolean) -> Unit)? = null
    private var count = 0

    /** Called once by `HorizKeebService.onCreate`. */
    fun attach(pushFn: (Boolean) -> Unit) {
        push = pushFn
    }

    /** Called by `HorizKeebService.onDestroy` — stops pushing into a dead WebView. */
    fun detach() {
        push = null
    }

    /**
     * Call immediately BEFORE a real network operation starts. Every caller
     * MUST pair this with a matching [stop] via try/finally or the
     * operation's own completion/error callback (never a "success only"
     * callback) so the indicator can never get stuck lit.
     */
    @Synchronized
    fun start() {
        count++
        if (count == 1) push?.invoke(true)
    }

    /**
     * Call the moment the operation completes OR errors. Safe to call more
     * times than [start] was called (e.g. a defensive [stop] on a path that
     * may or may not have actually started) — the count never goes
     * negative and never re-lights the indicator on a spurious extra call.
     */
    @Synchronized
    fun stop() {
        if (count == 0) return
        count--
        if (count == 0) push?.invoke(false)
    }
}
