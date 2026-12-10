#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Emoji picker: category strip (recents first), grid, keyword search. Port of
/// `ToolsTabEmoji.kt` + `EmojiCatalog.kt` + `ToolsCategoryStrip.kt`. Recents are not recorded
/// in private fields.
final class EmojiTab: ToolsTabBase, ToolsTab {
    static let id = "emoji"
    static let title = "Emoji"
    static let symbol = "face.smiling"

    private let search = SearchBarView(placeholder: "Search emoji")
    private let strip = KeyGridView(horizontal: true)
    private let grid = KeyGridView()
    private var category = 1
    private var query = ""

    override func build() {
        strip.items = EmojiCatalog.categoryIcons
        strip.fontSize = 20
        strip.cellSize = CGSize(width: 40, height: 40)
        strip.accessibilityName = { icon in
            EmojiCatalog.categoryIcons.firstIndex(of: icon).map { EmojiCatalog.categoryNames[$0] } ?? icon
        }
        strip.onPick = { [weak self] icon in
            guard let self, let i = EmojiCatalog.categoryIcons.firstIndex(of: icon) else { return }
            self.query = ""; self.search.query = ""
            self.category = i
            self.refresh()
        }
        grid.fontSize = 28
        grid.cellSize = CGSize(width: 44, height: 44)
        grid.onPick = { [weak self] e in self?.pick(e) }
        search.onTap = { [weak self] in
            guard let self else { return }
            // The keyboard's own strip searches emoji (host-owned, like Android); the mini keyboard is only the fallback.
            if self.openHostSearch(.emoji, tabId: Self.id) { return }
            self.showKeyboard(initial: self.query, onChange: { [weak self] q in self?.query = q; self?.search.query = q; self?.refresh() })
        }
        search.onClear = { [weak self] in self?.query = ""; self?.refresh() }
        let s = UIStackView(arrangedSubviews: [search, strip, grid])
        s.axis = .vertical
        s.spacing = 4
        addSubview(s)
        s.pinEdges(to: self, UIEdgeInsets(top: 8, left: 8, bottom: 0, right: 8))
        strip.heightAnchor.constraint(equalToConstant: 44).isActive = true
    }

    func tabDidAppear() {
        if category == 1 && !EmojiCatalog.recent(prefs).isEmpty && query.isEmpty { category = 0 }
        refresh()
    }

    private func refresh() {
        if !query.trimmingCharacters(in: .whitespaces).isEmpty {
            grid.items = EmojiCatalog.search(query)
        } else {
            grid.items = EmojiCatalog.emoji(forCategory: category, prefs: prefs)
        }
    }

    private func pick(_ e: String) {
        host.commitText(e)
        host.vibrate("key")
        EmojiCatalog.recordRecent(prefs, e, isPrivate: isPrivateField)
    }
}

/// Categorised symbol picker with recents. Port of `ToolsTabSymbols.kt` + `SymbolsData.kt`.
final class SymbolsTab: ToolsTabBase, ToolsTab {
    static let id = "symbols"
    static let title = "Symbols"
    static let symbol = "square.grid.3x3"

    private let chips = ChipBar()
    private let grid = KeyGridView()
    private var category = 0

    private var names: [String] { ["Recent"] + SymbolsData.categories.map(\.name) }

    override func build() {
        chips.setTitles(names)
        chips.onSelect = { [weak self] i in self?.category = i; self?.refresh() }
        grid.fontSize = 24
        grid.cellSize = CGSize(width: 44, height: 44)
        grid.onPick = { [weak self] s in
            guard let self else { return }
            self.host.commitText(s)
            self.host.vibrate("key")
            ToolsRecents.record(self.prefs, token: "sym", item: s, isPrivate: self.isPrivateField)
        }
        let s = UIStackView(arrangedSubviews: [chips, grid])
        s.axis = .vertical
        s.spacing = 4
        addSubview(s)
        s.pinEdges(to: self, UIEdgeInsets(top: 6, left: 0, bottom: 0, right: 0))
    }

    func tabDidAppear() {
        if category == 0 && ToolsRecents.list(prefs, token: "sym").isEmpty { category = 1 }
        chips.selectedIndex = category
        refresh()
    }

    private func refresh() {
        grid.items = category == 0 ? ToolsRecents.list(prefs, token: "sym") : SymbolsData.categories[category - 1].chars
    }
}
#endif
