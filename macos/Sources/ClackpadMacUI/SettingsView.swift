import AppKit
import SwiftUI
import ClackpadCore
import ClackpadMacCore

public struct SettingsView: View {
    @ObservedObject var store: SettingsStore
    @Environment(\.colorScheme) private var scheme
    public static let size = CGSize(width: 760, height: 540)

    public init(store: SettingsStore) { self.store = store }

    public var body: some View {
        HStack(spacing: 0) {
            sidebar
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    if store.page != .setup {
                        Text(store.page.label).font(.system(size: 24, weight: .bold)).foregroundStyle(Color(\.ink, scheme)).padding(.bottom, 26)
                    }
                    page
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 44).padding(.top, 48).padding(.bottom, 40)
            }
            .id(store.page)
            .background(Color(\.page, scheme))
        }
        .frame(minWidth: Self.size.width, minHeight: Self.size.height)
        .tint(Color(\.accent, scheme))
        .ignoresSafeArea()
    }

    @ViewBuilder private var page: some View {
        switch store.page {
        case .setup: SetupPage(store: store)
        case .typing: TypingPage(store: store)
        case .apps: AppsPage(store: store)
        case .words: WordsPage(store: store)
        case .snippets: SnippetsPage(store: store)
        case .clipboard: ClipboardPage(store: store)
        case .about: AboutPage(store: store)
        }
    }

    private var sidebar: some View {
        VStack(alignment: .leading, spacing: 3) {
            ForEach(SettingsPage.allCases, id: \.self) { p in
                let on = p == store.page
                Button { store.page = p } label: {
                    HStack(spacing: 11) {
                        MiniKey(symbol: p.symbol, lit: on)
                        Text(p.label).font(.system(size: 13.5, weight: on ? .semibold : .medium)).foregroundStyle(Color(on ? \.ink : \.softInk, scheme))
                        Spacer(minLength: 0)
                    }
                    .padding(.horizontal, 12).padding(.vertical, 5).contentShape(Rectangle())
                }
                .buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
            }
            Spacer()
        }
        .padding(.top, 48).padding(.horizontal, 10)
        .frame(width: 186)
        .background(Color(\.side, scheme))
    }
}

/// A small keycap with a symbol; its legend lights up when chosen.
struct MiniKey: View {
    var symbol: String
    var lit: Bool
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        let look = Look(dark: scheme == .dark)
        Image(systemName: symbol).font(.system(size: 12, weight: .semibold))
            .foregroundStyle(Color(nsColor: lit ? look.accent : look.softInk))
            .frame(width: 27, height: 25)
            .background {
                RoundedRectangle(cornerRadius: 6)
                    .fill(gradient(look.dark ? [Look.ns("#36363b"), Look.ns("#242427")] : [Look.ns("#ffffff"), Look.ns("#f2f0ea")]))
                    .overlay(RoundedRectangle(cornerRadius: 6).strokeBorder(gradient(look.lip), lineWidth: 1).opacity(0.7))
                    .shadow(color: .black.opacity(0.2), radius: 1, y: 1)
            }
    }
}

// MARK: pieces

struct Row<Control: View>: View {
    var title: String
    var note: String?
    @ViewBuilder var control: Control
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        HStack(alignment: .center, spacing: 20) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.system(size: 13.5, weight: .medium)).foregroundStyle(Color(\.ink, scheme))
                if let note { Text(note).font(.system(size: 12)).foregroundStyle(Color(\.faintInk, scheme)).fixedSize(horizontal: false, vertical: true) }
            }
            Spacer(minLength: 12)
            control
        }
        .padding(.vertical, 11)
    }
}

struct Switch: View {
    var title: String
    var note: String?
    @Binding var on: Bool
    var body: some View {
        Row(title: title, note: note) { Toggle(title, isOn: $on).toggleStyle(MetalSwitch()) }
    }
}

struct Heading: View {
    var text: String
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        Text(text).font(.system(size: 12, weight: .semibold)).foregroundStyle(Color(\.faintInk, scheme)).padding(.top, 26).padding(.bottom, 6)
    }
}

struct Field: View {
    var placeholder: String
    @Binding var text: String
    var submit: () -> Void = {}
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        TextField(placeholder, text: $text, prompt: Text(placeholder).foregroundColor(Color(\.faintInk, scheme))).textFieldStyle(.plain).font(.system(size: 13)).onSubmit(submit)
            .padding(.horizontal, 10).padding(.vertical, 7)
            .background(RoundedRectangle(cornerRadius: 8).fill(Color(\.hover, scheme)))
    }
}

struct RemoveButton: View {
    var name: String
    var action: () -> Void
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        Button(action: action) { Image(systemName: "xmark").font(.system(size: 10, weight: .bold)).foregroundStyle(Color(\.faintInk, scheme)).frame(width: 22, height: 22).contentShape(Rectangle()) }
            .buttonStyle(.plain).help("Remove \(name)").accessibilityLabel("Remove \(name)")
    }
}

struct Quiet: View {
    var text: String
    @Environment(\.colorScheme) private var scheme
    var body: some View { Text(text).font(.system(size: 13)).foregroundStyle(Color(\.faintInk, scheme)).padding(.vertical, 8) }
}

// MARK: pages

struct SetupPage: View {
    @ObservedObject var store: SettingsStore
    @State private var trial = ""
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .center, spacing: 26) {
                KeyLogo(size: 92)
                VStack(alignment: .leading, spacing: 5) {
                    Text("Clackpad").font(.system(size: 30, weight: .bold)).foregroundStyle(Color(\.ink, scheme))
                    Text(headline).font(.system(size: 14)).foregroundStyle(Color(\.softInk, scheme))
                }
            }
            .padding(.bottom, 34)

            step(1, "Put Clackpad on this Mac", done: store.state >= .installed, now: store.state == .missing, "Turn on") { store.turnOn() }
            step(2, "Allow it in System Settings", done: store.state >= .added, now: store.state == .installed, "Ask again") { store.add() }
            step(3, "Type with it", done: store.state == .inUse, now: store.state == .added, "Use it now") { store.use() }

            if let p = store.problem { Text(p).font(.system(size: 12.5)).foregroundStyle(.red).padding(.top, 10) }
            if store.state == .installed {
                HStack(spacing: 14) {
                    Text("Or add it yourself: Input Sources  ›  Edit  ›  +  ›  English  ›  Clackpad").font(.system(size: 12)).foregroundStyle(Color(\.faintInk, scheme))
                    Button("Open Keyboard Settings") { InputMethod.openKeyboardSettings() }.buttonStyle(.link).font(.system(size: 12))
                }
                .padding(.top, 10)
            }
            if store.state == .inUse {
                Field(placeholder: "Try it: type teh and a space", text: $trial).padding(.top, 22)
                HStack(spacing: 22) {
                    hint(["⌫"], "undoes a fix")
                    hint(["⌃", "1"], "takes a word")
                    if store.settings.panelShortcut != .none { hint(store.settings.panelShortcut.label.map(String.init), "opens tools") }
                }
                .padding(.top, 24)
            }
        }
    }

    private var headline: String {
        switch store.state {
        case .missing: return "Your keyboard, with better words."
        case .installed: return "macOS is asking about a new input method."
        case .added: return "Ready when you are."
        case .inUse: return "You're typing with it."
        }
    }

    private func step(_ n: Int, _ title: String, done: Bool, now: Bool, _ button: String, _ action: @escaping () -> Void) -> some View {
        HStack(spacing: 14) {
            ZStack {
                if done { Image(systemName: "checkmark").font(.system(size: 12, weight: .bold)).foregroundStyle(Color(\.accent, scheme)) }
                else { Text("\(n)").font(.system(size: 13, weight: .semibold)).foregroundStyle(Color(now ? \.ink : \.faintInk, scheme)) }
            }
            .frame(width: 22)
            Text(title).font(.system(size: 14, weight: now ? .semibold : .medium)).foregroundStyle(Color(now ? \.ink : \.softInk, scheme))
            Spacer()
            if now { Button(button, action: action).buttonStyle(KeycapButton(prominent: true)) }
        }
        .frame(height: 42)
    }

    private func hint(_ keys: [String], _ what: String) -> some View {
        HStack(spacing: 7) {
            HStack(spacing: 3) {
                ForEach(Array(keys.enumerated()), id: \.offset) { _, k in
                    Text(k).font(.system(size: 11.5, weight: .semibold)).foregroundStyle(Color(\.ink, scheme)).frame(minWidth: 12).padding(.horizontal, 5).padding(.vertical, 3)
                        .background(RoundedRectangle(cornerRadius: 5).fill(gradient(scheme == .dark ? [Look.ns("#3a3a40"), Look.ns("#2a2a2e")] : [Look.ns("#ffffff"), Look.ns("#f1efe8")])).shadow(color: .black.opacity(0.25), radius: 1, y: 1))
                }
            }
            Text(what).font(.system(size: 12)).foregroundStyle(Color(\.softInk, scheme))
        }
        .fixedSize()
    }
}

struct TypingPage: View {
    @ObservedObject var store: SettingsStore
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Switch(title: "Correct as I type", on: store.binding(\.corrects))
            if store.settings.corrects {
                Row(title: "Strength") { KeyChoice(options: [("gentle", "Gentle"), ("balanced", "Balanced"), ("aggressive", "Aggressive")], value: store.binding(\.strength), label: "Strength") }
            }
            Switch(title: "Start sentences with a capital", on: store.binding(\.capitalises))
            Switch(title: "Two spaces make a full stop", on: store.binding(\.doubleSpacePeriod))
            if store.settings.corrects, store.systemCorrects() {
                Row(title: "macOS is correcting too", note: "Turn off Correct spelling automatically in Input Sources › Edit.") {
                    Button("Open Settings") { InputMethod.openKeyboardSettings() }.buttonStyle(KeycapButton())
                }
            }
            Heading(text: "Strip")
            Row(title: "Show words") { KeyChoice(options: StripMode.allCases.map { ($0, $0.label) }, value: store.binding(\.strip), label: "Show words") }
            if store.settings.strip != .off {
                Switch(title: "Tab takes the first word", note: "Control-1, 2 and 3 always work.", on: store.binding(\.tabAccepts))
            }
            Heading(text: "Tools")
            Row(title: "Open with") { KeyChoice(options: PanelShortcut.allCases.map { ($0, $0.label) }, value: store.binding(\.panelShortcut), label: "Open tools with") }
        }
    }
}

struct AppsPage: View {
    @ObservedObject var store: SettingsStore
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(store.apps()) { a in
                HStack(spacing: 12) {
                    Image(nsImage: a.icon).resizable().frame(width: 26, height: 26)
                    Text(a.name).font(.system(size: 13.5, weight: .medium)).foregroundStyle(Color(\.ink, scheme)).lineLimit(1)
                    Spacer(minLength: 12)
                    KeyChoice(options: AppMode.allCases.map { ($0, $0.label) },
                              value: Binding(get: { store.settings.mode(for: a.id) },
                                             set: { store.settings.setMode($0 == AppPolicy.defaultMode(a.id) ? nil : $0, for: a.id); store.changed() }),
                              label: a.name)
                }
                .padding(.vertical, 7)
            }
            Button("Add an app") { store.chooseApp() }.buttonStyle(KeycapButton()).padding(.top, 20)
        }
    }
}

struct WordsPage: View {
    @ObservedObject var store: SettingsStore
    @State private var typo = ""
    @State private var fix = ""
    @State private var problem: String?
    @State private var asking = false
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let learned = store.learned, never = store.never, fixes = store.fixes
        VStack(alignment: .leading, spacing: 0) {
            Switch(title: "Learn words I use", note: "A word typed three times stops being corrected.", on: store.binding(\.learns))
            Heading(text: "Always change")
            HStack(spacing: 10) {
                Field(placeholder: "adress", text: $typo, submit: add)
                Image(systemName: "arrow.right").font(.system(size: 11, weight: .semibold)).foregroundStyle(Color(\.faintInk, scheme))
                Field(placeholder: "address", text: $fix, submit: add)
                Button("Add", action: add).buttonStyle(KeycapButton()).disabled(typo.isEmpty || fix.isEmpty)
            }
            if let problem { Text(problem).font(.system(size: 12)).foregroundStyle(.red).padding(.top, 6) }
            ForEach(fixes, id: \.typo) { f in
                HStack { Text(f.typo).foregroundStyle(Color(\.softInk, scheme)); Image(systemName: "arrow.right").font(.system(size: 9)).foregroundStyle(Color(\.faintInk, scheme)); Text(f.fix); Spacer(); RemoveButton(name: f.typo) { store.removeFix(f.typo) } }
                    .font(.system(size: 13)).padding(.top, 8)
            }
            Heading(text: "Never correct")
            if never.isEmpty { Quiet(text: "Words you put back with ⌫ land here") } else { WordFlow(words: never) { store.allow($0) } }
            Heading(text: "Learned")
            if learned.isEmpty { Quiet(text: "Nothing yet") } else {
                WordFlow(words: learned.prefix(200).map { $0.word }) { store.forget($0) }
                Button("Forget all") { asking = true }.buttonStyle(KeycapButton()).padding(.top, 16)
                    .confirmationDialog("Forget every learned word?", isPresented: $asking) { Button("Forget all", role: .destructive) { store.forgetAll() } }
            }
        }
    }

    private func add() {
        guard !typo.isEmpty, !fix.isEmpty else { return }
        problem = store.addFix(typo, fix)
        if problem == nil { typo = ""; fix = "" }
    }
}

/// Words in a wrapping line, each with a way to remove it.
struct WordFlow: View {
    var words: [String]
    var remove: (String) -> Void
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        Flow(spacing: 6) {
            ForEach(words, id: \.self) { w in
                HStack(spacing: 2) { Text(w).font(.system(size: 13)).foregroundStyle(Color(\.ink, scheme)); RemoveButton(name: w) { remove(w) } }
                    .padding(.leading, 10).padding(.trailing, 2).padding(.vertical, 1)
                    .background(RoundedRectangle(cornerRadius: 7).fill(Color(\.hover, scheme)))
            }
        }
    }
}

struct Flow: Layout {
    var spacing: CGFloat
    private func place(_ width: CGFloat, _ subviews: Subviews) -> (size: CGSize, at: [CGPoint]) {
        var x: CGFloat = 0, y: CGFloat = 0, line: CGFloat = 0, out: [CGPoint] = []
        for s in subviews {
            let d = s.sizeThatFits(.unspecified)
            if x > 0, x + d.width > width { x = 0; y += line + spacing; line = 0 }
            out.append(CGPoint(x: x, y: y))
            x += d.width + spacing
            line = max(line, d.height)
        }
        return (CGSize(width: width, height: y + line), out)
    }
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize { place(proposal.width ?? 480, subviews).size }
    func placeSubviews(in b: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for (s, p) in zip(subviews, place(b.width, subviews).at) { s.place(at: CGPoint(x: b.minX + p.x, y: b.minY + p.y), proposal: .unspecified) }
    }
}

struct SnippetsPage: View {
    @ObservedObject var store: SettingsStore
    @State private var key = ""
    @State private var text = ""
    @State private var bad = false
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 10) {
                Field(placeholder: "/addr", text: $key, submit: add).frame(width: 120)
                Field(placeholder: "12 Lake Road", text: $text, submit: add)
                Button("Add", action: add).buttonStyle(KeycapButton()).disabled(key.isEmpty || text.isEmpty)
            }
            Text(bad ? "A shortcut can't have spaces or = in it" : "Type the shortcut and a space. {date} {time} {clipboard} {cursor} work too.")
                .font(.system(size: 12)).foregroundStyle(bad ? Color.red : Color(\.faintInk, scheme)).padding(.top, 9).padding(.bottom, 18)
            ForEach(store.settings.snippets) { s in
                HStack(alignment: .firstTextBaseline, spacing: 16) {
                    Text(s.key).font(.system(size: 13, weight: .semibold)).foregroundStyle(Color(\.ink, scheme)).frame(width: 110, alignment: .leading).lineLimit(1)
                    Text(s.text).font(.system(size: 13)).foregroundStyle(Color(\.softInk, scheme)).lineLimit(2)
                    Spacer(minLength: 8)
                    RemoveButton(name: s.key) { store.settings.removeSnippet(s.key); store.changed() }
                }
                .padding(.vertical, 6)
            }
        }
    }
    private func add() {
        guard !key.isEmpty, !text.isEmpty else { return }
        bad = !store.settings.saveSnippet(key: key, text: text)
        if !bad { key = ""; text = ""; store.changed() }
    }
}

struct ClipboardPage: View {
    @ObservedObject var store: SettingsStore
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Switch(title: "Keep a clipboard history", note: "The last 20 copies, on this Mac only. Copies your password manager marks are skipped.", on: store.binding(\.keepsClipboard))
            if store.settings.keepsClipboard {
                Row(title: "Forget after") {
                    KeyChoice(options: [("1h", "An hour"), ("24h", "A day"), ("7d", "A week"), ("off", "Never")],
                              value: Binding(get: { store.settings.prefs.string("clip_expiry", "24h") }, set: { store.settings.prefs.set("clip_expiry", $0); store.changed() }), label: "Forget after")
                }
                if ClipboardAccess.isDenied {
                    Row(title: "macOS is blocking this", note: "Allow Clackpad in Privacy & Security › Paste from Other Apps.") {
                        Button("Open Settings") { if let u = URL(string: "x-apple.systempreferences:com.apple.settings.PrivacySecurity.extension") { NSWorkspace.shared.open(u) } }.buttonStyle(KeycapButton())
                    }
                }
            }
            let n = store.clipCount
            if n > 0 { Button(n == 1 ? "Clear 1 copy" : "Clear \(n) copies") { store.clearClips() }.buttonStyle(KeycapButton()).padding(.top, 14) }
        }
    }
}

struct AboutPage: View {
    @ObservedObject var store: SettingsStore
    @State private var licence: String?
    @State private var asking = false
    @Environment(\.colorScheme) private var scheme
    static let licences = [("Word list", "licences/wordfreq.txt"), ("Next words", "licences/ngram-corpora.txt")]

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Row(title: "Version") { Text(Identifiers.version.isEmpty ? "" : "\(Identifiers.version) (\(Identifiers.build))").font(.system(size: 13)).foregroundStyle(Color(\.softInk, scheme)).textSelection(.enabled) }
            Row(title: "Privacy", note: "What you type stays on this Mac. Clackpad makes no network connections.") {
                Button("Read the policy") { open("https://asystemofcells.com/clackpad/privacy") }.buttonStyle(KeycapButton())
            }
            Row(title: "A System of Cells") { Button("asystemofcells.com") { open("https://asystemofcells.com/clackpad") }.buttonStyle(KeycapButton()) }
            Heading(text: "Licences")
            ForEach(Self.licences, id: \.1) { l in
                Row(title: l.0) { Button(licence == l.1 ? "Hide" : "Show") { licence = licence == l.1 ? nil : l.1 }.buttonStyle(KeycapButton()) }
                if licence == l.1 { Text(Resources.shared.text(l.1) ?? "").font(.system(size: 11.5)).foregroundStyle(Color(\.softInk, scheme)).textSelection(.enabled).padding(.bottom, 10) }
            }
            if store.state > .missing {
                Heading(text: "Leave")
                Row(title: "Take Clackpad off this Mac", note: "Your words and settings stay in Library › Application Support › Clackpad.") {
                    Button("Remove") { asking = true }.buttonStyle(KeycapButton())
                        .confirmationDialog("Take Clackpad out of your input sources?", isPresented: $asking) { Button("Remove", role: .destructive) { store.remove() } }
                }
            }
        }
    }
    private func open(_ s: String) { if let u = URL(string: s) { NSWorkspace.shared.open(u) } }
}
