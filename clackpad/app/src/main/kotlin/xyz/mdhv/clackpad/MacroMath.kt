package xyz.mdhv.clackpad

import org.json.JSONArray
import org.json.JSONObject

/**
 * WAVE D / MACROS — ANDROID-FREE LOGIC. Pure-JVM data shaping + playback
 * dispatch for the native Macros tab ([ToolsTabMacro])/store ([MacroStore]):
 * the recorded-step shape, its JSON encoding, and turning a saved step list
 * back into [ToolsHost] calls. NO ANDROID TYPES — same discipline as
 * [ClipFlowMath]/[VernacularGuard] — so this is unit-testable on a plain JVM
 * (`MacroStoreTest`/`ToolsTabMacroTest`) with no Robolectric needed for the
 * pure functions.
 *
 * `org.json` is used for encode/decode only, same call [ClipFlowMath] makes
 * — provided by the Android platform at runtime and by
 * `testImplementation("org.json:json:...")` in unit tests (see
 * `app/build.gradle.kts`), so this file still compiles and runs with no
 * Android runtime.
 */
object MacroMath {

    /**
     * The exact method-name vocabulary a recorded step's [MacroStep.m] can
     * be, and the exact call order every [ToolsHost] implementation must
     * support for playback. Mirrors keyboard.html's `MACRO_HOOK_METHODS`
     * (HorizKeebService.kt-adjacent JS ~12478) name for name — `commitText`
     * is already a [ToolsHost] member from Wave D's own contract; the other
     * five were added to [ToolsHost] specifically for this tab (see that
     * interface's "WAVE D / MACROS" section).
     */
    val HOOK_METHODS: List<String> = listOf(
        "commitText", "typeKey", "deleteBack", "deleteForward",
        "moveCursor", "moveCursorVert", "selectExtend",
    )

    /**
     * One recorded action: [m] is one of [HOOK_METHODS], [a] its positional
     * arguments in call order. Every hooked method takes at most one
     * argument today (a [String] for `commitText`/`typeKey`, an [Int] for
     * `moveCursor`/`moveCursorVert`/`selectExtend`, none for
     * `deleteBack`/`deleteForward`) — [a] is a [List] rather than a single
     * nullable value only because that is the shape `{m,a}` already has in
     * `keyboard.html`'s own JSON (`macroSteps.push({m:name,a:args})`,
     * HorizKeebService.kt-adjacent JS ~12485, where `args` is
     * `Array.prototype.slice.call(arguments)`), and mirroring it exactly
     * costs nothing.
     */
    data class MacroStep(val m: String, val a: List<Any?> = emptyList())

    /** One saved macro: a display [name] and its recorded [steps], in
     *  record order. */
    data class Macro(val name: String, val steps: List<MacroStep>)

    // ─────────────────────────────────────────────────────────────────────
    // JSON encode/decode — [MacroStore]'s on-disk shape (see that class's
    // doc for why it's a JSON ARRAY, not keyboard.html's own localStorage
    // OBJECT shape).
    // ─────────────────────────────────────────────────────────────────────

    private fun encodeStep(step: MacroStep): JSONObject =
        JSONObject().apply {
            put("m", step.m)
            put("a", JSONArray().apply { step.a.forEach { put(it) } })
        }

    /** Tolerant decode of one step: a non-object entry, or one missing a
     *  string `m`, is skipped rather than crashing the whole parse — same
     *  "skip the bad entry, keep the rest" discipline as
     *  [ClipFlowMath.parseClipHistory]. Each `a` element is normalised to
     *  [String]/[Int]/[Boolean] (an `org.json` `Long`/`Double` collapses to
     *  [Int] — no hooked method takes a wider numeric type). */
    private fun decodeStep(o: JSONObject?): MacroStep? {
        if (o == null) return null
        val m = o.opt("m") as? String ?: return null
        val argsArr = o.optJSONArray("a") ?: JSONArray()
        val args = ArrayList<Any?>(argsArr.length())
        for (i in 0 until argsArr.length()) {
            args += when (val v = argsArr.get(i)) {
                is String -> v
                is Boolean -> v
                is Int -> v
                is Long -> v.toInt()
                is Double -> v.toInt()
                JSONObject.NULL -> null
                else -> v.toString()
            }
        }
        return MacroStep(m, args)
    }

    fun encodeSteps(steps: List<MacroStep>): JSONArray =
        JSONArray().apply { steps.forEach { put(encodeStep(it)) } }

    fun decodeSteps(json: String): List<MacroStep> {
        val arr = try { JSONArray(json) } catch (e: Exception) { return emptyList() } catch (e: StackOverflowError) { return emptyList() }
        val out = ArrayList<MacroStep>(arr.length())
        for (i in 0 until arr.length()) decodeStep(arr.optJSONObject(i))?.let { out += it }
        return out
    }

    /**
     * [MacroStore]'s on-disk shape: a JSON ARRAY of
     * `{"name":String,"steps":[{"m":String,"a":[...]}, ...]}` objects, in
     * save order — DELIBERATELY NOT keyboard.html's own localStorage shape
     * (`clackpad_macros`: a plain JSON OBJECT keyed by name, `{name:
     * steps[]}` — see `getMacros()`/`saveMacro()`, HorizKeebService.kt-
     * adjacent JS ~12492-12501), because an object loses save order
     * (`Object.keys()` iteration order is an ECMAScript implementation
     * detail, not a language guarantee JVM `org.json` need honour) and can't
     * hold two macros mid-rename that briefly share a name. See
     * [MacroStore]'s own doc for why the two stores are not, and cannot be,
     * migrated into each other.
     */
    fun encodeMacros(macros: List<Macro>): String {
        val arr = JSONArray()
        for (macro in macros) {
            arr.put(
                JSONObject().apply {
                    put("name", macro.name)
                    put("steps", encodeSteps(macro.steps))
                },
            )
        }
        return arr.toString()
    }

    /** Tolerant decode: a non-object entry, or one missing a string `name`,
     *  is skipped. Any top-level parse failure returns an empty list. */
    fun decodeMacros(json: String): List<Macro> {
        val arr = try { JSONArray(json) } catch (e: Exception) { return emptyList() } catch (e: StackOverflowError) { return emptyList() }
        val out = ArrayList<Macro>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.opt("name") as? String ?: continue
            val stepsArr = o.optJSONArray("steps") ?: JSONArray()
            val steps = ArrayList<MacroStep>(stepsArr.length())
            for (j in 0 until stepsArr.length()) decodeStep(stepsArr.optJSONObject(j))?.let { steps += it }
            out += Macro(name, steps)
        }
        return out
    }

    // ─────────────────────────────────────────────────────────────────────
    // Playback — mirrors `playMacro(name)` (HorizKeebService.kt-adjacent JS
    // ~12500): `steps.forEach(s=>{ const fn=macroOrigFns[s.m]; if(typeof
    // fn==='function') fn.apply(bridge,s.a); })`. [ToolsHost] has no
    // Android imports (every member is String/Int/Boolean/ByteArray), so
    // this dispatcher is plain-JVM testable against a fake host, same as
    // every other [ToolsHost] consumer in this wave.
    // ─────────────────────────────────────────────────────────────────────

    /** Replay [steps] against [host] in order, one [ToolsHost] call per
     *  step — an unrecognised [MacroStep.m] (a future/foreign hook name) is
     *  silently skipped, same as the JS's `if(typeof fn==='function')`
     *  guard. Does NOT vibrate — callers wanting the JS's trailing
     *  `bridge.vibrate('action')` (HorizKeebService.kt-adjacent JS ~12502)
     *  call [ToolsHost.vibrate] themselves after this returns, same as
     *  every other action in this wave's tabs. */
    fun play(host: ToolsHost, steps: List<MacroStep>) {
        for (step in steps) {
            val arg0 = step.a.getOrNull(0)
            when (step.m) {
                "commitText" -> host.commitText(arg0 as? String ?: continue)
                "typeKey" -> host.typeKey(arg0 as? String ?: continue)
                "deleteBack" -> host.deleteBack()
                "deleteForward" -> host.deleteForward()
                "moveCursor" -> host.moveCursor((arg0 as? Int) ?: 0)
                "moveCursorVert" -> host.moveCursorVert((arg0 as? Int) ?: 0)
                "selectExtend" -> host.selectExtend((arg0 as? Int) ?: 0)
                else -> Unit
            }
        }
    }
}
