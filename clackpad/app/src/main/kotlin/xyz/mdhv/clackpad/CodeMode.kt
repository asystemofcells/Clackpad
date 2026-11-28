package xyz.mdhv.clackpad

/**
 * CodeMode — the native Kotlin port of keyboard.html's code-aware mode data
 * (6a — code-aware quick symbols + long-press variants).
 *
 * Source of truth: the `CODE_SYMS/CODE_VARS` block in
 * `app/src/main/assets/keyboard.html`, i.e.
 *   const CODE_SYMS=['{','}','[',']','(',')',';',':','/','\\','`','=','<','>','&','|','!','_','"',"'"];
 *   const CODE_VARS={f:'false',t:'true',n:'null',u:'undefined',c:'const',l:'let',r:'return',i:'import',e:'export'};
 * verified case-for-case against `tests/code-mode.test.js` in CodeModeTest.
 *
 * Both tables are plain data — no logic runs in the JS beyond lookups keyed
 * off them — but ORDER IS VISIBLE IN THE UI:
 *  - CODE_SYMS is rendered left-to-right as the leading row of the quick-symbol
 *    strip when code mode is on (see keyboard.html's `if(CFG.codeMode){
 *    CODE_SYMS.forEach(...)}` in refreshSugg), so it is a [List] here, not a
 *    Set, even though the JS test only asserts no duplicates.
 *  - CODE_VARS is a JS object literal, which iterates in insertion order; it
 *    is keyed by the lowercased long-press-target letter (F/T/N/U/C/L/R/I/E)
 *    and consulted by exact key lookup (`CODE_VARS[reg.p.toLowerCase()]`), so
 *    a [LinkedHashMap] preserves both the lookup semantics and the insertion
 *    order the JS object has.
 *
 * Selection logic ported alongside the tables, mirroring keyboard.html's two
 * call sites:
 *  - [longPressVariant] mirrors the `CFG.codeMode&&forceUpper&&CODE_VARS[...]`
 *    branch: a long-press-with-shift on a mapped letter key commits the
 *    keyword instead of the letter. Lookup is by the physical key's letter,
 *    lowercased first exactly as the JS does with `reg.p.toLowerCase()`, so
 *    both "F" and "f" resolve the same entry.
 *  - [quickSymbols] mirrors the CODE_SYMS.forEach render loop: it is simply
 *    the ordered list itself, exposed as a method so a later wave has a
 *    single named seam to call rather than reaching into the constant.
 */
object CodeMode {
    /** Quick-symbol row leading the suggestion strip in code mode. Order matches the UI. */
    val CODE_SYMS: List<String> = listOf(
        "{", "}", "[", "]", "(", ")", ";", ":", "/", "\\", "`", "=", "<", ">", "&", "|", "!", "_", "\"", "'"
    )

    /** Long-press variant keywords, keyed by the (lowercased) letter key. Insertion order matches the JS object. */
    val CODE_VARS: Map<String, String> = linkedMapOf(
        "f" to "false",
        "t" to "true",
        "n" to "null",
        "u" to "undefined",
        "c" to "const",
        "l" to "let",
        "r" to "return",
        "i" to "import",
        "e" to "export",
    )

    /**
     * The quick-symbol row to render, in order. Equivalent to iterating
     * [CODE_SYMS] directly; provided as the named call site the render loop
     * (`CODE_SYMS.forEach(...)` in keyboard.html) ports to.
     */
    fun quickSymbols(): List<String> = CODE_SYMS

    /**
     * The keyword a long-press-with-shift on [keyLetter] should commit, or
     * null if that key has no code-mode variant. Mirrors
     * `CODE_VARS[reg.p.toLowerCase()]` — lookup is case-insensitive on the
     * key letter since the JS lowercases before indexing.
     */
    fun longPressVariant(keyLetter: String): String? = CODE_VARS[keyLetter.lowercase()]
}
