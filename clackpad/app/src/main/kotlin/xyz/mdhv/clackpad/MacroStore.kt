package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences

/**
 * WAVE D — NATIVE MACRO STORE. `SharedPreferences`-backed replacement for
 * keyboard.html's `clackpad_macros` localStorage entry
 * (`getMacros()`/`saveMacro()`/`deleteMacro()`, HorizKeebService.kt-adjacent
 * JS ~12492-12501): persists the list a user has recorded via
 * [ToolsTabMacro], across app restarts, in the SAME `"clackpad_prefs"` file
 * every other native prefs reader/writer in this app already uses (see
 * `HorizKeebService.kt`'s own `getSharedPreferences("clackpad_prefs", ...)`
 * call sites) rather than a bespoke file — one macro list under one new key
 * ([KEY_MACROS]) is a trivially small addition to share.
 *
 * NOT MIGRATED FROM THE WEBVIEW. `keyboard.html`'s `clackpad_macros` lives
 * in the WebView's OWN `localStorage`, a separate, WebView-engine-managed
 * data store this native class has no read access to (and, going forward,
 * every native surface bypasses the WebView entirely — there is no
 * `WebView.evaluateJavascript` bridge left to fetch it through once the
 * native Macros tab is what's actually shown). A user who recorded macros
 * on the old WebView tools panel and then upgrades to the native one will
 * see an empty Saved Macros list here and needs to re-record them. This is
 * a known, one-time, one-directional loss — flagged prominently in this
 * wave's own report rather than silently accepted.
 *
 * SHAPE: see [MacroMath.encodeMacros]/[MacroMath.decodeMacros] for exactly
 * why the on-disk JSON here is an ARRAY of `{name,steps}`, not
 * `clackpad_macros`'s own OBJECT-keyed-by-name shape — a second reason,
 * beyond the "no read access" one above, that the two stores could not be
 * migrated into each other even if they shared a process.
 */
class MacroStore(context: Context) {

    companion object {
        const val PREFS_NAME = "clackpad_prefs"
        const val KEY_MACROS = "macros_v1"
    }

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Every saved macro, in save order (oldest first — matches
     *  `Object.keys()`'s de-facto insertion-order iteration the JS list
     *  relies on, made an explicit contract here instead of an accident of
     *  engine behaviour). */
    fun list(): List<MacroMath.Macro> = MacroMath.decodeMacros(runCatching { prefs.getString(KEY_MACROS, null) }.getOrNull() ?: "[]")   // a wrong-typed pref reads as "no macros"

    /** One macro by [name], or `null` if there is none. */
    fun get(name: String): MacroMath.Macro? = list().firstOrNull { it.name == name }

    /**
     * Save [steps] under [name] — mirrors `saveMacro(name,steps)`
     * (HorizKeebService.kt-adjacent JS ~12493-12496): an existing macro with
     * the same [name] is REPLACED (its old save-order position is lost —
     * same as the JS's plain `all[name]=steps` object overwrite), a new
     * [name] is appended at the end.
     */
    fun save(name: String, steps: List<MacroMath.MacroStep>) {
        val existingIdx = list().indexOfFirst { it.name == name }
        val current = list()
        val updated = if (existingIdx >= 0) {
            current.toMutableList().also { it[existingIdx] = MacroMath.Macro(name, steps) }
        } else {
            current + MacroMath.Macro(name, steps)
        }
        persist(updated)
    }

    /** Remove the macro named [name], if any. Mirrors `deleteMacro(name)`
     *  (HorizKeebService.kt-adjacent JS ~12498-12501). */
    fun delete(name: String) {
        persist(list().filterNot { it.name == name })
    }

    private fun persist(macros: List<MacroMath.Macro>) {
        prefs.edit().putString(KEY_MACROS, MacroMath.encodeMacros(macros)).apply()
    }
}

/**
 * WAVE D — NATIVE MACRO RECORDER. Replaces keyboard.html's
 * `macroInstallHooks()`/`macroRecording`/`macroSteps` trio (HorizKeebService.kt-
 * adjacent JS ~12475-12491): where the JS monkey-patches `bridge.<method>`
 * itself so every call already flowing through the ONE `AndroidBridge`
 * object is transparently observed, NATIVE HAS NO SINGLE CHOKEPOINT LIKE
 * THAT — commit/delete/cursor calls in a native IME are ordinary Kotlin
 * method calls on whatever object currently owns the `InputConnection`, not
 * dynamic-dispatch calls through one shared, monkey-patchable bridge. So
 * this object cannot install itself the way the JS does: every native call
 * site that performs one of [MacroMath.HOOK_METHODS]'s six actions must
 * itself call [record] alongside doing the real work.
 *
 * EXACT INTEGRATION HOOKS (the IME-wiring wave's job, not this one's — Wave
 * D tabs may only ADD to [ToolsHost], never touch `HorizKeebService.kt`):
 * wherever the native keyboard's own commit/delete/cursor code path calls
 * the SAME primitive `AndroidBridge.commitText`/`.typeKey`/`.deleteBack`/
 * `.deleteForward`/`.moveCursor`/`.moveCursorVert`/`.selectExtend` already
 * perform (HorizKeebService.kt ~996/1206/1245/1277/1297/1314/1512), add one
 * line: `MacroRecorder.record("<method>", <same args>)` — BEFORE or AFTER
 * the real `InputConnection` work, order doesn't matter since [record] only
 * appends to an in-memory list. Concretely, once a native (non-WebView)
 * typing path exists, that is: the native letter/digit key handler
 * (`commitText`/`typeKey`), the native backspace/forward-delete handler
 * (`deleteBack`/`deleteForward`), and the native cursor-move / trackpad-drag
 * / shift-drag-select handlers (`moveCursor`/`moveCursorVert`/
 * `selectExtend`). A call made through [ToolsHost] itself by ANOTHER tab
 * while a macro is recording (e.g. the Clipboard tab's own
 * [ToolsHost.commitPastedText] paste, or a Transform tab's rewrite) is
 * correctly NOT captured — [MacroMath.HOOK_METHODS] deliberately excludes
 * `commitPastedText`, mirroring `MACRO_HOOK_METHODS`'s own omission of it,
 * since a macro is meant to replay the user's OWN authored keystrokes, not
 * data recalled from elsewhere.
 *
 * SINGLE PROCESS-WIDE INSTANCE, same footprint as `macroRecording`/
 * `macroSteps` being page-level globals in the JS — there is exactly one
 * active recording at a time, keyboard-wide, independent of which tools-tab
 * (if any) is currently open (recording keeps running with the panel
 * closed, per [ToolsTabMacro]'s own doc).
 */
object MacroRecorder {

    /** `true` exactly while a recording is in progress. Mirrors
     *  `macroRecording`. */
    var recording: Boolean = false
        private set

    private val _steps = mutableListOf<MacroMath.MacroStep>()

    /** The steps captured so far this recording, in capture order. Mirrors
     *  `macroSteps`. */
    val steps: List<MacroMath.MacroStep> get() = _steps

    /**
     * Ambient "recording state changed" push — the IME's OWN concern per
     * this wave's task brief, not this tab's: drives the full-width
     * "Recording macro… tap to stop" ribbon-strip badge (mirrors
     * `updateMacroRecBadge()`/`.cpmacrorec-badge`, HorizKeebService.kt-
     * adjacent JS ~7385-7394) and [NativeToolsPanel.macroRecording]'s own
     * nav-tab dot. Fired with the new [recording] value from [start],
     * [stop], and [discard]; NOT fired by [record] itself (recording state
     * doesn't change on every keystroke, only at start/stop). A caller that
     * wants both `NativeToolsPanel.macroRecording` and the ribbon badge kept
     * in sync sets this once, e.g. from the IME's own init:
     * `MacroRecorder.listener = { rec -> nativeToolsPanel.macroRecording =
     * rec; ribbonBadge.visible = rec }`.
     */
    var listener: ((Boolean) -> Unit)? = null

    /** Begin recording: clears any steps left over from a discarded/never-
     *  saved previous session. Mirrors `startMacroRecording()`. */
    fun start() {
        recording = true
        _steps.clear()
        listener?.invoke(true)
    }

    /**
     * Record one action — called from the native commit/delete/cursor code
     * paths named in this object's own doc, at the exact point the real
     * work happens. No-ops (does not even allocate) while ![recording],
     * mirroring the JS's `if(macroRecording) macroSteps.push(...)` guard —
     * callers are free to call this unconditionally on every keystroke,
     * same as the JS hook wrapper does.
     */
    fun record(m: String, vararg a: Any?) {
        if (!recording) return
        _steps += MacroMath.MacroStep(m, a.toList())
    }

    /** Stop capturing and return the recorded steps (empty if none were
     *  captured) — the caller decides whether to [MacroStore.save] them
     *  (user typed a name) or drop them (Discard, or an empty name).
     *  Mirrors the ACTUAL-halt-capture half of `stopMacroRecording(name)`;
     *  unlike the JS (which only calls this once a name is confirmed),
     *  [ToolsTabMacro]'s Stop button calls this immediately — see that
     *  class's own doc for why. */
    fun stop(): List<MacroMath.MacroStep> {
        recording = false
        val out = _steps.toList()
        listener?.invoke(false)
        return out
    }

    /** Abandon the current recording with no return value — Discard, or a
     *  blank macro name at Save time. */
    fun discard() {
        recording = false
        _steps.clear()
        listener?.invoke(false)
    }
}
