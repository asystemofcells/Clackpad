package xyz.mdhv.clackpad

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Icon
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.inline.InlinePresentationSpec
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import org.json.JSONArray
import org.json.JSONObject

/** P5.1 — result of scanning outward from the cursor for a line/paragraph
 *  boundary (single '\n' for [HorizKeebService.AndroidBridge]'s `lineBounds`,
 *  blank-line "\n\n" for its `paragraphBounds`). File-private top-level class
 *  rather than nested inside `AndroidBridge` — Kotlin doesn't allow a class
 *  declaration nested inside an `inner class`.
 *  [toStart]/[toEnd]: characters from the cursor back to the boundary before
 *  it / forward to the boundary after it (or to the edge of the scan window,
 *  see [sawStart]/[sawEnd]).
 *  [foundStart]/[foundEnd]: true if an actual boundary marker was found in
 *  that direction (as opposed to just running out of scanned text).
 *  [sawStart]/[sawEnd]: true if [toStart]/[toEnd] is DEFINITELY correct — a
 *  marker was found, OR the scan window came back shorter than the scan
 *  limit (meaning we saw all the way to the real field start/end). False
 *  means the line/paragraph is longer than the scan limit in that direction
 *  and the value is only the scan window's own edge, not a guaranteed
 *  correct boundary. */
private data class BoundScan(
    val toStart: Int, val toEnd: Int,
    val foundStart: Boolean, val foundEnd: Boolean,
    val sawStart: Boolean, val sawEnd: Boolean
)

class HorizKeebService : InputMethodService() {

    private val handler = Handler(Looper.getMainLooper())

    /**
     * Run [block] on the main looper, guarded.
     *
     * FIX-CRASHES F8b — the @JavascriptInterface methods in [AndroidBridge] run on
     * the WebView's JavaBridge thread and do almost nothing there: they hand the
     * real work (InputConnection calls, view/window work, prefs) to the main looper
     * and return. Wrapping only the bridge METHOD therefore guards almost nothing —
     * the wrapper has already returned by the time the posted lambda runs, and a
     * throw inside that lambda is an uncaught exception on the main looper, which
     * kills the IME process exactly as before. The guard has to live INSIDE the
     * post, so this is what the bridge posts through.
     *
     * [what] labels the task so logcat names the culprit — the bridge method's own
     * name at the 49 [AndroidBridge] sites, a "where:what" label at the handful of
     * NON-bridge main-looper posts that also go through here (the input-view attach
     * geometry re-assert, the float bar's Dock button, the perpetual-keyboard
     * re-assert). Those are not bridge calls, but they are the same hazard: an
     * uncaught throw on the main looper is process death for the IME. The lambda's
     * implicit return label is `post`, matching the `handler.post` this replaced, so
     * the existing `return@post` early-outs keep working unchanged.
     *
     * Degradation is deliberate and per-task: one failed key/gesture/re-assert is
     * dropped and logged, the keyboard stays on screen and stays typeable. That is
     * strictly better than the alternative on this path, which is process death
     * mid-sentence in whatever app the user was typing into.
     *
     * NOT everything on the main looper comes through here. A Runnable the
     * framework re-posts (the joystick auto-repeat, [recoverySweep]) is posted by
     * identity so it can be removeCallbacks'd, and carries its own guard at its
     * definition instead.
     */
    private fun post(what: String, block: () -> Unit) {
        handler.post {
            try {
                block()
            } catch (t: Throwable) {
                android.util.Log.e("Clackpad", "main-looper task '$what' failed", t)
            }
        }
    }

    private val windowManager by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }

    // Overlay strip windows used for the full-height landscape layout.
    private var leftStrip: WebView? = null
    private var rightStrip: WebView? = null
    /** The docked portrait/landscape keyboard WebView — target for async JS pushes. */
    private var mainView: WebView? = null
    private var overlayShown = false

    // ──────────────────────────────────────────────
    // P1.1 — renderer-crash recovery / P1.3 — WebView pre-warm.
    // ──────────────────────────────────────────────
    /** Genuine renderer CRASHES (detail.didCrash() == true) handled this IME
     *  instance. 1st/2nd: rebuild the WebView in place. 3rd+: drop into the P1.2
     *  fallback keyboard — see the guard at the top of [populateInputView].
     *
     *  FIX-CRASHES F5 — this used to count every onRenderProcessGone, including
     *  didCrash() == false, which means "the OS reclaimed the renderer's memory".
     *  That is a NORMAL event for a backgrounded IME, not a fault: three of them
     *  across days permanently stranded the user on the recovery keyboard and
     *  silently killed float mode, with nothing on screen explaining why. It is
     *  also no longer a lifetime latch — only crashes clustered within
     *  [RENDERER_CRASH_WINDOW_MS] of each other indicate a genuinely broken
     *  renderer, so an isolated crash ages out instead of accumulating forever.
     *  Read it through [rendererCrashStrikes], never directly: the ageing has to
     *  happen on READ, because at the cap there is no WebView left to crash and
     *  therefore nothing that would ever reach the write-side reset.
     *
     *  @Volatile because [rendererCrashStrikes] is reached from the WebView's
     *  JavaBridge thread (setFloatMode -> floatBlockReason) as well as the main
     *  thread, and every WRITE below happens on the main thread. Volatile is
     *  sufficient precisely because the cross-thread access is now read-only —
     *  see [rendererCrashStrikes]. */
    @Volatile private var rendererCrashSessionCount = 0

    /** elapsed-time stamp of the last counted crash, for the ageing window above.
     *  @Volatile for the same reason as [rendererCrashSessionCount]. */
    @Volatile private var lastRendererCrashMs = 0L

    /**
     * [rendererCrashSessionCount], aged out first — the ONLY thing that should
     * read the counter to make a decision.
     *
     * PURE: it computes the aged value and writes NOTHING. That is load-bearing,
     * not stylistic. [floatBlockReason] calls it, and [floatBlockReason] runs
     * SYNCHRONOUSLY ON THE JAVABRIDGE THREAD (that is the whole reason
     * [AndroidBridge.setFloatMode] returns a String instead of posting). An
     * earlier version of this function reset the counter here, which turned a
     * read-only cross-thread access into a read-modify-write racing the main
     * thread's `rendererCrashSessionCount++` in [handleRendererGone] — the same
     * main-thread/JavaBridge-thread hazard F8a fixed for clipHistory. A lost
     * increment would stop the 3-strike cap latching and leave the IME rebuilding
     * a renderer that keeps dying. The physical reset is main-thread-only, in
     * [ageOutRendererCrashStrikes].
     *
     * FIX-CRASHES F5 — the ageing used to live solely inside
     * [handleRendererGone], which made the "ages out" claim above false at
     * exactly the point it mattered: once the count hits 3, [populateInputView]
     * returns early into the fallback and mainView is left null, so no WebView
     * exists, [handleRendererGone] can never fire again, and the counter could
     * never age. Three crashes clustered in ten minutes then stranded the user on
     * the recovery keyboard for the whole life of the IME process — which for an
     * IME is effectively forever. Ageing on READ makes the cap what it always
     * claimed to be: a burst detector, not a lifetime latch.
     */
    private fun rendererCrashStrikes(): Int {
        val n = rendererCrashSessionCount
        if (n > 0 &&
            android.os.SystemClock.elapsedRealtime() - lastRendererCrashMs > RENDERER_CRASH_WINDOW_MS) return 0
        return n
    }

    /**
     * Physically clear an aged-out crash burst, and say so in logcat.
     *
     * MAIN THREAD ONLY — it writes [rendererCrashSessionCount], which is also
     * written by [handleRendererGone] on the main thread. Called from
     * [populateInputView], i.e. exactly when the decision the counter gates is
     * about to be re-taken, so the log line lands next to the retry it explains.
     * Purely cosmetic for behaviour: [rendererCrashStrikes] already reports the
     * aged value whether or not this has run.
     */
    private fun ageOutRendererCrashStrikes() {
        val n = rendererCrashSessionCount
        if (n > 0 &&
            android.os.SystemClock.elapsedRealtime() - lastRendererCrashMs > RENDERER_CRASH_WINDOW_MS) {
            android.util.Log.i("Clackpad",
                "renderer crash count ($n) aged out; retrying the WebView keyboard")
            rendererCrashSessionCount = 0
        }
    }

    /**
     * HEALTH-RECOVERY H4b — one-shot: did Settings ask for a keyboard reset since
     * we last looked?
     *
     * The health card's "Reset keyboard" button has to clear the renderer-crash
     * burst, and that burst lives in THIS process's memory, so a pref is the only
     * channel Settings has to reach it. Consuming (clearing the pref) rather than
     * watermarking is deliberate: a reset can never be replayed, and there is no
     * cross-process state to drift.
     *
     * Main thread only, for the same reason as [ageOutRendererCrashStrikes] — it
     * writes [rendererCrashSessionCount]. Never throws.
     */
    private fun consumeKeyboardResetRequest() {
        runCatching {
            val p = prefs()
            val asked = runCatching { p.getLong("keyboard_reset_requested_ms", 0L) }.getOrDefault(0L)
            if (asked != 0L) {
                p.edit().remove("keyboard_reset_requested_ms").apply()
                android.util.Log.i("Clackpad",
                    "keyboard reset requested from Settings; clearing renderer crash count")
                rendererCrashSessionCount = 0
                lastRendererCrashMs = 0L
            }
        }.onFailure { android.util.Log.w("Clackpad", "consumeKeyboardResetRequest failed", it) }
    }

    /** OS memory reclaims of the renderer. Diagnostic only — never gates behaviour. */
    private var rendererOomKillCount = 0

    /** HEALTH-RECOVERY H4b — at most ONE health toast per IME instance, whatever
     *  else goes wrong. Never reset; the budget is per-process on purpose. */
    private var healthToastShownThisSession = false

    /** A single pre-built, not-yet-attached spare WebView (never a pool — at
     *  most one instance at a time) so the next real keyboard build can skip
     *  process spin-up + library load. Consumed (and nulled) the moment
     *  [obtainKeyboardWebView] hands it out; torn down in [onDestroy] if it
     *  was never consumed. */
    private var warmWebView: WebView? = null
    private var warmWebViewMode: String? = null
    private var warmWebViewSide: String? = null
    private var warmWebViewOpaque: Boolean = false

    // Joystick key-repeat state
    private var joyRepeat: Runnable? = null
    private var currentJoyDir = ""

    // The IME's input view is a stable container we repopulate on rotation.
    private var rootContainer: FrameLayout? = null

    // ──────────────────────────────────────────────
    // P8 — floating keyboard mode.
    //
    // The floating keyboard is NOT a second window. It is a repositionable
    // child view inside the IME's own (framework-owned) TYPE_INPUT_METHOD
    // window, which we grow to full display height for the duration of the
    // float session; [onComputeInsets] then publishes a zero-height content
    // inset plus a TOUCHABLE_INSETS_REGION equal to the float frame, so the
    // host app neither resizes nor swallows-vs-loses touches outside it.
    //
    // Deliberately NOT a TYPE_APPLICATION_OVERLAY window (which is what
    // ARCHITECTURE_NOTES §11.3 originally sketched): that needs
    // SYSTEM_ALERT_WINDOW, is defeated by Window.setHideOverlayWindows(), and
    // — worst — makes every host-app view with filterTouchesWhenObscured
    // (banking/payment/MDM/password apps) silently drop ALL touches while the
    // keyboard overlaps it. See docs/ARCHITECTURE_NOTES.md §11.3 for the full
    // adjudication. The invariant that makes this cheap: the floating WebView
    // *is* [mainView], still at ?mode=port, so every Kotlin→JS push site
    // ([jsCall], [pushConfig], [pushFieldAction], onUpdateSelection) and the
    // renderer-crash `wasMain` branch keep working untouched.
    // ──────────────────────────────────────────────
    /** Positioned child of [rootContainer] holding the chrome bar + [mainView]
     *  while floating. Non-null iff [floatActive]. */
    private var floatFrame: FrameLayout? = null
    private var floatChrome: FloatChromeView? = null
    /** RUNTIME truth (what is actually built right now), NOT the pref — read by
     *  [onComputeInsets], [relayoutDockedHeight] and [applyWindowGeometry].
     *  [floatWanted] is the pref-plus-policy question; these two can disagree
     *  for one show cycle, which is exactly what the rebuild gate in
     *  [onStartInputView] keys off. */
    private var floatActive = false
    /** Companion to [builtLandscape] so the [onStartInputView] rebuild gate
     *  notices a float-mode change (there is no SharedPreferences change
     *  listener in this service — settings land at the next field focus). */
    private var builtFloat: Boolean? = null
    /** 0 small · 1 medium · 2 large — index into [FLOAT_PRESETS]. */
    private var floatPreset = 2
    /** Position as a fraction (0..1) of the free travel inside the container. */
    private var floatXFrac = 0.5f
    private var floatYFrac = 1.0f
    /** Settled usable container height in px; 0 = not measured yet. */
    private var floatWindowPx = 0
    /** Unclamped virtual drag position so dragging into an edge and back out
     *  doesn't silently eat travel. */
    private var dragVx = 0
    private var dragVy = 0
    /** Consecutive failed float builds; 3 force-disables the pref (self-heal). */
    private var floatFailCount = 0
    /** Preallocated — [onComputeInsets] runs on EVERY traversal of a window
     *  containing a 60fps WebView, so it must not allocate. */
    private val insetsLoc = IntArray(2)

    // Input mode detected from the focused field's inputType.
    private var currentInputMode = "letters"
    private var currentCodeMode = false
    /** [NativeKeyboardView.setInputMode]'s adaptive-row mode string
     *  ("numeric"/"code"/"letters"), recomputed every field focus by
     *  [computeAdaptiveInputMode] — see that function's own doc. Unlike
     *  [currentInputMode] (frozen at "letters" — the numpad-layout switch
     *  this was for was removed), this actually varies per field: it only
     *  ever feeds the native adaptive punctuation row, never the letters/
     *  numpad layout choice. */
    private var currentAdaptiveMode = "letters"
    // Perpetual keyboard-on (R54-2): set only by the user's own manual collapse
    // (AndroidBridge.hideKeyboard), cleared on the next field focus. Lets
    // onFinishInputView/onWindowHidden tell "the user dismissed us" apart from
    // an incidental system-driven hide it should re-assert itself against.
    private var userCollapsedKeyboard = false

    /**
     * P2.1 — true when the currently focused field is privacy-sensitive: a
     * password field (text or numeric), a field whose host app requested no
     * personalized learning (Chrome/Firefox incognito set this), or an app
     * the user force-marked "incognito" via Settings → Privacy (P2.4, see
     * [AppPrivacyRules.isForceIncognitoApp]). Recomputed on every
     * [onStartInputView] (i.e. every field focus). Bridge methods that read
     * field text or start voice dictation MUST check this synchronously and
     * no-op when true — this is the actual security boundary, not JS's own
     * (best-effort) gating. A teammate's P2.2 task also reads this from the
     * clipboard-capture listener.
     */
    private var currentPrivateMode = false
    /** Round 20 — the focused field takes an e-mail address, a web address or a search filter
     *  ([isRawTextInputType]): the typing engine leaves what is typed there exactly as typed, so the "Fix typos"
     *  chip is never offered there (and a tap would not capitalise a search box's lower-case query). */
    private var currentRawTextField = false
    /** Round 20 — what the focused field asks to auto-capitalise ([computeFieldCapsRequest]; 0 = none, a search
     *  box or any field whose app set no cap flag). Gates the sentence-capital rule of the "Fix typos" pass. */
    private var currentCapsRequest = FieldCaps.DEFAULT
    /** item5-x1's learning gate for the FOCUSED field, refreshed once per
     *  field start alongside [currentPrivateMode] — see [isNeverLearnField]. */
    private var currentNeverLearnField = false
    /** Round 22 fix-up — the focused field is never-learn ONLY because its app set `TYPE_TEXT_FLAG_NO_SUGGESTIONS` (a launcher's
     *  "Search apps" box): not a password, not incognito, not an app the user marked never-learn ([isNoSuggestionsOnlyField]).
     *  The typing engine learns nothing and looks nothing up there, but still restores a contraction (`im` -> `I’m`). */
    private var currentNoSuggestionsOnlyField = false

    /**
     * P4.1 — true while a screen reader / touch-exploration service (TalkBack or
     * equivalent) is active. Unlike [currentPrivateMode] this is NOT per-field —
     * it's system-wide accessibility state, so it's recomputed from
     * [AccessibilityManager] itself (not derived from an [EditorInfo]) and can
     * change at any time while the keyboard is showing (the user can toggle
     * TalkBack from Settings/quick-settings without dismissing the field), which
     * is why [accessibilityStateListener]/[touchExplorationStateListener] below
     * keep it live rather than only checking once in [onCreate]. Pushed to JS via
     * `window.setScreenReader(on)` — see the dedicated push in [pushScreenReader]
     * and its mirrors of [jsCall]("setPrivateMode", …)'s exact call sites
     * (onCreate initial push, onStartInputView, and onPageFinished's load-race
     * re-push). JS uses it to gate the long-press (400ms-ish) and alt-glyph
     * gestures off while touch exploration is active, since those conflict with
     * TalkBack's own explore-by-touch/lift-to-type model — see keyboard.html's
     * `SCREEN_READER` flag.
     */
    private var currentScreenReader = false
    private val accessibilityManager: AccessibilityManager by lazy {
        getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    }
    private val accessibilityStateListener =
        AccessibilityManager.AccessibilityStateChangeListener { pushScreenReader() }
    private val touchExplorationStateListener =
        AccessibilityManager.TouchExplorationStateChangeListener { pushScreenReader() }

    /** [AccessibilityManager.isEnabled] alone can be true with touch exploration
     *  off (e.g. a Braille/switch-access-only service) — that isn't the
     *  drag-to-explore interaction model P4.1 targets, so both flags are
     *  required, matching the plan's "isEnabled + isTouchExplorationEnabled". */
    private fun computeScreenReaderActive(): Boolean =
        accessibilityManager.isEnabled && accessibilityManager.isTouchExplorationEnabled

    /** Recompute + push `window.setScreenReader(on)` to the live WebView. Safe to
     *  call anytime (listener callbacks, lifecycle points, or a fresh page load);
     *  no-ops silently via [jsCall]'s `typeof` guard if the page hasn't finished
     *  loading yet. */
    private fun pushScreenReader() {
        currentScreenReader = computeScreenReaderActive()
        jsCall("setScreenReader", currentScreenReader.toString())
        // item7-c(3): native mirror of the JS push above — see
        // NativeTrackpad.screenReaderOn's own doc for why the native engine
        // needs this pushed rather than read from prefs.
        nativeView?.setScreenReader(currentScreenReader)
        nativeLandscapeView?.setScreenReader(currentScreenReader)
    }

    /**
     * P4.2 — true while the OS-level "Remove animations" accessibility setting is
     * on. Recon finding: CLACKPAD_BUILD_PLAN.md's P4.2 text asserted this was
     * "already honoured — confirm"; it was NOT. The only existing signal was a
     * `@media(prefers-reduced-motion:reduce)` CSS block in keyboard.html that (a)
     * depends on this WebView's Chromium build actually mapping the OS setting to
     * that media feature, which isn't guaranteed across OEM WebView versions, and
     * (b) even where it fires, only killed key-press `transition`s plus two minor
     * pulses — NOT the board-lighting glyph shimmer/hue-cycle, the trackball's
     * lively hue-cycle, the spacebar-adjacent CAPS/battery underglow pulse (set via
     * inline `style.animation`, which no stylesheet media query can ever override),
     * the chin's rotating-tip flash, or the glide-trail draw calls (plain JS, not
     * CSS at all). This flag is the authoritative native-side replacement: read
     * directly from Settings.Global (both scales the system "Remove animations"
     * toggle is documented to zero), watched live via [reducedMotionObserver] the
     * same way [accessibilityStateListener] keeps the screen-reader flag live, and
     * pushed to JS as `window.setReducedMotion(on)` — same mechanism as
     * `setScreenReader`/`setPrivateMode` (onCreate initial push, onStartInputView,
     * onPageFinished re-push). JS combines it with the manual `reduced_motion`
     * Settings toggle (plain [CFG] key, see buildConfigJson) — either one being on
     * silences the affected animation paths; see keyboard.html's `motionReduced()`.
     */
    private var currentReducedMotion = false
    private val reducedMotionObserver = object : android.database.ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) { pushReducedMotion() }
    }
    /** P7.4 — Android's system Battery Saver toggling on/off mid-session (no field
     *  refocus needed), same live-update shape as [reducedMotionObserver] above.
     *  Registered in [onCreate], unregistered in [onDestroy]. */
    private val powerSaveReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { pushReducedMotion() }
    }
    private val powerManager by lazy { getSystemService(Context.POWER_SERVICE) as PowerManager }

    /** Settings.Global.ANIMATOR_DURATION_SCALE / TRANSITION_ANIMATION_SCALE are the
     *  two scales Android's Accessibility ▸ "Remove animations" toggle zeroes
     *  together (WINDOW_ANIMATION_SCALE too, but that one governs window-manager
     *  transitions we don't render, so it's not read here). Either being 0 is
     *  treated as "reduce motion" — a developer manually zeroing just one of them
     *  via Developer Options (rather than the accessibility toggle) is a reasonable
     *  signal too, and erring toward silencing more often than missing a real
     *  reduce-motion user is the safer default for a vestibular-safety feature.
     *
     *  P7.4 — ALSO true while the OS is in Battery Saver (`PowerManager.
     *  isPowerSaveMode()`), unless the user has explicitly opted out via the new
     *  Settings ▸ Keys ▸ Accessibility ▸ "Auto-reduce motion in Battery Saver"
     *  toggle (`auto_battery_reduced_motion` pref, default true). This is
     *  deliberately reusing the EXISTING reduced-motion plumbing end-to-end
     *  (this same function → [pushReducedMotion] → `window.setReducedMotion` →
     *  keyboard.html's `motionReduced()`) rather than inventing a second "lite
     *  mode" concept — Battery Saver is just a second, automatic trigger for the
     *  animation-silencing path P4.2 already built (board-lighting glow/shimmer,
     *  trackball hue-cycle, glide trail, chin tip flash, spacebar/CAPS underglow
     *  pulse). The plan's own framing for this item was "detect Android's system
     *  power-save state and automatically apply the existing reduced-motion path
     *  — do not build a second mechanism," which this satisfies directly. */
    private fun computeReducedMotionActive(): Boolean = try {
        val a11yOff =
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
                Settings.Global.getFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) == 0f
        val autoBatterySave = prefs().getBoolean("auto_battery_reduced_motion", true) &&
            runCatching { powerManager.isPowerSaveMode }.getOrDefault(false)
        a11yOff || autoBatterySave
    } catch (e: Exception) { false }

    /** Recompute + push `window.setReducedMotion(on)` to the live WebView. Mirrors
     *  [pushScreenReader] exactly — safe to call anytime, no-ops silently if the
     *  page hasn't finished loading yet. */
    private fun pushReducedMotion() {
        currentReducedMotion = computeReducedMotionActive()
        jsCall("setReducedMotion", currentReducedMotion.toString())
    }

    // Orientation the docked WebView was last built for — so we only rebuild on a
    // real flip, not on every input restart (which would reload & flash).
    private var builtLandscape: Boolean? = null
    // Timestamp of the last text edit WE made (commit/delete) so onUpdateSelection
    // can tell our own typing apart from a user moving the caret.
    @Volatile private var lastSelfEditMs = 0L
    // R10-1/5 — a bare timestamp can't tell "the framework echoing back OUR
    // OWN edit" apart from "a genuinely separate external caret move that
    // happens to land inside the same grace window" — the report this widens
    // round-8/item4's stale-candidate clear for: finish typing a FULLY typed
    // word (not only a half-typed one, which round-8 already covered), then
    // immediately tap elsewhere or press a hardware arrow key. Both that
    // edit's own echo AND the unrelated external move's onUpdateSelection
    // call land inside the old 250ms window below, so a bare time check
    // swallowed the external one too, leaving the just-abandoned word's
    // candidates on screen. Set by every self-driven edit cheap/knowable to
    // predict here — [nativeListener]'s own onChar/onBackspace/onFixLoneI/
    // onSuggestionPicked, PLUS [applyEngineOps] (the single funnel every
    // autocorrect/revert/glide/glide-alternative-swap/snippet/auto-pair/
    // inline-calc edit goes through — see that method's own doc for how it
    // sums the batch's own EditOps) — to the exact caret shift (end-start)
    // THAT edit is about to cause; left `null` for the genuinely
    // unpredictable ones (paste, macro replay, Enter — performEnter() has
    // several branches that don't all insert predictable text, see
    // [nativeListener.onEnter]'s own note — a trackpad-drag step, clear
    // field/line/word, key combos), so those fall back to the plain
    // time-only heuristic exactly as before. [onUpdateSelection] reads this
    // at most once per call, but only NULLS it when that call's actual
    // (oldSelStart,oldSelEnd)->(newSelStart,newSelEnd) shift matches it
    // EXACTLY: a mismatch (a genuinely separate external move landing
    // inside the same grace window) leaves it in place for a LATER call in
    // the same window to still check, rather than discarding a value that
    // was never actually consumed — it still can't outlive the window
    // itself, since every use below is already gated on [lastSelfEditMs].
    @Volatile private var lastSelfEditNetDelta: Int? = null
    // Chained engine batches (two quick glide commits): the earlier batch's still-unechoed predicted delta, kept so
    // its framework echo (or a coalesced echo of both) is still recognised as our own. Only [applyEngineOps] sets it;
    // [onUpdateSelection] consumes it.
    @Volatile private var priorSelfEditNetDelta: Int? = null
    // moveCursor/moveCursorVert mark themselves as self-edits (see there) so a
    // trackpad drag doesn't fire onCursorContext on every single step — but that
    // means shift/autocap never got re-synced for wherever the cursor actually
    // SETTLED once the drag ended, since every step's onUpdateSelection call got
    // suppressed, including the last one. Reported as "half-typed word, move the
    // cursor away and back, shift is still stuck on from before." Debounced
    // resync: each cursor-pad step reschedules this; once steps stop arriving
    // (drag paused or finger lifted), it fires once and does exactly what
    // onUpdateSelection would have, regardless of the self-edit window.
    // Guarded at the definition, not via [post]: like [recoverySweep] this is
    // posted BY IDENTITY (postDelayed / removeCallbacks in scheduleCursorResync)
    // so it cannot travel through the guarding helper. evaluateJavascript on a
    // WebView destroyed between the schedule and the fire throws, and an uncaught
    // throw on the main looper takes the IME process down mid-drag. Degradation:
    // the keyboard's shift/context view stays one cursor step stale until the next
    // onUpdateSelection or cursor-pad step, which reschedules this.
    private val cursorResyncRunnable = Runnable {
        try {
            val v = mainView ?: return@Runnable
            val before = (currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: "")
                .replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "")
            v.evaluateJavascript("typeof onCursorContext==='function'&&onCursorContext('$before')", null)
        } catch (t: Throwable) {
            android.util.Log.e("Clackpad", "cursor resync failed; keyboard context stays stale until the next update", t)
        }
    }
    private fun scheduleCursorResync() {
        handler.removeCallbacks(cursorResyncRunnable)
        handler.postDelayed(cursorResyncRunnable, 300)
    }
    // Live caret/selection, mirrored from onUpdateSelection, plus the drag-select
    // anchor. Selection extend uses InputConnection.setSelection (works across apps,
    // unlike a synthetic Shift+DPAD KeyEvent which Samsung One UI ignores).
    @Volatile private var selStart = 0
    @Volatile private var selEnd = 0
    private var selAnchor = -1     // caret where the current select-drag began (-1 = idle)
    private var selMoving = -1     // the moving edge, advanced per drag step
    private var selTextLen = Int.MAX_VALUE
    // The focused field's contextual Enter action (search/go/send/…). Tracked so
    // every keyboard rebuild (pushConfig → applyConfig → buildPortrait) re-applies
    // it in the same JS batch — otherwise a rebuild leaves the Enter glyph stale
    // ("adaptive enter doesn't change").
    private var currentFieldAction = "return"
    private val CODE_PACKAGES = listOf(
        "termux", "com.github", "vscode", "code.dev", "jetbrains", "android.studio",
        "com.google.android.apps.nbu", "com.server", "ssh", "juno", "spck", "acode", "quoda")

    /**
     * Does this package look like a code editor / terminal?
     *
     * Matched on whole dot-separated SEGMENTS, not raw substrings. A plain
     * `pkg.contains("ssh")` fires on any package with those three letters buried
     * in a word, and short entries like "ssh"/"juno"/"acode" made that a real
     * hazard: an ordinary app silently got code mode, which changes the symbol
     * strip and the long-press variants under the user with no way to see why.
     */
    private fun isCodeApp(pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        val segs = pkg.lowercase().split('.')
        return CODE_PACKAGES.any { entry ->
            val want = entry.split('.')
            (0..segs.size - want.size).any { i -> segs.subList(i, i + want.size) == want }
        }
    }
    // App-aware profiles (value-add): the focused app's package name (set in
    // onStartInputView), used to look up a per-app accent-colour override.
    private var currentPkg = ""

    // Inline translation (value-add): BCP-47 tag → plain display name, for the
    // BYO/local-model prompt paths (ML Kit Translate itself just wants the tag).
    private val TRANSLATE_LANG_NAMES = mapOf(
        "en" to "English", "hi" to "Hindi", "es" to "Spanish", "fr" to "French", "de" to "German",
        "it" to "Italian", "pt" to "Portuguese", "nl" to "Dutch", "pl" to "Polish", "tr" to "Turkish",
        "id" to "Indonesian", "ro" to "Romanian"
    )

    /** Parses the "pkgsubstring=#RRGGBB" lines from the app_profiles pref. */
    private fun appProfilesList(): List<Pair<String, String>> {
        val raw = prefs().getString("app_profiles", "") ?: ""
        return raw.lines().mapNotNull { line ->
            val idx = line.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val pkg = line.substring(0, idx).trim().lowercase()
            val color = line.substring(idx + 1).trim()
            if (pkg.isEmpty() || !color.matches(Regex("#[0-9A-Fa-f]{6}"))) null else pkg to color
        }
    }

    /** First app_profiles entry whose package substring matches the focused app. */
    private fun appProfileColorFor(pkg: String): String? {
        if (pkg.isEmpty()) return null
        return appProfilesList().firstOrNull { pkg.contains(it.first) }?.second
    }

    /**
     * item10-b: the SINGLE place the native engine resolves an App Profiles
     * override for the currently focused app ([currentPkg]) into a parsed
     * Int, for [NativeKeyboardView.applyPrefs]/[NativeLandscapeKeyboardView.applyPrefs]'s
     * `glowOverride` parameter. `null` means "no override" — the view then
     * falls back to the plain `glow_color` pref itself, same as before this
     * item. Mirrors [buildConfigJson]'s own `appProfileColorFor(currentPkg)`
     * read (the WebView engine's equivalent), so both engines agree on which
     * profile wins for a given focused app.
     */
    private fun resolveGlowOverride(): Int? =
        appProfileColorFor(currentPkg)?.let { runCatching { android.graphics.Color.parseColor(it) }.getOrNull() }

    // Trackpad → text-cursor accumulators (CSS px).
    private var tpAccX = 0f
    private var tpAccY = 0f

    companion object {
        /** round 29 — how much of the text after the caret is read to find the word the caret stands inside ([seedWordAroundCaret]). */
        private const val MID_WORD_READ = 32
        private const val INITIAL_REPEAT_DELAY_MS = 380L
        private const val REPEAT_INTERVAL_MS      = 95L   // ~10 Hz
        // WebView CSS-px → screen-px gain for the real pointer (tunable feel).
        private const val POINTER_GAIN = 2.2f
        // Landscape split-keyboard canvas height in 3200-wide design units.
        // MUST match keyboard.html buildLandPort() LKH:
        // LIPL(10)+FRL(14)+R1(108)+FRL(14)+R2(104)+FRL(14)+R3(108)+BEZELL(18) = 390.
        private const val LANDPORT_CANVAS_H = 390.0
        // Pre-P2.2 separator used to serialise the on-device clipboard history as
        // a flat list of plain strings. The store is now a JSON array of
        // {id,text,at,sensitive} objects (see ClipItem/loadClipHistory) -- this
        // constant is kept only so loadClipHistory() can still parse a history
        // written by a pre-upgrade build once, and immediately re-save it in the
        // new format.
        /** FIX-CRASHES F5b — only renderer crashes within this window of each
         *  other count toward the 3-strike cap; an isolated crash ages out. */
        private const val RENDERER_CRASH_WINDOW_MS = 10 * 60 * 1000L

        /** aipredict-leaks-smartreply-client — pure decision extracted out of
         *  [engineHost]'s `aiPredict` override so it is unit-testable without
         *  standing up a full IME service: skip a new SmartReply ask while
         *  one is still outstanding (no cancel on that callback), or when
         *  [before] is identical to the last text actually asked about. */
        internal fun shouldSkipAiPredict(inFlight: Boolean, before: String, lastBefore: String?): Boolean =
            inFlight || before == lastBefore

        /** smartchip-missing-codemode-gate — pure decision extracted out of
         *  [nativeListener]'s `onPrefixChanged` for unit testability: smart
         *  action chips (Call/Email/Calendar/Maps) must never take over the
         *  strip in a code-mode field (keyboard.html's own
         *  `if(!CFG.codeMode)` wrapper, :5073-5076), nor while a
         *  pendingChoice/glide-alternatives row already owns it. */
        internal fun smartChipEligible(codeMode: Boolean, pendingChoiceActive: Boolean, glideAlternativesActive: Boolean): Boolean =
            !codeMode && !pendingChoiceActive && !glideAlternativesActive

        /** adaptive-row-punctuation-preset — pure decision extracted out of
         *  [onStartInputView] for unit testability: the
         *  [xyz.mdhv.clackpad.NativeKeyboardView.setInputMode] /
         *  [PortraitKeyPlan.adaptiveChars] mode string for a focused field,
         *  mirroring keyboard.html's `adaptiveChars()` precedence (`CFG.
         *  inputMode==='num'` first, then `CFG.codeMode`, else the
         *  punctuation fallback) — a number/phone field always wins
         *  "numeric" even in a code app. [inputType] is the raw
         *  `EditorInfo.inputType` bitmask (0 for no focused field);
         *  [isCodeApp] is the same per-package gate [currentCodeMode]
         *  already uses. */
        internal fun computeAdaptiveInputMode(inputType: Int, isCodeApp: Boolean): String {
            val cls = inputType and android.text.InputType.TYPE_MASK_CLASS
            val isNumeric = cls == android.text.InputType.TYPE_CLASS_NUMBER ||
                cls == android.text.InputType.TYPE_CLASS_PHONE
            return when {
                isNumeric -> "numeric"
                isCodeApp -> "code"
                else -> "letters"
            }
        }

        /** Which automatic capitalisation the focused field asks for, as the `TYPE_TEXT_FLAG_CAP_*`
         *  bits of its [inputType] (0 = none) — [FieldCaps.requestFor], the ONE rule both boards
         *  and the engine's glide commit use ([NativeKeyboardView.onFieldStart],
         *  [NativeLandscapeKeyboardView.onFieldStart]). A search box, or any field whose app set no
         *  cap flag, asks for none and must type lower-case from its first letter; a non-text class
         *  (number, phone, date, `TYPE_NULL`) and the text variations whose content is not prose —
         *  password, URI, e-mail address, filter, phonetic — ask for none whatever flags the app
         *  also set. Kept here as the pure decision [onStartInputView] is tested through. */
        internal fun computeFieldCapsRequest(inputType: Int): Int = FieldCaps.requestFor(inputType)

        /** round 19 fix-up — the field takes an e-mail address, a web address or a search filter: text typed there is an
         *  address or a query, never prose, so the typing engine leaves it exactly as typed (no typo fix, apostrophe,
         *  re-casing or `i'm` capital). Password fields never get this far: [computePrivateMode] shuts them out earlier. */
        internal fun isRawTextInputType(inputType: Int): Boolean {
            if ((inputType and android.text.InputType.TYPE_MASK_CLASS) != android.text.InputType.TYPE_CLASS_TEXT) return false
            return when (inputType and android.text.InputType.TYPE_MASK_VARIATION) {
                android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                android.text.InputType.TYPE_TEXT_VARIATION_URI,
                android.text.InputType.TYPE_TEXT_VARIATION_FILTER,
                // A password is the most literal text there is: two spaces in it must stay two spaces (double-space-to-period
                // used to turn "pass  word" into "pass. word" and silently change the secret).
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> true
                else -> false
            }
        }

        /** round-10/item13-14 — pure decision extracted out of
         *  [activateNativeKeyboard] and [onStartInputView]'s native reuse
         *  gate: does THIS field, in THIS orientation, want the dedicated
         *  [NativeNumericKeypad] instead of the ordinary QWERTY board?
         *  [adaptiveMode] is [computeAdaptiveInputMode]'s own output (the
         *  SAME `TYPE_CLASS_NUMBER`/`TYPE_CLASS_PHONE` check, not a re-derived
         *  copy of it — see this item's own task doc), and [isLandscape] is
         *  the scope limit: landscape numeric fields keep
         *  [NativeLandscapeKeyboardView]'s existing R9-2 adaptive-row-only
         *  handling (that file is out of bounds for this item). */
        internal fun wantsNumericKeypad(adaptiveMode: String, isLandscape: Boolean): Boolean =
            !isLandscape && adaptiveMode == "numeric"

        /** round-10/item13-14 — ROOT-CAUSE fix, extracted for direct unit
         *  testing: [onStartInputView]'s native reuse gate must rebuild
         *  (tear down [nativeView]/[nativeNumericView] and reattach the right
         *  one) exactly when the field's numeric-ness actually CHANGED since
         *  the last build, never merely because the same field re-entered
         *  [onStartInputView] (restarting=true, e.g. a PIN box committing
         *  through "next"/"send" on every digit) with the SAME [wantsNumericNow].
         *  Without this check the gate had no numeric-aware condition at all,
         *  so a naive numeric-keypad build could rebuild on every keystroke —
         *  exactly the "keyboard returns to normal after every number
         *  entered" report — the same class of needless-rebuild bug the
         *  WebView engine's own `builtLandscape`/`pushConfig` reuse-path
         *  comments already guard against, just for this new axis. */
        internal fun numericBoardNeedsRebuild(wantsNumericNow: Boolean, currentlyShowingNumericKeypad: Boolean): Boolean =
            wantsNumericNow != currentlyShowingNumericKeypad

        /** per-keystroke-ipc-smart-chip-probe — pure decision extracted out of
         *  [nativeListener]'s `onPrefixChanged`: whether it's even worth
         *  making the `getTextBeforeCursor` IPC round trip to look for a
         *  smart-action match. keyboard.html's own `detectSmartAction()`
         *  checks `CFG.smartChips===false` and returns null BEFORE it ever
         *  calls `realBefore(200)` (:5183 `if(CFG.smartChips===false) return
         *  null;` precedes :5184's `text=realBefore(200)`) — so a user with
         *  smart chips turned off never pays for that read, on the JS side.
         *  The native port used to call [android.view.inputmethod.
         *  InputConnection.getTextBeforeCursor] unconditionally whenever
         *  [smartChipEligible] held, regardless of the pref, paying a real
         *  cross-process IPC cost on every single prefix change. */
        internal fun shouldProbeSmartChips(smartChipsOn: Boolean, eligible: Boolean): Boolean =
            smartChipsOn && eligible

        /** migration/auto-translate — pure decision extracted out of
         *  [maybeAutoTranslateBoundary]: whether it's even worth making the
         *  `getTextBeforeCursor` IPC round trip to look for an auto-translate
         *  boundary at all. Mirrors `maybeAutoTranslate()`'s own early-out
         *  order (keyboard.html:9190-9192 — the mode/Pro gate, then the
         *  private/sensitive-field gate — both BEFORE the JS ever reads
         *  `typedBuffer`), same discipline [shouldProbeSmartChips] already
         *  applies for the smart-action-chip probe. */
        internal fun autoTranslateEligible(proUnlocked: Boolean, mode: String, privateOrSensitive: Boolean): Boolean =
            proUnlocked && mode != "off" && !privateOrSensitive

        /** HEALTH-RECOVERY H1 — how long each rung of the readiness ladder waits.
         *  Chosen against the measured payload: a 935 KB document with a 721 KB
         *  single <script> and a 199 KB <style>, loaded with cacheMode =
         *  LOAD_NO_CACHE from a file:// URL, so there is no V8 code cache and a
         *  realistic cold first paint is a few hundred ms to about a second on a
         *  mid-range ARM device.
         *
         *  Raised from 3500 ms because that number was only ever defensible for a
         *  device that loads the page as fast as this one does. The costly rung is
         *  the REBUILD, and it is destructive: it retires the in-flight WebView and
         *  restarts the whole 935 KB load from scratch, so firing it against a cold
         *  start that was merely slow guarantees the lifeboat — the restarted load
         *  cannot possibly beat the rung after it. Two changes make that far harder
         *  to hit: this timer, and [READY_MAX_LOADING_NUDGES], which refuses to
         *  spend the rebuild at all while the WebView still reports progress < 100.
         *  A slow device now gets free re-asks for as long as it is genuinely still
         *  loading; only a page that has FINISHED loading and still has not said it
         *  drew anything gets rebuilt. */
        private const val READY_TIMEOUT_MS = 5000L

        /** How many free, non-destructive re-asks the watchdog will spend on a
         *  WebView that is still loading (progress < 100) before it gives up and
         *  moves to the destructive rungs anyway.
         *
         *  Bounded on purpose, and bounded per SHOW rather than per arming (see
         *  [readyNudges]): a page that never finishes loading must still reach the
         *  lifeboat rather than being re-asked forever. At [READY_TIMEOUT_MS] per
         *  rung this holds the whole ladder to 25 s even in the worst case, which
         *  is far past any real cold start and unambiguously broken. */
        private const val READY_MAX_LOADING_NUDGES = 3

        /** How long a keyboard must keep running after reporting ready before that
         *  counts as proof the renderer is healthy (see onKeyboardReported). Long
         *  enough that a renderer which paints once and immediately dies again
         *  still accumulates its strikes. */
        private const val READY_PROOF_MS = 60_000L

        private const val CLIP_SEP = "\u0001"

        // ── P8 floating mode ─────────────────────────────────────
        /** Height of the Kotlin-drawn grab/dock/size bar above the floating
         *  WebView, in dp. Deliberately OUTSIDE the 1637-unit design canvas
         *  (it is a Kotlin dp band, not HTML), so neither copy of
         *  portraitCanvasHeight() has to learn a new term. Note this does mix
         *  two unit systems inside [floatSizePx] — contained only because the
         *  bar is 100% Kotlin and keyboard.html knows nothing about it. The
         *  moment someone puts an HTML element in that bar it becomes a
         *  two-copy sync problem exactly like portraitCanvasHeight(). */
        private const val FLOAT_CHROME_DP = 34f
        /** Never let a preset produce a frame narrower than this. */
        private const val FLOAT_MIN_W_DP = 260f
        /**
         * P8 size presets — S · M · L as fractions of the SHORTEST display side.
         *
         * The honest arithmetic: KEY_W_CUR is 151 of KBW=1637, i.e. one key is
         * 9.22% of the rendered keyboard width, so on a 393dp-wide phone the
         * shipping DOCKED portrait keyboard already has ~36dp keys — below the
         * 48dp guidance P4.2's hit-target expansion was aiming at. Floating
         * cannot improve that; it can only make it worse. Hence L (1.00) is the
         * default and reproduces today's docked key size exactly (a phone's
         * portrait width and its landscape height are the same physical
         * dimension), and nothing below 0.78 ships. Floating buys POSITION,
         * not size reduction. See docs/ARCHITECTURE_NOTES.md §11.3.
         */
        private val FLOAT_PRESETS = floatArrayOf(0.78f, 0.89f, 1.00f)
        /** How many global-layout callbacks [deferFloatWindowSettle] will look at
         *  before giving up. > 1 because a dispatch can arrive without a real
         *  layout having happened (ViewRootImpl fires it on a global-attribute
         *  recompute too), and bounded because a tree that never reports a usable
         *  height must not keep a listener attached forever. */
        private const val FLOAT_SETTLE_TRIES = 5

        // ── P8.1 typed-content recovery ──────────────────────────
        /** Hard cap on the authorship ledger AND on any single recovery entry.
         *  Both are tails, so overflow trims from the FRONT — the most recently
         *  typed characters are the ones worth keeping. A loss longer than this
         *  is truncated, documented, not silently dropped. */
        private const val RECOVERY_LEDGER_MAX = 2000
        /** §11.5 re-entry item 2's "a handful, not a log". Visibly below clip
         *  history's 20 because the content is strictly more sensitive: clip
         *  entries are text the user chose to copy, these are not. */
        private const val RECOVERY_MAX_ENTRIES = 5
        /** Below this, retyping beats recovering — and, more importantly, this
         *  keeps the single most common DELIBERATE delete (backspacing a word
         *  or two you reconsidered) out of the buffer entirely. */
        private const val RECOVERY_MIN_DELETE = 12
        /** Higher than [RECOVERY_MIN_DELETE] because field-leave is the one
         *  trigger that can retain a draft the host app did NOT actually
         *  discard — see §11.7's answer to objection 3. */
        private const val RECOVERY_MIN_LEAVE = 40
        /** Coalescing window. Comfortably above the 145 ms auto-repeat start and
         *  the 26 ms floor (keyboard.html delTick), so one held backspace = one
         *  entry rather than ~38/second; short enough that two separate
         *  deliberate deletions stay two separate entries. */
        private const val RECOVERY_COALESCE_MS = 1200L
    }

    // ──────────────────────────────────────────────
    // JavaScript → Kotlin bridge
    // ──────────────────────────────────────────────
    // P0.3 — latency instrumentation. Everything here is gated on
    // BuildConfig.CLACKPAD_DEBUG_METRICS (on by default in debug, off in
    // release) so it costs nothing in shipped builds.
    /** Set at onCreateInputView; cleared the first time JS signals "ready". */
    @Volatile private var coldStartBeganMs = 0L
    /** Set on ACTION_DOWN in the keyboard WebView; cleared on the next committed char. */
    @Volatile private var lastTouchDownRt = 0L
    private val touch2charSamples = ArrayDeque<Double>()
    private var lastColdStartMs = -1.0
    private var metricsOverlay: android.widget.TextView? = null
    private var metricsOverlayUpdater: Runnable? = null

    /** Emits one ClackMetric|name|ms logcat line; see scripts/parse_metrics.sh. */
    private fun clackMetric(name: String, ms: Double) {
        if (!BuildConfig.CLACKPAD_DEBUG_METRICS) return
        android.util.Log.d("ClackMetric", "$name|" + "%.2f".format(ms))
    }

    /** Closes the touch→character span opened by the WebView's ACTION_DOWN listener. */
    private fun reportTouch2Char() {
        if (!BuildConfig.CLACKPAD_DEBUG_METRICS) return
        val down = lastTouchDownRt
        if (down == 0L) return
        lastTouchDownRt = 0L
        val elapsed = (android.os.SystemClock.elapsedRealtime() - down).toDouble()
        clackMetric("touch2char", elapsed)
        touch2charSamples.addLast(elapsed)
        while (touch2charSamples.size > 200) touch2charSamples.removeFirst()
        metricsOverlay?.let { updateMetricsOverlayText(it) }
    }

    /** Long-press anywhere on the keyboard (debug builds only) shows/hides the
     *  rolling p50/p95 touch→character + last cold-start overlay. */
    private fun toggleMetricsOverlay() {
        if (!BuildConfig.CLACKPAD_DEBUG_METRICS) return
        val root = rootContainer ?: return
        val existing = metricsOverlay
        if (existing != null) {
            // P8 — the overlay may have been parented to floatFrame, not root.
            ((existing.parent as? ViewGroup) ?: root).removeView(existing)
            metricsOverlay = null
            metricsOverlayUpdater?.let { handler.removeCallbacks(it) }
            metricsOverlayUpdater = null
            return
        }
        val tv = android.widget.TextView(this).apply {
            setBackgroundColor(0xAA000000.toInt())
            setTextColor(0xFF39FF88.toInt())
            textSize = 10f
            setPadding(16, 8, 16, 8)
        }
        // P8 — while floating, rootContainer is the whole screen, so a TOP|END
        // overlay would land in the corner of an empty, non-touchable region.
        // Pin it to the float frame instead. Debug-only either way.
        (floatFrame ?: root).addView(
            tv,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { gravity = Gravity.TOP or Gravity.END }
        )
        metricsOverlay = tv
        val updater = object : Runnable {
            override fun run() {
                updateMetricsOverlayText(tv)
                handler.postDelayed(this, 500)
            }
        }
        metricsOverlayUpdater = updater
        handler.post(updater)
    }

    private fun updateMetricsOverlayText(tv: android.widget.TextView) {
        fun pct(p: Double): String {
            if (touch2charSamples.isEmpty()) return "—"
            val sorted = touch2charSamples.sorted()
            val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
            return "%.0fms".format(sorted[idx])
        }
        val cold = if (lastColdStartMs >= 0) "%.0fms".format(lastColdStartMs) else "—"
        tv.text = "touch→char p50 ${pct(0.5)} / p95 ${pct(0.95)} (n=${touch2charSamples.size})\ncold start: $cold"
    }

    // ──────────────────────────────────────────────
    // Shared host operations — Wave C integration.
    //
    // Every function below is the exact body that used to live inline inside
    // one AndroidBridge @JavascriptInterface method (see that method's own
    // doc, still present, for the "why"). AndroidBridge's methods now just
    // wrap one of these in their existing runCatching/post plumbing, and the
    // native keyboard's [nativeListener] (below) calls the SAME function —
    // so a trackpad drag, an edit-overlay arrow tap, or a multi-finger
    // gesture drives the field through IDENTICAL code to the WebView path,
    // including Shizuku system-pointer mode where relevant. Never called
    // directly from JS — @JavascriptInterface stays on the AndroidBridge
    // wrapper only.
    // ──────────────────────────────────────────────

    /** Moved out of AndroidBridge (was private there) so both AndroidBridge's
     *  own methods and the shared host-operations above can send the same
     *  DPAD/MOVE_HOME/MOVE_END/PAGE_UP/PAGE_DOWN key pairs. */
    private fun sendKey(ic: android.view.inputmethod.InputConnection, code: Int, meta: Int = 0) {
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta))
    }

    private fun hostMoveCursor(steps: Int) {
        val ic = currentInputConnection ?: return
        lastSelfEditMs = System.currentTimeMillis()
        val code = if (steps >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        repeat(kotlin.math.min(kotlin.math.abs(steps), 50)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        scheduleCursorResync()
        // WAVE E / MACROS — this is the ONE place both AndroidBridge.moveCursor
        // (HorizKeebService.kt ~1297) and the native keyboard's own trackpad-drag
        // path (nativeListener.onCursorMove) land, so recording here captures a
        // macro step from EITHER surface with no per-caller duplication.
        MacroRecorder.record("moveCursor", steps)
    }

    private fun hostMoveCursorVert(steps: Int) {
        val ic = currentInputConnection ?: return
        lastSelfEditMs = System.currentTimeMillis()
        val code = if (steps >= 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
        repeat(kotlin.math.min(kotlin.math.abs(steps), 50)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        scheduleCursorResync()
        MacroRecorder.record("moveCursorVert", steps)   // see hostMoveCursor's own note
    }

    private fun hostSelectWord() {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(64, 0)?.toString() ?: ""
        fun isWord(c: Char) = c.isLetterOrDigit() || c == '_' || c == '\''
        var b = before.length
        while (b > 0 && isWord(before[b - 1])) b--
        var a = 0
        while (a < after.length && isWord(after[a])) a++
        val leftLen = before.length - b
        if (leftLen == 0 && a == 0) return
        val ext = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return
        val cursor = ext.startOffset + ext.selectionStart
        ic.setSelection(cursor - leftLen, cursor + a)
    }

    private fun hostSelectStart() {
        val ic = currentInputConnection ?: return
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull()
        if (et != null && et.selectionStart >= 0) {
            selAnchor = (et.startOffset + et.selectionStart).coerceAtLeast(0)
            selMoving = (et.startOffset + et.selectionEnd).coerceAtLeast(0)
            selTextLen = et.startOffset + (et.text?.length ?: 0)
        } else {
            selAnchor = selStart.coerceAtLeast(0)
            selMoving = selEnd.coerceAtLeast(0)
            selTextLen = Int.MAX_VALUE
        }
    }

    private fun hostSelectExtend(steps: Int) {
        val ic = currentInputConnection ?: return
        if (selAnchor < 0) { selAnchor = selStart.coerceAtLeast(0); selMoving = selEnd.coerceAtLeast(0) }
        selMoving = (selMoving + steps).coerceIn(0, selTextLen)
        lastSelfEditMs = System.currentTimeMillis()
        val lo = minOf(selAnchor, selMoving)
        val hi = maxOf(selAnchor, selMoving)
        if (!ic.setSelection(lo, hi)) {
            val code = if (steps >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
            val meta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            repeat(kotlin.math.min(kotlin.math.abs(steps), 50)) {
                ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
                ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta))
            }
        } else {
            selStart = lo; selEnd = hi
        }
        MacroRecorder.record("selectExtend", steps)   // see hostMoveCursor's own note
    }

    private fun hostSelectAll() {
        currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
    }

    private fun hostSyncContext() {
        // Native mode has no `onCursorContext` JS callback to resync (mainView
        // is null while usingNative) — a trackpad drag ending there just needs
        // the view's own stale "word so far" belief, and (round-8/item4) the
        // candidates it was showing for it, cleared — so a suggestion tapped
        // right after landing at the new caret position never replaces
        // characters that aren't actually there any more.
        if (usingNative) {
            val before = currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: ""
            if (isLandscape()) nativeLandscapeView?.onCursorMovedExternally(before)
            else nativeView?.onCursorMovedExternally(before)
            seedWordAroundCaret(activeBoardView(), before)   // round 29 — a drag that ends inside a word
            return
        }
        val v = mainView ?: return
        val before = (currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: "")
            .replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "")
        v.evaluateJavascript("typeof onCursorContext==='function'&&onCursorContext('$before')", null)
    }

    private fun hostExtendSelectionBy(granularity: String, direction: Int) {
        val ic = currentInputConnection ?: return
        val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        val ctrlShift = shift or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        when (granularity) {
            "char" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT, shift)
            "word" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT, ctrlShift)
            "line" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP, shift)
            else -> {}
        }
    }

    private fun hostMoveCursorBy(granularity: String, direction: Int) {
        val ic = currentInputConnection ?: return
        val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        when (granularity) {
            "char" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)
            "word" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT, ctrl)
            "line" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
            "doc" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_MOVE_END else KeyEvent.KEYCODE_MOVE_HOME, ctrl)
            else -> {}
        }
    }

    private fun hostMoveCursorLine(direction: Int) {
        val ic = currentInputConnection ?: return
        sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_MOVE_END else KeyEvent.KEYCODE_MOVE_HOME)
    }

    private fun hostPageScroll(direction: Int) {
        val ic = currentInputConnection ?: return
        sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_PAGE_DOWN else KeyEvent.KEYCODE_PAGE_UP)
    }

    // ── item7-e — extracted out of AndroidBridge.selectLine/selectParagraph/
    // deleteWord/deleteLine/keyCombo(letter-resolution)/clipHistory so the
    // native edit overlay's Select/Delete/Clipboard/Recent-clips rows drive
    // the SAME code the WebView path's bridge methods wrap, one implementation
    // each — see those AndroidBridge methods' own (unchanged) docs for the
    // full "why" behind each algorithm. ──────────────────────────────────

    /** Shared body of `AndroidBridge.selectLine` — see that method's doc. */
    private fun hostSelectLine() {
        val ic = currentInputConnection ?: return
        val b = lineBounds(ic) ?: return
        if (!b.foundStart && !b.foundEnd && b.sawStart && b.sawEnd) {
            ic.performContextMenuAction(android.R.id.selectAll)
            return
        }
        val ls = clampNav(b.toStart); val le = clampNav(b.toEnd)
        if (ls == 0 && le == 0) return
        repeat(ls) { sendKey(ic, KeyEvent.KEYCODE_DPAD_LEFT) }
        val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        repeat(ls + le) { sendKey(ic, KeyEvent.KEYCODE_DPAD_RIGHT, shift) }
    }

    /** Shared body of `AndroidBridge.selectParagraph` — see that method's doc. */
    private fun hostSelectParagraph() {
        val ic = currentInputConnection ?: return
        val b = paragraphBounds(ic) ?: return
        if (!b.foundStart && !b.foundEnd && b.sawStart && b.sawEnd) {
            ic.performContextMenuAction(android.R.id.selectAll)
            return
        }
        val ls = clampNav(b.toStart); val le = clampNav(b.toEnd)
        if (ls == 0 && le == 0) return
        repeat(ls) { sendKey(ic, KeyEvent.KEYCODE_DPAD_LEFT) }
        val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        repeat(ls + le) { sendKey(ic, KeyEvent.KEYCODE_DPAD_RIGHT, shift) }
    }

    /** Shared body of `AndroidBridge.deleteWord` — see that method's doc. */
    private fun hostDeleteWord(direction: Int) {
        val ic = currentInputConnection ?: return
        if (direction < 0) {
            val before = ic.getTextBeforeCursor(300, 0)?.toString() ?: return
            var i = before.length
            while (i > 0 && before[i - 1].isWhitespace()) i--
            while (i > 0 && isWordChar(before[i - 1])) i--
            val delLen = before.length - i
            if (delLen > 0) ic.deleteSurroundingText(delLen, 0)
            else if (before.isNotEmpty()) ic.deleteSurroundingText(1, 0)
            noteBackwardLoss(if (delLen > 0) delLen else if (before.isNotEmpty()) 1 else 0)
        } else {
            val after = ic.getTextAfterCursor(300, 0)?.toString() ?: return
            var i = 0
            while (i < after.length && after[i].isWhitespace()) i++
            while (i < after.length && isWordChar(after[i])) i++
            if (i > 0) ic.deleteSurroundingText(0, i)
            else if (after.isNotEmpty()) ic.deleteSurroundingText(0, 1)
        }
    }

    /** Shared body of `AndroidBridge.deleteLine` — see that method's doc. */
    private fun hostDeleteLine() {
        val ic = currentInputConnection ?: return
        val b = lineBounds(ic) ?: return
        if (b.toStart == 0 && b.toEnd == 0) return
        ic.deleteSurroundingText(b.toStart, b.toEnd)
        noteBackwardLoss(b.toStart)
    }

    /**
     * Resolve+perform a Ctrl+<letter> command (copy/paste/cut/select-all/undo/
     * redo) BY LETTER, honouring the user's Ctrl Key Combos remap exactly like
     * `AndroidBridge.keyCombo` does — but executed via [performCtrlAction]
     * (no cut-undo pill, no smart-paste preview: both are WebView-only JS-side
     * UI that `AndroidBridge.keyCombo` remains the sole owner of, per
     * [performCtrlAction]'s own doc). Used by the native gesture dispatcher's
     * Ctrl-combo token (nativeListener.onCtrlCombo) and the edit overlay's
     * Clipboard row (Copy/Cut/Paste/Undo/Redo — keyboard.html's own actRow
     * routes those five buttons through `bridge.keyCombo(ch)` too, so a
     * user's letter remap applies here exactly like it does on the Ctrl key).
     */
    private fun hostKeyCombo(ch: String) {
        val c = ch.lowercase().firstOrNull() ?: return
        val action = runCatching {
            org.json.JSONObject(prefs().getString("ctrl_combos", "") ?: "")
                .optString(c.toString(), "")
        }.getOrDefault("").ifEmpty {
            when (c) {
                'a' -> "selectall"; 'c' -> "copy"; 'v' -> "paste"
                'x' -> "cut"; 'z' -> "undo"; 'y' -> "redo"
                else -> return
            }
        }
        performCtrlAction(action)
    }

    /** Shared body of `AndroidBridge.clipHistory`/[ToolsHost.clipHistory],
     *  under the `host*` name so the edit overlay's Recent-clips row sits
     *  beside [hostSelectWord]/[hostSelectAll]/[hostMoveCursorLine]/
     *  [hostPageScroll] rather than reaching past them for [doClipHistory]. */
    private fun hostClipHistory(): String = doClipHistory()

    private fun hostPadClick(secondary: Boolean) {
        ShizukuMouseController.click(secondary)
    }

    private fun hostSetOneHand(mult: Int, side: String) {
        prefs().edit().putInt("one_hand_mult", mult).putString("one_hand_side", side).apply()
    }

    private fun hostVolumeAdjust(dir: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        am.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (dir > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI
        )
    }

    private fun hostWordJump(dir: Int) {
        val ic = currentInputConnection ?: return
        val code = if (dir >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta))
    }

    /** Send [code] (e.g. F5) to the focused field as a real key event: the Fn tab and the row's Fn chip. */
    private fun hostSendKeyCode(code: Int) {
        val ic = currentInputConnection ?: return
        lastSelfEditMs = System.currentTimeMillis()
        sendKey(ic, code)
    }

    private fun hostHideKeyboard() {
        userCollapsedKeyboard = true
        requestHideSelf(0)
    }

    /**
     * Resolve + perform a Copy/Cut/Paste/Undo/Redo/Select-all action directly
     * from its NAME (not a letter — [AndroidBridge.keyCombo]'s own letter→
     * ctrl_combos-pref resolution stays untouched there; this is the smaller
     * table AndroidBridge.keyCombo already uses internally, factored out so
     * the native gesture dispatcher and the native ctrl-token chord can reach
     * it too). Deliberately narrower than keyCombo: no cut-undo pill, no
     * smart-paste preview — both read `mainView` (the WebView) to show their
     * JS-side UI, which is null in native mode; native mode gets a plain
     * paste/cut instead of silently doing nothing.
     */
    private fun performCtrlAction(action: String) {
        val ic = currentInputConnection ?: return
        val sdk = android.os.Build.VERSION.SDK_INT
        val menuId = when (action) {
            "selectall" -> android.R.id.selectAll
            "copy" -> android.R.id.copy
            "paste" -> android.R.id.paste
            "cut" -> android.R.id.cut
            "undo" -> if (sdk >= 33) android.R.id.undo else 0
            "redo" -> if (sdk >= 33) android.R.id.redo else 0
            else -> return
        }
        if (menuId != 0) { ic.performContextMenuAction(menuId); clearAuthored(); return }
        val letter = when (action) { "undo" -> 'z'; "redo" -> 'y'; else -> return }
        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val code = KeyEvent.KEYCODE_A + (letter - 'a')
        val t = android.os.SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
        clearAuthored()
    }

    /** Gesture-action executor for the native keyboard's [GestureClassifier]
     *  OneShot events — the same action vocabulary SettingsActivity's
     *  Gestures screen writes (`gest_2up`… prefs), minus "volume"/"wordjump"
     *  (always continuous — see [nativeListener].onGestureContinuous) and
     *  "onehand" (handled inside NativeKeyboardView itself, since the
     *  one-handed layout state lives in that view, not here — see its own
     *  cycleOneHand()). "none" never reaches here — GestureClassifier already
     *  drops it. */
    private fun performGestureAction(action: String) {
        when (action) {
            "undo", "redo", "copy", "paste", "cut", "selectall" -> performCtrlAction(action)
            "hidekb" -> hostHideKeyboard()
            // item4-c — a gesture bound to "Open emoji" used to toast
            // "coming soon" unconditionally; it now opens the same native
            // Emoji tab a plain tap on the function-row emoji key opens
            // (handleNativeToolsToken already knows that token).
            "emoji" -> handleNativeToolsToken("emoji")
            "tools" -> handleNativeToolsToken("tools")
            // Space-pull's two non-punctuation outcomes route through this
            // same "named action" channel — see NativeKeyboardListener.onGesture's
            // doc. typing-4/item E — real port of langSwitch (keyboard.html:
            // 7016-7037): the decision itself is pure (NativeTypingEngine.
            // decideLangSwitch), so it runs right here on the main thread;
            // everything past "yes, switch" — flushing the OLD language's
            // vernacular buckets, loading the new dictionary, rebinding,
            // applyDict() — is dictionary work and goes to the background
            // executor, same discipline as every other engine mutation.
            "toggle_second_lang" -> {
                val p = prefs()
                val decision = NativeTypingEngine.decideLangSwitch(
                    p.getString("lang2", "off") ?: "off",
                    p.getString("lang2_last", "") ?: "",
                )
                val target = decision.newLang2
                if (target == null) {
                    // 7022 — nothing to switch to; no pref write, no vibrate,
                    // no dictionary work, matching the JS's own early return.
                    flashOrToastOnActiveBoard(decision.flashMessage)
                } else {
                    // doSetLang2 does the JS's own `CFG._lastLang2=cur`
                    // bookkeeping on the way OUT of a language (its own
                    // `cur!='off'&&v=='off'` branch) — no need to duplicate
                    // that here.
                    doSetLang2(target)
                    runCatching {
                        nativeSuggestExecutor().execute {
                            engine().applyLangSwitch(target)
                            handler.post {
                                // Re-seed BOTH boards' theme/config mirror —
                                // the only public seam that recomputes
                                // spaceLangPillText (item5-e's "EN·<CODE>"
                                // glyph) — without touching onFieldStart(),
                                // which would reset the in-progress word.
                                val glowOverride = resolveGlowOverride()
                                nativeView?.applyPrefs(p, glowOverride)
                                nativeLandscapeView?.applyPrefs(p, glowOverride)
                                doVibrate("action")
                                flashOrToastOnActiveBoard(decision.flashMessage)
                                // refreshSugg() (7037) — re-run candidates for
                                // whatever prefix is live right now so a
                                // mid-word switch shows lang2 interleave
                                // immediately, not only on the next keystroke.
                                nativeListener.onPrefixChanged(activeBoardCurrentPrefix())
                            }
                        }
                    }
                }
            }
            // item5-c — pause/resume vernacular LEARNING in the app currently
            // focused. Real toggle over VernacularStore's shared `_offApps`
            // list (the same store item5-b's "What Clackpad learned" screen
            // and the item5-x4 tools-panel tab read/write), so pausing here
            // is immediately visible on both other surfaces. Deliberately
            // does NOT touch spaceWellGlyph (the pull-preview glyph is always
            // solid white in the JS too, regardless of vernacular state — see
            // NativeKeyboardListener.onGesture's doc); the dim target for
            // "paused" is the etched STATUS glyph (item5-e), refreshed below.
            "pause_vernacular" -> {
                val pkg = currentInputEditorInfo?.packageName ?: ""
                if (pkg.isEmpty()) {
                    val msg = "Vernacular: no app in focus"
                    val portrait = nativeView
                    if (!isLandscape() && portrait != null) portrait.flash(msg)
                    else Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                } else {
                    // typing-2/vern-ownership — route the ENTIRE toggle through
                    // NativeTypingEngine.toggleVernPauseHere() (->
                    // NativeVernacular.togglePauseHere()), the SAME live [vern]
                    // binding onWordFinalised/candidates/applyDict already read
                    // pause state from — never VernacularStore.togglePause(prefs(),
                    // pkg) directly. The old shape wrote SharedPreferences here
                    // and then separately told the engine to reload
                    // (refreshVernPause(), now deleted): two writers of the same
                    // fact taking turns, with a real window between the pref
                    // write and the reload where a correction running on the
                    // suggest thread could read the engine's still-stale copy of
                    // the pause flag. One owner, one write, no window — see
                    // [NativeTypingEngine.toggleVernPauseHere]'s own doc.
                    // [engine()] is called on THIS (main) thread — it only
                    // lazily constructs the engine object, never touches [vern]
                    // — before hopping to the suggest thread, same convention
                    // every other vern-touching call site in this file uses.
                    val eng = engine()
                    runCatching {
                        nativeSuggestExecutor().execute {
                            val nowPaused = eng.toggleVernPauseHere()
                            handler.post {
                                doVibrate("action")
                                // Set the etched glyph directly from the value
                                // just returned — re-reading prefs here (as
                                // refreshSpaceStatusGlyphs() does for the
                                // field-focus case) would race the debounced
                                // save [togglePauseHere] just scheduled and
                                // could show the state ONE toggle behind.
                                if (isLandscape()) nativeLandscapeView?.setVernacularPaused(nowPaused)
                                else nativeView?.setVernacularPaused(nowPaused)
                                val msg = if (nowPaused) "Vernacular paused in this app" else "Vernacular ON in this app"
                                // item5-d's flash() only exists on the portrait
                                // board so far; landscape and the pre-flash
                                // fallback both get a Toast — see item5-c/
                                // item5-d's own spec note that a paused/resumed
                                // toggle with NO feedback at all is worse than
                                // a Toast.
                                val portrait = nativeView
                                if (!isLandscape() && portrait != null) portrait.flash(msg)
                                else Toast.makeText(this@HorizKeebService, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
            else -> {}
        }
    }

    /** Wave D isn't built yet: any tools-panel tab token (tools/clip/gif/ai/
     *  xform/macro/sticker/voice/sign/pwgen/define/emoji) tapped on the
     *  native keyboard's function row lands here instead of a silent no-op. */
    private fun nativeComingSoon() {
        Toast.makeText(this, "Coming to the native keyboard soon", Toast.LENGTH_SHORT).show()
    }

    /** typing-4/item E — the same portrait-flash/landscape-Toast split
     *  "pause_vernacular" already uses (item5-d's flash() only exists on the
     *  portrait board so far), factored out since the language-switch
     *  gesture needs it from two branches (the "needs pick" no-op and the
     *  real switch). */
    private fun flashOrToastOnActiveBoard(msg: String) {
        val portrait = nativeView
        if (!isLandscape() && portrait != null) portrait.flash(msg)
        else Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    /** The live board's own typing-state mirror ([NativeKeyboardView.
     *  currentPrefix]/[NativeLandscapeKeyboardView.currentPrefix]) — used to
     *  re-run candidates right after a mid-word language switch (item E's
     *  own `refreshSugg()`, keyboard.html:7037) without either board having
     *  a shared supertype to call this through directly (see
     *  [nativeLandscapeView]'s own doc on why). */
    private fun activeBoardCurrentPrefix(): String = when (val v = activeBoardView()) {
        is NativeKeyboardView -> v.currentPrefix()
        is NativeLandscapeKeyboardView -> v.currentPrefix()
        else -> ""
    }

    /** item8-d — whether the word being typed on the LIVE board started with a typed
     *  capital, so the suggestion list is re-cased to match. This used to read
     *  `nativeView` only, so a landscape session (where `nativeView` is null, or a
     *  stale portrait board after a rotation) suggested "london" for "Lond". */
    private fun activeBoardPrefixLeadCap(): Boolean = when (val v = activeBoardView()) {
        is NativeKeyboardView -> v.prefixLeadCap()
        is NativeLandscapeKeyboardView -> v.prefixLeadCap()
        else -> false
    }

    /** Round 22 fix-up — whether every letter the LIVE board types comes out a capital (a CAP_CHARACTERS field with
     *  Auto-capitalise on, or the caps lock), so the completions it is offered are cased to match. */
    private fun activeBoardTypesAllCaps(): Boolean = when (val v = activeBoardView()) {
        is NativeKeyboardView -> v.typesAllCaps()
        is NativeLandscapeKeyboardView -> v.typesAllCaps()
        else -> false
    }

    /** The in-keyboard query mode the LIVE board is running, or null. */
    private fun activeBoardSearchKind(): KeyboardSearchKind? = when (val v = activeBoardView()) {
        is NativeKeyboardView -> if (v.searchActive) v.searchKind() else null
        is NativeLandscapeKeyboardView -> if (v.searchActive) v.searchKind() else null
        else -> null
    }

    /** item5-e — pushes the FOCUSED app's current pause state into the
     *  live board's etched ✱ ([NativeKeyboardView.setVernacularPaused] /
     *  [NativeLandscapeKeyboardView.setVernacularPaused]). Called on every
     *  field start (so the glyph is right from the first keystroke in a
     *  field) and after every item5-c pause/resume gesture. */
    private fun refreshSpaceStatusGlyphs() {
        val pkg = currentInputEditorInfo?.packageName ?: ""
        val paused = pkg.isNotEmpty() && VernacularStore.isPaused(prefs(), pkg)
        if (isLandscape()) nativeLandscapeView?.setVernacularPaused(paused)
        else nativeView?.setVernacularPaused(paused)
    }

    /**
     * item5-x2 — the native "Fix typos" chip's actual effect (round 20: it was a bare ✓): reads the text BEFORE
     * the cursor, runs [VernacularGuard.deterministicProofread] (repeated-
     * word collapse, double-space/space-before-punct tightening, sentence
     * capitalisation), and — only if it actually changed anything — swaps
     * it in with one delete + one insert inside a single batch edit.
     *
     * [isAttestedPair] is [VernacularStore.isAttestedReduplication] against
     * the CURRENT on-device store: layer 2's protection for the deterministic
     * path (a user's own attested "different different" survives; a plain
     * "the the" still collapses). Until item5-a's native learning engine
     * lands, this store is exactly whatever the WebView engine already
     * wrote — see [VernacularStore]'s own header note — never an
     * always-false stub, since the read-only predicate needs no write path
     * to be correct.
     */
    private fun doProofread() {
        val ic = currentInputConnection ?: return
        // Round 20 — an address / search / filter field is left exactly as typed (the engine's own rule).
        if (currentRawTextField) return
        val before = ic.getTextBeforeCursor(4000, 0)?.toString() ?: return
        if (before.isEmpty()) return
        val store = VernacularStore.load(prefs())
        val fixed = VernacularGuard.deterministicProofread(
            before,
            isAttestedPair = { w -> VernacularStore.isAttestedReduplication(store, w) },
            codeMode = currentCodeMode,
            capitalise = proofreadCapitalises(),
        )
        if (fixed == before) return
        lastSelfEditMs = System.currentTimeMillis()
        ic.beginBatchEdit()
        ic.deleteSurroundingText(before.length, 0)
        ic.commitText(fixed, 1)
        ic.endBatchEdit()
        clearAuthored()
        // Round 20 — what the chip offered to fix is fixed now: withdraw it at once rather than
        // leave it up until the next keystroke's probe (a second tap would find nothing to do).
        proofreadWouldChange = false
        refreshProofreadChip()
    }

    /**
     * Round 20 — whether [VernacularGuard.proofreadWouldChange] last said "yes, the text just typed has
     * something the Fix typos chip would fix". Fed by [engineHost]'s [EngineHost.onProofreadProbe], i.e. by the
     * read [NativeTypingEngine.candidates] already makes on every keystroke — the chip costs no InputConnection
     * round trip of its own (the old gate did one `getTextBeforeCursor(1)` per keystroke just to learn "has
     * any text"). Cleared on a new field and when the proofread itself runs.
     */
    private var proofreadWouldChange = false

    /** [EngineHost.onProofreadProbe]'s body, split out so a test can drive it without an engine. The attested-pair
     *  predicate is the same [VernacularStore.isAttestedReduplication] [doProofread] runs (so a user's own
     *  "different different" never raises the chip), over a store parsed once per change
     *  ([VernacularStore.loadCached]), and only consulted if the text even contains a repeated pair. */
    private fun probeProofread(recent: String, atFieldStart: Boolean) {
        val would = proofreadAllowedHere() &&
            VernacularGuard.proofreadWouldChange(
                recent, atFieldStart,
                isAttestedPair = { w -> VernacularStore.isAttestedReduplication(VernacularStore.loadCached(prefs()), w) },
                codeMode = false,
                capitalise = proofreadCapitalises(),
            )
        if (would == proofreadWouldChange) return
        proofreadWouldChange = would
        refreshProofreadChip()
    }

    /** Round 20 — what THIS field asks of the "Fix typos" pass (see [proofreadAllowedHere] /
     *  [proofreadCapitalises]), read once per field start from its [EditorInfo]. */
    private fun noteProofreadField(info: EditorInfo?) {
        currentRawTextField = isRawTextInputType(info?.inputType ?: 0)
        currentCapsRequest = fieldCapsRequest(info)
    }

    /** Round 20 — the "Fix typos" pass is only ever offered in a prose field: never in Private Mode, a code app,
     *  or an address / search / filter field ([currentRawTextField]) that the engine leaves exactly as typed. */
    private fun proofreadAllowedHere(): Boolean = !currentPrivateMode && !currentCodeMode && !currentRawTextField

    /** Round 20 — whether the pass may capitalise sentences HERE: only where the focused field asked for capitals
     *  ([currentCapsRequest] != 0; a search box or a field whose app set no cap flag asks for none) and the user's
     *  own Auto-capitalise setting is on (it can only ever switch capitals off, [FieldCaps.wants]). */
    private fun proofreadCapitalises(): Boolean = currentCapsRequest != 0 && prefBool(prefs(), "autocap_on", true)

    /**
     * item5-x2 — recomputes whether the native suggestion strip's "Fix typos" chip should show: `proofread_on`
     * is on, [proofreadWouldChange] says tapping it WOULD fix something in the text just typed, it is not a
     * private/code field, no whole-strip chip is up, and ML Kit GenAI grammar is NOT available for the field
     * ([doAiSupported] — the same predicate [refreshToolsCapabilities] uses for `aiAvailable`; once a real AI
     * "Fix grammar" exists in the Tools Panel's AI tab there is no reason to also offer the deterministic pass).
     * Mirrors keyboard.html's own chip on that last point. Round 20: it used to be a bare ✓ shown whenever the
     * field had any text at all.
     */
    private fun refreshProofreadChip() {
        val on = prefBool(prefs(), "proofread_on", true)
        // Round 20 — "would tapping it fix anything?" ([proofreadWouldChange]), not "does the field have
        // any text?". Private mode and code fields never offer it (collapsing runs of spaces would eat a
        // code indentation).
        val hasText = proofreadAllowedHere() && proofreadWouldChange
        // item6-h — never offer both chips at once: the Complete chip owns the whole strip, and the board
        // draws "Fix typos" only in ordinary-candidate mode anyway.
        // gap4/8-landscape-chips — drives BOTH boards now, same "one host
        // decision, both views told" pattern as [doSetLang2]'s glow refresh:
        // [refreshCompleteChip] is always called immediately before this at
        // every call site, so `nativeView`'s own [hasPrimaryChip] already
        // reflects the just-applied state for both boards (they're always
        // set to the identical value) and is a safe single source of truth
        // here rather than reading each view's own copy back. Either board
        // may be the only one that exists (a landscape-first session never
        // builds [nativeView]), so ask whichever do: reading `nativeView`
        // alone let the ✓ chip overlap the Complete chip on the landscape board.
        val primaryShowing = nativeView?.hasPrimaryChip() == true || nativeLandscapeView?.hasPrimaryChip() == true
        val show = on && hasText && !doAiSupported() && !primaryShowing
        nativeView?.setProofreadAvailable(show)
        nativeLandscapeView?.setProofreadAvailable(show)
    }

    /**
     * item6-h — the native port of keyboard.html's `maybeCompleteChip()`
     * gate (~7755-7761): opt-in (`ai_complete`), off for Private Mode/a
     * sensitive field (the native equivalent of the JS's own `PRIVATE_MODE`
     * guard — see [isSensitiveField]'s doc), and only right after a
     * sentence boundary or emoji, exactly where JS's own regex fires:
     * `/[.!?]$|[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}]$/u` against
     * `typedBuffer.replace(/\s+$/,'')`. Ported via code-point inspection of
     * the trimmed text's LAST character rather than that literal regex — a
     * UTF-16-based regex character class does not correctly match an
     * astral-plane emoji (everything in `\u{1F300}-\u{1FAFF}` is outside the
     * BMP, i.e. a surrogate PAIR in a Kotlin/Java `String`), so the regex
     * itself would silently fail on exactly the emoji case it names. Called
     * from [onPrefixChanged]'s empty-prefix branch (a '.'/'!'/'?' or emoji
     * literally clears [NativeKeyboardView]'s own `prefix` the same instant
     * — see that override's own doc) and once on field focus (mirroring
     * [refreshProofreadChip]'s "already has text when focus lands" note).
     */
    private fun refreshCompleteChip() {
        val on = prefs().getBoolean("ai_complete", false)
        if (!on || currentPrivateMode || isSensitiveField(currentInputEditorInfo)) {
            nativeView?.setPrimaryChip(null)
            nativeLandscapeView?.setPrimaryChip(null)
            return
        }
        val text = (currentInputConnection?.getTextBeforeCursor(500, 0)?.toString() ?: "").trimEnd()
        // gap4/8-landscape-chips — same value pushed to both boards (see
        // [refreshProofreadChip]'s own doc on why that read-back is safe).
        val chip = if (text.isNotEmpty() && endsSentenceOrEmoji(text)) "Complete" else null
        nativeView?.setPrimaryChip(chip)
        nativeLandscapeView?.setPrimaryChip(chip)
    }

    /** See [refreshCompleteChip]'s own doc for why this is a code-point
     *  check, not the JS's literal (BMP-only-correct) regex. */
    private fun endsSentenceOrEmoji(text: String): Boolean {
        if (text.isEmpty()) return false
        val cp = text.codePointBefore(text.length)
        return cp == '.'.code || cp == '!'.code || cp == '?'.code ||
            cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF
    }

    /**
     * item6-h — [NativeKeyboardListener.onPrimaryChipTap]'s body: the native
     * equivalent of `requestComplete()`/`window.onAiComplete` (keyboard.html
     * ~7769-7783), reusing [doAiComplete]'s EXACT Pro-gate + engine
     * precedence but ending in a direct commit instead of `pushAiComplete`
     * (which only a WebView JS bridge consumer — there is none here —
     * could ever receive). `commitText`, not `commitPastedText`: this
     * continues the sentence the user is credited with authoring, same
     * reasoning as [AiTabView]'s own rewrite-insert exception (see that
     * class's doc) — mirrors `window.onAiComplete`'s own `bridge.commitText`
     * call exactly, not `commitPastedText`.
     */
    private fun doAiCompleteChipTap() {
        nativeView?.setPrimaryChip(null)
        nativeLandscapeView?.setPrimaryChip(null)
        if (currentPrivateMode) return
        val p = prefs()
        if (!p.getBoolean("pro_unlocked", false)) return
        val context = currentInputConnection?.getTextBeforeCursor(500, 0)?.toString() ?: return
        if (context.isEmpty()) return
        val onOk: (String) -> Unit = { text ->
            post("nativeAiComplete") {
                if (text.isNotBlank()) {
                    val needsLead = currentInputConnection?.getTextBeforeCursor(1, 0)?.toString()?.endsWith(" ") != true
                    doCommitText((if (needsLead) " " else "") + text, measureLatency = false)
                }
                doVibrate("suggest")
            }
        }
        if (RemoteAi.enabled(p)) { RemoteAi.complete(this, RemoteAi.configFrom(p), context, onOk) {}; return }
        if (localModelEnabled(p)) { localModelComplete(context, onOk) {}; return }
        AiEngine.get(this).smartReply(context) { list -> list.firstOrNull()?.let(onOk) }
    }

    // ─────────────────────────────────────────────────────────────────────
    // WAVE E — shared bodies for [AndroidBridge] methods that [toolsHost]
    // (below, after AndroidBridge) also needs to call. Each is the exact
    // logic that used to live inline inside the matching AndroidBridge
    // method's `post {}` block, moved out here — unqualified from either
    // caller — so neither side duplicates it. Named `doXxx` to keep them
    // visually distinct from the public bridge method of the same base name
    // and from the `hostXxx` shared-host-operations section above (those are
    // for the P5.1 trackpad/editing-overlay primitives; these are for the
    // methods every [ToolsHost] Wave D tab also needs).
    // ─────────────────────────────────────────────────────────────────────

    /** Max characters scanned in EACH direction from the cursor when locating
     *  a line/paragraph boundary in [lineBounds]/[paragraphBounds]. */
    private val LINE_SCAN = 4000

    /** Hard ceiling on synthetic key EVENTS sent by a single selectLine/
     *  selectParagraph call — see [AndroidBridge.selectLine]'s own doc for
     *  the full reasoning (unchanged by this move). */
    private val MAX_LINE_NAV = 400
    private fun clampNav(n: Int) = n.coerceIn(0, MAX_LINE_NAV)

    private fun lineBounds(ic: android.view.inputmethod.InputConnection): BoundScan? {
        val before = ic.getTextBeforeCursor(LINE_SCAN, 0)?.toString() ?: return null
        val after = ic.getTextAfterCursor(LINE_SCAN, 0)?.toString() ?: ""
        val nlBefore = before.lastIndexOf('\n')
        val nlAfter = after.indexOf('\n')
        return BoundScan(
            toStart = before.length - (nlBefore + 1),
            toEnd = if (nlAfter >= 0) nlAfter else after.length,
            foundStart = nlBefore >= 0, foundEnd = nlAfter >= 0,
            sawStart = nlBefore >= 0 || before.length < LINE_SCAN,
            sawEnd = nlAfter >= 0 || after.length < LINE_SCAN
        )
    }

    /** Same idea as [lineBounds] but the boundary is a blank line ("\n\n"). */
    private fun paragraphBounds(ic: android.view.inputmethod.InputConnection): BoundScan? {
        val before = ic.getTextBeforeCursor(LINE_SCAN, 0)?.toString() ?: return null
        val after = ic.getTextAfterCursor(LINE_SCAN, 0)?.toString() ?: ""
        val pBefore = before.lastIndexOf("\n\n")
        val pAfter = after.indexOf("\n\n")
        return BoundScan(
            toStart = if (pBefore >= 0) before.length - (pBefore + 2) else before.length,
            toEnd = if (pAfter >= 0) pAfter else after.length,
            foundStart = pBefore >= 0, foundEnd = pAfter >= 0,
            sawStart = pBefore >= 0 || before.length < LINE_SCAN,
            sawEnd = pAfter >= 0 || after.length < LINE_SCAN
        )
    }

    /** True for a "word" character per this file's existing convention
     *  (matches [hostSelectWord]'s own local `isWord`). */
    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '\''

    /** Shared body of `AndroidBridge.commitText`/[ToolsHost.commitText].
     *  [measureLatency] is false for the tools-panel path: [InputLatencyProbe]
     *  keys its "webview"/"native" buffers off a matching [InputLatencyProbe.onTouchDown]
     *  the tools panel never fires, so sampling here would attribute a stale
     *  or bogus span to the wrong engine's bucket rather than just doing
     *  nothing — worse than not sampling at all. */
    private fun doCommitText(text: String, measureLatency: Boolean = true) {
        currentInputConnection?.commitText(text, 1)
        if (measureLatency) InputLatencyProbe.onCommit("webview")
        // P8.1 — the authorship ledger; see AndroidBridge.commitText's own doc
        // for the full reasoning (unchanged by this move).
        noteAuthored(text)
        reportTouch2Char()
        MacroRecorder.record("commitText", text)
    }

    /** Shared body of `AndroidBridge.commitPastedText`/[ToolsHost.commitPastedText].
     *  Deliberately NOT a [MacroRecorder.record] site — `commitPastedText` is
     *  excluded from [MacroMath.HOOK_METHODS] on purpose (see that list's own
     *  doc): a macro replays the user's OWN authored keystrokes, never text
     *  recalled from elsewhere. */
    private fun doCommitPastedText(text: String) {
        currentInputConnection?.commitText(text, 1)
        clearAuthored()
    }

    /** Shared body of `AndroidBridge.typeKey`/[ToolsHost.typeKey]. */
    private fun doTypeKey(ch: String) {
        val ic = currentInputConnection ?: return
        val c = ch.firstOrNull()
        val code = when (c) {
            in '0'..'9' -> KeyEvent.KEYCODE_0 + (c!! - '0')
            in 'a'..'z' -> KeyEvent.KEYCODE_A + (c!! - 'a')
            in 'A'..'Z' -> KeyEvent.KEYCODE_A + (c!! - 'A')
            else -> 0
        }
        if (ch.length == 1 && code != 0) {
            val meta = if (c in 'A'..'Z') KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
            val t = android.os.SystemClock.uptimeMillis()
            ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
            ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
        } else {
            ic.commitText(ch, 1)
        }
        noteAuthored(ch)   // P8.1 — see doCommitText
        reportTouch2Char()
        MacroRecorder.record("typeKey", ch)
    }

    /** Shared body of `AndroidBridge.deleteBack`/[ToolsHost.deleteBack]. */
    private fun doDeleteBack() {
        val ic = currentInputConnection ?: return
        val sel = ic.getSelectedText(0)
        if (!sel.isNullOrEmpty()) {
            ic.commitText("", 1)   // clear the selection
            noteSelectionLoss(sel.toString())
        } else {
            noteBackwardLoss(deleteCodePointBefore(ic))
        }
        MacroRecorder.record("deleteBack")
    }

    /**
     * Backspace over ONE code point, not one UTF-16 unit: `deleteSurroundingText(1, 0)` on a 4-byte emoji removes only
     * its low surrogate and leaves a lone high half in the user's text (a tofu box the next backspace has to clear).
     * `deleteSurroundingTextInCodePoints` is a single call, so the hot backspace path gains no IPC; an editor whose
     * connection does not implement it (returns false) gets the old one-unit delete. Returns the UTF-16 units the
     * recovery ledger should treat as lost.
     */
    private fun deleteCodePointBefore(ic: android.view.inputmethod.InputConnection): Int {
        val units = synchronized(recoveryLock) {
            val n = authoredTail.length
            if (n >= 2 && Character.isLowSurrogate(authoredTail[n - 1]) && Character.isHighSurrogate(authoredTail[n - 2])) 2 else 1
        }
        if (!runCatching { ic.deleteSurroundingTextInCodePoints(1, 0) }.getOrDefault(false)) {
            ic.deleteSurroundingText(1, 0)
            return 1
        }
        return units
    }

    /** Shared body of `AndroidBridge.deleteForward`/[ToolsHost.deleteForward]. */
    private fun doDeleteForward() {
        val ic = currentInputConnection ?: return
        val sel = ic.getSelectedText(0)
        if (!sel.isNullOrEmpty()) ic.commitText("", 1)   // clear the selection
        else ic.deleteSurroundingText(0, 1)
        MacroRecorder.record("deleteForward")
    }

    /** Shared body of `AndroidBridge.getSelectionInfo`/[ToolsHost.getSelectionInfo]. */
    private fun doGetSelectionInfo(): String {
        val unknown = """{"start":-1,"end":-1,"hasSelection":false,"lineStart":-1,"lineEnd":-1}"""
        val ic = currentInputConnection ?: return unknown
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull() ?: return unknown
        val start = et.selectionStart
        val end = et.selectionEnd
        if (start < 0 || end < 0) return unknown
        val b = lineBounds(ic)
        val lineStart = if (b != null) (start - b.toStart).coerceAtLeast(0) else -1
        val lineEnd = if (b != null) (end + b.toEnd) else -1
        val o = JSONObject()
        o.put("start", start); o.put("end", end)
        o.put("hasSelection", start != end)
        o.put("lineStart", lineStart); o.put("lineEnd", lineEnd)
        return o.toString()
    }

    /** Shared body of `AndroidBridge.openSettingsSection`/[ToolsHost.openSettingsSection]
     *  and [ToolsHost.openProSettings]: [anchor] names a group header in that
     *  section to scroll to, [proFeature] a locked perk for Settings' Pro toast.
     *  A deep link reuses a live Settings on top of its task, so it reaches
     *  [SettingsActivity.onNewIntent]: keyboard-launched Settings intents
     *  are all filterEquals-identical (extras don't count), so with NEW_TASK
     *  alone a task rooted on an earlier one was just brought to front and
     *  the link ignored. Not CLEAR_TOP: that would finish whatever the user
     *  opened from Settings on top of it (Dictionary, the typing game). */
    private fun doOpenSettingsSection(section: String, anchor: String? = null, proFeature: String? = null, pickGif: Boolean = false) {
        val i = Intent(this, SettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (section.isNotBlank() || anchor != null) {
            i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        if (section.isNotBlank()) i.putExtra("section", section)
        anchor?.let { i.putExtra("anchor", it) }
        proFeature?.let { i.putExtra("pro_feature", it) }
        if (pickGif) i.putExtra("pick_gif", true)
        startActivity(i)
    }

    /** Shared body of `AndroidBridge.addNeverCorrectWord`/[ToolsHost.addNeverCorrectWord].
     *  [NeverCorrectStats.bump] runs on EVERY call, including a [word] already in the
     *  `no_correct` list — a repeat revert of the same word is exactly the usage-frequency
     *  signal that store exists to capture (see its own doc), so it must fire before the
     *  early-return below, not after it. The CSV pref write itself still only happens once
     *  per word, same as before. */
    private fun doAddNeverCorrectWord(w: String) {
        val word = w.trim().lowercase()
        if (!word.matches(Regex("[a-z']{1,32}"))) return
        val p = getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        NeverCorrectStats.bump(p, word)
        val existing = (p.getString("no_correct", "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (word in existing) return
        p.edit().putString("no_correct", (existing + word).joinToString(",")).apply()
    }

    /** Shared body of `AndroidBridge.learnedWords`/[ToolsHost.learnedWords]. */
    private fun doLearnedWords(): String = prefs().getString("learned_words", "{}") ?: "{}"

    /** Shared body of `AndroidBridge.saveLearnedWords`/[ToolsHost.saveLearnedWords]. */
    private fun doSaveLearnedWords(json: String) {
        if (json.length > 131072) return
        if (runCatching { org.json.JSONObject(json) }.isFailure) return
        prefs().edit().putString("learned_words", json).apply()
    }

    /** Shared body of `AndroidBridge.setLang2`/[ToolsHost.setLang2]. */
    private fun doSetLang2(v: String) {
        if (v !in setOf("off", "hi", "es", "fr", "de", "it", "pt", "nl", "pl", "tr", "id", "ro")) return
        val p = prefs()
        val cur = p.getString("lang2", "off") ?: "off"
        val e = p.edit().putString("lang2", v)
        if (cur != "off" && v == "off") e.putString("lang2_last", cur)
        e.apply()
    }

    /** Shared body of `AndroidBridge.setDictLang`/[ToolsHost.setDictLang]. */
    private fun doSetDictLang(v: String) {
        if (v !in MultiLangDict.LANGS.map { it.code }.toSet()) return
        prefs().edit().putString("dict_lang", v).apply()
    }

    /** Shared body of [ToolsHost.dictLang] -- the read side of
     *  [doSetDictLang], validated the same way so a stale/foreign pref
     *  value can never leak into a tab as a "language" it doesn't know. */
    private fun doDictLang(): String {
        val saved = prefs().getString("dict_lang", MultiLangDict.ENGLISH) ?: MultiLangDict.ENGLISH
        return if (saved in MultiLangDict.LANGS.map { it.code }.toSet()) saved else MultiLangDict.ENGLISH
    }

    /** Shared body of `AndroidBridge.lastLang2`/[ToolsHost.lastLang2]. */
    private fun doLastLang2(): String = prefs().getString("lang2_last", "") ?: ""

    /** Shared body of `AndroidBridge.setFloatMode`/[ToolsHost.setFloatMode]. */
    private fun doSetFloatMode(on: Boolean): String {
        if (on) {
            val why = floatBlockReason()
            if (why.isNotEmpty()) return why
        }
        post("setFloatMode") { setFloatMode(on) }
        return "ok"
    }

    /** Shared body of `AndroidBridge.insertGif`/[ToolsHost.insertGif] — also
     *  the recursion target for [doInsertGifOnline] (mirrors the original
     *  bridge's own `insertGif(name)` self-call). */
    private fun doInsertGif(name: String) {
        val ic = currentInputConnection ?: return
        val ei = currentInputEditorInfo ?: return
        val f = java.io.File(gifsDir(), name)
        if (!f.exists()) return
        analyticsSafe { AnalyticsCollector.get(this).used(AnalyticsKeys.GIF_N) }
        val mimes = androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(ei)
        val accepts = mimes.any { android.content.ClipDescription.compareMimeTypes("image/gif", it) }
        if (!accepts) {
            Toast.makeText(this, "This field can’t accept GIFs.", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = runCatching {
            androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        }.getOrNull() ?: return
        val info = androidx.core.view.inputmethod.InputContentInfoCompat(
            uri, android.content.ClipDescription("gif", arrayOf("image/gif")), null)
        runCatching {
            androidx.core.view.inputmethod.InputConnectionCompat.commitContent(
                ic, ei, info,
                androidx.core.view.inputmethod.InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        }
        clearAuthored()   // P8.1 — see AndroidBridge.insertGif's own doc
    }

    /** Shared body of `AndroidBridge.gifSearchOnline`/[ToolsHost.gifSearchOnline]. */
    private fun doGifSearchOnline(query: String) {
        if (!RemoteGif.enabled(prefs())) { pushGifSearchResults("[]"); return }
        RemoteGif.search(prefs(), query,
            onResult = { hits ->
                val arr = org.json.JSONArray()
                hits.forEach { h ->
                    arr.put(org.json.JSONObject().put("id", h.id).put("thumb", h.thumbUrl).put("full", h.fullUrl))
                }
                pushGifSearchResults(arr.toString())
            },
            onError = { msg -> pushGifSearchError(msg) }
        )
    }

    /** Shared body of `AndroidBridge.insertGifOnline`/[ToolsHost.insertGifOnline]. */
    private fun doInsertGifOnline(url: String) {
        if (!RemoteGif.enabled(prefs())) return
        RemoteGif.fetchBytes(url,
            onResult = { bytes ->
                post("insertGifOnline") {
                    val name = "online_${System.nanoTime()}.gif"
                    val f = java.io.File(gifsDir(), name)
                    runCatching { f.writeBytes(bytes) }.onFailure { return@post }
                    doInsertGif(name)
                }
            },
            onError = { }
        )
    }

    /** Shared body of `AndroidBridge.insertSticker`/[ToolsHost.insertSticker]. */
    private fun doInsertSticker(name: String) {
        val ic = currentInputConnection ?: return
        val ei = currentInputEditorInfo ?: return
        val f = java.io.File(stickersDir(), name)
        if (!f.exists()) return
        analyticsSafe { AnalyticsCollector.get(this).used(AnalyticsKeys.STICKER_N) }
        val mime = when (f.extension.lowercase()) {
            "webp" -> "image/webp"
            "jpg", "jpeg" -> "image/jpeg"
            else -> "image/png"
        }
        val mimes = androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(ei)
        val accepts = mimes.any { android.content.ClipDescription.compareMimeTypes(mime, it) }
        if (!accepts) {
            Toast.makeText(this, "This field can’t accept images.", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = runCatching {
            androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        }.getOrNull() ?: return
        val info = androidx.core.view.inputmethod.InputContentInfoCompat(
            uri, android.content.ClipDescription("sticker", arrayOf(mime)), null)
        runCatching {
            androidx.core.view.inputmethod.InputConnectionCompat.commitContent(
                ic, ei, info,
                androidx.core.view.inputmethod.InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        }
    }

    /** Shared insert-a-PNG-signature body: `AndroidBridge.insertSignature`
     *  base64-decodes its `dataUrl` and calls this; [ToolsHost.insertSignaturePng]
     *  already has raw bytes (see that method's own "no `<canvas>`" doc) and
     *  calls it directly. */
    private fun doInsertSignatureBytes(bytes: ByteArray) {
        val ic = currentInputConnection ?: return
        val ei = currentInputEditorInfo ?: return
        val f = java.io.File(gifsDir(), "sig_${System.nanoTime()}.png")
        runCatching { f.outputStream().use { it.write(bytes) } }
        val mimes = androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(ei)
        val accepts = mimes.any { android.content.ClipDescription.compareMimeTypes("image/png", it) }
        if (!accepts) {
            Toast.makeText(this, "This field can’t accept images.", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = runCatching {
            androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        }.getOrNull() ?: return
        val info = androidx.core.view.inputmethod.InputContentInfoCompat(
            uri, android.content.ClipDescription("signature", arrayOf("image/png")), null)
        runCatching {
            androidx.core.view.inputmethod.InputConnectionCompat.commitContent(
                ic, ei, info,
                androidx.core.view.inputmethod.InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        }
        clearAuthored()   // P8.1 — see AndroidBridge.insertSignature's own doc
    }

    /** Shared write-a-PNG-sticker-to-disk body: `AndroidBridge.saveSticker`
     *  base64-decodes its `dataUrl` and calls this, discarding the returned
     *  name (its own signature is `Unit`, unlike [ToolsHost.saveStickerPng} —
     *  see that method's own "no `<canvas>`" doc for why the native path
     *  needs the name back and the WebView one never did). Returns the new
     *  file's name, or `""` on write failure. */
    private fun doWriteStickerPng(bytes: ByteArray): String {
        val name = "sticker_${System.nanoTime()}.png"
        val f = java.io.File(stickersDir(), name)
        val ok = runCatching { f.outputStream().use { it.write(bytes) } }.isSuccess
        return if (ok) name else ""
    }

    /** Shared body of `AndroidBridge.recognizeInk`/[ToolsHost.recognizeInk]. */
    private fun doRecognizeInk(payload: String) {
        InkRecognizer.recognize(this, payload,
            { text -> pushInkResult(text) },
            { reason -> pushInkError(reason) })   // reason: parse|download|recognize|blank
    }

    /** Shared body of `AndroidBridge.aiSupported`/[ToolsHost.aiSupported]. */
    private fun doAiSupported(): Boolean =
        AiEngine.isSupported(this) || RemoteAi.enabled(prefs()) || localModelEnabled(prefs())

    /** Shared body of `AndroidBridge.aiRewrite`/[ToolsHost.aiRewrite]. */
    private fun doAiRewrite(text: String, tone: String) {
        if (currentPrivateMode) return
        val p = prefs()
        // Pro perk ("On-device AI tools") — the JS tab already gates the UI;
        // this backstop stops a stale/forged CFG from invoking it anyway.
        if (!p.getBoolean("pro_unlocked", false)) { pushAiError("Clackpad Pro perk"); return }
        if (RemoteAi.enabled(p)) {
            RemoteAi.rewrite(this, RemoteAi.configFrom(p), text, tone,
                { pushAiRewrite(it) }, { pushAiError(it) })
            return
        }
        if (localModelEnabled(p)) {
            localModelRewrite(text, tone, { pushAiRewrite(it) }, { pushAiError(it) })
            return
        }
        val e = AiEngine.get(this)
        if (tone == "grammar")
            e.proofread(text, { pushAiRewrite(it) }, { pushAiError(it) })
        else
            e.rewrite(text, tone, { pushAiRewrite(it) }, { pushAiError(it) })
    }

    /** Shared body of `AndroidBridge.translateText`/[ToolsHost.translateText]. */
    private fun doTranslateText(text: String) {
        val p = prefs()
        val target = p.getString("translate_lang", "es") ?: "es"
        val targetName = TRANSLATE_LANG_NAMES[target] ?: "Spanish"
        if (RemoteAi.enabled(p)) {
            RemoteAi.translate(this, RemoteAi.configFrom(p), text, targetName,
                { pushAiRewrite(it) }, { pushAiError(it) })
            return
        }
        if (LocalModelAi.enabled(this, p)) {
            LocalModelAi.translate(this, text, targetName, { pushAiRewrite(it) }, { pushAiError(it) })
            return
        }
        // item6-x1 — the target language pack is ensured (downloaded if
        // missing) as its own explicit step BEFORE the actual translate
        // request, rather than letting TranslateEngine.translate's own
        // inline downloadModelIfNeeded silently stall the caller. A pack
        // fetch failure surfaces through the SAME onError channel a
        // translate failure would — the AI sheet already renders that as an
        // error state (item6-i) — while a successful fetch simply proceeds
        // straight into the real translate call.
        TranslateEngine.ensureModel(target,
            onReady = { TranslateEngine.translate(text, target, { pushAiRewrite(it) }, { pushAiError(it) }) },
            onError = { pushAiError(it) })
    }

    /** Shared body of `AndroidBridge.autoTranslate`/[ToolsHost.autoTranslate]. */
    private fun doAutoTranslate(source: String) {
        val p = prefs()
        // Pro backstop, same shape as doAiRewrite/doAiComplete.
        if (!p.getBoolean("pro_unlocked", false)) return
        if ((p.getString("auto_translate", "off") ?: "off") == "off") return
        val src = source.trim()
        if (src.length < 2) return
        val target = p.getString("translate_lang", "es") ?: "es"
        TranslateEngine.translate(src, target,
            { out -> post("autoTranslate") { applyAutoTranslation(src, out) } },
            { /* silent — see AndroidBridge.autoTranslate's own doc */ })
    }

    /**
     * migration/auto-translate — native trigger for keyboard.html's
     * `maybeAutoTranslate()` (assets/keyboard.html:9189-9211): the boundary
     * this feature had ZERO native call site for (its two existing entry
     * points, `AndroidBridge.autoTranslate`/[ToolsHost.autoTranslate], are
     * only ever reached from the WebView bridge or a manual tools-panel
     * action — nothing on the typing path ever called either).
     * [nativeListener]'s [NativeKeyboardListener.onTypingBoundary] fires
     * this at the exact points [NativeKeyboardView]/[NativeLandscapeKeyboardView]'s
     * own private `autoCapFromTail` already are — see that hook's own kdoc
     * for why NOT `onFieldStart`.
     *
     * Reads a real field window (bounded like [doProofread]'s own 4000-char
     * read) rather than keyboard.html's own privileged, unbounded, synchronous
     * `typedBuffer` — see [computeAutoTranslateSegment]'s own doc for why
     * that field read is safe immediately after the same edit that closed
     * the boundary. [doAutoTranslate] itself still re-checks pro_unlocked/
     * auto_translate/segment-length; wrapped in [runCatching] because this
     * now runs on every ordinary sentence/paragraph boundary during live
     * typing — a crash reaching ML Kit here would kill the IME process on
     * the very next sentence anyone typed, the exact F8b risk
     * `AndroidBridge.autoTranslate`'s own `runCatching` already guards
     * against for its one (dead) call site; this hot-path call site needs
     * the same guard even more.
     */
    private fun maybeAutoTranslateBoundary() {
        val seg = computeAutoTranslateSegment() ?: return
        atrLast = seg
        runCatching { doAutoTranslate(seg) }
            .onFailure { android.util.Log.e("Clackpad", "auto-translate boundary failed", it) }
    }

    /**
     * The gating/regex/dedup half of [maybeAutoTranslateBoundary], pulled out
     * so it can be verified against a REAL field in a test without reaching
     * into [TranslateEngine]'s on-device ML Kit call — that needs a real
     * device/Play-Services stack and cannot run under Robolectric (see
     * HorizKeebServiceAutoTranslateBoundaryTest's own header). Does NOT
     * update [atrLast] itself (the caller does, right before actually firing
     * the translate) so calling this more than once without a real boundary
     * change keeps reporting the same armed segment rather than seeing its
     * own prior call as already "handled".
     *
     * The field read below happens AFTER the very commit that closed the
     * boundary has already gone through this SAME `InputConnection` — unlike
     * keyboard.html's WebView-bridge round trip (postMessage into the
     * embedding app, genuinely async), there is no separate process/thread
     * hop here for it to race: [HorizKeebService.onPrefixChanged]'s own
     * smart-chip probe already reads the field straight back this way, right
     * after every character commits, with no staleness issue.
     */
    internal fun computeAutoTranslateSegment(): String? {
        val p = prefs()
        val mode = p.getString("auto_translate", "off") ?: "off"
        val privateOrSensitive = currentPrivateMode || isSensitiveField(currentInputEditorInfo)
        if (!autoTranslateEligible(p.getBoolean("pro_unlocked", false), mode, privateOrSensitive)) return null
        val text = currentInputConnection?.getTextBeforeCursor(4000, 0)?.toString() ?: return null
        return AutoTranslateBoundary.closedSegment(text, mode, atrLast)
    }

    /** Shared body of `AndroidBridge.aiComplete`/[ToolsHost.aiComplete]. */
    private fun doAiComplete(context: String) {
        if (currentPrivateMode) return
        val p = prefs()
        if (!p.getBoolean("pro_unlocked", false)) { pushAiComplete("[]"); return }
        if (RemoteAi.enabled(p)) {
            RemoteAi.complete(this, RemoteAi.configFrom(p), context,
                { pushAiComplete(jsonStringArray(listOf(it))) }, { pushAiComplete("[]") })
            return
        }
        if (localModelEnabled(p)) {
            localModelComplete(context,
                { pushAiComplete(jsonStringArray(listOf(it))) }, { pushAiComplete("[]") })
            return
        }
        AiEngine.get(this).smartReply(context) { list -> pushAiComplete(jsonStringArray(list)) }
    }

    /** Shared body of `AndroidBridge.clipHistory`/[ToolsHost.clipHistory]. */
    private fun doClipHistory(): String {
        purgeExpiredClips()
        return clipHistoryJson()
    }

    /** Shared body of `AndroidBridge.clipPin`/[ToolsHost.clipPin]. */
    private fun doClipPin(id: String, pinned: Boolean, revealed: Boolean) = synchronized(clipLock) {
        val idx = clipHistory.indexOfFirst { it.id == id }
        if (idx < 0) return@synchronized
        val item = clipHistory[idx]
        if (pinned && item.sensitive && !revealed) return@synchronized
        clipHistory[idx] = item.copy(pinned = pinned)
        saveClipHistory()
    }

    /** Shared body of `AndroidBridge.clipDelete`/[ToolsHost.clipDelete]. */
    private fun doClipDelete(id: String) = synchronized(clipLock) {
        clipHistory.removeAll { it.id == id }
        saveClipHistory()
    }

    /** Shared body of `AndroidBridge.clipClear`/[ToolsHost.clipClear]. */
    private fun doClipClear() = synchronized(clipLock) {
        clipHistory.clear()
        saveClipHistory()
    }

    /** Shared body of `AndroidBridge.gifList`/[ToolsHost.gifList]. */
    private fun doGifList(): String {
        // No-op once seeded (one pref read); if onCreate's background seed is still copying this
        // waits for it, so the list is never the empty/half one a first open would otherwise show.
        runCatching { DefaultGifs.seedIfNeeded(this, prefs(), gifsDir()) }
        val files = gifsDir().listFiles { f -> f.isFile && f.name.endsWith(".gif", true) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
        val arr = org.json.JSONArray()
        files.forEach { arr.put(it.name) }
        return arr.toString()
    }

    /** Shared body of `AndroidBridge.stickerList`/[ToolsHost.stickerList]. */
    private fun doStickerList(): String {
        val exts = setOf("png", "webp", "jpg", "jpeg")
        val files = stickersDir().listFiles { f -> f.isFile && exts.contains(f.extension.lowercase()) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
        val arr = org.json.JSONArray()
        files.forEach { arr.put(it.name) }
        return arr.toString()
    }

    /** Shared body of `AndroidBridge.setVoiceHoldMode`/[ToolsHost.setVoiceHoldMode]. */
    private fun doSetVoiceHoldMode(on: Boolean) {
        prefs().edit().putBoolean("voice_hold_mode", on).apply()
    }

    /** Shared body of `AndroidBridge.recoveryHistory`/[ToolsHost.recoveryHistory]. */
    private fun doRecoveryHistory(): String {
        if (currentPrivateMode) return "[]"
        refreshRecoveryTtl()
        if (recoveryTtlMs == 0L) return "[]"
        return recoveryHistoryJson()
    }

    /** Shared body of `AndroidBridge.recoveryDelete`/[ToolsHost.recoveryDelete]. */
    private fun doRecoveryDelete(id: String) {
        synchronized(recoveryLock) { recoveryItems.removeAll { it.id == id } }
    }

    /** Shared body of `AndroidBridge.setFloatPreset`/[ToolsHost.setFloatPreset];
     *  named distinctly from the outer [setFloatPreset] it calls (the real
     *  Unit-returning implementation) so a [ToolsHost] override of the same
     *  interface method name can call this without shadowing itself. */
    private fun doSetFloatPreset(i: Int) {
        post("setFloatPreset") { setFloatPreset(i.coerceIn(0, 2)) }
    }

    inner class AndroidBridge {

        /** Commit printable text into the focused field. */
        @JavascriptInterface
        fun commitText(text: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            lastSelfEditMs = System.currentTimeMillis()
            post("commitText") { doCommitText(text) }
          }.onFailure { android.util.Log.e("Clackpad", "bridge commitText() failed", it) }
        }

        /**
         * P8.1 — commit text this keyboard did NOT author. Same InputConnection
         * call as [commitText]; the ONLY difference is what it tells the
         * authorship ledger, which is exactly why it is a separate method rather
         * than a flag on a hot path.
         *
         * WHY IT EXISTS. `commitText` is the shared "put characters in the field"
         * bridge method, and several of its callers are not typing at all: the
         * scrub-clear Undo hands back the WHOLE previous field contents (which
         * `clearField` read with getExtractedText and which therefore includes
         * pasted, autofilled and pre-existing text), and the Clipboard tab /
         * trackpad clip strip / Recovery tab insert stored text — including clips
         * ClipSensitivity flagged as card numbers or OTPs. Routing those through
         * `noteAuthored` would let the ledger adopt them, and a later backspace
         * run over the inserted text would promote them into the recovery buffer.
         * That would falsify the feature's headline structural guarantee ("the
         * buffer cannot contain text the keyboard did not author") and four
         * separate user-facing claims (docs/privacy.md, docs/data-safety.md, the
         * Settings hint, the in-keyboard explainer). Provenance has to be decided
         * by the CALLER, because only the caller knows where the characters came
         * from.
         *
         * Ledger effect: [clearAuthored] — the same treatment `keyCombo('v')`
         * (system paste) already gets, and for the same reason. It is not merely
         * "do not append": after foreign text lands, the ledger no longer
         * describes what precedes the caret at all, so it must be dropped, and
         * any still-open coalescing loss sealed. Deliberately NOT
         * [noteAuthored]'s no-op-on-empty shape: a zero-length insert cannot
         * happen from these call sites, and clearing is always safe.
         *
         * Privacy: strictly reduces what the buffer can hold. Reads nothing.
         */
        @JavascriptInterface
        fun commitPastedText(text: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            lastSelfEditMs = System.currentTimeMillis()
            // Deliberately no reportTouch2Char(): the touch→character span is the
            // TYPING latency budget (PERF_BUDGETS.md), and a panel tap that
            // inserts a stored clip is not a keystroke. Sampling it would quietly
            // pollute the p50/p95 the budget is defended with.
            post("commitPastedText") { doCommitPastedText(text) }
          }.onFailure { android.util.Log.e("Clackpad", "bridge commitPastedText() failed", it) }
        }

        /**
         * P8.1 — the restore half of swipe-to-delete: keyboard.html's horizontal
         * swipe gesture calls [deleteBack] as the finger travels left and puts a
         * character back for each step it travels right again
         * (attachSwipeGesture / attachLandSwipeDelete). This is that put-back.
         *
         * WHY IT IS NOT [commitText]. The ledger's coalescing window is still
         * open when the restore arrives, and a character that was deleted and
         * immediately un-deleted was never actually lost — sealing it into a
         * recovery entry would retain text the user still has. The put-back
         * therefore *un-records* the head of the open loss instead of sealing it.
         *
         * WHY IT IS AN EXPLICIT METHOD rather than a heuristic inside
         * [noteAuthored]. Inferring "this commit is a swipe restore" from the
         * committed text being a prefix of the open loss matches far more than
         * the gesture it was written for: deleting a run and then RETYPING it —
         * the single most ordinary thing a user does after a mis-hold of
         * backspace — reproduces exactly that shape, and would silently eat the
         * head of the pending entry (or shrink it below [RECOVERY_MIN_DELETE] and
         * discard it entirely), handing the user back a mangled fragment of their
         * own draft from the one feature whose whole job is not to do that.
         * Timing/length narrowing only shrinks that window; it cannot close it,
         * because the two cases are genuinely indistinguishable from the Kotlin
         * side. keyboard.html already KNOWS which one it is doing, so it says so.
         * One extra bridge method is a much better price than a safety net that
         * truncates.
         *
         * Falls back to ordinary authorship when the character is not in fact the
         * head of the open loss (keyboard.html's `typedBuffer` can drift from the
         * real field), so a mismatch degrades to "this is new text", never to a
         * wrong un-record.
         *
         * Privacy: strictly reduces what the buffer can hold. Reads nothing.
         */
        @JavascriptInterface
        fun restoreChar(ch: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            lastSelfEditMs = System.currentTimeMillis()
            post("restoreChar") {
                currentInputConnection?.commitText(ch, 1)
                noteRestored(ch)
                reportTouch2Char()
            }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge restoreChar() failed", it) }
        }

        /** Spoken key/word echo (value-add): speak `text` via on-device TTS.
         *  Fire-and-forget — JS only calls this when speech echo is enabled, so
         *  the engine is lazily created on first real use. */
        @JavascriptInterface
        fun speak(text: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            if (text.isBlank()) return
            post("speak") {
                ensureTts()
                if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "cp_echo")
            }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge speak() failed", it) }
        }

        /** Contextual smart-action chips (value-add): launch an implicit intent
         *  (tel:/mailto:/geo:/content://com.android.calendar/…) for a detected
         *  phone number, email, address or date. FLAG_ACTIVITY_NEW_TASK is
         *  required since a Service (not an Activity) is starting the intent. */
        @JavascriptInterface
        fun openUri(uri: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("openUri") {
                runCatching {
                    if (!IntentGuards.isSafeViewUri(uri)) return@runCatching   // keyboard.html asks; only plain link/call/mail/map schemes go out
                    val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri))
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                }
            }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge openUri() failed", it) }
        }

        /** Copy arbitrary text (e.g. a generated password) to the system clipboard
         *  without inserting it into the focused field. */
        @JavascriptInterface
        fun copyToClipboard(text: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("copyToClipboard") {
                runCatching {
                    clipManager()?.setPrimaryClip(android.content.ClipData.newPlainText("Clackpad", text))
                }
            }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge copyToClipboard() failed", it) }
        }

        /**
         * Type a single character as a real hardware KEY event when possible.
         * OTP / PIN fields are usually a row of separate single-char boxes that
         * auto-advance focus on `keydown` — commitText() never fires that, so the
         * cursor stays stuck in box 1. Sending a genuine KeyEvent (with the right
         * keyCode + unicode char) makes those web/native fields advance normally.
         * Falls back to commitText for anything that has no simple keycode.
         *
         * NB: we deliberately do NOT call performEditorAction(NEXT) to force the
         * advance. An IME can't tell a 1-char OTP box from a multi-digit number
         * field (both are NUMBER-class + actionNext) at the first digit, so forcing
         * it would jump focus away mid-entry on card / PIN / quantity fields. The
         * real KeyEvent below is the safe mechanism the boxes are designed for.
         */
        @JavascriptInterface
        fun typeKey(ch: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            lastSelfEditMs = System.currentTimeMillis()
            post("typeKey") { doTypeKey(ch) }
          }.onFailure { android.util.Log.e("Clackpad", "bridge typeKey() failed", it) }
        }

        /**
         * Delete backwards. If there's a SELECTION (e.g. a fully-selected URL in a
         * browser bar), delete the whole selection — deleteSurroundingText ignores
         * selections, which is why backspace appeared dead there. Otherwise delete
         * the single character before the cursor.
         */
        @JavascriptInterface
        fun deleteBack() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            lastSelfEditMs = System.currentTimeMillis()
            post("deleteBack") { doDeleteBack() }
          }.onFailure { android.util.Log.e("Clackpad", "bridge deleteBack() failed", it) }
        }

        /** Forward-delete (the "Delete" key, not Backspace) — the character AFTER
         *  the cursor instead of before. Bound to Ctrl+Backspace. */
        @JavascriptInterface
        fun deleteForward() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            lastSelfEditMs = System.currentTimeMillis()
            post("deleteForward") { doDeleteForward() }
          }.onFailure { android.util.Log.e("Clackpad", "bridge deleteForward() failed", it) }
        }

        /** Move the cursor left (steps<0) or right (steps>0) by sending DPAD keys. */
        @JavascriptInterface
        fun moveCursor(steps: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("moveCursor") { hostMoveCursor(steps) }

          }.onFailure { android.util.Log.e("Clackpad", "bridge moveCursor() failed", it) }
        }

        /**
         * In-field "trackpad": move the cursor vertically (between lines) by
         * sending DPAD up/down. steps<0 = up, steps>0 = down.
         */
        @JavascriptInterface
        fun moveCursorVert(steps: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("moveCursorVert") { hostMoveCursorVert(steps) }

          }.onFailure { android.util.Log.e("Clackpad", "bridge moveCursorVert() failed", it) }
        }

        /**
         * Ctrl+<letter> command from the on-screen ctrl key — copy/paste/cut/
         * select-all/undo/redo. Sent as a hardware-style key event with CTRL meta.
         */
        @JavascriptInterface
        fun keyCombo(ch: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("keyCombo") {
                val ic = currentInputConnection ?: return@post
                val c = ch.lowercase().firstOrNull() ?: return@post
                // Resolve the letter through the user's combo map (Config > Layout >
                // Ctrl Key Combos); the built-in A/C/V/X/Z/Y assignments are the default.
                val action = runCatching {
                    org.json.JSONObject(prefs().getString("ctrl_combos", "") ?: "")
                        .optString(c.toString(), "")
                }.getOrDefault("").ifEmpty {
                    when (c) {
                        'a' -> "selectall"; 'c' -> "copy"; 'v' -> "paste"
                        'x' -> "cut"; 'z' -> "undo"; 'y' -> "redo"
                        else -> return@post
                    }
                }
                // Prefer the editor's own context-menu actions. A synthetic Ctrl+key
                // KeyEvent is silently ignored by many editors (notably Samsung One UI
                // text fields, e.g. the S24), so copy/paste/select-all appeared dead
                // there. performContextMenuAction routes through the editor's native
                // editing commands and works across apps. undo/redo IDs only exist on
                // API 33+, so fall back to the Ctrl chord there and on older platforms.
                val sdk = android.os.Build.VERSION.SDK_INT
                val menuId = when (action) {
                    "selectall" -> android.R.id.selectAll
                    "copy" -> android.R.id.copy
                    "paste" -> android.R.id.paste
                    "cut" -> android.R.id.cut
                    "undo" -> if (sdk >= 33) android.R.id.undo else 0
                    "redo" -> if (sdk >= 33) android.R.id.redo else 0
                    else -> return@post
                }
                // Cut (confirm-and-undo safety net, value-add): capture the selected
                // text BEFORE it's cut so the JS side can offer a tap-to-restore pill —
                // performContextMenuAction/the Ctrl chord fallback below don't return
                // what was removed, so this is the only point that can see it.
                if (action == "cut") {
                    val cutText = runCatching { ic.getSelectedText(0)?.toString() }.getOrNull()
                    if (menuId != 0) ic.performContextMenuAction(menuId)
                    else {
                        val code = if (c in 'a'..'z') KeyEvent.KEYCODE_A + (c - 'a') else return@post
                        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                        val t = android.os.SystemClock.uptimeMillis()
                        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
                        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
                    }
                    if (!cutText.isNullOrEmpty()) {
                        mainView?.evaluateJavascript(
                            "typeof onCutUndo==='function'&&onCutUndo(${jsStr(cutText)})", null)
                    }
                    return@post
                }
                // Smart paste (value-add): read the clipboard directly and let the JS
                // side clean it (trim, plain-ASCII quotes/dashes, strip URL tracking
                // params) before committing, instead of the raw native paste action.
                if (action == "paste" && prefs().getBoolean("smart_paste", true)) {
                    val clipText = runCatching {
                        clipManager()?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                    }.getOrNull()
                    if (!clipText.isNullOrEmpty()) {
                        mainView?.evaluateJavascript(
                            "typeof onSmartPaste==='function'&&onSmartPaste(${jsStr(clipText)})", null)
                        return@post
                    }
                }
                if (menuId != 0) { ic.performContextMenuAction(menuId); return@post }
                // Ctrl chord fallback (undo/redo on API < 33) with the pressed letter.
                val code = if (c in 'a'..'z') KeyEvent.KEYCODE_A + (c - 'a') else return@post
                val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                val t = android.os.SystemClock.uptimeMillis()
                ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
                ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
                // P8.1 — captures NOTHING, for every letter. Cut and paste-over-
                // selection destroy text we cannot see; undo/redo drive the HOST
                // app's own stack, which this keyboard neither mirrors nor hears
                // back from; and we cannot even confirm the app honoured Ctrl at
                // all. Select-all is included because whatever follows it will
                // replace the field opaquely. All we can honestly do is admit the
                // ledger no longer describes what precedes the caret.
                clearAuthored()
            }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge keyCombo() failed", it) }
        }

        /**
         * Ctrl+Shift+<letter> command (item R54-1) — the independent tier above
         * keyCombo(), resolved from the separate "ctrl_shift_combos" pref (no
         * built-in default letters; unmapped just returns). Only called for the
         * six InputConnection actions — the JS side handles the other four
         * (hidekb/emoji/tools/onehand) itself and never reaches this bridge call.
         * Mirrors keyCombo()'s own execution exactly, kept as its own method
         * rather than refactored into a shared helper so keyCombo() itself stays
         * untouched.
         */
        @JavascriptInterface
        fun keyComboShift(ch: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("keyComboShift") {
                val ic = currentInputConnection ?: return@post
                val c = ch.lowercase().firstOrNull() ?: return@post
                val action = runCatching {
                    org.json.JSONObject(prefs().getString("ctrl_shift_combos", "") ?: "")
                        .optString(c.toString(), "")
                }.getOrDefault("")
                if (action.isEmpty()) return@post
                val sdk = android.os.Build.VERSION.SDK_INT
                val menuId = when (action) {
                    "selectall" -> android.R.id.selectAll
                    "copy" -> android.R.id.copy
                    "paste" -> android.R.id.paste
                    "cut" -> android.R.id.cut
                    "undo" -> if (sdk >= 33) android.R.id.undo else 0
                    "redo" -> if (sdk >= 33) android.R.id.redo else 0
                    else -> return@post
                }
                if (menuId != 0) { ic.performContextMenuAction(menuId); return@post }
                val code = if (c in 'a'..'z') KeyEvent.KEYCODE_A + (c - 'a') else return@post
                val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or
                    KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                val t = android.os.SystemClock.uptimeMillis()
                ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
                ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
            }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge keyComboShift() failed", it) }
        }

        /**
         * Double-tap-to-select: select the word surrounding the cursor by
         * inspecting the text on each side and re-anchoring the selection.
         * Play-Store-safe — uses only InputConnection, no system pointer.
         */
        @JavascriptInterface
        fun selectWord() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("selectWord") { hostSelectWord() }

          }.onFailure { android.util.Log.e("Clackpad", "bridge selectWord() failed", it) }
        }

        /**
         * Begin a drag-select: anchor the selection at the current caret and note
         * the field length, so selectExtend can grow the selection with setSelection.
         */
        @JavascriptInterface
        fun selectStart() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("selectStart") { hostSelectStart() }

          }.onFailure { android.util.Log.e("Clackpad", "bridge selectStart() failed", it) }
        }

        /**
         * Extend the drag-selection by [steps] characters (<0 left, >0 right). Uses
         * InputConnection.setSelection so it works in every app, including Samsung
         * One UI where a synthetic Shift+DPAD KeyEvent is silently dropped. Falls back
         * to the Shift+DPAD chord only if setSelection is rejected.
         */
        @JavascriptInterface
        fun selectExtend(steps: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("selectExtend") { hostSelectExtend(steps) }

          }.onFailure { android.util.Log.e("Clackpad", "bridge selectExtend() failed", it) }
        }

        /**
         * One-shot cursor-context sync — called by the keyboard when a trackpad
         * drag ENDS, so suggestions/auto-cap catch up to the caret's final spot
         * once (the per-step updates are suppressed as self-edits, above).
         */
        @JavascriptInterface
        fun syncContext() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("syncContext") { hostSyncContext() }

          }.onFailure { android.util.Log.e("Clackpad", "bridge syncContext() failed", it) }
        }

        /** Dismiss the keyboard (configurable gesture action). */
        @JavascriptInterface
        fun hideKeyboard() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("hideKeyboard") { hostHideKeyboard() }

          }.onFailure { android.util.Log.e("Clackpad", "bridge hideKeyboard() failed", it) }
        }

        /** Select all text in the focused field. */
        @JavascriptInterface
        fun selectAll() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("selectAll") { hostSelectAll() }

          }.onFailure { android.util.Log.e("Clackpad", "bridge selectAll() failed", it) }
        }

        // ── P5.1 — trackpad editing-mode overlay (select/delete word·line·paragraph,
        // granular cursor jumps, live selection info for the overlay UI). NOTE: this
        // is the BUILD PLAN's Phase 5 ("the trackpad moat" — see
        // CLACKPAD_BUILD_PLAN.md/docs/REMAINING.md), NOT the same "Phase 5" labelling
        // used further down this file for the on-device-AI bridge (that's SCOPE.md's
        // own, unrelated phase numbering — see docs/ARCHITECTURE_NOTES.md §"Repo has a
        // SCOPE.md..." for the explicit disambiguation note future readers hit here).
        //
        // Design choice made throughout this block: every method below drives the
        // field with RELATIVE key events (DPAD / Shift+DPAD / Ctrl+DPAD / MOVE_HOME /
        // MOVE_END / PAGE_UP / PAGE_DOWN, all via [sendKey]) or [deleteSurroundingText]
        // — never an absolute-offset InputConnection#setSelection(start,end) call.
        // getExtractedText()'s selectionStart/selectionEnd ARE absolute-ish, but only
        // if the focused app's ExtractedText windowing (its `startOffset`) and its
        // setSelection() coordinate space agree with each other — exactly the kind of
        // "many apps report selection unreliably" mismatch the plan warns about, WebViews
        // and custom InputConnections being the most likely to get it wrong. Every app
        // that supports a soft keyboard already has to correctly implement basic DPAD
        // cursor movement (baseline expected IME behaviour), so relative navigation
        // degrades gracefully — worst case it stops short of the true target — rather
        // than risking a jump to a wrong, surprising absolute position. See the P5.1
        // build report / docs/ARCHITECTURE_NOTES.md for the full app-behaviour table.
        // ──────────────────────────────────────────────────────────────────────

        // sendKey() — the shared DPAD/MOVE_HOME/MOVE_END/PAGE_UP/PAGE_DOWN
        // key-down/up primitive every method in this block uses — moved to
        // the outer HorizKeebService class (this inner class still resolves
        // it unqualified) so the shared host-operations section above and
        // the native keyboard's listener can send the same key pairs. See
        // that outer declaration's own doc.

        /** Select the line the cursor is on: from the nearest preceding '\n' (or
         *  field start) to the nearest following '\n' (or field end), via relative
         *  DPAD+SHIFT navigation (see this section's header comment for why not
         *  setSelection). A field with NO '\n' anywhere (confirmed by [sawStart]/
         *  [sawEnd] both true with neither boundary found) is a single-line field —
         *  "the line" and "the whole field" are the same thing there, so this falls
         *  back to select-all rather than a no-op. An empty line selects nothing
         *  (harmless zero-width selection at the cursor). Leaves the caret untouched
         *  if there's no InputConnection or the scan itself fails. Very long lines:
         *  see [MAX_LINE_NAV]. */
        @JavascriptInterface
        fun selectLine() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("selectLine") { hostSelectLine() }
          }.onFailure { android.util.Log.e("Clackpad", "bridge selectLine() failed", it) }
        }

        /** Select the paragraph the cursor is on (bounded by blank lines "\n\n", or
         *  field start/end) — same mechanics and single-paragraph-field fallback as
         *  [selectLine], just with [paragraphBounds] instead of [lineBounds]. Doesn't
         *  special-case "\r\n" — Android soft-keyboard text fields overwhelmingly use
         *  bare '\n', so this is a documented, deliberately-unhandled edge case rather
         *  than added complexity for a case this codebase is unlikely to ever hit. */
        @JavascriptInterface
        fun selectParagraph() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("selectParagraph") { hostSelectParagraph() }
          }.onFailure { android.util.Log.e("Clackpad", "bridge selectParagraph() failed", it) }
        }

        /**
         * Extend (or, past the anchor, shrink-then-grow-the-other-way) the current
         * selection by ONE unit of [granularity] ("char"|"word"|"line") in
         * [direction] (-1 left/up, 1 right/down) — a single Shift(+Ctrl)+DPAD key
         * event pair per call, cheap enough to call rapidly from a drag gesture (see
         * this section's header comment; P5.2's trackpad drag calls this directly,
         * escalating [granularity] itself as the drag travels further from its
         * origin — see keyboard.html's attachOrb/flushSelDrag).
         *
         * P5.3 NOTE — code-convention word boundaries (camelCase/snake_case) were
         * evaluated and deliberately DEFERRED for "word" here, in [moveCursorBy],
         * and for [wordJump]: all three delegate word-stepping to the FOCUSED
         * APP's own Ctrl+DPAD handling rather than computing a boundary locally,
         * so there is no local boundary logic to make code-aware without instead
         * abandoning delegation and hand-walking the caret char-by-char to a
         * locally-computed subword boundary — a materially riskier rewrite of
         * working, low-latency methods (P5.2 in particular depends on "word"
         * staying a single cheap key-event pair for its 60fps drag budget) that
         * cannot be feel-tested without a device this pass has. It's also likely
         * lower-value than it first appears: many real code editors (VS Code,
         * Android Studio/IntelliJ) already do camelCase/snake_case-aware subword
         * navigation on Ctrl+Arrow themselves, so the app-delegated behaviour this
         * file already produces is often already code-convention-aware for free.
         * [deleteWord] below is the one method in this file that already scans
         * boundaries locally (not delegated) rather than sending Ctrl+Backspace/
         * Delete — it was left unchanged too, specifically so "delete word" and
         * "jump word" stay consistent with each other; special-casing only one of
         * the two would make identifier-editing feel inconsistent, not more
         * code-aware. P5.3's stated DoD ("entering a known editor package surfaces
         * editing mode without extra configuration") is about the badge-visibility
         * wiring in keyboard.html, not this — flagged here as a real nice-to-have
         * for a future pass with device access, not silently dropped.
         *
         * The anchor/focus tracking a real shift-drag needs is NOT hand-rolled here: holding Shift while pressing
         * arrow keys is baseline Android text-editing behaviour that (unlike
         * absolute setSelection offsets) every EditText/TextView-derived view
         * already implements the desktop-convention way — the anchor stays fixed at
         * wherever the selection started and the focus end moves/reverses with each
         * key, entirely inside the focused app's own InputConnection. "word" reuses
         * [wordJump]'s exact Ctrl+DPAD technique with Shift added (same confidence
         * caveats — see the build report's app-behaviour table). "line" is
         * Shift+DPAD_UP/DOWN, mirroring [moveCursorVert]. Unknown granularity is a
         * silent no-op (never throws, never guesses). */
        @JavascriptInterface
        fun extendSelection(granularity: String, direction: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("extendSelection") { hostExtendSelectionBy(granularity, direction) }

          }.onFailure { android.util.Log.e("Clackpad", "bridge extendSelection() failed", it) }
        }

        /**
         * Delete the word before ([direction]<0) or after (>=0) the cursor, via a
         * manual char-class boundary scan (same [isWordChar] rule as [selectWord])
         * + a single [android.view.inputmethod.InputConnection.deleteSurroundingText]
         * call — chosen over Ctrl+Backspace/Ctrl+Delete KeyEvents because
         * deleteSurroundingText is part of the MANDATORY InputConnection contract
         * (BaseInputConnection implements it even when an app overrides nothing
         * else), so it degrades gracefully everywhere, whereas a Ctrl-modified
         * KeyEvent only does anything if the RECEIVING app's own key handler chose
         * to interpret the modifier — soft-keyboard-reachable Ctrl+Backspace is a
         * code path many apps have simply never had reason to wire up. Matches
         * standard word-delete convention: trailing whitespace immediately
         * adjacent to the cursor is skipped first, then the word itself. A
         * non-word/non-space character right at the cursor (punctuation) deletes
         * just that one character, so the button never feels dead. Scans at most
         * 300 chars — long enough for any real word/URL/token, short enough to
         * never be a performance concern (a single getText call regardless). */
        @JavascriptInterface
        fun deleteWord(direction: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("deleteWord") { hostDeleteWord(direction) }
          }.onFailure { android.util.Log.e("Clackpad", "bridge deleteWord() failed", it) }
        }

        /** Delete the current line's own content — from the nearest preceding '\n'
         *  (or field start) to the nearest following '\n' (or field end) — using
         *  [lineBounds] + ONE deleteSurroundingText call (no key-event flood, no
         *  [MAX_LINE_NAV] cap needed: deleteSurroundingText(before,after) is a single
         *  IPC call no matter how large before/after are). Deliberately does NOT
         *  also eat the line's own trailing newline (so this doesn't merge the now-
         *  empty line with the next one) — the literal, least-surprising reading of
         *  "delete from line start to line end". A single-line field deletes its
         *  entire content (same "line == whole field" fallback as [selectLine]). */
        @JavascriptInterface
        fun deleteLine() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("deleteLine") { hostDeleteLine() }
          }.onFailure { android.util.Log.e("Clackpad", "bridge deleteLine() failed", it) }
        }

        /**
         * Move the cursor by [granularity] ("char"|"word"|"line"|"doc") in
         * [direction] (-1/1) — one key event pair per call (see this section's
         * header comment). "char" = plain DPAD (matches [moveCursor]'s per-step
         * behaviour). "word" = Ctrl+DPAD, identical technique to the existing
         * [wordJump] (two-finger swipe) — reused rather than re-invented. "line" =
         * plain DPAD_UP/DOWN, matching [moveCursorVert]. "doc" sends
         * KEYCODE_MOVE_HOME/MOVE_END with Ctrl held — the Ctrl+Home/Ctrl+End
         * convention for "start/end of the whole document", NOT a manual walk to
         * the field's true start/end: InputConnection has no API that reports a
         * field's true total length without either pulling arbitrarily large text
         * into memory (wasteful, and getTextBeforeCursor/getTextAfterCursor are
         * capped anyway so that wouldn't even be complete for a huge field) or
         * sending a huge number of individual DPAD events (the same latency problem
         * [MAX_LINE_NAV] documents). Whether Ctrl+Home/End actually reaches the true
         * document start/end, only line-start/end, or does nothing at all is up to
         * the focused app's own key handling — see the build report's app-behaviour
         * table; this is the best generic mechanism available, not a guarantee.
         * Unknown granularity is a silent no-op. */
        @JavascriptInterface
        fun moveCursorBy(granularity: String, direction: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("moveCursorBy") { hostMoveCursorBy(granularity, direction) }

          }.onFailure { android.util.Log.e("Clackpad", "bridge moveCursorBy() failed", it) }
        }

        /** Jump to the start ([direction]<0) or end (>=0) of the CURRENT line —
         *  KEYCODE_MOVE_HOME/MOVE_END with no modifier. Backs the overlay's explicit
         *  Home/End buttons; kept separate from [moveCursorBy] (whose "line"
         *  granularity means vertical line-to-line movement, matching
         *  [moveCursorVert]) rather than overloading that method's four-value enum
         *  with a fifth meaning — see the P5.1 build report for this naming call. */
        @JavascriptInterface
        fun moveCursorLine(direction: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("moveCursorLine") { hostMoveCursorLine(direction) }

          }.onFailure { android.util.Log.e("Clackpad", "bridge moveCursorLine() failed", it) }
        }

        /** Page Up ([direction]<0) / Page Down (>=0) — KEYCODE_PAGE_UP/PAGE_DOWN.
         *  Backs the overlay's Page-Up/Page-Down buttons. Honest expectation: plain
         *  single-line/short EditTexts have no "page" concept and will almost
         *  certainly ignore this entirely (harmless no-op); it's aimed at code
         *  editors, browsers and other apps with real scrollable multi-page text —
         *  see the build report's app-behaviour table. */
        @JavascriptInterface
        fun pageScroll(direction: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("pageScroll") { hostPageScroll(direction) }

          }.onFailure { android.util.Log.e("Clackpad", "bridge pageScroll() failed", it) }
        }

        /**
         * Current selection/cursor state as JSON `{start,end,hasSelection,
         * lineStart,lineEnd}` for the editing overlay to reflect real state.
         * `start`/`end` are the focused app's OWN [android.view.inputmethod.ExtractedText]
         * `selectionStart`/`selectionEnd`, reported AS-IS — i.e. relative to whatever
         * internal windowing that app applies (see `ExtractedText.startOffset`'s own
         * contract), not a verified true absolute document offset (this file
         * deliberately never constructs one — see this section's header comment).
         * `lineStart`/`lineEnd` are in that SAME coordinate space: `start` minus the
         * scanned distance back to the nearest '\n' (or field start), `end` plus the
         * scanned distance forward to the nearest '\n' (or field end) — so they're
         * internally consistent with `start`/`end` (useful for "column N of the
         * current line" style UI) even when not truly absolute. `hasSelection` is
         * `start != end`. All four fields are `-1`/`false` (an explicit "unknown"
         * sentinel, never a guessed 0) if the app won't answer getExtractedText, or
         * there's no focused field at all. These numbers are read-only display
         * data — NEVER feed them into your own setSelection call; use the other
         * methods in this section to actually move/extend the selection. Never
         * gated on [currentPrivateMode]: it returns only integers/booleans, never
         * field text. */
        @JavascriptInterface
        fun getSelectionInfo(): String = doGetSelectionInfo()

        /**
         * Enter behaviour matching the platform keyboards: a MULTI-LINE text field
         * (Instagram captions/comments, chat composers, notes …) always gets a real
         * newline — never the editor action — as does any field flagged
         * NO_ENTER_ACTION or without an explicit action. Only single-line fields with
         * a real action (Search, Go, Send, Done …) perform that action.
         */
        @JavascriptInterface
        fun pressEnter() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("pressEnter") { performEnter() }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge pressEnter() failed", it) }
        }

        /**
         * Called when the joystick nub crosses the direction threshold.
         * Sends one arrow key immediately, then repeats at ~10 Hz until [onArrowEnd].
         * direction: "N" | "S" | "E" | "W"
         */
        @JavascriptInterface
        fun onArrowStart(direction: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("onArrowStart") {
                stopJoyRepeat()
                currentJoyDir = direction
                sendArrow(direction)
                // FIX-CRASHES F8b — this Runnable is re-posted by the framework,
                // NOT through [post], so it needs its own guard: a throw here is
                // an uncaught exception on the main looper. On failure stop the
                // repeat rather than re-arming a Runnable that just threw — the
                // keyboard stays up and the next joystick push starts clean.
                val repeat = object : Runnable {
                    override fun run() {
                        if (currentJoyDir != direction) return
                        try {
                            sendArrow(direction)
                        } catch (t: Throwable) {
                            android.util.Log.e("Clackpad", "joystick arrow repeat failed; stopping repeat", t)
                            runCatching { stopJoyRepeat() }
                                .onFailure { e -> android.util.Log.w("Clackpad", "stopJoyRepeat() also failed", e) }
                            return
                        }
                        handler.postDelayed(this, REPEAT_INTERVAL_MS)
                    }
                }
                joyRepeat = repeat
                handler.postDelayed(repeat, INITIAL_REPEAT_DELAY_MS)
            }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge onArrowStart() failed", it) }
        }

        /** Called when the joystick nub returns to the dead zone or is released. */
        @JavascriptInterface
        fun onArrowEnd() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("onArrowEnd") { stopJoyRepeat() }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge onArrowEnd() failed", it) }
        }

        /**
         * Raw trackpad delta in CSS pixels from the WebView surface.
         * If Shizuku is connected, move the real system pointer; otherwise fall
         * back to scrubbing the *text* cursor (DPAD) so the pad is still useful.
         */
        @JavascriptInterface
        fun onTrackpadDelta(dx: Float, dy: Float) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            if (ShizukuMouseController.ready) {
                ShizukuMouseController.moveBy(dx * POINTER_GAIN, dy * POINTER_GAIN)
                return
            }
            post("onTrackpadDelta") {
                // Honour the trackpad sensitivity (smaller step = more sensitive).
                val sens = prefs().getFloat("pad_sens", 1.0f).coerceIn(0.4f, 2.2f)
                tpAccX += dx
                tpAccY += dy
                val stepX = 22f / sens
                while (kotlin.math.abs(tpAccX) >= stepX) {
                    val right = tpAccX > 0
                    sendArrow(if (right) "E" else "W")
                    tpAccX += if (right) -stepX else stepX
                }
                val stepY = 32f / sens
                while (kotlin.math.abs(tpAccY) >= stepY) {
                    val down = tpAccY > 0
                    sendArrow(if (down) "S" else "N")
                    tpAccY += if (down) -stepY else stepY
                }
            }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge onTrackpadDelta() failed", it) }
        }

        /**
         * Fired when the click or ⌥ alt button is tapped. With Shizuku, inject a
         * real pointer click; otherwise just clear any pending trackpad drift.
         */
        @JavascriptInterface
        fun onTrackpadClick(secondary: Boolean) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            if (ShizukuMouseController.ready) { hostPadClick(secondary); return }
            post("onTrackpadClick") { tpAccX = 0f; tpAccY = 0f }

          }.onFailure { android.util.Log.e("Clackpad", "bridge onTrackpadClick() failed", it) }
        }

        // ── Portrait cursor-mode trackpad (routes to Shizuku when ready) ──────

        /** JS asks whether a real system pointer is available this gesture. */
        @JavascriptInterface
        fun pointerReady(): Boolean = ShizukuMouseController.ready

        /** Move the real system pointer by a screen-pixel delta. */
        @JavascriptInterface
        fun padMove(dx: Float, dy: Float) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            ShizukuMouseController.moveBy(dx * POINTER_GAIN, dy * POINTER_GAIN)
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge padMove() failed", it) }
        }

        /** Primary/secondary click at the current pointer position. */
        @JavascriptInterface
        fun padClick(secondary: Boolean) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching { hostPadClick(secondary)
          }.onFailure { android.util.Log.e("Clackpad", "bridge padClick() failed", it) }
        }

        /** Scroll wheel at the current pointer position. */
        @JavascriptInterface
        fun padScroll(dx: Float, dy: Float) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching { ShizukuMouseController.scroll(dx, dy) 
          }.onFailure { android.util.Log.e("Clackpad", "bridge padScroll() failed", it) }
        }

        /** Pinch-zoom centred on the current pointer (factor>1 zooms in). */
        @JavascriptInterface
        fun padPinch(factor: Float) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching { ShizukuMouseController.pinch(factor) 
          }.onFailure { android.util.Log.e("Clackpad", "bridge padPinch() failed", it) }
        }

        /** Two-finger vertical swipe → media volume up (dir>0) / down. Shows the UI. */
        @JavascriptInterface
        fun volumeAdjust(dir: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("volumeAdjust") { hostVolumeAdjust(dir) }

          }.onFailure { android.util.Log.e("Clackpad", "bridge volumeAdjust() failed", it) }
        }

        /** Two-finger horizontal swipe → jump the caret one word right (dir>0) / left. */
        @JavascriptInterface
        fun wordJump(dir: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("wordJump") { hostWordJump(dir) }

          }.onFailure { android.util.Log.e("Clackpad", "bridge wordJump() failed", it) }
        }

        /**
         * Called by JS to store a colorway selection.
         * Placeholder — the JS will call this; Kotlin stores it in prefs.
         * The WebView applies it via CSS variable through evaluateJavascript.
         */
        @JavascriptInterface
        fun setColorway(cw: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
                .edit().putString("colorway", cw).apply()
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge setColorway() failed", it) }
        }

        /** Called when the user reverts an autocorrect fix back to what they typed
         *  (the always-on typed-vs-fixed choice) — sessionNoCorrect already stops
         *  autocorrect offering that fix again this session, but that's in-memory
         *  only. Mirror the word into the persistent "no_correct" pref too, so it
         *  actually shows up in Settings' Never Correct list and stays excluded in
         *  future sessions, not just this one. */
        @JavascriptInterface
        fun addNeverCorrectWord(w: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doAddNeverCorrectWord(w)
          }.onFailure { android.util.Log.e("Clackpad", "bridge addNeverCorrectWord() failed", it) }
        }

        /** Persist the one-handed side rail: width multiplier + side. */
        @JavascriptInterface
        fun setOneHand(mult: Int, side: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching { hostSetOneHand(mult, side)
          }.onFailure { android.util.Log.e("Clackpad", "bridge setOneHand() failed", it) }
        }

        /** Persist the voice tap-to-talk / press-and-hold mode toggle — settable
         *  both from Settings and from the in-panel toggle button next to the mic. */
        @JavascriptInterface
        fun setVoiceHoldMode(on: Boolean) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doSetVoiceHoldMode(on)
          }.onFailure { android.util.Log.e("Clackpad", "bridge setVoiceHoldMode() failed", it) }
        }

        /**
         * P8 — JS→Kotlin. Request floating keyboard mode on/off.
         *
         * Returns a STATUS TOKEN rather than void so the keyboard can explain a
         * refusal in ONE round trip instead of polling a second bridge call for
         * the reason:  "ok" | "screen_reader" | "fallback".
         *
         * Returning a value means this runs synchronously on the WebView's JS
         * thread, so it does ONLY cheap, thread-safe checks (SharedPreferences
         * is thread-safe; AccessibilityManager.isTouchExplorationEnabled is a
         * cheap binder read) and defers all window/view work to handler.post —
         * the same discipline every other bridge method uses. Precedent for a
         * value-returning @JavascriptInterface: clearField(), clipHistory().
         *
         * Privacy: none. Reads no field content and never touches the
         * InputConnection; it only changes the geometry of the IME's own window.
         */
        @JavascriptInterface
        fun setFloatMode(on: Boolean): String = doSetFloatMode(on)

        /**
         * P8 — JS→Kotlin. Floating size preset: 0 small · 1 medium · 2 large.
         * No-op unless currently floating. Mirrors the Kotlin chrome bar's own
         * S/M/L control so neither surface is the sole owner of the state — the
         * SharedPreferences key "float_preset" is the single source of truth.
         * Privacy: none.
         */
        @JavascriptInterface
        fun setFloatPreset(i: Int) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doSetFloatPreset(i)
          }.onFailure { android.util.Log.e("Clackpad", "bridge setFloatPreset() failed", it) }
        }

        /** Scrub-to-clear: select-all + delete the whole field, returning the old
            text so the keyboard can offer an Undo. */
        @JavascriptInterface
        fun clearField(): String {
            // Runs on the WebView bridge thread; hop to main so the read+clear can't
            // interleave with queued commits (bounded wait keeps the bridge safe).
            var old = ""
            val latch = java.util.concurrent.CountDownLatch(1)
            post("clearField") {
                runCatching {
                    val ic = currentInputConnection ?: return@runCatching
                    old = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)?.text?.toString() ?: ""
                    ic.beginBatchEdit()
                    ic.performContextMenuAction(android.R.id.selectAll)
                    ic.commitText("", 1)
                    ic.endBatchEdit()
                }
                // P8.1 — captures the LEDGER, never `old`. `old` is the whole field
                // (pasted, autofilled and pre-existing text included) and it is right
                // there in a local, which is exactly why it is worth being explicit:
                // it stays a JS closure variable driving the existing 4-second Undo
                // flash with zero retention, and the recovery buffer never sees it.
                //
                // "Zero retention" is only true because the Undo tap hands `old` back
                // through `commitPastedText`, NOT `commitText`: a plain commitText
                // would run noteAuthored() over the whole previous field contents and
                // promote pre-existing / autofilled text into the ledger. The read
                // here and the re-entry there are two halves of one invariant.
                //
                // Inside the same handler.post as the clear (not after the latch) so
                // it cannot observe a ledger some later queued commit has already
                // mutated — the ordering the thread hop exists to guarantee.
                noteWholeLedgerLost()
                latch.countDown()
            }
            runCatching { latch.await(250, java.util.concurrent.TimeUnit.MILLISECONDS) }
            return old
        }

        /** Recent clipboard entries as a JSON array of
         *  `{id,text,at,sensitive}` objects (newest first). `at` is the
         *  capture time in epoch ms; `sensitive` (P2.2 step 3) means the text
         *  matched a card-number/OTP/high-entropy-token heuristic (see
         *  ClipSensitivity) and should be rendered masked with an explicit
         *  reveal tap rather than plain text. Expired items (per the
         *  `clip_expiry` setting) are purged before this returns — see
         *  [purgeExpiredClips]. */
        @JavascriptInterface
        fun clipHistory(): String = doClipHistory()

        // ── P8.1 · typed-content recovery buffer ──────────────────────────
        // Three methods, all READ/FORGET. There is deliberately no capture method
        // on this bridge: JS never initiates a capture, so currentPrivateMode is
        // the real and only boundary (re-entry item 3) with no JS weak link to be
        // "best-effort" about. See the P8.1 block above and docs/BRIDGE.md.

        /** The in-memory typed-content recovery buffer as a JSON array of
         *  `{id,text,at,kind}` (newest first). `at` is the capture time in epoch
         *  ms; `kind` is "delete" or "leave" and drives the card's footer wording
         *  only. Seals any still-open coalescing loss and purges expired entries
         *  before returning — sweep point #2, the same no-timer pattern as
         *  [purgeExpiredClips].
         *
         *  The caller MUST render EVERY entry masked with an explicit reveal tap.
         *  Unlike `clipHistory()` there is no per-item `sensitive` flag, because
         *  there is no unmasked case: every entry is verbatim text the user typed
         *  and did NOT choose to save. Running [ClipSensitivity] here would be a
         *  downgrade — it would imply the non-matching entries are safe to show.
         *
         *  Returns `[]` while [currentPrivateMode] is true. This deliberately
         *  breaks with `learnedWords()`/`clipHistory()`'s "reads of already-vetted
         *  past data are ungated" convention: those return a frequency-ordered
         *  word list and explicitly-copied text respectively, whereas this returns
         *  reconstructable prose FOR DISPLAY, and painting recovered plaintext on
         *  screen while a password or incognito field is focused is the one
         *  context this app's posture is most careful about. The entries are not
         *  deleted by the gate — they reappear on leaving the private field,
         *  subject to TTL.
         *
         *  Returns `[]` when `recovery_window` is "off", which is the default. */
        @JavascriptInterface
        fun recoveryHistory(): String = doRecoveryHistory()

        /** Forget one entry by its [RecoveryItem.id] — locally generated, never
         *  derived from the text, so this works on an entry the caller has only
         *  ever displayed masked (same rationale as [ClipItem.id]). */
        @JavascriptInterface
        fun recoveryDelete(id: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doRecoveryDelete(id)
          }.onFailure { android.util.Log.e("Clackpad", "bridge recoveryDelete() failed", it) }
        }

        /** Wipe the whole buffer, including the open coalescing window and the
         *  live ledger. Unscoped and unconditional, matching `clipClear()`'s
         *  "deliberate, explicit, user-initiated wipe-everything" framing — and
         *  here there is no pinning to exempt anything from it, by design. */
        @JavascriptInterface
        fun recoveryClear() = wipeRecovery()

        /** Remove a single clip from the on-device history by [id] (its
         *  `ClipItem.id`, NOT its text — P2.2 changed this parameter's
         *  meaning; see docs/BRIDGE.md). */
        @JavascriptInterface
        fun clipDelete(id: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doClipDelete(id)
          }.onFailure { android.util.Log.e("Clackpad", "bridge clipDelete() failed", it) }
        }

        /** Clear the entire on-device clipboard history. P2.3 note: this is
         *  unscoped — it clears pinned items too, same as before P2.3 added
         *  pinning. Only [purgeExpiredClips] (the passive age-based sweep)
         *  exempts pinned items; this remains a deliberate, explicit,
         *  user-initiated "wipe everything" action. */
        @JavascriptInterface
        fun clipClear() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doClipClear()
          }.onFailure { android.util.Log.e("Clackpad", "bridge clipClear() failed", it) }
        }

        /** P2.3 — pin/unpin a clip so it's exempt from [purgeExpiredClips]'s
         *  age-based expiry (see that method's kdoc). [revealed] must be true
         *  when [pinned] is true and the item is [ClipItem.sensitive] — the
         *  UI (`keyboard.html`'s `buildClipboard()`) already hides/disables
         *  the pin action on a masked-and-not-yet-revealed card, but Kotlin
         *  independently re-checks this as a defense-in-depth backstop (same
         *  pattern as `currentPrivateMode` gating in other bridge methods)
         *  rather than trusting the caller. Kotlin has no notion of
         *  "revealed" on its own — that's an ephemeral, panel-session-only
         *  JS concept ([revealedClipIds] never crosses the bridge — see
         *  `keyboard.html`) — so this parameter is the caller's honest report
         *  of that local state; it's a best-effort check, not a guarantee,
         *  same caveat as every other JS-reported signal in this bridge.
         *  Unpinning ([pinned] = false) is always allowed, masked or not —
         *  there's no secrecy risk in removing a protection. */
        @JavascriptInterface
        fun clipPin(id: String, pinned: Boolean, revealed: Boolean) = doClipPin(id, pinned, revealed)

        /* ── Your Vernacular (6e) — on-device learned lexicon ── */

        /** The learned personal lexicon as a JSON object {word: count}, plus (as
            of layer 2) a reserved "_pairs" key holding the same shape one level
            deeper for two-word phrasing — see ARCHITECTURE_NOTES.md §13. Kotlin
            never parses this beyond "is it a JSON object" (below); the shape is
            entirely keyboard.html's contract. */
        @JavascriptInterface
        fun learnedWords(): String = doLearnedWords()

        /** Persist the learned lexicon. Validated as a JSON object and size-capped
            so a misbehaving page can't bloat prefs. On-device only — this never
            leaves SharedPreferences.
            Cap raised 65536 → 131072 for layer 2 (VERN_PAIRS): the "_pairs"
            key roughly doubles a heavy multi-app user's typical payload (pair
            keys are two words, and per-app buckets accumulate across every app
            ever typed in, not just the currently-focused one — see keyboard.html's
            vernFlush()), so the old cap stopped comfortably covering a realistic
            heavy-use case once pairs existed, not just an adversarial one. Still
            a firm, silently-enforced ceiling, not an attempt at a true unbounded
            store — SettingsActivity's backup/restore import cap for this same
            pref must be kept in sync (see NON_PORTABLE_PREFS-adjacent code in
            SettingsActivity.importConfigFrom's "s" branch). */
        @JavascriptInterface
        fun saveLearnedWords(json: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doSaveLearnedWords(json)
          }.onFailure { android.util.Log.e("Clackpad", "bridge saveLearnedWords() failed", it) }
        }

        /** Persist the second-language pick from the spacebar pull-down; when
            switching OFF, remember the language so the gesture can toggle back. */
        @JavascriptInterface
        fun setLang2(v: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            // Merge note: main validated only 7 languages here while Settings'
            // langChips and JS's LANG2_CODES both offer 11 — the spacebar
            // pull-down would silently reject nl/pl/tr/id/ro. Widened to match.
            doSetLang2(v)
          }.onFailure { android.util.Log.e("Clackpad", "bridge setLang2() failed", it) }
        }

        /** Persist the Dictionary tab's lookup language.
            
            Deliberately a separate pref from lang2: lang2 is "the other language
            I type in" and drives autocorrect/suggestions, while this is "the
            language of the word I am looking up". Someone types English and
            looks up 漢字 all day; folding them together would either pour hanzi
            into the suggestion word list or cap lookup at the Latin scripts. */
        @JavascriptInterface
        fun setDictLang(v: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doSetDictLang(v)
          }.onFailure { android.util.Log.e("Clackpad", "bridge setDictLang() failed", it) }
        }

        /** The last non-off second language, for the spacebar toggle-back. */
        @JavascriptInterface
        fun lastLang2(): String = doLastLang2()

        /** Persist the trackpad click-button mode picked from the in-keyboard
            offer ('mouse' keeps Shizuku clicks, 'shortcuts' = Copy/Paste). */
        @JavascriptInterface
        fun setTpClickMode(v: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            if (v == "mouse" || v == "shortcuts") prefs().edit().putString("tp_click_mode", v).apply()
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge setTpClickMode() failed", it) }
        }

        /** Open the Horizkeeb settings screen from the toolbar gear / Resize. */
        @JavascriptInterface
        fun openSettings() = openSettingsSection("")

        /** Open Clackpad Config deep-linked to a section id (e.g. "ai"), so the
         *  keyboard's tool panels can send the user straight to the right place. */
        @JavascriptInterface
        fun openSettingsSection(section: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doOpenSettingsSection(section)
          }.onFailure { android.util.Log.e("Clackpad", "bridge openSettingsSection() failed", it) }
        }

        /** Toggle in-keyboard voice dictation (on-device where available).
         *  P2.1: no-op while [currentPrivateMode] is set — defense in depth,
         *  independent of whether JS itself chose not to call this. */
        @JavascriptInterface
        fun startVoice() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching { if (currentPrivateMode) return; post("startVoice") { toggleVoice() } 
          }.onFailure { android.util.Log.e("Clackpad", "bridge startVoice() failed", it) }
        }

        /** Press-and-hold mode: pointerdown/pointerup call these explicit
         *  start/stop methods instead of the toggle above, so a stray extra
         *  event (e.g. a synthetic click firing after pointerup) can't
         *  re-toggle listening back on right after release. Both are
         *  idempotent against the current state. */
        @JavascriptInterface
        fun holdVoiceStart() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching { post("holdVoiceStart") { beginVoice() } 
          }.onFailure { android.util.Log.e("Clackpad", "bridge holdVoiceStart() failed", it) }
        }
        @JavascriptInterface
        fun holdVoiceStop() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching { post("holdVoiceStop") { if (listening) stopVoice() } 
          }.onFailure { android.util.Log.e("Clackpad", "bridge holdVoiceStop() failed", it) }
        }

        /** Rich haptic feedback with per-type intensity and composition. Also
            plays the selected key click sound (JS calls this when either haptics
            or a key sound is enabled). */
        @JavascriptInterface
        fun vibrate(type: String = "key") {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching { post("vibrate") { doVibrate(type) } 
          }.onFailure { android.util.Log.e("Clackpad", "bridge vibrate() failed", it) }
        }

        // ── Phase 5 — on-device AI bridge (all inference on-device, nothing logged) ──

        /** Cached: whether AI rewrite/tone is available — on-device GenAI OR a
         *  user-configured remote LLM (bring-your-own). */
        @JavascriptInterface
        fun aiSupported(): Boolean = doAiSupported()

        /** Re-run the async capability check; result pushed to JS onAiSupport(bool). */
        @JavascriptInterface
        fun aiRequestSupport() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            AiEngine.get(this@HorizKeebService).checkSupport { ok -> pushAiSupport(ok) }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge aiRequestSupport() failed", it) }
        }

        /** Up to [n] chars of text before the cursor — AI context. On-device only.
         *  P2.1: returns "" while [currentPrivateMode] is set — defense in depth,
         *  independent of whether JS itself chose not to call this. */
        @JavascriptInterface
        fun textBeforeCursor(n: Int): String {
            if (currentPrivateMode) return ""
            return currentInputConnection?.getTextBeforeCursor(n.coerceIn(1, 2000), 0)?.toString() ?: ""
        }

        /** Up to [n] chars of text after the cursor (auto-pair overtype detection).
         *  P2.1: returns "" while [currentPrivateMode] is set (see [textBeforeCursor]). */
        @JavascriptInterface
        fun textAfterCursor(n: Int): String {
            if (currentPrivateMode) return ""
            return currentInputConnection?.getTextAfterCursor(n.coerceIn(1, 2000), 0)?.toString() ?: ""
        }

        /** 5b — rewrite/tone the text; result pushed to onAiRewrite / onAiError.
         *  Routes to the user's own LLM when BYO-AI is configured, else on-device.
         *  P2.1: no-op while [currentPrivateMode] is set (see [textBeforeCursor]). */
        @JavascriptInterface
        fun aiRewrite(text: String, tone: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doAiRewrite(text, tone)
          }.onFailure { android.util.Log.e("Clackpad", "bridge aiRewrite() failed", it) }
        }

        /** Inline translation (value-add): result pushed to onAiRewrite / onAiError,
         *  reusing the exact same preview+insert flow as AI rewrite. Routes to the
         *  user's own LLM when BYO-AI is configured, else the local .task model,
         *  else on-device ML Kit Translate (auto-detects the source language, so
         *  the same action works both typing-into-a-language and translating
         *  incoming foreign text back). */
        @JavascriptInterface
        fun translateText(text: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doTranslateText(text)
          }.onFailure { android.util.Log.e("Clackpad", "bridge translateText() failed", it) }
        }

        /**
         * Auto-translate as you type (Pro). The keyboard calls this the moment a
         * sentence or a paragraph closes — whichever boundary the user picked in
         * Settings > AI > Inline Translation — with the segment that just ended.
         *
         * Always the ON-DEVICE ML Kit engine, never the BYO/remote path that the
         * manual Translate action can route through: this fires on its own every
         * few seconds while someone types, so a network round trip per sentence
         * would be slow, would meter someone's API key without them asking, and
         * would quietly send everything they type to a third party. The manual
         * action keeps its routing; automatic translation stays local.
         */
        @JavascriptInterface
        fun autoTranslate(source: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doAutoTranslate(source)
          }.onFailure { android.util.Log.e("Clackpad", "bridge autoTranslate() failed", it) }
        }

        /** 5c — sentence-complete suggestions; result pushed to onAiComplete(jsonArray).
         *  P2.1: no-op while [currentPrivateMode] is set (see [textBeforeCursor]). */
        @JavascriptInterface
        fun aiComplete(context: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doAiComplete(context)
          }.onFailure { android.util.Log.e("Clackpad", "bridge aiComplete() failed", it) }
        }

        // P6.1's learnWord()/learnedWords() pair lived here until the two
        // parallel lines of work merged. It and 6e's "Your Vernacular" were the
        // same feature built twice: both claimed the "learned_words" pref key AND
        // a learnedWords() bridge method, which is a Kotlin redeclaration, not a
        // mergeable conflict. 6e won on substance (per-language and per-app
        // buckets, a promotion threshold before a word may suggest, skipping words
        // the bundled dictionary already knows, per-app weighted ranking, and real
        // in-keyboard UX) and lives above. P6.1's stricter privacy predicates were
        // not discarded — they were grafted onto 6e's gate; see [isSensitiveField].
        // PersonalDict.kt is deleted. ARCHITECTURE_NOTES.md §13 has the full
        // side-by-side and the reasoning (also layer 2 — learned phrasing,
        // built on top of this same store under the "_pairs" reserved key).

        // ── My GIFs — local, import-your-own (no network) ──────────────────────

        /** Names of the imported GIFs, newest first, as a JSON array. */
        @JavascriptInterface
        fun gifList(): String = doGifList()

        /** Insert the named GIF into the focused field via commitContent (rich media). */
        @JavascriptInterface
        fun insertGif(name: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("insertGif") { doInsertGif(name) }
          }.onFailure { android.util.Log.e("Clackpad", "bridge insertGif() failed", it) }
        }

        // ── Online GIF search (opt-in, BYO Tenor key — off by default) ──────────

        /** Search Tenor with the user's own key; no-ops to an empty result unless
         *  the user has both switched this on AND supplied a key in Settings. */
        @JavascriptInterface
        fun gifSearchOnline(query: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doGifSearchOnline(query)
          }.onFailure { android.util.Log.e("Clackpad", "bridge gifSearchOnline() failed", it) }
        }

        /** Download the tapped online result, cache it alongside local GIFs (so it
         *  works offline afterward too), then insert it exactly like a local GIF. */
        @JavascriptInterface
        fun insertGifOnline(url: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doInsertGifOnline(url)
          }.onFailure { android.util.Log.e("Clackpad", "bridge insertGifOnline() failed", it) }
        }

        // ── My Stickers: local, import-your-own (no network) ────────────────────

        /** Names of the imported stickers, newest first, as a JSON array. */
        @JavascriptInterface
        fun stickerList(): String = doStickerList()

        /** Insert the named sticker into the focused field via commitContent (rich media). */
        @JavascriptInterface
        fun insertSticker(name: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("insertSticker") { doInsertSticker(name) }
          }.onFailure { android.util.Log.e("Clackpad", "bridge insertSticker() failed", it) }
        }

        // ── Sign mode: insert a drawn signature as a PNG image ─────────────────

        @JavascriptInterface
        fun insertSignature(dataUrl: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            post("insertSignature") {
                val comma = dataUrl.indexOf(',')
                if (comma < 0) return@post
                val bytes = runCatching {
                    android.util.Base64.decode(dataUrl.substring(comma + 1), android.util.Base64.DEFAULT)
                }.getOrNull() ?: return@post
                doInsertSignatureBytes(bytes)
            }

          }.onFailure { android.util.Log.e("Clackpad", "bridge insertSignature() failed", it) }
        }

        // ── Sticker editor: save a composited (base + text + emoji + ink) PNG ───

        /** Persist the sticker editor's flattened PNG into the sticker library
         *  (unlike insertSignature, this SAVES rather than one-shot-inserts, so
         *  it shows up in the Stickers grid like any imported sticker). */
        @JavascriptInterface
        fun saveSticker(dataUrl: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            val comma = dataUrl.indexOf(',')
            if (comma < 0) return
            val bytes = runCatching {
                android.util.Base64.decode(dataUrl.substring(comma + 1), android.util.Base64.DEFAULT)
            }.getOrNull() ?: return
            doWriteStickerPng(bytes)
          }.onFailure { android.util.Log.e("Clackpad", "bridge saveSticker() failed", it) }
        }

        // ── Draw mode: recognise handwriting → text (ML Kit Digital Ink) ───────

        @JavascriptInterface
        fun recognizeInk(payload: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            doRecognizeInk(payload)
          }.onFailure { android.util.Log.e("Clackpad", "bridge recognizeInk() failed", it) }
        }

        /** Pre-download the handwriting model when the Draw tab opens. */
        @JavascriptInterface
        fun warmInk() {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching { InkRecognizer.warm(this@HorizKeebService) 
          }.onFailure { android.util.Log.e("Clackpad", "bridge warmInk() failed", it) }
        }

        /**
         * P0.3 latency harness — JS reports a span it measured itself (frame
         * time, glide decode) under the shared `ClackMetric` logcat tag. The
         * special name "ready" instead closes the native-started cold-start
         * span (see [coldStartBeganMs]); its `ms` argument is ignored.
         * No-op entirely outside debug-metrics builds.
         */
        /**
         * FIX-CRASHES F1 — JS could not build the keyboard.
         *
         * This is the ONLY way a renderer-side build failure can reach Kotlin.
         * All 19 evaluateJavascript() sites in this file pass a null
         * ResultCallback, so the WebView silently discards any JS exception:
         * mainView stays non-null, builtLandscape stays correctly stamped, and
         * the onStartInputView rebuild gate therefore never retries. A WebView
         * that is attached, correctly sized and painting NOTHING is otherwise
         * indistinguishable from a healthy one — which is exactly how the
         * landscape vanish became invisible to every existing safety net.
         *
         * Runs on the WebView JavaBridge thread: must post to the main thread
         * and must never throw (an uncaught throw here kills the IME process,
         * which is the very outcome this exists to prevent).
         */
        @JavascriptInterface
        fun reportBootFailure(stage: String, err: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            android.util.Log.e("Clackpad", "JS build failure [$stage]: ${err.take(1200)}")
            post("reportBootFailure") {
                runCatching {
                    recordKeyboardHealth("js_build_failed_$stage")
                    activateFallbackKeyboard("js_build_failed_$stage")
                }.onFailure { android.util.Log.e("Clackpad", "reportBootFailure recovery failed", it) }
            }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge reportBootFailure() failed", it) }
        }

        /**
         * FIX-CRASHES F1 — non-fatal JS error (window.onerror / an unhandled
         * promise rejection). Records only; deliberately never escalates on its
         * own. A single caught error inside a panel must not cost the user a
         * working keyboard — escalation is [reportBootFailure]'s job.
         */
        @JavascriptInterface
        fun reportJsError(kind: String, err: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            android.util.Log.w("Clackpad", "JS error [$kind]: ${err.take(400)}")
            post("reportJsError") { recordKeyboardHealth("js_error") }
        
          }.onFailure { android.util.Log.e("Clackpad", "bridge reportJsError() failed", it) }
        }

        /**
         * HEALTH-RECOVERY H1 — "I have drawn a keyboard."
         *
         * Un-gated on both sides, unlike [metric]'s debug-only 'ready' span, and
         * fired on EVERY render rather than once per page: the watchdog is re-armed
         * on every rebuild and needs a fresh signal each time.
         *
         * Runs on the WebView JavaBridge thread, so it posts and never throws.
         */
        @JavascriptInterface
        fun keyboardReady(mode: String) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process.
          runCatching {
            post("keyboardReady") { onKeyboardReported(mode) }
          }.onFailure { android.util.Log.e("Clackpad", "bridge keyboardReady() failed", it) }
        }

        @JavascriptInterface
        fun metric(name: String, ms: Double) {
          // FIX-CRASHES F8b — a throw on the JavaBridge thread reaches the
          // default uncaught handler and kills the IME process. No bridge
          // method has any business being able to do that. This wrapper covers
          // ONLY what runs here on the JavaBridge thread; work handed to the
          // main looper is guarded inside the post — see [post].
          runCatching {
            if (!BuildConfig.CLACKPAD_DEBUG_METRICS) return
            if (name == "ready") {
                val began = coldStartBeganMs
                if (began != 0L) {
                    coldStartBeganMs = 0L
                    val elapsed = (android.os.SystemClock.elapsedRealtime() - began).toDouble()
                    lastColdStartMs = elapsed
                    clackMetric("cold_start", elapsed)
                    metricsOverlay?.let { post("metric") { updateMetricsOverlayText(it) } }
                }
            } else {
                clackMetric(name, ms)
            }

          }.onFailure { android.util.Log.e("Clackpad", "bridge metric() failed", it) }
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // WAVE E — [ToolsHost] REAL IMPLEMENTATION. The native counterpart to
    // [AndroidBridge] above: every member either directly calls one of the
    // `doXxx`/`hostXxx` shared bodies declared just before [AndroidBridge]
    // (or another already-shared outer function — [toggleVoice]/[beginVoice]/
    // [stopVoice]/[wipeRecovery]/[hostSetOneHand]/etc.), so nothing here
    // duplicates an AndroidBridge body; see each member's own one-line doc
    // for exactly which shared function it is. This is what
    // [activateNativeKeyboard] constructs [NativeToolsPanel] with —
    // [AndroidBridge] remains the WebView's own surface, byte-for-byte
    // unchanged in behaviour by this wave.
    //
    // THREADING: [ToolsHost]'s own contract (see that interface's doc) only
    // promises a call is safe from the panel's UI thread — which is already
    // the IME's main thread, the same thread [post] hands AndroidBridge's
    // JavaBridge-thread calls onto. Every member below still routes its real
    // work through [post] anyway (matching whichever `doXxx` its AndroidBridge
    // twin also wraps that way): [post] is a plain `handler.post{}` wrapped in
    // a catch-and-log (see [post]'s own doc), so calling it from a thread that
    // is already the target looper merely defers the work one message-queue
    // turn — cheap, and it keeps this object's error-containment identical to
    // AndroidBridge's ("one bad tools-panel call never takes the keyboard
    // down with it") with no separate discipline to maintain.
    // ─────────────────────────────────────────────────────────────────────
    private val toolsHost = object : ToolsHost {

        override fun sendKeyCode(keyCode: Int) { post("toolsSendKeyCode") { hostSendKeyCode(keyCode) } }

        override fun commitText(text: String) {
            lastSelfEditMs = System.currentTimeMillis()
            // measureLatency=false — see doCommitText's own doc: InputLatencyProbe's
            // "native"/"webview" buffers are keyed off a matching onTouchDown a
            // tools-panel tap never fires.
            post("toolsCommitText") { doCommitText(text, measureLatency = false) }
        }

        override fun commitPastedText(text: String) {
            lastSelfEditMs = System.currentTimeMillis()
            post("toolsCommitPastedText") { doCommitPastedText(text) }
        }

        override fun vibrate(type: String) { post("toolsVibrate") { doVibrate(type) } }

        override fun openSettings() = openSettingsSection("")
        override fun openSettingsSection(section: String) { doOpenSettingsSection(section) }
        override fun openGifPicker() { doOpenSettingsSection("gifs", pickGif = true) }
        override fun openProSettings(feature: String) {
            doOpenSettingsSection("advanced", anchor = "Clackpad Pro", proFeature = feature)
        }

        override fun getSelectionInfo(): String = doGetSelectionInfo()

        override fun textBeforeCursor(n: Int): String {
            if (currentPrivateMode) return ""
            return currentInputConnection?.getTextBeforeCursor(n.coerceIn(1, 2000), 0)?.toString() ?: ""
        }

        override fun textAfterCursor(n: Int): String {
            if (currentPrivateMode) return ""
            return currentInputConnection?.getTextAfterCursor(n.coerceIn(1, 2000), 0)?.toString() ?: ""
        }

        override fun speak(text: String) {
            if (text.isBlank()) return
            post("toolsSpeak") {
                ensureTts()
                if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "cp_echo")
            }
        }

        override fun clipHistory(): String = doClipHistory()
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) = doClipPin(id, pinned, revealed)
        override fun clipDelete(id: String) { doClipDelete(id) }
        override fun clipClear() { doClipClear() }

        override fun gifList(): String = doGifList()
        override fun insertGif(name: String) { post("toolsInsertGif") { doInsertGif(name) } }
        override fun gifSearchOnline(query: String) { doGifSearchOnline(query) }
        override fun insertGifOnline(url: String) { doInsertGifOnline(url) }

        override fun stickerList(): String = doStickerList()
        override fun insertSticker(name: String) { post("toolsInsertSticker") { doInsertSticker(name) } }
        override fun saveStickerPng(bytes: ByteArray): String = doWriteStickerPng(bytes)

        override fun insertSignaturePng(bytes: ByteArray) {
            post("toolsInsertSignature") { doInsertSignatureBytes(bytes) }
        }

        override fun recognizeInk(payload: String) { doRecognizeInk(payload) }

        override fun aiSupported(): Boolean = doAiSupported()
        override fun aiRewrite(text: String, tone: String) { doAiRewrite(text, tone) }
        override fun aiComplete(context: String) { doAiComplete(context) }
        override fun translateText(text: String) { doTranslateText(text) }
        override fun autoTranslate(source: String) { doAutoTranslate(source) }

        override fun addNeverCorrectWord(w: String) { doAddNeverCorrectWord(w) }
        override fun learnedWords(): String = doLearnedWords()
        override fun saveLearnedWords(json: String) { doSaveLearnedWords(json) }
        override fun currentAppPackage(): String = currentInputEditorInfo?.packageName ?: ""
        /**
         * vern-pause-second-writer — route through the live engine instead
         * of [ToolsHost.toggleVernPause]'s default direct-prefs body, so the
         * Tools tab's Pause/Resume button stops being a second writer to
         * `_offApps` (see that method's own doc, and [NativeTypingEngine.
         * toggleVernPauseHere]'s "vern-pause-second-writer" note).
         *
         * [NativeTypingEngine.toggleVernPauseHere] is background-thread-only
         * (same contract the spacebar gesture's own call site honours, a few
         * hundred lines up) — [engine()] itself is called on THIS thread
         * (lazy construction only, never touches [vern]) before hopping to
         * [nativeSuggestExecutor], same convention. Unlike the spacebar
         * gesture, [ToolsHost.toggleVernPause] must return the new state
         * SYNCHRONOUSLY (the tab redraws immediately after this call
         * returns), so this bridges the thread hop with the same bounded
         * [java.util.concurrent.CountDownLatch] pattern `clearField()` uses
         * above for its own bridge-thread-to-main hop — a rare, deliberate
         * tap, not a hot path, so a short bounded wait here is the same
         * trade, not a new one.
         */
        override fun toggleVernPause(pkg: String): Boolean {
            if (pkg.isEmpty()) return false
            val eng = engine()
            var result = false
            val latch = java.util.concurrent.CountDownLatch(1)
            runCatching {
                nativeSuggestExecutor().execute {
                    result = eng.toggleVernPauseHere()
                    latch.countDown()
                }
            }.onFailure { latch.countDown() }
            runCatching { latch.await(250, java.util.concurrent.TimeUnit.MILLISECONDS) }
            return result
        }

        override fun startVoice() {
            if (currentPrivateMode) return
            post("toolsStartVoice") { toggleVoice() }
        }
        override fun holdVoiceStart() { post("toolsHoldVoiceStart") { beginVoice() } }
        override fun holdVoiceStop() { post("toolsHoldVoiceStop") { if (listening) stopVoice() } }
        override fun setVoiceHoldMode(on: Boolean) { doSetVoiceHoldMode(on) }

        override fun recoveryHistory(): String = doRecoveryHistory()
        override fun recoveryDelete(id: String) { doRecoveryDelete(id) }
        override fun recoveryClear() = wipeRecovery()

        override fun setFloatMode(on: Boolean): String = doSetFloatMode(on)
        override fun setFloatPreset(i: Int) { doSetFloatPreset(i) }
        override fun setOneHand(mult: Int, side: String) = hostSetOneHand(mult, side)

        override fun setDictLang(v: String) { doSetDictLang(v) }
        override fun dictLang(): String = doDictLang()

        // round-5/item1 (generalised round-7/item4) — the Emoji tab's 🔍, the
        // Dictionary tab's search box, and now Clip/Stickers/GIF's own 🔍 and
        // Macro/the sticker editor's text fields all hand their query to the
        // REAL keyboard through here. Synchronous (not post()ed) because the
        // caller needs the answer NOW to decide whether to show its own
        // "can't search here" note.
        override fun openKeyboardSearch(
            kind: KeyboardSearchKind,
            tabId: String,
            placeholder: String,
            initialQuery: String,
            callback: ToolsHost.KeyboardSearchCallback?,
        ): Boolean = doOpenKeyboardSearch(kind, tabId, placeholder, initialQuery, callback)

        override fun setKeyboardSearchResults(labels: List<String>, thumbs: List<android.graphics.drawable.Drawable?>) {
            doSetKeyboardSearchResults(labels, thumbs)
        }

        // Jotpad: see the "Jotpad capture" block below [exitSearch].
        override fun jotSaveField(clearField: Boolean): JotOutcome = doJotSaveField(clearField, showBand = false)
        override fun jotStartQuickCapture(): Boolean = doStartQuickJot()
        override fun jotUndoLast(): Boolean = doJotUndo()
        override fun jotClearFieldOption(): Boolean = jotClearOption()
        override fun setJotClearFieldOption(on: Boolean) { prefs().edit().putBoolean(JotCapture.PREF_CLEAR_FIELD, on).apply() }
        override fun openNotes() { doOpenNotes() }
        override fun extensionGesture(readText: Boolean): ExtGestureContext = doExtensionGesture(readText)

        override fun lastLang2(): String = doLastLang2()
        override fun setLang2(v: String) { doSetLang2(v) }

        // Cached, not recomputed per call — see [ToolsCapabilities]'s own doc
        // ("resolved ONCE per panel geometry/theme push... rather than
        // re-derived per tab") and [refreshToolsCapabilities]'s doc for
        // exactly when that cache is refreshed. [NativeToolsPanel] reads this
        // from its own `onDraw`/hit-testing, so recomputing it per-access
        // (doAiSupported() in particular) would mean re-probing AI support up
        // to once a frame while the panel is open.
        override val capabilities: ToolsCapabilities get() = cachedToolsCapabilities

        override fun typeKey(ch: String) {
            lastSelfEditMs = System.currentTimeMillis()
            post("toolsTypeKey") { doTypeKey(ch) }
        }
        override fun deleteBack() {
            lastSelfEditMs = System.currentTimeMillis()
            post("toolsDeleteBack") { doDeleteBack() }
        }
        override fun deleteForward() {
            lastSelfEditMs = System.currentTimeMillis()
            post("toolsDeleteForward") { doDeleteForward() }
        }
        override fun moveCursor(steps: Int) { post("toolsMoveCursor") { hostMoveCursor(steps) } }
        override fun moveCursorVert(steps: Int) { post("toolsMoveCursorVert") { hostMoveCursorVert(steps) } }
        override fun selectExtend(steps: Int) { post("toolsSelectExtend") { hostSelectExtend(steps) } }

        override val proUnlocked: Boolean get() = prefs().getBoolean("pro_unlocked", false)

        override fun translateTargetLabel(): String {
            val target = prefs().getString("translate_lang", "es") ?: "es"
            return TRANSLATE_LANG_NAMES[target] ?: target
        }

        // item6-b — same "cached, not recomputed per call" discipline as
        // [capabilities] just above (and for the identical reason: this is
        // read from a tab's `onDraw`/hit-testing path, potentially once a
        // drag frame). See [cachedAiModels]'s own doc for what populates it.
        override fun aiModels(): String = cachedAiModels

        // item6-i/item6-x3 — EXACT precedence of doAiRewrite (above), so the
        // sheet's attribution line and its "which engine" off-device check
        // never drift from the engine actually used.
        override fun aiEngineLabel(): String {
            val p = prefs()
            return when {
                RemoteAi.enabled(p) -> "Your endpoint"
                localModelEnabled(p) -> "Local model"
                else -> "Gemini Nano"
            }
        }

        // item6-x1 — cached, not queried live (ML Kit's own check is async
        // and this is read from a tab's tap-handling path) — see
        // [cachedTranslatePackReady]'s own doc for the refresh cadence.
        override fun translateTargetPackReady(): Boolean = cachedTranslatePackReady
    }

    /**
     * Enter behaviour matching the platform keyboards — the body of the old
     * AndroidBridge.pressEnter(), factored out so both the JS bridge AND the
     * pure-Kotlin fallback keyboard (see [activateFallbackKeyboard]) drive the
     * exact same enter-action logic. Must be called on the main thread.
     */
    private fun performEnter() {
        val ic = currentInputConnection ?: return
        val ei = currentInputEditorInfo
        val imeOptions = ei?.imeOptions ?: 0
        val inputType = ei?.inputType ?: 0
        val actionId = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val multiLine =
            (inputType and android.text.InputType.TYPE_MASK_CLASS) == android.text.InputType.TYPE_CLASS_TEXT &&
            (inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        // Search/Go are single-shot "submit and leave" actions that never make
        // sense on a literal multi-line composer, so they win even if the field
        // ALSO happens to report the multi-line flag (some search boxes do, for
        // suggestion-list layout reasons — this is exactly why the Google search
        // box showed the search glyph yet Enter dropped a newline: the multiLine
        // check below used to short-circuit before the action ever ran).
        val searchOrGo = !noEnterAction &&
            (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO)
        // The user can force the action key to always Search / Go / Send /
        // Return, overriding the field's own action.
        val forced = prefs().getString("enter_action", "auto") ?: "auto"
        if (forced != "auto") {
            when (forced) {
                // P8.1 — a newline is an ordinary authored character.
                "return" -> { ic.commitText("\n", 1); noteAuthored("\n") }
                // P8.1 — SEND, and therefore no capture at all. A sent message was
                // delivered, not lost; putting every sent message in the buffer is
                // precisely the "log, not a buffer" failure §11.5 warns about. This
                // mirrors keyboard.html's own `typedBuffer=''` on the enter path.
                "search" -> { forceAction(ic, EditorInfo.IME_ACTION_SEARCH); clearAuthored() }
                "go"     -> { forceAction(ic, EditorInfo.IME_ACTION_GO);     clearAuthored() }
                "send"   -> { forceAction(ic, EditorInfo.IME_ACTION_SEND);   clearAuthored() }
            }
            return
        }
        when {
            searchOrGo -> { forceAction(ic, actionId); clearAuthored() }   // P8.1 — send, no capture
            // Genuine multiline field, or the app says Enter must NOT fire an
            // action → insert a real newline (Instagram captions, notes, etc.).
            multiLine || noEnterAction -> { ic.commitText("\n", 1); noteAuthored("\n") }
            // A concrete editor action (search / go / send / done / next…) → fire it.
            // Routed through forceAction (not a bare ic.performEditorAction call) because
            // some apps' fields report a real action but the view never dispatches it —
            // performEditorAction() then silently returns false and Enter does nothing
            // (seen notably in Snapchat). forceAction checks that return value and falls
            // back to a real KEYCODE_ENTER so the key always does something.
            actionId != EditorInfo.IME_ACTION_NONE &&
                actionId != EditorInfo.IME_ACTION_UNSPECIFIED -> {
                    forceAction(ic, actionId); clearAuthored()   // P8.1 — send, no capture
                }
            // Single-line field with no declared action (e.g. the Google search
            // box) → send a genuine Enter key so it submits like a hardware
            // keyboard, instead of dropping a newline that does nothing.
            else -> {
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                clearAuthored()   // P8.1 — send, no capture
            }
        }
    }

    /** Fire [action] on the field; if it doesn't handle it, fall back to Enter. */
    private fun forceAction(ic: android.view.inputmethod.InputConnection, action: Int) {
        if (!ic.performEditorAction(action)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    // ──────────────────────────────────────────────
    // P1.2 — pure-Kotlin/View fallback keyboard (zero WebView dependency).
    // A lifeboat: if the real WebView keyboard can't come up (or the user
    // explicitly asks for it via Settings → Advanced → "Use simple keyboard"),
    // this replaces rootContainer's content with a basic QWERTY grid that
    // drives the SAME InputConnection operations as AndroidBridge, just
    // without a WebView in the loop. A teammate wires the automatic
    // renderer-crash/init-failure/timeout triggers on top of
    // activateFallbackKeyboard(reason) — this only wires the manual path
    // (Settings toggle).
    // ──────────────────────────────────────────────

    /** True while the fallback keyboard (not the WebView) is showing. */
    private var usingFallback = false
    private var fallbackView: FallbackKeyboardView? = null

    // P8.1 — the fallback keyboard deliberately does NOT feed the recovery buffer.
    // It is the lifeboat for a broken WebView: adding a content store to the
    // emergency path is the wrong risk trade, and the viewing UI lives in the very
    // WebView that is by definition unavailable here. What these three DO call is
    // clearAuthored() — the opposite of wiring it up. Without that the ledger would
    // silently go stale (it would keep describing a caret that fallback typing has
    // since moved), and a later delete back in the WebView could then name the
    // wrong characters. Clearing is free, stores nothing, and keeps the ledger's
    // invariant honest in the one place this feature does not run.
    private val fallbackListener = object : FallbackKeyboardListener {
        override fun onChar(ch: String) {
            lastSelfEditMs = System.currentTimeMillis()
            currentInputConnection?.commitText(ch, 1)
            clearAuthored()
        }
        override fun onBackspace() {
            lastSelfEditMs = System.currentTimeMillis()
            val ic = currentInputConnection ?: return
            val sel = ic.getSelectedText(0)
            if (!sel.isNullOrEmpty()) ic.commitText("", 1)   // clear the selection
            else deleteCodePointBefore(ic)
            clearAuthored()
        }
        override fun onEnter() {
            lastSelfEditMs = System.currentTimeMillis()
            performEnter()
            clearAuthored()
        }
        override fun onRestart() {
            // HEALTH-RECOVERY H2 — an explicit user request to retry is exactly the
            // signal the 3-strike cap should yield to. Without these two lines the
            // banner was a button that provably could not do what it said: tapping
            // it re-entered populateInputView(), whose FIRST statement re-read the
            // cap and dropped straight back into this same fallback view.
            rendererCrashSessionCount = 0
            lastRendererCrashMs = 0L
            usingFallback = false
            // Force a real rebuild rather than letting the onStartInputView reuse
            // gate decide: builtLandscape/builtFloat may still be stamped from the
            // WebView that died.
            builtLandscape = null
            builtFloat = null
            runCatching { populateInputView() }
                .onFailure { android.util.Log.e("Clackpad", "restart from recovery banner failed", it) }
        }
    }

    /**
     * Show the pure-Kotlin fallback keyboard instead of (or in place of) the
     * WebView. [reason] is just for logging (e.g. "manual_setting",
     * "renderer_crash", "init_timeout" — the latter two wired by a teammate).
     * Safe to call repeatedly; reuses the FallbackKeyboardView if one exists.
     */
    private fun activateFallbackKeyboard(reason: String) {
        android.util.Log.w("Clackpad", "Fallback keyboard engaged: $reason")
        // HEALTH-RECOVERY H1 — the keyboard we were waiting on is gone; stop
        // waiting. A watchdog left armed here would time out against a WebView
        // that no longer exists and "recover" a keyboard that is already in the
        // lifeboat.
        cancelReadyWatchdog()
        // Every UNPLANNED drop to the lifeboat is a degradation the user can see,
        // so every such reason goes in the ledger — this is the single choke point
        // for that.
        //
        // "manual_setting" is excluded, and that exclusion is load-bearing rather
        // than tidy: it is the user's own Settings → Advanced → "Use simple
        // keyboard" choice, not a failure, AND populateInputView() re-enters this
        // function on EVERY field focus while that pref is on. Recording it would
        // refresh kb_health_last_ms continuously, so the health card would never
        // age out and would sit permanently on the home screen of a user whose
        // keyboard is doing exactly what they asked. That is the nag this package
        // exists to avoid.
        if (reason != "manual_setting") recordKeyboardHealth(reason)
        usingFallback = true
        // The lifeboat outranks the native keyboard as well as the WebView: a
        // renderer-crash / "use simple keyboard" path must land on the surface
        // with the fewest moving parts, not the newest one.
        usingNative = false
        nativeView = null
        nativeLandscapeView = null
        // round-10/item13-14 — same drop as the two lines above: the lifeboat
        // has no numeric keypad of its own (see NativeNumericKeypad's own
        // scope doc), and leaving [usingNumericKeypad] stale here would make
        // [onStartInputView]'s reuse gate's `numericnessChanged` compare
        // against a keypad that no longer exists once the native keyboard
        // eventually comes back.
        nativeNumericView = null
        usingNumericKeypad = false
        nativeNumpadView = null
        usingPaymentKeypad = false
        hideOverlay()
        // Any existing docked WebView is either absent or presumed broken — drop it.
        // FIX-CRASHES F7 — detach before destroy (see [retireWebView]).
        retireWebView(mainView)
        mainView = null
        val c = rootContainer ?: run {
            // POST-MORTEM P3 — this used to be a bare `?: return`: the lifeboat was
            // asked for, silently was not launched, and nothing anywhere recorded
            // that. There is genuinely nothing to draw into here (the container is
            // whatever onCreateInputView returned, and it has not run yet), so the
            // only honest thing left is to say so — onCreateInputView's own floor
            // covers the drawing half.
            android.util.Log.e("Clackpad", "fallback keyboard requested with no input container ($reason)")
            recordKeyboardHealth("no_input_container")
            return
        }
        // P8 — MANDATORY, and the single most important line in the floating
        // teardown matrix. Without it the lifeboat renders inside a still-
        // full-height IME window whose touchable region still points at a
        // destroyed float frame: VISIBLE BUT UNTAPPABLE, i.e. exactly the
        // failure the lifeboat exists to prevent. Reset before removeAllViews()
        // so nothing can read a stale frame in between.
        floatActive = false
        floatFrame = null
        floatChrome = null
        builtFloat = false
        floatWindowPx = 0
        c.removeAllViews()
        // POST-MORTEM P3 — GUARDED, and the guard is the point. Between the
        // removeAllViews() above and the addView() below the container is EMPTY,
        // and every step in between can throw: constructing a FallbackKeyboardView
        // allocates ~40 Buttons (an OOM on the one path most likely to be taken
        // BECAUSE memory just ran out is not hypothetical), fieldActionName reads
        // an EditorInfo, addView measures. A throw here escaped into callers that
        // log it and move on, leaving a zero-height input view — NO KEYBOARD AT
        // ALL, which is precisely the outcome the lifeboat exists to prevent, and
        // one of the ways a user can end up unable to type anywhere on the phone.
        // The failure now lands on [installLastResortKeyboard] instead of on them.
        val attached = runCatching {
        val view = fallbackView ?: FallbackKeyboardView(this).also {
            it.listener = fallbackListener
            fallbackView = it
        }
        (view.parent as? ViewGroup)?.removeView(view)
        view.enterLabel = fieldActionName(currentInputEditorInfo)
        // HEALTH-RECOVERY H2 — say the true thing. When this is the user's own
        // Settings choice, "tap to restart the keyboard" is both wrong (nothing is
        // broken) and a trap (a restart would immediately land back here, because
        // populateInputView re-reads the pref), so the banner explains where the
        // switch is and stops being a button. Every other reason keeps the real
        // recovery affordance, which onRestart() now honours for real.
        if (reason == "manual_setting") {
            view.setBanner("Simple keyboard is on (Settings \u2192 Advanced).", clickable = false)
        } else {
            view.setBanner("Clackpad recovery mode \u2014 tap to restart the keyboard.", clickable = true)
        }
        c.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }.onFailure {
            android.util.Log.e("Clackpad", "fallback keyboard failed to attach ($reason)", it)
            // A half-attached view is worse than none: clear the slate so the
            // last-resort surface below is the only thing in the container.
            runCatching { c.removeAllViews() }
        }.isSuccess
        if (!attached || c.childCount == 0) installLastResortKeyboard(c)
        // P8 — shrink the window back to WRAP_CONTENT. Synchronously (closes the
        // one-frame window in which super()'s insets would report a full-screen
        // IME) AND posted (in case the container's LayoutParams are replaced
        // during this attach).
        applyWindowGeometry()
        post("attachInputView:applyWindowGeometry") { applyWindowGeometry() }
    }

    /**
     * POST-MORTEM P3 — THE FLOOR. There must always be a typeable surface.
     *
     * The service's recovery ladder was: real keyboard -> pure-Kotlin lifeboat ->
     * nothing. That last rung is not a rung. Three call sites already read
     * `runCatching { activateFallbackKeyboard(...) }.onFailure { Log.e("fallback
     * keyboard also failed") }` and then simply carried on, and
     * [onCreateInputView]'s own comment conceded the outcome out loud: "if even
     * that fails, an empty container still beats taking the process down". For an
     * IME it does not — an empty input view is a phone the user cannot type on
     * anywhere, which is what "didn't open again, nothing" looks like from the
     * outside, and the retry it hopes for (`onStartInputView` re-entering
     * populateInputView) fires on the next FIELD FOCUS, which the user cannot
     * perform without a keyboard.
     *
     * So: one more rung, and it holds nothing back. First a FRESH
     * FallbackKeyboardView — fresh deliberately, because if we are here the cached
     * one is a prime suspect. If even that cannot be built (an OOM is the likely
     * reason we are on this path at all), a single TextView, which allocates
     * almost nothing and gives the user the one action that always works: open the
     * system keyboard picker and switch to another IME. A way out beats a black
     * bar.
     *
     * Never throws. Records `emergency_keyboard` so the Settings health card can
     * say this happened — that path used to leave no trace whatsoever.
     */
    private fun installLastResortKeyboard(c: FrameLayout) {
        android.util.Log.e("Clackpad", "installing the last-resort keyboard surface")
        recordKeyboardHealth("emergency_keyboard")
        val ok = runCatching {
            val fresh = FallbackKeyboardView(this)
            fresh.listener = fallbackListener
            fallbackView = fresh
            usingFallback = true
            fresh.setBanner("Clackpad could not start normally — tap to try again.", clickable = true)
            c.addView(fresh, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }.onFailure {
            android.util.Log.e("Clackpad", "last-resort fallback keyboard failed too", it)
            runCatching { c.removeAllViews() }
        }.isSuccess
        if (ok && c.childCount > 0) return
        // The absolute floor: no grid, no keys, just an escape hatch and an
        // explanation. A fixed height so the IME window is never zero-tall —
        // a WRAP_CONTENT container with nothing measurable in it is invisible,
        // which is the failure state, not the fix.
        runCatching {
            usingFallback = true
            val msg = android.widget.TextView(this).apply {
                text = "Clackpad could not start. Tap here to switch keyboards."
                gravity = Gravity.CENTER
                textSize = 15f
                setTextColor(Color.parseColor("#000000"))
                setBackgroundColor(Color.parseColor("#FFD54F"))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    // showInputMethodPicker() is the honest option: it lets the
                    // user pick ANY installed keyboard, including this one again.
                    // switchToNextInputMethod() is the fallback for the (rare)
                    // devices/policies where the picker will not open.
                    val shown = runCatching {
                        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                            .showInputMethodPicker()
                    }.isSuccess
                    if (!shown) runCatching { switchToNextInputMethod(false) }
                }
            }
            val d = resources.displayMetrics.density
            c.addView(msg, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (96 * d).toInt()))
        }.onFailure { android.util.Log.e("Clackpad", "even the escape hatch failed", it) }
    }

    // ──────────────────────────────────────────────
    // HEALTH-RECOVERY H1 — boot handshake + ready watchdog.
    //
    // THE gap this package exists to close. Before it, a WebView that was
    // attached, correctly sized and painting NOTHING was indistinguishable from a
    // healthy one: pushConfig() dispatches applyConfig with a null ResultCallback
    // (all 19 evaluateJavascript sites in this file do), so a JS exception is
    // discarded by the WebView; mainView stays non-null and builtLandscape stays
    // correctly stamped, so the onStartInputView rebuild gate never retries. The
    // one "it rendered" signal that did exist — _metric('ready') — is gated on
    // BuildConfig.CLACKPAD_DEBUG_METRICS on BOTH sides, i.e. it does not exist in
    // the release the owner runs, and it sits after the landscape build call, so a
    // buildLandPort throw suppressed it anyway.
    //
    // So: keyboard.html calls bridge.keyboardReady(mode) UN-GATED, every time it
    // finishes rendering, and this end holds a timer that says what to do when it
    // does not. FIX-CRASHES F1's reportBootFailure is the fast path for the failure
    // we know about; this is the backstop for the ones we do not.
    // ──────────────────────────────────────────────

    /**
     * Token for the in-flight readiness probe; 0 = nothing armed.
     *
     * Deliberately NOT [coldStartBeganMs]: that one is gated on
     * BuildConfig.CLACKPAD_DEBUG_METRICS and therefore absent from release builds,
     * which is exactly why this class of failure was invisible to the person it
     * happened to. Same signal point, un-gated channel.
     *
     * Main thread only (armed, cleared and read on the handler); the bridge method
     * that answers it posts, so nothing here is touched from the JavaBridge thread.
     */
    private var readyProbeToken = 0L

    /** How many cheap, NON-DESTRUCTIVE re-asks have been spent on the current SHOW.
     *
     *  Per-show, not per-arming, and so deliberately NOT reset by
     *  [armReadyWatchdog] — for the same reason [readyRetryUsed] is not. Resetting
     *  it on the post-rebuild arming would let the loading grace be spent twice
     *  over, and the point of bounding it is that a user looking at a keyboard that
     *  is not there must reach the lifeboat within a knowable time. As written, the
     *  whole ladder can take at most (READY_MAX_LOADING_NUDGES + 2) x
     *  READY_TIMEOUT_MS = 25 s in the worst case, and 15 s in the ordinary one.
     *
     *  The budget it is measured against is computed per firing in
     *  [onReadyTimeout], because whether the page is still loading can change
     *  between rungs. */
    private var readyNudges = 0

    /** Rung 2 — the one free rebuild — already spent for the current SHOW.
     *  Deliberately survives [armReadyWatchdog] (the rebuild re-arms the watchdog,
     *  and resetting it there would loop: rebuild, time out, rebuild, forever).
     *  Cleared only when a ready actually arrives or the view is torn down, so the
     *  budget is per-show, not per-process and not per-rebuild. */
    private var readyRetryUsed = false

    private val readyWatchdog = Runnable { onReadyTimeout() }

    /**
     * The delayed half of [onKeyboardReported]: a keyboard that reported ready and
     * then kept running for [READY_PROOF_MS] has proved the renderer works, so a
     * stale crash burst may decay on that evidence.
     *
     * A FIELD rather than a fresh lambda per report, because [onKeyboardReported]
     * runs on every single render: posting an anonymous runnable there queued one
     * uncancellable 60-second message per render, each holding a reference to this
     * service, and [cancelReadyWatchdog] could only ever remove [readyWatchdog].
     * They outlived onDestroy(). The body is idempotent and re-guarded, so they
     * could not misbehave — but a service kept alive for a minute after teardown,
     * once per render, is not something to ship knowingly. One instance, removed
     * before each re-post and again in onDestroy().
     *
     * Deliberately NOT cancelled by [cancelReadyWatchdog]: hiding the keyboard is
     * not evidence the renderer is unhealthy, and the guards below already make a
     * fire against a re-shown or torn-down keyboard a no-op (a fresh arming sets
     * readyProbeToken non-zero again).
     */
    private val readyProofRunnable = Runnable {
        if (mainView != null && readyProbeToken == 0L && !usingFallback &&
            rendererCrashSessionCount != 0) {
            android.util.Log.i("Clackpad",
                "keyboard healthy for ${READY_PROOF_MS}ms; clearing renderer crash count")
            rendererCrashSessionCount = 0
            lastRendererCrashMs = 0L
        }
    }

    /**
     * POST-MORTEM P4 — has the WebView currently in [mainView] EVER reported that
     * it drew something?
     *
     * The hole this closes, which was a permanent blank keyboard with no route
     * out. The watchdog is armed only from [populateInputView], and
     * [onStartInputView] skips populateInputView entirely on its reuse path
     * (mainView non-null, orientation unchanged) — that reuse is deliberate, it is
     * what stops a rebuild flash on every "press send" restart. So: build a
     * keyboard that renders nothing, then dismiss it before READY_TIMEOUT_MS
     * (onFinishInputView/onWindowHidden call cancelReadyWatchdog, correctly — a
     * page hidden before it could report must not be condemned). At the next field
     * focus the reuse gate is satisfied by that same never-drawn WebView, no
     * watchdog is armed, and the ladder that ends at the lifeboat is never
     * climbed. The user gets a blank bar at every focus, forever, and — before the
     * post-mortem work — nothing recorded a thing.
     *
     * Cleared on every arming (a rebuilt page has to prove itself again) and set
     * in [onKeyboardReported]. Main thread only, like the rest of the probe state.
     */
    private var readyConfirmed = false

    /**
     * Start (or restart) the readiness probe for a WebView keyboard that was just
     * built. Cheap and idempotent; safe to call on every rebuild.
     */
    private fun armReadyWatchdog() {
        handler.removeCallbacks(readyWatchdog)
        readyConfirmed = false
        readyProbeToken = android.os.SystemClock.elapsedRealtime()
        handler.postDelayed(readyWatchdog, READY_TIMEOUT_MS)
    }

    /**
     * Disarm. Called from every teardown — [onFinishInputView], [onWindowHidden],
     * [activateFallbackKeyboard], [onDestroy] — because a keyboard that was hidden
     * before it finished booting must never be condemned for not reporting.
     */
    private fun cancelReadyWatchdog() {
        handler.removeCallbacks(readyWatchdog)
        readyProbeToken = 0L
        readyNudges = 0
        readyRetryUsed = false
    }

    /** The renderer said it has drawn a keyboard. Main thread (posted by the bridge). */
    private fun onKeyboardReported(mode: String) {
        // POST-MORTEM P4 — set BEFORE the early return, deliberately. A late or
        // duplicate report is still proof this page draws, and the reuse-path
        // re-arm below keys off exactly that proof.
        readyConfirmed = true
        if (readyProbeToken == 0L) return   // nothing armed: a late or duplicate report
        val tookMs = android.os.SystemClock.elapsedRealtime() - readyProbeToken
        cancelReadyWatchdog()
        if (BuildConfig.CLACKPAD_DEBUG_METRICS) {
            android.util.Log.i("Clackpad", "keyboard reported ready (mode=$mode) after ${tookMs}ms")
        }
        // A page that reported ready is proof the renderer works. Let a stale crash
        // burst decay on that evidence rather than carrying it for the life of the
        // IME process — but only after the keyboard has SURVIVED a while, so a
        // renderer that renders once and then dies again still counts its strikes.
        // Re-checked at fire time: mainView must still exist, nothing new may be
        // in flight, and we must not be sitting in the lifeboat.
        handler.removeCallbacks(readyProofRunnable)
        handler.postDelayed(readyProofRunnable, READY_PROOF_MS)
    }

    /**
     * The probe expired. A three-rung ladder, ordered cheapest-first on purpose:
     * a false positive here costs a happy user their working keyboard, which is a
     * far worse outcome than taking a few more seconds to reach the lifeboat.
     *
     *  1. Re-ASK the page (`_kbReadyPing`). Costs nothing, changes nothing on
     *     screen, and covers the whole class of "the page is fine, the one report
     *     was lost or arrived before we armed". A page that is merely slow to load
     *     no-ops on the `typeof` guard and answers when it gets there.
     *  2. Rebuild ONCE — but ONLY against a WebView that has actually finished
     *     loading. See [READY_MAX_LOADING_NUDGES]: this rung is destructive (it
     *     retires the in-flight WebView and restarts a 935 KB load at cacheMode
     *     LOAD_NO_CACHE), so spending it on a cold start that was merely slow does
     *     not rescue anything — it guarantees the downgrade, because the restarted
     *     load cannot beat rung 3. While `progress < 100` the page is not failing,
     *     it is loading, and it keeps getting free re-asks instead.
     *  3. Only now, the pure-Kotlin lifeboat — a keyboard the user can definitely
     *     type on, instead of a black bar.
     *
     * The re-ask budget is per-SHOW (see [readyNudges]), so the grace cannot be
     * spent twice by the rebuild re-arming the probe. A page that finishes loading
     * reaches the lifeboat in 3 x READY_TIMEOUT_MS (15 s); one that keeps reporting
     * progress buys at most READY_MAX_LOADING_NUDGES extra re-asks, which cost the
     * user nothing and cannot themselves fail, for a hard ceiling of 25 s.
     */
    private fun onReadyTimeout() {
        if (readyProbeToken == 0L) return
        // getProgress() is the cheapest honest answer to "is this WebView still
        // loading, or has it finished and simply not drawn anything?" — no extra
        // state to keep in sync with page loads, and it is already main-thread
        // (this runs on the handler). A WebView we cannot ask is treated as
        // FINISHED, which is the conservative reading: it keeps the ladder moving
        // toward a keyboard the user can type on rather than stalling on it.
        val stillLoading = runCatching { (mainView?.progress ?: 100) < 100 }
            .onFailure { android.util.Log.w("Clackpad", "WebView.getProgress() failed", it) }
            .getOrDefault(false)
        // A still-loading page gets several free re-asks; a loaded one gets exactly
        // the single rung-1 nudge it always got, and none at all once the one
        // rebuild has been spent.
        val nudgeBudget = when {
            stillLoading -> READY_MAX_LOADING_NUDGES
            readyRetryUsed -> 0
            else -> 1
        }
        if (readyNudges < nudgeBudget) {
            readyNudges++
            android.util.Log.w("Clackpad",
                "keyboard has not reported ready in ${READY_TIMEOUT_MS}ms " +
                    "(stillLoading=$stillLoading, nudge $readyNudges/$nudgeBudget); re-asking the page")
            runCatching {
                mainView?.evaluateJavascript("typeof _kbReadyPing==='function'&&_kbReadyPing()", null)
            }.onFailure { android.util.Log.w("Clackpad", "ready re-ask failed", it) }
            handler.postDelayed(readyWatchdog, READY_TIMEOUT_MS)
            return
        }
        if (!readyRetryUsed) {
            readyRetryUsed = true
            android.util.Log.w("Clackpad", "keyboard never reported ready; rebuilding once")
            recordKeyboardHealth("ready_timeout_retry")
            // Clear the reuse stamps so populateInputView() genuinely rebuilds.
            builtLandscape = null
            builtFloat = null
            runCatching { populateInputView() }.onFailure {
                android.util.Log.e("Clackpad", "ready-timeout rebuild failed", it)
                runCatching { activateFallbackKeyboard("ready_retry_rebuild_failed") }
                    .onFailure { e -> android.util.Log.e("Clackpad", "fallback keyboard also failed", e) }
            }
            return
        }
        android.util.Log.e("Clackpad", "keyboard never reported ready after a rebuild; dropping to the simple keyboard")
        runCatching { activateFallbackKeyboard("js_never_reported_ready") }
            .onFailure { android.util.Log.e("Clackpad", "fallback keyboard also failed", it) }
    }

    // ──────────────────────────────────────────────
    // Stage 1 — native (WebView-free) keyboard, behind the "native_keyboard"
    // pref (Settings ▸ Advanced ▸ "Native keyboard"). Wave F made this the
    // DEFAULT engine; the WebView path below stays selectable for one release.
    //
    // This is the FallbackKeyboardView contract grown into a real typing
    // surface: [NativeKeyboardView] draws itself on one Canvas and reports
    // intent; everything with a consequence — the InputConnection, the
    // EditorInfo, haptics, key sounds, the dictionary — stays here, exactly as
    // it does for the lifeboat. When the pref is off not one line of this runs
    // and the WebView path below is untouched.
    // ──────────────────────────────────────────────

    /** True while the native Kotlin keyboard (not the WebView, not the lifeboat)
     *  is showing. Mutually exclusive with [usingFallback]. */
    private var usingNative = false
    private var nativeView: NativeKeyboardView? = null
    /** The landscape twin of [nativeView] — see [activateNativeKeyboard]'s
     *  orientation branch. Kept as a SEPARATE field rather than widening
     *  [nativeView]'s type: [NativeKeyboardView] and [NativeLandscapeKeyboardView]
     *  share no common supertype/interface today, and this wave may not edit
     *  either file to add one (both are off-limits — see the wave's house
     *  rules), so a shared `NativeBoardView` abstraction is not achievable
     *  without touching them. [activeBoardView] is the one place that picks
     *  between the two by [isLandscape]. */
    private var nativeLandscapeView: NativeLandscapeKeyboardView? = null
    /** round-10/item13-14 — the dedicated numeric keypad shown INSTEAD of
     *  [nativeView] for a `TYPE_CLASS_NUMBER`/`TYPE_CLASS_PHONE` field (see
     *  [NativeNumericKeypad]'s own doc). Portrait-only, same scope limit as
     *  [activateNativeKeyboard]'s own comment on the point — landscape numeric
     *  fields still get [nativeLandscapeView]'s ordinary adaptive-row swap. */
    private var nativeNumericView: NativeNumericKeypad? = null
    /** True while [nativeNumericView] (not [nativeView]) is the docked
     *  portrait board — the ONE piece of state [onStartInputView]'s native
     *  reuse gate needs to tell "same numeric field, keep reusing the pad"
     *  apart from "the field's numeric-ness just changed, rebuild" (see that
     *  gate's own comment). Meaningless in landscape. */
    private var usingNumericKeypad = false
    /** The payment keypad ([NativeNumpadKeypad], Settings > Numpad), shown instead of [nativeNumericView] for a payment field
     *  ([NumpadPolicy]); created lazily the first time one is focused, reused afterwards, dropped in [onDestroy]. */
    private var nativeNumpadView: NativeNumpadKeypad? = null
    /** True while [nativeNumpadView] (not [nativeNumericView]) is the docked board; refines [usingNumericKeypad]. */
    private var usingPaymentKeypad = false
    /** The focused field is a payment field per [NumpadPolicy] and the Numpad scope setting; recomputed at every field start. */
    private var currentPaymentKeypad = false
    private var numpadPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    /** WAVE E — the tab the native tools panel was last open on WITH its own nav bar, for the
     *  `"tools"` function-row token ("More options"; mirrors `keyboard.html`'s own `panelTab`
     *  default-to-last-tab behaviour — see [ToolsTabs.tabForToken]'s own doc for why `"tools"` is
     *  deliberately NOT in that lookup table). `null` = nothing yet.
     *
     *  Only a tab opened with the nav counts: a tab opened from its own Trackpad Row shortcut (row
     *  mode, no nav) is NOT where More options belongs — the nav deliberately has no entry for it,
     *  so More options re-opening it left the panel on a tab its own nav didn't list ("Clipboard
     *  from the row, then More options, opens Clipboard"). It is a wish, not an order: [moreOptionsTab]
     *  honours it only while the nav still lists that tab. */
    private var lastMoreOptionsTab: String? = null
    /** WAVE E — "Recording macro… tap to stop" overlay, mirrors `.cpmacrorec-badge`
     *  (assets/keyboard.html ~2786/7385) — see [ensureMacroBadge]. */
    private var macroBadge: TextView? = null
    /** Inline-autofill chip strip, overlaid on the native ribbon band — see
     *  the "Inline autofill suggestions" section below [activateNativeKeyboard].
     *  Null until the native keyboard has been activated at least once;
     *  never touched at all on the WebView/lifeboat path. */
    private var inlineSuggestionStrip: InlineSuggestionStrip? = null
    /** Bumped per suggestion request so a slow lookup can never overwrite the
     *  strip with results for a prefix the user has already typed past. */
    private var nativeSuggestGen = 0
    /** aipredict-leaks-smartreply-client — self-limiting for the automatic
     *  REST-state [EngineHost.aiPredict] call, which `NativeTypingEngine
     *  .candidates()` reaches after every committed word: [aiPredictInFlight]
     *  drops a new ask while one is still outstanding (SmartReply's callback
     *  is async and has no cancel), and [lastAiPredictBefore] drops a repeat
     *  ask for the SAME preceding text (e.g. the field re-focusing with no
     *  new word typed) rather than re-running inference for an answer
     *  already known. Both main-thread only, same as the call site itself. */
    private var aiPredictInFlight = false
    private var lastAiPredictBefore: String? = null
    /** typing-6/item — keyboard.html's module-level `smartChipDismissed`
     *  (:5181): the raw matched text of the last smart-action chip the user
     *  dismissed, so [SmartActionDetector.detect] doesn't re-offer the SAME
     *  match at the very next keystroke. Per-session, per-field-focus (reset
     *  on [onFieldStart] — see that method's own note) — a genuinely NEW
     *  match (a different phone number, a later date) is never suppressed. */
    private var smartChipDismissedText: String = ""
    /** migration/auto-translate — keyboard.html's module-level `atrLast`
     *  (:9188): the auto-translate segment already handled, so
     *  [maybeAutoTranslateBoundary] doesn't keep re-firing while the caret
     *  sits at a boundary already translated, and doesn't re-submit the
     *  translated text itself as a fresh segment once [applyAutoTranslation]
     *  swaps it in (mirrors `window.onAutoTranslated`, :9214 — that JS
     *  setter is ALSO called from here via [jsCall], but that call is a
     *  no-op with no WebView docked, see [applyAutoTranslation]'s own note).
     *  Per-session, per-field-focus (reset on field start alongside
     *  [smartChipDismissedText] — same reasoning: a segment already handled
     *  is scoped to the field it happened in, not to the life of the whole
     *  service). */
    private var atrLast: String = ""
    private var nativeSuggestExec: java.util.concurrent.ExecutorService? = null

    private fun nativeSuggestExecutor(): java.util.concurrent.ExecutorService =
        nativeSuggestExec ?: java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "clackpad-suggest").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }.also { nativeSuggestExec = it }

    // ─────────────────────────────────────────────────────────────────────
    // typing-1 — the ONE native typing pipeline (NativeTypingEngine). See
    // that class's own doc for the shape/threading contract; this section is
    // ONLY the host-side wiring: lazy build, the [EngineHost] the engine is
    // driven through, and the batch applier every engine edit funnels
    // through (RISK 1 — the P8.1 ledger).
    // ─────────────────────────────────────────────────────────────────────

    private var typingEngine: NativeTypingEngine? = null

    private fun engine(): NativeTypingEngine =
        typingEngine ?: NativeTypingEngine(this, engineHost).also { typingEngine = it }

    private val engineHost = object : EngineHost {
        // enginehost-reads-private-field — P2.1's guarantee (see
        // AndroidBridge.textBeforeCursor's own gate/kdoc just above) applies
        // to EVERY surface that can read the focused field, not just the
        // WebView bridge. Every one of [NativeTypingEngine]'s host-reading
        // callers (onEnterKey/onCalcTrigger/onSpaceKey/onBackspaceIntercept)
        // must degrade to an empty probe in a private field, exactly like
        // AndroidBridge's own callers do.
        override fun textBeforeCursor(n: Int): String {
            if (currentPrivateMode) return ""
            return currentInputConnection?.getTextBeforeCursor(n, 0)?.toString() ?: ""
        }
        override fun textAfterCursor(n: Int): String {
            if (currentPrivateMode) return ""
            return currentInputConnection?.getTextAfterCursor(n, 0)?.toString() ?: ""
        }
        override fun apply(ops: List<EditOp>) = applyEngineOps(ops)
        // Round 20 — the "Fix typos" chip's gate, fed by the engine's own per-keystroke context read.
        override fun onProofreadProbe(recent: String, atFieldStart: Boolean) = probeProofread(recent, atFieldStart)
        override fun setPendingChoice(c: NativeKeyboardView.PendingChoice?) {
            // RISK 3 — a shown choice must not sit under a stale inline-
            // autofill offer; a hidden one restores nothing on its own (the
            // next real onPrefixChanged/suggestion push does that).
            if (c != null) clearInlineSuggestions()
            nativeView?.setPendingChoice(c)
            nativeLandscapeView?.setPendingChoice(c)
        }
        override fun setGlideAlternatives(g: NativeKeyboardView.GlideAlternatives?) {
            // RISK 3 twin — same reasoning as [setPendingChoice] just above.
            if (g != null) clearInlineSuggestions()
            nativeView?.setGlideAlternatives(g)
            nativeLandscapeView?.setGlideAlternatives(g)
        }
        override fun setWordState(prefix: String, tail: String) {
            nativeView?.setWordState(prefix, tail)
            nativeLandscapeView?.setWordState(prefix, tail)
        }
        override fun setSuggestions(words: List<String>) {
            nativeView?.setSuggestions(words)
            nativeLandscapeView?.setSuggestions(words)
        }
        override fun flash(msg: String) {
            nativeView?.flash(msg)
            nativeLandscapeView?.flash(msg)
        }
        override fun feedback(type: String) = doVibrate(type)
        override fun speak(text: String) {
            // Same body as AndroidBridge.speak's own post{} block — see that
            // method's doc; fire-and-forget, lazily-created TTS engine.
            if (text.isBlank()) return
            runCatching {
                ensureTts()
                if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "cp_echo_native")
            }
        }
        override fun addNeverCorrectWord(w: String) = doAddNeverCorrectWord(w)
        // stage3/item E — {clipboard} snippet marker; same source as the
        // AndroidBridge/nativeListener clipHistory() JSON, just read here
        // straight from the Kotlin side instead of round-tripping a string.
        override fun clipboardTop(): String? = runCatching {
            val arr = org.json.JSONArray(doClipHistory())
            if (arr.length() == 0) null else arr.getJSONObject(0).optString("text", "").ifEmpty { null }
        }.getOrNull()
        // 5a — see NativeTypingEngine.candidates()' own doc for why this has
        // no JS call site to mirror. Reuses the existing AiEngine/smartReply
        // plumbing (item6-h's own AI-complete chip) rather than a second AI
        // backend: [prefix] is ignored past the emptiness the engine already
        // checked (an on-device "next word" ask needs the PRECEDING text,
        // not the — by construction, for this call — empty word-so-far), so
        // this reads the field itself, private-mode/sensitive-field-gated
        // exactly like [textBeforeCursor] above.
        //
        // aipredict-wrong-capability-gate — deliberately NOT gated on
        // `AiEngine.isSupported()`: that flag is the cached Gemini Nano
        // *Rewriter* checkFeatureStatus() result (plus a chipset allowlist),
        // a wholly different, far narrower capability than what this call
        // actually performs (ML Kit SmartReply, which needs no Gemini Nano
        // and runs on nearly every device). Gating on it made the feature
        // dead on every non-flagship device even though SmartReply itself
        // would have worked. No capability gate is needed here at all:
        // AiEngine.smartReply's own runCatching/addOnFailureListener already
        // degrades to an empty result on any device where SmartReply is
        // genuinely unavailable — see that method.
        override fun aiPredict(prefix: String, onResult: (String?) -> Unit) {
            if (currentPrivateMode || isSensitiveField(currentInputEditorInfo)) {
                onResult(null); return
            }
            val before = currentInputConnection?.getTextBeforeCursor(200, 0)?.toString() ?: ""
            if (before.isBlank()) { onResult(null); return }
            // aipredict-leaks-smartreply-client — self-limiting: never stack
            // a second SmartReply ask on top of one still in flight (its
            // callback is async with no cancel), and never re-run inference
            // for preceding text identical to the last ask (a field refocus
            // or a repeated REST-state request with nothing new typed).
            if (shouldSkipAiPredict(aiPredictInFlight, before, lastAiPredictBefore)) { onResult(null); return }
            aiPredictInFlight = true
            lastAiPredictBefore = before
            runCatching {
                AiEngine.get(this@HorizKeebService).smartReply(before) { list ->
                    aiPredictInFlight = false
                    val word = list.firstOrNull()?.trim()
                        ?.split(Regex("\\s+"))?.firstOrNull()
                        ?.trim(',', '.', '!', '?', ';', ':', '"', '\'')
                    onResult(word)
                }
            }.onFailure { aiPredictInFlight = false; onResult(null) }
        }
        override fun background(block: () -> Unit) { runCatching { nativeSuggestExecutor().execute(block) } }
        override fun main(block: () -> Unit) { handler.post(block) }
    }

    /**
     * typing-1/item F/H/I — applies engine [ops] through the CURRENT
     * InputConnection DIRECTLY, never `doCommitText`/`doCommitPastedText`.
     *
     * glide-wipes-recovery-ledger — RISK 1 used to read "this method's own
     * ledger handling is still `clearAuthored()` only": an autocorrect fix,
     * a glide commit, or a glide-alternative swap arrived here as a batch of
     * [EditOp]s with no per-op "this many chars were keyboard-authored /
     * this many just died" split, so the whole batch just dropped provenance
     * — wiping any in-progress recovery ledger on every glide the user typed.
     * [EditOp.Replace]/[EditOp.Commit] now carry that split optionally
     * (`lossBefore`/`authored`, see their own docs); this method calls
     * `noteBackwardLoss`/`noteAuthored` per op that sets them, in the same
     * delete-then-commit order the edit itself applied, and falls back to
     * `clearAuthored()` only when NO op in the batch opted in — auto-pair's
     * both-halves backspace ([EditOp.DeleteAround]) and a chip revert
     * ([revertChoice]/[onBackspaceIntercept]'s lastAc fallback, both plain
     * `Replace`s with the new fields left at their defaults) still clear,
     * unchanged; see [nativeListener]'s own header comment for what else
     * feeds the ledger on this surface. One begin/endBatchEdit for the whole
     * list, exactly like [nativeListener]'s own `onSuggestionPicked`;
     * `lastSelfEditMs` is set FIRST (before any edit reaches the field).
     *
     * RISK 2 — a macro recorded across an autocorrect/revert must replay the
     * NET effect, not the raw keystrokes a naive per-onChar recording would
     * (those already went out as `"typeKey"` steps for the word AS TYPED;
     * replaying them again here would duplicate it). So each op is ALSO
     * recorded here, once, as the `deleteBack`×n / `commitText` pair
     * [MacroMath.HOOK_METHODS] already knows how to play back — a macro that
     * captured a correction reproduces the CORRECTED field, exactly like one
     * that captured a manual edit would.
     */
    private fun applyEngineOps(ops: List<EditOp>) {
        if (ops.isEmpty()) return
        val ic = currentInputConnection ?: return
        val nowMs = System.currentTimeMillis()
        val unechoed = lastSelfEditNetDelta
        priorSelfEditNetDelta =
            if (unechoed != null && nowMs - lastSelfEditMs < 250) unechoed + (priorSelfEditNetDelta ?: 0) else null
        lastSelfEditMs = nowMs
        // R10-1/5 — see [lastSelfEditNetDelta]'s own doc. Every op this
        // batch is about to apply shifts a collapsed caret by a knowable
        // amount (Replace: text.length-before chars deleted; Commit:
        // text.length; DeleteAround: -before, the after-cursor chars it
        // also removes never move the caret; MoveCursor: by) — summing the
        // WHOLE batch up front, before any of it reaches the field, is
        // exactly what [nativeListener]'s own onChar/onBackspace already do
        // for a single op, and retroactively covers every OTHER
        // applyEngineOps caller this method funnels (autocorrect, chip
        // revert, glide, glide-alternative swap, snippets, auto-pair,
        // inline calc) with the same mechanism, instead of leaving them all
        // to the bare time-window fallback alone.
        lastSelfEditNetDelta = ops.sumOf { op ->
            when (op) {
                is EditOp.Replace -> op.text.length - op.before
                is EditOp.Commit -> op.text.length
                is EditOp.DeleteAround -> -op.before
                is EditOp.MoveCursor -> op.by
            }
        }
        ic.beginBatchEdit()
        var batchOpen = true
        // glide-wipes-recovery-ledger — true the moment any op in this batch
        // opts into ledger provenance (see EditOp.Replace/Commit's own
        // docs); only then is the unconditional clearAuthored() below
        // skipped in favour of the per-op noteBackwardLoss/noteAuthored
        // calls already made inside the loop.
        var ledgerFed = false
        for (op in ops) {
            when (op) {
                is EditOp.Replace -> {
                    if (op.before > 0) {
                        ic.deleteSurroundingText(op.before, 0)
                        repeat(op.before) { MacroRecorder.record("deleteBack") }
                    }
                    ic.commitText(op.text, 1)
                    if (op.text.isNotEmpty()) MacroRecorder.record("commitText", op.text)
                    // Same delete-then-commit order as the edit just applied
                    // — mirrors nativeListener's own onSuggestionPicked doc
                    // ("the replaced prefix is a loss, the picked word is
                    // authored").
                    if (op.lossBefore > 0) { noteBackwardLoss(op.lossBefore); ledgerFed = true }
                    if (op.authored != null) { noteAuthored(op.authored); ledgerFed = true }
                }
                is EditOp.Commit -> {
                    ic.commitText(op.text, 1)
                    if (op.text.isNotEmpty()) MacroRecorder.record("commitText", op.text)
                    if (op.authored != null) { noteAuthored(op.authored); ledgerFed = true }
                }
                is EditOp.DeleteAround -> {
                    ic.deleteSurroundingText(op.before, op.after)
                    repeat(op.before) { MacroRecorder.record("deleteBack") }
                    repeat(op.after) { MacroRecorder.record("deleteForward") }
                }
                is EditOp.MoveCursor -> {
                    // stage3/bug(4) — AutoPair's "step inside the new pair"/
                    // "step over an existing closer" and a snippet's
                    // {cursor} marker (item A/E). This DPAD idiom resolves
                    // against the target field's CURRENT Layout, which a
                    // still-open batch edit has NOT rebuilt yet for the
                    // commit that just landed a few lines above — so a
                    // DPAD_LEFT sent while still batched can clamp to the
                    // stale (pre-commit) layout and land at the END of the
                    // just-inserted text instead of stepping back into it
                    // (repro: HorizKeebServiceNativeCommitTest "typing an
                    // opening bracket..."). keyboard.html never has this
                    // problem because bridge.commitText()/bridge.moveCursor()
                    // are two entirely separate, unbatched bridge calls (see
                    // doCommitText/hostMoveCursor, neither of which opens a
                    // batch edit) — so end OUR batch first, matching that:
                    // the commit is fully landed and laid out before the key
                    // event goes out.
                    if (batchOpen) { ic.endBatchEdit(); batchOpen = false }
                    if (op.by != 0) {
                        val code = if (op.by >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                        repeat(kotlin.math.min(kotlin.math.abs(op.by), 50)) {
                            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                        }
                        MacroRecorder.record("moveCursor", op.by)
                    }
                }
            }
        }
        if (batchOpen) ic.endBatchEdit()
        // RISK 1 — every op that did NOT opt into provenance above (auto-pair
        // both-halves-delete, a chip revert) still falls back to wiping the
        // ledger outright; see this method's own doc header.
        if (!ledgerFed) clearAuthored()
    }

    /** What the focused field asks the boards (BOTH of them) and the engine's glide commit to
     *  auto-capitalise ([computeFieldCapsRequest]); the default (sentences) when there is no field
     *  info to read. */
    private fun fieldCapsRequest(info: EditorInfo?): Int =
        if (info == null) FieldCaps.DEFAULT else computeFieldCapsRequest(info.inputType)

    /** item2/item15 — real text before the cursor for field-focus autocap
     *  resync (see [NativeKeyboardView.onFieldStart]'s own doc), mirroring
     *  keyboard.html's own `realBefore(80)` call in `resetForNewField()`.
     *  "" in a private field or when the field can't be read, which lands
     *  the view back on its blank-field default (arm shift ON when autocap
     *  is on — same as today). Same private-mode gate as [EngineHost]'s own
     *  `textBeforeCursor` (this method's own call sites all run AFTER
     *  [currentPrivateMode] is recomputed for the incoming field — see
     *  onStartInput's own P2.1 comment). */
    private fun realFieldBefore(n: Int = 80): String {
        if (currentPrivateMode) return ""
        return currentInputConnection?.getTextBeforeCursor(n, 0)?.toString() ?: ""
    }

    /**
     * round 29 — the caret just landed (a tap, an arrow key, a field start with the caret in the text): when it stands INSIDE
     * a word — a letter or apostrophe on each side — the board adopts the whole word around it ([NativeKeyboardView.
     * seedWordAroundCaret]) so typing there and the strip work on the whole token, not the half before the caret. [before] is
     * the text the caller has already read before the caret; the ONE extra read (the [MID_WORD_READ] characters after the
     * caret) happens only when [before] ends in a word character, so a caret after a space or punctuation, and every ordinary
     * keystroke, cost nothing. Never in a password / no-suggestions / incognito field: there is nothing to suggest, and the
     * text after the caret is not read at all.
     */
    private fun seedWordAroundCaret(view: View?, before: String) {
        if (view !is NativeKeyboardView && view !is NativeLandscapeKeyboardView) return
        if (before.isEmpty() || !WordPrefixRules.isWordChar(before.last())) return
        if (currentPrivateMode || isSensitiveField(currentInputEditorInfo)) return
        val after = currentInputConnection?.getTextAfterCursor(MID_WORD_READ, 0)?.toString() ?: return
        val right = WordPrefixRules.rightWordOf(after)
        if (right.isEmpty()) return
        when (view) {
            is NativeKeyboardView -> view.seedWordAroundCaret(before, right)
            is NativeLandscapeKeyboardView -> view.seedWordAroundCaret(before, right)
            else -> {}
        }
    }

    /** round 29 — the letters after the caret the LIVE board holds while the caret is inside a word ("" otherwise). */
    private fun activeBoardRightFragment(): String = when (val v = activeBoardView()) {
        is NativeKeyboardView -> v.currentRightFragment()
        is NativeLandscapeKeyboardView -> v.currentRightFragment()
        else -> ""
    }

    // P8.1/RECOVERY-NATIVE — the native keyboard IS keyboard-authored typing,
    // exactly like the WebView/AndroidBridge path, so its ordinary edits now
    // feed the SAME authorship ledger doCommitText/doTypeKey/doDeleteBack do:
    // onChar authors what it commits (noteAuthored, mirroring doCommitText —
    // see that method's own doc; onChar commits via ic.commitText() directly,
    // matching keyboard.html's own onLetter()/fixLoneI() — see onChar's own
    // item2/item15 comment below for why this is NOT doTypeKey/emitCharToField
    // any more), onBackspace reports the loss it just caused
    // (noteSelectionLoss/noteBackwardLoss, the exact body of the shared
    // doDeleteBack), and onSuggestionPicked does both — the replaced prefix is
    // a loss, the picked word is authored — matching what acceptWord() does in
    // keyboard.html (a per-char bridge.deleteBack() loop then one
    // bridge.commitText(), :8630-8640) one call each instead of per character,
    // which lands the same net effect since recordLossLocked coalesces losses
    // that land in the same instant regardless of how many calls produced
    // them. onEnter is UNCHANGED here on purpose: it already delegates to the
    // shared performEnter(), which carries its own correct P8.1 handling
    // (author a literal newline, clear on an action that sends/submits — see
    // that method's own P8.1 comments) — the same body the WebView's
    // bridge.pressEnter() calls with no ledger call of its own around it. This
    // is a DIFFERENT surface from [fallbackListener] just above (that one is
    // the emergency lifeboat for a broken WebView and deliberately, permanently
    // never authors — clearAuthored() there is correct, not a bug); do not
    // "fix" this block to match that one's shape.
    //
    // glide-wipes-recovery-ledger — [applyEngineOps] (the EditOp-batch path:
    // autocorrect fix, glide commit, glide-alternative swap, auto-pair
    // both-halves-delete, chip revert) now feeds the ledger too for the ops
    // that carry provenance (autocorrect fix / glide commit / glide-
    // alternative swap — see EditOp.Replace/Commit's own docs and
    // [applyEngineOps]'s own header for exactly which); auto-pair's
    // both-halves backspace and a chip revert still clear, unchanged, since
    // those ops don't opt in. [onEditPasteClip] is unchanged too: it already
    // routes through doCommitPastedText(), which is the P8.1-correct
    // "foreign text" body (clearAuthored(), never noteAuthored) — a clip is
    // not keyboard-authored regardless of which board pastes it.
    private val nativeListener = object : NativeKeyboardListener {
        override fun onChar(ch: String) {
            lastSelfEditMs = System.currentTimeMillis()
            // R10-1/5 — see [lastSelfEditNetDelta]'s own doc: a plain
            // commitText(ch) at a collapsed caret always advances it by
            // exactly ch.length.
            lastSelfEditNetDelta = ch.length
            // item2/item15 — commit directly via ic.commitText(), exactly like
            // keyboard.html's own onLetter() (`bridge.commitText(out)`,
            // assets/keyboard.html:9269) and fixLoneI()'s own
            // `bridge.commitText('I')` (assets/keyboard.html:9257) — NEVER the
            // sendKeyEvent-based AndroidBridge.typeKey()/doTypeKey() path this
            // used to route through via the now-removed emitCharToField().
            // keyboard.html itself reserves that KeyEvent path for two narrow
            // secondary surfaces only (the emoji-search mini-keyboard's
            // typeChar() and the number pull-strip's emitChar(), :8864/:5238)
            // — never the main keyboard's own letter handler, and never
            // fixLoneI. Mixing sendKeyEvent's asynchronous key-dispatch
            // delivery with commitText's direct Editable edits on this SAME
            // hot path used to let the very next keystroke's own edit
            // interleave with (and reorder or drop) this one — see
            // [NativeKeyboardListener.onFixLoneI]'s own doc for the concrete
            // fixLoneI scenario this caused, and NativeTypingEngine.
            // applyCorrection's own expectSuffix probe for why a dropped/
            // reordered letter here made autocorrect look like it "just
            // doesn't fire" (item15): the field no longer held what the
            // engine believed it had just typed.
            currentInputConnection?.commitText(ch, 1)
            InputLatencyProbe.onCommit("native")
            clearInlineSuggestions()   // the user typed past whatever autofill offered
            // P8.1 — see this block's own header comment: the commitText call
            // above just committed [ch] into the field, exactly like
            // doCommitText()'s own commit, so it is authored the same way.
            noteAuthored(ch)
            // typing-1/item D/RISK 6 — keyboard.html:9266's "typing on closes
            // the pending-choice window", plus the generic epoch bump every
            // edit that isn't the fresh boundary itself needs.
            engine().onCharTyped(ch)
            // Analytics & Trends: typing-speed meter. A flag read and a few additions, nothing queued (see AnalyticsCollector.onKey).
            analyticsKey()
            // WAVE E / MACROS — recorded under the SAME "typeKey" hook name as
            // before this commit-vs-sendKeyEvent fix, even though the edit
            // itself is now a plain commitText: a macro replays the CHARACTER
            // typed, not the delivery mechanism that produced it, and
            // MacroMath.play()'s own "typeKey" step already replays through
            // ToolsHost.typeKey()/doTypeKey() regardless (a separate, still-
            // sendKeyEvent-based playback path this fix does not touch).
            MacroRecorder.record("typeKey", ch)
        }
        override fun onBackspace() {
            lastSelfEditMs = System.currentTimeMillis()
            val ic = currentInputConnection ?: return
            val sel = ic.getSelectedText(0)
            // P8.1 — the exact body of the shared doDeleteBack() (see that
            // method's own doc): a selection-clear reports the selection text
            // as a loss (verified against the ledger's own tail before it is
            // trusted, inside noteSelectionLoss itself — this call site never
            // reads the field for content, only for its LENGTH/identity), an
            // ordinary single-char delete reports one character lost.
            // R10-1/5 — see [lastSelfEditNetDelta]'s own doc: a cleared
            // selection collapses the caret to its own start (net shift =
            // minus its length); an ordinary delete removes exactly 1
            // character before the caret.
            lastSelfEditNetDelta = if (sel.isNullOrEmpty()) -1 else -sel.length
            if (!sel.isNullOrEmpty()) {
                ic.commitText("", 1)   // clear the selection
                noteSelectionLoss(sel.toString())
            } else {
                noteBackwardLoss(deleteCodePointBefore(ic))
            }
            // typing-1/RISK 6 — only reached when onBackspaceIntercept() did
            // NOT already handle this press (see that override below); still
            // an edit that must invalidate any in-flight background correction.
            engine().bumpEpoch()
            engine().onOrdinaryBackspace()   // stage3/item B — 9305's own dblSpaceMark=null
            analyticsBackspace()
            MacroRecorder.record("deleteBack")   // see onChar's own note
        }
        // item2/item15 — [NativeKeyboardView.fixLoneI]'s own correction, as
        // ONE atomic InputConnection batch (see [NativeKeyboardListener.
        // onFixLoneI]'s own doc for why the default onBackspace()+onChar("I")
        // pair this overrides is unsafe here specifically): a bare backspace
        // then a separate commitText call left a window for the VERY NEXT
        // keystroke's own edit (the space/punctuation/digit closing this
        // word, committed a few lines later in [NativeKeyboardView.commit])
        // to land in between, which is exactly the "I appears after the
        // space" / "I never appears" symptom. Ledger discipline mirrors
        // [onSuggestionPicked] just below: the "i" is a loss, the "I" that
        // replaces it is authored.
        override fun onFixLoneI() {
            lastSelfEditMs = System.currentTimeMillis()
            val ic = currentInputConnection ?: return
            // R10-1/5 — see [lastSelfEditNetDelta]'s own doc: deletes exactly
            // 1 char then commits exactly 1 ("I") at a collapsed caret, so
            // the net shift is always 0 — never guessed, always true of
            // this one fixed-shape edit. Set only once the edit is actually
            // going to happen (past the [ic] null check), same as
            // [onBackspace]'s own ordering just above.
            lastSelfEditNetDelta = 0
            ic.beginBatchEdit()
            ic.deleteSurroundingText(1, 0)
            ic.commitText("I", 1)
            ic.endBatchEdit()
            noteBackwardLoss(1)
            noteAuthored("I")
            InputLatencyProbe.onCommit("native")
            engine().onCharTyped("I")
            MacroRecorder.record("deleteBack")
            MacroRecorder.record("typeKey", "I")
        }
        override fun onEnter() {
            lastSelfEditMs = System.currentTimeMillis()
            // R10-1/5 — deliberately left null (NOT guessed as 0), unlike
            // every sibling override above/below: performEnter() has several
            // branches (insert a literal newline vs. fire an editor action
            // vs. a raw sendKeyEvent) that do not all shift the caret by the
            // same, or even a predictable, amount. See [lastSelfEditNetDelta]'s
            // own doc for why guessing wrong here is worse than not guessing
            // at all. Falls back to the bare time-window heuristic, exactly
            // as before.
            // P8.1 — performEnter() already carries its own correct ledger
            // handling (author a literal newline, clear on send/submit); do
            // NOT clearAuthored() again here — that used to unconditionally
            // wipe out the newline performEnter() had just authored, which is
            // exactly backwards now that this surface feeds the ledger. See
            // this block's own header comment.
            performEnter()
            engine().bumpEpoch()
        }
        override fun onSuggestionPicked(word: String, replacing: String) {
            lastSelfEditMs = System.currentTimeMillis()
            val ic = currentInputConnection ?: return
            // R10-1/5 — see [lastSelfEditNetDelta]'s own doc: deletes
            // replacing.length chars then commits "$word " (word.length+1
            // chars, the trailing space included) at a collapsed caret. Set
            // only once the edit is actually going to happen (past the [ic]
            // null check), same as [onBackspace]'s own ordering above.
            lastSelfEditNetDelta = word.length + 1 - replacing.length
            ic.beginBatchEdit()
            // P8.1 — mirrors acceptWord() in keyboard.html (:8630-8640): the
            // replaced prefix is a loss (deleted BEFORE the new word lands,
            // same order as the JS's per-char bridge.deleteBack() loop), the
            // picked word — committed keyboard text, exactly like accepting a
            // suggestion in the WebView is — is authored.
            if (replacing.isNotEmpty()) {
                ic.deleteSurroundingText(replacing.length, 0)
                noteBackwardLoss(replacing.length)
            }
            ic.commitText("$word ", 1)
            noteAuthored("$word ")
            ic.endBatchEdit()
            InputLatencyProbe.onCommit("native")
            clearInlineSuggestions()
            engine().bumpEpoch()
            runCatching { engine().analyticsSuggestionPicked(word, replacing.length) }   // Analytics: a word typed + keystrokes saved
        }
        // round 29 — a chip tapped while the caret stands INSIDE a word: the WHOLE token is replaced, the part before the caret
        // AND the part after it, in one batch; nothing outside the word is touched and the caret ends right after the new text.
        // The field is checked first (it must still read exactly what the board believes: [replacingBefore] letters before the
        // caret and [replacingAfter] after it, all word characters), so a stale chip changes nothing.
        override fun onMidWordSuggestionPicked(word: String, replacingBefore: Int, replacingAfter: Int) {
            lastSelfEditMs = System.currentTimeMillis()
            val ic = currentInputConnection ?: return
            val left = ic.getTextBeforeCursor(replacingBefore, 0)?.toString() ?: return
            val right = ic.getTextAfterCursor(replacingAfter, 0)?.toString() ?: return
            val leftOk = left.length >= replacingBefore && left.takeLast(replacingBefore).all { WordPrefixRules.isWordChar(it) }
            val rightOk = right.length >= replacingAfter && right.take(replacingAfter).all { WordPrefixRules.isWordChar(it) }
            if (!leftOk || !rightOk) { engine().bumpEpoch(); return }
            // R10-1/5 — see [lastSelfEditNetDelta]'s own doc: the caret ends right after [word], i.e. moves by its length
            // minus what stood before it.
            lastSelfEditNetDelta = word.length - replacingBefore
            ic.beginBatchEdit()
            ic.deleteSurroundingText(replacingBefore, replacingAfter)
            ic.commitText(word, 1)
            ic.endBatchEdit()
            // P8.1 — the part before the caret is a loss like any replaced prefix, the new word is authored; the part after
            // the caret is not part of the ledger (it only ever tracks what stands before the caret).
            noteBackwardLoss(replacingBefore)
            noteAuthored(word)
            InputLatencyProbe.onCommit("native")
            clearInlineSuggestions()
            engine().bumpEpoch()
            runCatching { engine().analyticsSuggestionPicked(word, replacingBefore) }
        }
        // typing-1/item D — the boundary. The interface already declares
        // onWordFinalised (fired by both boards' commit paths); this is its
        // first real implementor.
        override fun onWordFinalised(word: String, breaker: String) {
            engine().onWordFinalised(word, breaker)
        }
        // migration/auto-translate — see [maybeAutoTranslateBoundary]'s own doc.
        override fun onTypingBoundary(tail: String) {
            maybeAutoTranslateBoundary()
        }
        // typing-1/item I.
        override fun onBackspaceIntercept(): Boolean = engine().onBackspaceIntercept()
        // typing-1/item H.
        override fun onPendingChoiceTap(keepTyped: Boolean) {
            engine().onPendingChoiceTap(keepTyped)
        }
        // stage3/item A — every field read this needs (the ONE new
        // getTextAfterCursor(1,0)) happens INSIDE the engine call itself.
        override fun onAutoPairKey(ch: Char, textBefore: String): Boolean =
            engine().handleAutoPairKey(ch, textBefore)
        // stage3/item B/E.
        override fun onSpaceKey(prefix: String, tail: String): Boolean =
            engine().onSpaceKey(prefix, tail)
        override fun onPlainSpaceCommitted(tail: String) = engine().onPlainSpaceCommitted(tail)
        override fun onEnterKey(): Boolean = engine().onEnterKey()
        // stage3/item F.
        override fun onCalcTrigger(): Boolean = engine().onCalcTrigger()
        // stage3/item C.
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {
            engine().onGlide(visited, path, centers, keyWidth, capsOn)
        }
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean, capsLocked: Boolean) {
            engine().onGlide(visited, path, centers, keyWidth, capsOn, capsLocked)
        }
        override fun onGlideStroke(stroke: GlideStroke, capsOn: Boolean, capsLocked: Boolean) {
            engine().onGlideStroke(stroke, capsOn, capsLocked)
        }
        // typing-1/item G glide twin of onPendingChoiceTap.
        override fun onGlideAlternativeTap(word: String) {
            engine().onGlideAlternativeTap(word)
        }
        // typing-6/item — renderSmartActionChips's three onClick handlers.
        override fun onSmartChipOpen(uri: String) {
            runCatching {
                if (!IntentGuards.isSafeViewUri(uri)) return@runCatching
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri))
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            }
        }
        override fun onSmartChipActOn(phoneText: String) = openSmartActionApps(phoneText)
        override fun onSmartChipCopy(text: String) {
            runCatching {
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("clackpad", text))
            }
        }
        // R10-11 — one of the floating P/W/M/T/S app-launch chips was
        // tapped; [uri] is already [SmartActionDetector.appLaunchChips]'
        // final `tel:`/`https://wa.me/`/`sms:`/`https://t.me/`/
        // `https://signal.me/` target. Same guarded shape as [onSmartChipOpen]
        // just above (runCatching, not an explicit resolveActivity check) so
        // a device with WhatsApp/Telegram/Signal not installed just fails
        // quietly instead of crashing the IME process — startActivity throws
        // ActivityNotFoundException for a URI no installed app can view,
        // and that's the ONLY exception this needs to swallow here.
        override fun onAppSuggestOpen(uri: String) {
            runCatching {
                if (!IntentGuards.isSafeViewUri(uri)) return@runCatching
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri))
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            }
        }
        override fun onSmartChipDismiss(matchText: String) {
            smartChipDismissedText = matchText
            nativeView?.setSmartChip(null)
            nativeLandscapeView?.setSmartChip(null)
            // keyboard.html:5220-5221 — dismissing immediately re-runs
            // refreshSugg() so ordinary suggestions/REST show right away,
            // rather than waiting for the next keystroke to notice.
            onPrefixChanged(activeBoardCurrentPrefix())
        }
        override fun onPrefixChanged(prefix: String) {
            // item6-h — re-derived from live cursor text on every call (not
            // keyed off [prefix] itself), so this both shows the chip right
            // after a '.'/'!'/'?'/emoji clears the prefix AND hides it again
            // the moment the user starts a new word (prefix goes non-empty).
            refreshCompleteChip()
            refreshProofreadChip()
            val gen = ++nativeSuggestGen
            // P2.1 — no completions in password / no-personalized-learning /
            // force-incognito fields, the same gate the WebView strip
            // honours. typing-2/item F: an EMPTY prefix no longer short-
            // circuits here — it now falls through to engine.candidates'
            // own REST-state branch (keyboard.html's own "at rest" starter
            // list, :5081-5086), still behind this exact privacy gate.
            if (currentPrivateMode || isSensitiveField(currentInputEditorInfo)) {
                // echoTyped = false: the boards prepend the user's own typed word to whatever
                // they are given, which would print a password / incognito word on the strip.
                nativeView?.setSuggestions(emptyList(), echoTyped = false)
                nativeLandscapeView?.setSuggestions(emptyList(), echoTyped = false)
                nativeView?.setSmartChip(null)
                nativeLandscapeView?.setSmartChip(null)
                return
            }
            // typing-6/item — detectSmartAction() (refreshSugg :5074-5075):
            // takes over the strip ahead of ordinary suggestions, but never
            // while a pendingChoice/glide-alternatives row already owns it
            // (that already-showing row is a higher-priority, time-boxed
            // "did we get this right?" — see [NativeKeyboardView.
            // drawSuggestionStrip]'s own priority chain doc). smartchip-
            // missing-codemode-gate — keyboard.html additionally wraps the
            // whole block in `if(!CFG.codeMode)` (:5073-5076); without it a
            // phone/address-shaped run of digits or words in a terminal/IDE
            // app (an IP+port, a path) hijacks the strip with a Call/Maps
            // chip the JS never shows there. [currentCodeMode] is already
            // computed per field (see `isCodeApp(pkg)` at onFieldStart).
            val smartChipsOn = prefBool(prefs(), "smart_chips", true)
            val eligible = smartChipEligible(currentCodeMode, engine().pendingChoice != null, engine().glideAlternatives != null)
            // per-keystroke-ipc-smart-chip-probe — only pay for the
            // getTextBeforeCursor IPC round trip when the pref is actually
            // on, matching detectSmartAction()'s own smartChips===false
            // short-circuit ahead of its realBefore(200) read (:5183-5184).
            if (shouldProbeSmartChips(smartChipsOn, eligible)) {
                val before = if (currentPrivateMode) "" else currentInputConnection?.getTextBeforeCursor(200, 0)?.toString() ?: ""
                val smartMatch = SmartActionDetector.detect(before, smartChipsOn, smartChipDismissedText)
                if (smartMatch != null) {
                    nativeView?.setSmartChip(smartMatch)
                    nativeLandscapeView?.setSmartChip(smartMatch)
                    return
                }
            }
            nativeView?.setSmartChip(null)
            nativeLandscapeView?.setSmartChip(null)
            // item8-d: WordPrefixRules.append always lowercases [prefix]
            // (load-bearing — see its own kdoc), so the capital the user
            // actually typed ("Lond") would otherwise be silently dropped
            // when a completion is accepted ("london" instead of "London").
            // Captured on the MAIN thread, before handing off to the
            // background executor — never read view state off it.
            val leadCap = activeBoardPrefixLeadCap()
            // round 22 fix-up — a field that wants every letter a capital, or the caps lock: the completions read that way
            val allCaps = activeBoardTypesAllCaps()
            // round 29 — inside a word the candidates are the whole token's (left + right of the caret)
            engine().candidates(prefix, leadCap, allCaps, activeBoardRightFragment()) { out ->
                if (gen == nativeSuggestGen) {
                    nativeView?.setSuggestions(out)
                    nativeLandscapeView?.setSuggestions(out)
                }
            }
        }
        override fun onFeedback(type: String) = doVibrate(type)
        override fun onProofread() { doProofread() }
        override fun onPrimaryChipTap() { doAiCompleteChipTap() }
        // round-5/item5 — the strip's pinned Define/Similar actions.
        override fun onDefineRequest(word: String, similar: Boolean) = doOpenDefineSheet(word, similar)

        // round-5/item1 — the in-keyboard query mode. The board owns the
        // query buffer and both bands; this side owns the SEARCH (off the
        // main thread) and what a hit does.
        override fun onSearchQueryChanged(kind: KeyboardSearchKind, query: String) = doSearchQuery(kind, query)
        override fun onSearchResultTap(kind: KeyboardSearchKind, value: String) = doSearchResultTap(kind, value)
        override fun onSearchSubmit(kind: KeyboardSearchKind, query: String) = doSearchSubmit(kind, query)
        // The board exited on its own (✕, or backspace on an empty query) —
        // give back what [doOpenKeyboardSearch] took away: the tools panel,
        // on the tab the user was searching from ([toolsTabBeforeSearch], taken
        // when the panel was closed for the query — row-mode tabs included,
        // which [lastMoreOptionsTab] deliberately never holds). Mirrors the
        // Back-key exit in [onKeyDown].
        // SMART_ACTION_APPS never came from a tab or a panel (it opens
        // straight off the strip's phone chip — see [openSmartActionApps]),
        // so there is no panel to give back; just drop its own state.
        override fun onSearchClosed(kind: KeyboardSearchKind) = exitSearch(kind)
        // Jotpad: the board asks before it throws a typed idea away (see [onJotCloseRequested]).
        override fun onSearchCloseRequested(kind: KeyboardSearchKind, query: String): Boolean = onJotCloseRequested(kind)

        // ── Wave C — trackpad / edit overlay / gestures / tokens / one-hand ──
        // Every one of these routes onto the SAME shared host operations the
        // JS/AndroidBridge path already uses (see that section's own doc,
        // right before AndroidBridge) — no logic is reimplemented here.

        override fun onCursorMove(dx: Int, dy: Int) {
            if (dx != 0) hostMoveCursor(dx)
            if (dy != 0) hostMoveCursorVert(dy)
        }
        override fun onCursorClick(secondary: Boolean) {
            // Mirrors attachOrb's own tap-without-a-real-pointer behaviour: a
            // lone single tap (secondary=false, no system pointer) does
            // nothing in the JS either (see NativeTrackpad's own class doc).
            if (ShizukuMouseController.ready) hostPadClick(secondary)
            else if (secondary) hostSelectWord()
        }
        // item16-g7 — tp_click_mode=="shortcuts": the landscape trackpad's
        // Left/Right Click buttons send copy/paste instead of a mouse click,
        // exactly like keyboard.html's own fireTp (keyboard.html:14936)
        // routes through the SAME bridge.keyCombo the edit overlay's
        // Copy/Cut/Paste/Undo/Redo row already uses — see hostKeyCombo's own
        // doc for why that keeps a user's Ctrl Key Combos remap in effect
        // here too.
        override fun onCursorClickShortcut(secondary: Boolean) = hostKeyCombo(if (secondary) "v" else "c")
        override fun onSelectWordTap() = hostSelectWord()
        override fun onSelectStart() = hostSelectStart()
        override fun onSelectDrag(granularity: String, direction: Int) = hostExtendSelectionBy(granularity, direction)
        override fun onSelectionDragEnd() = hostSyncContext()
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {
            if (selecting) {
                if (dx != 0) hostExtendSelectionBy(unit, if (dx >= 0) 1 else -1)
                if (dy != 0) hostExtendSelectionBy("line", if (dy >= 0) 1 else -1)
            } else {
                if (dx != 0) hostMoveCursorBy(unit, if (dx >= 0) 1 else -1)
                if (dy != 0) hostMoveCursorBy("line", if (dy >= 0) 1 else -1)
            }
        }
        // Home/End/Page Up/Page Down have no "extend selection" variant in the
        // JS either (doEditMove only branches on select-mode for the arrow
        // cluster) — [selecting] is deliberately ignored here to match.
        override fun onEditHome(selecting: Boolean) = hostMoveCursorLine(-1)
        override fun onEditEnd(selecting: Boolean) = hostMoveCursorLine(1)
        override fun onEditPageUp(selecting: Boolean) = hostPageScroll(-1)
        override fun onEditPageDown(selecting: Boolean) = hostPageScroll(1)
        override fun onEditSelectAll() = hostSelectAll()
        override fun onEditSelectWord() = hostSelectWord()
        override fun onEditSelectLine() = hostSelectLine()
        override fun onEditSelectParagraph() = hostSelectParagraph()
        override fun onEditDeleteWord(direction: Int) = hostDeleteWord(direction)
        override fun onEditDeleteLine() = hostDeleteLine()
        // "note" is the edit overlay's Clipboard-row "Note" button: save the selection (else the field) as a note.
        override fun onEditClipboardAction(ch: String) {
            if (ch == "note") doJotSaveField(jotClearOption(), showBand = true) else hostKeyCombo(ch)
        }
        override fun onEditClips(): List<ClipFlowMath.ClipItem> =
            ClipFlowMath.parseClipHistory(hostClipHistory()).take(8)
        override fun onEditPasteClip(text: String) {
            // Mirrors AndroidBridge.commitPastedText's own lastSelfEditMs stamp
            // (set by the JavaBridge-thread wrapper there; this path already
            // runs on the main thread, so it's set directly here) — see
            // doCommitPastedText's own doc for why this is NOT doCommitText.
            lastSelfEditMs = System.currentTimeMillis()
            doCommitPastedText(text)
        }
        override fun onToken(token: String) = handleNativeToolsToken(token)
        override fun onTokenLongPress(token: String) = handleNativeToolsTokenLongPress(token)
        override fun onFnKey(keyCode: Int) = hostSendKeyCode(keyCode)
        override fun onRowOrderChanged(items: List<String>) { prefs().edit().putString("row_items", items.joinToString(",")).apply() }
        override fun onCtrlCombo(letter: String) = hostKeyCombo(letter)
        override fun onGesture(action: String) = performGestureAction(action)
        override fun onGestureContinuous(action: String, dir: Int) {
            when (action) { "volume" -> hostVolumeAdjust(dir); "wordjump" -> hostWordJump(dir) }
        }
        override fun onOneHandChanged(mult: Int, side: String) = hostSetOneHand(mult, side)
    }

    /**
     * round-10/item13-14 — [NativeNumericKeypad]'s tiny listener, wired onto
     * the SAME [nativeListener] methods every other board's key presses
     * already funnel through (onChar/onBackspace/onEnter), rather than a
     * second copy of their InputConnection/ledger/macro-recorder bodies. A
     * digit tap is dispatched exactly like an ordinary [NativeKeyboardView]
     * letter key — [nativeListener.onChar] does not care that a digit came
     * from a different board — and Confirm is dispatched exactly like the
     * QWERTY board's own Enter key, so it carries the field's real action
     * (search/go/send/done/next/prev/return) via [performEnter] unchanged.
     */
    /** The payment keypad's keys through the same [nativeListener] path the numeric keypad uses: a digit or "." commits text, Backspace
     *  deletes (the keypad itself repeats a held Backspace, each repeat arrives as another "down"). Keys are never logged. */
    private val numpadKeyListener = NumpadKeyListener { key, phase, _ ->
        if (phase == "down") when {
            key == "Backspace" -> nativeListener.onBackspace()
            key.length == 1 && (key[0] in '0'..'9' || key[0] == '.') -> nativeListener.onChar(key)
        }
    }

    /** The payment keypad, created on first use. Null (so the caller falls back to [NativeNumericKeypad]) when its kill switch
     *  is tripped, safe mode is on, or creating it throws (counted by [Containment]). */
    private fun obtainNumpad(): NativeNumpadKeypad? {
        if (NumpadPolicy.safeModeOn(this)) return null
        return Containment.guard(Containment.Feature.NUMPAD, null) {
            nativeNumpadView ?: NativeNumpadKeypad(this).also { v ->
                v.keyListener = numpadKeyListener
                v.onFailure = { runCatching { (v.parent as? ViewGroup)?.removeView(v) }; nativeNumpadView = null; handler.post { runCatching { populateInputView() } } }
                v.onHeightChanged = { handler.post { applyWindowGeometry() } }
                nativeNumpadView = v
                // Settings > Numpad changes reach an open keypad at once; a new keyboard accent, theme pack or App Profiles
                // colour repaints an "accent" glow, only when its colour actually changes
                val l = SharedPreferences.OnSharedPreferenceChangeListener { sp, k ->
                    val nv = nativeNumpadView ?: return@OnSharedPreferenceChangeListener
                    when (k) {
                        NumpadOptions.KEY_OPTIONS -> nv.applyOptions(NumpadOptions.load(sp), resolveGlowOverride())
                        "glow_color", ThemeStore.ACTIVE_KEY, "app_profiles" -> nv.refreshAccent(resolveGlowOverride())
                    }
                }
                numpadPrefsListener = l
                prefs().registerOnSharedPreferenceChangeListener(l)
            }
        }
    }

    private val numericKeypadListener = object : NativeNumericKeypadListener {
        override fun onDigit(ch: Char) = nativeListener.onChar(ch.toString())
        override fun onBackspace() = nativeListener.onBackspace()
        override fun onConfirm() = nativeListener.onEnter()
        override fun onFeedback(type: String) = doVibrate(type)
    }

    // ─────────────────────────────────────────────────────────────────────
    // WAVE E — the native tools panel: mounting, geometry/nav/theme sync,
    // the "tools"/tab-token → [NativeToolsPanel.open] router, and the macro-
    // recording badge overlay. All native-keyboard-only — the WebView path's
    // equivalent is `showClipboard()`/`sizeClipPanel()`/`updateMacroRecBadge()`
    // in keyboard.html, untouched by this wave.
    // ─────────────────────────────────────────────────────────────────────

    /** The currently attached native board view (portrait or landscape),
     *  whichever [isLandscape] says is active — the one thing every tools-
     *  panel geometry/measurement call needs and neither view exposes a
     *  shared type for (see [nativeLandscapeView]'s own doc). `null` before
     *  either has ever been attached. */
    private fun activeBoardView(): View? = if (isLandscape()) nativeLandscapeView else nativeView

    /** The design-unit canvas width the active board view measures against —
     *  [PortraitLayout.KBW] (1637) in portrait, [LandportLayout.LW] (3200) in
     *  landscape — matching [NativeToolsPanel.setGeometry]'s own `kbw` param. */
    private fun toolsKbw(): Int = if (isLandscape()) LandportLayout.LW else PortraitLayout.KBW

    /**
     * Push the tools panel's geometry from the active board view's OWN laid-
     * out pixel size — `scale = view.width / kbw` (same convention as every
     * other native surface), `kbh = view.height / scale`. Deriving kbh this
     * way (rather than reading the view's own design-unit geometry object)
     * is deliberate: both [NativeKeyboardView] and [NativeLandscapeKeyboardView]
     * keep that geometry `private` and this wave may not edit either file to
     * expose it (see [nativeLandscapeView]'s own doc) — the laid-out pixel
     * size is the one thing already public (inherited from [View]) on both.
     * No-ops before the view has been laid out at least once (`width <= 0`).
     */
    private fun syncToolsPanelGeometry() {
        val panel = toolsPanel ?: return
        val v = activeBoardView() ?: return
        val vw = v.width
        if (vw <= 0) return
        val kbw = toolsKbw()
        val scale = vw.toFloat() / kbw
        val kbh = if (scale > 0f) Math.round(v.height / scale) else 0
        panel.setLandscape(isLandscape())
        panel.setGeometry(kbw, kbh, scale)
        defineSheet?.setGeometry(kbw, kbh, scale)
    }

    /**
     * Reported: "when opening one of the things that's outside (on the
     * Trackpad Row), we shouldn't show the bottom strip with the back
     * button and all that. The trackpad row remains and moves up to align
     * with the top edge of the keyboard." Three views coordinate to make
     * that true, and this is the one place that drives all three together:
     *
     * 1. [toolsPanel] opens with `suppressNav=true` ([NativeToolsPanel.open]
     *    — no Back pill, no tab icons, the body gets its full bounds).
     * 2. The panel's own container [FrameLayout.LayoutParams] gets a
     *    `topMargin` of one [PortraitLayout.FUNC_H] band, and the panel's
     *    OWN geometry is pushed with `kbh` shrunk by that same amount — so
     *    the panel (added as a LATER sibling of the board view, and so
     *    normally painted OVER it — see [ensureToolsPanel]'s own doc)
     *    simply doesn't extend into that top band at all, leaving whatever
     *    the board view draws there visible underneath.
     * 3. [NativeKeyboardView.setToolsRowModeActive] moves `functionRow` (the
     *    Trackpad Row) from its ordinary [PortraitGeometry.funcY] position
     *    to `y=0` — i.e. exactly the band the panel just vacated — so it's
     *    the one thing left showing through.
     *
     * Portrait-native only (mirrors [NativeAppSuggestOverlay]'s own scope):
     * [NativeLandscapeKeyboardView]'s quick-access strip (the landscape twin of the Trackpad
     * Row) lives INSIDE its centre console, so there is no row band to vacate and keep visible;
     * a quick-access tap in landscape opens the panel over the whole board, with its nav
     * ([openToolsTab]'s own `rowModeAvailable` guard) as the side column
     * [NativeToolsPanel.setLandscape] gives that board — Back closes it.
     */
    private fun enterToolsRowMode() {
        val panel = toolsPanel ?: return
        val board = (if (!isLandscape()) nativeView else null) ?: return
        val vw = board.width
        if (vw <= 0) return
        val kbw = toolsKbw()
        val scale = vw.toFloat() / kbw
        val fullKbh = Math.round(board.height / scale)
        val funcH = PortraitLayout.FUNC_H
        val lp = (panel.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        lp.topMargin = Math.round(funcH * scale)
        panel.layoutParams = lp
        panel.setGeometry(kbw, (fullKbh - funcH).coerceAtLeast(0), scale)
        board.setToolsRowModeActive(true)
    }

    /** Undoes [enterToolsRowMode] — restores the panel's container margin,
     *  its full-height geometry (via [syncToolsPanelGeometry]), and the
     *  Trackpad Row's ordinary position. Safe to call even when row mode
     *  was never entered (e.g. every ordinary panel close runs through
     *  this via [toolsPanel]'s own `onClosed`, set in [ensureToolsPanel]) —
     *  each step is already a no-op in that case. */
    private fun exitToolsRowMode() {
        val panel = toolsPanel
        val lp = panel?.layoutParams as? FrameLayout.LayoutParams
        if (lp != null && lp.topMargin != 0) {
            lp.topMargin = 0
            panel.layoutParams = lp
        }
        nativeView?.setToolsRowModeActive(false)
        syncToolsPanelGeometry()
    }

    /** The one place [handleNativeToolsToken] opens [toolsPanel] from —
     *  enters/leaves Trackpad Row mode ([enterToolsRowMode]/
     *  [exitToolsRowMode]) exactly when the open actually crosses that
     *  boundary, then opens [tab] with the resulting `suppressNav`.
     *
     *  THE RULE THIS ENFORCES FOR EVERY CALLER: the panel never opens on a tab its own nav has
     *  no entry for, except from that tab's own Trackpad Row shortcut, which has no nav at all
     *  by design. With the nav up, a [tab] the nav can't show ([NativeToolsPanel.canShowWithNav] —
     *  today only a tab outside the catalogue — One-handed, which exists only as a row shortcut)
     *  becomes [NativeToolsPanel.resolveNavTab]'s pick; a catalogue tab the nav merely doesn't
     *  list (the `hfixed` pick leaves it out, Private Mode drops it) is added to the nav by
     *  [NativeToolsPanel.open] for as long as the panel stays open. Callers with no particular
     *  tab in mind ask [moreOptionsTab] first. */
    private fun openToolsTab(tab: String, suppressNav: Boolean) {
        val panel = toolsPanel ?: return
        val rowModeAvailable = usingNative && !isLandscape()
        val effectiveSuppress = suppressNav && rowModeAvailable
        val target = if (effectiveSuppress || panel.canShowWithNav(tab)) tab else panel.resolveNavTab(tab)
        if (effectiveSuppress) {
            if (toolsRowModeTabId != tab) {
                toolsRowModeTabId = tab
                enterToolsRowMode()
            }
        } else if (toolsRowModeTabId != null) {
            toolsRowModeTabId = null
            exitToolsRowMode()
        }
        panel.open(target, effectiveSuppress, pinInNav = true)
    }

    /** What the `"tools"` token ("More options") opens: the tab last used WITH the nav
     *  ([lastMoreOptionsTab]) — but only while the nav the user can see still lists it — else the
     *  nav's first tab ([NativeToolsPanel.resolveNavTab]). Never a tab the nav has no entry for:
     *  not Clipboard when the Trackpad Row already has a Clipboard button. */
    private fun moreOptionsTab(panel: NativeToolsPanel): String = panel.resolveNavTab(lastMoreOptionsTab)

    /** Open [tab] for a request that names a tab but comes from neither the nav nor a row icon —
     *  the Macros badge, the Float long-press on "More options". If the Trackpad Row has its own
     *  button for [tab] (so the nav deliberately lists no entry for it) this is that button's
     *  tap: row mode, no nav. Otherwise it opens with the nav, which gains an entry for [tab]
     *  if it had none ([openToolsTab]). */
    private fun openToolsTabFromDeepLink(tab: String) {
        val panel = toolsPanel ?: return
        val viaRow = usingNative && !isLandscape() && panel.hasRowShortcut(tab)
        openToolsTab(tab, suppressNav = viaRow)
    }

    /** Push the user's nav-bar layout/label-mode/fixed-tabs picks — the same
     *  three prefs [KbConfig] parses for the WebView's own config push
     *  (`nav_bar_layout`/`nav_label_mode`/`nav_fixed_tabs`, KbConfig.kt
     *  ~417-421) — with the same defaults, so a fresh install behaves
     *  identically on either surface. Also pushes the set of tab ids the
     *  user's own Trackpad Row (Settings ▸ Trackpad Row, `row_items` —
     *  [KbConfig.rowItems]) already gives a one-tap shortcut to, read via
     *  the SAME [NativeFunctionRow.parseTokens] the real on-screen row
     *  builds its tokens from and the SAME [ToolsTabs.tabForToken] lookup
     *  [handleNativeToolsToken] routes those taps through — so "does this
     *  tab have a row shortcut right now" can never drift from "does
     *  tapping this row icon actually open this tab". Reported: "Clipboard
     *  and emojis don't need to be inside as they are already directly
     *  accessible from the trackpad row... applies for any option
     *  accessible from the trackpad row." See [NativeToolsPanel.allTabs]'s
     *  own doc for where this set is actually excluded. */
    private fun pushToolsNav() {
        val panel = toolsPanel ?: return
        val p = prefs()
        val layout = p.getString("nav_bar_layout", "hfixed") ?: "hfixed"
        val labelMode = p.getString("nav_label_mode", "both") ?: "both"
        val fixedCsv = p.getString("nav_fixed_tabs", "") ?: ""
        val fixed = fixedCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        panel.setNav(layout, labelMode, fixed)
        panel.setLandscape(isLandscape())
        val rowTabs = NativeFunctionRow.parseTokens(KbConfig.rowItems(p))
            .mapNotNull { ToolsTabs.tabForToken(it) }.toSet()
        panel.setRowShortcutTabs(rowTabs)
    }

    /** `CFG.glowColor` (`--v`), read straight from the same pref
     *  [NativeKeyboardView.applyPrefs] parses — that accessor is `private`
     *  there (a file this wave may not edit — see [nativeLandscapeView]'s own
     *  doc), so this is a small local re-derivation, not a call into it. Only
     *  [SkinTheme.glowColor] matters to [NativeToolsPanel] (see its own
     *  `setTheme` doc), so every other [SkinTheme] field is left at its
     *  default. */
    private fun toolsGlowColor(): Int = runCatching {
        Color.parseColor(ThemeApply.overlay(this, prefs()).getString("glow_color", "#8E7BFF"))
    }.getOrDefault(Color.parseColor("#8E7BFF"))

    private fun pushToolsTheme() {
        val t = SkinTheme(glowColor = toolsGlowColor())
        toolsPanel?.setTheme(t)
        defineSheet?.setTheme(t)
    }

    /** Backing store for [toolsHost]'s `capabilities` — see that property's
     *  own comment for why it is cached rather than recomputed per access.
     *  The defaults here (recovery/float available, nothing else) are never
     *  actually observed: [refreshToolsCapabilities] runs before the panel
     *  that reads this can be opened (from [activateNativeKeyboard]). */
    @Volatile private var cachedToolsCapabilities = ToolsCapabilities(
        canRecover = true, canFloat = true, privateMode = false,
        aiAvailable = false, onlineGifAllowed = false,
    )

    /** Refresh [cachedToolsCapabilities] — called at the same two cadences
     *  [ToolsCapabilities]'s own doc names for [NativeToolsPanel.setTheme]/
     *  [NativeToolsPanel.setNav] ([activateNativeKeyboard], on every native-
     *  keyboard (re)build), PLUS every field focus ([onStartInputView], right
     *  after [currentPrivateMode] is recomputed there) — [privateMode]/
     *  [ToolsCapabilities.canRecover] must react to a field switch even when
     *  the native keyboard view itself is merely reused, not rebuilt. */
    private fun refreshToolsCapabilities() {
        cachedToolsCapabilities = ToolsCapabilities(
            canRecover = !currentPrivateMode,
            canFloat = floatBlockReason().isEmpty(),
            privateMode = currentPrivateMode,
            aiAvailable = doAiSupported(),
            onlineGifAllowed = RemoteGif.enabled(prefs()),
        )
        cachedAiModels = runCatching { buildAiModelsJson() }.getOrDefault("")
        refreshTranslatePackReady()
    }

    /** Backing store for [toolsHost.translateTargetPackReady] — starts
     *  `true` (never blocks the FIRST translate on a stale "not ready" read
     *  before any refresh has run). */
    @Volatile private var cachedTranslatePackReady: Boolean = true

    /**
     * item6-x1 — kicks off [TranslateEngine.isTargetDownloaded] for the
     * CURRENT `translate_lang` and caches the result into
     * [cachedTranslatePackReady] when it resolves. Fire-and-forget by
     * necessity: ML Kit's `RemoteModelManager` query is itself async (a
     * `Task`, not a synchronous call), and [ToolsHost.translateTargetPackReady]
     * — read from a tab's `onDraw`/tap-handling path — can never block on
     * one. Called at the same cadence as [cachedAiModels] ([refreshToolsCapabilities]),
     * so the value is at worst one refresh cycle stale (a field
     * focus/keyboard rebuild away) — acceptable for a copy-only decision
     * ("Downloading… " vs "Translating…"), never for the actual translate
     * request itself (that path always calls [TranslateEngine.ensureModel]
     * fresh — see `doTranslateText`).
     */
    private fun refreshTranslatePackReady() {
        val target = prefs().getString("translate_lang", "es") ?: "es"
        runCatching {
            TranslateEngine.isTargetDownloaded(target) { ready -> cachedTranslatePackReady = ready }
        }
    }

    /** Backing store for [toolsHost.aiModels] — see that override's own
     *  comment for why it must never be recomputed from a tab's `onDraw`.
     *  Populated by [buildAiModelsJson] at the same cadence as
     *  [cachedToolsCapabilities] (see [refreshToolsCapabilities]). Empty
     *  string until the first refresh — [AiTabView] treats that as "render
     *  the literal fallback list", same as a parse failure. */
    @Volatile private var cachedAiModels: String = ""

    /**
     * item6-b — the JSON [ToolsHost.aiModels] hands the AI tab's no-model
     * carousel, built from every source this app already tracks real model
     * state in (nothing new is invented here):
     *  - `Gemini Nano` — always listed, `state` left `"locked"` (this
     *    method only ever runs while [ToolsCapabilities.aiAvailable] is
     *    false, so Nano is by definition unsupported/unset here too).
     *  - The five downloadable families [ModelCatalogue.loadTiles] can
     *    resolve on THIS device — matched by a case-insensitive substring
     *    of the catalogue entry's own name/id against each family's own
     *    name (`"gemma"`, `"phi"`, `"llama"`, `"qwen"`, `"mistral"`) since
     *    the catalogue's ids aren't a stable enum this file can switch on.
     *    A family whose matched entry is BOTH the active local model
     *    (`localmodel_catalogue_id`) AND actually on disk
     *    ([LocalGgufAi.isDownloaded]/[LocalModelAi.isDownloaded]) gets
     *    `state="downloaded_off"` when `localmodel_enabled` is off (the
     *    file is right there, just switched off) — a `state` is deliberately
     *    NOT set when it's already on, per this wave's own "a ready model
     *    is nearly unreachable here" finding (see item6-b's spec
     *    correction): the carousel only renders while AI is unavailable, so
     *    an enabled-and-working local model would never actually reach this
     *    code path.
     *  - Nooz's own live rows ([NoozModelCatalog.query], best-effort —
     *    absent/uninstalled fails closed to nothing, same as that object's
     *    own doc) override a matching family to `state="downloading"` +
     *    `pct` when Nooz itself reports `state=="downloading"` — the ONE
     *    state this file has no other way to learn (a download Nooz is
     *    running, not Clackpad).
     *  - The five remote-API chips share Clackpad's ONE generic BYO
     *    endpoint/key (there is no per-provider key today — seeing 5 brand
     *    chips is a display convenience for "connect your own"), so a
     *    single check against `byo_key`/`byo_enabled` is applied to all
     *    five identically: blank key -> `"needs_key"`; key present but
     *    `byo_enabled` off -> `"key_off"`; both true -> no override
     *    (`"locked"`'s default rendering) — a fully-working BYO key means
     *    remote AI is available, which (same reasoning as Nano above) means
     *    this carousel wouldn't be showing in the first place.
     * Never throws (the caller wraps this in [runCatching] regardless, as
     * defense in depth against a future edit here breaking the keyboard's
     * hot path) and never touches the network — every source above is
     * either a local pref, a bundled asset, a `File.length()` stat, or a
     * ContentProvider query against a sibling app's already-local catalogue
     * metadata.
     */
    private fun buildAiModelsJson(): String {
        val p = prefs()
        val out = org.json.JSONArray()
        out.put(org.json.JSONObject().put("mono", "Ge").put("name", "Gemini Nano").put("tag", "On-device"))

        data class Family(val mono: String, val name: String, val needle: String)
        val families = listOf(
            Family("Gm", "Gemma", "gemma"), Family("Ph", "Phi", "phi"),
            Family("Ll", "Llama", "llama"), Family("Qw", "Qwen", "qwen"),
            Family("Mi", "Mistral", "mistral"),
        )
        val catalogue = runCatching { ModelCatalogue.loadTiles(this) }.getOrDefault(emptyList())
        val activeCatalogueId = p.getString("localmodel_catalogue_id", "") ?: ""
        val localOnDisk = LocalGgufAi.isDownloaded(this) || LocalModelAi.isDownloaded(this)
        val localEnabled = p.getBoolean("localmodel_enabled", false)
        val nooz = (runCatching { NoozModelCatalog.query(this) }.getOrNull() as? NoozModelCatalog.Result.Available)?.models.orEmpty()

        val familyObjs = HashMap<String, org.json.JSONObject>()
        for (fam in families) {
            val entry = catalogue.firstOrNull { it.name.contains(fam.needle, ignoreCase = true) || it.id.contains(fam.needle, ignoreCase = true) }
            val o = org.json.JSONObject().put("mono", fam.mono).put("name", fam.name).put("tag", "Download")
            if (entry != null && entry.id == activeCatalogueId && localOnDisk && !localEnabled) {
                o.put("state", "downloaded_off")
            }
            val noozRow = nooz.firstOrNull { it.name.contains(fam.needle, ignoreCase = true) }
            if (noozRow != null && noozRow.state == "downloading") {
                o.put("state", "downloading").put("pct", noozRow.progressPct.coerceIn(0, 100))
            }
            familyObjs[fam.needle] = o
            out.put(o)
        }

        val byoKey = SecretPrefs.get(p, "byo_key").trim()
        val byoEnabled = p.getBoolean("byo_enabled", false)
        val remoteState = when { byoKey.isEmpty() -> "needs_key"; !byoEnabled -> "key_off"; else -> null }
        for ((mono, name) in listOf("Ai" to "OpenAI", "An" to "Anthropic", "GA" to "Google AI", "Gr" to "Groq", "OR" to "OpenRouter")) {
            val o = org.json.JSONObject().put("mono", mono).put("name", name).put("tag", "API key")
            if (remoteState != null) o.put("state", remoteState)
            out.put(o)
        }
        return out.toString()
    }

    /** Create (once) or reparent the tools panel into container [c], sized to
     *  cover the whole key area exactly like [NativeToolsPanel]'s own class
     *  doc describes (`MATCH_PARENT × MATCH_PARENT`, hidden — GONE — until
     *  [NativeToolsPanel.open]). [ToolsTabs.registerAll] runs once here,
     *  right before the panel it registers tabs into is even constructed. */
    private fun ensureToolsPanel(c: FrameLayout): NativeToolsPanel {
        toolsPanel?.let { panel ->
            if (panel.parent !== c) {
                (panel.parent as? ViewGroup)?.removeView(panel)
                c.addView(panel, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            return panel
        }
        ToolsTabs.registerAll()
        val panel = NativeToolsPanel(this, toolsHost)
        // Only a tab opened with the nav is "the last More-options tab" — see [lastMoreOptionsTab].
        panel.onTabChanged = { id -> if (!panel.isNavSuppressed) lastMoreOptionsTab = id }
        // Whatever closed the panel (re-tapping its own row icon, the
        // generic "tools" icon re-opening full-nav, a field change), Row
        // Mode never outlives the panel being closed — see
        // [exitToolsRowMode]'s own doc on why every step there is already
        // safe to run unconditionally.
        panel.onClosed = {
            toolsRowModeTabId = null
            exitToolsRowMode()
        }
        MacroRecorder.listener = { recording ->
            panel.macroRecording = recording
            macroBadge?.visibility = if (recording) View.VISIBLE else View.GONE
        }
        toolsPanel = panel
        c.addView(panel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return panel
    }

    /**
     * round-5/item5 — create (once) or reparent [NativeDefineSheet] into
     * container [c], sized exactly like [ensureToolsPanel]'s panel
     * (`MATCH_PARENT × MATCH_PARENT`, hidden until [NativeDefineSheet.open]).
     * Added AFTER the tools panel so that, on the rare occasion both are up,
     * the sheet is the one on top — it is the more recent, more specific
     * thing the user asked for.
     *
     * WHY IT COVERS THE WHOLE BOARD, RIBBON INCLUDED: the round-5 brief asks
     * for "the keypad replaced ... overlay with an X". Leaving the ribbon
     * visible underneath would mean two live surfaces (strip + sheet) both
     * showing the same word with two different Define/Similar switches, so
     * the sheet carries that switch in its own header instead and owns the
     * whole area — the same call [NativeToolsPanel] already makes.
     */
    private fun ensureDefineSheet(c: FrameLayout): NativeDefineSheet {
        defineSheet?.let { sheet ->
            if (sheet.parent !== c) {
                (sheet.parent as? ViewGroup)?.removeView(sheet)
                c.addView(sheet, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            return sheet
        }
        val sheet = NativeDefineSheet(this)
        sheet.onFeedback = { type -> doVibrate(type) }
        sheet.onSynonymTap = { replacement -> doDefineSheetReplace(replacement) }
        defineSheet = sheet
        c.addView(sheet, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return sheet
    }

    /** round-5/item5 — open the definition sheet on [word]. The dictionary
     *  language is the SAME `dictLang()` the tools-panel Dictionary tab
     *  reopens on, so the two surfaces never disagree about which corpus a
     *  word is being resolved against. In Private Mode the lookup still
     *  happens (it is an on-device asset read, no network, no logging) but is
     *  NOT recorded into the Wordbook — [NativeDefineSheet] never records at
     *  all, unlike [ToolsTabDefine], precisely so this stays true without a
     *  capability check inside the view. */
    private fun doOpenDefineSheet(word: String, similar: Boolean) {
        // Analytics & Trends: a Define / Similar lookup (also reached from the keyboard's dictionary search). The collector
        // applies the private-field gate and the 30 s same-term de-duplication.
        analyticsSafe { AnalyticsCollector.get(this).lookup(word, if (similar) "similar" else "define") }
        val c = rootContainer ?: return
        val sheet = ensureDefineSheet(c)
        syncDefineSheetGeometry()
        sheet.setTheme(SkinTheme(glowColor = toolsGlowColor()))
        sheet.open(word, if (similar) NativeDefineSheet.Mode.SIMILAR else NativeDefineSheet.Mode.DEFINE, toolsHost.dictLang())
    }

    /**
     * round-5/item5 — a synonym chip in the sheet was tapped. Reuses
     * [DefineMath.swapPlan], the SAME rule the Dictionary tab's own synonym
     * tap uses: replace only while the word the sheet is showing is still the
     * last thing before the caret (the user may have typed on since opening
     * it), otherwise fall back to a plain insert rather than eating whatever
     * happens to sit there now. P8.1: the deleted prefix is a backward loss,
     * the inserted word is authored keyboard text.
     */
    private fun doDefineSheetReplace(replacement: String) {
        val sheet = defineSheet ?: return
        val expect = sheet.currentWord()
        lastSelfEditMs = System.currentTimeMillis()
        val ic = currentInputConnection ?: return
        val before = runCatching { ic.getTextBeforeCursor(64, 0)?.toString() ?: "" }.getOrDefault("")
        val plan = DefineMath.swapPlan(before, expect, replacement)
        ic.beginBatchEdit()
        if (plan != null) {
            val (deleteBack, text) = plan
            ic.deleteSurroundingText(deleteBack, 0)
            noteBackwardLoss(deleteBack)
            ic.commitText(text, 1)
            noteAuthored(text)
        } else {
            ic.commitText(replacement, 1)
            noteAuthored(replacement)
        }
        ic.endBatchEdit()
        // The board's own word mirror is now stale — re-seed it from the real
        // field, exactly like every other host-driven rewrite does. The
        // replacement lands with NO trailing space, so it is still the word
        // in flight and goes in as the prefix (same shape as
        // NativeTypingEngine's own `setWordState(if (hadSpace) "" else w, …)`);
        // a multi-word synonym ("in high spirits") has no single-word prefix
        // to be, so that case re-seeds as "no word in flight". Lowercased
        // because [WordPrefixRules.append] keeps every prefix lowercase — the
        // display casing is re-derived by the strip, not carried here.
        val committed = plan?.second ?: replacement
        val newPrefix = if (committed.contains(' ')) "" else committed.lowercase()
        val after = realFieldBefore()
        nativeView?.setWordState(newPrefix, after)
        nativeLandscapeView?.setWordState(newPrefix, after)
        sheet.close()
    }

    /** round-5/item5 — same derivation as [syncToolsPanelGeometry]; kept a
     *  separate call so a surface that is not mounted yet never forces the
     *  other to be. */
    private fun syncDefineSheetGeometry() {
        val sheet = defineSheet ?: return
        val v = activeBoardView() ?: return
        val vw = v.width
        if (vw <= 0) return
        val kbw = toolsKbw()
        val scale = vw.toFloat() / kbw
        val kbh = if (scale > 0f) Math.round(v.height / scale) else 0
        sheet.setGeometry(kbw, kbh, scale)
    }

    /** round-5/item5 — hide the sheet if it is up. Called wherever the thing
     *  it is showing has gone stale: a new field, the tools panel taking the
     *  board over, or the keyboard going away. No-op when it was never
     *  opened. */
    private fun closeDefineSheet() { defineSheet?.close() }

    // ─────────────────────────────────────────────────────────────────────
    // round-5/item1 — THE IN-KEYBOARD QUERY MODE, host half
    //
    // [NativeKeyboardView] owns the query buffer and both bands; everything
    // below is what it CANNOT do for itself: run the search (off the main
    // thread), and turn a tapped hit into a real effect (an emoji committed
    // into the field, or [NativeDefineSheet] opened on a headword).
    // ─────────────────────────────────────────────────────────────────────

    /** Bumped on every query and every close, so a background search that
     *  lands late can tell it is answering a question nobody is asking any
     *  more — the same guard [nativeSuggestGen] gives the suggestion
     *  pipeline. */
    private var searchGen = 0

    /** How many hits either mode shows. The row scrolls, so this is about
     *  how much work is worth doing per keystroke, not about how much fits. */
    private val searchMaxResults = 24

    /** round-7/item4 — the one and only label [KeyboardSearchKind.TEXT]'s
     *  results row ever shows. */
    private val textDoneLabel = "Done ✓"

    /** round-7/item4 — the tab-supplied callback for whichever of
     *  [KeyboardSearchKind.CLIP]/[KeyboardSearchKind.STICKERS]/
     *  [KeyboardSearchKind.GIF]/[KeyboardSearchKind.TEXT] is currently
     *  searching; null for [KeyboardSearchKind.EMOJI]/[KeyboardSearchKind.DICT]
     *  (host-owned, see [doSearchQuery]) and whenever nothing is searching.
     *  Cleared by [closeKeyboardSearch] alongside the board's own state, so
     *  it can never outlive the search it belongs to. */
    private var activeSearchCallback: ToolsHost.KeyboardSearchCallback? = null

    /** "it's the share sheet but made intelligent and searchable." The full,
     *  unfiltered app list for the CURRENT [KeyboardSearchKind.
     *  SMART_ACTION_APPS] search (see [openSmartActionApps]) —
     *  [doSearchQuery] re-[SmartActionApps.filter]s this list on every
     *  keystroke rather than re-querying [PackageManager] each time.
     *  Cleared the moment that search closes (see [onSearchClosed]), same
     *  lifetime rule [activeSearchCallback] documents just above. */
    private var smartActionAppsAll: List<SmartActionApps.Entry> = emptyList()

    /**
     * The phone smart chip's "Yes" pill ("Act on <number>?", see
     * [NativeKeyboardListener.onSmartChipActOn]): "the share sheet but made
     * intelligent and searchable". Clears both boards' smart chips and puts
     * the active board into [KeyboardSearchKind.SMART_ACTION_APPS] query
     * mode, listing every app [SmartActionApps.availableFor] says can
     * actually act on [phoneText] on THIS device.
     */
    private fun openSmartActionApps(phoneText: String) {
        // Acted on counts as handled: without this the very next keystroke
        // after the list closes re-detects the same number and re-offers it.
        smartChipDismissedText = phoneText
        nativeView?.setSmartChip(null)
        nativeLandscapeView?.setSmartChip(null)
        smartActionAppsAll = SmartActionApps.availableFor(phoneText, packageManager)
        doOpenKeyboardSearch(
            KeyboardSearchKind.SMART_ACTION_APPS,
            tabId = "",
            placeholder = SearchModeMath.placeholder(KeyboardSearchKind.SMART_ACTION_APPS),
            initialQuery = "",
            callback = null,
        )
        doSetKeyboardSearchResults(smartActionAppsAll.map { it.label }, emptyList())
    }

    /**
     * [ToolsHost.openKeyboardSearch]'s body. Closes whatever panel/sheet is
     * covering the board and puts the LIVE board — portrait or landscape,
     * whichever [activeBoardView] says is docked — into query mode.
     *
     * Both boards can host a search today: [NativeLandscapeKeyboardView]'s
     * own `openSearch`/`closeSearch`/`setSearchResults` mirror
     * [NativeKeyboardView]'s (see that view's own doc for the shared design)
     * — the query readout takes over its suggestion strip and the results
     * row takes over the band its trackpad/mode/ctrl/alt/clickbox tokens
     * occupy. The two views share no common supertype for these methods
     * (see [nativeLandscapeView]'s own doc), so this and every other search
     * method below branches on [isLandscape] explicitly rather than going
     * through [activeBoardView].
     */
    private fun doOpenKeyboardSearch(
        kind: KeyboardSearchKind,
        tabId: String,
        placeholder: String,
        initialQuery: String,
        callback: ToolsHost.KeyboardSearchCallback?,
    ): Boolean {
        activeBoardView() ?: return false
        closeDefineSheet()
        toolsRowModeTabIdBeforeSearch = toolsRowModeTabId
        toolsTabBeforeSearch = toolsPanel?.takeIf { it.isOpen }?.currentTab
        toolsPanel?.close()
        // round-7/item4 — CLIP/STICKERS/GIF/TEXT keep their search in the
        // tab; EMOJI/DICT leave this null (doSearchQuery/doSearchResultTap
        // run their own logic for those two and never consult it).
        // SMART_ACTION_APPS is the same host-owned shape as EMOJI/DICT — see
        // [openSmartActionApps], which never passes a callback here.
        activeSearchCallback = if (kind == KeyboardSearchKind.EMOJI || kind == KeyboardSearchKind.DICT ||
            kind == KeyboardSearchKind.SMART_ACTION_APPS || kind == KeyboardSearchKind.JOT) null else callback
        if (isLandscape()) nativeLandscapeView?.openSearch(kind, placeholder, initialQuery)
        else nativeView?.openSearch(kind, placeholder, initialQuery)
        // round-7/item4 — TEXT's results row is always the SAME single
        // "Done" chip, regardless of which tab opened it (the Macro tab's
        // naming field, the sticker editor's caption) — pushed once here,
        // centrally, rather than asking every TEXT-owning tab to remember
        // to push it themselves.
        if (kind == KeyboardSearchKind.TEXT) {
            if (isLandscape()) nativeLandscapeView?.setSearchResults(listOf(textDoneLabel))
            else nativeView?.setSearchResults(listOf(textDoneLabel))
        }
        return true
    }

    /** Leave query mode if it is engaged. Called wherever what it is
     *  searching for has gone stale — the same call sites [closeDefineSheet]
     *  serves, for the same reason. Pushed to BOTH boards unconditionally
     *  (harmless — each board's own `closeSearch` no-ops once it isn't
     *  searching), the same "push shared state to both, only one is docked"
     *  convention every other dual-board host method already uses (see
     *  e.g. [ToolsHost.setWordState]'s own body). */
    private fun closeKeyboardSearch() {
        rescueJotBuffer()
        searchGen++
        activeSearchCallback = null
        nativeView?.closeSearch()
        nativeLandscapeView?.closeSearch()
    }

    /** round-7/item4 — [ToolsHost.setKeyboardSearchResults]'s body: hand the
     *  tab's own match list straight to the board. The board itself is the
     *  ONLY staleness guard needed (`setSearchResults` no-ops once query mode
     *  has ended — see that method) — a late GIF-online response landing
     *  after the user moved to a DIFFERENT tab's search is still describing
     *  something the board is no longer showing, so painting it would be
     *  wrong regardless of which search it was; nothing here can tell "my
     *  search closed" from "a different search is now open" more cheaply
     *  than the board already does by simply refusing anything once
     *  `searchKind` no longer matches what asked. Pushed to both boards for
     *  the same reason [closeKeyboardSearch] does. */
    private fun doSetKeyboardSearchResults(labels: List<String>, thumbs: List<android.graphics.drawable.Drawable?>) {
        nativeView?.setSearchResults(labels, thumbs)
        nativeLandscapeView?.setSearchResults(labels, thumbs)
    }

    /** The board actually running the search right now, for the reads
     *  ([doSearchQuery]/[doSearchResultTap]/[doSearchSubmit]) that need the
     *  ONE live query/results list rather than a push every board accepts
     *  harmlessly. */
    private fun activeSearchQuery(): String =
        if (isLandscape()) nativeLandscapeView?.searchQuery().orEmpty() else nativeView?.searchQuery().orEmpty()

    private fun activeSearchResults(): List<String> =
        if (isLandscape()) nativeLandscapeView?.searchResults().orEmpty() else nativeView?.searchResults().orEmpty()

    // ─────────────────────────────────────────────────────────────────────
    // Jotpad capture ("save as note") — docs/JOTPAD.md
    //
    // Two ways in, both from ANY app, neither touching the host field unless asked:
    //  (a) [doJotSaveField]: the field's selection (else its whole text) becomes a note. The field is only
    //      emptied when the user's explicit "Also clear the field" option is on (default off).
    //  (b) [doStartQuickJot]: [KeyboardSearchKind.JOT] — the same query-mode plumbing emoji/dictionary search
    //      use, so every key goes to a buffer in the strip band instead of the field; the band's Save ✓ chip
    //      (or Enter) files it. ✕ / Back on a non-empty buffer ask "Discard / Keep typing" first.
    // Both are refused in password / incognito / never-learn fields ([jotBlocked], see [JotCapture]).
    // ─────────────────────────────────────────────────────────────────────

    private enum class JotState { NONE, TYPING, CONFIRM_DISCARD, SAVED }

    /** What [doJotUndo] reverses: the note to delete, and the text to hand back if the capture emptied the field. */
    private data class JotUndo(val noteId: String, val restoreText: String?)

    private var jotState = JotState.NONE
    private var jotLast: JotUndo? = null
    private val jotDismiss = Runnable { if (jotState == JotState.SAVED) endJot() }

    private val jotChipSave = "Save ✓"
    private val jotChipDiscard = "Discard ✕"
    private val jotChipKeep = "Keep typing"
    private val jotChipUndo = "Undo"
    private val jotChipDone = "Done"

    private fun jotStore(): NoteStore = NoteStore.forContext(this)
    private fun jotClearOption(): Boolean = prefs().getBoolean(JotCapture.PREF_CLEAR_FIELD, false)

    /** The one privacy gate for every capture path: the keyboard's own "private field" and "never learn" gates. */
    private fun jotBlocked(): Boolean = JotCapture.blocked(
        privateMode = currentPrivateMode,
        neverLearnField = currentNeverLearnField,
        sensitiveField = isSensitiveField(currentInputEditorInfo),
    )

    private fun jotToast(msg: String) {
        runCatching { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
    }

    /** Extensions: the text an action may get from the tap that just happened. Same privacy gate as Jot; nothing is read in a private field. */
    private fun doExtensionGesture(readText: Boolean): ExtGestureContext {
        if (jotBlocked()) return ExtGestureContext.BLOCKED
        if (!readText) return ExtGestureContext.NONE
        val ic = currentInputConnection ?: return ExtGestureContext.NONE
        val selected = ic.getSelectedText(0)
        val before = if (selected.isNullOrEmpty()) ic.getTextBeforeCursor(JotCapture.FIELD_READ_MAX, 0) else null
        val after = if (selected.isNullOrEmpty()) ic.getTextAfterCursor(JotCapture.FIELD_READ_MAX, 0) else null
        return ExtGestureContext(false, JotCapture.pickText(selected, before, after), selected?.let { JotCapture.normalize(it.toString()) },
            selected?.takeWhile { it.isWhitespace() }?.toString().orEmpty(), selected?.takeLastWhile { it.isWhitespace() }?.toString().orEmpty())
    }

    private fun doOpenNotes() {
        runCatching {
            startActivity(Intent(this, NotesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { android.util.Log.w("Clackpad", "could not open Notes", it) }
    }

    /** (a) Save the focused field's selection (else its whole text) as a note. */
    private fun doJotSaveField(clearField: Boolean, showBand: Boolean): JotOutcome {
        if (jotBlocked()) {
            jotToast("Notes are off in password and private fields")
            return JotOutcome.Blocked
        }
        val ic = currentInputConnection ?: return JotOutcome.Unavailable
        val selected = ic.getSelectedText(0)
        val before = if (selected.isNullOrEmpty()) ic.getTextBeforeCursor(JotCapture.FIELD_READ_MAX, 0) else null
        val after = if (selected.isNullOrEmpty()) ic.getTextAfterCursor(JotCapture.FIELD_READ_MAX, 0) else null
        val text = JotCapture.pickText(selected, before, after)
        if (text.isEmpty()) {
            jotToast("Nothing to save")
            return JotOutcome.Empty
        }
        val note = jotStore().create(text) ?: run {
            jotToast("Could not save that note")
            return JotOutcome.Failed
        }
        var cleared = false
        if (clearField) {
            lastSelfEditMs = System.currentTimeMillis()
            if (!selected.isNullOrEmpty()) ic.commitText("", 1)
            else ic.deleteSurroundingText(before?.length ?: 0, after?.length ?: 0)
            clearAuthored()
            cleared = true
        }
        jotLast = JotUndo(note.id, if (cleared) text else null)
        if (showBand) showJotSavedBand(note, cleared)
        return JotOutcome.Saved(note.id, JotCapture.confirmTitle(note), cleared)
    }

    /** (b) Close the panel and capture into the strip band. False in a private field or with no board mounted. */
    private fun doStartQuickJot(): Boolean {
        if (jotBlocked()) {
            jotToast("Notes are off in password and private fields")
            return false
        }
        // A jot already open is kept as it is; opening re-targets the board and would clear its buffer.
        jotState = JotState.TYPING
        val opened = doOpenKeyboardSearch(KeyboardSearchKind.JOT, tabId = ToolsTabJot.ID,
            placeholder = SearchModeMath.placeholder(KeyboardSearchKind.JOT), initialQuery = "", callback = null)
        if (!opened) jotState = JotState.NONE
        return opened
    }

    /** The "Saved ✓ · Undo / Done" band: the strip says what happened, the results row holds the two chips. */
    private fun showJotSavedBand(note: Note, cleared: Boolean) {
        jotState = JotState.SAVED
        val msg = "Saved “${JotCapture.confirmTitle(note)}”" + if (cleared) " · field cleared" else ""
        doOpenKeyboardSearch(KeyboardSearchKind.JOT, tabId = ToolsTabJot.ID, placeholder = msg, initialQuery = "", callback = null)
        nativeView?.setSearchPlaceholderStrong(true)
        nativeLandscapeView?.setSearchPlaceholderStrong(true)
        handler.removeCallbacks(jotDismiss)
        handler.postDelayed(jotDismiss, JOT_SAVED_BAND_MS)
    }

    private val JOT_SAVED_BAND_MS = 6000L

    /** Leave jot mode for good (the buffer is already saved or deliberately discarded): back to the plain board. */
    private fun endJot() {
        handler.removeCallbacks(jotDismiss)
        jotState = JotState.NONE   // BEFORE closing, so [rescueJotBuffer] does not save what was just discarded
        closeKeyboardSearch()
        toolsRowModeTabIdBeforeSearch = null
        toolsTabBeforeSearch = null
    }

    /** Anything that closes query mode from outside (a field change, the panel opening, the keyboard hiding)
     *  must not eat a half-typed idea: file it as a note. A user's own discard sets the state to NONE first. */
    private fun rescueJotBuffer() {
        val state = jotState
        if (state == JotState.NONE) return
        jotState = JotState.NONE
        handler.removeCallbacks(jotDismiss)
        if (state == JotState.SAVED) return
        val text = JotCapture.normalize(activeSearchQuery())
        if (text.isEmpty()) return
        val note = jotStore().create(text)
        if (note != null) { jotLast = JotUndo(note.id, null); jotToast("Jot saved to Notes") }
    }

    private fun onJotQuery(query: String) {
        when (jotState) {
            JotState.SAVED ->
                if (query.isEmpty()) doSetKeyboardSearchResults(listOf(jotChipUndo, jotChipDone), emptyList())
                else {
                    // A key pressed on the "saved" band is ordinary typing: leave the band, send it to the field.
                    endJot()
                    lastSelfEditMs = System.currentTimeMillis()
                    doCommitText(query, measureLatency = false)
                }
            JotState.CONFIRM_DISCARD -> { jotState = JotState.TYPING; doSetKeyboardSearchResults(listOf(jotChipSave), emptyList()) }
            JotState.TYPING -> doSetKeyboardSearchResults(listOf(jotChipSave), emptyList())
            JotState.NONE -> Unit
        }
    }

    private fun onJotChip(value: String) {
        when (value) {
            jotChipSave -> doJotSaveBuffer()
            jotChipDiscard -> endJot()
            jotChipKeep -> { jotState = JotState.TYPING; doSetKeyboardSearchResults(listOf(jotChipSave), emptyList()) }
            jotChipUndo -> { doJotUndo(); endJot() }
            jotChipDone -> endJot()
        }
    }

    private fun onJotSubmit() {
        when (jotState) {
            JotState.TYPING -> doJotSaveBuffer()
            JotState.CONFIRM_DISCARD -> onJotChip(jotChipKeep)
            JotState.SAVED -> endJot()
            JotState.NONE -> Unit
        }
    }

    private fun doJotSaveBuffer() {
        val text = JotCapture.normalize(activeSearchQuery())
        if (text.isEmpty()) { jotToast("Type something to save"); return }
        val note = jotStore().create(text)
        if (note == null) { jotToast("Could not save that note"); return }
        jotLast = JotUndo(note.id, null)
        showJotSavedBand(note, cleared = false)
    }

    /** The ✕ with a typed idea in the buffer: first ask (Discard / Keep typing); a second ✕ discards. */
    private fun onJotCloseRequested(kind: KeyboardSearchKind): Boolean {
        if (kind != KeyboardSearchKind.JOT) return true
        return when (jotState) {
            JotState.TYPING -> { enterJotConfirm(); false }
            JotState.CONFIRM_DISCARD -> { endJot(); true }
            else -> true
        }
    }

    private fun enterJotConfirm() {
        jotState = JotState.CONFIRM_DISCARD
        doSetKeyboardSearchResults(listOf(jotChipDiscard, jotChipKeep), emptyList())
    }

    /** Hardware / gesture Back (and the board's own exit once the buffer is empty). */
    private fun jotBackRequested() {
        val hasText = activeSearchQuery().isNotEmpty()
        when {
            jotState == JotState.TYPING && hasText -> enterJotConfirm()
            jotState == JotState.CONFIRM_DISCARD -> onJotChip(jotChipKeep)
            else -> endJot()
        }
    }

    /** Undo the last capture: delete the note; hand the text back if the capture emptied the field. */
    private fun doJotUndo(): Boolean {
        val last = jotLast ?: return false
        jotLast = null
        val gone = jotStore().delete(last.noteId) != null
        if (gone) last.restoreText?.let { doCommitPastedText(it) }
        return gone
    }


    /** Leave query mode AND restore the tools panel it displaced — the
     *  board's own exits (✕, empty-buffer backspace) and a hardware Back
     *  press ([onKeyDown]) both land here through [exitSearch] for every
     *  tab-owned search kind. Silent by the same rule
     *  [closeKeyboardSearch] documents: nothing left to tell the board,
     *  since either it already closed itself or is about to be told to. */
    private fun exitSearchToPanel() {
        closeKeyboardSearch()
        val wasRowMode = toolsRowModeTabIdBeforeSearch != null
        toolsRowModeTabIdBeforeSearch = null
        // Back to the tab the query was started from — a row-mode tab included, in row mode, on
        // purpose (see [lastMoreOptionsTab]: that one never holds those). Without one (the panel
        // wasn't open when the query began) it is what More options would open.
        val tab = toolsTabBeforeSearch ?: toolsPanel?.let { moreOptionsTab(it) } ?: ToolsTabClip.ID
        toolsTabBeforeSearch = null
        openToolsTab(tab, suppressNav = wasRowMode)
    }

    /** Leave query mode the way [kind] needs, for every exit (✕,
     *  empty-buffer backspace, hardware Back). The smart-action app list
     *  ([openSmartActionApps]) was opened from the suggestion strip, not a
     *  tab, so it just closes; every other kind restores the panel it
     *  displaced ([exitSearchToPanel]). */
    private fun exitSearch(kind: KeyboardSearchKind?) {
        if (kind == KeyboardSearchKind.JOT) { jotBackRequested(); return }
        if (kind == KeyboardSearchKind.SMART_ACTION_APPS) {
            closeKeyboardSearch()
            smartActionAppsAll = emptyList()
            toolsRowModeTabIdBeforeSearch = null
            toolsTabBeforeSearch = null
            return
        }
        exitSearchToPanel()
    }

    /**
     * Run the search for [query] and push the hits back to the board. Both
     * corpora are on-device asset reads with no network of any kind, but both
     * are file/parse work, so both run on [nativeSuggestExecutor] — the same
     * background thread ordinary completions already use — and post back.
     *
     * EMOJI: [EmojiCatalog.search] (keyboard.html's own `emojiSearch`), then
     * [EmojiCatalog.filterSupported] so a glyph this device's font cannot
     * shape is dropped rather than shown as a tofu box — the exact same
     * treatment the Emoji tab's own grid gives every list it shows.
     *
     * DICT: [NativeSuggest]'s frequency-ordered prefix scan gives the
     * candidates, then each is kept only if [Dict] actually has an entry for
     * it. That second pass is what makes these HEADWORDS rather than merely
     * words: every hit shown is one the sheet can really define. It is cheap
     * — every candidate shares the query's first letter, so it is one already
     * cached `defs/<letter>.txt` shard for the whole list.
     */
    private fun doSearchQuery(kind: KeyboardSearchKind, query: String) {
        if (kind == KeyboardSearchKind.JOT) { onJotQuery(query); return }
        // round-7/item4 — CLIP/STICKERS/GIF/TEXT run their OWN search (the
        // tab's own loaders/state, not an on-device corpus this host knows
        // how to read) — just relay to whichever tab is currently searching
        // and stop; unlike EMOJI/DICT below, an EMPTY query is a real query
        // here too ("browse everything" / "the field starts empty"), not a
        // reason to blank the row.
        if (kind == KeyboardSearchKind.CLIP || kind == KeyboardSearchKind.STICKERS ||
            kind == KeyboardSearchKind.GIF || kind == KeyboardSearchKind.TEXT
        ) {
            activeSearchCallback?.onQueryChanged(query)
            return
        }
        // SMART_ACTION_APPS: no corpus to scan, just live-filter the fixed
        // list [openSmartActionApps] already resolved against
        // PackageManager once — same "empty query is a real query" rule as
        // CLIP/STICKERS/GIF/TEXT above (an empty query shows the full
        // "share sheet", per [SmartActionApps.filter]'s own doc).
        if (kind == KeyboardSearchKind.SMART_ACTION_APPS) {
            doSetKeyboardSearchResults(SmartActionApps.filter(smartActionAppsAll, query).map { it.label }, emptyList())
            return
        }
        val gen = ++searchGen
        val q = query.trim()
        if (q.isEmpty()) { doSetKeyboardSearchResults(emptyList(), emptyList()); return }
        runCatching {
            nativeSuggestExecutor().execute {
                val hits = when (kind) {
                    KeyboardSearchKind.EMOJI -> runCatching {
                        EmojiCatalog.filterSupported(android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG), EmojiCatalog.search(q))
                    }.getOrDefault(emptyList())
                    KeyboardSearchKind.DICT -> runCatching { dictHeadwords(q) }.getOrDefault(emptyList())
                    else -> emptyList() // unreachable — handled above
                }.take(searchMaxResults)
                handler.post { if (gen == searchGen) doSetKeyboardSearchResults(hits, emptyList()) }
            }
        }
    }

    /** Prefix matches that are real dictionary headwords — see
     *  [doSearchQuery]'s own doc. Background thread only (asset I/O). */
    private fun dictHeadwords(q: String): List<String> {
        val lower = q.lowercase()
        val out = ArrayList<String>(searchMaxResults)
        // The query itself first when it defines: a user who typed the whole
        // word wants THAT word at the front, not its longer completions.
        if (Dict.lookup(this, lower) != null) out.add(lower)
        for (w in NativeSuggest.suggest(this, lower, searchMaxResults * 2)) {
            if (out.size >= searchMaxResults) break
            val cand = w.lowercase()
            if (cand in out) continue
            if (Dict.lookup(this, cand) != null) out.add(cand)
        }
        return out
    }

    /**
     * A hit in the results row was tapped. Emoji INSERT and leave the search
     * open (picking several in a row is the normal case, and re-typing the
     * query for each would be absurd); a headword opens [NativeDefineSheet]
     * over the keys, which is where a definition belongs — the sheet's own ✕
     * puts the still-open search back on screen underneath it.
     *
     * round-7/item4 — CLIP/STICKERS/GIF/TEXT hand the tap straight to the
     * tab that opened the search (its own loaders/paste-or-send path is the
     * ONLY place that action lives — see [ToolsHost.KeyboardSearchCallback]'s
     * own doc) and then EXIT: unlike EMOJI, these four are one-shot picks
     * that already closed the panel entirely when tapped from the tab's own
     * grid, and this puts the board back exactly where that left it. [value]
     * is resolved back to an index by simple identity against the board's
     * own last-pushed list — the same list [ToolsHost.setKeyboardSearchResults]
     * built, so the index a tap reports is the one a duplicate-free tab
     * (every real one: unique clip ids/sticker names/GIF names, and TEXT
     * only ever pushes its one "Done" chip) always tapped.
     */
    private fun doSearchResultTap(kind: KeyboardSearchKind, value: String) {
        when (kind) {
            KeyboardSearchKind.JOT -> onJotChip(value)
            KeyboardSearchKind.EMOJI -> {
                lastSelfEditMs = System.currentTimeMillis()
                // measureLatency=false for the same reason [toolsHost]'s own
                // commitText passes it: there is no matching onTouchDown in
                // InputLatencyProbe's "native" buffer for a results-row tap.
                doCommitText(value, measureLatency = false)
                // Same recents tray, same Private-Mode gate, as the Emoji
                // tab's own grid — a search hit and a browsed one are the
                // same choice as far as "what did I use recently" goes.
                runCatching { EmojiCatalog.recordRecent(this, value, currentPrivateMode) }
            }
            KeyboardSearchKind.DICT -> doOpenDefineSheet(value, similar = false)
            KeyboardSearchKind.CLIP, KeyboardSearchKind.STICKERS, KeyboardSearchKind.GIF -> {
                val index = activeSearchResults().indexOf(value)
                activeSearchCallback?.onResultTap(index)
                exitSearchToPanel()
            }
            KeyboardSearchKind.SMART_ACTION_APPS -> {
                // Resolved by LABEL against the fixed, unfiltered list (not
                // the filtered row the board actually shows) — labels are
                // unique (Call/WhatsApp/Messages/Telegram/Signal), so this
                // is exact regardless of how far the user has typed. Same
                // guarded runCatching shape as [onSmartChipOpen]/
                // [onAppSuggestOpen] just above: a device missing the
                // target app fails quietly instead of crashing the IME.
                smartActionAppsAll.firstOrNull { it.label == value }?.let { entry ->
                    runCatching {
                        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(entry.uri))
                        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(intent)
                    }
                }
                closeKeyboardSearch()
                smartActionAppsAll = emptyList()
            }
            KeyboardSearchKind.TEXT -> {
                // TEXT's results row is a single "Done" chip — the tap IS
                // "done", with the live buffer (not the chip's own "Done ✓"
                // label) as the text handed back.
                activeSearchCallback?.onDone(activeSearchQuery())
                exitSearchToPanel()
            }
        }
    }

    /** Enter. Emoji inserts the top hit (the row is already ordered by how
     *  well it matched); the dictionary defines the top headword, falling
     *  back to the raw query so a word the prefix scan missed is still
     *  looked up rather than silently ignored. round-7/item4's four kinds:
     *  CLIP/STICKERS/GIF pick the top hit exactly like EMOJI (Enter as a
     *  shortcut for "the best match"); TEXT is always Done. SMART_ACTION_APPS
     *  is the same "top hit" shortcut — Enter opens whichever app is
     *  currently first in the (possibly filtered) row. */
    private fun doSearchSubmit(kind: KeyboardSearchKind, query: String) {
        val top = activeSearchResults().firstOrNull()
        when (kind) {
            KeyboardSearchKind.EMOJI, KeyboardSearchKind.CLIP, KeyboardSearchKind.STICKERS, KeyboardSearchKind.GIF,
            KeyboardSearchKind.SMART_ACTION_APPS ->
                top?.let { doSearchResultTap(kind, it) }
            KeyboardSearchKind.DICT -> {
                val word = top ?: query.trim()
                if (word.isNotEmpty()) doOpenDefineSheet(word, similar = false)
            }
            KeyboardSearchKind.TEXT -> {
                activeSearchCallback?.onDone(query)
                exitSearchToPanel()
            }
            // Enter files the jot (or, on the confirm / saved bands, takes the safe choice).
            KeyboardSearchKind.JOT -> onJotSubmit()
        }
    }

    /** Create (once) or reparent the "Recording macro… tap to stop" badge —
     *  mirrors `.cpmacrorec-badge` (assets/keyboard.html ~2786-2792, built at
     *  ~7385-7391): a full-width band pinned to the very top of the key area,
     *  dark red with a pulsing dot and light-pink text, tapping it jumps
     *  straight to the Macros tab. Hidden ([View.GONE]) until
     *  [MacroRecorder.listener] says recording started — see [ensureToolsPanel]. */
    private fun ensureMacroBadge(c: FrameLayout): TextView {
        macroBadge?.let { badge ->
            if (badge.parent !== c) {
                (badge.parent as? ViewGroup)?.removeView(badge)
                c.addView(badge, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.round(dp(64f)), Gravity.TOP))
            }
            return badge
        }
        val badge = TextView(this).apply {
            text = "●  Recording macro… tap to stop"
            setTextColor(Color.parseColor("#FFDCDC"))
            setBackgroundColor(Color.parseColor("#2A1418"))
            gravity = Gravity.CENTER
            textSize = 14f
            visibility = View.GONE
            setOnClickListener { openToolsTabFromDeepLink(ToolsTabMacro.ID) }
        }
        c.addView(badge, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.round(dp(64f)), Gravity.TOP))
        macroBadge = badge
        return badge
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    /**
     * Route a function-row/nav token that names a tools-panel tab (see
     * [ToolsTabs.tabForToken]'s own doc for the exact vocabulary) to
     * [NativeToolsPanel.open]. `"tools"` ("More options") reopens whichever tab was last open
     * WITH the nav (default [ToolsTabClip.ID], mirroring `keyboard.html`'s own `panelTab`
     * default) — but only if the nav the user can see still lists it, otherwise the nav's
     * first tab ([moreOptionsTab]) — every other recognised token opens that specific tab. A
     * token this mapping doesn't recognise as a tools-panel tab at all keeps
     * the pre-Wave-E "coming soon" toast, unchanged.
     *
     * item4-c — `"landport_mode_prev"`/`"landport_mode_next"` are the two
     * orphan tokens [NativeLandscapeKeyboardView]'s "‹ mode ›" switcher emits
     * (see that view's own class doc, "KNOWN GAPS") for a multi-mode
     * suggestion strip (text/emoji/stickers/GIF) this native landscape view
     * never implemented.
     *
     * landport-mode-arrows-both-emoji — routing BOTH arrows to Emoji made a
     * tap on either arrow open the same tab: a user tapping ‹ to go BACK to
     * the text/suggestion mode got the emoji picker instead, with no arrow
     * that ever returns them (the panel's own Back button is the only way
     * out), which reads as a BROKEN switcher rather than an unimplemented
     * one — worse than the old "coming soon" toast, which at least was
     * honest about the gap. Only `next` (forward) opens Emoji now; `prev`
     * (back) stays an honest "not built yet" rather than a false forward.
     */
    private fun handleNativeToolsToken(token: String) {
        val panel = toolsPanel
        if (panel == null) { nativeComingSoon(); return }
        // typing-2/item C — the Vernacular tab and the Settings "Your
        // Vernacular" screen read the SAME `learned_words` blob this
        // session's own typing debounces writes to (SAVE_DEBOUNCE_MS); flush
        // now so opening either never shows a stale count. Fire-and-forget
        // (a bounded background write, not worth blocking a panel open on) —
        // no-op if nothing was ever learned this session.
        runCatching { nativeSuggestExecutor().execute { typingEngine?.flushAndSave() } }
        // round-5/item5 — a tools tab and the definition sheet both own the
        // whole board; the newer request wins, so this one closes that.
        closeDefineSheet()
        // round-5/item1 — same rule for a running query: the panel is about
        // to cover the very bands the query and its results live in.
        closeKeyboardSearch()
        if (token == "tools") { openToolsTab(moreOptionsTab(panel), suppressNav = false); return }
        if (token == "landport_mode_prev") { nativeComingSoon(); return }
        if (token == "landport_mode_next") { openToolsTabFromDeepLink(ToolsTabEmoji.ID); return }
        val tab = ToolsTabs.tabForToken(token)
        if (tab == null) { nativeComingSoon(); return }
        // Reported: re-tapping the SAME Trackpad Row icon that's already
        // open (in row mode — see [enterToolsRowMode]'s own doc) closes the
        // panel — there is no Back pill in that mode to do it with
        // otherwise, so the row icon is both the open AND the close.
        if (toolsRowModeTabId == tab && panel.isOpen) panel.close() else openToolsTab(tab, suppressNav = true)
    }

    /**
     * Wave F — [NativeFunctionRow]'s long-press on a function-row token,
     * forwarded here as [NativeKeyboardListener.onTokenLongPress]. Mirrors
     * `keyboard.html`'s `addLongPress(clipBtn, showFloatTab)`: holding the
     * 'tools' token opens the Float tab directly instead of the panel's
     * usual "reopen whichever tab was last open" tap behaviour
     * ([handleNativeToolsToken]). Every other token has no held behaviour of
     * its own yet, so it's ignored here — a plain tap already opens its tab.
     */
    private fun handleNativeToolsTokenLongPress(token: String) {
        // Jotpad: holding the "jot" icon saves the field right away (confirmation + Undo on the strip band).
        if (token == "jot") { closeKeyboardSearch(); doJotSaveField(jotClearOption(), showBand = true); return }
        if (token != "tools") return
        if (toolsPanel == null) return
        openToolsTabFromDeepLink(ToolsTabFloat.ID)
    }

    /**
     * Show the native Kotlin keyboard in place of the WebView. Mirrors
     * [activateFallbackKeyboard]'s teardown exactly — including the P8 float
     * reset, which is the difference between "a new keyboard appeared" and
     * "a visible but untappable window" — then attaches the view and lets the
     * container wrap it.
     */
    private fun activateNativeKeyboard() {
        usingNative = true
        usingFallback = false
        hideOverlay()
        mainView?.let { v -> runCatching { v.destroy() } }
        mainView = null
        lastPushedCfg = null
        val c = rootContainer ?: return
        // P8 — see activateFallbackKeyboard: reset BEFORE removeAllViews() so
        // onComputeInsets can never publish a region for a dead float frame.
        floatActive = false
        floatFrame = null
        floatChrome = null
        builtFloat = false
        floatWindowPx = 0
        c.removeAllViews()
        val landscape = isLandscape()
        // round-10/item13-14 — a number/phone field gets the dedicated
        // [NativeNumericKeypad] instead of the QWERTY board with just its
        // adaptive row swapped (see that class's own doc for the "still on
        // the ?123 symbols keyboard" screen recording this fixes).
        // LANDSCAPE IS OUT OF SCOPE for this item: [NativeLandscapeKeyboardView]
        // is off-limits to this wave (see [nativeLandscapeView]'s own doc), so
        // a numeric field rotated to landscape keeps its existing R9-2
        // adaptive-row-only handling, unchanged, below.
        val wantsNumeric = wantsNumericKeypad(currentAdaptiveMode, landscape)
        usingNumericKeypad = wantsNumeric
        if (!wantsNumeric) usingPaymentKeypad = false
        // WAVE E — landscape gets its own board view (see [nativeLandscapeView]'s
        // own doc for why this is a second field rather than a widened
        // [nativeView] type); everything below the branch (tools panel, macro
        // badge, geometry/nav/theme pushes) is shared by all three.
        val view: View = if (landscape) {
            (nativeLandscapeView ?: NativeLandscapeKeyboardView(this).also {
                it.listener = nativeListener
                nativeLandscapeView = it
            }).also {
                (it.parent as? ViewGroup)?.removeView(it)
                it.applyPrefs(prefs(), resolveGlowOverride())
                it.enterLabel = fieldActionName(currentInputEditorInfo)
                val before = realFieldBefore()
                it.onFieldStart(before, fieldCapsRequest(currentInputEditorInfo))
                seedWordAroundCaret(it, before)
                c.addView(it, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        } else if (wantsNumeric && currentPaymentKeypad && obtainNumpad() != null) {
            usingPaymentKeypad = true
            nativeNumpadView!!.also {
                (it.parent as? ViewGroup)?.removeView(it)
                it.applyOptions(NumpadOptions.load(prefs()), resolveGlowOverride())
                c.addView(it, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        } else if (wantsNumeric) {
            usingPaymentKeypad = false
            (nativeNumericView ?: NativeNumericKeypad(this).also {
                it.listener = numericKeypadListener
                nativeNumericView = it
            }).also {
                (it.parent as? ViewGroup)?.removeView(it)
                it.applyPrefs(prefs(), resolveGlowOverride())
                it.enterLabel = fieldActionName(currentInputEditorInfo)
                c.addView(it, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        } else {
            (nativeView ?: NativeKeyboardView(this).also {
                it.listener = nativeListener
                // Owner-requested latency numbers (see InputLatencyProbe). Both
                // listeners are attached once here, at creation, rather than on
                // every activateNativeKeyboard() call — they survive the
                // removeAllViews()/addView() cycling below via
                // addOnAttachStateChangeListener, which fires on every re-attach.
                it.setOnTouchListener { _, event ->
                    if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                        InputLatencyProbe.onTouchDown("native", event.eventTime)
                    }
                    false   // non-consuming: the view still handles the touch normally
                }
                it.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    private var drawListener: android.view.ViewTreeObserver.OnDrawListener? = null
                    override fun onViewAttachedToWindow(v: View) {
                        val l = android.view.ViewTreeObserver.OnDrawListener {
                            InputLatencyProbe.onFrameDrawn("native")
                        }
                        drawListener = l
                        v.viewTreeObserver.addOnDrawListener(l)
                    }
                    override fun onViewDetachedFromWindow(v: View) {
                        drawListener?.let { l -> runCatching { v.viewTreeObserver.removeOnDrawListener(l) } }
                        drawListener = null
                    }
                })
                nativeView = it
            }).also {
                (it.parent as? ViewGroup)?.removeView(it)
                it.applyPrefs(prefs(), resolveGlowOverride())
                it.setInputMode(currentAdaptiveMode)
                it.enterLabel = fieldActionName(currentInputEditorInfo)
                val before = realFieldBefore()
                it.onFieldStart(before, fieldCapsRequest(currentInputEditorInfo))
                seedWordAroundCaret(it, before)
                c.addView(it, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        // item7-c(3): a freshly-created (or reused-but-just-rebuilt) board
        // view has no way to know the screen-reader state pushScreenReader()
        // last computed — push it explicitly rather than waiting for the
        // next accessibility state change to happen to fire.
        currentScreenReader = computeScreenReaderActive()
        nativeView?.setScreenReader(currentScreenReader)
        nativeLandscapeView?.setScreenReader(currentScreenReader)
        // Inline autofill chips render INSIDE the ribbon, not as the platform's
        // own floating dropdown (see the Inline autofill section below) — the
        // strip has to be a sibling ON TOP of the native view, added after it,
        // sized/positioned to the ribbon band each time that band's height
        // might have changed (colorway/sugg_size prefs, screen rotation, …).
        // Portrait only: [NativeLandscapeKeyboardView] has no `ribbonHeightPx()`
        // (that file is off-limits to this wave) and no inline-autofill surface
        // of its own — [onCreateInlineSuggestionsRequest] already only fires
        // while [nativeView] is non-null, so this is a matching, not a new, gap.
        // round-10/item13-14 — likewise excluded for the numeric keypad: `view`
        // is a [NativeNumericKeypad] there, not a [NativeKeyboardView], so the
        // cast below would crash; [onCreateInlineSuggestionsRequest]'s own
        // `nativeView ?: return null` already makes "no autofill strip while a
        // numeric field is focused" the existing, safe behaviour either way.
        if (!landscape && !wantsNumeric) {
            val nv = view as NativeKeyboardView
            val strip = inlineSuggestionStrip ?: InlineSuggestionStrip(this).also { inlineSuggestionStrip = it }
            (strip.parent as? ViewGroup)?.removeView(strip)
            c.addView(strip, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, nv.ribbonHeightPx(), Gravity.TOP))
            strip.clear()   // a fresh view/field has nothing to show yet
        }
        // WAVE E — the tools panel overlays whichever board view is docked
        // above, plus the macro-recording badge pinned above both. Both are
        // created once and reparented on later rebuilds, same pattern as
        // [inlineSuggestionStrip] just above.
        ensureToolsPanel(c)
        // round-5/item5 — the sheet instance survives a board rebuild, so an
        // open one would reappear over a freshly-built keyboard still showing
        // a word from before the rebuild. Close it as part of the rebuild.
        ensureDefineSheet(c).close()
        // round-5/item1 — same reasoning for a running query: the board this
        // rebuild just replaced is the one that owned it.
        closeKeyboardSearch()
        ensureMacroBadge(c)
        pushToolsNav()
        pushToolsTheme()
        refreshToolsCapabilities()
        builtLandscape = landscape
        // Pay the ~119k-word dictionary read now, off the main thread, so the
        // very first typed letter doesn't wait on an asset load. round 19 —
        // the n-gram model (a 2.6 MB read plus its index build, which needs the
        // dictionary) loads in the same background call, so the first strip
        // does not wait for it either.
        runCatching {
            nativeSuggestExecutor().execute {
                NativeSuggest.ensureLoaded(this)
                NativeSuggest.ngramModel(this)
            }
        }
        applyWindowGeometry()
        handler.post { applyWindowGeometry(); syncToolsPanelGeometry() }
    }

    // ──────────────────────────────────────────────
    // Inline autofill suggestions (native keyboard only, API 30+)
    // ──────────────────────────────────────────────
    // WHY: without an IME accepting inline suggestions, Android renders
    // autofill's OWN floating dropdown on top of the keyboard window instead —
    // the reported "stuck rounded rectangle" showing a contact/password
    // suggestion that never goes away on its own, because nothing ever told
    // the platform this IME can render them itself. Accepting the request and
    // rendering the chips inside [inlineSuggestionStrip] (laid directly over
    // the native ribbon — see [activateNativeKeyboard]) replaces that floating
    // dropdown with chips that look like part of the keyboard.
    //
    // WebView/lifeboat path is UNTOUCHED: gated on [usingNative] (the
    // "native_keyboard" pref), so with that pref off this returns null exactly
    // like an IME that never overrode these methods at all — Android falls
    // straight back to its own dropdown, i.e. today's behaviour, unchanged.

    // RestrictedApi: androidx.autofill 1.1.0 marks the generic BaseBuilder.setBackground/setPadding @RestrictTo(LIBRARY) in
    // its metadata, but they are the documented public way to style a ViewStyle/TextViewStyle chip (and the only way, as the
    // concrete builders inherit them). Revisit when androidx.autofill is bumped.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (!usingNative) return null
        val view = nativeView ?: return null
        return runCatching {
            val heightPx = view.ribbonHeightPx().coerceAtLeast(1)
            // Sizing math lives in InlineChipSizing (Android-free, unit-tested)
            // rather than inline here — this method itself can only run under
            // Robolectric (resources, prefs(), the real platform inline-
            // suggestion classes), so the arithmetic needed a pure home to be
            // testable at all.
            val minWidthPx = InlineChipSizing.minWidthPx(heightPx)
            val maxWidthPx = InlineChipSizing.maxWidthPx(heightPx, resources.displayMetrics.widthPixels)
            val cornerRadiusPx = InlineChipSizing.cornerRadiusPx(heightPx)
            val tokens = SkinTokens.case(prefs().getString("colorway", "black") ?: "black")
            val chipStyle = ViewStyle.Builder()
                .setBackground(chipBackgroundIcon(tokens.qgMat, cornerRadiusPx))
                .setPadding(heightPx / 4, 0, heightPx / 4, 0)
                .build()
            val titleStyle = TextViewStyle.Builder()
                .setTextColor(tokens.qgMatInk)
                .setTextSize(TypedValue.COMPLEX_UNIT_PX, view.ribbonTextPx())
                .build()
            val style = InlineSuggestionUi.newStyleBuilder()
                .setChipStyle(chipStyle)
                .setTitleStyle(titleStyle)
                .build()
            val stylesBundle = UiVersions.newStylesBuilder().addStyle(style).build()
            val spec = InlinePresentationSpec.Builder(
                Size(minWidthPx, heightPx), Size(maxWidthPx, heightPx)
            ).setStyle(stylesBundle).build()
            InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(3).build()
        }.onFailure {
            android.util.Log.e("Clackpad", "onCreateInlineSuggestionsRequest failed", it)
        }.getOrNull()
    }

    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (!usingNative) return false
        val strip = inlineSuggestionStrip ?: return false
        val suggestions = response.inlineSuggestions.take(3)
        if (suggestions.isEmpty()) { strip.clear(); return true }
        val heightPx = nativeView?.ribbonHeightPx()?.coerceAtLeast(1) ?: return false
        val size = Size(InlineChipSizing.minWidthPx(heightPx), heightPx)
        // Each chip inflates asynchronously and may land out of order; index
        // into a fixed-size array and re-push the whole (nulls-filtered) list
        // to the strip every time one more arrives, rather than juggling a
        // separate "how many are left" counter.
        val chips = arrayOfNulls<View>(suggestions.size)
        suggestions.forEachIndexed { i, suggestion ->
            runCatching {
                suggestion.inflate(this, size, mainExecutor) { inflated ->
                    chips[i] = inflated
                    strip.setChips(chips.filterNotNull())
                }
            }.onFailure { android.util.Log.e("Clackpad", "InlineSuggestion.inflate failed", it) }
        }
        return true
    }

    /** Drop whatever inline-autofill chips are currently showing. Called
     *  wherever their content goes stale: a fresh field ([onStartInputView]),
     *  leaving one ([onFinishInputView]), a native character actually
     *  committed ([nativeListener]'s onChar/onSuggestionPicked — the same spot
     *  [InputLatencyProbe.onCommit] fires from), and rebuilding the native
     *  view ([activateNativeKeyboard], which also re-clears via `strip.clear()`
     *  directly since the strip itself may be brand new there). No-op (and
     *  cheap) when nothing is showing or the native keyboard isn't active. */
    private fun clearInlineSuggestions() {
        inlineSuggestionStrip?.clear()
    }

    /** A small solid rounded-rect bitmap, wrapped as an [Icon], used as the
     *  inline-suggestion chip's background — [ViewStyle.Builder.setBackground]
     *  takes an Icon, not a colour or a Drawable resource, and there is no
     *  stock "rounded rect, any colour" drawable to hand it: the OS stretches
     *  this to fill whatever size the chip actually renders at, so exact
     *  corner roundness varies slightly with chip width — acceptable for a
     *  small UI chip, not worth a real 9-patch for. */
    private fun chipBackgroundIcon(color: Int, cornerRadiusPx: Float): Icon {
        val w = 240
        val h = 120
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val r = cornerRadiusPx.coerceIn(0f, h / 2f)
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, paint)
        return Icon.createWithBitmap(bmp)
    }

    // ──────────────────────────────────────────────
    // IME lifecycle
    // ──────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        runCatching { DefaultStickers.seedIfNeeded(this, prefs(), stickersDir()) }
            .onFailure { android.util.Log.e("Clackpad", "DefaultStickers.seedIfNeeded failed", it) }
        // The 16 bundled default GIFs. The ~9 MB copy runs on its own thread (a first-run
        // cost only; afterwards this is one pref read and no thread), and doGifList() waits
        // on the same lock, so the GIF tab never opens on a half-seeded or empty list.
        runCatching { DefaultGifs.seedInBackground(this, prefs(), gifsDir()) }
            .onFailure { android.util.Log.e("Clackpad", "DefaultGifs.seedInBackground failed", it) }
        // Best-effort: if the user has already granted Shizuku, bind the pointer
        // service now. Harmless no-op when Shizuku is absent.
        // Deliberately still DisplayMetrics (not availableWidthPx/laid-out width):
        // Shizuku injects raw absolute-coordinate touch/motion events at the OS
        // input layer across the whole physical display, not into our own view
        // hierarchy — it needs the true physical screen size, not our window's.
        val dm = resources.displayMetrics
        ShizukuMouseController.setScreen(dm.widthPixels, dm.heightPixels)
        ShizukuMouseController.connect(this)
        // P2.5b — attach the on-keyboard network-activity indicator's actual
        // push target (RemoteAi/SettingsActivity/AiEngine/InkRecognizer don't
        // hold a HorizKeebService reference, only a plain Context — see
        // NetworkIndicator.kt's kdoc). Detached in onDestroy.
        NetworkIndicator.attach { on -> jsCall("setNetworkActive", on.toString()) }
        // P4.1 — initial screen-reader read + live listeners so a TalkBack toggle
        // mid-session (no field refocus needed) still reaches JS. Unregistered in
        // onDestroy.
        currentScreenReader = computeScreenReaderActive()
        accessibilityManager.addAccessibilityStateChangeListener(accessibilityStateListener)
        accessibilityManager.addTouchExplorationStateChangeListener(touchExplorationStateListener)
        // P4.2 — initial reduced-motion read + a live ContentObserver so toggling
        // the OS "Remove animations" setting mid-session (no field refocus needed)
        // still reaches JS, mirroring the screen-reader listeners just above.
        // Unregistered in onDestroy.
        currentReducedMotion = computeReducedMotionActive()
        runCatching {
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, reducedMotionObserver)
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.TRANSITION_ANIMATION_SCALE), false, reducedMotionObserver)
        }
        // P7.4 — live Battery Saver on/off, same reasoning as the ContentObserver
        // just above. Unregistered in onDestroy.
        runCatching {
            registerReceiver(powerSaveReceiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        }
        loadClipHistory()
        purgeExpiredClips()   // P2.2 — sweep point #1: whatever expired while the IME was gone
        registerClipListener()
        // P8.1 — there is deliberately no loadRecoveryHistory() counterpart to
        // loadClipHistory() above: the recovery buffer is never persisted, so a
        // fresh IME process always starts empty. All this reads is the on/off +
        // window setting.
        refreshRecoveryTtl()
        initSounds()
        // P1.3 — pay the WebView process spin-up + library load cost now,
        // ahead of the first real keyboard show, instead of on the user's
        // first cold tap into a text field.
        prewarmWebView()
    }

    // ──────────────────────────────────────────────
    // Key click sounds (selectable; optional custom file). Built-ins are tiny
    // bundled WAVs; "system" uses the OS keypress effect; "custom" loads the
    // user's file (size/duration capped at import time in Settings).
    // ──────────────────────────────────────────────
    private var soundPool: SoundPool? = null
    private val soundIds = HashMap<String, Int>()
    private var customSoundId = 0
    private var customSoundPath: String? = null

    // ──────────────────────────────────────────────
    // Spoken key/word echo (value-add): on-device TextToSpeech, lazily
    // created on first use so speech-echo-off users never pay for it.
    // ──────────────────────────────────────────────
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private fun ensureTts() {
        if (tts != null) return
        tts = TextToSpeech(this) { status -> ttsReady = (status == TextToSpeech.SUCCESS) }
    }

    private fun initSounds() {
        soundPool = SoundPool.Builder().setMaxStreams(4)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .build()
        soundPool?.let { sp ->
            soundIds["clack"] = sp.load(this, R.raw.snd_clack, 1)
            soundIds["thock"] = sp.load(this, R.raw.snd_thock, 1)
            soundIds["tick"]  = sp.load(this, R.raw.snd_tick, 1)
            soundIds["click"] = sp.load(this, R.raw.snd_click, 1)
            soundIds["type"]  = sp.load(this, R.raw.snd_type, 1)
            soundIds["soft"]  = sp.load(this, R.raw.snd_soft, 1)
        }
    }

    private fun ensureCustomSound() {
        val path = prefs().getString("key_sound_custom", null)
        if (path == customSoundPath) return
        customSoundPath = path
        if (customSoundId != 0) { soundPool?.unload(customSoundId); customSoundId = 0 }
        if (path != null && java.io.File(path).exists()) {
            customSoundId = soundPool?.load(path, 1) ?: 0
        }
    }

    /** Rich haptic feedback with per-type intensity and composition. Also plays
     *  the selected key click sound. Callable both from JS (AndroidBridge.vibrate,
     *  already posted to handler) and directly from other Kotlin call sites that
     *  are already running on the handler thread (e.g. beginVoice/stopVoice —
     *  those fire on voice start/stop regardless of trigger: tap, hold, or the
     *  recognizer ending the session on its own). */
    private fun doVibrate(type: String = "key") {
        playKeySound(type)
        if (!prefs().getBoolean("vibrate_on", true)) return
        // Autocorrect nudge is opt-in.
        if (type == "autocorrect" && !prefs().getBoolean("vibrate_autocorrect", false)) return
        val master = prefs().getInt("haptics_intensity_int", 7)
        val v = getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator ?: return
        if (master <= 0) { runCatching { v.cancel() }; return }   // 0 = fully off
        // Per-action strength (0-10, 0 = silent for that action). The master
        // slider scales all of them, so users can e.g. keep the trackpad's
        // tick barely-there while typing stays firm.
        val actKey = when (type) {
            "del" -> "hap_del"; "enter", "action" -> "hap_enter"
            "suggest", "autocorrect" -> "hap_suggest"
            "trackpad" -> "hap_trackpad"; "trackball" -> "hap_trackball"
            else -> "hap_key"
        }
        val actDef = when (type) { "trackpad" -> 2; "trackball" -> 5; else -> 10 }
        val act = prefs().getInt(actKey, actDef)
        if (act <= 0) return
        val intensity = (master / 10f) * (act / 10f)
        // Grade by DURATION (felt on every motor; many LRAs ignore amplitude and
        // composition scale), plus amplitude when the device supports it. Haptics
        // handles the platform specifics.
        val base = when (type) {
            "del" -> 9L; "action", "enter" -> 20L; "suggest", "autocorrect" -> 16L
            "swipe" -> 26L; "trackpad" -> 8L; "trackball" -> 12L; else -> 13L
        }
        // Haptic EFFECT / feel: each action can carry its OWN style (Config >
        // Feedback > Per-Action Haptics), falling back to the global effect.
        // "custom" plays the imported Workbench waveform. Haptics.playStyled
        // falls back through primitives, a style-varied waveform, then
        // predefined effects, so styles stay distinct on most motors.
        val perStyle = prefs().getString(actKey.replace("hap_", "hap_style_"), "") ?: ""
        val style = perStyle.ifEmpty { prefs().getString("haptic_effect", "auto") ?: "auto" }
        if (style == "custom" &&
            Haptics.playCustom(v, prefs().getString("custom_haptic", null), intensity)) return
        if (style != "auto" && style != "custom" && Haptics.playStyled(v, style, intensity)) return
        Haptics.playAuto(v, base, intensity)
    }

    private fun playKeySound(type: String) {
        // Only actual key presses make the click; the trackpad/suggest/etc stay silent.
        if (type != "key" && type != "del" && type != "enter" && type != "space") return
        val choice = prefs().getString("key_sound", "off") ?: "off"
        if (choice == "off") return
        if (choice == "system") {
            (getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
                ?.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, 0.6f)
            return
        }
        val sp = soundPool ?: return
        val id = if (choice == "custom") { ensureCustomSound(); customSoundId } else soundIds[choice] ?: 0
        if (id != 0) sp.play(id, 0.9f, 0.9f, 1, 0, 1f)
    }

    // ──────────────────────────────────────────────
    // Clipboard history (Phase 5, upgraded in P2.2) — fully on-device.
    // ──────────────────────────────────────────────

    /** One clipboard-history entry. [id] is a locally-generated identifier
     *  (NOT derived from [text] — two different captures of the same text at
     *  different times get different ids) used for delete/pin/etc so the UI
     *  doesn't need to key off the (possibly masked, possibly duplicated)
     *  text itself. [at] is the capture time in epoch ms, used for P2.2
     *  expiry. [sensitive] is P2.2 step 3's heuristic classification (see
     *  [ClipSensitivity]) — the JS clipboard panel renders these masked with
     *  an explicit reveal tap. [pinned] (P2.3) exempts the item from
     *  [purgeExpiredClips] and is toggled via the `clipPin` bridge method —
     *  see that method's kdoc for the "can't pin a masked secret you haven't
     *  revealed" rule. Deliberately a plain data class (not a sealed/locked-
     *  down shape) so a later phase can still add fields without another
     *  storage-format migration. */
    private data class ClipItem(val id: String, val text: String, val at: Long, val sensitive: Boolean, val pinned: Boolean = false)

    private val clipHistory = ArrayDeque<ClipItem>()
    /**
     * FIX-CRASHES F8 — [clipHistory] is genuinely cross-thread: pushClip() runs
     * on the MAIN thread from the global clipboard-change listener, while
     * clipHistory()/clipDelete()/clipPin()/clipClear() run on the WebView
     * JavaBridge thread. ArrayDeque is not thread-safe, and the one
     * `synchronized(clipHistory)` that existed (in clipClear) was honoured by
     * nothing else — so it locked an object no other accessor contended on.
     *
     * Severity, stated honestly: this does NOT kill the IME. The realistic
     * outcome is a transient empty or mis-ordered Clipboard panel, or a pin
     * landing on the wrong clip. It is fixed because it is five lines and the
     * correct pattern already exists next door in `recoveryLock`.
     */
    private val clipLock = Any()
    private var clipListener: android.content.ClipboardManager.OnPrimaryClipChangedListener? = null
    /** Monotonic counter (per process) appended to [nextClipId]'s timestamp so
     *  two captures landing in the same millisecond still get distinct ids.
     *  Atomic because ids are minted from both threads named on [clipLock]. */
    private val clipIdSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private fun nextClipId(): String = "${System.currentTimeMillis()}-${clipIdSeq.getAndIncrement()}"

    private fun clipManager(): android.content.ClipboardManager? =
        getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager

    /** Loads the persisted clip history. Understands two on-disk formats:
     *  the current JSON array of `{id,text,at,sensitive,pinned}` objects, and
     *  the pre-P2.2 flat `CLIP_SEP`-joined plain-string format (auto-migrated
     *  in place — parsed once here, then immediately re-saved as JSON so this
     *  branch only ever runs a single time per install). Legacy entries have
     *  no real capture timestamp, so they're stamped "now" on migration
     *  (meaning a fresh P2.2 expiry window starts from the upgrade moment,
     *  not from whenever they were actually originally copied — we simply
     *  don't have that information), freshly classified for sensitivity, and
     *  unpinned (P2.3's `pinned` field didn't exist pre-migration either).
     *  A pre-P2.3 JSON store (has `{id,text,at,sensitive}` but no `pinned`
     *  key) is handled the same way as any other forward-compatible field:
     *  `optBoolean("pinned", false)` below just defaults it, no separate
     *  migration branch needed. */
    private fun loadClipHistory() = synchronized(clipLock) {
        val raw = SecretPrefs.get(prefs(), "clip_history")
        clipHistory.clear()
        if (raw.isBlank()) return@synchronized
        val parsed = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val text = o.optString("text", "")
                if (text.isEmpty()) null
                else ClipItem(
                    id = o.optString("id", "").ifEmpty { nextClipId() },
                    text = text,
                    at = o.optLong("at", System.currentTimeMillis()),
                    sensitive = o.optBoolean("sensitive", false),
                    pinned = o.optBoolean("pinned", false)
                )
            }
        }.getOrNull()
        if (parsed != null) {
            parsed.take(20).forEach { clipHistory.add(it) }
            return@synchronized
        }
        // Legacy (pre-P2.2) format — see kdoc above.
        val now = System.currentTimeMillis()
        raw.split(CLIP_SEP).filter { it.isNotEmpty() }.take(20).forEach { legacyText ->
            clipHistory.add(ClipItem(nextClipId(), legacyText, now, ClipSensitivity.isSensitive(legacyText)))
        }
        saveClipHistory()
    }

    private fun saveClipHistory() = synchronized(clipLock) {
        val arr = JSONArray()
        clipHistory.forEach { item ->
            arr.put(JSONObject()
                .put("id", item.id)
                .put("text", item.text)
                .put("at", item.at)
                .put("sensitive", item.sensitive)
                .put("pinned", item.pinned))
        }
        SecretPrefs.put(prefs(), "clip_history", arr.toString())   // off the backed-up / exportable prefs file
    }

    /** [clipHistory] serialised for JS — see the `clipHistory()` bridge
     *  method's kdoc for the exact per-item shape. Uses [jsStr] (not
     *  org.json) purely to match this file's existing JS-payload-building
     *  convention (`buildConfigJson`, `jsonStringArray`, etc). */
    private fun clipHistoryJson(): String = synchronized(clipLock) {
        clipHistory.joinToString(",", "[", "]") { item ->
            """{"id":${jsStr(item.id)},"text":${jsStr(item.text)},"at":${item.at},"sensitive":${item.sensitive},"pinned":${item.pinned}}"""
        }
    }

    /** P2.2 — clip-history retention window from the `clip_expiry` setting
     *  ("off"/"1h"/"24h"/"7d", default "24h"). `null` means "off" (never
     *  expire). Any unrecognized stored value falls back to the 24h default
     *  rather than silently disabling expiry. */
    private fun clipExpiryMillis(): Long? = when (prefs().getString("clip_expiry", "24h")) {
        "off" -> null
        "1h"  -> 60L * 60_000L
        "7d"  -> 7L * 24 * 60 * 60_000L
        else  -> 24L * 60 * 60_000L   // "24h" and any unrecognized/legacy value
    }

    /** Physically removes (and persists the removal of) any clip older than
     *  the current expiry window. Called opportunistically — on IME creation,
     *  on every clipboard-change capture, and on every `clipHistory()` read
     *  from JS — rather than on a timer/loop, since those three points cover
     *  "app just started", "something just changed", and "the user is about
     *  to look at the list" without any busy-waiting.
     *
     *  P2.3 — pinned items are exempt: the whole point of pinning something
     *  is that it survives past its would-be expiry, so [ClipItem.pinned]
     *  short-circuits the age check here regardless of how old [at] is. */
    private fun purgeExpiredClips() {
        val ttl = clipExpiryMillis() ?: return
        val cutoff = System.currentTimeMillis() - ttl
        synchronized(clipLock) {
            val before = clipHistory.size
            clipHistory.removeAll { !it.pinned && it.at < cutoff }
            if (clipHistory.size != before) saveClipHistory()
        }
    }

    private fun pushClip(text: String) {
        // Opportunistic P2.2 expiry sweep — see [purgeExpiredClips] kdoc for why
        // this call site (rather than a timer) is one of the three sweep points.
        purgeExpiredClips()
        // P2.2 — don't capture anything at all while the currently-focused field
        // is private/incognito (see currentPrivateMode's kdoc). Note this is a
        // best-effort signal, not a guarantee: this listener fires globally for
        // ANY clipboard change on the device, decoupled from which field (if
        // any) currently has IME focus, so "currentPrivateMode is false" only
        // means Clackpad's OWN last-focused field wasn't private — the copy that
        // just happened could equally have come from a totally different app.
        // That's exactly why step 3's content-shape heuristics (ClipSensitivity)
        // exist as a second layer below.
        if (currentPrivateMode) return
        val t = text.trim()
        if (t.isEmpty()) return
        // P2.3 — if this exact text is already in the history (possibly
        // pinned), carry its pinned flag forward onto the fresh capture below
        // rather than silently unpinning it just because the same text got
        // copied again.
        synchronized(clipLock) {
            val wasPinned = clipHistory.firstOrNull { it.text == t }?.pinned ?: false
            clipHistory.removeAll { it.text == t }
            clipHistory.addFirst(ClipItem(nextClipId(), t, System.currentTimeMillis(), ClipSensitivity.isSensitive(t), wasPinned))
            while (clipHistory.size > 20) clipHistory.removeLast()
            saveClipHistory()
        }
    }

    private fun registerClipListener() {
        val cm = clipManager() ?: return
        // Seed with whatever is on the clipboard right now.
        cm.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()?.let { pushClip(it) }
        clipListener = android.content.ClipboardManager.OnPrimaryClipChangedListener {
            runCatching {
                clipManager()?.primaryClip?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)?.coerceToText(this)?.toString()?.let { pushClip(it) }
            }
        }.also { cm.addPrimaryClipChangedListener(it) }
    }

    // ──────────────────────────────────────────────
    // P8.1 — typed-content recovery buffer.
    //
    // THE ONE IDEA THIS RESTS ON. Every earlier sketch of this feature tried to
    // capture "the text that is disappearing from the field" and then filter it
    // for provenance. That ordering is what generated ARCHITECTURE_NOTES §11.5's
    // objection 3, and it cannot be fixed — a filter you APPLY is a filter
    // someone can forget to apply.
    //
    // So it is inverted. [authoredTail] is an authorship LEDGER: the trailing run
    // of characters THIS KEYBOARD committed into the currently-focused field,
    // bounded and privacy-gated at every append. The ledger is then the SOLE data
    // source for every capture. Destructive operations do not donate text; they
    // only report how MANY characters of the ledger just died.
    //
    // The consequence is structural, not procedural:
    //
    //     The recovery buffer cannot contain text the keyboard did not author,
    //     because it has no code path that reads the field. Not one capture site
    //     calls getExtractedText / getTextBeforeCursor / getTextAfterCursor.
    //
    // That is the same species of guarantee §11.5 praises for P6.4/P7.2's
    // localStorage choice — "by construction, not by any check that could have
    // been forgotten."
    //
    // MEMORY ONLY, KOTLIN SIDE. Nothing here is persisted: not SharedPreferences,
    // not a second prefs file, not localStorage. §11.5's re-entry items 3 (gate in
    // Kotlin at the point of capture) and 4 (stay out of configJson()'s dump) pull
    // in opposite directions for any SharedPreferences-backed design — that unscoped
    // `prefs.all` loop already exports clip_history verbatim. Process memory makes
    // the two requirements the SAME requirement, with nothing left to remember.
    // Kotlin rather than JS because the ledger must outlive a WebView page reload
    // (populateInputView builds a fresh WebView on first show and every rotation,
    // and renderer-crash recovery reloads the page — all three zero JS state), and
    // because currentPrivateMode is only authoritative here.
    //
    // See docs/ARCHITECTURE_NOTES.md §11.7 for the full design + the objection-by-
    // objection answer, and docs/BRIDGE.md for the three bridge methods.
    // ──────────────────────────────────────────────

    /** One recovered-text entry. [id] is locally generated and NOT derived from
     *  [text] (same rationale as [ClipItem.id]: the UI only ever displays these
     *  masked, so it must be able to address one without keying off its content).
     *  [kind] is "delete" or "leave" and drives the card's footer wording only.
     *  There is deliberately no `sensitive` flag and no `pinned` flag — every
     *  entry is masked unconditionally, and pinning is refused by construction
     *  (see [recoveryClearAll]'s neighbours in docs/BRIDGE.md).
     *
     *  [pkg] is the package of the app the text was typed in, and it is the
     *  entry's SCOPE, not metadata: `recoveryHistoryJson` only serialises entries
     *  whose [pkg] matches the currently focused field's. Without it a private
     *  message drafted in one app would be revealable — and insertable — from
     *  inside any other app, which nothing in privacy.md, data-safety.md, the
     *  Settings hint or the in-keyboard explainer discloses, and which the
     *  feature's own framing ("put back text you typed and deleted") reads as
     *  excluded. Deliberately NOT displayed anywhere: showing "from Signal" on a
     *  card would leak the source app to a shoulder-surfer for no benefit, since
     *  the only app that can see the entry is the one it came from. It is also
     *  never persisted — like the rest of this store it dies with the process. */
    private data class RecoveryItem(
        val id: String, val text: String, val at: Long, val kind: String, val pkg: String)

    /** Package of the currently focused field — the capture scope for
     *  [RecoveryItem.pkg] and the filter for [recoveryHistoryJson]. Set beside
     *  [currentPrivateMode] on every field focus; "" when unknown (which then
     *  only matches other unknown-package captures). */
    @Volatile private var currentFieldPkg = ""

    /** Guards ALL recovery state. Bridge methods run on the WebView's JS binder
     *  thread while every ledger mutation runs on the main thread inside the
     *  existing `handler.post` blocks, so the two genuinely race. [clipHistory]'s
     *  ArrayDeque is read cross-thread with no synchronization at all; rather
     *  than replicate that, this store takes one uncontended monitor. The cost is
     *  a few nanoseconds — nowhere near the typing budget (see PERF_BUDGETS.md) —
     *  and it is strictly better than the precedent it sits next to. */
    private val recoveryLock = Any()

    /** The authorship ledger: the trailing run of characters this keyboard
     *  committed immediately before the caret, capped at [RECOVERY_LEDGER_MAX].
     *  Cleared — never merely truncated — the moment provenance is lost. */
    private val authoredTail = StringBuilder()

    /** The still-open coalescing window. Deletions travel right-to-left through
     *  the field, so each new loss is INSERTED AT THE FRONT and the buffer reads
     *  in original text order. Sealed (and possibly promoted to an entry) by
     *  [sealPendingLossLocked]. */
    private val pendingLoss = StringBuilder()
    private var pendingLossAt = 0L

    private val recoveryItems = ArrayDeque<RecoveryItem>()
    private var recoveryIdSeq = 0L

    /** Retention window in ms; 0 means the feature is OFF, which is the default
     *  and the shipping posture (see SettingsActivity.buildPrivacy). Cached from
     *  the pref rather than re-read per keystroke: this is consulted on the
     *  backspace auto-repeat path at up to ~38 Hz, and the service has no
     *  OnSharedPreferenceChangeListener anyway — every other setting in this file
     *  also lands at the next field focus. Refreshed in [onCreate],
     *  [onStartInputView] and on every `recoveryHistory()` read. */
    @Volatile private var recoveryTtlMs = 0L

    /** The recovery block's OWN self-edit clock, deliberately separate from
     *  [lastSelfEditMs]. deleteWord/deleteLine/clearField/keyCombo never stamp
     *  lastSelfEditMs (a pre-existing coherence bug — see §11.7, observed and NOT
     *  fixed here, because stamping it would suppress onCursorContext and change
     *  existing autocap/suggestion behaviour). Without a private clock,
     *  onUpdateSelection would wipe the ledger microseconds after each of those
     *  ops. This costs one long and couples to nothing. */
    @Volatile private var lastLedgerEditMs = 0L

    // Instrumentation (P0.3 convention; costs nothing in release). Captures sit
    // near the typing path, so what matters is the per-capture cost — accumulated
    // here and emitted ONCE as a mean when a loss seals, deliberately not per
    // backspace tick, so the hot path never logs at 38 Hz.
    private var recoveryCostNs = 0L
    private var recoveryOps = 0

    private fun nextRecoveryId(): String = "r${System.currentTimeMillis()}-${recoveryIdSeq++}"

    /** P8.1 — retention window from the `recovery_window` setting.
     *
     *  NOTE this deliberately INVERTS [clipExpiryMillis]'s fail-to-24h
     *  convention: an unrecognized or missing value falls through to 0 (feature
     *  off), not to a default retention. For a store this sensitive the safe
     *  direction is disabled, not defaulted-on. Breaking a local precedent on
     *  purpose, hence the comment. */
    private fun refreshRecoveryTtl() {
        val next = when (prefs().getString("recovery_window", "off")) {
            "60s" -> 60_000L
            "5m"  -> 5L * 60_000L
            else  -> 0L
        }
        recoveryTtlMs = next
        // A window that got SHORTER (5m → 1min) can retire entries immediately,
        // and this runs on every field focus, so sweep here too rather than
        // waiting for the next capture or panel read.
        if (next != 0L) synchronized(recoveryLock) { purgeExpiredRecoveryLocked() }
        // Turning the feature OFF is a WIPE, not a pause — and it has to happen
        // here rather than only in the sweep, because the sweep runs on capture
        // and on read: with the feature off there are no more captures, and the
        // panel returns [] without reading, so entries captured before the switch
        // would otherwise sit in memory unreachable-but-present until the process
        // died. That would make the Settings hint's "cleared whenever…" promise
        // narrower than it reads. This is the one place the setting is read, so
        // wiping here makes the invariant hold everywhere.
        if (next == 0L) wipeRecovery()
    }

    /** True when a capture may proceed at all. Both terms are the point:
     *  [currentPrivateMode] already folds in P2.4's force-incognito app rule
     *  (see [computePrivateMode]), so re-entry item 3's two halves are one test. */
    private fun recoveryArmed(): Boolean = recoveryTtlMs != 0L && !currentPrivateMode

    /** Append to the tail and trim from the front. Caller holds [recoveryLock]. */
    private fun appendAuthoredLocked(text: String) {
        authoredTail.append(text)
        if (authoredTail.length > RECOVERY_LEDGER_MAX)
            authoredTail.delete(0, authoredTail.length - RECOVERY_LEDGER_MAX)
    }

    /** THE ledger append. Every character this keyboard AUTHORS passes through
     *  here and nothing else ever adds to [authoredTail].
     *
     *  "Authors" is the whole point, and it is decided by the CALLER, not
     *  inferred here: text arriving from the clipboard panel, the recovery panel
     *  or the scrub-clear Undo goes through `commitPastedText` (→
     *  [clearAuthored]) instead, and the swipe-delete put-back goes through
     *  `restoreChar` (→ [noteRestored]). Adding a `noteAuthored` call site is
     *  therefore a provenance decision; tests/recovery-source.test.js enumerates
     *  every one of them so a new one cannot be added by accident. */
    private fun noteAuthored(text: String) {
        if (text.isEmpty() || !recoveryArmed()) return
        val t0 = if (BuildConfig.CLACKPAD_DEBUG_METRICS) System.nanoTime() else 0L
        synchronized(recoveryLock) {
            sealPendingLossLocked()
            appendAuthoredLocked(text)
        }
        lastLedgerEditMs = System.currentTimeMillis()
        if (BuildConfig.CLACKPAD_DEBUG_METRICS) { recoveryCostNs += System.nanoTime() - t0; recoveryOps++ }
    }

    /** The swipe-delete gesture put [text] back (see the `restoreChar` bridge
     *  method for why this is an explicit signal from JS and not a heuristic).
     *  If it is exactly the head of the still-open loss, UN-record it — that
     *  deletion did not survive the gesture, so it must not seal into an entry.
     *  Anything else is ordinary authorship. Either way the characters are back
     *  in front of the caret, so they re-enter the ledger. */
    private fun noteRestored(text: String) {
        if (text.isEmpty() || !recoveryArmed()) return
        val t0 = if (BuildConfig.CLACKPAD_DEBUG_METRICS) System.nanoTime() else 0L
        synchronized(recoveryLock) {
            if (pendingLoss.length >= text.length && pendingLoss.startsWith(text)) {
                pendingLoss.delete(0, text.length)
                if (pendingLoss.isEmpty()) pendingLossAt = 0L
            } else {
                sealPendingLossLocked()
            }
            appendAuthoredLocked(text)
        }
        lastLedgerEditMs = System.currentTimeMillis()
        if (BuildConfig.CLACKPAD_DEBUG_METRICS) { recoveryCostNs += System.nanoTime() - t0; recoveryOps++ }
    }

    /** A destructive op removed [n] characters immediately before the caret.
     *  The characters themselves come from the ledger — this method is never
     *  told what died, and never asks the field. If the deletion reaches past
     *  everything we authored, only the authored part is captured (the rest was
     *  not ours) and the ledger empties. */
    private fun noteBackwardLoss(n: Int) {
        if (n <= 0 || !recoveryArmed()) return
        val t0 = if (BuildConfig.CLACKPAD_DEBUG_METRICS) System.nanoTime() else 0L
        synchronized(recoveryLock) {
            val k = minOf(n, authoredTail.length)
            if (k > 0) {
                val lost = authoredTail.substring(authoredTail.length - k)
                authoredTail.setLength(authoredTail.length - k)
                recordLossLocked(lost)
            }
        }
        lastLedgerEditMs = System.currentTimeMillis()
        if (BuildConfig.CLACKPAD_DEBUG_METRICS) { recoveryCostNs += System.nanoTime() - t0; recoveryOps++ }
    }

    /** Everything before the caret just died (scrub-clear). */
    private fun noteWholeLedgerLost() = noteBackwardLoss(Int.MAX_VALUE)

    /** A selection was replaced/deleted. [sel] is already in the caller's hand
     *  (deleteBack reads it anyway), but it is NOT trusted as content: it is
     *  captured only if it is exactly a suffix of the ledger, which proves this
     *  keyboard typed it. Anything else — a selection containing pasted,
     *  autofilled or pre-existing text — captures nothing and drops the ledger. */
    private fun noteSelectionLoss(sel: String) {
        if (sel.isEmpty() || !recoveryArmed()) return
        val t0 = if (BuildConfig.CLACKPAD_DEBUG_METRICS) System.nanoTime() else 0L
        synchronized(recoveryLock) {
            if (authoredTail.endsWith(sel)) {
                authoredTail.setLength(authoredTail.length - sel.length)
                recordLossLocked(sel)
            } else {
                sealPendingLossLocked()
                authoredTail.setLength(0)
            }
        }
        lastLedgerEditMs = System.currentTimeMillis()
        if (BuildConfig.CLACKPAD_DEBUG_METRICS) { recoveryCostNs += System.nanoTime() - t0; recoveryOps++ }
    }

    /** Provenance for the current caret is gone — the caret moved somewhere we
     *  did not put it, an opaque edit happened, or a new field took focus. Seals
     *  whatever loss was still coalescing (that deletion was real and still
     *  deserves its entry) and drops the ledger. Deliberately NOT gated on
     *  [recoveryArmed]: clearing must always work, in every state. */
    private fun clearAuthored() {
        synchronized(recoveryLock) {
            sealPendingLossLocked()
            authoredTail.setLength(0)
        }
    }

    /** The user is leaving this field (see [onFinishInput] / [onFinishInputView]).
     *  Snapshots the LEDGER — never the field — so a draft abandoned by
     *  navigating away is recoverable. This is the one trigger that can retain
     *  text the host app did not actually discard, which is why it needs
     *  [RECOVERY_MIN_LEAVE] rather than [RECOVERY_MIN_DELETE] and why the
     *  Settings hint says so in as many words. */
    private fun captureFieldLeave() {
        synchronized(recoveryLock) {
            sealPendingLossLocked()
            if (recoveryTtlMs != 0L && !currentPrivateMode && authoredTail.length >= RECOVERY_MIN_LEAVE)
                pushRecoveryLocked(authoredTail.toString(), "leave")
            authoredTail.setLength(0)
            // Sweep point #3, UNCONDITIONALLY — not only when we happened to push
            // (pushRecoveryLocked sweeps, but it only runs when a capture actually
            // qualifies). Leaving a field is the cheapest, most frequent moment we
            // get, and it costs one list scan of at most RECOVERY_MAX_ENTRIES.
            purgeExpiredRecoveryLocked()
        }
    }

    /** Prepend [text] to the open coalescing window. Caller holds [recoveryLock]. */
    private fun recordLossLocked(text: String) {
        val now = System.currentTimeMillis()
        if (pendingLoss.isNotEmpty() && now - pendingLossAt > RECOVERY_COALESCE_MS) sealPendingLossLocked()
        pendingLoss.insert(0, text)
        if (pendingLoss.length > RECOVERY_LEDGER_MAX)
            pendingLoss.delete(0, pendingLoss.length - RECOVERY_LEDGER_MAX)
        pendingLossAt = now
    }

    /** Close the coalescing window and promote it to an entry if it is big
     *  enough. A 3-second backspace hold that destroyed ~110 characters yields
     *  exactly ONE entry here; a 4-character correction yields none.
     *  Caller holds [recoveryLock]. */
    private fun sealPendingLossLocked() {
        if (pendingLoss.isEmpty()) { pendingLossAt = 0L; return }
        val text = pendingLoss.toString()
        pendingLoss.setLength(0)
        pendingLossAt = 0L
        if (text.length >= RECOVERY_MIN_DELETE) pushRecoveryLocked(text, "delete")
        if (BuildConfig.CLACKPAD_DEBUG_METRICS && recoveryOps > 0) {
            clackMetric("recovery_capture", (recoveryCostNs.toDouble() / recoveryOps) / 1_000_000.0)
            recoveryCostNs = 0L; recoveryOps = 0
        }
    }

    /** Caller holds [recoveryLock]. Re-checks both gates rather than trusting
     *  callers: this is the single funnel every entry passes through, so it is
     *  the cheapest place to make "nothing is ever stored while private" true by
     *  inspection rather than by auditing five call sites. */
    private fun pushRecoveryLocked(text: String, kind: String) {
        if (recoveryTtlMs == 0L || currentPrivateMode || text.isEmpty()) return
        val t = if (text.length > RECOVERY_LEDGER_MAX)
            text.substring(text.length - RECOVERY_LEDGER_MAX) else text
        purgeExpiredRecoveryLocked()
        recoveryItems.addFirst(
            RecoveryItem(nextRecoveryId(), t, System.currentTimeMillis(), kind, currentFieldPkg))
        while (recoveryItems.size > RECOVERY_MAX_ENTRIES) recoveryItems.removeLast()
        scheduleRecoverySweepLocked()
    }

    /** Age sweep. Runs on every capture, on every read, on field leave — and,
     *  unlike [purgeExpiredClips]'s purely opportunistic pattern, on a timer too
     *  (see [scheduleRecoverySweepLocked]). Turning the feature OFF empties the
     *  buffer at the next sweep, so "Off" is a wipe, not just a pause. Caller
     *  holds [recoveryLock]. */
    private fun purgeExpiredRecoveryLocked() {
        val ttl = recoveryTtlMs
        if (ttl <= 0L) { recoveryItems.clear(); return }
        val cutoff = System.currentTimeMillis() - ttl
        recoveryItems.removeAll { it.at < cutoff }
    }

    /** The one-shot expiry sweep, re-armed on every push.
     *
     *  Guarded at the definition, not via [post]: this Runnable is posted BY
     *  IDENTITY (handler.postDelayed / removeCallbacks in
     *  [scheduleRecoverySweepLocked] and [wipeRecovery]), so it can never travel
     *  through the guarding helper. An uncaught throw on the main looper kills the
     *  IME process; a logged one costs at most one deferred expiry pass, and the
     *  next push re-arms the sweep. */
    private val recoverySweep = Runnable {
        try {
            synchronized(recoveryLock) { purgeExpiredRecoveryLocked() }
        } catch (t: Throwable) {
            android.util.Log.e("Clackpad", "recovery expiry sweep failed; entries expire at the next push", t)
        }
    }

    /**
     * Arm [recoverySweep] for the moment the OLDEST surviving entry expires.
     * Caller holds [recoveryLock].
     *
     * WHY A TIMER HERE, when [purgeExpiredClips] deliberately has none. The
     * clipboard's entries are persisted anyway, so a lazy sweep changes only
     * *when* a file is rewritten. This buffer's entire safety argument is that
     * it is memory-only with a 1- or 5-minute expiry — that is what
     * docs/privacy.md ("forgotten automatically") and docs/data-safety.md say,
     * and it is why the feature declares no Play data type. Purely lazy sweeping
     * makes that claim false in the most ordinary case there is: type, delete,
     * put the phone down. IMEs are kept warm, so with no further capture and no
     * panel read the entry would sit in the process heap for hours — unreachable
     * through the bridge (every read purges first), but visible to a bugreport,
     * an ANR/tombstone dump, a debugger or swap.
     *
     * Costs nothing on the typing path: it is armed only when an entry is
     * actually created (a rare, already-expensive moment), never per keystroke,
     * and one pending message replaces the previous one.
     */
    private fun scheduleRecoverySweepLocked() {
        handler.removeCallbacks(recoverySweep)
        val ttl = recoveryTtlMs
        if (ttl <= 0L || recoveryItems.isEmpty()) return
        val oldest = recoveryItems.minOf { it.at }
        // +50 ms so the sweep lands just PAST the cutoff rather than on it (the
        // purge is a strict `at < cutoff`), and can never need a second pass.
        val delay = (oldest + ttl - System.currentTimeMillis()).coerceAtLeast(0L) + 50L
        handler.postDelayed(recoverySweep, delay)
    }

    /** Everything, gone. Used by the `recoveryClear()` bridge method and by
     *  [onDestroy] (belt-and-braces: the store is process memory, so IME death
     *  already takes it — but an explicit wipe is what the Settings hint
     *  promises, and promises should be executable). */
    private fun wipeRecovery() {
        synchronized(recoveryLock) {
            authoredTail.setLength(0)
            pendingLoss.setLength(0)
            pendingLossAt = 0L
            recoveryItems.clear()
            handler.removeCallbacks(recoverySweep)   // nothing left to expire
        }
    }

    /** [recoveryItems] serialised for JS — see the `recoveryHistory()` bridge
     *  method's kdoc for the per-item shape. Seals the open coalescing window
     *  first (sweep point #2: "the user is about to look at the list"), so a
     *  deletion that just happened is present the moment the panel opens. */
    private fun recoveryHistoryJson(): String {
        val t0 = if (BuildConfig.CLACKPAD_DEBUG_METRICS) System.nanoTime() else 0L
        val here = currentFieldPkg
        val out = synchronized(recoveryLock) {
            sealPendingLossLocked()
            purgeExpiredRecoveryLocked()
            // SCOPED to the focused app — see [RecoveryItem.pkg]. Entries from
            // other apps are filtered out of the serialisation, not deleted: the
            // user gets them back by returning to the app they typed them in,
            // which is the only place they are of any use anyway.
            recoveryItems.filter { it.pkg == here }.joinToString(",", "[", "]") { item ->
                """{"id":${jsStr(item.id)},"text":${jsStr(item.text)},"at":${item.at},"kind":${jsStr(item.kind)}}"""
            }
        }
        if (BuildConfig.CLACKPAD_DEBUG_METRICS)
            clackMetric("recovery_read", (System.nanoTime() - t0) / 1_000_000.0)
        return out
    }

    private fun jsonStringArray(items: List<String>): String =
        items.joinToString(",", "[", "]") { jsStr(it) }

    /** JSON-encode a single string (with surrounding quotes) for JS injection. */
    private fun jsStr(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "").replace("\t", " ") + "\""

    /**
     * Swap a just-finished sentence/paragraph for its translation, in place.
     *
     * The model runs asynchronously and people keep typing while it does, so the
     * field is re-read and the replacement only happens if it still ends with
     * exactly what was sent (plus, at most, trailing whitespace typed since).
     * Anything else — the user carried on with the next word, hit backspace,
     * moved the caret — and the translation is dropped rather than stamped over
     * text it no longer matches. Wrapped in a batch edit so the target app sees
     * one atomic change, not a delete followed by an insert.
     */
    private fun applyAutoTranslation(source: String, translated: String) {
        if (translated.isBlank() || translated == source) return
        val ic = currentInputConnection ?: return
        val window = ic.getTextBeforeCursor(source.length + 24, 0)?.toString() ?: return
        val idx = window.lastIndexOf(source)
        if (idx < 0) return
        val tail = window.substring(idx + source.length)
        if (tail.isNotEmpty() && tail.isNotBlank()) return
        ic.beginBatchEdit()
        ic.deleteSurroundingText(source.length + tail.length, 0)
        ic.commitText(translated + tail, 1)
        ic.endBatchEdit()
        // Re-seed the keyboard's own synchronous before-cursor mirror; without
        // this typedBuffer still holds the pre-translation text and both autocap
        // and the next boundary check would reason about text that is gone.
        val before = ic.getTextBeforeCursor(120, 0)?.toString() ?: ""
        jsCall("onCursorContext", jsStr(before))
        // Tell the keyboard what landed, so its boundary check treats the
        // translated sentence as already handled. Without this the very next
        // keystroke sees a freshly-closed sentence sitting before the cursor and
        // sends it off again — harmless (the translator returns it unchanged when
        // it is already in the target language) but a wasted model run per
        // sentence, every sentence.
        jsCall("onAutoTranslated", jsStr(translated))
        // migration/auto-translate — window.onAutoTranslated's own native
        // mirror (:9214); see [atrLast]'s own doc for why the jsCall above
        // alone doesn't reach it in native mode. Set BEFORE [engineHost.
        // setWordState] just below: that call fires [NativeKeyboardListener.
        // onTypingBoundary] synchronously (mirrors autoCapFromTail's own
        // re-evaluation on every resync), and the translated text itself
        // usually still ends in a sentence/paragraph shape — with [atrLast]
        // updated first, that immediate re-check sees its OWN output as
        // already handled instead of arming a second translate of it.
        atrLast = translated.trim()
        // migration/auto-translate — the WebView-only call above is a no-op
        // with no WebView docked (mainView == null in native mode, see
        // [jsCall]'s own body); NativeKeyboardView/NativeLandscapeKeyboardView
        // need the SAME re-seed, through the SAME [EngineHost.setWordState]
        // every other host-driven rewrite (autocorrect, double-space, a
        // snippet, list-continue/indent, a glide commit) already resyncs
        // through, or their own `tail` mirrors would keep describing text
        // that this edit just replaced.
        engineHost.setWordState("", before)
    }

    /** Call a JS global function on the docked keyboard with one pre-encoded arg. */
    private fun jsCall(fn: String, arg: String) {
        handler.post {
            mainView?.let { v ->
                runCatching { v.evaluateJavascript("typeof $fn==='function'&&$fn($arg)", null) }
                    .onFailure { android.util.Log.w("Clackpad", "jsCall $fn() could not reach the keyboard", it) }
            }
        }
    }

    // ── WAVE E — native tools-panel push channel ────────────────────────────
    // [toolsPanel] (a [NativeToolsPanel], which itself implements
    // [ToolsHostCallbacks] and forwards to whichever tab is current — see
    // that class's own doc) is the ONE thing every jsCall("onXxx", ...) site
    // below also has to reach, so every async push in this file goes through
    // one of these small wrappers instead of a bare jsCall — each keeps the
    // WebView path unchanged (same jsCall, same pre-encoded arg shape) and
    // ALSO calls the matching ToolsHostCallbacks method with the RAW value
    // already in scope at the call site (no re-decoding jsCall's JS-literal
    // argument string, which would be lossy/fragile for no benefit). A push
    // that arrives with no native panel mounted (WebView keyboard active, or
    // the panel simply not built yet) is a plain no-op on the native side —
    // [toolsPanel] is null then and every wrapper below already null-checks.
    private var toolsPanel: NativeToolsPanel? = null
    /** round-5/item5 — the strip-launched definition/synonyms overlay. Null
     *  until the first [ensureDefineSheet]; same create-once/reparent
     *  lifecycle as [toolsPanel]. */
    private var defineSheet: NativeDefineSheet? = null
    /** Non-null exactly while [toolsPanel] is open with its nav bar
     *  suppressed (opened from a Trackpad Row shortcut — see
     *  [enterToolsRowMode]'s own doc), naming which tab. Drives
     *  [handleNativeToolsToken]'s own-icon-closes-it toggle and lets
     *  [openToolsTab] tell whether entering/leaving row mode is actually
     *  needed for a given open. */
    private var toolsRowModeTabId: String? = null
    /** [toolsRowModeTabId] captured right before [doOpenKeyboardSearch]
     *  closes the panel for an in-tab search (e.g. Stickers'/GIF's own
     *  search icon) — [exitSearchToPanel] reads this so returning from that
     *  search restores row mode too, instead of silently promoting the user
     *  back into the full-nav panel they never asked to see. */
    private var toolsRowModeTabIdBeforeSearch: String? = null
    /** The tab [toolsPanel] was showing when [doOpenKeyboardSearch] closed it for an in-tab query
     *  (null if it wasn't open) — what [exitSearchToPanel] gives back, row-mode tabs included. */
    private var toolsTabBeforeSearch: String? = null

    private fun pushGifSearchResults(json: String) { jsCall("onGifSearchResults", json); toolsPanel?.onGifSearchResults(json) }
    private fun pushGifSearchError(message: String) { jsCall("onGifSearchError", org.json.JSONObject.quote(message)); toolsPanel?.onGifSearchError(message) }
    private fun pushAiSupport(ok: Boolean) { jsCall("onAiSupport", ok.toString()); toolsPanel?.onAiSupport(ok) }
    private fun pushAiRewrite(text: String) { jsCall("onAiRewrite", jsStr(text)); toolsPanel?.onAiRewrite(text) }
    private fun pushAiError(message: String) { jsCall("onAiError", jsStr(message)); toolsPanel?.onAiError(message) }
    private fun pushAiComplete(json: String) { jsCall("onAiComplete", json); toolsPanel?.onAiComplete(json) }
    private fun pushInkResult(text: String) { jsCall("onInkResult", jsStr(text)); toolsPanel?.onInkResult(text) }
    private fun pushInkError(reason: String) { jsCall("onInkError", jsStr(reason)); toolsPanel?.onInkError(reason) }
    private fun pushVoiceState(state: String) { jsCall("onVoiceState", "'$state'"); toolsPanel?.onVoiceState(state) }
    private fun pushVoicePartial(text: String) { jsCall("onVoicePartial", jsStr(text)); toolsPanel?.onVoicePartial(text) }
    private fun pushVoiceRms(value: Float) { jsCall("onVoiceRms", value.toString()); toolsPanel?.onVoiceRms(value) }

    // ──────────────────────────────────────────────
    // Ambient-light-reactive glyph brightness (optional). When enabled we read the
    // light sensor and push a live --glyph-a override to the keyboard (dim room →
    // softer glyphs, bright room → full). Never persisted; CFG.glyphBright is base.
    // ──────────────────────────────────────────────
    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as? SensorManager }
    private var lightSensor: Sensor? = null
    private var lightListener: SensorEventListener? = null
    private var lastGlyphPush = -1f

    private fun startAmbientGlyph() {
        if (!prefs().getBoolean("ambient_glyph", false)) return
        if (lightListener != null) return
        val sm = sensorManager ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
        lightSensor = sensor
        lightListener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val lux = e.values.firstOrNull() ?: return
                // log-ish map: ~0 lux → 0.5, ~600+ lux → 1.0
                val b = (0.5f + (Math.log10((lux + 1.0)) / Math.log10(601.0)).toFloat() * 0.5f)
                    .coerceIn(0.5f, 1.0f)
                if (Math.abs(b - lastGlyphPush) < 0.03f) return
                lastGlyphPush = b
                jsCall("setGlyphBright", b.toString())
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(lightListener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun stopAmbientGlyph() {
        lightListener?.let { l -> runCatching { sensorManager?.unregisterListener(l) } }
        lightListener = null
        lastGlyphPush = -1f
    }

    // ──────────────────────────────────────────────
    // Occasional discovery tips in the notification shade (rate-limited; the chin
    // also flashes tips). Best-effort: silently skips if notifications are blocked.
    // ──────────────────────────────────────────────
    private val TIP_NOTIFS = listOf(
        "Swipe the spacebar right for a comma, left for a period.",
        "Scrub left-right across the keys to clear the whole field.",
        "Tap the side rail to switch to one-handed typing.",
        "Long-press a key to type its alternate symbol.",
        "Open Clackpad Settings to theme keys, add rows, and more."
    )
    private fun maybeShowTipNotification() {
        val p = prefs()
        val count = p.getInt("tip_notif_count", 0)
        if (count >= TIP_NOTIFS.size) return
        val now = System.currentTimeMillis()
        if (now - p.getLong("tip_notif_last", 0L) < 24L * 60 * 60 * 1000) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val chId = "clackpad_tips"
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(chId, "Clackpad tips", NotificationManager.IMPORTANCE_LOW))
        }
        val pi = PendingIntent.getActivity(this, 0,
            Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE)
        val tip = TIP_NOTIFS[count]
        val n = Notification.Builder(this, chId)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("Clackpad tip")
            .setContentText(tip)
            .setStyle(Notification.BigTextStyle().bigText(tip))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(7001, n) }
        p.edit().putInt("tip_notif_count", count + 1).putLong("tip_notif_last", now).apply()
    }

    // Never enter landscape fullscreen "extract" mode — we manage our own UI.
    override fun onEvaluateFullscreenMode(): Boolean = false

    // ──────────────────────────────────────────────
    // Hardware (Bluetooth / USB) keyboard visibility
    // ──────────────────────────────────────────────

    /**
     * The user's "Show on-screen keyboard while a physical keyboard is active"
     * system setting, read straight from Settings.Secure.
     *
     * `Settings.Secure.SHOW_IME_WITH_HARD_KEYBOARD` is @hide, so the key is
     * spelled out; the *name* is the stable part of that contract and has been
     * unchanged since it was introduced. On current platforms
     * [InputMethodService]'s own settings observer already consults whatever the
     * live mechanism is (the toggle is surfaced per-device in Settings → Physical
     * keyboard on API 34+), and we ask it first via `super` below — this direct
     * read is the graceful fallback that also covers older/OEM builds where that
     * observer isn't wired up. Both directions are "did the user opt in", never
     * an override of their choice.
     */
    private fun showImeWithHardKeyboardSetting(): Boolean = runCatching {
        Settings.Secure.getInt(contentResolver, "show_ime_with_hard_keyboard", 0) != 0
    }.getOrDefault(false)

    /**
     * BT-KEYBOARD FIX (1/2). Whether the soft keyboard may be shown at all.
     *
     * The base implementation returns false whenever
     * `Configuration.keyboard != KEYBOARD_NOKEYS` and
     * `hardKeyboardHidden != HARDKEYBOARDHIDDEN_YES` and the user's system
     * setting is off — i.e. a paired Bluetooth keyboard deliberately hides us.
     * That part is correct and we keep it: a user who wants no soft keyboard
     * while typing on a real keyboard must keep getting none.
     *
     * What we add is the *phantom* case. Several devices/OEM skins leave
     * `Configuration.keyboard` stuck at `KEYBOARD_QWERTY` after a Bluetooth
     * keyboard disconnects (sometimes until reboot). The framework then keeps
     * suppressing the IME forever even though there is no keyboard to type on —
     * which is exactly "Clackpad wasn't opening after using a bt keyboard".
     * [InputDevice] is the live, non-cached source of truth, so when
     * Configuration claims a hard keyboard and no real one is attached, we
     * ignore Configuration rather than leaving the user with no way to type.
     */
    override fun onEvaluateInputViewShown(): Boolean {
        // No hard keyboard, hard keyboard folded away, or the user opted in.
        if (runCatching { super.onEvaluateInputViewShown() }.getOrDefault(false)) return true
        if (showImeWithHardKeyboardSetting()) return true
        // Configuration says "hard keyboard". Only believe it if one is really there.
        return !physicalKeyboardAttached()
    }

    /**
     * BT-KEYBOARD FIX (2/2). Whether to honour a request to show the keyboard.
     *
     * Separate from [onEvaluateInputViewShown] and NOT redundant with it: the
     * base implementation refuses every *implicit* show request (which is what
     * tapping a text field produces) when `Configuration.keyboard !=
     * KEYBOARD_NOKEYS` — and unlike [onEvaluateInputViewShown] that test does
     * not consult `hardKeyboardHidden`. So on a device that reports
     * `keyboard = KEYBOARD_QWERTY` together with `hardKeyboardHidden =
     * HARDKEYBOARDHIDDEN_YES` (the usual state once a Bluetooth keyboard is
     * disconnected or asleep) the input view is allowed — yet the show request
     * is thrown away before it ever gets asked for, and the keyboard silently
     * never appears. Overriding only the refusal, and only when we have already
     * decided the input view may be shown, keeps the user's opt-out intact:
     * with a genuinely attached keyboard and the setting off,
     * [onEvaluateInputViewShown] is false and so is this.
     */
    override fun onShowInputRequested(flags: Int, configChange: Boolean): Boolean {
        if (super.onShowInputRequested(flags, configChange)) return true
        return onEvaluateInputViewShown()
    }

    /**
     * True when a real, currently-attached, non-virtual alphabetic keyboard
     * exists. Deliberately live-queried (never cached): connect/disconnect is
     * precisely the event whose stale Configuration we are working around.
     * On failure we return true, i.e. fall back to trusting Configuration and
     * behaving exactly as the platform default would.
     */
    private fun physicalKeyboardAttached(): Boolean = runCatching {
        android.view.InputDevice.getDeviceIds().any { id ->
            val d = android.view.InputDevice.getDevice(id)
            d != null && !d.isVirtual &&
                d.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
                (d.sources and android.view.InputDevice.SOURCE_KEYBOARD) == android.view.InputDevice.SOURCE_KEYBOARD
        }
    }.getOrDefault(true)

    /**
     * P8 — floating mode's entire contract with the window manager.
     *
     * Docked behaviour is byte-identical to today: super() computes it and the
     * `!floatActive` guard returns before anything is changed. The added cost on
     * the docked typing path is one boolean test per traversal.
     *
     * While floating we assert three things:
     *  (1) contentTopInsets = window height — "the IME's content area is
     *      zero-height", so no app reserves space or resizes for us. This is the
     *      same value InputMethodService's own default uses when the input view
     *      is not visible; we are using the documented field for exactly its
     *      documented purpose.
     *  (2) visibleTopInsets = window height — "the IME visibly covers nothing",
     *      which feeds the app's mVisibleInsets and therefore ViewRootImpl's
     *      adjustPan scroll-into-view. Without this, adjustPan apps pan as if a
     *      full-screen IME had appeared.
     *  (3) touchableInsets = REGION with touchableRegion = exactly the float
     *      frame, so taps outside the keyboard reach the app underneath.
     *
     * (2) and (3) are COUPLED: the default TOUCHABLE_INSETS_VISIBLE combined
     * with (2) would make the whole window untouchable and the keyboard a
     * picture. A partial implementation of this override is worse than none.
     *
     * The region comes from a LIVE getLocationInWindow on the frame, never from
     * stored screen coordinates: the IME window origin is not the screen origin,
     * and Android 11+'s NavigationBarController inserts its own chrome inside
     * the window. Reading the frame's post-layout position in window space is
     * self-correcting for both.
     *
     * DEGENERATE CASE (frame not laid out yet) publishes an EMPTY touchable
     * region, i.e. the whole window passes touches through to the app. That is
     * the safe direction, and the reasoning is the mirror image of what an
     * earlier revision of this comment claimed: with no laid-out frame there is
     * no keyboard on screen to hit, so "keep the window touchable" would not
     * preserve a single keystroke — it would turn a full-screen, almost entirely
     * transparent window into a touch sink that swallows every tap and leaves
     * the user unable to type OR to use the app underneath. Passing through
     * costs nothing (there was nothing to hit) and stays recoverable: the next
     * tap reaches the app, which re-focuses the field and rebuilds.
     *
     * Written explicitly rather than by falling out of super()'s
     * TOUCHABLE_INSETS_VISIBLE: combined with (2) above, VISIBLE already yields
     * an empty region — WindowState.getTouchableRegion() applies the visible
     * insets to the frame, and visibleTopInsets is the full window height — so
     * this is the SAME on-device behaviour, spelled out. The previous form
     * asserted the opposite of what it did, which is exactly the kind of
     * last-resort branch a future maintainer must be able to trust.
     *
     * Allocation-free and idempotent — ViewRootImpl short-circuits the setInsets
     * IPC when the computed insets are unchanged, so a stationary floating
     * keyboard costs one getLocationInWindow + one Region.set per traversal and
     * no IPC at all.
     */
    override fun onComputeInsets(outInsets: InputMethodService.Insets) {
        super.onComputeInsets(outInsets)
        if (!floatActive) return
        val c = rootContainer ?: return
        val f = floatFrame ?: return
        // Hiding: leave super's values. Safe — when the input view is not shown,
        // InputMethodService's own default already reports a zero-height content
        // area, which is what we would be asserting anyway.
        if (!isInputViewShown) return
        val winH = c.rootView.height
        if (winH <= 0) return                             // nothing sensible to say yet
        // Assert "we reserve no space" FIRST, before the frame-laid-out check.
        // If the frame has not been measured yet we would otherwise fall through
        // to super's *shown* computation, which reports the whole (now
        // full-height) input frame as content — telling every adjustResize app
        // that a full-screen IME just appeared, for one frame. The keyboard is
        // not visible in that frame either, so "we cover nothing" is simply true.
        outInsets.contentTopInsets = winH
        outInsets.visibleTopInsets = winH
        val w = f.width
        val h = f.height
        // Degenerate frame → publish an EMPTY touchable region: there is no
        // keyboard on screen to hit, so every touch should reach the app
        // underneath rather than die in a transparent full-screen window (see
        // the DEGENERATE CASE paragraph in the block comment above).
        if (w <= 0 || h <= 0) {
            outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
            outInsets.touchableRegion.setEmpty()
            return
        }
        f.getLocationInWindow(insetsLoc)
        outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
        // touchableRegion is a `final` field (verified with javap against
        // android-34) — mutate it, never reassign. No padding: exactly the
        // frame. Larger creates a dead zone that neither types nor reaches the
        // app; smaller drops taps on the outer key columns.
        outInsets.touchableRegion.set(
            insetsLoc[0], insetsLoc[1], insetsLoc[0] + w, insetsLoc[1] + h)
    }

    /**
     * Deliberately still DisplayMetrics, not the container's laid-out aspect: this
     * picks which *ergonomic design* to show (split thumb-typing vs docked normal
     * keyboard), which is meant to track the physical device's rotation, not the
     * shape of whatever window happens to be granted right now — see
     * availableWidthPx's doc comment for the corresponding *sizing-math* question,
     * which this is intentionally a separate concern from.
     */
    private fun isLandscape(): Boolean {
        val dm = resources.displayMetrics
        return dm.widthPixels > dm.heightPixels
    }

    /**
     * P3.1 — the real usable width for docked-keyboard sizing math (aspect-ratio
     * height derivation in [populateInputView] / [relayoutDockedHeight]).
     *
     * Investigated whether split-screen multi-window makes `resources.displayMetrics`
     * wrong here (it's a per-*display* value — see
     * source.android.com/docs/core/display/multi_display/ime-support, which
     * documents the IME's Resources being updated per-display via
     * ContextImpl#updateDisplay in InputMethodService#attachToken(), not per-task).
     * Conclusion: for ordinary split-screen, DisplayMetrics is *not* the bug it
     * looks like — Android's soft-keyboard window (TYPE_INPUT_METHOD) is a
     * per-display system window that docks full display-width regardless of which
     * split-screen pane has focus (well documented as visually overlapping the
     * *other* pane, not confined to the focused one), so the container's real
     * laid-out width converges to the same number as DisplayMetrics there anyway.
     *
     * It's still the more robust source of truth in general, though: it also
     * transparently absorbs any real difference between "the physical screen" and
     * "what this window actually got" that DisplayMetrics can't see — e.g. left/right
     * navigation-bar insets on landscape 3-button-nav phones, or however a future
     * Android desktop-windowing revision ends up sizing the IME window for freeform
     * (no authoritative documentation found either way for freeform specifically,
     * so this is deliberately not assumed). Preferring the laid-out width costs
     * nothing once the view has been through a layout pass, so we do that — falling
     * back to DisplayMetrics only for the very first build, before [rootContainer]
     * has ever been laid out (width == 0).
     */
    private fun availableWidthPx(): Int {
        val w = rootContainer?.width ?: 0
        return if (w > 0) w else resources.displayMetrics.widthPixels
    }

    /**
     * First-build-only correction for [availableWidthPx]'s DisplayMetrics fallback:
     * [rootContainer] has width 0 until the system actually lays out the IME window
     * (which hasn't happened yet when [populateInputView] runs from
     * [onCreateInputView]), so the very first height is computed from the
     * DisplayMetrics guess. Once the container's first real layout pass lands, this
     * one-shot listener re-derives the height from the now-known-real width and
     * corrects [mainView]'s height if it turns out to differ — then detaches itself
     * immediately, unconditionally, so it can never fire twice or loop.
     *
     * No-ops (attaches nothing) if the container is already laid out — the normal
     * case for rotation/reuse, where [availableWidthPx] already reads the real width
     * with no deferral needed.
     */
    private fun deferFirstLayoutWidthFix() {
        val c = rootContainer ?: return
        if (c.width > 0) return
        val v = mainView ?: return
        val wasLandscape = isLandscape()
        c.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                // One-shot: detach first, unconditionally, before doing anything else.
                runCatching { c.viewTreeObserver.removeOnGlobalLayoutListener(this) }
                val realW = c.width
                if (realW <= 0 || v !== mainView || rootContainer !== c) return
                // FIX-CRASHES F11 — via [dockedHeightPx], the ONE place the two
                // canvas ratios live. This listener and attachWidthCorrection's
                // both fire on the first layout pass and write to the same view,
                // so if they ever computed height differently the winner would be
                // an ordering accident. Sharing the function makes that impossible.
                val h = dockedHeightPx(realW, wasLandscape)
                if (h <= 0) return
                val lp = v.layoutParams
                if (lp != null && lp.height != h) { lp.height = h; v.layoutParams = lp }
            }
        })
    }

    // ──────────────────────────────────────────────
    // P8 — floating keyboard: policy, geometry, build, drag.
    //
    // Read the block comment next to [floatFrame] first — it explains why this
    // is a child view inside the IME's own window rather than a second
    // TYPE_APPLICATION_OVERLAY window.
    // ──────────────────────────────────────────────

    /**
     * Why floating is refused right now; "" means allowed.
     *
     * Cheap and thread-safe on purpose (SharedPreferences reads are thread-safe;
     * AccessibilityManager.isTouchExplorationEnabled is a cheap binder read;
     * [rendererCrashStrikes] is a pure read of two @Volatile fields and writes
     * nothing — see its kdoc, that purity exists FOR this call), so the
     * value-returning bridge method [AndroidBridge.setFloatMode] can call it
     * synchronously on the WebView's JS thread and explain a refusal in ONE
     * round trip instead of a second polling call. Nothing added here may write
     * shared state or touch a view.
     *
     * TalkBack: floating is a stated functional LIMITATION, not a mitigation. A
     * full-height IME window makes the IME's accessibility window bounds the
     * whole screen; explore-by-touch ordering and window navigation under that
     * are unverified and could quietly undercut the real P4.1 work, so we
     * decline rather than ship something we can't check. Re-evaluated live —
     * [touchExplorationStateListener] fires, and the next onStartInputView's
     * rebuild gate drops float.
     */
    private fun floatBlockReason(): String = when {
        rendererCrashStrikes() >= 3                                  -> "fallback"
        prefBool(prefs(), "force_fallback_keyboard", false)          -> "fallback"
        computeScreenReaderActive()                                  -> "screen_reader"
        else                                                         -> ""
    }

    /** The pref-plus-policy question ("should we be floating?"), as opposed to
     *  [floatActive] ("are we floating?"). Re-read on every show, which is what
     *  makes a Settings toggle / TalkBack switch-on / 3rd renderer crash /
     *  "use simple keyboard" all drop float at the next field focus. */
    private fun floatWanted(): Boolean =
        prefBool(prefs(), "float_mode", false) && floatBlockReason().isEmpty()

    /** float_preset is a STRING pref ("0"/"1"/"2") because SettingsActivity's
     *  carSelect() reads/writes String prefs; two prefs for one value would be
     *  worse than parsing here. */
    private fun loadFloatPrefs() {
        val p = prefs()
        // item10-x3: MUST go through prefStr(), not a raw p.getString() — a
        // Studio-exported profile that (pre-fix) declared float_preset as an
        // Int writes an Int into this key on import (SettingsActivity's F4b
        // guard only fires when the device already has a value; a fresh
        // install has none), and a raw getString() throws ClassCastException
        // on every entry into float mode thereafter. prefStr() swallows that
        // exact exception and falls back to the default like every other
        // string read in this file.
        floatPreset = (prefStr(p, "float_preset", "2").toIntOrNull() ?: 2).coerceIn(0, 2)
        // Position is persisted PER ORIENTATION: a spot that's comfortable in
        // portrait is not the same spot in landscape.
        val land = isLandscape()
        floatXFrac = p.getFloat(if (land) "float_x_land" else "float_x_port", 0.5f).coerceIn(0f, 1f)
        floatYFrac = p.getFloat(if (land) "float_y_land" else "float_y_port", 1.0f).coerceIn(0f, 1f)
        // Default 0.5/1.0 == centred at the bottom, i.e. exactly where the
        // docked keyboard already was: the first entry into float mode should
        // look like nothing moved except that a grab bar appeared.
    }

    /** Margins → fractions of free travel → prefs. Called once per drag gesture
     *  (on pointer up), never per move. */
    private fun saveFloatPos() {
        val c = rootContainer ?: return
        val lp = floatFrame?.layoutParams as? FrameLayout.LayoutParams ?: return
        val maxX = (c.width - lp.width).coerceAtLeast(0)
        val maxY = (c.height - lp.height).coerceAtLeast(0)
        floatXFrac = if (maxX > 0) (lp.leftMargin.toFloat() / maxX).coerceIn(0f, 1f) else 0.5f
        floatYFrac = if (maxY > 0) (lp.topMargin.toFloat() / maxY).coerceIn(0f, 1f) else 1.0f
        val land = isLandscape()
        prefs().edit()
            .putFloat(if (land) "float_x_land" else "float_x_port", floatXFrac)
            .putFloat(if (land) "float_y_land" else "float_y_port", floatYFrac)
            .apply()
    }

    private fun floatChromePx(): Int = (FLOAT_CHROME_DP * resources.displayMetrics.density).toInt()

    private fun floatUsableHeightPx(): Int =
        if (floatWindowPx > 0) floatWindowPx else resources.displayMetrics.heightPixels

    /**
     * (width, height) of [floatFrame] in px, aspect-locked to the portrait
     * canvas and clamped to fit the IME window.
     *
     * Reuses [portraitCanvasHeight] — the SAME ratio the docked path uses — so
     * there is no second height model to keep in sync.
     *
     * NEVER distort the aspect: keyboard.html's scalePortrait() is a single
     * uniform scalar, and both attachSwipeGesture's hit-testing and
     * recordTapCalibration assume `rect.width / KBW` is the only scale in play.
     * The height clamp therefore shrinks the WIDTH and re-derives, degrading to
     * "smaller than requested" rather than "clipped". That clamp is not
     * theoretical: with every optional row on and sugg_size 1.7 the ratio
     * reaches ~0.92, which overflows a 1080-tall landscape display at preset L.
     */
    private fun floatSizePx(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val shortest = minOf(dm.widthPixels, dm.heightPixels)
        // MUST be availableWidthPx(), not `rootContainer?.width ?: …`: on the
        // cold-start path the container is non-null but has never been laid out
        // (width == 0 — see deferFirstLayoutWidthFix's kdoc), so an elvis that
        // only guards null collapses maxW to 1 and builds a 1px-wide keyboard
        // for the whole first float session. availableWidthPx() is the existing
        // zero-checking helper the docked branch already uses, and it is the
        // same rule applyFloatPosition() and floatUsableHeightPx() encode.
        val maxW = availableWidthPx().coerceAtLeast(1)
        val maxH = floatUsableHeightPx().coerceAtLeast(1)
        val minW = (FLOAT_MIN_W_DP * dm.density).toInt().coerceAtMost(maxW)
        val chrome = floatChromePx()
        val ratio = portraitCanvasHeight() / 1637.0
        var w = (FLOAT_PRESETS[floatPreset.coerceIn(0, 2)] * shortest).toInt().coerceIn(minW, maxW)
        var h = (w * ratio).toInt() + chrome
        if (h > maxH) {                                   // height-bound: shrink w, keep aspect
            w = ((maxH - chrome) / ratio).toInt().coerceIn(minW, maxW)
            h = (w * ratio).toInt() + chrome
        }
        return w to h
    }

    /**
     * Grow the IME window to full display height while floating; restore
     * WRAP_CONTENT when docked.
     *
     * The IME window is MATCH_PARENT × WRAP_CONTENT, so its height is driven by
     * [rootContainer]'s explicit LayoutParams.height, clamped by the decor's
     * AT_MOST measure against the display frame. There is no getMaxHeight() on
     * InputMethodService (verified against android-34's stubs — only
     * getMaxWidth() exists), so we OVER-ASK and read the real value back in
     * [deferFloatWindowSettle].
     *
     * Deliberately not WindowInsets-derived: over-asking is safe (the window
     * manager clamps, and the settle corrects), whereas under-asking silently
     * loses drag reach at the top of the screen with no signal at all.
     *
     * Idempotent, and called from several places on purpose — including after
     * the build/reuse branch in [onStartInputView], which is the one place
     * guaranteed to run post-attach. That makes correctness independent of
     * whether setInputView() replaces the LayoutParams set in onCreateInputView.
     *
     * WHY the window stays full height for the whole float session instead of
     * hugging the keyboard: a hugging window would force a WindowManagerService
     * relayout IPC *per drag frame*, plus an insets recomputation and an
     * app-side inset dispatch each time. Constant window geometry makes a drag
     * a pure in-process child reposition — no IPC, no app-visible churn, no
     * chance of an inset storm reaching the focused app mid-drag. The price is
     * a full-screen translucent surface composited while floating (see
     * docs/PERF_BUDGETS.md).
     */
    private fun applyWindowGeometry() {
        val c = rootContainer ?: return
        val want = if (floatActive)
            (if (floatWindowPx > 0) floatWindowPx else resources.displayMetrics.heightPixels)
        else ViewGroup.LayoutParams.WRAP_CONTENT
        val lp = c.layoutParams ?: return
        if (lp.height != want) { lp.height = want; c.layoutParams = lp }   // width untouched
    }

    /**
     * Read back the height the window manager actually granted, after the next
     * layout pass. Modelled on [deferFirstLayoutWidthFix] — detaches FIRST and
     * unconditionally on every callback, then identity-guards — with one
     * deliberate divergence: it re-arms on a callback that carried nothing
     * usable (see RE-ARM below), because unlike the docked width fix it is the
     * only corrector on its path.
     *
     * RESIDUAL-ERROR POLICY: this is best-effort and may converge one
     * status-bar height short on some decors, and an OEM that hard-clamps IME
     * window height will simply settle smaller. That costs DRAG RANGE ONLY,
     * never correctness — the touchable region published by [onComputeInsets]
     * always comes from a live getLocationInWindow on the frame, never from
     * [floatWindowPx]. [relayoutFloat] re-derives on every subsequent show, so
     * any residual converges.
     *
     * RE-ARM, not self-destruct, on a *useless* callback. ViewRootImpl dispatches
     * onGlobalLayout whenever it recomputes global attributes, not only when a
     * real layout happened, so the first callback this sees can legitimately
     * carry `decorH <= 0` / `usable <= 0`. Detaching unconditionally in that case
     * would forfeit the only correction this path has. The re-arm is bounded
     * ([FLOAT_SETTLE_TRIES]) and identity-guarded, so it can neither loop nor
     * outlive the frame it was armed for; a callback that DID produce a usable
     * number still detaches for good, exactly as before.
     */
    private fun deferFloatWindowSettle() {
        val c = rootContainer ?: return
        val f = floatFrame ?: return
        c.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            private var tries = 0
            /** Keep listening for one more layout pass; give up after
             *  [FLOAT_SETTLE_TRIES] so a permanently-degenerate tree can never
             *  keep a listener attached. */
            private fun retry() {
                if (++tries >= FLOAT_SETTLE_TRIES) return
                runCatching { c.viewTreeObserver.addOnGlobalLayoutListener(this) }
            }
            override fun onGlobalLayout() {
                runCatching { c.viewTreeObserver.removeOnGlobalLayoutListener(this) }
                if (rootContainer !== c || floatFrame !== f || !floatActive) return
                val decorH = c.rootView.height
                if (decorH <= 0) { retry(); return }
                // Local array, not the shared insetsLoc: applyWindowGeometry()
                // below can provoke a traversal, and a future edit that reads
                // this after that call must not see clobbered values.
                val loc = IntArray(2)
                c.getLocationInWindow(loc)
                // Visible extent of the container inside the window — correct
                // whether the container overflows the top (loc[1] < 0, because
                // the IME window is bottom-anchored) or fits inside it.
                val visTop = maxOf(0, loc[1])
                val visBot = minOf(decorH, loc[1] + c.height)
                val usable = visBot - visTop
                if (usable <= 0) { retry(); return }
                if (usable != floatWindowPx) {
                    floatWindowPx = usable
                    applyWindowGeometry()
                    relayoutFloat()
                }
            }
        })
    }

    /** Position [floatFrame] from the persisted fractions of free travel. */
    private fun applyFloatPosition() {
        val c = rootContainer ?: return
        val f = floatFrame ?: return
        val lp = f.layoutParams as? FrameLayout.LayoutParams ?: return
        val contW = if (c.width > 0) c.width else resources.displayMetrics.widthPixels
        val contH = if (c.height > 0) c.height else floatUsableHeightPx()
        val maxX = (contW - lp.width).coerceAtLeast(0)
        val maxY = (contH - lp.height).coerceAtLeast(0)
        val nx = Math.round(floatXFrac * maxX).coerceIn(0, maxX)
        val ny = Math.round(floatYFrac * maxY).coerceIn(0, maxY)
        if (lp.leftMargin != nx || lp.topMargin != ny) {
            lp.leftMargin = nx; lp.topMargin = ny; f.requestLayout()
        }
    }

    /**
     * Build the floating frame + chrome bar + keyboard WebView into [c].
     *
     * The WebView tuple is ("port", null, opaque = false) — byte-identical to
     * the docked portrait build — so [obtainKeyboardWebView]'s warm-view reuse
     * still works across a float↔dock toggle in portrait, and no new HTML mode
     * is introduced (keyboard.html's mode-regex dispatch is never exercised by
     * this feature).
     *
     * Corner rounding + shadow come from the frame's own GradientDrawable, NOT
     * from CSS: keyboard.html's `body.dock{background:#070707}` already paints
     * the WebView's interior, and in float mode the WebView *is* the panel, so
     * that is exactly the wanted fill. If clipToOutline fails to clip a
     * hardware-layered WebView on some device the corners are square —
     * cosmetic only, no functional fallback needed. keyboard.html gets zero CSS
     * edits for this feature.
     */
    private fun buildFloatingPortrait(c: FrameLayout) {
        floatWindowPx = 0                                 // never size against the old orientation
        loadFloatPrefs()
        val (fw, fh) = floatSizePx()
        val chrome = floatChromePx()
        val dens = resources.displayMetrics.density
        val frame = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 16f * dens
                setColor(0xFF070707.toInt())              // matches keyboard.html body.dock
            }
            clipToOutline = true
            elevation = 8f * dens
            layoutParams = FrameLayout.LayoutParams(fw, fh, Gravity.TOP or Gravity.START)
        }
        val v = obtainKeyboardWebView("port", null, opaque = false)
        // The service fields are assigned only once the whole tree is attached,
        // and a partial build is unwound here rather than leaving an orphaned
        // WebView behind for the docked fallback to leak past.
        try {
            frame.addView(v, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, (fh - chrome).coerceAtLeast(1), Gravity.TOP)
                .apply { topMargin = chrome })
            val bar = FloatChromeView(this).apply {
                listener = floatListener
                setPresetLabel(floatPreset)
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, chrome, Gravity.TOP)
            }
            // Added after the WebView. They do not overlap (the WebView carries
            // topMargin = chrome), so this is ordering hygiene, not a z-fight —
            // which is also why a post-crash re-add at a different child index
            // is harmless.
            frame.addView(bar)
            c.addView(frame)
            mainView = v; floatFrame = frame; floatChrome = bar
        } catch (t: Throwable) {
            runCatching { c.removeView(frame) }
            runCatching { frame.removeAllViews() }
            runCatching { v.destroy() }
            throw t
        }
        applyFloatPosition()
    }

    private val floatListener = object : FloatChromeListener {
        /** Debug-metrics only: accumulated onDragBy handler cost this gesture. */
        private var dragCostNs = 0L
        private var dragMoves = 0
        private var dragBeganMs = 0L

        override fun onDragStart() {
            val lp = floatFrame?.layoutParams as? FrameLayout.LayoutParams ?: return
            dragVx = lp.leftMargin; dragVy = lp.topMargin
            if (BuildConfig.CLACKPAD_DEBUG_METRICS) {
                dragCostNs = 0L; dragMoves = 0
                dragBeganMs = android.os.SystemClock.elapsedRealtime()
            }
        }

        override fun onDragBy(dxPx: Int, dyPx: Int) {
            val t0 = if (BuildConfig.CLACKPAD_DEBUG_METRICS) System.nanoTime() else 0L
            val c = rootContainer ?: return
            val f = floatFrame ?: return
            val lp = f.layoutParams as? FrameLayout.LayoutParams ?: return
            // Accumulate UNCLAMPED so pushing into an edge and coming back out
            // doesn't lose travel; clamp only what we actually apply.
            dragVx += dxPx; dragVy += dyPx
            val nx = dragVx.coerceIn(0, (c.width - lp.width).coerceAtLeast(0))
            val ny = dragVy.coerceIn(0, (c.height - lp.height).coerceAtLeast(0))
            if (nx != lp.leftMargin || ny != lp.topMargin) {
                // Reposition by MARGIN + requestLayout, never setTranslationX/Y:
                // onComputeInsets is dispatched from performTraversals() AFTER
                // layout, so a change that goes through requestLayout() is
                // reflected in the same traversal. A translation is not
                // guaranteed to be — and the touchable region decides whether
                // keystrokes land at all.
                lp.leftMargin = nx; lp.topMargin = ny; f.requestLayout()
            }
            if (BuildConfig.CLACKPAD_DEBUG_METRICS) { dragCostNs += System.nanoTime() - t0; dragMoves++ }
        }

        override fun onDragEnd() {
            saveFloatPos()
            if (BuildConfig.CLACKPAD_DEBUG_METRICS) {
                clackMetric("float_drag", (android.os.SystemClock.elapsedRealtime() - dragBeganMs).toDouble())
                // Mean cost of one reposition, emitted ONCE per gesture rather
                // than per frame so the drag path never logs at 60Hz.
                if (dragMoves > 0) clackMetric("float_move", dragCostNs / dragMoves / 1_000_000.0)
            }
        }

        override fun onCyclePreset() = setFloatPreset((floatPreset + 1) % 3)
        /** Posted, not inline: setFloatMode(false) runs populateInputView(),
         *  whose removeAllViews() would detach THIS bar in the middle of its own
         *  touch dispatch. Same discipline the bridge methods use. */
        override fun onDock() { post("floatBar:onDock") { setFloatMode(false) } }
    }

    /**
     * Float sibling of [relayoutDockedHeight]: re-derive the frame size from
     * the current preset and settings, and re-clamp the position against it.
     *
     * Resize is genuinely free: only `.bbfit`'s width changes, so keyboard.html's
     * existing ResizeObserver(scalePortrait) reflows with NO buildPortrait(), no
     * applyConfig() and no page reload.
     */
    private fun relayoutFloat() {
        val f = floatFrame ?: return
        val v = mainView ?: return
        val t0 = if (BuildConfig.CLACKPAD_DEBUG_METRICS) android.os.SystemClock.elapsedRealtime() else 0L
        loadFloatPrefs()                                  // picks up a Settings-side preset change
        val (w, h) = floatSizePx()
        val chrome = floatChromePx()
        var changed = false
        (f.layoutParams as? FrameLayout.LayoutParams)?.let {
            if (it.width != w || it.height != h) { it.width = w; it.height = h; changed = true }
        }
        (v.layoutParams as? FrameLayout.LayoutParams)?.let {
            val vh = (h - chrome).coerceAtLeast(1)
            if (it.height != vh) { it.height = vh; changed = true }
        }
        floatChrome?.setPresetLabel(floatPreset)
        applyFloatPosition()                              // re-clamps against the new size
        if (changed) f.requestLayout()
        if (BuildConfig.CLACKPAD_DEBUG_METRICS) {
            clackMetric("float_relayout", (android.os.SystemClock.elapsedRealtime() - t0).toDouble())
        }
    }

    /** Persist float_mode and rebuild. The rebuild is a full [populateInputView]
     *  (same cost as a rotation), which is the accepted price of a mode change —
     *  exactly like keyboard.html's one-handed rail. */
    private fun setFloatMode(on: Boolean) {
        // FIX-CRASHES F9 — floatFailCount was reset ONLY inside the success
        // branch, which becomes unreachable the moment the pref is auto-written
        // false. Re-enabling Float in Settings then died on its very first
        // failure thereafter, silently and permanently. An explicit user
        // "turn it on" is exactly the signal the counter should yield to.
        if (on) floatFailCount = 0
        prefs().edit().putBoolean("float_mode", on).apply()
        val t0 = if (BuildConfig.CLACKPAD_DEBUG_METRICS) android.os.SystemClock.elapsedRealtime() else 0L
        populateInputView()
        applyWindowGeometry()
        if (BuildConfig.CLACKPAD_DEBUG_METRICS) {
            clackMetric(if (on) "float_show" else "float_dock",
                (android.os.SystemClock.elapsedRealtime() - t0).toDouble())
        }
    }

    /** Persist the size preset (a String pref — see [loadFloatPrefs]) and
     *  relayout. No-op unless we are actually floating. */
    private fun setFloatPreset(i: Int) {
        val n = i.coerceIn(0, 2)
        prefs().edit().putString("float_preset", n.toString()).apply()
        if (floatActive) relayoutFloat()
    }

    private fun canOverlay(): Boolean = Settings.canDrawOverlays(this)

    /**
     * In landscape with overlay permission, the visible keyboard is drawn in two
     * full-height overlay windows (see [showOverlay]); the IME's own input view is
     * just a 1px placeholder so the IME still counts as "shown" and keeps the
     * InputConnection alive. Otherwise we render a normal docked keyboard:
     * portrait ~30% height, or — if the overlay permission is missing — a docked
     * landscape fallback so something always appears.
     */
    override fun onCreateInputView(): View {
        coldStartBeganMs = if (BuildConfig.CLACKPAD_DEBUG_METRICS) android.os.SystemClock.elapsedRealtime() else 0L
        val c = FrameLayout(this)
        c.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rootContainer = c
        // WAVE E — re-derive the tools panel's geometry on every layout pass
        // of this (freshly built) container, not only right after
        // [activateNativeKeyboard] — a board view's height can change without
        // a full rebuild (one-handed toggle, symbol layer, colorway/cap-size
        // prefs, …), and [syncToolsPanelGeometry] is cheap/idempotent
        // (no-ops before either board view has a laid-out width) so it is
        // safe to call on every pass rather than tracking each cause.
        c.viewTreeObserver.addOnGlobalLayoutListener { syncToolsPanelGeometry() }
        attachWidthCorrection()
        // A previous fix padded this container by the system bars' bottom inset
        // to keep the last key row clear of the nav bar, on the theory that
        // targetSdk 35's edge-to-edge default reaches IME windows too. It
        // turned out to reserve that space on EVERY screen, not just ones
        // where the window was actually drawing behind the nav bar — an
        // IME's window has always positioned itself clear of the nav bar on
        // its own, edge-to-edge or not, so the padding was pure double
        // counting and left a dead strip below the keyboard everywhere.
        // Reverted; if the original overlap resurfaces on some device/OEM
        // skin, the real cause is more likely in the keyboard's own portrait
        // height calculation than a missing inset.
        // FIX-CRASHES F3d — the hard contract of this method is that it returns a
        // container, always. A throw escaping here is an uncaught exception on the
        // main looper during IME window creation, i.e. the keyboard simply never
        // appears and the process may die.
        runCatching { populateInputView() }.onFailure {
            android.util.Log.e("Clackpad", "populateInputView failed during onCreateInputView", it)
            runCatching { activateFallbackKeyboard("create_input_view_failed") }
                .onFailure { e -> android.util.Log.e("Clackpad", "fallback keyboard also failed", e) }
        }
        // POST-MORTEM P3 — and the contract is stronger than "returns a container":
        // it returns a container the user can TYPE ON. This line replaces the old
        // concession that "if even that fails, an empty container still beats
        // taking the process down, because onStartInputView re-enters
        // populateInputView() at the next field focus and can heal" — which quietly
        // assumed the user could produce another field focus, and they cannot,
        // because focusing a field is what shows the keyboard they no longer have.
        // An empty input view is the "nothing at all" state; it never ships again.
        if (c.childCount == 0) installLastResortKeyboard(c)
        return c
    }

    /**
     * Fill the input-view container based on the *current* orientation. Called
     * on creation, on every [onStartInputView], and on rotation — so the keyboard
     * shows correctly no matter which orientation it was first created in.
     *
     * Landscape + overlay permission: a 1px placeholder (the visible keyboard is
     * drawn in the two overlay windows). Otherwise a docked WebView — full-height
     * landscape fallback, or ~40% in portrait.
     */
    private fun populateInputView() {
        val c = rootContainer ?: return
        // P1.1 / FIX-CRASHES F5 — after 3 renderer-process crashes CLUSTERED
        // WITHIN [RENDERER_CRASH_WINDOW_MS], stop trying to rebuild the WebView
        // keyboard at all (rotation, refocus, the fallback view's own "restart"
        // banner…) and show the pure-Kotlin fallback instead. This is a burst
        // detector, NOT a lifetime latch: once the burst ages out, the next entry
        // here rebuilds the real keyboard, in this same IME instance and without
        // waiting for the OS to relaunch the process. [rendererCrashStrikes] is
        // what ages it; the call below just clears the stale count and logs the
        // retry (it is main-thread-only — see its kdoc).
        ageOutRendererCrashStrikes()
        // HEALTH-RECOVERY H4b — the Settings health card's "Reset keyboard" button
        // asks for the real keyboard back. The crash burst it has to clear lives in
        // THIS process's memory, so a pref is the only channel Settings has; this
        // consumes it. Placed above the cap check so the reset is honoured on the
        // very next field focus rather than one focus later.
        consumeKeyboardResetRequest()
        if (rendererCrashStrikes() >= 3) {
            activateFallbackKeyboard("renderer_crashed_3x")
            return
        }
        // Settings → Advanced → "Use simple keyboard": skip the WebView entirely
        // and always show the pure-Kotlin recovery keyboard.
        if (prefBool(prefs(), "force_fallback_keyboard", false)) {
            activateFallbackKeyboard("manual_setting")
            return
        }
        // Settings → Advanced → "Native keyboard": the pure-Kotlin/Canvas typing
        // surface, on by default since Wave F. Checked AFTER the two lifeboat
        // gates above (a crashed renderer or an explicit "use simple keyboard"
        // must still land on the simplest possible surface) and BEFORE any
        // WebView is built, so with the pref on nothing here ever creates one.
        if (KbConfig.nativeKeyboardWanted(prefs())) {
            activateNativeKeyboard()
            return
        }
        usingFallback = false
        usingNative = false
        nativeView = null
        nativeLandscapeView = null
        // round-10/item13-14 — see the matching reset in
        // [activateFallbackKeyboard]: the WebView engine has no numeric
        // keypad of its own either, so this must drop the same two fields.
        nativeNumericView = null
        usingNumericKeypad = false
        nativeNumpadView = null
        usingPaymentKeypad = false
        // Destroy the outgoing WebView (live JS + a live bridge holding a
        // reference to this service) instead of leaking one per rotation/re-dock.
        // Adopted from the parallel line of work at merge time — this path
        // rebuilds on every rotation and re-dock and had no teardown, so each
        // one stranded a full WebView. removeAllViews() below only DETACHES;
        // it does not destroy, and a detached WebView keeps running JS.
        // FIX-CRASHES F7 — retireWebView() detaches BEFORE destroy(); this site
        // used to destroy() while still attached and only then removeAllViews().
        retireWebView(mainView)
        mainView = null
        lastPushedCfg = null
        c.removeAllViews()
        // P8 — c.removeAllViews() just detached whatever the float frame was;
        // drop the stale references BEFORE anything can read them (notably
        // onComputeInsets, which must never publish a region for a dead frame).
        floatActive = false
        floatFrame = null
        floatChrome = null
        // P3.1 — width for the height-ratio math: the container's real laid-out
        // width once known, DisplayMetrics only as the first-build guess before
        // that (see availableWidthPx doc comment for the split-screen/freeform
        // investigation behind this).
        val w = availableWidthPx()
        // P8 — floating keyboard: the vertical (portrait) canvas in a small,
        // draggable frame, in BOTH orientations. Built first because it replaces
        // the docked branches entirely; any failure falls straight through to
        // them, so the user always gets a keyboard.
        if (floatWanted()) {
            val t0 = if (BuildConfig.CLACKPAD_DEBUG_METRICS) android.os.SystemClock.elapsedRealtime() else 0L
            val ok = runCatching { buildFloatingPortrait(c) }.isSuccess && floatFrame != null
            if (ok) {
                floatActive = true
                floatFailCount = 0
                if (BuildConfig.CLACKPAD_DEBUG_METRICS) {
                    clackMetric("float_build", (android.os.SystemClock.elapsedRealtime() - t0).toDouble())
                }
            } else {
                // Self-heal: three consecutive failed float builds turn the pref
                // off, so a user who can't see why their keyboard keeps flashing
                // ends up back on the known-good docked path without a support
                // round-trip.
                android.util.Log.w("Clackpad", "Floating keyboard build failed; falling back to docked")
                floatFrame = null
                floatChrome = null
                c.removeAllViews()
                if (++floatFailCount >= 3) {
                    // HEALTH-RECOVERY H4b — `float_auto_disabled` marks this as OUR
                    // doing, not the user's. It is the only thing that lets the
                    // health card's "Reset keyboard" put Float back afterwards
                    // without also switching it on for someone who never used it.
                    prefs().edit()
                        .putBoolean("float_mode", false)
                        .putBoolean("float_auto_disabled", true)
                        .apply()
                    recordKeyboardHealth("float_build_failed")
                }
            }
        }
        if (!floatActive) {
            // The float branch above has always been exception-guarded; this one
            // was not, so a WebView that fails to construct (provider mid-update,
            // OEM WebView disabled, OOM on a rebuild) propagated out of
            // onCreateInputView()/onConfigurationChanged() — killing the IME, or
            // leaving an empty container with mainView still null and no keyboard
            // on screen. Config changes (a Bluetooth keyboard connecting or
            // disconnecting is one) run this rebuild, so the guard belongs here:
            // never return an empty input view — drop to the pure-Kotlin lifeboat,
            // which is the same contract the renderer-crash path already honours.
            val built = runCatching {
                if (isLandscape()) {
                    // Landscape: docked split keyboard (two thumb halves + centre trackpad).
                    // The 3200-wide canvas is scaled to the view width; height follows the
                    // same proportion (LANDPORT_CANVAS_H, kept in sync with keyboard.html
                    // buildLandPort()). No overlay permission required — always docked.
                    // FIX-CRASHES F11 — NO height floor here, deliberately. The
                    // renderer draws the landscape board at exactly
                    // width*LANDPORT_CANVAS_H/3200 (keyboard.html scaleLandPort),
                    // and this container is OPAQUE, so any pixel of container the
                    // board does not cover is a visible dead band under the keys.
                    // An earlier revision of this fix copied landParams()'s
                    // .coerceAtLeast(180); that floor is correct THERE because the
                    // overlay window is PixelFormat.TRANSLUCENT (spare height is
                    // invisible) and sized from the full display, but here it bit
                    // for every docked width below 180*3200/390 = 1477px — i.e.
                    // every phone in landscape — and painted the black bar this
                    // very commit exists to remove. The real hazard a floor was
                    // reaching for is a NON-POSITIVE height (a device that reports
                    // no width at all); that is logged and then healed by
                    // deferFirstLayoutWidthFix() below, which re-derives the height
                    // from the container's real width on the first layout pass.
                    val h = dockedHeightPx(w, landscape = true)
                    if (h <= 0) android.util.Log.w("Clackpad",
                        "landscape docked height $h from width $w; first layout pass will correct it")
                    mainView = obtainKeyboardWebView("landport", null, opaque = true)
                    c.addView(mainView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
                } else {
                    // Portrait: the keyboard is a 1637-wide canvas scaled to the view
                    // width; its height grows with the fret/chin settings (see
                    // portraitCanvasHeight, kept in sync with keyboard.html computeLayout).
                    val h = dockedHeightPx(w, landscape = false)
                    // Transparent so the immersive suggestion strip can fade to reveal the
                    // app/wallpaper behind it (the keys get their own opaque backdrop in CSS).
                    mainView = obtainKeyboardWebView("port", null, opaque = false)
                    c.addView(mainView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
                }
            }
            if (built.isFailure || mainView == null) {
                android.util.Log.e("Clackpad", "Docked keyboard WebView build failed", built.exceptionOrNull())
                // Deliberately does NOT stamp builtLandscape/builtFloat, so the next
                // onStartInputView() re-enters populateInputView() and retries the
                // WebView — a transient failure heals itself on the next focus.
                activateFallbackKeyboard("webview_build_failed")
                return
            }
        }
        // HEALTH-RECOVERY H1 — a real WebView keyboard was built and attached, so
        // start the clock on it proving that it actually DREW something. Placed
        // ahead of the guarded tail below on purpose: if that tail throws, that is
        // precisely when the watchdog matters most, so it must already be armed.
        // armReadyWatchdog() only touches the handler, so it cannot itself be the
        // thing that fails.
        //
        // Never armed on the fallback path — activateFallbackKeyboard() returns
        // before reaching this line, and cancels any probe already in flight.
        if (!usingFallback && mainView != null) armReadyWatchdog()
        // P8 — CRITICAL: deferFirstLayoutWidthFix() derives mainView's height
        // from the CONTAINER's width, which in float mode is the whole screen —
        // it would clobber the float height on the first layout pass. The float
        // path gets its own one-shot settle instead.
        // FIX-CRASHES F3c — everything from here to the end of this function runs
        // AFTER the keyboard WebView is built and attached, i.e. the user already
        // has something typeable. b89ee0c's runCatching closes at the
        // built.isFailure check above, so all of this was still bare inside
        // onConfigurationChanged(). Guard it, but deliberately do NOT drop to the
        // fallback: tearing down a working keyboard because a post-build nicety
        // (window geometry, an AI capability probe) failed would be a downgrade,
        // not a recovery. Record it and let the health ledger explain it.
        runCatching {
        if (floatActive) deferFloatWindowSettle() else deferFirstLayoutWidthFix()
        builtLandscape = isLandscape()
        builtFloat = floatActive
        // P8 — grow/restore the IME window height to match the mode we just built.
        applyWindowGeometry()
        // P8 — CONFIG MUST BE PUSHED HERE, not left to makeKeyboardWebView's
        // onPageFinished. A rebuild does not imply a page load: P1.3's
        // obtainKeyboardWebView can adopt a PRE-WARMED WebView whose page already
        // finished loading (prewarmWebView loadUrl()s immediately, and the float
        // build's ("port", null, opaque=false) tuple matches the spare exactly),
        // in which case onPageFinished has ALREADY fired — with a configJson built
        // before floatActive was known. The keyboard would then run with
        // CFG.floatMode disagreeing with reality, which silently defeats
        // computeLayout()'s `!CFG.floatMode` one-handed suppression (keyboard.html
        // calls that "mandatory, not a nicety") and inverts the Float tab's
        // toggle. Pushing unconditionally makes the config authoritative and
        // removes the dependence on an unsequenced page-load callback: on a
        // genuinely fresh page this is a silent no-op (`typeof
        // applyConfig==='function'&&`) and onPageFinished — which rebuilds the
        // JSON at fire time, so it sees the same floatActive — still covers it.
        pushConfig()
        // Phase 5: resolve on-device AI support in the background; when it lands,
        // re-push config so the keyboard reveals its AI surfaces (no stub UI until then).
        AiEngine.get(this).checkSupport { ok ->
            if (ok) handler.post {
                runCatching { pushConfig() }
                    .onFailure { android.util.Log.e("Clackpad", "AI-support config re-push failed", it) }
            }
        }
        }.onFailure {
            android.util.Log.e("Clackpad", "populateInputView tail failed after a successful build", it)
            recordKeyboardHealth("populate_tail_failed")
        }
    }

    /** The action the focused field declares, as a JS token for the contextual
     *  Enter-key icon (search/send/go/done/next/prev, or return for newline). */
    private fun fieldActionName(ei: EditorInfo?): String {
        val imeOptions = ei?.imeOptions ?: 0
        val inputType = ei?.inputType ?: 0
        val actionId = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val multiLine =
            (inputType and android.text.InputType.TYPE_MASK_CLASS) == android.text.InputType.TYPE_CLASS_TEXT &&
            (inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        // Kept in lock-step with pressEnter()'s priority: Search/Go win over the bare
        // multi-line flag so the glyph never promises an action that Enter won't take.
        if (!noEnterAction && actionId == EditorInfo.IME_ACTION_SEARCH) return "search"
        if (!noEnterAction && actionId == EditorInfo.IME_ACTION_GO) return "go"
        if (multiLine || noEnterAction) return "return"
        return when (actionId) {
            EditorInfo.IME_ACTION_SEARCH   -> "search"
            EditorInfo.IME_ACTION_SEND     -> "send"
            EditorInfo.IME_ACTION_GO       -> "go"
            EditorInfo.IME_ACTION_DONE     -> "done"
            EditorInfo.IME_ACTION_NEXT     -> "next"
            EditorInfo.IME_ACTION_PREVIOUS -> "prev"
            else -> "return"
        }
    }

    /**
     * P2.1 — core privacy gate. True when the focused field is a password
     * field (text or numeric variation), the host app asked for no
     * personalized learning (Chrome incognito / Firefox private browsing set
     * [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING]), or the host app is on
     * the user's "force incognito" list (P2.4). Same inputType/imeOptions
     * bit-masking style as [fieldActionName].
     */
    private fun computePrivateMode(info: EditorInfo?): Boolean {
        val inputType = info?.inputType ?: 0
        val imeOptions = info?.imeOptions ?: 0
        val cls = inputType and android.text.InputType.TYPE_MASK_CLASS
        val variation = inputType and android.text.InputType.TYPE_MASK_VARIATION
        val isTextPassword = cls == android.text.InputType.TYPE_CLASS_TEXT && (
            variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        val isNumberPassword = cls == android.text.InputType.TYPE_CLASS_NUMBER &&
            variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val noPersonalizedLearning = (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        val forcedIncognitoApp = AppPrivacyRules.isForceIncognitoApp(this, info?.packageName ?: "")
        return isTextPassword || isNumberPassword || noPersonalizedLearning || forcedIncognitoApp
    }

    /**
     * True for fields where nothing may be learned from what the user types.
     * Gates Your Vernacular (6e).
     *
     * MERGE NOTE (§12): deliberately the UNION of 6e's original predicate and
     * P2.1's [computePrivateMode]. The two parallel lines of work each caught a
     * case the other missed. 6e checked [android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS]
     * but NOT [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING] — the flag Chrome and
     * Firefox set on incognito/private tabs — and not the user's P2.4
     * force-incognito app list, so vernacular was learning from incognito
     * browsing and from apps the user had explicitly marked incognito. P2.1
     * checked both of those but not NO_SUGGESTIONS.
     *
     * Delegating to [computePrivateMode] rather than re-listing its predicates
     * keeps ONE source of truth for "this field is private": any predicate added
     * there in future is automatically honoured by vernacular too, which is the
     * property that stops these two from drifting apart again.
     */
    private fun isSensitiveField(ei: EditorInfo?): Boolean {
        val noSugg = ((ei?.inputType ?: 0) and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
        return noSugg || computePrivateMode(ei)
    }

    /**
     * item5-x1 — the ACTUAL learning gate: private (see [isSensitiveField])
     * OR the user explicitly said "Never learn from this app" for this
     * field's package (Settings ▸ Privacy ▸ per-app rules,
     * `AppPrivacyRule.neverLearn`). [AppPrivacyRules.isNeverLearnApp] has
     * existed since P2.4 but, before this, had ZERO callers anywhere in main
     * sources — Settings' own hint ("never learn from what you type there")
     * and a comment on [buildPrivacy] both asserted this wiring already
     * existed; neither was true.
     *
     * Deliberately NOT folded into [computePrivateMode]: that would also
     * disable clipboard capture, AI context and voice dictation for an app
     * the user only asked to stop LEARNING from — a behaviour change nobody
     * requested. [isSensitiveField] itself is intentionally left unchanged
     * so the "one source of truth for private" invariant documented on it
     * still holds for every `currentPrivateMode` consumer; this is a widened
     * predicate used ONLY at vernacular's two learning-gate call sites
     * (`setFieldSensitive` below, and the native vernacular store's `bind`
     * once that lands — see docs/ARCHITECTURE_NOTES.md §13.7).
     */
    private fun isNeverLearnField(ei: EditorInfo?): Boolean =
        isSensitiveField(ei) || AppPrivacyRules.isNeverLearnApp(this, ei?.packageName ?: "")

    /**
     * Round 22 fix-up — [isNeverLearnField] for the one reason that is only a request about SUGGESTIONS: the app set
     * [android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS] and neither [computePrivateMode] (password, incognito, a
     * force-incognito app) nor the user's per-app "never learn" rule applies. The flag is what a launcher's search box, a
     * username or a code box sets; it says "show no word suggestions here", not "this is a secret", so the keyboard keeps
     * nothing and looks nothing up there but still spells a contraction (`im` -> `I’m`). Called once per field start
     * (the per-app rule parses JSON).
     */
    private fun isNoSuggestionsOnlyField(ei: EditorInfo?): Boolean {
        val noSugg = ((ei?.inputType ?: 0) and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
        return noSugg && !computePrivateMode(ei) && !AppPrivacyRules.isNeverLearnApp(this, ei?.packageName ?: "")
    }

    /** Push the focused field's action to JS so the Enter key shows the right glyph. */
    private fun pushFieldAction(info: EditorInfo?) {
        val fa = fieldActionName(info)
        currentFieldAction = fa
        runCatching {
            mainView?.evaluateJavascript("typeof setFieldAction==='function'&&setFieldAction('$fa')", null)
        }
    }

    /** True for any password-variation text/number field, so the suggestion row
     *  can offer "Generate Strong Password?" instead of normal word suggestions. */
    private fun isPasswordField(ei: EditorInfo?): Boolean {
        val inputType = ei?.inputType ?: return false
        val cls = inputType and android.text.InputType.TYPE_MASK_CLASS
        val variation = inputType and android.text.InputType.TYPE_MASK_VARIATION
        if (cls == android.text.InputType.TYPE_CLASS_TEXT) {
            return variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        }
        if (cls == android.text.InputType.TYPE_CLASS_NUMBER) {
            return variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        return false
    }

    /** Push whether the focused field is a password field to JS. */
    private fun pushPasswordField(info: EditorInfo?) {
        val isPw = isPasswordField(info)
        runCatching {
            mainView?.evaluateJavascript("typeof setPasswordField==='function'&&setPasswordField($isPw)", null)
        }
    }

    // ── Local on-device model routing (two runtimes, one active at a time) ──
    // SettingsActivity enforces "one local model at a time" at download time
    // (deletes the other format's file before writing a new one — see its
    // downloadModel()), so at most one of LocalModelAi/LocalGgufAi is ever
    // `enabled` here. These three helpers are the AndroidBridge call sites'
    // single dispatch point, so aiSupported/aiRewrite/aiComplete never have
    // to know about two runtimes themselves.

    private fun localModelEnabled(p: android.content.SharedPreferences): Boolean =
        LocalModelAi.enabled(this, p) || LocalGgufAi.enabled(this, p)

    private fun localModelRewrite(text: String, tone: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        if (LocalGgufAi.isDownloaded(this)) LocalGgufAi.rewrite(this, text, tone, onResult, onError)
        else LocalModelAi.rewrite(this, text, tone, onResult, onError)
    }

    private fun localModelComplete(context: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        if (LocalGgufAi.isDownloaded(this)) LocalGgufAi.complete(this, context, onResult, onError)
        else LocalModelAi.complete(this, context, onResult, onError)
    }

    // ── Voice dictation (SpeechRecognizer, on-device when the device supports it) ──
    private var speech: android.speech.SpeechRecognizer? = null
    @Volatile private var listening = false

    private fun hasMic() = androidx.core.content.ContextCompat.checkSelfPermission(
        this, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** [android.speech.RecognitionListener.onError] code → user-facing Toast
     *  text, or null for the two codes that mean "no speech heard" rather than
     *  an actual failure (those stay silent, matching the pre-existing —
     *  correct — behavior for a normal timeout). `internal` so
     *  [HorizKeebServiceVoiceTest] can pin the mapping directly. */
    internal fun voiceErrorToast(error: Int): String? = when (error) {
        android.speech.SpeechRecognizer.ERROR_NO_MATCH,
        android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
        android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "Turn on the microphone for voice typing in Clackpad Config → Voice."
        android.speech.SpeechRecognizer.ERROR_NETWORK,
        android.speech.SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "Voice typing needs a network connection."
        android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            "Voice recognizer is busy — try again."
        android.speech.SpeechRecognizer.ERROR_AUDIO ->
            "Couldn’t access the microphone."
        else -> "Voice recognition failed — try again."
    }

    private fun toggleVoice() {
        if (listening) { stopVoice(); return }
        beginVoice()
    }

    /** Starts listening if not already — the actual start logic, shared by the
     *  tap-to-toggle path above and the press-and-hold path (holdVoiceStart). */
    private fun beginVoice() {
        if (listening) return
        if (!hasMic()) {
            // R5 items 7/8 — a Service can't call requestPermissions() itself, so
            // this launches the transparent VoicePermissionActivity trampoline to
            // put the real OS permission dialog on screen. No retry callback: the
            // dialog is modal over the keyboard, so the next tap/hold (once it's
            // dismissed) naturally re-enters beginVoice() with hasMic() now true.
            runCatching {
                startActivity(
                    Intent(this, VoicePermissionActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            pushVoiceState("error")
            return
        }
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Voice recognition isn’t available on this device.", Toast.LENGTH_SHORT).show()
            pushVoiceState("error")
            return
        }
        runCatching {
            speech?.destroy()
            val onDevice = Build.VERSION.SDK_INT >= 31 &&
                android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
            speech = if (onDevice) {
                android.speech.SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            } else {
                android.speech.SpeechRecognizer.createSpeechRecognizer(this)
            }.apply {
                setRecognitionListener(voiceListener)
            }
            val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, java.util.Locale.getDefault())
                putExtra("android.speech.extra.PREFER_OFFLINE", true)
            }
            speech?.startListening(intent)
            listening = true
            pushVoiceState("on")
            doVibrate("action")
        }.onFailure { pushVoiceState("error") }
    }

    /** Ends the current listening session — called on manual stop (tap toggle /
     *  hold-release) AND every automatic end (recognizer got a result, hit
     *  silence, or errored), so the stop haptic below fires exactly once per
     *  real session end regardless of what triggered it. */
    private fun stopVoice() {
        if (!listening) return
        listening = false
        runCatching { speech?.stopListening() }
        runCatching { speech?.destroy() }; speech = null
        pushVoiceState("off")
        doVibrate("suggest")
    }

    private fun commitVoiceText(text: String) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(1, 0)?.toString() ?: ""
        val prefix = if (before.isNotEmpty() && !before.endsWith(" ") && !before.endsWith("\n")) " " else ""
        ic.commitText(prefix + text, 1)
        // P8.1 — dictation THROUGH this keyboard is authored by it. (keyboard.html's
        // typedBuffer misses this path entirely, which is one of the reasons the
        // ledger is a fresh Kotlin-side store rather than a re-use of typedBuffer.)
        // Note startVoice() is already refused while currentPrivateMode is set, so
        // this can only ever run in a non-private field; noteAuthored re-checks anyway.
        noteAuthored(prefix + text)
    }

    private val voiceListener = object : android.speech.RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rms: Float) { pushVoiceRms(rms) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        // R5 item 7 secondary gap — this used to just stopVoice() unconditionally,
        // so ANY failure (no network, recognizer busy, no mic audio, insufficient
        // permission mid-session, ...) silently dropped back to the idle "Tap the
        // mic to speak" text with zero explanation, identical-looking to a normal
        // stop. ERROR_NO_MATCH/ERROR_SPEECH_TIMEOUT stay silent (no speech heard —
        // expected, not a failure); every other code now surfaces a specific Toast
        // and persists "error" state (stopVoice() below always ends in "off", so
        // "error" is pushed AFTER it to win).
        override fun onError(error: Int) {
            stopVoice()
            voiceErrorToast(error)?.let {
                pushVoiceState("error")
                Toast.makeText(this@HorizKeebService, it, Toast.LENGTH_SHORT).show()
            }
        }
        override fun onPartialResults(bundle: Bundle?) {
            val t = bundle?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
            pushVoicePartial(t)
        }
        override fun onResults(bundle: Bundle?) {
            val t = bundle?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) commitVoiceText(t)
            stopVoice()
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private var lastPushedCfg: String? = null

    /** Re-apply the current config JSON to the docked keyboard (e.g. after AI
     *  check). Skipped when identical to the last push: applyConfig triggers a
     *  full DOM rebuild in JS, and rebuilding on every input restart dropped
     *  in-flight touches and repainted the strip mid-word. */
    private fun pushConfig() {
        val v = mainView ?: return
        // FIX-CRASHES F3a — buildConfigJson() used to sit OUTSIDE the runCatching
        // below, so a single wrong-typed pref threw straight out of pushConfig()
        // and therefore out of populateInputView() → onConfigurationChanged().
        val cfg = runCatching { buildConfigJson() }
            .onFailure {
                android.util.Log.e("Clackpad", "buildConfigJson failed", it)
                recordKeyboardHealth("config_build_failed")
            }
            .getOrNull() ?: return
        if (cfg == lastPushedCfg) return
        lastPushedCfg = cfg
        runCatching {
            // applyConfig() rebuilds the keyboard, which re-creates the Enter key from
            // curFieldAction — so re-assert the field's action right after, in the same
            // batch, to keep the contextual Enter glyph correct across restyles.
            v.evaluateJavascript(
                "typeof applyConfig==='function'&&applyConfig($cfg);" +
                    "typeof setFieldAction==='function'&&setFieldAction('$currentFieldAction')", null)
        }
    }

    /**
     * Resize the docked portrait WebView to the current keyboard height. Settings
     * that change the canvas height (rails, chin, extra rows, trackpad spacing) move
     * portraitCanvasHeight(); without this the reused container would clip or leave a
     * gap after such a change. No-op in landscape (fixed-proportion canvas).
     */
    /**
     * The width the keyboard is actually being drawn at.
     *
     * NOT [android.util.DisplayMetrics.widthPixels]: for a Service that reports
     * the whole display, while the IME window is only as wide as the window it
     * belongs to. In split-screen, freeform/desktop windowing and on an unfolded
     * foldable running a narrow app, the two differ a lot — and since every key
     * height here is derived from the width (the canvas has a fixed 1637:H aspect),
     * using the display width sized the container far taller than the keyboard the
     * WebView actually rendered at MATCH_PARENT. The result was a correctly-drawn
     * but small keyboard stranded at the top of a big empty container.
     *
     * rootContainer.width is 0 until the first layout pass, so the display metric
     * stays as the initial estimate; [attachWidthCorrection] fixes it up as soon
     * as a real measurement exists.
     */
    private fun renderWidthPx(): Int {
        val w = rootContainer?.width ?: 0
        return if (w > 0) w else resources.displayMetrics.widthPixels
    }

    /**
     * Re-derive the docked view's height whenever the container's width changes.
     * Covers the first layout pass (where [renderWidthPx] could only guess) plus
     * every later window resize that doesn't go through onStartInputView —
     * dragging a split-screen divider, unfolding, entering freeform.
     */
    private fun attachWidthCorrection() {
        val c = rootContainer ?: return
        c.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or_, _ ->
            if ((r - l) != (or_ - ol)) handler.post {
                runCatching { relayoutDockedHeight() }
                    .onFailure { e -> android.util.Log.e("Clackpad", "docked height relayout failed", e) }
            }
        }
    }

    /**
     * FIX-CRASHES F11 — the docked keyboard's height for a given width, as pure
     * arithmetic so the two canvas ratios are testable without a device.
     * Landscape is the fixed 3200:[LANDPORT_CANVAS_H] canvas; portrait's height
     * grows with the fret/chin settings via [portraitCanvasHeight].
     */
    private fun dockedHeightPx(widthPx: Int, landscape: Boolean): Int =
        if (landscape) (widthPx * LANDPORT_CANVAS_H / 3200.0).toInt()
        else (widthPx * portraitCanvasHeight() / 1637.0).toInt()

    /**
     * FIX-CRASHES F11 — was `relayoutPortraitHeight`, which bailed outright in
     * landscape, so [attachWidthCorrection]'s width-change listener could never
     * heal a docked LANDSCAPE height (split-screen divider drag, a 180° flip).
     *
     * Explicitly NOT a fix for the reported landscape vanish, and must not be
     * described as one: on rotation the framework recreates the input view before
     * populateInputView() runs, so rootContainer.width is 0 and availableWidthPx()
     * correctly falls back to post-rotation DisplayMetrics. This is defence for
     * the resize paths that rotation does not go through.
     */
    private fun relayoutDockedHeight() {
        // P8 — MUST precede the isLandscape() branch: the floating keyboard uses
        // the portrait canvas in landscape too, so a landscape short-circuit
        // would skip its relayout entirely.
        if (floatActive) { relayoutFloat(); return }
        val v = mainView ?: return
        // P3.1 — same real-width preference as populateInputView (see
        // availableWidthPx); the container is already showing by the time this is
        // called (a reused view, not a first build), so this always reads the real
        // laid-out width with no deferral needed.
        val landscape = isLandscape()
        // No landscape floor — see the note in populateInputView(): this view is
        // opaque and the board's height is a fixed ratio of its width, so forcing
        // a taller container just paints a dead band under the keys.
        val h = dockedHeightPx(availableWidthPx(), landscape)
        if (h <= 0) return
        val lp = v.layoutParams
        if (lp != null && lp.height != h) { lp.height = h; v.layoutParams = lp }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // POST-MORTEM P1 — the black box arms here: from now until a clean
        // teardown, this process is on the record as having the keyboard on
        // screen. If it is killed instead (low memory, a native crash in the
        // renderer, an ANR), the stamp outlives it and the NEXT process start
        // turns that death into a health record the user can read — the one class
        // of failure that could never write anything for itself, because there is
        // no code running afterwards to write it.
        //
        // One small synchronous write per IME process (see markKeyboardOnScreen's
        // in-memory latch), not one per field focus, and to its own three-key
        // prefs file rather than clackpad_prefs. Never throws.
        KeyboardPostMortem.markKeyboardOnScreen(this)
        // A fresh field means whatever inline-autofill chips were showing for
        // the PREVIOUS field no longer apply — a new onCreateInlineSuggestionsRequest/
        // onInlineSuggestionsResponse round trip for this field will repopulate
        // the strip if this field also gets an offer.
        clearInlineSuggestions()
        // round-5/item5 — likewise for the definition sheet: it is showing a
        // word from the field being left, and a lookup that no longer matches
        // anything on screen is exactly the "stuck overlay" class of bug.
        closeDefineSheet()
        // A fresh field focus means the user is back to typing — any earlier
        // manual collapse no longer applies.
        userCollapsedKeyboard = false
        // P8.1 — FIRST, and specifically BEFORE currentPrivateMode is recomputed
        // below. Anything still pending belongs to the field we are leaving, and
        // currentPrivateMode is sticky (nothing resets it on unfocus), so at this
        // instant it still describes THAT field — which is the privacy state a
        // pending capture must be judged against. Recompute first and a deletion
        // made in an ordinary field would be judged by the incoming field's
        // policy: silently dropped when tapping into a password box, and (far
        // worse in principle, though pushRecoveryLocked re-checks and would still
        // refuse) judged permissive when leaving one. Then drop the ledger: a new
        // or restarted field means we no longer know what precedes the caret.
        // NOTE this is a pure clear, not a leave-capture — the leave capture
        // belongs to onFinishInput/onFinishInputView(true), which have already run
        // by now in every real field-switch and app-switch.
        clearAuthored()
        // P8.1 — pick up a Settings change to `recovery_window`. Field focus is
        // where every other setting in this service lands too (there is no
        // OnSharedPreferenceChangeListener anywhere in this file).
        refreshRecoveryTtl()
        // Number/phone fields stay on the normal QWERTY — its alt-glyph layer
        // already carries the digits, which the user prefers over the old squished
        // T9-style numpad. (Numpad removed; the layout never auto-switches.)
        currentInputMode = "letters"
        // 6a — code-aware: code mode is now purely contextual (auto-on in known
        // IDE/terminal apps); there's no manual toggle.
        val pkg = info?.packageName ?: ""
        currentCodeMode = isCodeApp(pkg)
        currentPkg = pkg.lowercase()
        // Native adaptive-row preset (see [currentAdaptiveMode]'s own doc) —
        // recomputed here so it is ready before either the rebuild or reuse
        // branch below pushes it into the native view.
        currentAdaptiveMode = computeAdaptiveInputMode(info?.inputType ?: 0, currentCodeMode)
        // Payment keypad (Settings > Numpad): decided here, once per field, from the scope setting, the app and the field's hint/label.
        currentPaymentKeypad = info != null && !Containment.isDisabled(Containment.Feature.NUMPAD) && NumpadPolicy.wantsPaymentKeypad(
            NumpadOptions.scope(prefs()), info.inputType, info.packageName, info.hintText, info.label, isLandscape())
        // P2.1 — recompute the privacy gate on every field focus change.
        currentPrivateMode = computePrivateMode(info)
        noteProofreadField(info)
        // item5-x1 — recompute the (broader) learning gate once per field
        // start too, rather than calling AppPrivacyRules.isNeverLearnApp
        // (which re-parses JSON from prefs on every call — see its own
        // kdoc) per word. See isNeverLearnField's doc for why this is a
        // separate predicate from currentPrivateMode.
        currentNeverLearnField = isNeverLearnField(info)
        currentNoSuggestionsOnlyField = currentNeverLearnField && isNoSuggestionsOnlyField(info)
        // Analytics & Trends (docs/ANALYTICS.md): tell the collector which field this is and whether it is private. The gate
        // is the Jotpad one, word for word (JotCapture.blocked): a password / incognito / no-suggestions field, a
        // force-incognito app or a never-learn app records NOTHING, not even a session. Never throws.
        analyticsSafe {
            AnalyticsBoost.refreshConfig(this)
            AnalyticsCollector.get(this).onFieldStart(pkg, JotCapture.blocked(currentPrivateMode, currentNeverLearnField, isSensitiveField(info)), restarting)
        }
        // typing-1/item J — config lands at field focus, same discipline as
        // every other native-path setting here; applyDict() itself never
        // runs inline, only lazily at the next word boundary (RISK 5).
        runCatching {
            engine().applyPrefs(prefs())
            engine().onFieldStart(
                pkg, currentNeverLearnField, currentPrivateMode, currentCapsRequest, currentCodeMode, currentRawTextField,
                noSuggestionsOnly = currentNoSuggestionsOnlyField,
            )
        }
        // typing-6/item — a dismissal is scoped to the field/app it happened
        // in, same as [smartChipDismissed]'s own JS reset points never
        // outlive a fresh field (nothing in keyboard.html persists it past a
        // reload either — it's a plain module-level `let`).
        smartChipDismissedText = ""
        // migration/auto-translate — same reasoning as [smartChipDismissedText]
        // just above: a segment already handled belongs to the field it
        // closed in, not to the rest of the service's lifetime.
        atrLast = ""
        // item5-e — the etched ✱ must reflect THIS field's app from the very
        // first keystroke, same re-push discipline as everything else here.
        refreshSpaceStatusGlyphs()
        // item5-x2 — likewise the proofread chip. Round 20: it is offered only when the text JUST TYPED
        // has something to fix, which a field that merely has text when focus lands on it (autofilled,
        // previously typed) does not tell us — the probe runs with the first keystroke, so the previous
        // field's answer is dropped here rather than carried into this one.
        // item6-h — same reasoning for the Complete chip; must run FIRST so
        // refreshProofreadChip's own mutual-exclusion check sees it.
        proofreadWouldChange = false
        refreshCompleteChip()
        refreshProofreadChip()
        // WAVE E — the native tools panel's own capabilities cache (canRecover/
        // privateMode in particular) must track this per-field, not only per
        // native-keyboard rebuild — see [refreshToolsCapabilities]'s own doc.
        refreshToolsCapabilities()
        // Settings → Tools Panel Nav (nav_bar_layout/nav_label_mode/nav_fixed_tabs)
        // reported as "doesn't apply": [pushToolsNav] used to live ONLY inside
        // [activateNativeKeyboard]'s one-time setup list, so it only re-ran on a
        // FULL rebuild (rotation, a numeric-ness change, the native-keyboard pref
        // itself flipping). The far more common path — change a nav setting,
        // return to the SAME field/app, type — takes the "reuse" branch below
        // (`nv != null && builtLandscape == landscapeNow && ...`), which re-applies
        // the board's own prefs but never touched the shared tools panel's nav
        // state at all, so the new layout/label-mode/fixed-tabs pick silently
        // never took effect until something else forced a rebuild. Pushed here,
        // unconditionally, every field focus — same fix shape as
        // [refreshToolsCapabilities] just above, and consistent with this file's
        // documented "no SharedPreferences listener; settings land at the next
        // field focus" contract (see the reuse gate's own comment below). Still
        // also pushed from [activateNativeKeyboard] on a real rebuild — redundant
        // there, not harmful (same prefs, same idempotent setNav call).
        pushToolsNav()
        // P8.1 — recovery entries are scoped to the app that produced them, so the
        // focused package is part of the field state. Set in exactly the same
        // place, and for exactly the same reason, as currentPrivateMode above:
        // BOTH describe the field being entered, and both must land AFTER the
        // clearAuthored() at the top of this method, which seals a capture that
        // still belongs to the field being LEFT.
        currentFieldPkg = pkg
        // Reuse the existing docked WebView across input restarts (e.g. pressing
        // "send" restarts the field) — rebuilding it reloaded the page and caused a
        // visible flash. Only rebuild on first show or a real orientation flip;
        // otherwise just re-apply config (mode/code) and clear the field buffer.
        // P8 — `builtFloat != floatWanted()` is a deliberately MINIMAL extension
        // of this gate (not a builtLandscape → KbMode enum refactor): this line
        // is on the typing-reliability critical path, and getting it wrong means
        // either a rebuild flash on every "press send" restart or a mode change
        // that never takes. It is also the ONLY thing that makes the Settings
        // toggle take effect — this service has no SharedPreferences change
        // listener, so settings land at the next field focus — and the only
        // thing that drops float when TalkBack is switched on mid-session.
        // HEALTH-RECOVERY H2 — `usingFallback` was declared, written in three
        // places and READ NOWHERE in 5458 lines. It is read here so the invariant
        // is stated where it is relied on rather than left implicit.
        //
        // BE PRECISE ABOUT WHAT THIS CLAUSE DOES, because an earlier version of
        // this comment was not: it is NOT what makes a degraded session retry the
        // real keyboard. activateFallbackKeyboard() already sets `mainView = null`,
        // so the `mainView == null` clause on the next line has always forced
        // populateInputView() at the next field focus on its own. This clause is
        // belt-and-braces — it keeps the gate correct if a future lifeboat path
        // ever leaves a mainView behind — and it is verified not to cost a rebuild
        // flash, because populateInputView() clears `usingFallback` on its own
        // success path before this gate is consulted again.
        // The gate is INSIDE the runCatching, not just the call: it evaluates
        // floatWanted(), which reads prefs, and a wrong-typed pref throws from the
        // condition itself — above populateInputView()'s own guards. This is the
        // hottest entry point in the service (every field focus), so an escape
        // here is the difference between one bad pref and a keyboard that never
        // appears again. The other four call sites already wrap; this one and
        // onCreateInputView's were the two that did not.
        //
        // Stage 1 native keyboard: it has no WebView to reload, so "reuse" here
        // means re-reading the prefs and the new field's action in place — the
        // native equivalent of the pushConfig() the WebView branch does below.
        // A real orientation flip, or the pref having been turned off since,
        // still goes through the full rebuild. Read through the same runCatching
        // discipline as the rest of this gate: a wrong-typed pref must not throw
        // out of the hottest entry point in the service.
        val nativeWanted = runCatching { KbConfig.nativeKeyboardWanted(prefs()) }
            .getOrElse { true }
        val needsRebuild = runCatching {
            usingFallback || mainView == null ||
                builtLandscape != isLandscape() || builtFloat != floatWanted() ||
                // Pref flipped ON while a WebView keyboard was already docked: the
                // gate below would otherwise take the "reuse" branch forever, since
                // nothing else about the view has changed.
                nativeWanted
        }.getOrElse {
            android.util.Log.e("Clackpad", "rebuild gate threw; forcing a rebuild", it)
            true
        }
        if (usingNative) {
            // WAVE E — check whichever board view matches the CURRENT
            // orientation, not always [nativeView]: that field is null the
            // entire time landscape is active (see [activeBoardView]'s own
            // doc), and checking it unconditionally would force a rebuild on
            // every single field focus while in landscape instead of ever
            // taking the cheap "reuse" branch below.
            //
            // round-10/item13-14 — ROOT CAUSE of "the keyboard returns to
            // normal after every number entered in a PIN field": this gate
            // used to have no notion of numeric-ness at all, only orientation
            // and the native-keyboard pref. A field that re-enters
            // [onStartInputView] on every keystroke (restarting=true, SAME
            // inputType — a PIN/OTP box committing through "send"/"next" is
            // exactly this shape) recomputes [currentAdaptiveMode] to the
            // identical "numeric" value each time, but with no
            // [numericnessChanged] check below, whether that recompute
            // actually agrees with what is CURRENTLY DOCKED ([usingNumericKeypad])
            // was never asked — so a naive numeric-keypad build could end up
            // toggling between [nativeNumericView] and [nativeView] on every
            // single digit, tearing the pad down and rebuilding the ordinary
            // QWERTY board (or vice versa) each time, which reads exactly
            // like "goes back to normal". [numericnessChanged] mirrors the
            // `builtLandscape != isLandscape()` and `!nativeWanted` checks
            // already on this same line — one more "did the thing that
            // decides which view we need actually change?" guard — and
            // [activeBoardView] itself is deliberately left untouched (its
            // other call sites — the tools panel, inline autofill — have no
            // numeric-keypad surface to resolve; see that function's own
            // doc), so the numeric-aware view is resolved locally here
            // instead of through it.
            val landscapeNow = isLandscape()
            val wantsNumericNow = wantsNumericKeypad(currentAdaptiveMode, landscapeNow)
            val paymentNow = wantsNumericNow && currentPaymentKeypad && !NumpadPolicy.safeModeOn(this)
            val nv: View? = when {
                landscapeNow -> nativeLandscapeView
                paymentNow -> nativeNumpadView
                wantsNumericNow -> nativeNumericView
                else -> nativeView
            }
            val numericnessChanged = numericBoardNeedsRebuild(wantsNumericNow, usingNumericKeypad) ||
                (wantsNumericNow && paymentNow != usingPaymentKeypad)
            if (nv == null || builtLandscape != landscapeNow || !nativeWanted || numericnessChanged) {
                runCatching { populateInputView() }.onFailure {
                    android.util.Log.e("Clackpad", "populateInputView failed during onStartInputView", it)
                    runCatching { activateFallbackKeyboard("start_input_view_failed") }
                        .onFailure { e -> android.util.Log.e("Clackpad", "fallback keyboard also failed", e) }
                }
            } else {
                runCatching {
                    val glowOverride = resolveGlowOverride()
                    when (nv) {
                        is NativeKeyboardView -> { nv.applyPrefs(prefs(), glowOverride); nv.setInputMode(currentAdaptiveMode); nv.enterLabel = fieldActionName(info); val b = realFieldBefore(); nv.onFieldStart(b, fieldCapsRequest(info)); seedWordAroundCaret(nv, b) }
                        is NativeLandscapeKeyboardView -> { nv.applyPrefs(prefs(), glowOverride); nv.enterLabel = fieldActionName(info); val b = realFieldBefore(); nv.onFieldStart(b, fieldCapsRequest(info)); seedWordAroundCaret(nv, b) }
                        // round-10/item13-14 — no onFieldStart(): the numeric
                        // keypad carries no prefix/suggestion/shift state to
                        // reset (see [NativeNumericKeypad]'s own doc on why
                        // it has none of that machinery at all).
                        is NativeNumericKeypad -> { nv.applyPrefs(prefs(), glowOverride); nv.enterLabel = fieldActionName(info) }
                        // the payment keypad has no field state either; let go of any key a finger still holds from the last field
                        is NativeNumpadKeypad -> { nv.releaseAll(); nv.applyOptions(NumpadOptions.load(prefs()), glowOverride) }
                    }
                }.onFailure {
                    android.util.Log.e("Clackpad", "native keyboard re-apply failed", it)
                }
            }
        } else if (needsRebuild) {
            runCatching { populateInputView() }.onFailure {
                android.util.Log.e("Clackpad", "populateInputView failed during onStartInputView", it)
                runCatching { activateFallbackKeyboard("start_input_view_failed") }
                    .onFailure { e -> android.util.Log.e("Clackpad", "fallback keyboard also failed", e) }
            }
        } else {
            // POST-MORTEM P4 — a reused WebView that has never once reported that
            // it drew anything is not a keyboard, it is a blank bar, and this is
            // the only place that can notice. Re-arm the probe so the same ladder
            // (re-ask -> one rebuild -> lifeboat) runs for it; a page that HAS
            // reported is left completely alone, which is what keeps the reuse
            // path free of a rebuild flash. See [readyConfirmed].
            if (!readyConfirmed && mainView != null && !usingFallback) {
                android.util.Log.w("Clackpad",
                    "reusing a keyboard that never reported ready; re-arming the readiness probe")
                armReadyWatchdog()
            }
            // Reused view: RE-PUSH the full config first, so any settings changed in
            // Clackpad Config since the keyboard was last shown (rails on/off, colours,
            // extra rows, trackpad spacing, sensitivity, dictionaries…) actually take
            // effect. applyConfig() re-runs computeLayout + buildPortrait in JS, so this
            // is a live restyle with no page reload/flash. Then resize the docked
            // container to the (possibly changed) keyboard height and nudge mode/buffer.
            pushConfig()
            relayoutDockedHeight()
            runCatching {
                mainView?.evaluateJavascript(
                    "typeof onFieldStart==='function'&&onFieldStart('$currentInputMode',$currentCodeMode,$restarting)", null)
            }
        }
        // P8 — the one place guaranteed to run AFTER the input view is attached
        // to its window, on both the rebuild and the reuse path. That is what
        // makes the window height correct regardless of whether setInputView()
        // replaced the LayoutParams we set in onCreateInputView (unverifiable
        // offline — no AOSP sources here — so the design does not depend on it).
        applyWindowGeometry()
        // Tell the keyboard the field's action so the Enter key shows the right glyph.
        pushFieldAction(info)
        pushPasswordField(info)
        // P2.1 — push the privacy gate so JS can show the indicator and hide/disable
        // AI + voice affordances. No-ops silently if the page hasn't finished loading
        // yet (fresh WebView build) — onPageFinished (see makeKeyboardWebView) pushes
        // it again once loaded, so first-ever focus on a new WebView is still covered.
        jsCall("setPrivateMode", currentPrivateMode.toString())
        // P4.1 — re-push the screen-reader flag on every field focus too (mirrors
        // setPrivateMode above): cheap, and covers the same "page wasn't loaded
        // yet" no-op race as any other push (belt-and-suspenders alongside the
        // onPageFinished re-push below and the live listeners registered in
        // onCreate).
        pushScreenReader()
        // P4.2 — same re-push, same rationale, for the reduced-motion flag.
        pushReducedMotion()
        // 6e — vernacular learning must stay off in password/no-suggestion fields
        // AND in an app the user marked "Never learn from this app" (item5-x1's
        // isNeverLearnField, cached above as currentNeverLearnField), and the
        // lexicon is scoped per app: tell JS whose field this is.
        jsCall("setFieldSensitive", currentNeverLearnField.toString())
        jsCall("setFieldApp", jsStr(info?.packageName ?: ""))
        // Round 22 / E — the WebView strip's "Fix typos" chip follows the same per-field facts as the native one:
        // an address / search / filter box ([currentRawTextField]) never gets it, and the sentence-capital rule
        // is off where the field asked for no capitals ([currentCapsRequest] == 0).
        jsCall("setProofreadField", "$currentRawTextField,${currentCapsRequest != 0}")
        // Pointer service may have become available / authorised since onCreate.
        // Deliberately still DisplayMetrics (not availableWidthPx/laid-out width):
        // Shizuku injects raw absolute-coordinate touch/motion events at the OS
        // input layer across the whole physical display, not into our own view
        // hierarchy — it needs the true physical screen size, not our window's.
        val dm = resources.displayMetrics
        ShizukuMouseController.setScreen(dm.widthPixels, dm.heightPixels)
        ShizukuMouseController.connect(this)
        // Landscape is now drawn as a docked split keyboard (see populateInputView);
        // no overlay window is used for the keyboard itself.
        hideOverlay()
        startAmbientGlyph()
        pushBattery()
        maybeShowTipNotification()
    }

    /**
     * Underglow battery lamp: read the sticky battery broadcast (no permission,
     * no registered receiver) and hand level + charging to the LED under the
     * spacebar. Refreshed whenever the keyboard is (re)shown.
     */

    /** The bundled "Full" (~119k) dictionary, served to keyboard.html's loadFullDict().
     *  It is fetched with fetch() from a file:// page, whose origin is opaque, so the
     *  request is cross-origin and the browser enforces CORS on the reply. Without an
     *  Access-Control-Allow-Origin header the fetch REJECTS, loadFullDict()'s .catch
     *  quietly falls back to the small bootstrap list and real words like "patent"
     *  keep getting corrected into "parent". The GIF panel gets away with no header
     *  because <img> isn't CORS-gated; fetch() is. */
    private fun dictFullResponse(): android.webkit.WebResourceResponse =
        android.webkit.WebResourceResponse(
            "text/plain", "utf-8", 200, "OK",
            mapOf("Access-Control-Allow-Origin" to "*"),
            assets.open("dict_full_en.txt"))

    /** One shard of the WordNet-derived definitions/thesaurus data, keyed by the
     *  headword's first letter (assets/defs/<a-z>.txt). Sharding keeps a lookup
     *  from paying for the whole ~11 MB corpus: the keyboard fetches only the
     *  letter it needs and caches a couple of them. Same CORS header, same reason
     *  as above. Any path outside [a-z].txt is refused rather than reflected into
     *  an asset path. */
    private fun defsShardResponse(letter: String): android.webkit.WebResourceResponse {
        // A null return from shouldInterceptRequest means "go to the real network",
        // so a malformed shard path would trigger an actual DNS lookup of
        // dict.clackpad.local. Answer 404 ourselves instead. The reason phrase must
        // be non-empty — the 5-arg constructor throws on a null/blank one.
        if (letter.length != 1 || letter[0] !in 'a'..'z')
            return android.webkit.WebResourceResponse(
                "text/plain", "utf-8", 404, "Not Found",
                mapOf("Access-Control-Allow-Origin" to "*"),
                java.io.ByteArrayInputStream(ByteArray(0)))
        return android.webkit.WebResourceResponse(
            "text/plain", "utf-8", 200, "OK",
            mapOf("Access-Control-Allow-Origin" to "*"),
            assets.open("defs/$letter.txt"))
    }

    /** One file of the bundled multilingual dictionary / stroke-order data
     *  (mldict/<lang>/{index.json,sNN.txt}, from the Shared-Libraries-asoc
     *  submodule -- see scripts/build_multilang_dict.sh).
     *
     *  Same shape and same reasoning as [defsShardResponse]: a lookup pulls one
     *  ~420 KB shard, not the whole corpus. The English corpus can shard on the
     *  headword's first letter; CJK/Hangul/Arabic cannot, so those shards are
     *  contiguous code-unit-ordered ranges and index.json carries the boundary
     *  list the client binary-searches.
     *
     *  The path is matched against a strict whitelist rather than reflected into
     *  assets.open(). Anything else 404s here instead of returning null, because
     *  a null from shouldInterceptRequest means "go to the real network" -- which
     *  would turn a malformed path into an actual DNS lookup of
     *  dict.clackpad.local and breach the no-egress rule. */
    private fun mlDictResponse(path: String): android.webkit.WebResourceResponse {
        val notFound = {
            android.webkit.WebResourceResponse(
                "text/plain", "utf-8", 404, "Not Found",
                mapOf("Access-Control-Allow-Origin" to "*"),
                java.io.ByteArrayInputStream(ByteArray(0)))
        }
        // "<lang>/<file>" only: no nesting, no traversal, no absolute paths.
        val parts = path.split('/')
        if (parts.size != 2) return notFound()
        val (lang, file) = parts
        if (lang !in MultiLangDict.ASSET_DIRS) return notFound()
        val mime = when {
            file == "index.json" -> "application/json"
            file.matches(Regex("^s\\d{2}\\.txt$")) -> "text/plain"
            lang == "words" && file.matches(Regex("^[a-z_]{2,5}\\.txt$")) -> "text/plain"
            else -> return notFound()
        }
        return runCatching {
            android.webkit.WebResourceResponse(
                mime, "utf-8", 200, "OK",
                mapOf("Access-Control-Allow-Origin" to "*"),
                assets.open("mldict/$lang/$file"))
        }.getOrElse { notFound() }
    }

    private fun pushBattery() {
        if ((prefs().getString("caps_mode", "battery") ?: "battery") != "battery") return
        runCatching {
            val i = registerReceiver(null, android.content.IntentFilter(
                android.content.Intent.ACTION_BATTERY_CHANGED)) ?: return
            val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
            val status = i.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
            // Only an ACTIVE charge pulses; FULL on the charger holds a steady glow.
            val charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING
            if (level < 0 || scale <= 0) return
            val pct = level * 100 / scale
            jsCall("onBattery", "$pct,$charging")
        }
    }

    /**
     * The caret moved. If it wasn't from our own typing (commit/delete just now),
     * the user repositioned the cursor — re-sync the keyboard's context so shift /
     * autocap reflect the new spot (fixes shift/caps sticking on after you tap into
     * the middle of a word at the end of a sentence).
     */
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // Mirror the live caret/selection for drag-select (setSelection-based).
        selStart = newSelStart; selEnd = newSelEnd
        // R10-11 — floating P/W/M/T/S app-launch chips for a SELECTED phone
        // number. Deliberately runs UNCONDITIONALLY, ahead of every self-edit
        // skip/early-return below: those all guard against mistaking OUR OWN
        // commit/backspace/etc. for a user caret move, but none of this
        // service's own edit paths ever SELECT text (newSelStart!=newSelEnd),
        // so a call reporting a real selection is always the user's own
        // deliberate one — there is nothing here to mistake. Native-only
        // ([usingNative] + portrait-only, matching [NativeAppSuggestOverlay]'s
        // scope — see this feature's own task note) and gated behind the SAME
        // private-mode/sensitive-field check [onPrefixChanged]'s own
        // detectSmartAction() probe uses just below, so a password or
        // no-personalized-learning field never gets a getSelectedText() read
        // for this either. Hides on every non-matching call (an empty/plain
        // selection, or the selection just cleared back to a caret) — item 5
        // of the spec ("dismiss... when the selection changes or clears").
        if (usingNative && !isLandscape()) {
            val eligibleField = !currentPrivateMode && !isSensitiveField(currentInputEditorInfo)
            val phoneMatch = if (eligibleField && newSelStart != newSelEnd) {
                val selected = runCatching { currentInputConnection?.getSelectedText(0)?.toString() }.getOrNull() ?: ""
                SmartActionDetector.matchSelectedPhone(selected)
            } else null
            if (phoneMatch != null) nativeView?.showAppSuggestOverlay(phoneMatch)
            else nativeView?.hideAppSuggestOverlay()
        }
        // P8.1 — the caret moved. Unless one of OUR OWN ledger-affecting edits just
        // caused it, we no longer know what precedes it, so the ledger is dropped.
        // Uses the recovery block's own clock, NOT lastSelfEditMs: deleteWord /
        // deleteLine / clearField / keyCombo never stamp lastSelfEditMs (a
        // pre-existing coherence bug, deliberately observed-not-fixed here — see
        // §11.7 — because stamping it would suppress onCursorContext and change
        // existing autocap/suggestion behaviour). Placed BEFORE the `mainView ?:
        // return` below on purpose: the ledger is Kotlin state and must stay honest
        // even when there is no WebView left to notify.
        // recoveryArmed() FIRST, and not merely for symmetry with the capture
        // hooks: lastLedgerEditMs is only stamped INSIDE them, i.e. behind their
        // own recoveryArmed() gate, so with the feature off (the shipped default)
        // it stays 0 forever and the staleness test below is vacuously true —
        // clearAuthored()'s synchronized block would then run on every single
        // onUpdateSelection, which the framework dispatches per keystroke, ahead
        // of the pre-existing lastSelfEditMs early return. Measurably free, but
        // dead code in the shipped configuration and not what PERF_BUDGETS.md
        // describes. Skipping is SAFE: nothing can append to the ledger while
        // disarmed (all three note* hooks share this gate), and disarming via
        // refreshRecoveryTtl() wipes, so there is provably nothing to clear.
        if (recoveryArmed() && System.currentTimeMillis() - lastLedgerEditMs >= 250) clearAuthored()
        // R10-1/5 — see [lastSelfEditNetDelta]'s own doc. When it is set (a
        // self-driven edit this service can predict the shift of — see that
        // field's own doc for the full list) the actual (oldSelStart,
        // oldSelEnd)->(newSelStart,newSelEnd) shift must match it EXACTLY —
        // both ends a plain caret, moved by precisely the predicted amount —
        // for this call to be that edit's own framework echo. Any OTHER
        // shift (a tap, a hardware arrow key, anything else) falls straight
        // through to the clear below, no matter how little time has passed
        // — the round-10 report this widens round-8/item4's guard for:
        // finish typing a FULLY typed word, then immediately move the caret
        // away, both inside the old 250ms-only window. An edit kind this
        // doesn't model (paste, macro replay, Enter, a trackpad-drag step,
        // …) leaves [lastSelfEditNetDelta] null and keeps the old bare
        // time-window behaviour, unchanged.
        val predictedSelfEditDelta = lastSelfEditNetDelta
        val withinSelfEditWindow = System.currentTimeMillis() - lastSelfEditMs < 250
        val priorDelta = priorSelfEditNetDelta
        val plainShift = oldSelStart == oldSelEnd && newSelStart == newSelEnd
        val shift = newSelStart - oldSelStart
        val matchesLatest = predictedSelfEditDelta != null && plainShift && shift == predictedSelfEditDelta
        // A chained batch's first echo (just the earlier delta) or a coalesced echo of both is still our own edit.
        val matchesPrior = !matchesLatest && predictedSelfEditDelta != null && priorDelta != null && plainShift &&
            (shift == priorDelta || shift == priorDelta + predictedSelfEditDelta)
        val matchesPredictedSelfEdit = matchesLatest || matchesPrior
        if (withinSelfEditWindow && (predictedSelfEditDelta == null || matchesPredictedSelfEdit)) {
            // caret-move-corruption — only CONSUME (null out) the slot when
            // it was actually the thing that matched. A predicted delta
            // that did NOT match wasn't this call's own echo at all (a
            // genuinely separate self-driven edit is still only ~250ms away
            // on the SAME field), so it must survive for a later
            // onUpdateSelection call inside the same window to still check —
            // nulling it unconditionally here, the way this used to work,
            // swallowed that later call's own chance to match it too. It
            // can never outlive the window itself regardless, since
            // [withinSelfEditWindow] above already gates every use of it.
            if (matchesLatest) {
                lastSelfEditNetDelta = null
                priorSelfEditNetDelta = null
            } else if (matchesPrior) {
                if (shift == priorDelta) priorSelfEditNetDelta = null else {
                    lastSelfEditNetDelta = null
                    priorSelfEditNetDelta = null
                }
            }
            return   // our own edit
        }
        selAnchor = -1   // the user moved the caret themselves: drop any drag-select anchor
        // round-8/item4 — this used to fall straight through to the
        // WebView-only sync below, a silent no-op in native mode (mainView
        // is null there): a genuine external caret move (a tap elsewhere in
        // the field, an arrow key from a hardware keyboard, the host app's
        // own setSelection) never reached the native view at all, leaving
        // the strip showing whatever half-typed word/candidates were on
        // screen before the jump — the round-8 report ("moved to the next
        // line... it got stuck with showing that half typed word"). The
        // [lastSelfEditMs] guard just above already keeps this from firing
        // for our OWN edits (every native commit/backspace/enter/etc. path
        // stamps it before touching the field), exactly like the WebView
        // path below already relies on it for its own onCursorContext call.
        if (usingNative) {
            val before = currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: ""
            if (isLandscape()) nativeLandscapeView?.onCursorMovedExternally(before)
            else nativeView?.onCursorMovedExternally(before)
            // caret-move-corruption — the VIEW's own local prefix/tail reset
            // just above has NO effect on the ENGINE's own pendingChoice/
            // lastAc/epoch/dblSpaceMark/glideAlternatives: before this call
            // existed, all of those survived an external caret jump
            // untouched, so onBackspaceIntercept/revertChoice could later
            // misapply a stale correction/revert at the NEW caret location
            // (repro: autocorrect lands mid-word, tap elsewhere, keep
            // typing — "wI'll" instead of "will"). Must fire alongside the
            // nativeView/nativeLandscapeView calls just above, every time —
            // see [NativeTypingEngine.onCaretMovedExternally]'s own doc.
            engine().onCaretMovedExternally()
            // round 29 — a tap that lands INSIDE a word makes that word the one being edited (whole-token strip)
            seedWordAroundCaret(activeBoardView(), before)
            return
        }
        val v = mainView ?: return
        val before = (currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: "")
            .replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "")
        v.evaluateJavascript("typeof onCursorContext==='function'&&onCursorContext('$before')", null)
    }

    /** Last configuration this service rebuilt for; null until the first
     *  onConfigurationChanged, so the very first one always rebuilds (see F10). */
    private var lastConfig: Configuration? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val prev = lastConfig
        lastConfig = Configuration(newConfig)
        // FIX-CRASHES F10 — this used to ignore newConfig entirely and rebuild for
        // EVERY configuration change: font scale, dark mode, locale, density,
        // uiMode, a Bluetooth keyboard connecting. Each rebuild is a full WebView
        // destroy plus a 935 KB page reload — a visible black flash for a change
        // that never moves a single key. Only geometry-bearing fields can change
        // the keyboard's layout, so only those force a rebuild; everything else
        // restyles in place through pushConfig(), which is what applyConfig() in
        // JS is for. Any doubt (prev == null) rebuilds — the safe default.
        val geometryChanged = prev == null ||
            prev.orientation         != newConfig.orientation ||
            prev.screenWidthDp       != newConfig.screenWidthDp ||
            prev.screenHeightDp      != newConfig.screenHeightDp ||
            prev.densityDpi          != newConfig.densityDpi ||
            prev.keyboard            != newConfig.keyboard ||
            prev.hardKeyboardHidden  != newConfig.hardKeyboardHidden
        if (!geometryChanged) {
            runCatching { pushConfig() }
                .onFailure { android.util.Log.e("Clackpad", "config-change restyle failed", it) }
            return
        }
        // FIX-CRASHES F3d — THE outer net, and the reason the owner's IME died with
        // no recovery UI. onConfigurationChanged IS the rotation path: anything
        // that throws below (a WebView provider mid-update, a poisoned pref, a
        // teardown race) propagated straight out of a framework callback, killing
        // the IME or leaving an empty container with no keyboard on screen and
        // nothing anywhere able to notice. Now the worst case is the pure-Kotlin
        // lifeboat, which the user can still type on.
        runCatching {
            hideOverlay()
            populateInputView()
        }.onFailure {
            android.util.Log.e("Clackpad", "onConfigurationChanged rebuild failed", it)
            runCatching { activateFallbackKeyboard("config_change_failed") }
                .onFailure { e -> android.util.Log.e("Clackpad", "fallback keyboard also failed", e) }
        }
        // P8 — the container's LayoutParams can be re-applied by the framework
        // as part of the configuration change; re-assert the window height once
        // the dust settles. populateInputView() already called it synchronously.
        handler.post {
            runCatching { applyWindowGeometry() }
                .onFailure { android.util.Log.e("Clackpad", "post-config applyWindowGeometry failed", it) }
        }
    }

    /**
     * FIX-CRASHES F6c — shed the pre-warmed spare WebView (a whole extra renderer
     * process holding a second copy of a 935 KB document) as soon as the system
     * says memory is tight. Keeping it is a latency optimisation; under pressure
     * it is exactly what makes the shared renderer a kill target, and a killed
     * renderer costs the user their keyboard. The live keyboard is never touched.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            runCatching { warmWebView?.destroy() }
                .onFailure { android.util.Log.w("Clackpad", "pre-warmed spare destroy() failed on trim", it) }
            // Dropped either way: a spare we could not destroy is still a spare we
            // must never attach, and the reference has to go or it leaks a renderer.
            warmWebView = null
            warmWebViewMode = null
            warmWebViewSide = null
        }
    }

    /**
     * round-5/item1 — a hardware/gesture Back press while the board is in
     * query mode exits the mode instead of dismissing the keyboard (or
     * whatever Back would otherwise do). Scoped tight to that one case —
     * [searchActive] false falls straight through to `super`, so the
     * platform's ordinary Back handling (hide the IME, etc.) is completely
     * untouched everywhere else. No other KEYCODE_BACK/onKeyDown handling
     * exists anywhere in this IME; this is the first, and it must stay this
     * narrow.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // The LIVE board, not always portrait's `nativeView`: a query running on the landscape
        // board used to ignore Back entirely (nativeView is null there, or a stale idle
        // portrait board after a rotation).
        val searching = if (keyCode == KeyEvent.KEYCODE_BACK) activeBoardSearchKind() else null
        if (searching != null) {
            exitSearch(searching)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** Analytics & Trends' typing-speed meter, called from the key path: a flag read and a few additions, never throws. */
    private fun analyticsKey() = analyticsSafe { AnalyticsCollector.get(this).onKey(android.os.SystemClock.uptimeMillis()) }
    private fun analyticsBackspace() = analyticsSafe { AnalyticsCollector.get(this).onBackspace(android.os.SystemClock.uptimeMillis()) }

    /** Analytics is optional: failures are counted and, after [Containment.LIMIT], the hooks go quiet for the session (never the typing path). */
    private inline fun analyticsSafe(block: () -> Unit) = Containment.guard(Containment.Feature.ANALYTICS, Unit, block)

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        // WAVE E — the tools panel overlays the keyboard, so it must not be left
        // open over whatever field/app comes next.
        toolsPanel?.close()
        // round-5/item1 — nor may a query mode: without this the NEXT field's
        // board comes up still showing this field's dead search strip/results
        // (the panel-close two lines up doesn't touch it — query mode isn't
        // the panel). No panel to restore here, unlike [exitSearchToPanel] —
        // the field itself is leaving.
        closeKeyboardSearch()
        // HEALTH-RECOVERY H1 — the keyboard is going away; a page that never got
        // the chance to report must not be condemned for it.
        cancelReadyWatchdog()
        // POST-MORTEM P1 — and disarm the black box. This removal is what gives
        // the stamp its meaning: a stamp found on the next process start can then
        // ONLY mean "killed with the keyboard up", never "reaped in the background
        // hours later", which is routine and must never produce a health card.
        // Synchronous for the same reason (see markKeyboardOffScreen).
        KeyboardPostMortem.markKeyboardOffScreen(this)
        // P8.1 — `finishingInput` is what disambiguates "the user is LEAVING this
        // field" (true) from "the keyboard was merely hidden, the field still has
        // focus" (false). Until now this parameter was ignored. Only the former is
        // a leave; a hide is not a loss and captures nothing.
        if (finishingInput) captureFieldLeave()
        hideOverlay()
        stopJoyRepeat()
        stopAmbientGlyph()
        maybeReassertPerpetual()
        clearInlineSuggestions()
        closeDefineSheet()   // round-5/item5 — see onStartInputView
        analyticsSafe { AnalyticsCollector.get(this).onKeyboardHidden() }   // Analytics: close the speed burst, flush the batch
        runCatching { InputLatencyProbe.persist(prefs()) }
        // typing-2/item C — flush the debounced vernacular write now rather
        // than let up to SAVE_DEBOUNCE_MS of learning sit unpersisted while
        // the field is left. No-op if nothing was ever learned this session.
        runCatching { nativeSuggestExecutor().execute { typingEngine?.flushAndSave() } }
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        cancelReadyWatchdog()   // HEALTH-RECOVERY H1 — see onFinishInputView
        KeyboardPostMortem.markKeyboardOffScreen(this)   // POST-MORTEM P1 — ditto
        analyticsSafe { AnalyticsCollector.get(this).onKeyboardHidden() }   // Analytics: see onFinishInputView
        hideOverlay()
        stopAmbientGlyph()
        maybeReassertPerpetual()
    }

    /**
     * Perpetual keyboard-on (R54-2): when enabled, re-show the window if the
     * system hides it while a field is still logically focused, rather than
     * letting the hide stick. Deliberately narrow: it only fights an
     * incidental/transient hide — never the user's own manual collapse
     * (userCollapsedKeyboard) and never a genuine teardown (no live input
     * connection means there's nothing left to type into, so re-asserting
     * would be pointless/visibly wrong).
     */
    private fun maybeReassertPerpetual() {
        if (!prefs().getBoolean("perpetual_on", false)) return
        if (userCollapsedKeyboard) return
        if (currentInputConnection == null) return
        post("maybeReassertPerpetual:requestShowSelf") { requestShowSelf(InputMethodManager.SHOW_FORCED) }
    }

    override fun onFinishInput() {
        super.onFinishInput()
        // P8.1 — the correct "leaving this field" hook: it fires on app-switch and
        // on field-switch, but NOT on a mere keyboard hide. Capturing at both this
        // and onFinishInputView(true) is deliberate and idempotent — an app-switch
        // fires both, and captureFieldLeave() clears the ledger, so the second call
        // finds nothing and does nothing. Belt and braces, because a field-switch
        // within an app typically fires only this one (the input view stays up).
        captureFieldLeave()
        stopJoyRepeat()
        // WAVE E — a field switch within the same app fires only this hook (see
        // this method's own doc above) — close the tools panel here too, not
        // only in onFinishInputView, so it doesn't survive into the next field.
        toolsPanel?.close()
        // round-5/item1 — ditto a running query; see the twin call in
        // onFinishInputView.
        closeKeyboardSearch()
    }

    override fun onDestroy() {
        // HEALTH-RECOVERY H1 — drop the readiness probe before anything else, so a
        // timeout can never fire against a half-torn-down service.
        cancelReadyWatchdog()
        // …and the 60-second "it stayed healthy" runnable, which cancelReadyWatchdog()
        // deliberately leaves alone (see [readyProofRunnable]). Nothing may hold this
        // service on the main looper past teardown.
        handler.removeCallbacks(readyProofRunnable)
        // POST-MORTEM P1 — an orderly teardown is the definition of "not killed
        // with the keyboard up". Last chance to say so before the process goes.
        KeyboardPostMortem.markKeyboardOffScreen(this)
        // Owner-requested latency numbers: last chance to flush whatever the
        // periodic every-25-samples writes in InputLatencyProbe haven't yet.
        runCatching { InputLatencyProbe.persist(prefs()) }
        analyticsSafe { AnalyticsCollector.get(this).onKeyboardHidden() }   // Analytics: last chance to write the batch
        // P2.5b — stop pushing into a WebView that's about to be gone.
        NetworkIndicator.detach()
        // aipredict-leaks-smartreply-client — release the shared ML Kit
        // SmartReplyGenerator (Closeable, native/model resources) rather
        // than letting the process teardown just drop the reference.
        runCatching { AiEngine.get(this).closeSmartReply() }
        // P4.1 — unregister the live screen-reader listeners.
        runCatching { accessibilityManager.removeAccessibilityStateChangeListener(accessibilityStateListener) }
        runCatching { accessibilityManager.removeTouchExplorationStateChangeListener(touchExplorationStateListener) }
        // P4.2 — unregister the live reduced-motion observer.
        runCatching { contentResolver.unregisterContentObserver(reducedMotionObserver) }
        // P7.4 — unregister the live Battery Saver receiver.
        runCatching { unregisterReceiver(powerSaveReceiver) }
        hideOverlay()
        stopAmbientGlyph()
        // P8.1 — the recovery buffer is process memory, so IME death already takes
        // it; this is the explicit form of the promise the Settings hint makes
        // ("cleared whenever the keyboard restarts"). Promises should be executable.
        wipeRecovery()
        runCatching { soundPool?.release() }; soundPool = null
        clipListener?.let { l -> runCatching { clipManager()?.removePrimaryClipChangedListener(l) } }
        clipListener = null
        runCatching { tts?.stop(); tts?.shutdown() }; tts = null; ttsReady = false
        // P1.3 — a pre-warmed spare that was never consumed would otherwise
        // leak its WebView (and renderer process) past the IME's lifetime.
        warmWebView?.let { runCatching { it.destroy() } }
        warmWebView = null
        warmWebViewMode = null
        warmWebViewSide = null
        // Stage 1 native keyboard: the bundled word list is a process-lifetime
        // static (~2 MB) and the lookup thread a daemon — neither should outlive
        // the IME that asked for them.
        runCatching { nativeSuggestExec?.shutdownNow() }
        nativeSuggestExec = null
        nativeView = null
        nativeLandscapeView = null
        nativeNumericView = null
        numpadPrefsListener?.let { l -> runCatching { prefs().unregisterOnSharedPreferenceChangeListener(l) } }
        numpadPrefsListener = null
        nativeNumpadView?.let { v -> runCatching { v.releaseAll() } }
        nativeNumpadView = null
        // typing-1 — beside the existing NativeSuggest.release(): the engine
        // holds the Autocorrect instance (and its own baseWords reference),
        // nothing here should outlive the IME either.
        typingEngine?.release()
        typingEngine = null
        NativeSuggest.release()
        DictAssets.release()   // item8-f
        Dict.release()         // the dictionary's cached shards (up to three, ~1 MB each)
        super.onDestroy()
    }

    // ──────────────────────────────────────────────
    // Overlay strip windows
    // ──────────────────────────────────────────────

    /**
     * Layout params for the full-width landscape portrait-split overlay.
     *
     * Deliberately still DisplayMetrics (not availableWidthPx): this is a real
     * [WindowManager.LayoutParams]-level `TYPE_APPLICATION_OVERLAY` window, added
     * directly via `windowManager.addView` — a floating system overlay outside our
     * own view hierarchy entirely, not a view laid out inside the IME's input-view
     * window. Its width has to be specified up front as an explicit pixel count
     * (there's no parent to hand it MATCH_PARENT from), and it's meant to float
     * over the whole physical display regardless of which app/pane has focus — the
     * same reasoning as the docked case (see availableWidthPx's doc comment)
     * concludes the physical display width is the *correct* value here, not a bug.
     */
    private fun landParams(): WindowManager.LayoutParams {
        val dm = resources.displayMetrics
        // Canvas design width is 3200; derive keyboard height from the same
        // proportions as the JS canvas (aspect 3200:LANDPORT_CANVAS_H).
        val w = dm.widthPixels
        val h = (w * LANDPORT_CANVAS_H / 3200.0).toInt().coerceAtLeast(180)
        return WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
    }

    private fun showOverlay() {
        if (overlayShown || !canOverlay()) return
        try {
            val kbView = makeKeyboardWebView("landport", null, opaque = false)
            windowManager.addView(kbView, landParams())
            leftStrip = kbView
            // rightStrip stays null — single-view landscape
            overlayShown = true
        } catch (e: Exception) {
            hideOverlay()
        }
    }

    private fun hideOverlay() {
        // FIX-CRASHES F3e — v.destroy() used to sit OUTSIDE the runCatching. This
        // runs immediately before populateInputView() on the rotation path, so a
        // throw here pre-empted the rebuild entirely and the user got no keyboard.
        // Two separate runCatchings PER STRIP, not one: destroy() must still run
        // when removeView() fails, or a WebView (and its renderer process) leaks.
        // Same remove-then-destroy ordering as [retireWebView]; these are
        // windowManager overlay windows, so they have no view-hierarchy parent.
        // All four catches LOG: a swallowed failure here is exactly the kind of
        // invisible degradation this package exists to remove, and a leaked
        // overlay window or renderer process is worth a logcat line. Degradation
        // is unchanged and graceful — the fields are nulled and overlayShown is
        // cleared below whatever happened.
        leftStrip?.let { v ->
            runCatching { windowManager.removeView(v) }
                .onFailure { android.util.Log.w("Clackpad", "hideOverlay: left strip removeView failed", it) }
            runCatching { v.destroy() }
                .onFailure { android.util.Log.w("Clackpad", "hideOverlay: left strip destroy() failed", it) }
        }
        rightStrip?.let { v ->
            runCatching { windowManager.removeView(v) }
                .onFailure { android.util.Log.w("Clackpad", "hideOverlay: right strip removeView failed", it) }
            runCatching { v.destroy() }
                .onFailure { android.util.Log.w("Clackpad", "hideOverlay: right strip destroy() failed", it) }
        }
        leftStrip = null
        rightStrip = null
        overlayShown = false
    }

    // ──────────────────────────────────────────────
    // WebView factory + helpers
    // ──────────────────────────────────────────────

    /**
     * [ctx] defaults to the service instance itself (unchanged behaviour for
     * every normal call site). P1.3's pre-warm call passes an
     * application-context-wrapped Context instead, so the spare WebView built
     * before it's ever shown isn't tied to a window/service context this early.
     */
    // SetJavaScriptEnabled: the keyboard IS a page (keyboard.html, bundled in the APK). It loads only file:///android_asset/,
    // reaches no network (every other host is answered locally in shouldInterceptRequest), and exposes one bridge whose
    // methods are the @JavascriptInterface-annotated ones in AndroidBridge. No remote or user-supplied content is ever loaded.
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun makeKeyboardWebView(mode: String, side: String?, opaque: Boolean, ctx: Context = this): WebView =
        WebView(ctx).apply {
            settings.apply {
                javaScriptEnabled    = true
                domStorageEnabled    = true
                // file:///android_asset/keyboard.html is unaffected; gifs/stickers/dictionaries are served through
                // shouldInterceptRequest, so no other file or content: URL needs to be reachable from the page.
                allowFileAccess      = false
                allowContentAccess   = false
                setSupportZoom(false)
                builtInZoomControls  = false
                displayZoomControls  = false
                loadWithOverviewMode = true
                useWideViewPort      = true
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            setBackgroundColor(if (opaque) 0xFF07060D.toInt() else Color.TRANSPARENT)
            // The WebView fires its own (unscaled) virtual-key haptic on button taps,
            // which ignored our intensity slider and buzzed even at 0. Disable it so
            // the ONLY haptic source is our controlled vibrate().
            isHapticFeedbackEnabled = false
            setOnLongClickListener { true }   // also suppress the long-press haptic
            if (BuildConfig.CLACKPAD_DEBUG_METRICS) {
                // P0.3: stamp touch-down for the touch→character span, and let a
                // long-press anywhere toggle the rolling-stats overlay. Never
                // consumes the event — the WebView still handles it normally.
                val longPress = android.view.GestureDetector(
                    ctx,
                    object : android.view.GestureDetector.SimpleOnGestureListener() {
                        override fun onLongPress(e: android.view.MotionEvent) {
                            toggleMetricsOverlay()
                        }
                    }
                )
                setOnTouchListener { _, event ->
                    if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                        lastTouchDownRt = android.os.SystemClock.elapsedRealtime()
                        InputLatencyProbe.onTouchDown("webview", event.eventTime)
                    }
                    longPress.onTouchEvent(event)
                    false
                }
            } else {
                // Owner-requested latency numbers (see InputLatencyProbe): the
                // same non-consuming touch-down stamp as above, minus the
                // debug-metrics overlay wiring this build doesn't have.
                setOnTouchListener { _, event ->
                    if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                        InputLatencyProbe.onTouchDown("webview", event.eventTime)
                    }
                    false
                }
            }
            // FIX-CRASHES F1d — keyboard.html has several `console.error` catch
            // sites (buildPortrait, buildLandPort, …). Without a WebChromeClient
            // those write to nothing the app can read, so a caught-and-logged JS
            // failure left no trace anywhere. Errors only; never consumes or
            // throws (returning true tells the WebView we handled it).
            webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onConsoleMessage(cm: android.webkit.ConsoleMessage): Boolean {
                    runCatching {
                        if (cm.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                            android.util.Log.w("ClackpadJS", "${cm.message()} @${cm.sourceId()}:${cm.lineNumber()}")
                        }
                    }
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                // FIX-CRASHES F3b — this whole body runs on the main looper from a
                // framework callback: an uncaught throw (buildConfigJson() on a
                // poisoned pref, a dead WebView mid-teardown) is an app crash, not
                // a degraded keyboard. The page is already loaded and typeable by
                // the time this fires, so logging and moving on is the correct
                // degradation — the config re-push in onStartInputView covers it.
                override fun onPageFinished(view: WebView, url: String) {
                  runCatching {
                    val cfg = buildConfigJson()
                    lastPushedCfg = cfg
                    view.evaluateJavascript(
                        "typeof applyConfig==='function'?applyConfig($cfg):" +
                            "(typeof applyColorway==='function'&&applyColorway('${getColorway()}'))",
                        null
                    )
                    // Set the contextual Enter-key glyph for the field on first load.
                    view.evaluateJavascript(
                        "typeof setFieldAction==='function'&&setFieldAction('${fieldActionName(currentInputEditorInfo)}')", null)
                    view.evaluateJavascript(
                        "typeof setPasswordField==='function'&&setPasswordField(${isPasswordField(currentInputEditorInfo)})", null)
                    // P2.1 — re-push the privacy gate: covers the case where the very
                    // first field focus happened while this WebView was still loading
                    // (the push from onStartInputView silently no-op'd since setPrivateMode
                    // didn't exist yet).
                    view.evaluateJavascript(
                        "typeof setPrivateMode==='function'&&setPrivateMode($currentPrivateMode)", null)
                    // P4.1 — same load-race re-push as setPrivateMode above, for
                    // window.setScreenReader.
                    view.evaluateJavascript(
                        "typeof setScreenReader==='function'&&setScreenReader($currentScreenReader)", null)
                    // P4.2 — same load-race re-push, for window.setReducedMotion.
                    view.evaluateJavascript(
                        "typeof setReducedMotion==='function'&&setReducedMotion($currentReducedMotion)", null)
                    // Per-field flags are pushed in onStartInputView, which may have
                    // run before the page existed — re-deliver them here so password/
                    // never-learn-app gating and per-app vernacular hold from the very
                    // first field. Reuses currentNeverLearnField (item5-x1) rather than
                    // recomputing isSensitiveField alone, so this stays in sync with
                    // the onStartInputView push above.
                    val ei = currentInputEditorInfo
                    view.evaluateJavascript(
                        "typeof setFieldSensitive==='function'&&setFieldSensitive($currentNeverLearnField)", null)
                    view.evaluateJavascript(
                        "typeof setFieldApp==='function'&&setFieldApp(${jsStr(ei?.packageName ?: "")})", null)
                    // Round 22 / E — same load-race re-push, for the "Fix typos" chip's per-field facts.
                    view.evaluateJavascript(
                        "typeof setProofreadField==='function'&&setProofreadField($currentRawTextField,${currentCapsRequest != 0})", null)
                  }.onFailure { android.util.Log.e("Clackpad", "onPageFinished push failed", it) }
                }
                // Serve imported GIF bytes to the panel's <img> tags from app-private
                // storage, so the WebView never needs file:// or content:// access.
                override fun shouldInterceptRequest(
                    view: WebView, request: android.webkit.WebResourceRequest
                ): android.webkit.WebResourceResponse? {
                    val u = request.url
                    if (u.host == "gifs.clackpad.local") {
                        val name = u.lastPathSegment ?: return null
                        val f = java.io.File(gifsDir(), name)
                        if (f.exists() && IntentGuards.isInside(gifsDir(), f)) {
                            return runCatching {
                                android.webkit.WebResourceResponse("image/gif", null, java.io.FileInputStream(f))
                            }.getOrNull()
                        }
                        return null
                    }
                    // Same scheme, for imported stickers.
                    if (u.host == "stickers.clackpad.local") {
                        val name = u.lastPathSegment ?: return null
                        val f = java.io.File(stickersDir(), name)
                        if (f.exists() && IntentGuards.isInside(stickersDir(), f)) {
                            val mime = when (f.extension.lowercase()) {
                                "webp" -> "image/webp"
                                "jpg", "jpeg" -> "image/jpeg"
                                else -> "image/png"
                            }
                            return runCatching {
                                android.webkit.WebResourceResponse(mime, null, java.io.FileInputStream(f))
                            }.getOrNull()
                        }
                        return null
                    }
                    // Bundled language assets, served the same way as GIFs above (modern
                    // WebView blocks file:// fetch of sibling assets outright).
                    if (u.host == "dict.clackpad.local") {
                        val p = u.path ?: ""
                        if (p.startsWith("/defs/")) {
                            val letter = p.removePrefix("/defs/").removeSuffix(".txt")
                            return runCatching { defsShardResponse(letter) }.getOrNull()
                        }
                        // Multilingual dictionary + stroke order, bundled the same way.
                        if (p.startsWith("/ml/")) {
                            return runCatching { mlDictResponse(p.removePrefix("/ml/")) }.getOrNull()
                        }
                        return runCatching { dictFullResponse() }.getOrNull()
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                /**
                 * P1.1 — the WebView's renderer (a separate OS process) can be
                 * killed under memory pressure or crash outright. The default
                 * (returning false / not overriding this at all) takes the
                 * WHOLE IME host process down with it — the user loses the
                 * keyboard entirely until Android relaunches us. Returning
                 * true keeps the host alive so [handleRendererGone] can
                 * recover in place instead.
                 */
                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    // FIX-CRASHES F5a — `detail` used to be accepted and dropped.
                    // didCrash() is the only thing that distinguishes a broken
                    // renderer from a routine OS memory reclaim. Absent detail is
                    // treated as a crash (the conservative reading).
                    val didCrash = runCatching { detail?.didCrash() ?: true }
                        .onFailure { android.util.Log.w("Clackpad", "RenderProcessGoneDetail.didCrash() threw; treating as a crash", it) }
                        .getOrDefault(true)
                    runCatching { handleRendererGone(view ?: this@apply, mode, side, opaque, didCrash) }
                        .onFailure { android.util.Log.e("Clackpad", "renderer-gone recovery failed", it) }
                    return true
                }
            }
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            val sideParam = if (side != null) "&side=$side" else ""
            loadUrl("file:///android_asset/keyboard.html?mode=$mode$sideParam")
        }

    /**
     * P1.3 — like [makeKeyboardWebView], but reuses [warmWebView] when it was
     * pre-built for the exact same (mode, side, opaque) tuple, instead of
     * paying WebView process spin-up + library load again. A mismatched spare
     * is destroyed rather than kept around, so at most one WebView beyond the
     * one actually in use ever exists at a time (never a pool).
     */
    private fun obtainKeyboardWebView(mode: String, side: String?, opaque: Boolean): WebView {
        val warm = warmWebView
        if (warm != null && warmWebViewMode == mode && warmWebViewSide == side && warmWebViewOpaque == opaque) {
            warmWebView = null
            warmWebViewMode = null
            warmWebViewSide = null
            return warm
        }
        if (warm != null) {
            // Pre-warmed for a different mode than what's needed right now —
            // drop it rather than holding two WebViews at once.
            runCatching { warm.destroy() }
            warmWebView = null
            warmWebViewMode = null
            warmWebViewSide = null
        }
        return makeKeyboardWebView(mode, side, opaque)
    }

    /**
     * P1.3 — construct ONE spare WebView ahead of time (application-context-
     * wrapped, not tied to this service instance's window) so the next real
     * keyboard build can skip process spin-up + library load. Never a pool —
     * a no-op if a spare already exists. Skips entirely on low-RAM devices,
     * where a pre-warmed WebView's memory cost isn't worth paying speculatively.
     */
    private fun prewarmWebView() {
        if (warmWebView != null) return
        val am = getSystemService(ACTIVITY_SERVICE) as? android.app.ActivityManager
        if (am?.isLowRamDevice == true) return
        // P8 — a floating keyboard is always the portrait canvas, in either
        // orientation, so pre-warm "port" whenever floating is wanted. `opaque`
        // stays a PURE FUNCTION OF MODE on purpose: float uses opaque = false
        // exactly like docked portrait, which keeps obtainKeyboardWebView's
        // (mode, side, opaque) reuse tuple matching across a float↔dock toggle
        // and leaves warmWebViewOpaque's never-reset quirk latent rather than
        // activating it.
        val mode = if (floatWanted() || !isLandscape()) "port" else "landport"
        val opaque = mode == "landport"
        runCatching {
            warmWebView = makeKeyboardWebView(mode, null, opaque, ctx = applicationContext)
            warmWebViewMode = mode
            warmWebViewSide = null
            warmWebViewOpaque = opaque
        }
    }

    /**
     * P1.1 — central recovery path for a crashed keyboard-WebView renderer
     * process, reached from every WebView's onRenderProcessGone (see
     * [makeKeyboardWebView]). [crashed] is the WebView instance that died;
     * [mode]/[side]/[opaque] are the exact params it was originally built
     * with, so a rebuilt replacement is pixel-for-pixel the same keyboard.
     * The first two crashes this IME instance sees are rebuilt in place; the
     * third+ escalates permanently to the pure-Kotlin P1.2 fallback keyboard
     * for the rest of this instance's life (see the guard this adds to the
     * top of [populateInputView]).
     */
    private fun handleRendererGone(
        crashed: WebView, mode: String, side: String?, opaque: Boolean, didCrash: Boolean = true
    ) {
        if (crashed === warmWebView) {
            // Crashed before it was ever attached/shown — still just a
            // pre-warmed spare, nothing visible to recover. Doesn't count
            // against the session cap below since the user never saw a
            // failure; just discard it.
            android.util.Log.w("Clackpad", "Pre-warmed spare WebView's renderer process gone before use; discarding")
            runCatching { warmWebView?.destroy() }
                .onFailure { android.util.Log.w("Clackpad", "dead spare WebView destroy() failed", it) }
            warmWebView = null; warmWebViewMode = null; warmWebViewSide = null
            return
        }

        // FIX-CRASHES F5b — only genuine crashes count toward the 3-strike cap,
        // and only crashes clustered in time. An OOM kill still rebuilds in place
        // (that path already works perfectly) — it just never condemns the user to
        // the recovery keyboard for something the OS did on purpose.
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (didCrash) {
            // Same ageing rule as [rendererCrashStrikes], applied before this
            // crash is counted so a crash long after the last one starts a fresh
            // burst rather than extending a stale one.
            if (nowMs - lastRendererCrashMs > RENDERER_CRASH_WINDOW_MS) rendererCrashSessionCount = 0
            lastRendererCrashMs = nowMs
            rendererCrashSessionCount++
            android.util.Log.w("Clackpad",
                "WebView renderer process gone — crashed (mode=$mode, crash #$rendererCrashSessionCount in window)")
        } else {
            rendererOomKillCount++
            android.util.Log.w("Clackpad",
                "WebView renderer killed (oom) (mode=$mode, oom kill #$rendererOomKillCount); rebuilding, not counted")
        }

        // Lifetime diagnostic counter — a separate concept from the per-session
        // cap below; purely informational, never read back to change behaviour.
        val p = prefs()
        p.edit().putInt("renderer_crash_total_lifetime",
            p.getInt("renderer_crash_total_lifetime", 0) + 1).apply()

        // Work out exactly where this WebView was attached so a rebuilt
        // instance (or the fallback keyboard) can take the identical slot.
        val wasMain = crashed === mainView
        val wasLeft = crashed === leftStrip
        val wasRight = crashed === rightStrip
        val dockedLayoutParams = crashed.layoutParams
        // P8 — in floating mode the keyboard WebView's parent is floatFrame, not
        // rootContainer. Capture the real parent so the replacement goes back
        // where the dead one was; combined with dockedLayoutParams (which in
        // float mode already carries the frame-relative width/height/topMargin),
        // POSITION AND SIZE SURVIVE A RENDERER CRASH for free.
        val crashedParent = crashed.parent as? ViewGroup

        if (wasLeft || wasRight) {
            runCatching { windowManager.removeView(crashed) }
        } else {
            (crashed.parent as? ViewGroup)?.removeView(crashed)
        }
        runCatching { crashed.destroy() }   // already detached just above (see [retireWebView])
        if (wasMain) mainView = null
        if (wasLeft) leftStrip = null
        if (wasRight) rightStrip = null

        if (rendererCrashStrikes() >= 3) {
            // Give up rebuilding the WebView until the burst ages out — a
            // renderer that keeps dying just burns battery/memory for a keyboard
            // the user can't use anyway. [rendererCrashStrikes] is what lets the
            // user back onto the real keyboard once the crashes stop.
            clackMetric("renderer_gone", 0.0)
            activateFallbackKeyboard("renderer_crashed_3x")
            // HEALTH-RECOVERY H4b non-nagging rule — AT MOST ONE toast per IME
            // instance across all health events. A keyboard that is already failing
            // must not also become a source of repeated interruptions over the
            // user's app; the durable, passive account of what happened is the
            // health card in Settings. This is the one event that gets the toast,
            // because it is the one where the keyboard visibly changes shape
            // underneath the user with no other explanation.
            if (!healthToastShownThisSession) {
                healthToastShownThisSession = true
                Toast.makeText(this, "Clackpad switched to recovery mode after repeated crashes.", Toast.LENGTH_LONG).show()
            }
            return
        }

        // FIX-CRASHES F5c — this construction sat unguarded inside the one
        // function whose entire purpose is keeping the process alive. If the
        // WebView provider is the thing that just died, this throws, and the
        // throw escapes onRenderProcessGone into the framework.
        val fresh = runCatching { makeKeyboardWebView(mode, side, opaque) }
            .onFailure { android.util.Log.e("Clackpad", "renderer rebuild failed", it) }
            .getOrNull()
            ?: run { activateFallbackKeyboard("renderer_rebuild_failed"); return }
        var reattached = true
        when {
            wasMain -> {
                mainView = fresh
                // P8 — crashedParent is floatFrame while floating, rootContainer
                // when docked. Hard-coding rootContainer here would re-add the
                // fresh view as a full-width SIBLING of the float frame.
                (crashedParent ?: rootContainer)?.addView(fresh, dockedLayoutParams
                    ?: FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            wasLeft -> {
                leftStrip = fresh
                overlayShown = true
                runCatching { windowManager.addView(fresh, landParams()) }
            }
            wasRight -> {
                rightStrip = fresh
                overlayShown = true
                runCatching { windowManager.addView(fresh, landParams()) }
            }
            else -> {
                // Couldn't identify which slot this crashed view occupied
                // (shouldn't happen in practice) — don't leak an unattached
                // WebView.
                runCatching { fresh.destroy() }
                reattached = false
            }
        }
        clackMetric("renderer_gone", if (reattached) 1.0 else 0.0)
        // Pre-warm a fresh spare for next time now that we've paid the
        // rebuild cost once already.
        if (reattached) prewarmWebView()
    }

    // ──────────────────────────────────────────────
    // SharedPreferences helpers
    // ──────────────────────────────────────────────

    /** Read the keyboard height multiplier (portrait only). Default 1.0. */
    private fun readHeightMult(): Float =
        getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .getFloat("height_mult", 1.0f)

    /** Read the saved colorway key. Default "black" (all-black is the default look). */
    private fun getColorway(): String =
        getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .getString("colorway", "black") ?: "black"

    private fun prefs() = getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    // ──────────────────────────────────────────────
    // FIX-CRASHES F4a — type-safe SharedPreferences reads.
    //
    // SharedPreferences.getInt/getFloat/getBoolean/getString throw
    // ClassCastException when the stored entry is a different type than the
    // getter asks for. That is not hypothetical here: applyConfigJsonText()
    // writes whatever type an imported .clackpad.json declares, and a config
    // file is hand-editable, shareable, untrusted input. One wrong-typed entry
    // makes buildConfigJson()/portraitCanvasHeight() throw on EVERY attempt to
    // show the keyboard — and because the bad value is persisted, forever.
    // Degrading one setting to its default is strictly better than losing the
    // keyboard, so every read on the keyboard-build path goes through these.
    // ──────────────────────────────────────────────
    private fun prefInt(p: SharedPreferences, k: String, d: Int): Int =
        runCatching { p.getInt(k, d) }
            .getOrElse { android.util.Log.w("Clackpad", "pref '$k' is not an Int; using default $d"); d }
    private fun prefFloat(p: SharedPreferences, k: String, d: Float): Float =
        runCatching { p.getFloat(k, d) }
            .getOrElse { android.util.Log.w("Clackpad", "pref '$k' is not a Float; using default $d"); d }
    private fun prefBool(p: SharedPreferences, k: String, d: Boolean): Boolean =
        runCatching { p.getBoolean(k, d) }
            .getOrElse { android.util.Log.w("Clackpad", "pref '$k' is not a Boolean; using default $d"); d }
    private fun prefStr(p: SharedPreferences, k: String, d: String): String =
        runCatching { p.getString(k, d) ?: d }
            .getOrElse { android.util.Log.w("Clackpad", "pref '$k' is not a String; using default"); d }

    /**
     * Durable, plain-language record of a keyboard degradation the user could
     * actually see. Deliberately independent of any crash reporter: the
     * failures that matter most on this path are NON-FATAL (a renderer that is
     * attached, correctly sized and painting nothing), so no throwable and no
     * ApplicationExitInfo record exists for them.
     *
     * HEALTH-RECOVERY H4a — the body. Every failure signal this service produces
     * was invisible in a release build before it: `usingFallback` was write-only,
     * clackMetric() compiles to a no-op (CLACKPAD_DEBUG_METRICS is hardcoded false
     * for release), and Log.w/Log.e is not something a Play user can retrieve. A
     * SharedPreferences row survives the IME process death that usually follows,
     * and SettingsActivity.healthCard() is what turns it into a sentence the user
     * can read — the answer to "going to Clackpad didn't tell me anything".
     *
     * Recorded, never reported: nothing here leaves the device, ever. The Share
     * button on the health card is an ACTION_SEND hand-off behind an explicit tap.
     *
     * Never throws (the callers include a JavaBridge-thread post and the fallback
     * path itself) and never touches the UI — a degradation must not be able to
     * cause a second one.
     */
    private fun recordKeyboardHealth(reason: String) {
        runCatching {
            android.util.Log.w("Clackpad", "keyboard health: $reason")
            val p = prefs()
            val e = p.edit()
                .putString("kb_health_last_reason", reason)
                .putLong("kb_health_last_ms", System.currentTimeMillis())
                // Per-reason lifetime tallies. prefInt (not getInt) because a
                // poisoned/imported pref of the wrong type must not make the act of
                // RECORDING a failure throw its own — see FIX-CRASHES F4.
                .putInt("kb_health_count_$reason", prefInt(p, "kb_health_count_$reason", 0) + 1)
                .putInt("kb_health_renderer_crashes", rendererCrashSessionCount)
                .putInt("kb_health_renderer_oom", rendererOomKillCount)
            // POST-MORTEM P2 — DURABILITY, which this ledger quietly did not have.
            // apply() hands the write to a background thread and returns; a SIGKILL
            // arriving before that thread flushes loses it completely. The failures
            // recorded here are exactly the ones a kill tends to follow — a
            // renderer that has died three times, a WebView that could not be
            // built, a keyboard that never drew — so "the process survived long
            // enough to record it" was doing more work in this design than anyone
            // intended, and a lost write is indistinguishable from the silence the
            // owner reported.
            //
            // commit() is synchronous, so it is chosen per reason rather than
            // blanket: js_error is a page-level notice that can arrive repeatedly
            // while the keyboard is perfectly usable, and turning that into a
            // synchronous disk write on the main thread would trade a rare lost
            // record for typing jank. Everything else is a degradation the user can
            // see, happens at most a handful of times, and is worth the few
            // milliseconds.
            if (reason == "js_error") e.apply() else e.commit()
        }.onFailure { android.util.Log.e("Clackpad", "recordKeyboardHealth('$reason') failed", it) }
    }

    /**
     * FIX-CRASHES F7 — retire a WebView in the order Android actually requires:
     * remove it from the view system FIRST, then destroy(). An attached,
     * destroyed WebView can abort natively on the next measure/draw pass, and
     * two of the four teardown sites here were destroying while still attached.
     * [handleRendererGone] already did it in this order; this carries that
     * ordering to every site. Never throws.
     */
    private fun retireWebView(v: WebView?) {
        if (v == null) return
        runCatching { (v.parent as? ViewGroup)?.removeView(v) }
            .onFailure { android.util.Log.w("Clackpad", "retireWebView: detach failed", it) }
        runCatching { v.destroy() }
            .onFailure { android.util.Log.w("Clackpad", "retireWebView: destroy() failed", it) }
    }

    /** App-private folder holding the user's imported GIFs (the "My GIFs" set). */
    private fun gifsDir(): java.io.File =
        java.io.File(filesDir, "gifs").apply { if (!exists()) mkdirs() }

    /** App-private folder holding the user's imported stickers (the "My Stickers" set). */
    private fun stickersDir(): java.io.File =
        java.io.File(filesDir, "stickers").apply { if (!exists()) mkdirs() }

    /**
     * Portrait canvas height in 1637-wide design units. MUST match
     * keyboard.html computeLayout():
     *   TH=114, LIP=20, BEZEL=40, three fret bars of fretH,
     *   key rows scaled by keyH (R1=112, R2=108, R3=112),
     *   optional punc row (80*keyH), optional chin.
     */
    private fun portraitCanvasHeight(): Double {
        val p = prefs()
        // No-fret styles (candy/jelly/holo…) use the user's inter-row spacing
        // instead of the fret height (keyboard.html: fh=fretsOn()?fretH:rowGap).
        val fretH   = if (KbConfig.keyStyle(p) in KbConfig.NO_FRET_STYLES) prefInt(p, "row_gap", 8).coerceIn(0, 60)
                      else prefInt(p, "fret_h", 28)
        val keyH    = prefFloat(p, "key_h", 1.2f).toDouble()
        val chinOn  = prefBool(p, "chin_on", false)
        val chinH   = prefInt(p, "chin_h", 64)
        val puncRow = prefBool(p, "punc_row", false)
        val symRow  = prefBool(p, "sym_row", false)
        val adpRow  = prefBool(p, "adaptive_row", false)
        val pro     = prefBool(p, "pro_unlocked", false)
        // Free builds always carry the chin watermark.
        val chinShown = chinOn || !pro
        // R1(112)+R2(108)+R3(112)=332; adaptive +84; sym +88; punc +80 (all *keyH)
        val keyRows = 332.0 +
            (if (adpRow) 84.0 else 0.0) +
            (if (symRow) 88.0 else 0.0) +
            (if (puncRow) 80.0 else 0.0)
        // 3 base frets + one extra fret above each optional row that's shown
        val frets = 3 + (if (adpRow) 1 else 0) + (if (symRow) 1 else 0) + (if (puncRow) 1 else 0)
        // Top bands: SUGG_H tracks suggSize tightly (matches keyboard.html
        // computeLayout), FUNC_H=138. base = SUGG_H + FUNC_H + LIP(20) + BEZEL(40).
        val ss = prefFloat(p, "sugg_size", 1.0f).coerceIn(1.0f, 1.7f)
        val suggH = if (!prefBool(p, "sugg_row", true)) 0 else Math.round(62.0 * ss) + 44
        // Optional breathing room above/below the trackpad (function) row.
        val padTop = prefInt(p, "pad_gap_top", 0).coerceIn(0, 120)
        val padBot = prefInt(p, "pad_gap_bottom", 0).coerceIn(0, 120)
        // The pad/orb needs real clearance above the function row to pop out without
        // clipping (see keyboard.html computeLayout's MIN_POP_CLEARANCE) — enforce the
        // same floor here so this always matches the JS-computed canvas height exactly,
        // even with the suggestion row off (this was the "turning off suggestions
        // pushes the keyboard out of frame" bug: this container went shorter than
        // the JS content it hosts, clipping the bottom rows).
        val funcY = Math.max(suggH + padTop, 140)
        val topBands = funcY + 138 + 40 + padBot   // top lip removed
        return topBands + frets * fretH + keyH * keyRows + (if (chinShown) chinH else 0)
    }

    /** JSON config pushed to keyboard.html via applyConfig(). */
    private fun buildConfigJson(): String {
        val p = prefs()
        val cw           = (prefStr(p, "colorway", "black") ?: "black")
        val fretCw       = (prefStr(p, "fret_colorway", "silver") ?: "silver")
        val rails        = prefBool(p, "rails_on", false)
        val railShape    = (prefStr(p, "rail_shape", "round") ?: "round")
        val iconGlow     = prefBool(p, "icon_glow", true)
        val fretH        = prefInt(p, "fret_h", 28)
        val keyH         = prefFloat(p, "key_h", 1.2f)
        val chinOn       = prefBool(p, "chin_on", false)
        val chinH        = prefInt(p, "chin_h", 64)
                // ── Pro clamps: gated perks are enforced at the source of truth, not just
        // in the Settings UI — a stale pref (set pre-refund, or hand-edited)
        // can't smuggle a Pro perk into a free build. ──
        val proNow       = prefBool(p, "pro_unlocked", false)
        val chinText     = (prefStr(p, "chin_text", "") ?: "").let { if (proNow) it else "" }
            .replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "")
        val chinHints    = prefBool(p, "chin_hints", true)
        val pad          = prefBool(p, "toolbar_pad", false)
        val autocap      = prefBool(p, "autocap_on", true)
        val dblspace     = prefBool(p, "dblspace_on", true)
        val autocorrect  = prefBool(p, "autocorrect_on", true)
        val longpress    = prefInt(p, "longpress_ms", 400)
        val dblTapMs     = prefInt(p, "dbltap_ms", 300)
        val tbLively     = proNow && prefBool(p, "trackball_lively", false)
        val landLayout   = (prefStr(p, "land_layout", "console") ?: "console")
        val landSplit    = prefFloat(p, "land_split", 1.0f).coerceIn(0.7f, 1.3f)
        val layout       = (prefStr(p, "layout", "qwerty") ?: "qwerty")
        val layoutGeometry = KbConfig.layoutGeometry(p)
        val customGrid   = KbConfig.customGridJson(p)
        val enterAction  = (prefStr(p, "enter_action", "auto") ?: "auto")
        val puncRow      = prefBool(p, "punc_row", false)
        val symRow       = prefBool(p, "sym_row", false)
        val popup        = prefBool(p, "popup_on", true)
        val vibrate      = prefBool(p, "vibrate_on", true)
        val trackpadMode = (prefStr(p, "trackpad_mode", "optical") ?: "optical")
        val tbColor      = (prefStr(p, "trackball_color", "#8E7BFF") ?: "#8E7BFF")
                              .replace("\\", "").replace("\"", "")
        val tpadCw       = (prefStr(p, "trackpad_colorway", "dark") ?: "dark")
        val tbChrome     = (prefStr(p, "trackball_chrome", "silver") ?: "silver")
        val oneHandMult  = prefInt(p, "one_hand_mult", 0)
        val oneHandSide  = (prefStr(p, "one_hand_side", "right") ?: "right")
        val oneHandGesture = prefBool(p, "one_hand_gesture", false)
        val altGlyphs    = prefBool(p, "os7_sym", true)
        val suggSize     = prefFloat(p, "sugg_size", 1.0f)
        val suggRow      = prefBool(p, "sugg_row", true)
        val stripOrder   = (prefStr(p, "strip_order", "shift,sym,emoji,tools,clip,punct") ?: "shift,sym,emoji,tools,clip,punct")
        val rowItems     = KbConfig.rowItems(p)
        val adaptiveRow  = prefBool(p, "adaptive_row", false)
        val portCursor   = (prefStr(p, "port_cursor", "pad") ?: "pad")
        val joyStyle     = (prefStr(p, "joy_style", "analog") ?: "analog")
        val padBloom     = (prefStr(p, "pad_bloom", "keyboard") ?: "keyboard")
        val padGapTop    = prefInt(p, "pad_gap_top", 0).coerceIn(0, 120)
        val padGapBottom = prefInt(p, "pad_gap_bottom", 0).coerceIn(0, 120)
        val padSens      = prefFloat(p, "pad_sens", 1.0f).coerceIn(0.4f, 2.2f)
        val padAccel     = prefFloat(p, "pad_accel", 0.5f).coerceIn(0.0f, 1.0f)
        val padSelGest   = prefBool(p, "pad_select_gestures", true)
        val multiGest    = prefBool(p, "multi_gestures", true)
        // P5.1 — small badge on the cursor pad that opens the trackpad editing-mode
        // overlay (see docs/BRIDGE.md's P5.1 entry). The pad's own long-press is
        // the other, always-on entry point and isn't gated by this flag — this one
        // only controls the badge's DISCOVERABILITY. On by default.
        val acStrength   = (prefStr(p, "ac_strength", "balanced") ?: "balanced")
        val userWords    = (prefStr(p, "user_words", "") ?: "").replace("\\", "").replace("\\", "").replace("\"", "")
        val noCorrect    = (prefStr(p, "no_correct", "") ?: "").replace("\\", "").replace("\\", "").replace("\"", "")
        val dictPacks    = KbConfig.dictPacks(p)
        val ambientGlyph = prefBool(p, "ambient_glyph", false)
        val modSymbols   = prefBool(p, "mod_symbols", false)
        val ctrlCombos   = KbConfig.ctrlCombosJson(p)
        val ctrlShiftCombos = KbConfig.ctrlShiftCombosJson(p)
        val keySound     = (prefStr(p, "key_sound", "off") ?: "off").let { if (it == "custom" && !proNow) "off" else it }
        val capSize      = prefFloat(p, "cap_size", 1.0f).coerceIn(0.75f, 1.15f)
        val rowGap       = prefInt(p, "row_gap", 8).coerceIn(0, 60)
        fun gest(k: String, def: String) = (prefStr(p, k, def) ?: def)
        val g2u = gest("gest_2up", "volume");    val g2d = gest("gest_2down", "volume")
        val g2l = gest("gest_2left", "wordjump"); val g2r = gest("gest_2right", "wordjump")
        val gpi = gest("gest_pinch_in", "none"); val gpo = gest("gest_pinch_out", "none")
        val g3u = gest("gest_3up", "none");      val g3d = gest("gest_3down", "none")
        // Candy/Jellybean/Blocky are parked; clamp any stuck value to soft.
        val keyStyle     = (prefStr(p, "key_style", "soft") ?: "soft")
            .let { if (it in KbConfig.KEY_STYLES) it else "soft" }
        val holoTpadDiscreet = prefBool(p, "holo_tpad_discreet", false)
        val legendStyle  = KbConfig.legendStyle(p)
        val spaceAnim    = KbConfig.spaceAnim(p)
        val chinMode     = KbConfig.chinMode(p)
        val keyLightEffect = KbConfig.keyLightEffect(p)
        val keyLightColor  = (prefStr(p, "key_light_color", "") ?: "").replace("\\", "").replace("\"", "")
        val modTint        = prefBool(p, "mod_tint", false)
        val smartPaste     = prefBool(p, "smart_paste", true)
        val inlineCalc     = prefBool(p, "inline_calc", true)
        val autoIndent     = prefBool(p, "auto_indent", true)
        val smartChips     = prefBool(p, "smart_chips", true)
        val glideColor   = (prefStr(p, "glide_color", "") ?: "").replace("\\", "").replace("\"", "")
        val glideLen     = prefFloat(p, "glide_len", 1.0f)
        val swipeAcross  = (prefStr(p, "swipe_across", "glide") ?: "glide")
        val autoPair     = prefBool(p, "auto_pair", true)
        val listContinue = prefBool(p, "list_continue", true)
        val altGesture   = (prefStr(p, "alt_gesture", "hold") ?: "hold")
        val primaryColor = (prefStr(p, "primary_color", "#f2f2f2") ?: "#f2f2f2").replace("\\", "").replace("\"", "")
        val primaryEffect= (prefStr(p, "primary_effect", "none") ?: "none")
        val altColor     = (prefStr(p, "alt_color", "") ?: "").replace("\\", "").replace("\"", "")
        val altEffect    = (prefStr(p, "alt_effect", "none") ?: "none")
        // App-aware profiles (value-add): a per-app accent-colour override for the
        // currently focused app, layered on top of the user's chosen glow colour.
        val glowColor    = (appProfileColorFor(currentPkg)
            ?: (prefStr(p, "glow_color", "#8E7BFF") ?: "#8E7BFF")).replace("\\", "").replace("\"", "")
        val glyphBright  = prefFloat(p, "glyph_bright", 1.0f)
        val capsOnKeys   = prefBool(p, "caps_on_keys", true)
        val capsBar      = prefBool(p, "caps_bar", true)
        val capsMode     = (prefStr(p, "caps_mode", "battery") ?: "battery")
        val capsColor    = (prefStr(p, "caps_color", "#3DA5FF") ?: "#3DA5FF").replace("\\", "").replace("\"", "")
        val battHiCol    = (prefStr(p, "batt_high_color", "#54E0B0") ?: "#54E0B0").replace("\"", "")
        val battMidCol   = (prefStr(p, "batt_mid_color", "#FFA43D") ?: "#FFA43D").replace("\"", "")
        val battLoCol    = (prefStr(p, "batt_low_color", "#FF5C5C") ?: "#FF5C5C").replace("\"", "")
        val battHigh     = prefInt(p, "batt_high", 60)
        val battLow      = prefInt(p, "batt_low", 25)
        val chinBg       = (prefStr(p, "chin_bg", "") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
        val chinStickers = (prefStr(p, "chin_stickers", "[]") ?: "[]").replace("\\", "\\\\").replace("\"", "\\\"")
        val padTint      = (prefStr(p, "pad_tint", "") ?: "").replace("\\", "").replace("\"", "")
        val cursorColor  = (prefStr(p, "cursor_color", "") ?: "").let { if (it.startsWith("marble:") && !proNow) "" else it }.replace("\\", "").replace("\"", "")
        val cursorRing   = (prefStr(p, "cursor_ring", "") ?: "").replace("\\", "").replace("\"", "")
        val proUnlocked  = prefBool(p, "pro_unlocked", false)
        // P4.2 — manual reduced-motion override (Settings ▸ Keys ▸ Accessibility).
        // ORed with the live OS signal JS-side (see motionReduced() in
        // keyboard.html) — either one silences board lighting, the spacebar/CAPS
        // underglow pulse, glide trails, and the chin's rotating tips.
        val reducedMotion = prefBool(p, "reduced_motion", false)
        val aiAvailable  = AiEngine.isSupported(this) || RemoteAi.enabled(p) || localModelEnabled(p)
        val aiPredict    = prefBool(p, "ai_predict", true)
        val aiComplete   = prefBool(p, "ai_complete", false)
        val gifOnline    = RemoteGif.enabled(p)
        val lang2        = (prefStr(p, "lang2", "off") ?: "off")
        val dictLang     = (prefStr(p, "dict_lang", "en") ?: "en")
        // Quick-pull reveal style, on-device vernacular learning, opt-in status
        // glyphs and the trackpad click-button mode. These reached KbConfig's
        // PREVIEW json but never this one, so the Settings preview honoured them
        // while the real keyboard silently fell back to the JS defaults — the two
        // builders have to stay in lock-step or a setting is only half-wired.
        // Never explicitly chosen: default the reveal to whichever preset actually
        // reads well against the current case colour, rather than one fixed
        // default for everyone — smoke's black haze disappears into a black case
        // the same way fog's white mist would wash out on silver.
        val quickPullDefault = when (cw) { "black" -> "smoke"; "silver" -> "fog"; else -> "glow" }
        val quickPullFx  = (prefStr(p, "quick_pull_fx", quickPullDefault) ?: quickPullDefault)
            // "smoke" is the dark counterpart to "glow" (front-end class .fx-smoke);
            // both builders must accept it or the picker silently falls back to fog.
            .let { if (it == "fog" || it == "glow" || it == "smoke" || it == "material") it else "fog" }
        val vernacular   = prefBool(p, "vernacular_on", true)
        val stateGlyphs  = prefBool(p, "state_glyphs", false)
        val tpClickMode  = (prefStr(p, "tp_click_mode", "") ?: "")
            .let { if (it == "mouse" || it == "shortcuts") it else "" }
        val snippets     = KbConfig.snippetsJson(prefStr(p, "snippets", "") ?: "")
        val voiceHold    = prefBool(p, "voice_hold_mode", false)
        val navLabelMode = (prefStr(p, "nav_label_mode", "both") ?: "both")
        val navBarLayout = (prefStr(p, "nav_bar_layout", "hfixed") ?: "hfixed")
        val navFixedTabsCsv = (prefStr(p, "nav_fixed_tabs", "") ?: "")
        // item9-b: unified default -- see KbConfig.buildConfigJson's own note.
        val navFixedTabs = (if (navFixedTabsCsv.isBlank()) listOf("clip","gif","sym","ai","sticker","voice","define")
            else navFixedTabsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() })
            .joinToString(",", "[", "]") { "\"$it\"" }
        val speechEcho   = (prefStr(p, "speech_echo", "off") ?: "off")
        val translateLang = (prefStr(p, "translate_lang", "es") ?: "es")
        // Auto-translate is a Pro perk ("On-device AI tools where supported"), so a
        // pref left over from a refunded/expired unlock can't keep it running.
        val autoTranslate = (prefStr(p, "auto_translate", "off") ?: "off").let { if (proNow) it else "off" }
        // P2.2 — clip-history retention window ("off"|"1h"|"24h"|"7d"). Enforcement
        // itself is server-side (purgeExpiredClips()); JS doesn't currently act on
        // this value, it's exposed purely so keyboard.html/Settings preview stay
        // consistent with every other [CFG] key living in this one JSON blob.
        val clipExpiry   = (prefStr(p, "clip_expiry", "24h") ?: "24h")
        // Phase 6 — typing intelligence. Pure client-side/JS conveniences (like
        // autocorrect/autocap above), not privacy boundaries. NOTE: there is no
        // separate "personalize"/"personalize_on" key here — P6.1's PersonalDict
        // was the same feature as 6e's "Your Vernacular" built twice (both
        // claimed the "learned_words" pref and a learnedWords() bridge method);
        // 6e won and PersonalDict.kt is deleted — see the comment above
        // AndroidBridge's old learnWord()/learnedWords() site and
        // ARCHITECTURE_NOTES.md §13. The real privacy boundary is
        // currentPrivateMode gating [isSensitiveField] / the vernacular learner
        // itself, not a config flag.
        val localProof   = prefBool(p, "proofread_on", true)     // P6.2 — deterministic proofread chip
        val touchCal     = prefBool(p, "touch_cal_on", true)     // P6.4 — adaptive touch calibration
        // 6e/layer-2 — Your Vernacular pairs. vernacular/stateGlyphs/tpClickMode
        // are already declared above (see the lock-step bug-fix comment there);
        // vernPairs is the one additional key PR#7 introduced alongside them.
        val vernPairs    = prefBool(p, "vernacular_pairs_on", true)
        // P8.1 — typed-content recovery window ("off"|"60s"|"5m", default "off").
        // Unlike clipExpiry above, JS DOES act on this one: it picks between the
        // Recovery tab's live list and its "turn this on in Settings" explainer.
        // Enforcement is entirely server-side regardless (recoveryArmed() /
        // purgeExpiredRecoveryLocked()); this key is a rendering hint, not a gate.
        val recoveryWin  = (prefStr(p, "recovery_window", "off") ?: "off")
        // P8 — read straight from the pref; see the emit site below for why.
        val floatPresetCfg = (prefStr(p, "float_preset", "2")?.toIntOrNull() ?: 2).coerceIn(0, 2)
        return """{"colorway":"$cw","fretColorway":"$fretCw","rails":$rails,"railShape":"$railShape","iconGlow":$iconGlow,"fretH":$fretH,"keyH":$keyH,""" +
            """"chin":$chinOn,"chinText":"$chinText","chinH":$chinH,"chinMode":"$chinMode","chinHints":$chinHints,"toolbarPad":$pad,""" +
            """"autocap":$autocap,"dblspace":$dblspace,"autocorrect":$autocorrect,"longpressMs":$longpress,"dblTapMs":$dblTapMs,""" +
            """"trackballLively":$tbLively,"landLayout":"$landLayout","landSplit":$landSplit,"layout":"$layout","layoutGeometry":"$layoutGeometry","customGrid":$customGrid,"enterAction":"$enterAction",""" +
            """"puncRow":$puncRow,"symRow":$symRow,"adaptiveRow":$adaptiveRow,"popup":$popup,"vibrate":$vibrate,""" +
            """"trackpadMode":"$trackpadMode","trackballColor":"$tbColor",""" +
            """"trackpadColorway":"$tpadCw","trackballChrome":"$tbChrome",""" +
            """"oneHandMult":$oneHandMult,"oneHandSide":"$oneHandSide","oneHandGesture":$oneHandGesture,"altGlyphs":$altGlyphs,"suggSize":$suggSize,"suggRow":$suggRow,"stripOrder":"$stripOrder","rowItems":"$rowItems",""" +
            """"portCursor":"$portCursor","joyStyle":"$joyStyle","quickPullFx":"$quickPullFx","padBloom":"$padBloom","padGapTop":$padGapTop,"padGapBottom":$padGapBottom,"padSens":$padSens,"padAccel":$padAccel,"padSelectGestures":$padSelGest,"multiGestures":$multiGest,"ambientGlyph":$ambientGlyph,"modSymbols":$modSymbols,"ctrlCombos":$ctrlCombos,"ctrlShiftCombos":$ctrlShiftCombos,"keySound":"$keySound","keyStyle":"$keyStyle","holoTpadDiscreet":$holoTpadDiscreet,"legendStyle":"$legendStyle","spaceAnim":"$spaceAnim","keyLightEffect":"$keyLightEffect","keyLightColor":"$keyLightColor","modTint":$modTint,"reducedMotion":$reducedMotion,"smartPaste":$smartPaste,"inlineCalc":$inlineCalc,"autoIndent":$autoIndent,"smartChips":$smartChips,"colorBlindSim":"none","capSize":$capSize,"rowGap":$rowGap,"gest2up":"$g2u","gest2down":"$g2d","gest2left":"$g2l","gest2right":"$g2r","gestPinchIn":"$gpi","gestPinchOut":"$gpo","gest3up":"$g3u","gest3down":"$g3d","glideColor":"$glideColor","glideLen":$glideLen,"swipeAcross":"$swipeAcross","autoPair":$autoPair,"listContinue":$listContinue,"altGesture":"$altGesture","primaryColor":"$primaryColor","primaryEffect":"$primaryEffect","altColor":"$altColor","altEffect":"$altEffect","glowColor":"$glowColor","glyphBright":$glyphBright,"capsOnKeys":$capsOnKeys,"capsBar":$capsBar,"capsMode":"$capsMode","capsColor":"$capsColor","battHighColor":"$battHiCol","battMidColor":"$battMidCol","battLowColor":"$battLoCol","battHigh":$battHigh,"battLow":$battLow,"chinBg":"$chinBg","chinStickers":"$chinStickers","chinEdit":false,"padTint":"$padTint","cursorColor":"$cursorColor","cursorRing":"$cursorRing","proUnlocked":$proUnlocked,""" +
            """"aiAvailable":$aiAvailable,"aiPredict":$aiPredict,"aiComplete":$aiComplete,"gifOnlineEnabled":$gifOnline,""" +
            """"codeMode":$currentCodeMode,"lang2":"$lang2","dictLang":"$dictLang","vernacular":$vernacular,"vernPairs":$vernPairs,"stateGlyphs":$stateGlyphs,"tpClickMode":"$tpClickMode","acStrength":"$acStrength","dictPacks":"$dictPacks","userWords":"$userWords","noCorrect":"$noCorrect","snippets":$snippets,"clipExpiry":"$clipExpiry",""" +
            """"localProofread":$localProof,"touchCal":$touchCal,"recoveryWindow":"$recoveryWin",""" +
            """"voiceHoldMode":$voiceHold,"navLabelMode":"$navLabelMode","navBarLayout":"$navBarLayout","navFixedTabs":$navFixedTabs,"speechEcho":"$speechEcho","translateLang":"$translateLang","autoTranslate":"$autoTranslate",""" +
            // P8 — deliberately the RUNTIME floatActive, not the float_mode pref:
            // JS uses this to suppress one-handed mode, and that suppression must
            // match what is actually on screen (the pref can be on while policy —
            // TalkBack, fallback mode — has us docked).
            //
            // floatPreset conversely reads the PREF, not the floatPreset field:
            // onStartInputView's reuse path calls pushConfig() BEFORE
            // relayoutDockedHeight() → relayoutFloat() → loadFloatPrefs(), so
            // the field can be one push stale after a Settings-side change. The
            // pref is the single source of truth for both this and the Kotlin
            // chrome bar (see loadFloatPrefs for why it's a String pref).
            """"floatMode":$floatActive,"floatPreset":$floatPresetCfg,""" +
            // FIX-CRASHES F1 verify — debug-only fault injector for keyboard.html's
            // buildLandPort(). Hard-gated on the same BuildConfig constant as the
            // Settings toggle that writes the pref, so this is the literal `false`
            // in every release build and the throw in JS is unreachable there.
            """"faultLandPort":${BuildConfig.CLACKPAD_DEBUG_METRICS && prefBool(p, "debug_fault_landport", false)},""" +
            """"inputMode":"$currentInputMode"}"""
    }

    // stage3/RISK 10 — the private duplicate of KbConfig.snippetsJson that used
    // to live here was byte-for-byte identical to the shared one (diffed before
    // deleting); the config-string builder above now calls KbConfig.snippetsJson
    // directly so the two can never drift apart again.

    private fun sendArrow(direction: String) {
        val ic = currentInputConnection ?: return
        val keyCode = when (direction) {
            "N" -> KeyEvent.KEYCODE_DPAD_UP
            "S" -> KeyEvent.KEYCODE_DPAD_DOWN
            "W" -> KeyEvent.KEYCODE_DPAD_LEFT
            "E" -> KeyEvent.KEYCODE_DPAD_RIGHT
            else -> return
        }
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun stopJoyRepeat() {
        currentJoyDir = ""
        joyRepeat?.let { handler.removeCallbacks(it) }
        joyRepeat = null
    }
}
