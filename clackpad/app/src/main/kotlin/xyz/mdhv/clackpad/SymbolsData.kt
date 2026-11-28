package xyz.mdhv.clackpad

/**
 * SYMBOL_CATS, ported CHARACTER-FOR-CHARACTER from `assets/keyboard.html`'s
 * `SYMBOL_CATS` array (~3563-3572) — the category strip + glyph list the
 * Symbols tab (`renderSymbolsTab()`, ~12674-12717) renders. Category order,
 * names and every glyph (including order within a category) are copied
 * verbatim; do not re-sort or re-group — [ToolsTabSymbols] relies on this
 * exact sequence for its column-major grid placement (mirroring the CSS
 * `grid-auto-flow:column` layout the JS side uses).
 *
 * ANDROID-FREE: plain data, no Android imports, so [SymbolsDataTest] runs
 * on a bare JVM — same discipline as [SkinTokens]/[ToolsNavLayout].
 */
data class SymbolCategory(val name: String, val chars: List<String>)

object SymbolsData {
    val CATEGORIES: List<SymbolCategory> = listOf(
        SymbolCategory("Currency", listOf("\$", "¢", "£", "€", "¥", "₹", "₽", "₩", "₿", "₪", "₫", "₴", "₦", "₱", "₡", "₲", "₵", "₸", "₺", "₼", "₾", "₭", "₮", "₥", "₠", "₧", "₨", "₣", "₤", "৳", "฿", "﷼", "¤", "ƒ", "元", "円", "圓", "₰", "ℳ")),
        SymbolCategory("Math", listOf("+", "−", "×", "÷", "=", "≠", "±", "∓", "≈", "≅", "≡", "∝", "≤", "≥", "≪", "≫", "∞", "∑", "∏", "∫", "∮", "√", "∛", "∜", "∂", "∇", "∆", "°", "′", "″", "π", "µ", "∈", "∉", "∋", "∪", "∩", "⊂", "⊃", "⊆", "⊇", "∀", "∃", "∄", "∧", "∨", "¬", "⊕", "⊗", "⋅", "∘", "∅", "ℝ", "ℤ", "ℕ", "ℚ", "ℂ")),
        SymbolCategory("Arrows", listOf("←", "→", "↑", "↓", "↔", "↕", "↖", "↗", "↘", "↙", "⇐", "⇒", "⇑", "⇓", "⇔", "⇕", "↩", "↪", "↺", "↻", "⤴", "⤵", "➜", "➤", "➔", "⟶", "⟵", "»", "«", "‹", "›", "▲", "▼", "◀", "▶")),
        SymbolCategory("Punctuation", listOf("…", "—", "–", "‑", "•", "·", "‣", "⁃", "¶", "§", "†", "‡", "※", "‽", "¿", "¡", "‘", "’", "“", "”", "„", "‚", "«", "»", "‹", "›", "⟨", "⟩", "⸢", "⸣", "⁝", "⁞", "‖", "⌇")),
        SymbolCategory("Brackets", listOf("(", ")", "[", "]", "{", "}", "⟨", "⟩", "⌈", "⌉", "⌊", "⌋", "「", "」", "『", "』", "【", "】", "〔", "〕", "〈", "〉", "﹙", "﹚", "⦃", "⦄", "⟦", "⟧")),
        SymbolCategory("Greek", listOf("α", "β", "γ", "δ", "ε", "ζ", "η", "θ", "ι", "κ", "λ", "μ", "ν", "ξ", "ο", "π", "ρ", "σ", "ς", "τ", "υ", "φ", "χ", "ψ", "ω", "Α", "Β", "Γ", "Δ", "Ε", "Ζ", "Η", "Θ", "Λ", "Ξ", "Π", "Σ", "Φ", "Ψ", "Ω")),
        SymbolCategory("Numbers", listOf("½", "⅓", "⅔", "¼", "¾", "⅕", "⅛", "⅜", "⅝", "⅞", "⁰", "¹", "²", "³", "⁴", "⁵", "⁶", "⁷", "⁸", "⁹", "⁺", "⁻", "⁼", "⁽", "⁾", "₀", "₁", "₂", "₃", "₄", "₅", "₆", "₇", "₈", "₉", "①", "②", "③", "④", "⑤", "Ⅰ", "Ⅱ", "Ⅲ", "Ⅳ", "Ⅴ", "Ⅹ")),
        SymbolCategory("Marks", listOf("©", "®", "™", "℠", "℗", "°", "✓", "✔", "✗", "✘", "★", "☆", "♥", "♦", "♣", "♠", "♪", "♫", "☺", "☹", "⚡", "☀", "☁", "☂", "☎", "✉", "✈", "⌘", "⌥", "⇧", "⌫", "⏎", "⎋", "№", "‰", "‱", "¤", "✦", "✧", "❖", "◆", "●", "○", "■", "□", "▪", "▫")),
    )

    /** Total glyph count across every category — the Symbols tab's
     *  continuous scroll has exactly this many cells. */
    val TOTAL_COUNT: Int = CATEGORIES.sumOf { it.chars.size }
}
