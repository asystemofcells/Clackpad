import AppKit
import SwiftUI
import ClackpadCore
import ClackpadKit
import ClackpadMacCore

/// Runs the tools panel. The app being typed in keeps the keyboard focus: while the panel is open the
/// input method routes every key here, and what is chosen goes into the field the caret never left.
/// Over a Chromium app, which would act on those keys too (`TextClient.actsOnUsedKeys`), the panel takes the
/// keyboard instead, and what was chosen goes in when the field has it back.
public final class ToolsPanelController {
    final class State: ObservableObject {
        enum Rewrite: Equatable { case idle, working(String), done(String), failed }
        @Published var tick = 0
        @Published var rewrite: Rewrite = .idle
        var model: PanelModel!
        var tap: (Int) -> Void = { _ in }
        var open: (PanelTab) -> Void = { _ in }
        var pin: (Int) -> Void = { _ in }
        var delete: (Int) -> Void = { _ in }
        var insertRewrite: () -> Void = {}
        var close: () -> Void = {}
    }

    private let settings: MacSettings
    private var window: QuietPanel?
    private let state = State()
    private weak var client: TextClient?
    private(set) var ownsKeyboard = false
    private var waiting: (text: String, app: String, client: TextClient)?
    /// Whether this Mac has Apple's on-device model ready.
    public var canRewrite: () -> Bool = { OnDeviceModel.isAvailable }

    init(settings: MacSettings) { self.settings = settings }

    public var isOpen: Bool { window?.isVisible ?? false }
    var model: PanelModel? { isOpen ? state.model : nil }

    func makeState(selection: String?) -> State {
        let m = PanelModel(settings: settings, clips: .shared, selection: selection, canRewrite: canRewrite())
        state.model = m
        state.rewrite = .idle
        m.onChange = { [weak state] in state?.tick += 1 }
        state.tap = { [weak self] i in self?.act(m.choose(i)) }
        state.open = { [weak state] t in state?.rewrite = .idle; m.open(t) }
        state.pin = { m.togglePin($0) }
        state.delete = { m.delete($0) }
        state.insertRewrite = { [weak self] in self?.insertRewrite() }
        state.close = { [weak self] in self?.close() }
        return state
    }

    func open(for c: TextClient) {
        client = c
        var selection: String?
        if let r = c.selectedRange(), r.length > 0, r.length <= 20_000 { selection = c.text(in: r) }
        let host = FirstClickHost(rootView: ToolsPanelView(state: makeState(selection: selection)))
        host.frame = CGRect(origin: .zero, size: ToolsPanelView.size)
        let p = QuietPanel(host)
        let caret = c.caretRect() ?? CGRect(origin: NSEvent.mouseLocation, size: CGSize(width: 1, height: 1))
        p.setFrame(CGRect(origin: Placement.origin(size: ToolsPanelView.size, caret: caret, screens: NSScreen.screens.map(\.visibleFrame), leftInset: 24),
                          size: ToolsPanelView.size), display: true)
        window?.orderOut(nil)
        window = p
        ownsKeyboard = c.actsOnUsedKeys
        if ownsKeyboard {
            p.onKey = { [weak self] e in TRACE("panel key \(e.keyCode)"); _ = self?.handle(Key(e)) }
            p.onLoseKeyboard = { [weak self, weak p] in if let p, self?.window === p { self?.close() } }
            p.makeKeyAndOrderFront(nil)
            TRACE("opened key=\(p.isKeyWindow) active=\(NSApp.isActive)")
        }
        p.orderFrontRegardless()
        p.invalidateShadow()
    }

    /// The chosen text, into the field.
    private func insert(_ s: String) {
        guard let c = client else { close(); return }
        guard ownsKeyboard else { close(); c.insert(s, replacing: nil); return }
        waiting = (s, c.bundleID, c)
        close()
        // The field says when it has the keyboard again; if it never does, don't lose the text.
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { [weak self] in if let w = self?.waiting { self?.fieldIsBack(w.client) } }
    }

    /// A field has the keyboard (again).
    func fieldIsBack(_ c: TextClient) {
        guard let w = waiting else { return }
        waiting = nil
        guard c.bundleID == w.app else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.06) { c.insert(w.text, replacing: nil) }
    }

    func close() {
        TRACE("close open=\(window != nil)")
        let p = window
        window = nil
        ownsKeyboard = false
        p?.orderOut(nil)
        client = nil
        state.rewrite = .idle
    }

    /// True when the panel used the key.
    func handle(_ key: Key) -> Bool {
        guard let m = state.model else { return false }
        if settings.panelShortcut.matches(key) { close(); return true }
        if state.rewrite != .idle {
            switch key.kind {
            case .returnKey: insertRewrite()
            case .escape, .backspace: state.rewrite = .idle
            default: if key.modifiers.contains(.command) { close(); return false }
            }
            return true
        }
        return act(m.handle(key))
    }

    @discardableResult
    private func act(_ o: PanelModel.Outcome) -> Bool {
        switch o {
        case .stay: return true
        case .close: close(); return true
        case .closeAndPass: close(); return false
        case .perform(let a):
            switch a {
            case .insert(let s), .replace(let s): insert(s)
            case .rewrite(let tone): rewrite(tone)
            case .openSettings(let section): close(); SettingsLauncher.open(section: section)
            case .turnOnClipboard: break
            }
            return true
        }
    }

    private func rewrite(_ tone: String) {
        guard let text = state.model?.selection, !text.isEmpty else { return }
        state.rewrite = .working(AiTabLogic.tones.first { $0.id == tone }?.label ?? "")
        let m = state.model
        OnDeviceModel.respond(system: AIPrompts.rewriteSystem(tone: tone), prompt: text, temperature: AIPrompts.temperature("rewrite")) { [weak self] r in
            DispatchQueue.main.async {
                guard let self, self.state.model === m, case .working = self.state.rewrite else { return }
                if case .success(let s) = r { self.state.rewrite = .done(s) } else { self.state.rewrite = .failed }
            }
        }
    }

    private func insertRewrite() {
        guard case .done(let s) = state.rewrite else { return }
        insert(s)
    }
}

/// Clicks count although the panel is never the active window.
final class FirstClickHost<V: View>: NSHostingView<V> {
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
}

struct ToolsPanelView: View {
    static let size = CGSize(width: 372, height: 356)
    @ObservedObject var state: ToolsPanelController.State
    @Environment(\.colorScheme) private var scheme
    private var look: Look { Look(dark: scheme == .dark) }
    private var model: PanelModel { state.model }

    var body: some View {
        VStack(spacing: 0) {
            tabs
            Divider().overlay(Color(nsColor: look.hairline)).opacity(0.6)
            if state.rewrite != .idle { rewritten } else { list }
        }
        .frame(width: Self.size.width, height: Self.size.height)
        .background(gradient(look.body))
        .clipShape(RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).strokeBorder(gradient(look.lip), lineWidth: 1))
    }

    private var tabs: some View {
        HStack(spacing: 2) {
            ForEach(model.tabs, id: \.self) { t in
                let on = t == model.tab
                Button { state.open(t) } label: {
                    Image(systemName: icon(t)).font(.system(size: 13.5, weight: .medium))
                        .foregroundStyle(Color(nsColor: on ? look.accent : look.softInk))
                        .frame(width: 34, height: 28)
                        .background(RoundedRectangle(cornerRadius: 7).fill(on ? Color(nsColor: look.hover) : .clear))
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain).help(t.label).accessibilityLabel(t.label)
            }
            Spacer(minLength: 8)
            Text(model.query.isEmpty ? model.tab.label : model.query)
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(Color(nsColor: model.query.isEmpty ? look.faintInk : look.ink))
                .lineLimit(1).truncationMode(.head)
            if !model.query.isEmpty { RoundedRectangle(cornerRadius: 1).fill(Color(nsColor: look.accent)).frame(width: 2, height: 14) }
        }
        .padding(.leading, 10).padding(.trailing, 16).frame(height: 44)
    }

    private func icon(_ t: PanelTab) -> String {
        switch t {
        case .clipboard: return "doc.on.clipboard"
        case .emoji: return "face.smiling"
        case .symbols: return "command"
        case .snippets: return "text.badge.plus"
        case .transform: return "textformat"
        case .rewrite: return "sparkles"
        }
    }

    @ViewBuilder private var list: some View {
        let sections = offsets()
        if sections.isEmpty {
            Text(model.emptyLine).font(.system(size: 13)).foregroundStyle(Color(nsColor: look.faintInk)).frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ScrollViewReader { proxy in
                ScrollView(showsIndicators: false) {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        ForEach(sections, id: \.start) { s in
                            if !s.title.isEmpty {
                                Text(s.title).font(.system(size: 11, weight: .semibold)).foregroundStyle(Color(nsColor: look.faintInk))
                                    .padding(.leading, 10).padding(.top, 12).padding(.bottom, 4)
                            }
                            if model.tab.isGrid { grid(s) } else { rows(s) }
                        }
                    }
                    .padding(.horizontal, 8).padding(.vertical, 6)
                }
                .onChange(of: state.tick) { _ in proxy.scrollTo(model.selected, anchor: nil) }
            }
            .id("\(model.tab.rawValue)|\(model.query)")
        }
    }

    private struct Block { var title: String; var start: Int; var items: [PanelItem] }
    private func offsets() -> [Block] {
        var at = 0
        return model.sections.map { s in defer { at += s.items.count }; return Block(title: s.title, start: at, items: s.items) }
    }

    private func grid(_ s: Block) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 0), count: PanelModel.gridColumns), spacing: 0) {
            ForEach(Array(s.items.enumerated()), id: \.offset) { i, item in
                let n = s.start + i
                Button { state.tap(n) } label: {
                    Text(item.title).font(.system(size: model.tab == .emoji ? 21 : 17)).foregroundStyle(Color(nsColor: look.ink))
                        .minimumScaleFactor(0.5).frame(maxWidth: .infinity).frame(height: 36)
                        .background(chosen(n)).contentShape(Rectangle())
                }
                .buttonStyle(.plain).id(n)
            }
        }
    }

    private func rows(_ s: Block) -> some View {
        ForEach(Array(s.items.enumerated()), id: \.offset) { i, item in
            let n = s.start + i
            Button { state.tap(n) } label: { row(item, n) }.buttonStyle(.plain).id(n)
        }
    }

    @ViewBuilder private func row(_ item: PanelItem, _ n: Int) -> some View {
        HStack(spacing: 10) {
            if model.tab == .clipboard {
                Text(item.title).font(.system(size: 13)).foregroundStyle(Color(nsColor: look.ink)).lineLimit(1)
                Spacer(minLength: 6)
                if n == model.selected, case .insert = item.action {
                    small(item.isPinned ? "pin.fill" : "pin", item.isPinned ? "Unpin" : "Pin") { state.pin(n) }
                    small("xmark", "Remove") { state.delete(n) }
                } else if item.isPinned { Image(systemName: "pin.fill").font(.system(size: 9)).foregroundStyle(Color(nsColor: look.faintInk)) }
                Text(item.detail).font(.system(size: 11)).foregroundStyle(Color(nsColor: look.faintInk)).lineLimit(1).layoutPriority(1)
            } else {
                Text(item.title).font(.system(size: 13, weight: .medium)).foregroundStyle(Color(nsColor: look.ink)).lineLimit(1).fixedSize()
                Spacer(minLength: 10)
                Text(item.detail).font(.system(size: 12)).foregroundStyle(Color(nsColor: look.softInk)).lineLimit(1).truncationMode(.tail)
            }
        }
        .padding(.horizontal, 10).frame(height: 32).background(chosen(n)).contentShape(Rectangle())
    }

    private func small(_ symbol: String, _ name: String, _ f: @escaping () -> Void) -> some View {
        Button(action: f) { Image(systemName: symbol).font(.system(size: 10.5, weight: .semibold)).foregroundStyle(Color(nsColor: look.softInk)).frame(width: 18, height: 18) }
            .buttonStyle(.plain).help(name).accessibilityLabel(name)
    }

    private func chosen(_ n: Int) -> some View {
        RoundedRectangle(cornerRadius: 7).fill(n == model.selected ? Color(nsColor: look.dark ? NSColor(white: 1, alpha: 0.13) : NSColor(white: 0, alpha: 0.09)) : .clear)
    }

    @ViewBuilder private var rewritten: some View {
        VStack(alignment: .leading, spacing: 14) {
            switch state.rewrite {
            case .working(let name):
                HStack(spacing: 8) { ProgressView().controlSize(.small); Text(name).font(.system(size: 13)) }
                    .foregroundStyle(Color(nsColor: look.softInk)).frame(maxWidth: .infinity, maxHeight: .infinity)
            case .done(let s):
                ScrollView { Text(s).font(.system(size: 13.5)).lineSpacing(3).foregroundStyle(Color(nsColor: look.ink)).frame(maxWidth: .infinity, alignment: .leading) }
                HStack { Spacer(); Button("Replace  ⏎") { state.insertRewrite() }.buttonStyle(KeycapButton(prominent: true)) }
            case .failed:
                Text("Apple's model couldn't rewrite this").font(.system(size: 13)).foregroundStyle(Color(nsColor: look.softInk)).frame(maxWidth: .infinity, maxHeight: .infinity)
            case .idle: EmptyView()
            }
        }
        .padding(18)
    }
}
